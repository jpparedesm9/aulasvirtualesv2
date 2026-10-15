# Vídeo en S3: preparación del archivo en el navegador — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Antes de pedir el ticket de subida S3, inspeccionar el MP4 en el navegador del docente: mover el `moov` al principio, bloquear códecs irreproducibles, avisar de un bitrate alto y obtener la duración, que se guarda al completar la subida.

**Architecture:** Módulo puro `frontend/src/lib/material/mp4/` (lectura de cajas por `Blob.slice`, inspección del `moov` en memoria, reordenado `qt-faststart`, sonda con `<video>` oculto y un orquestador `prepareVideoUpload`) que `AddFileDialog.submitVideo` llama solo en el camino S3. La duración viaja con la tarea de subida hasta `POST …/video-upload/complete`, cuyo cuerpo opcional `{durationSeconds}` el backend valida y guarda en `media_video.duration_seconds`. Ningún byte pasa por el backend; si la inspección falla, se sube el original como hoy.

**Tech Stack:** TypeScript / `DataView` / `Blob.slice` / Vitest (jsdom) en el frontend; Spring Boot / Bean Validation / JPA en el backend.

**Spec:** `docs/superpowers/specs/2026-10-14-video-s3-preparacion-en-el-navegador-diseno.md`

## Global Constraints

- Solo en el camino S3 (`quota.videoProvider === 'S3'`) y solo para `video/mp4`; WebM: solo duración por la sonda. Bunny no cambia.
- Lectura del archivo únicamente por `Blob.slice` (cabeceras de 16 bytes y el `moov` completo); nunca el `mdat`.
- Códecs de vídeo admitidos: `avc1`, `avc3`, `av01`, `vp09`; audio: `mp4a`, `Opus`, `fLaC` o sin audio. Otro → bloquea (`videoCodecUnsupported`).
- Bitrate: aviso `videoBitrateHigh` por encima de **5 000 000 bps** (`size × 8 / duration`), con `{perMinute}` = `formatBytes(size / duration × 60)`; no bloquea.
- `moov` ≤ **32 MiB** y sin `cmov`: se reordena; si no, aviso `videoSlowStart`, sin bloquear. **Ruling de diseño:** con el tope de 1 GiB por vídeo (ADR-0028) ningún `stco` puede desbordar al sumar el `moov` (< 4 GiB), así que **no se convierte `stco` a `co64`** (la spec lo preveía); si un valor desbordara, se sube sin reordenar con `videoSlowStart`.
- Duración: `mvhd` (`duration / timescale`, redondeada) y, si falta, la sonda; se envía al completar como `{durationSeconds}` solo si está en `1..86400`.
- Sonda: `<video>` oculto sobre `URL.createObjectURL`, ≤ **8 s**; `error` con `MEDIA_ERR_SRC_NOT_SUPPORTED` (código 4) → `unsupported` (bloquea); tiempo agotado o sin `createObjectURL` (jsdom) → `unknown` (no bloquea).
- Cualquier excepción del analizador o del reordenado no bloquea: se sube el original sin duración (`warnings` vacíos).
- Backend: `POST /api/tenant/items/{itemId}/video-upload/complete` con cuerpo opcional `{durationSeconds: 1..86400}`; sin cuerpo o `{}` sigue funcionando; fuera de rango → 422 `VALIDATION`.
- Textos nuevos en `frontend/messages/{es,en}.json` (`material.*`): `videoPreparing`, `videoCodecUnsupported`, `videoBitrateHigh`, `videoSlowStart`, `videoOptimized`; `messages.test.ts` exige las mismas claves en ambos.
- Sin dependencias nuevas. Pruebas: frontend `cd frontend && ./node_modules/.bin/vitest run <ruta>` (pnpm bloquea los scripts con Node 22); backend `cd backend && ./mvnw -q test -Dtest=<Clase>` (Docker en marcha).
- Cada commit termina con `Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>` y `Claude-Session: https://claude.ai/code/session_01BYkDosDCak8LXXaCtUsygk`.

## Review Focus

- Un MP4 con `moov` al final **y** `free` entre `ftyp` y `mdat`: el reordenado conserva `free` y los desplazamientos siguen apuntando a los mismos bytes (Task 3, prueba de reinspección: cada `stco[i]` nuevo = viejo + tamaño del `moov`).
- Un MP4 con `mdat` de 64 bits (`size = 1` + `largesize`): el recorrido de cajas no se pierde ni lee el `mdat` (Task 1).
- Un archivo truncado a mitad de `moov` o con una caja de tamaño 0 en medio: `inspectMp4` lanza, `prepareVideoUpload` devuelve el original sin avisos ni duración (Task 2 y 4).
- Un vídeo AV1 o VP9 en MP4 pasa el filtro de códec aunque la sonda del navegador del docente no sepa decodificarlo: solo `unsupported` real bloquea, `unknown` no (Task 4).
- `durationSeconds` enviado por un cliente antiguo (sin cuerpo) o por uno nuevo con `0`/`90000`: nulo en el primer caso, 422 en el segundo, y el vídeo queda `READY` igualmente cuando el cuerpo es válido (Task 5).

---

### Task 1: Lectura de cajas MP4 y constructor de fixtures

**Files:**
- Create: `frontend/src/lib/material/mp4/boxes.ts`
- Create: `frontend/src/lib/material/mp4/__tests__/fixtures.ts` (constructor de MP4 sintéticos para todas las pruebas del módulo)
- Test: `frontend/src/lib/material/mp4/__tests__/boxes.test.ts`

**Interfaces:**
- Produces (`boxes.ts`): `interface Box { type: string; offset: number; size: number; headerSize: number }`; `readBytes(blob: Blob): Promise<Uint8Array>` (usa `blob.arrayBuffer()` si existe, si no `FileReader`); `readBoxes(blob: Blob, start?: number, end?: number): Promise<Box[]>` (nivel superior; `size === 1` lee `largesize` de 64 bits; `size === 0` llega al final; cabecera mal formada o que sobrepasa `end` → `throw new Error('mp4: caja inválida en <offset>')`); `readBox(blob: Blob, box: Box): Promise<Uint8Array>`; `walk(bytes: Uint8Array, start: number, end: number, visit: (box: { type: string; start: number; bodyStart: number; end: number }) => void): void` que recorre recursivamente los contenedores `moov`, `trak`, `mdia`, `minf`, `stbl`; `CONTAINERS: ReadonlySet<string>`.
- Produces (`fixtures.ts`): `box(type: string, ...parts: (Uint8Array | number[])[]): Uint8Array`; `fullBox(type, version, flags, ...parts)`; `u32(n)`, `u64(n)`, `u16(n)`, `fourcc(s)`; `mvhd({ version, timescale, duration })`, `tkhd({ version, width, height })`, `hdlr(handler: 'vide' | 'soun')`, `stsd(codec: string)`, `stco(offsets: number[])`, `co64(offsets: number[])`; `trak({ handler, codec, offsets, width?, height?, co64? })`; `moov({ timescale, duration, version?, tracks, cmov? })`; `mp4({ moovFirst: boolean; moov: Uint8Array; mdat: Uint8Array; free?: Uint8Array; largeMdat?: boolean }): Uint8Array` (orden: `ftyp`, [`free`], `moov`|`mdat` según `moovFirst`); `toFile(bytes, name = 'clase.mp4', type = 'video/mp4'): File`.

- [ ] **Step 1: Escribir el constructor de fixtures y la prueba de cajas**

```ts
import { readBox, readBoxes, walk } from '../boxes';
import { box, moov, mp4, toFile, trak, u32 } from './fixtures';

const sample = () => mp4({ moovFirst: false, moov: moov({ timescale: 1000, duration: 5000, tracks: [trak({ handler: 'vide', codec: 'avc1', offsets: [40] })] }), mdat: box('mdat', new Uint8Array(100)) });

describe('readBoxes', () => {
  it('listsTopLevelBoxesWithOffsets', async () => {
    const boxes = await readBoxes(toFile(sample()));
    expect(boxes.map((b) => b.type)).toEqual(['ftyp', 'mdat', 'moov']);
    expect(boxes[0]).toMatchObject({ offset: 0, headerSize: 8 });
    expect(boxes[1]!.offset).toBe(boxes[0]!.size);
  });
  it('reads64BitSizesAndSizeZeroToEnd', async () => {
    const bytes = mp4({ moovFirst: true, moov: moov({ timescale: 1, duration: 1, tracks: [] }), mdat: box('mdat', new Uint8Array(10)), largeMdat: true });
    const boxes = await readBoxes(toFile(bytes));
    expect(boxes.at(-1)).toMatchObject({ type: 'mdat', headerSize: 16 });
    const zero = new Uint8Array(bytes); zero.set(u32(0), boxes.at(-1)!.offset);   // size 0: hasta el final
    expect((await readBoxes(toFile(zero))).at(-1)!.size).toBe(bytes.byteLength - boxes.at(-1)!.offset);
  });
  it('throwsOnTruncatedOrOversizedHeader', async () => {
    const bytes = sample();
    await expect(readBoxes(toFile(bytes.slice(0, bytes.byteLength - 20)))).rejects.toThrow(/mp4/);
    const bad = new Uint8Array(bytes); bad.set(u32(99_999), 0);
    await expect(readBoxes(toFile(bad))).rejects.toThrow(/mp4/);
  });
  it('readBoxReturnsExactlyTheBoxBytes', async () => {
    const bytes = sample(); const boxes = await readBoxes(toFile(bytes));
    const m = boxes.find((b) => b.type === 'moov')!;
    expect(await readBox(toFile(bytes), m)).toEqual(bytes.slice(m.offset, m.offset + m.size));
  });
});

describe('walk', () => {
  it('visitsNestedBoxesInsideContainersOnly', () => {
    const m = moov({ timescale: 1, duration: 1, tracks: [trak({ handler: 'soun', codec: 'mp4a', offsets: [1] })] });
    const seen: string[] = [];
    walk(m, 0, m.byteLength, (b) => { seen.push(b.type); });
    expect(seen).toEqual(['moov', 'mvhd', 'trak', 'tkhd', 'mdia', 'hdlr', 'minf', 'stbl', 'stsd', 'stco']);
  });
});
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd frontend && ./node_modules/.bin/vitest run src/lib/material/mp4`
Expected: FAIL (módulos inexistentes).

- [ ] **Step 3: Implementar `fixtures.ts` y `boxes.ts`**

Fixtures: cajas ISO BMFF mínimas (`mvhd` v0: `creation`, `modification`, `timescale`, `duration` de 32 bits tras `version/flags`; v1: 64 bits para `creation`, `modification` y `duration`; `tkhd` v0: anchura y altura en 16.16 a `body+76`/`+80`, v1 a `+88`/`+92`; `hdlr`: `handler_type` a `body+8`; `stsd`: `entry_count` + entradas `size`+`fourcc` con un cuerpo de relleno; `stco`/`co64`: `entry_count` + desplazamientos). `boxes.ts`: `readBoxes` lee 16 bytes por caja; `walk` solo baja en `CONTAINERS`.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && ./node_modules/.bin/vitest run src/lib/material/mp4`
Expected: PASS (5 pruebas).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material/mp4
git commit -m "feat(video): lectura de cajas MP4 y fixtures sintéticos"
```

---

### Task 2: Inspección del `moov`

**Files:**
- Create: `frontend/src/lib/material/mp4/inspect.ts`
- Test: `frontend/src/lib/material/mp4/__tests__/inspect.test.ts`

**Interfaces:**
- Consumes: Task 1 (`readBoxes`, `readBox`, `walk`, fixtures).
- Produces: `interface Mp4Info { durationSeconds?: number; width?: number; height?: number; videoCodecs: string[]; audioCodecs: string[]; moovBeforeMdat: boolean; moov?: { offset: number; size: number; compressed: boolean }; boxes: Box[] }`; `inspectMp4(file: Blob): Promise<Mp4Info>` (lanza si no hay `moov`, si una caja es inválida o si el archivo está truncado).

- [ ] **Step 1: Escribir la prueba**

```ts
describe('inspectMp4', () => {
  it('readsDurationDimensionsAndCodecs', async () => {   // mvhd v0 timescale 1000 duration 754_400 → 754 s; tkhd 1280×720; avc1 + mp4a
  it('readsVersionOneMvhdAndTkhd', async () => {         // v1: duration 64 bits → 3601 s; 1920×1080
  it('tellsWhetherMoovPrecedesMdat', async () => {       // moovFirst true → moovBeforeMdat true; false → false y moov.offset > mdat offset
  it('flagsCompressedMoov', async () => {                // cmov → moov.compressed true
  it('listsCodecsPerTrackKind', async () => {            // dos pistas de vídeo (avc1, hvc1) y una de audio (Opus) → videoCodecs ['avc1','hvc1'], audioCodecs ['Opus']
  it('throwsWithoutMoovOrOnTruncatedFile', async () => { // solo ftyp+mdat → rejects; archivo cortado dentro del moov → rejects
});
```

- [ ] **Step 2: Ejecutar y ver que falla** — Run: `cd frontend && ./node_modules/.bin/vitest run src/lib/material/mp4/__tests__/inspect.test.ts` · Expected: FAIL.

- [ ] **Step 3: Implementar `inspect.ts`**

`readBoxes` → localizar `moov` y el primer `mdat` → `readBox(moov)` → `walk` recogiendo `mvhd` (según versión), por `trak` el `tkhd` (anchura/altura de la primera pista con anchura > 0), `hdlr` (tipo) y los fourcc de `stsd`; `cmov` en cualquier nivel → `compressed`. `durationSeconds = Math.round(duration / timescale)` solo si `timescale > 0`.

- [ ] **Step 4: Ejecutar y ver que pasa** — Run: igual · Expected: PASS (6 pruebas).

- [ ] **Step 5: Commit** — `git add frontend/src/lib/material/mp4 && git commit -m "feat(video): inspección del moov (duración, dimensiones, códecs, posición)"`

---

### Task 3: Reordenado `faststart`

**Files:**
- Create: `frontend/src/lib/material/mp4/faststart.ts`
- Test: `frontend/src/lib/material/mp4/__tests__/faststart.test.ts`

**Interfaces:**
- Consumes: Task 1 y 2.
- Produces: `MAX_MOOV_BYTES = 32 * 1024 * 1024`; `needsFaststart(info: Mp4Info): boolean` (hay `moov`, va después del `mdat`, no comprimido, `size ≤ MAX_MOOV_BYTES`); `faststart(file: File, info: Mp4Info): Promise<File>` (nuevo `File` con el mismo `name`, `type` y `lastModified`; lanza `Error('mp4: stco desbordado')` si algún `stco` + delta supera `0xFFFFFFFF`).

- [ ] **Step 1: Escribir la prueba**

```ts
it('movesMoovRightAfterFtypAndShiftsChunkOffsets', async () => {
  // moov al final con stco [40, 90]; free entre ftyp y mdat. Tras faststart: orden ftyp, moov, free, mdat; stco = [40+moov.size, 90+moov.size];
  // reinspección: moovBeforeMdat true, misma duración y códecs; los bytes del mdat son idénticos; file.size igual al original.
});
it('patchesCo64Too', …);                                // co64 [40] → [40 + moov.size]
it('keepsNameTypeAndSizeAndDoesNotTouchFastFiles', …);  // needsFaststart false con moovFirst, cmov y moov > MAX_MOOV_BYTES (info con size forzado)
it('throwsWhenAnOffsetWouldOverflow', …);               // stco [0xFFFF_FFF0] → rejects /desbordado/
```

- [ ] **Step 2: Ejecutar y ver que falla** — Run: `… vitest run src/lib/material/mp4/__tests__/faststart.test.ts` · Expected: FAIL.

- [ ] **Step 3: Implementar `faststart.ts`**

Copia del `moov` en un `Uint8Array`; `walk` sobre la copia parcheando cada `stco` (`u32 += delta`) y `co64` (`u64 += delta`) con `delta = moov.size`; partes del `File` nuevo: `file.slice` de cada caja de nivel superior en orden original, con el `moov` parcheado insertado justo después de `ftyp` (o al principio si no hay `ftyp`) y omitido en su posición original. Sin convertir `stco` a `co64` (ruling en Global Constraints).

- [ ] **Step 4: Ejecutar y ver que pasa** — Expected: PASS (4 pruebas).

- [ ] **Step 5: Commit** — `git commit -m "feat(video): moov al principio del MP4 en el navegador (faststart)"`

---

### Task 4: Sonda del navegador y orquestador `prepareVideoUpload`

**Files:**
- Create: `frontend/src/lib/material/mp4/probe.ts`, `frontend/src/lib/material/mp4/prepare.ts`, `frontend/src/lib/material/mp4/index.ts` (reexporta `prepareVideoUpload`, tipos y constantes)
- Test: `frontend/src/lib/material/mp4/__tests__/probe.test.ts`, `frontend/src/lib/material/mp4/__tests__/prepare.test.ts`

**Interfaces:**
- Consumes: Task 2 (`inspectMp4`), Task 3 (`needsFaststart`, `faststart`).
- Produces (`probe.ts`): `type Playability = 'ok' | 'unsupported' | 'unknown'`; `interface ProbeResult { playability: Playability; durationSeconds?: number }`; `probeVideo(file: Blob, opts?: { timeoutMs?: number; createElement?: () => HTMLVideoElement }): Promise<ProbeResult>` (`PROBE_TIMEOUT_MS = 8000`; sin `URL.createObjectURL` → `{ playability: 'unknown' }`; `revokeObjectURL` siempre).
- Produces (`prepare.ts`): `MAX_BITRATE_BPS = 5_000_000`; `ALLOWED_VIDEO_CODECS`, `ALLOWED_AUDIO_CODECS: ReadonlySet<string>`; `type VideoWarning = 'slowStart' | 'highBitrate'`; `interface PreparedVideo { file: File; durationSeconds?: number; warnings: VideoWarning[]; blocker?: 'codec'; remuxed: boolean }`; `prepareVideoUpload(file: File, deps?: { inspect?: typeof inspectMp4; probe?: typeof probeVideo; faststart?: typeof faststart }): Promise<PreparedVideo>`.

- [ ] **Step 1: Escribir las pruebas**

`probe.test.ts`: `returnsUnknownWithoutObjectUrls` (jsdom sin `createObjectURL` → `unknown`); con `URL.createObjectURL`/`revokeObjectURL` simulados y `createElement` que devuelve un `<video>` falso con `addEventListener`: `okWithDurationOnLoadedMetadata` (dispara `loadedmetadata` con `duration = 12.6` → `{ ok, 13 }`), `unsupportedOnSrcNotSupported` (`error` con `error.code === 4` → `unsupported`), `unknownOnOtherErrorsAndTimeout` (`error.code === 2` → `unknown`; sin eventos y `timeoutMs: 10` → `unknown`), `alwaysRevokesTheUrl`.
`prepare.test.ts` (con `inspect`/`probe`/`faststart` inyectados):
- `blocksHevc` (`videoCodecs ['hvc1']` → `blocker 'codec'`, no llama a faststart ni a probe).
- `passesAv1AndVp9AndOpus`.
- `remuxesWhenMoovIsLast` (inspect `moovBeforeMdat false` → llama a `faststart` y devuelve su `File`, `remuxed true`, sin aviso).
- `warnsSlowStartWhenRemuxIsNotPossible` (cmov → `warnings ['slowStart']`, `remuxed false`; faststart que lanza → igual).
- `warnsHighBitrate` (size 100 MB, duration 60 s → 13,3 Mbps → `['highBitrate']`; 30 MB/60 s → sin aviso).
- `mvhdDurationWinsOverProbe` (mvhd 754 y probe 700 → 754) y `probeDurationWhenMvhdIsMissing`.
- `probeUnsupportedBlocks` y `probeUnknownDoesNot`.
- `analyzerErrorFallsBackToTheOriginal` (inspect lanza → `file` original, `warnings []`, `durationSeconds` solo de la sonda si la hay).
- `webmOnlyProbes` (`type 'video/webm'` → no llama a inspect; duración de la sonda).

- [ ] **Step 2: Ejecutar y ver que falla** — Run: `… vitest run src/lib/material/mp4` · Expected: FAIL en los dos archivos nuevos.

- [ ] **Step 3: Implementar `probe.ts`, `prepare.ts` e `index.ts`**

Orden en `prepareVideoUpload`: WebM → solo sonda. MP4 → `inspect` (error → original) → códec (bloquea) → `needsFaststart` → `faststart` (error → `slowStart`) ; `cmov` o `moov` grande → `slowStart` → duración (mvhd) → sonda (`unsupported` → bloquea; duración si falta) → bitrate con la duración final.

- [ ] **Step 4: Ejecutar y ver que pasa** — Expected: PASS.

- [ ] **Step 5: Commit** — `git commit -m "feat(video): sonda del navegador y preparación del MP4 antes de subir"`

---

### Task 5: Backend — duración opcional al completar

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialRequests.java` (record `CompleteVideoUpload`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java:135-138`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (`completeVideoUpload(UUID, Integer)`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/Videos.java:40`, `media/internal/MediaService.java:239-247`, `media/internal/domain/MediaVideo.java:79-87`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoUploadFlowTest.java` (caso nuevo); ajustar las pruebas que llamen a `markS3Ready(…, long)` o `markUploaded(long)` (`grep -rn "markS3Ready\|markUploaded" backend/src/test`).

**Interfaces:**
- Produces: `record CompleteVideoUpload(@Min(1) @Max(86_400) Integer durationSeconds)`; `POST /items/{itemId}/video-upload/complete` con `@RequestBody(required = false) @Valid CompleteVideoUpload b`; `MaterialService.completeVideoUpload(UUID itemId, Integer durationSeconds)`; `Videos.markS3Ready(UUID videoId, long sizeBytes, Integer durationSeconds)`; `MediaVideo.markUploaded(long realSize, Integer durationSeconds)` (guarda la duración solo si no es nula).

- [ ] **Step 1: Escribir la prueba**

En `S3VideoUploadFlowTest`: `completeStoresTheDeclaredDurationWhenValid` (ticket + `storage.put` + `POST complete` con `{"durationSeconds":754}` → 200, `itemVideo(itemId, "durationSeconds") == 754`, `status READY`); `completeWithoutBodyOrEmptyBodyLeavesDurationNull` (sin cuerpo → 200 y `durationSeconds` nulo; `{}` → igual); `completeRejectsOutOfRangeDuration` (`{"durationSeconds":0}` → 422 `VALIDATION`; `90000` → 422; y el vídeo sigue `CREATED`).

- [ ] **Step 2: Ejecutar y ver que falla** — Run: `cd backend && ./mvnw -q test -Dtest='S3VideoUploadFlowTest'` · Expected: FAIL (`durationSeconds` nulo con 754; 200 en vez de 422).

- [ ] **Step 3: Implementar** — Controlador, servicio, puerto `Videos`, `MediaService` y `MediaVideo` según Interfaces. `api.post` sin cuerpo (cliente antiguo) debe seguir dando 200: `required = false`.

- [ ] **Step 4: Ejecutar y ver que pasa** — Run: `cd backend && ./mvnw -q test -Dtest='S3VideoUploadFlowTest,S3VideoMediaTest,MediaServiceTest,VideoItemQueryTest,ModularityTest'` · Expected: PASS; después `./mvnw -q test-compile` sin errores.

- [ ] **Step 5: Commit** — `git commit -m "feat(material): duración opcional del vídeo S3 al completar la subida"`

---

### Task 6: Frontend — la duración viaja con la subida y el diálogo prepara el vídeo

**Files:**
- Modify: `frontend/src/lib/material/upload-task.ts` (`createVideoUploadTask` acepta `durationSeconds`; `#finishS3` lo envía), `frontend/src/lib/material/video-uploads.ts:31` (`startVideoUpload` lo pasa), `frontend/src/lib/material/hooks.ts:95` (`uploadVideo(sectionId, file, title?, options?: { durationSeconds?: number })`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/add-file-dialog.tsx` (`submitVideo`: preparación en el camino S3, estado «Preparando…», avisos, error de códec, toast `videoOptimized`)
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (5 claves `material.*`)
- Test: `frontend/src/lib/material/upload-task-s3.test.ts` (caso nuevo), `frontend/src/app/tenant/(app)/courses/[id]/content/add-file-dialog.test.tsx` (casos nuevos con `vi.mock('@/lib/material/mp4')`), `frontend/src/lib/i18n/messages.test.ts` (sin cambios; debe seguir en verde)

**Interfaces:**
- Consumes: Task 4 (`prepareVideoUpload`, `PreparedVideo`), Task 5 (cuerpo de «completar»).
- Produces: `createVideoUploadTask({ courseId, sectionId, file, title?, durationSeconds? })`; `startVideoUpload` idem; `MaterialActions.uploadVideo(sectionId, file, title?, options?)`.

- [ ] **Step 1: Escribir las pruebas**

`upload-task-s3.test.ts`: `sendsTheDurationWhenCompleting` (`durationSeconds: 754` → la llamada a `/video-upload/complete` lleva `body { durationSeconds: 754 }`); `completesWithoutBodyWhenThereIsNoDuration` (sin duración → `body` undefined, como hoy).
`add-file-dialog.test.tsx` (mock de `@/lib/material/mp4` con `prepareVideoUpload = vi.fn()`; `fetch` de cuota con `videoProvider: 'S3'`, `maxVideoBytes`, `videoBytesLimit`): `preparesS3VideosAndPassesTheDuration` (resuelve `{ file: otroFile, durationSeconds: 754, warnings: [], remuxed: true }` → `uploadVideo` recibe `otroFile` y `{ durationSeconds: 754 }`; se ve el toast «Vídeo optimizado…»); `showsPreparingWhileInspecting` (promesa pendiente → texto `videoPreparing` y botón ocupado); `blocksUnsupportedCodec` (`blocker: 'codec'` → error `videoCodecUnsupported`, `uploadVideo` no se llama); `warnsWithoutBlocking` (`warnings: ['highBitrate']` → aviso con «por minuto» y la subida arranca); `skipsPreparationOnBunny` (`videoProvider: 'BUNNY'` → `prepareVideoUpload` no se llama).

- [ ] **Step 2: Ejecutar y ver que falla** — Run: `cd frontend && ./node_modules/.bin/vitest run src/lib/material/upload-task-s3.test.ts "src/app/tenant/(app)/courses/[id]/content/add-file-dialog.test.tsx"` · Expected: FAIL.

- [ ] **Step 3: Implementar**

Textos (es): `videoPreparing` «Preparando el vídeo…», `videoCodecUnsupported` «Este vídeo usa un códec que los navegadores no reproducen (por ejemplo HEVC/H.265). Expórtalo a MP4 con H.264 y AAC y vuelve a subirlo.», `videoBitrateHigh` «Este vídeo pesa {perMinute} por minuto: los estudiantes con conexión lenta tendrán cortes. Conviene exportarlo a 720p con un bitrate menor.», `videoSlowStart` «El índice del vídeo está al final del archivo y no se pudo reordenar: tardará más en empezar a reproducirse.», `videoOptimized` «Vídeo preparado: empezará a reproducirse al instante». Inglés equivalente. En `submitVideo`: `if (quota?.videoProvider === 'S3') { setPreparing(true); prepared = await prepareVideoUpload(f).finally(() => setPreparing(false)); if (controller.signal.aborted) return; if (prepared.blocker) { setError(t('videoCodecUnsupported')); return; } if (warnings) setNotice(...); }` y `actions.uploadVideo(sectionId, prepared.file, title, { durationSeconds })`; `busy = progress !== null || starting || preparing`; `{preparing ? <p role="status" className="text-sm text-fg-muted">{t('videoPreparing')}</p> : null}`. El aviso de bitrate/`slowStart` se muestra con `setNotice` antes de cerrar el diálogo: como el diálogo se cierra al arrancar la subida, el aviso va en el `toast` (`tone: 'warning'`, título `videoUploadStarted`, descripción el aviso) para que no se pierda.

- [ ] **Step 4: Ejecutar, lint y tipos** — Run: `cd frontend && ./node_modules/.bin/vitest run src/lib/material "src/app/tenant/(app)/courses/[id]/content" src/lib/i18n && ./node_modules/.bin/eslint src/lib/material src/app/tenant && ./node_modules/.bin/tsc --noEmit` · Expected: PASS, 0 errores.

- [ ] **Step 5: Commit** — `git commit -m "feat(video): el diálogo prepara el MP4 (moov, códec, bitrate) y envía la duración al completar"`

---

### Task 7: Documentación, memoria y verificación completa

**Files:**
- Modify: `docs/deploy.md` (§23 corta: sin migración ni variables; desplegar backend y los dos Workers del frontend, en cualquier orden —un frontend nuevo con backend viejo envía un cuerpo que el backend viejo ignora—; comprobación: subir un MP4 grabado con OBS → el ítem muestra duración y el vídeo arranca al primer `Range`; subir un HEVC → bloqueado antes de subir)
- Modify: `memory/decisions/0028-video-s3-por-defecto-bunny-con-permiso.md` (línea de actualización), `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md` (quitar «Duración nula de algunos vídeos S3» y el ítem del subproyecto 2; añadir fuera de alcance: `co64`, pósteres, subtítulos, reinspección de vídeos ya subidos)
- Create: `memory/decisions/0066-video-s3-preparacion-en-el-navegador.md`
- Modify: spec §2 «Decisiones tomadas» (enmienda del ruling `stco`→`co64`)

- [ ] **Step 1: Escribir la documentación y la memoria** (properties y wikilinks como el resto del vault).
- [ ] **Step 2: Verificación completa** — Run: `cd frontend && ./node_modules/.bin/vitest run && ./node_modules/.bin/eslint . && ./node_modules/.bin/tsc --noEmit` · Expected: PASS. Run: `cd backend && ./mvnw -q verify` · Expected: solo los 5 fallos preexistentes de `origin/main` (`SubscriptionFlowTest` ×1, `V18MigrationTest` ×2, `V19MigrationTest` ×2); anotar cifras en [[estado-actual]].
- [ ] **Step 3: Commit** — `git add docs memory && git commit -m "docs(video): preparación del vídeo en el navegador, ADR-0066 y memoria"`
