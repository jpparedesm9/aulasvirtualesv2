# Vídeo en S3: preparación del archivo en el navegador del docente — diseño

Fecha: 2026-10-14 · Estado: spec para revisión · Subproyecto 2 de 2 de «reproducción más eficiente de los vídeos S3»
(1 entrega por el borde, spec `2026-10-14-video-s3-entrega-por-el-borde-diseno.md` → 2 preparación en el navegador).
Enmienda a [[0028-video-s3-por-defecto-bunny-con-permiso]] (§Consecuencias: «un MP4 con un códec que el navegador no soporta se acepta y no
se reproduce»). Base de código: `main` en `4481cee`.

## 1. Problema y objetivo

Un vídeo S3 se sirve tal cual lo exportó el docente. Tres cosas del archivo deciden cómo arranca y si corta, y hoy no se mira ninguna:

1. **Dónde está el átomo `moov`.** Si va al final (OBS y varios grabadores por defecto), el navegador necesita pedir el final del archivo antes
   de poder empezar: `preload="metadata"` tarda varios viajes y el primer clic en «reproducir» espera.
2. **El códec.** `video/mp4` con HEVC/H.265 (iPhone en «alta eficiencia») o ProRes pasa el filtro de tipo, se sube entero y no se reproduce en
   Chrome, Firefox ni Android.
3. **El bitrate.** Con una sola calidad, lo que corta a un alumno con mala conexión es el peso por minuto; un vídeo de pantalla a 12 Mbps no
   lo salva ningún CDN.

Además `media_video.duration_seconds` queda nulo en S3 (el backlog lo anota): sin duración no hay tope para los comentarios con minuto ni
«reanudar» fiable cerca del final.

**Objetivo:** antes de pedir el ticket de subida, inspeccionar el archivo en el navegador del docente (sin subir nada ni pasar bytes por el
backend): corregir lo corregible (`moov` al principio), bloquear lo irreproducible (códec), avisar de lo mejorable (bitrate) y obtener la
duración para guardarla al completar.

**Éxito:** un MP4 con `moov` al final llega a R2 con `moov` al principio y arranca al primer `Range`; un MP4 HEVC no se sube y el docente sabe
qué hacer; un MP4 de 10 Mbps se sube con un aviso que dice cuánto pesa por minuto; `duration_seconds` queda relleno en todo vídeo S3 nuevo.

**No objetivos:** transcodificar o reescalar en el navegador; WebM más allá de leer la duración (sin `moov`, sin reordenar); pósteres y
miniaturas (siguen en [[backlog]]); subtítulos; vídeos ya subidos (no se reprocesan).

## 2. Decisiones tomadas

| Tema | Decisión |
|---|---|
| Dónde ocurre | En `AddFileDialog.submitVideo`, solo si `quota.videoProvider === 'S3'`; Bunny transcodifica y no lo necesita. |
| Lectura del archivo | Por `Blob.slice` y `DataView`: se leen solo las cabeceras de caja (8–16 bytes) y el `moov` completo; nunca el `mdat`. Un archivo de 1 GiB se inspecciona leyendo unos pocos MB. |
| `moov` al final | Se **reordena en el navegador** (lógica de `qt-faststart`): `[ftyp][moov corregido][resto en el orden original sin el moov]`; cada entrada `stco`/`co64` suma el tamaño del `moov`. El `Blob` resultante referencia el archivo original (sin copiar el `mdat` en memoria). Tope: `moov` ≤ 32 MiB; `moov` comprimido (`cmov`) o mayor → se sube tal cual con aviso `videoSlowStart`. |
| Códec | Se leen los `stsd` de las pistas. Vídeo admitido: `avc1`, `avc3`, `av01`, `vp09`; audio admitido: `mp4a`, `Opus`, `fLaC` o sin audio. Cualquier otro (p. ej. `hvc1`, `hev1`, `dvh1`, `ap4h`, `mp4v`) **bloquea** con `videoCodecUnsupported` (qué hacer: exportar a H.264/AAC). Como segunda red, un `<video>` oculto sobre `URL.createObjectURL` debe disparar `loadedmetadata` en ≤ 8 s; si da `error` con `MEDIA_ERR_SRC_NOT_SUPPORTED`, bloquea con el mismo texto; si solo agota el tiempo, no bloquea. |
| Bitrate | `size × 8 / duration`. Por encima de **5 Mbps** aviso `videoBitrateHigh` con el peso por minuto (`formatBytes(size/duration×60)`), no bloqueante. Umbral en una constante exportada. |
| Duración | De `mvhd` (`duration / timescale`), redondeada; si falta, del `<video>` oculto; si tampoco, no se envía. Se manda al **completar** (`POST …/video-upload/complete` con `{durationSeconds}`), porque es la llamada que deja el vídeo `READY`; el backend la acepta en `1..86400` y la guarda; fuera de rango o ausente, nulo como hoy. |
| WebM | Solo duración por el `<video>` oculto; sin reordenado ni lectura de cajas. |
| Estado visible | El diálogo muestra «Preparando el vídeo…» (`videoPreparing`) con el botón ocupado mientras inspecciona; el aviso de bitrate y el de `moov` se muestran como `notice` (no error) y no impiden enviar; el de códec es `error`. |
| Fallos de la inspección | Cualquier excepción del analizador (archivo truncado, caja ilegible) **no bloquea**: se sube el original sin reordenar y sin duración, como hoy. La inspección solo mejora; nunca empeora. |

## 3. Diseño

### 3.1 Frontend (`frontend/src/lib/material/mp4/`)

- `boxes.ts`: `readBoxes(blob, start, end)` (cabeceras de cajas de nivel superior, tamaños de 32 y 64 bits, `size = 0` hasta el final),
  `readBox(blob, box)` (bytes completos de una caja) y un recorrido recursivo en memoria `walk(view, offset, end, visit)` para el interior del
  `moov` (cajas contenedoras `trak`, `mdia`, `minf`, `stbl`).
- `inspect.ts`: `inspectMp4(file) → { durationSeconds?, width?, height?, videoCodecs: string[], audioCodecs: string[], moovBeforeMdat: boolean,
  moov: {offset, size, compressed} }`. `mvhd` (versión 0 y 1), `tkhd` (anchura/altura en 16.16), `stsd` (fourcc de cada entrada).
- `faststart.ts`: `needsFaststart(info)` y `faststart(file, info) → File` (nuevo `File` con el mismo nombre y tipo; `moov` corregido en un
  `Uint8Array`, resto por `file.slice`). **Enmienda 2026-10-15 (plan y ADR-0066):** no se convierte `stco` a `co64`; con el tope de 1 GiB por vídeo ningún
  desplazamiento puede desbordar 32 bits, y si ocurriera `faststart` lanza y el archivo se sube sin reordenar con `videoSlowStart`.
- `probe.ts`: `probePlayable(file) → Promise<'ok' | 'unsupported' | 'unknown'>` con `<video>` oculto y `revokeObjectURL` siempre.
- `prepare.ts`: `prepareVideoUpload(file) → { file, durationSeconds?, warnings: ('slowStart' | 'highBitrate')[], blocker?: 'codec' }` que compone lo anterior
  con el orden: inspección → códec (bloquea) → `faststart` → bitrate → duración (mvhd, luego sonda).
- `AddFileDialog.submitVideo` llama a `prepareVideoUpload` en la rama S3 y pasa `durationSeconds` a `actions.uploadVideo(sectionId, file, title,
  {durationSeconds})`; `createVideoUploadTask` lo guarda y `#finishS3` lo envía en el cuerpo de «completar».
- Textos nuevos en `messages/{es,en}.json` (`material.*`): `videoPreparing`, `videoCodecUnsupported`, `videoBitrateHigh` (con `{perMinute}`),
  `videoSlowStart`, `videoOptimized` (toast cuando se reordenó).

### 3.2 Backend

- `POST /api/tenant/items/{itemId}/video-upload/complete` acepta cuerpo opcional `{durationSeconds}` (`@Min(1) @Max(86400) Integer`); sin
  cuerpo sigue funcionando (compatibilidad con pestañas abiertas con el frontend anterior).
- `Videos.markS3Ready(UUID videoId, long sizeBytes, Integer durationSeconds)`; `MediaVideo.markUploaded(realSize, duration)` guarda la
  duración solo si llega y es válida. `VideoInfo.durationSeconds` ya se expone en `ItemView`.
- Comentarios de vídeo (`declaredDuration`) y progreso (`nearEnd`) empiezan a beneficiarse sin cambios propios.

## 4. Seguridad

- Nada de lo leído en el cliente se considera verdad en el servidor: la duración es un dato declarado y acotado (como `duration` del latido);
  el tamaño y el tipo se siguen comprobando con `HEAD` al completar (`AssetService.complete`).
- El reordenado no cambia el tipo ni el nombre; el `HEAD` compara contra el tamaño del archivo reordenado porque el ticket se pide **después**
  de preparar.
- Sin dependencias nuevas: el analizador es propio y pequeño (< 400 líneas), sin `mp4box.js` ni `ffmpeg.wasm`.

## 5. Pruebas exigidas

- `boxes`/`inspect`/`faststart` con MP4 sintéticos construidos en la prueba (`ftyp` + `moov` mínimo con `mvhd`, `trak`/`tkhd`/`stsd`/`stco` + `mdat`):
  `moov` antes y después; `stco` y `co64`; tamaños de 64 bits; `cmov`; `moov` > tope; archivo truncado (no lanza hacia fuera de `prepare`);
  el `File` reordenado vuelve a inspeccionarse con `moovBeforeMdat = true` y desplazamientos coherentes (cada `stco[i]` nuevo = viejo + tamaño
  del `moov`).
- `prepare`: HEVC bloquea; AV1/VP9 pasan; bitrate alto avisa; duración de `mvhd` prevalece sobre la sonda; sonda `unsupported` bloquea;
  excepción del analizador → archivo original sin duración.
- Diálogo: estado «Preparando…», aviso no bloqueante, error de códec bloqueante, `durationSeconds` llega a «completar» (prueba de `upload-task`).
- Backend: `complete` con y sin cuerpo; duración fuera de rango → 422; `ItemView.video.durationSeconds` relleno; `MessageBundlesTest`.
- E2E (Chromium de Playwright, WebM grabado con `MediaRecorder`, como en [[aprendizajes]]): la subida WebM sigue funcionando sin inspección de cajas.
