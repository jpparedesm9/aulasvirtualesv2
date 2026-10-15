# Vídeo en S3: entrega por el borde y medición de la reproducción — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que los bytes de un vídeo S3 salgan de la caché del borde de Cloudflare (Worker con binding R2 y token HMAC) en lugar del endpoint S3 de R2, sin tocar el reproductor ni el backend de bytes, y que cada reproducción deje una medida de arranque y cortes.

**Architecture:** Paquete nuevo `media-worker/` (Worker `aulasvirtuales-media` en `media.<dominio>`) que valida un token `exp`+`sig` HMAC-SHA256, sirve `Range` desde una caché por trozos de 8 MiB sobre un binding R2 y nunca cachea con el token. El backend (`storage`) gana `EdgeDeliveryProperties` + `EdgeUrlSigner` y `Assets.streamUrl`, que `MaterialService.playback` usa para la rama S3; sin configuración la URL es el GET prefirmado de hoy. Un `POST …/playback/report` registra arranque y cortes medidos por `NativeVideo`.

**Tech Stack:** Cloudflare Workers (wrangler 4.148.0, TypeScript ~5.9, Vitest 5.0.3, Web Crypto, Cache API, binding R2) · Spring Boot / Java 21 / Micrometer · Next.js 15 / React 19 / Vitest.

**Spec:** `docs/superpowers/specs/2026-10-14-video-s3-entrega-por-el-borde-diseno.md`

## Global Constraints

- Sin configuración (`app.storage.edge.base-url` o `signing-key` vacías) **nada cambia**: `playback` devuelve el GET prefirmado inline de 1 h actual.
- Token: `sig = HMAC-SHA256(secret, "v1\n" + key + "\n" + exp)` en hex minúsculas; `exp` en segundos epoch; vigencia `app.storage.edge.ttl` = **PT1H**.
- Vector compartido backend/Worker: `secret = "test-signing-key"`, `key = "t/00000000-0000-0000-0000-000000000001/prv/2026/00000000-0000-0000-0000-000000000002"`, `exp = 1760000000` → `sig = "1a0549f1fa4579082f3c266cb304ac999a905ce777270a43099c3143619c0cbd"`.
- Clave válida en el Worker: `^t/[0-9a-f-]{36}/prv/\d{4}/[0-9a-f-]{36}$`. Solo `GET` y `HEAD`; solo la ruta `/v/{key}`.
- Trozo: `CHUNK_BYTES = 8 * 1024 * 1024`. Claves de caché sin query: `<origin>/_c/<key>/<n>` y `<origin>/_m/<key>`; respuestas cacheadas con `Cache-Control: public, max-age=2592000, immutable`.
- Cabeceras al cliente (spec §3.1): `Content-Type`, `Accept-Ranges: bytes`, `Content-Length`, `Content-Range` (206), `ETag`, `Content-Disposition: inline`, `Cache-Control: private, max-age=3600`, `X-Content-Type-Options: nosniff`; CORS solo si `Origin` termina en `ALLOWED_ORIGIN_SUFFIX` (`.aulasvirtuales.cloud`), con `Vary: Origin`.
- Códigos del Worker: 400 (forma), 403 (firma/caducado, sin cuerpo), 404 (objeto o ruta), 405 (método), 416 (`Content-Range: bytes */size`), 502 (error del bucket, `Cache-Control: no-store`, nunca cacheado).
- Informe de reproducción: `{startupMs: 0..600000, stalls: 0..1000, playedSeconds: 0..86400}`; 204; 404 si el ítem no es vídeo S3 visible; métricas `video.playback.reports{delivery}`, `video.playback.startup.ms{delivery}`, `video.playback.stalls{delivery}` con `delivery ∈ {edge, presigned}`; línea INFO `video.playback tenant=<id> item=<id> video=<id> delivery=<d> startupMs=<n> stalls=<n> playedSeconds=<n>`.
- `app.tenancy.reserved-slugs` gana `media`.
- Latido de progreso del cliente: **30 s** acumulados por envío (antes 15); el tope del servidor (`min(30, 2·transcurrido + 2)`) no cambia.
- Sin dependencias nuevas en backend ni frontend. El Worker solo usa `wrangler`, `typescript` y `vitest` (dev).
- Texto de interfaz: no hay textos nuevos en este subproyecto.
- Cada commit termina con `Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>` y `Claude-Session: https://claude.ai/code/session_01BYkDosDCak8LXXaCtUsygk`.
- Pruebas del backend: `cd backend && ./mvnw -q test -Dtest=<Clase>` (Testcontainers con Docker); frontend: `cd frontend && pnpm vitest run <ruta>`; Worker: `cd media-worker && pnpm test`.

## Review Focus

- `Range: bytes=0-` sobre un vídeo de 1 GiB y el navegador cancela tras 2 MiB: el Worker no debe leer más trozos del bucket que el primero (Task 3, prueba de cancelación).
- `Range` cuyo final supera el tamaño (`bytes=0-999999999` en un objeto de 10 bytes): 206 con `end = size-1`, no 416 (Task 2 y 3).
- `exp` dentro de vigencia pero `key` de otro tenant con firma válida: se sirve (la firma la emite el backend tras comprobar visibilidad); `key` con `..` o `pub/` o mayúsculas: 400 antes de tocar el bucket (Task 3).
- Un ítem S3 `READY` cuyo asset no es `COURSE_VIDEO` (imposible por el modelo, pero `streamUrl` es público del módulo): 404, nunca una URL firmada (Task 5).
- `report` desde la vista previa del docente con un ítem en borrador: 204 (quien edita ve borradores); desde un estudiante con el ítem en borrador: 404 (Task 7).

---

### Task 1: Paquete `media-worker` y verificación del token

**Files:**
- Create: `media-worker/package.json`, `media-worker/tsconfig.json`, `media-worker/vitest.config.ts`, `media-worker/.gitignore`
- Create: `media-worker/src/token.ts`
- Test: `media-worker/test/token.test.ts`
- Modify: `.gitignore` (añadir `media-worker/node_modules/`, `media-worker/.wrangler/`, `media-worker/dist/`)

**Interfaces:**
- Produces: `KEY_PATTERN: RegExp`; `sign(secret: string, key: string, exp: number): Promise<string>`; `verify(secret: string, key: string, exp: number, sig: string, nowSeconds: number): Promise<'ok' | 'expired' | 'invalid'>`; `timingSafeEqualHex(a: string, b: string): boolean`.

- [ ] **Step 1: Crear el paquete**

`package.json`: `"name": "aulasvirtuales-media-worker"`, `"private": true`, `"type": "module"`, `"packageManager": "pnpm@9.15.0"`, scripts `test: "vitest run"`, `typecheck: "tsc --noEmit"`, `types: "wrangler types"`, `deploy: "wrangler deploy"`, `dry-run: "wrangler deploy --dry-run --outdir dist"`; devDependencies `typescript ~5.9.0`, `vitest 5.0.3`, `wrangler 4.148.0`. `tsconfig.json`: `target ES2022`, `module ESNext`, `moduleResolution Bundler`, `strict`, `noEmit`, `types: ["./worker-configuration.d.ts"]`, `include: ["src", "test", "worker-configuration.d.ts"]`. `vitest.config.ts`: `test: { include: ['test/**/*.test.ts'] }` (entorno Node: Web Crypto, `Request`, `Response` y `ReadableStream` son globales en Node ≥ 20).

Run: `cd media-worker && pnpm install`
Expected: `node_modules` creado sin errores.

- [ ] **Step 2: Escribir la prueba del token**

```ts
import { describe, expect, it } from 'vitest';
import { KEY_PATTERN, sign, timingSafeEqualHex, verify } from '../src/token';

const SECRET = 'test-signing-key';
const KEY = 't/00000000-0000-0000-0000-000000000001/prv/2026/00000000-0000-0000-0000-000000000002';
const EXP = 1760000000;
const SIG = '1a0549f1fa4579082f3c266cb304ac999a905ce777270a43099c3143619c0cbd';

describe('token', () => {
  it('firma igual que el backend (vector compartido)', async () => { expect(await sign(SECRET, KEY, EXP)).toBe(SIG); });
  it('acepta una firma vigente y rechaza caducada o distinta', async () => {
    expect(await verify(SECRET, KEY, EXP, SIG, EXP - 1)).toBe('ok');
    expect(await verify(SECRET, KEY, EXP, SIG, EXP)).toBe('expired');          // exp inclusivo: now >= exp caduca
    expect(await verify(SECRET, KEY, EXP, SIG.replace(/^1a/, '2b'), EXP - 1)).toBe('invalid');
    expect(await verify('otra', KEY, EXP, SIG, EXP - 1)).toBe('invalid');
    expect(await verify(SECRET, KEY, EXP + 1, SIG, EXP - 1)).toBe('invalid');  // el exp forma parte de lo firmado
  });
  it('compara hex en tiempo constante y rechaza longitudes distintas', () => {
    expect(timingSafeEqualHex(SIG, SIG)).toBe(true);
    expect(timingSafeEqualHex(SIG, SIG.slice(0, 63))).toBe(false);
    expect(timingSafeEqualHex(SIG, 'ff' + SIG.slice(2))).toBe(false);
  });
  it('solo acepta claves privadas con la forma t/<uuid>/prv/<año>/<uuid>', () => {
    expect(KEY_PATTERN.test(KEY)).toBe(true);
    for (const bad of [KEY.replace('/prv/', '/pub/'), KEY.toUpperCase(), 't/../prv/2026/x', KEY + '/', '/' + KEY, KEY.replace('/2026/', '/26/')]) expect(KEY_PATTERN.test(bad)).toBe(false);
  });
});
```

- [ ] **Step 3: Ejecutar y ver que falla**

Run: `cd media-worker && pnpm test`
Expected: FAIL (módulo `../src/token` inexistente).

- [ ] **Step 4: Implementar `src/token.ts`**

`sign` con `crypto.subtle.importKey('raw', …, {name:'HMAC', hash:'SHA-256'})` + `sign` sobre `"v1\n" + key + "\n" + exp` en UTF-8, hex minúsculas. `verify`: `now >= exp` → `'expired'` antes de firmar; después compara con `timingSafeEqualHex` (XOR acumulado sobre todos los caracteres; longitudes distintas → `false` sin atajo tras recorrer).

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd media-worker && pnpm test`
Expected: PASS (4 pruebas).

- [ ] **Step 6: Commit**

```bash
git add .gitignore media-worker
git commit -m "feat(media-worker): paquete del Worker de entrega y verificación del token HMAC"
```

---

### Task 2: Análisis de `Range` y plan de trozos

**Files:**
- Create: `media-worker/src/range.ts`
- Test: `media-worker/test/range.test.ts`

**Interfaces:**
- Produces: `CHUNK_BYTES = 8 * 1024 * 1024`; `type RangeResult = { kind: 'full' } | { kind: 'partial'; start: number; end: number } | { kind: 'unsatisfiable' }`; `parseRange(header: string | null, size: number): RangeResult`; `type ChunkSlice = { index: number; offset: number; length: number; sliceStart: number; sliceEnd: number }`; `chunkPlan(start: number, end: number, size: number): ChunkSlice[]`.

- [ ] **Step 1: Escribir las pruebas**

```ts
import { describe, expect, it } from 'vitest';
import { CHUNK_BYTES, chunkPlan, parseRange } from '../src/range';

describe('parseRange', () => {
  it('sin cabecera, vacía o con varios rangos → full', () => {
    expect(parseRange(null, 100)).toEqual({ kind: 'full' });
    expect(parseRange('', 100)).toEqual({ kind: 'full' });
    expect(parseRange('bytes=0-1,5-9', 100)).toEqual({ kind: 'full' });
    expect(parseRange('items=0-1', 100)).toEqual({ kind: 'full' });
  });
  it('rangos válidos, recortados al tamaño', () => {
    expect(parseRange('bytes=0-9', 100)).toEqual({ kind: 'partial', start: 0, end: 9 });
    expect(parseRange('bytes=10-', 100)).toEqual({ kind: 'partial', start: 10, end: 99 });
    expect(parseRange('bytes=-10', 100)).toEqual({ kind: 'partial', start: 90, end: 99 });
    expect(parseRange('bytes=0-999999999', 10)).toEqual({ kind: 'partial', start: 0, end: 9 });
    expect(parseRange('bytes=-500', 10)).toEqual({ kind: 'partial', start: 0, end: 9 });
  });
  it('no satisfacible', () => {
    expect(parseRange('bytes=100-', 100)).toEqual({ kind: 'unsatisfiable' });
    expect(parseRange('bytes=5-3', 100)).toEqual({ kind: 'unsatisfiable' });
    expect(parseRange('bytes=-0', 100)).toEqual({ kind: 'unsatisfiable' });
    expect(parseRange('bytes=0-', 0)).toEqual({ kind: 'unsatisfiable' });
  });
});

describe('chunkPlan', () => {
  const C = CHUNK_BYTES;
  it('un rango dentro del primer trozo', () => {
    expect(chunkPlan(10, 19, 3 * C)).toEqual([{ index: 0, offset: 0, length: C, sliceStart: 10, sliceEnd: 20 }]);
  });
  it('un rango que cruza trozos y termina en el último, recortado', () => {
    expect(chunkPlan(C - 1, 2 * C + 5, 2 * C + 100)).toEqual([
      { index: 0, offset: 0, length: C, sliceStart: C - 1, sliceEnd: C },
      { index: 1, offset: C, length: C, sliceStart: 0, sliceEnd: C },
      { index: 2, offset: 2 * C, length: 100, sliceStart: 0, sliceEnd: 6 },
    ]);
  });
});
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd media-worker && pnpm test range`
Expected: FAIL (módulo inexistente).

- [ ] **Step 3: Implementar `src/range.ts`**

`parseRange`: regex `^bytes=(\d*)-(\d*)$` tras `trim`; cualquier otra forma (incluida una coma) → `full`; `size === 0` con cualquier rango → `unsatisfiable`; sufijo `-n` con `n === 0` → `unsatisfiable`. `chunkPlan`: índices `floor(start/C)..floor(end/C)`, `length = min(C, size - offset)`, `sliceStart = max(start, offset) - offset`, `sliceEnd = min(end, offset + length - 1) - offset + 1`.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd media-worker && pnpm test range`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add media-worker/src/range.ts media-worker/test/range.test.ts
git commit -m "feat(media-worker): análisis de Range y plan de trozos de 8 MiB"
```

---

### Task 3: Manejador: validación, caché por trozos y respuesta en streaming

**Files:**
- Create: `media-worker/src/types.ts`, `media-worker/src/handler.ts`
- Create: `media-worker/test/fakes.ts` (dobles en memoria)
- Test: `media-worker/test/handler.test.ts`

**Interfaces:**
- Consumes: Task 1 (`KEY_PATTERN`, `verify`), Task 2 (`parseRange`, `chunkPlan`, `CHUNK_BYTES`).
- Produces (`types.ts`): `interface ObjectMeta { size: number; etag: string; contentType: string }`; `interface BucketLike { head(key: string): Promise<ObjectMeta | null>; getRange(key: string, offset: number, length: number): Promise<ArrayBuffer | null> }`; `interface CacheLike { match(url: string): Promise<Response | undefined>; put(url: string, response: Response): Promise<void> }`; `interface HandlerEnv { signingKey: string; allowedOriginSuffix: string; bucket: BucketLike; cache: CacheLike; waitUntil(p: Promise<unknown>): void; now(): number /* segundos */ }`.
- Produces (`handler.ts`): `handle(request: Request, env: HandlerEnv): Promise<Response>`.

- [ ] **Step 1: Escribir los dobles**

`test/fakes.ts`: `class FakeBucket implements BucketLike` con `objects: Map<string, {bytes: Uint8Array; contentType: string; etag: string}>`, contadores `heads` y `reads: Array<{offset; length}>`, y un modo `failing = true` que hace que `head`/`getRange` lancen `new Error('r2 down')`. `class FakeCache implements CacheLike` con `Map<string, {headers: Record<string,string>; body: ArrayBuffer}>`, contador `hits`, y `keys()`. `env(overrides)` que devuelve un `HandlerEnv` con `signingKey = 'test-signing-key'`, `allowedOriginSuffix = '.aulasvirtuales.cloud'`, `now = () => 1760000000 - 60`, `waitUntil` que acumula promesas en un array `pending` para hacer `await Promise.all(pending)` en las pruebas. Helper `url(key, exp = 1760000000, sig?)` que firma con `sign` si no se pasa `sig`, sobre `https://media.aulasvirtuales.cloud/v/<key>?exp=&sig=`.

- [ ] **Step 2: Escribir las pruebas del manejador**

```ts
describe('handle — validación', () => {
  it('405 en POST, 404 fuera de /v/, 400 con clave, exp o sig mal formados', …);   // POST → 405; GET /otra → 404; key `pub/`, exp `abc`, sig de 10 hex → 400 y bucket.heads === 0
  it('403 sin cuerpo con firma caducada o alterada', …);                            // now = exp → 403; sig alterada → 403; heads === 0
  it('404 si el objeto no existe en el bucket', …);
});
describe('handle — cuerpo', () => {
  it('200 completo con las cabeceras del cliente', …);   // objeto de 100 bytes video/mp4: status 200, content-length 100, accept-ranges bytes, content-type, etag, content-disposition inline, cache-control private, max-age=3600, x-content-type-options nosniff; sin access-control-allow-origin
  it('206 con bytes=a-b, bytes=a- y bytes=-n y Content-Range correcto', …);   // cuerpo exacto comparando Uint8Array.slice
  it('206 recortado cuando el final supera el tamaño; 416 con Content-Range bytes */size cuando no es satisfacible', …);
  it('un rango que cruza trozos devuelve los bytes correctos', …);   // objeto de 2*C+100 bytes con patrón (i % 251); rango C-1..2*C+5
  it('HEAD devuelve cabeceras y cuerpo vacío sin leer trozos', …);  // reads.length === 0, heads === 1
});
describe('handle — caché', () => {
  it('el segundo acceso al mismo rango no toca el bucket y los metadatos se cachean', …);   // tras await Promise.all(env.pending): reads.length igual, heads igual, cache.keys() contiene `/_c/<key>/0` y `/_m/<key>`; las entradas cacheadas llevan cache-control public, max-age=2592000, immutable
  it('la clave de caché no incluye el token', …);   // dos URL con exp distintos comparten entradas
  it('cancelar el consumidor tras el primer trozo no lee los demás', …);   // objeto 3*C; bytes=0-; leer una vez con reader.read() y reader.cancel(); reads.length === 1
  it('un 5xx del bucket responde 502 con no-store y no cachea', …);   // failing = true; cache.keys().length === 0
});
describe('handle — CORS', () => {
  it('refleja el Origin permitido con Vary y omite los demás', …);   // https://demo.aulasvirtuales.cloud → allow-origin + vary; https://evil.example → ninguna cabecera CORS
});
```

- [ ] **Step 3: Ejecutar y ver que falla**

Run: `cd media-worker && pnpm test handler`
Expected: FAIL (módulos inexistentes).

- [ ] **Step 4: Implementar `src/handler.ts`**

Orden: método → ruta (`/v/` + resto; `decodeURIComponent` no necesario: la clave no lleva caracteres reservados) → `KEY_PATTERN`, `exp` (`/^\d{1,12}$/`), `sig` (`/^[0-9a-f]{64}$/`) → `verify` → metadatos (`/_m/` en caché como JSON, si no `bucket.head`, 404 si `null`, `waitUntil(cache.put)`) → `parseRange` → cabeceras → `HEAD` sin cuerpo → cuerpo `new ReadableStream({ pull })` que recorre `chunkPlan` (para `full`: `0..size-1`), y por trozo: `cache.match(chunkUrl)` → si no, `bucket.getRange(offset, length)` (`null` → `error()` del stream), `waitUntil(cache.put(chunkUrl, new Response(buf.slice(0), {headers:{'cache-control':'public, max-age=2592000, immutable'}})))`, `controller.enqueue(new Uint8Array(buf, sliceStart, sliceEnd - sliceStart))`; `cancel()` corta el recorrido. Errores del bucket **antes** de empezar el cuerpo (en `head`) → 502 `no-store`; dentro del stream → `controller.error`. La clave de caché es `origin + '/_c/' + key + '/' + index` con `origin = new URL(request.url).origin`.

- [ ] **Step 5: Ejecutar y ver que pasa**

Run: `cd media-worker && pnpm test`
Expected: PASS (todas).

- [ ] **Step 6: Commit**

```bash
git add media-worker/src media-worker/test
git commit -m "feat(media-worker): manejador con token, Range y caché por trozos"
```

---

### Task 4: Entrada del Worker, adaptadores y configuración de despliegue

**Files:**
- Create: `media-worker/src/index.ts`, `media-worker/wrangler.jsonc`, `media-worker/worker-configuration.d.ts` (generado), `media-worker/README.md`

**Interfaces:**
- Consumes: Task 3 (`handle`, `BucketLike`, `CacheLike`, `HandlerEnv`).
- Produces: Worker desplegable `aulasvirtuales-media`; `Env { BUCKET: R2Bucket; MEDIA_SIGNING_KEY: string; ALLOWED_ORIGIN_SUFFIX: string }`.

- [ ] **Step 1: Escribir `wrangler.jsonc`**

`name: "aulasvirtuales-media"`, `main: "src/index.ts"`, `compatibility_date: "2026-09-01"`, `workers_dev: false`, `preview_urls: false`, `r2_buckets: [{ binding: "BUCKET", bucket_name: "aulasvirtualescloud" }]`, `vars: { ALLOWED_ORIGIN_SUFFIX: ".aulasvirtuales.cloud" }`, `routes: [{ pattern: "media.aulasvirtuales.cloud", custom_domain: true }, { pattern: "media.aulasvirtuales.cloud/*", zone_name: "aulasvirtuales.cloud" }]`, con el comentario de `wrangler.admin.jsonc` sobre por qué hacen falta las dos rutas. Secreto `MEDIA_SIGNING_KEY` (no en `vars`).

- [ ] **Step 2: Generar los tipos y escribir `src/index.ts`**

Run: `cd media-worker && pnpm types`
Expected: `worker-configuration.d.ts` con `interface Env` que declara `BUCKET: R2Bucket`, `ALLOWED_ORIGIN_SUFFIX: string`.

`index.ts`: `export default { async fetch(request, env: Env, ctx: ExecutionContext) { return handle(request, { signingKey: env.MEDIA_SIGNING_KEY ?? '', allowedOriginSuffix: env.ALLOWED_ORIGIN_SUFFIX, bucket: r2Bucket(env.BUCKET), cache: edgeCache(caches.default), waitUntil: (p) => ctx.waitUntil(p), now: () => Math.floor(Date.now() / 1000) }); } }` con `r2Bucket(b: R2Bucket): BucketLike` (`head` → `{ size: o.size, etag: o.httpEtag, contentType: o.httpMetadata?.contentType ?? 'application/octet-stream' }`; `getRange` → `b.get(key, { range: { offset, length } })` y `arrayBuffer()`, `null` si no hay objeto) y `edgeCache(c: Cache): CacheLike` (`match(url)` → `c.match(new Request(url))`; `put(url, r)` → `c.put(new Request(url), r)`). Si `MEDIA_SIGNING_KEY` está vacío, responde 503 con `no-store` sin llamar a `handle` (Worker desplegado sin secreto).

- [ ] **Step 3: Comprobar tipos, pruebas y empaquetado**

Run: `cd media-worker && pnpm typecheck && pnpm test && pnpm dry-run`
Expected: `tsc` sin errores; pruebas en verde; `dist/index.js` generado por el `--dry-run` sin pedir credenciales.

- [ ] **Step 4: README del paquete**

`media-worker/README.md`: qué es, variables (`MEDIA_SIGNING_KEY` secreto, `ALLOWED_ORIGIN_SUFFIX`), comandos (`pnpm install`, `pnpm test`, `pnpm wrangler secret put MEDIA_SIGNING_KEY`, `pnpm deploy`), formato de URL y del token, y el `curl` de comprobación (200/206 con `cf-cache-status`).

- [ ] **Step 5: Commit**

```bash
git add media-worker
git commit -m "feat(media-worker): entrada del Worker, binding R2, Cache API y wrangler.jsonc"
```

---

### Task 5: Backend — `EdgeDeliveryProperties`, `EdgeUrlSigner` y `Assets.streamUrl`

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/EdgeDeliveryProperties.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/EdgeUrlSigner.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/Assets.java` (dos métodos nuevos)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetService.java` (constructor + `streamUrl` + `edgeDeliveryActive`)
- Modify: `backend/src/main/resources/application.yml` (bloque `app.storage.edge`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/EdgeUrlSignerTest.java`, `EdgeDeliveryPropertiesTest.java`, `AssetStreamUrlTest.java`; Modify `ApplicationYmlBindingTest.java`
- Modify: dobles de `Assets` en pruebas que lo implementen a mano (buscar con `grep -rl "implements Assets" backend/src/test`): añadir los dos métodos.

**Interfaces:**
- Produces: `record EdgeDeliveryProperties(String baseUrl, String signingKey, @DefaultValue("PT1H") Duration ttl)` con `@ConfigurationProperties("app.storage.edge")` y `boolean enabled()` (ambas no vacías); el constructor compacto lanza `IllegalArgumentException` si `baseUrl` no está vacía y no es `https://host[:puerto]` sin ruta, query ni credenciales (`http://localhost` y `http://127.0.0.1` permitidos).
- Produces: `final class EdgeUrlSigner` con `static String sign(String secret, String key, long exp)` (hex minúsculas, HMAC-SHA256 de `"v1\n" + key + "\n" + exp` en UTF-8) y `static String url(String baseUrl, String secret, String key, Instant expiresAt)` → `base + "/v/" + key + "?exp=" + exp + "&sig=" + sig` (base sin barra final).
- Produces en `Assets`: `String streamUrl(UUID assetId, Duration ttl)` (404 si no existe o no es `COURSE_VIDEO`; 409 `CONFLICT` si no está `READY`; borde si `enabled()`, si no `downloadUrl(assetId, true, ttl)`) y `boolean edgeDeliveryActive()`.

- [ ] **Step 1: Escribir las pruebas unitarias**

`EdgeUrlSignerTest`: `signMatchesTheSharedVector` (vector de Global Constraints), `urlCarriesKeyExpAndSig` (`url("https://media.test/", "test-signing-key", KEY, Instant.ofEpochSecond(1760000000))` = `"https://media.test/v/" + KEY + "?exp=1760000000&sig=" + SIG`).
`EdgeDeliveryPropertiesTest`: `disabledWhenEitherValueIsBlank` (`("", "k")`, `("https://m", "")`, `(null, null)` → `enabled()` false; `ttl` por defecto `PT1H` cuando se construye con `null`), `rejectsNonHttpsOrPathOrUserinfo` (`"http://media.test"`, `"https://media.test/v"`, `"https://u:p@media.test"`, `"media.test"` → `IllegalArgumentException`; `"http://localhost:8787"` aceptada).
`AssetStreamUrlTest` (Mockito, sin Spring; `AssetRepository` mock con `findById`; `ObjectStorage` mock con `presignGet(key, ttl, disposition)` → `"presigned://" + key`): `fallsBackToPresignedInlineWhenEdgeIsOff`, `signsAnEdgeUrlWhenEdgeIsOn` (empieza por `https://media.test/v/<key>?exp=` y el `exp` está entre `now+3600±5`), `rejectsNonVideoAssets` (purpose `COURSE_MATERIAL` → `DomainException` `NOT_FOUND`), `rejectsPendingAssets` (`CONFLICT`), `edgeDeliveryActiveFollowsTheProperties`.
`ApplicationYmlBindingTest`: añadir `EdgeDeliveryProperties.class` a `@EnableConfigurationProperties` y afirmar `enabled()` false y `ttl()` = `PT1H` con el yml por defecto.

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest='EdgeUrlSignerTest,EdgeDeliveryPropertiesTest,AssetStreamUrlTest,ApplicationYmlBindingTest'`
Expected: error de compilación (clases inexistentes).

- [ ] **Step 3: Implementar**

`application.yml` bajo `app.storage`: `edge: { base-url: ${MEDIA_EDGE_BASE_URL:}, signing-key: ${MEDIA_EDGE_SIGNING_KEY:}, ttl: ${MEDIA_EDGE_TTL:PT1H} }`. `AssetService` recibe `EdgeDeliveryProperties edge` por constructor. `streamUrl`: `@Transactional(readOnly = true)`; `Instant expiresAt = Instant.now().plus(ttl).truncatedTo(SECONDS)`. `toString` de `EdgeDeliveryProperties` enmascara la clave (como `StorageProperties`).

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='EdgeUrlSignerTest,EdgeDeliveryPropertiesTest,AssetStreamUrlTest,ApplicationYmlBindingTest'`
Expected: PASS. Después `./mvnw -q test-compile` sin errores (dobles de `Assets` actualizados).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/storage backend/src/main/resources/application.yml backend/src/test/java/cloud/aulasvirtuales/lms/storage
git commit -m "feat(storage): firma HMAC y URL de entrega por el borde para vídeos S3"
```

---

### Task 6: Backend — `playback` usa `streamUrl` y la institución reserva `media`

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java:465-480` (rama S3 de `playback`)
- Modify: `backend/src/main/resources/application.yml:125` (`reserved-slugs` + `media`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoEdgePlaybackFlowTest.java` (nuevo), `backend/src/test/java/cloud/aulasvirtuales/lms/tenancy/internal/SlugPolicyTest.java` (caso `media`), y comprobar que `S3VideoPlaybackFlowTest` sigue en verde sin cambios.

**Interfaces:**
- Consumes: Task 5 (`Assets.streamUrl`).

- [ ] **Step 1: Escribir las pruebas**

`S3VideoEdgePlaybackFlowTest extends MaterialFlowSupport` con `@Import(MaterialFlowSupport.MemoryStorage.class)` y `@TestPropertySource(properties = {"app.storage.edge.base-url=https://media.test", "app.storage.edge.signing-key=test-signing-key"})`:
- `playbackUrlPointsToTheEdgeWithAValidSignature`: publicar sección e ítem S3; `GET playback` como `student` → `$.type == "file"`, `$.url` empieza por `"https://media.test/v/" + key(assetId) + "?exp="`; extraer `exp` y `sig` de la query y afirmar `sig == EdgeUrlSigner.sign("test-signing-key", key(assetId), exp)` y `exp` entre `now+3600±60`; `$.expiresAt` = `Instant.ofEpochSecond(exp)`.
- `visibilityRulesAreUnchangedOnTheEdge`: ítem en borrador → 404 para `student`, 200 para `teacher`; `outsider` → 403.
`SlugPolicyTest`: añadir `"media"` a la lista reservada del constructor de la prueba y al bucle de rechazados. `ApplicationYmlBindingTest`: añadir `cloud.aulasvirtuales.lms.tenancy.TenancyProperties.class` a `@EnableConfigurationProperties` y afirmar que `reservedSlugs()` contiene `"media"` y `"s3"`.

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest='S3VideoEdgePlaybackFlowTest'`
Expected: FAIL (`$.url` empieza por `memory://get/`).

- [ ] **Step 3: Implementar**

En `playback`: sustituir `assets.downloadUrl(v.assetId(), true, S3_PLAYBACK_TTL)` por `assets.streamUrl(v.assetId(), S3_PLAYBACK_TTL)`; el comentario de la rama cita ADR-0028 y la spec de entrega por el borde. `reserved-slugs`: añadir `media` al final de la lista.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='S3VideoEdgePlaybackFlowTest,S3VideoPlaybackFlowTest,SlugPolicyTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main backend/src/test
git commit -m "feat(material): la reproducción S3 firma la URL del borde cuando está configurado; slug media reservado"
```

---

### Task 7: Backend — informe de reproducción (`POST …/playback/report`)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java` (extraer `visibleVideoItem(UUID)` de `playback`; nuevo `reportPlayback`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialRequests.java` (record `PlaybackReport`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java` (endpoint)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/PlaybackReportFlowTest.java`

**Interfaces:**
- Produces: `record PlaybackReport(@Min(0) @Max(600_000) int startupMs, @Min(0) @Max(1000) int stalls, @Min(0) @Max(86_400) int playedSeconds)`; `MaterialService.reportPlayback(UUID itemId, int startupMs, int stalls, int playedSeconds)`; `POST /api/tenant/items/{itemId}/playback/report` → 204.
- Consumes: `MeterRegistry` (bean de actuator) inyectado en `MaterialService`; `Assets.edgeDeliveryActive()` (Task 5) para la etiqueta `delivery`.

- [ ] **Step 1: Escribir la prueba**

`PlaybackReportFlowTest extends MaterialFlowSupport` (`@Import(MemoryStorage.class)`, `@Autowired MeterRegistry registry`):
- `recordsAReportForAVisibleS3Video`: ítem S3 publicado; `POST` como `student` con `{"startupMs":850,"stalls":2,"playedSeconds":120}` → 204; `registry.counter("video.playback.reports", "delivery", "presigned").count()` sube en 1; `registry.counter("video.playback.stalls", "delivery", "presigned").count()` sube en 2; `registry.summary("video.playback.startup.ms", "delivery", "presigned").max()` ≥ 850.
- `teachersMayReportOnDraftsStudentsMayNot`: ítem S3 en borrador → `teacher` 204, `student` 404.
- `rejectsNonS3VideosOutOfRangeValuesAndOutsiders`: ítem de YouTube → 404; `startupMs: -1` → 422 (`VALIDATION`); `stalls: 1001` → 422; `outsider` → 403.

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest='PlaybackReportFlowTest'`
Expected: FAIL (404 en la ruta).

- [ ] **Step 3: Implementar**

`visibleVideoItem(UUID itemId)` devuelve `record VisibleVideo(CourseItem item, VideoView video)` aplicando exactamente las comprobaciones actuales de `playback` (tipo VIDEO, `requireView`, vivos si no edita, vídeo existente); `playback` lo usa. `reportPlayback`: `@Transactional(readOnly = true)`; `visibleVideoItem`; si `video.provider() != S3` → `NOT_FOUND`; `delivery = assets.edgeDeliveryActive() ? "edge" : "presigned"`; `log.info("video.playback tenant={} item={} video={} delivery={} startupMs={} stalls={} playedSeconds={}", TenantContext.require(), …)`; contador, resumen y contador de stalls (`increment(stalls)`). Controlador: `@PostMapping("/items/{itemId}/playback/report") @ResponseStatus(NO_CONTENT)` con `@Valid @RequestBody PlaybackReport`.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='PlaybackReportFlowTest,S3VideoPlaybackFlowTest,VideoPlaybackFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main backend/src/test
git commit -m "feat(material): informe de arranque y cortes de la reproducción de vídeo S3"
```

---

### Task 8: Backend — línea de arranque y configuración de despliegue

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/EdgeDeliveryStartupLogger.java`
- Modify: `infra/.env.example` (bloque S3: `MEDIA_EDGE_BASE_URL=`, `MEDIA_EDGE_SIGNING_KEY=` comentados con su propósito), `infra/docker-compose.api.yml` (servicio `app` y `platform-app`: `MEDIA_EDGE_BASE_URL: ${MEDIA_EDGE_BASE_URL:-}`, `MEDIA_EDGE_SIGNING_KEY: ${MEDIA_EDGE_SIGNING_KEY:-}`), `infra/docker-compose.prod.yml` (idem si declara el entorno de `app` explícitamente)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/EdgeDeliveryStartupLoggerTest.java`

**Interfaces:**
- Consumes: `EdgeDeliveryProperties` (Task 5).

- [ ] **Step 1: Escribir la prueba**

`EdgeDeliveryStartupLoggerTest`: con un `ListAppender` de Logback sobre el logger de la clase, `logsActiveWithTheBaseUrl` (`new EdgeDeliveryStartupLogger(props("https://media.test", "k")).onReady()` → un INFO que contiene `"activa"` y `"https://media.test"` y **no** contiene `"k"`), `logsInactiveWhenOff` (contiene `"inactiva"`).

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest='EdgeDeliveryStartupLoggerTest'`
Expected: error de compilación.

- [ ] **Step 3: Implementar**

`@Component` con `@EventListener(ApplicationReadyEvent.class) public void onReady()`: `log.info("Entrega de vídeo por el borde activa en {}", base)` o `log.info("Entrega de vídeo por el borde inactiva (GET prefirmado)")`. Añadir las variables de entorno a `.env.example` y a los compose.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd backend && ./mvnw -q test -Dtest='EdgeDeliveryStartupLoggerTest' && docker compose -f infra/docker-compose.api.yml config -q`
Expected: PASS; `config -q` sin errores (las variables obligatorias se pasan por entorno vacío en la comprobación: `PROXY_TOKEN=x DB_PASSWORD=x … docker compose … config -q` o se omite si el compose exige demasiadas; en ese caso, revisión manual del YAML).

- [ ] **Step 5: Commit**

```bash
git add backend/src infra
git commit -m "feat(storage): aviso de arranque y variables de entorno de la entrega por el borde"
```

---

### Task 9: Frontend — `PlaybackMeter` y el evento `report` de `NativeVideo`

**Files:**
- Create: `frontend/src/lib/material/playback-meter.ts`
- Modify: `frontend/src/components/ui/native-video.tsx` (eventos `play`, `playing`, `waiting`, `ended`; emisión única)
- Test: `frontend/src/lib/material/playback-meter.test.ts`, `frontend/src/components/ui/__tests__/native-video-report.test.tsx`

**Interfaces:**
- Produces: `interface PlaybackReport { startupMs: number; stalls: number; playedSeconds: number }`; `class PlaybackMeter { onPlay(nowMs: number): void; onPlaying(nowMs: number): void; onWaiting(): void; onTimeUpdate(timeSeconds: number): void; report(): PlaybackReport | null }` (`null` si nunca hubo `play`; `startupMs` = primer `playing` − primer `play`, 0 si no hubo `playing`; `stalls` = `waiting` tras el primer `playing`; `playedSeconds` = suma redondeada de deltas `0 < dt ≤ 2.5` entre `timeupdate`, acotada a 86 400).
- Produces en `NativeVideo`: `onPlayback` acepta también `{ type: 'report'; startupMs; stalls; playedSeconds }`, emitido **una sola vez por montaje** en `ended` o al desmontar, solo si `report() !== null`.

- [ ] **Step 1: Escribir las pruebas**

`playback-meter.test.ts`: `reportsNullWithoutPlay`; `measuresStartupFromPlayToFirstPlaying` (`onPlay(1000)`, `onPlaying(1850)` → `startupMs 850`); `countsStallsOnlyAfterFirstPlaying` (`onWaiting()` antes de `onPlaying` no cuenta; dos después → `stalls 2`); `sumsPlayedSecondsIgnoringSeeks` (`onTimeUpdate(0, 1, 2, 30, 31)` → `playedSeconds 3`); `startupIsZeroWithoutPlaying`; `capsPlayedSeconds` (bucle hasta superar 86 400 → 86 400).
`native-video-report.test.tsx` (mismo estilo que `native-video-progress.test.tsx`, con `vi.useFakeTimers()` y `vi.setSystemTime` para `play`/`playing`): `emitsOneReportOnEnded` (`fireEvent.play`, avanzar 500 ms, `fireEvent.playing`, `fireEvent.waiting`, `fireEvent.ended` → `onPlayback` llamada con `{ type: 'report', startupMs: 500, stalls: 1, playedSeconds: 0 }`, y una segunda `ended` no repite); `emitsOnUnmountWhenPlayed` (`play` + `playing` + `unmount()` → un `report`); `noReportWithoutPlay` (`unmount()` sin eventos → ninguna llamada de tipo `report`).

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd frontend && pnpm vitest run src/lib/material/playback-meter.test.ts src/components/ui/__tests__/native-video-report.test.tsx`
Expected: FAIL.

- [ ] **Step 3: Implementar**

`PlaybackMeter` puro (sin DOM). En `NativeVideo`: `const meter = useRef(new PlaybackMeter())`, `const reported = useRef(false)`, `const latestOnPlayback = useRef(onPlayback)` actualizado en cada render; `emitReport()` llama a `latestOnPlayback.current` con el `report()` si no es `null` y marca `reported`; `onPlay={() => meter.current.onPlay(Date.now())}`, `onPlaying`, `onWaiting`, `onEnded` (mantiene `emit('stop')` y añade `emitReport()`), `onTimeUpdate` también alimenta `meter.onTimeUpdate(el.currentTime)`; `useEffect(() => () => emitReport(), [])` para el desmontaje.

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/material src/components/ui/__tests__`
Expected: PASS (las pruebas existentes de `native-video-progress` siguen en verde).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material/playback-meter.ts frontend/src/lib/material/playback-meter.test.ts frontend/src/components/ui/native-video.tsx frontend/src/components/ui/__tests__/native-video-report.test.tsx
git commit -m "feat(video): el reproductor nativo mide arranque y cortes y lo emite una vez"
```

---

### Task 10: Frontend — envío del informe y CSP

**Files:**
- Modify: `frontend/src/lib/material/playback.ts` (función `sendPlaybackReport`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/video-player.tsx` (manejar `type === 'report'`)
- Modify: `frontend/wrangler.jsonc`, `frontend/wrangler.admin.jsonc` (`STORAGE_ORIGINS` + `https://media.aulasvirtuales.cloud`)
- Modify: `frontend/README.md` (§Variables de entorno: `STORAGE_ORIGINS` debe incluir el origen del borde cuando exista)
- Test: `frontend/src/app/tenant/(app)/courses/[id]/content/video-player.test.tsx` (caso nuevo), `frontend/src/proxy.test.ts` (caso nuevo)

**Interfaces:**
- Consumes: Task 9 (`PlaybackReport`, evento `report`).
- Produces: `sendPlaybackReport(itemId: string, report: PlaybackReport): Promise<void>` → `apiFetch(`tenant/items/${encodeURIComponent(itemId)}/playback/report`, { method: 'POST', body: report, keepalive: true, redirectOn401: false })`, errores tragados.

- [ ] **Step 1: Escribir las pruebas**

`video-player.test.tsx`: `sendsOnePlaybackReportWithKeepalive`: render `VideoPlayer` S3 con `courseId`; en el `<video>`: `fireEvent.play`, `fireEvent.playing`, `fireEvent.ended`; `await waitFor(() => expect(calls.some((u) => u.endsWith('/items/i1/playback/report'))).toBe(true))`; la llamada a `fetch` correspondiente lleva `method: 'POST'` y `keepalive: true` (capturar `init` en el mock); un fallo (`Response` 500 en esa ruta) no muestra ninguna alerta.
`proxy.test.ts`: `addsEveryStorageOriginIncludingTheEdgeToMediaSrc`: `STORAGE_ORIGINS = 'https://s3.example https://media.example'` → `media-src 'self' https://s3.example https://media.example;` y `connect-src` con ambos.

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/video-player.test.tsx" src/proxy.test.ts`
Expected: FAIL en el caso nuevo del reproductor (la CSP ya pasa: es configuración).

- [ ] **Step 3: Implementar**

En `VideoPlayer`, `onPlayback={(e) => e.type === 'report' ? void sendPlaybackReport(itemId, e) : e.type === 'tick' ? beacon.onTick(e.time, e.duration) : beacon.onStop(e.time)}` (el informe no depende de `tracked`: también la vista previa del docente). `STORAGE_ORIGINS` en los dos `wrangler*.jsonc`.

- [ ] **Step 4: Ejecutar, lint y tipos**

Run: `cd frontend && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content" src/proxy.test.ts && pnpm lint && pnpm typecheck`
Expected: PASS; `eslint` y `tsc` limpios. (Si el `package.json` no define `typecheck`, usar `pnpm exec tsc --noEmit`.)

- [ ] **Step 5: Commit**

```bash
git add frontend
git commit -m "feat(video): envío del informe de reproducción y origen del borde en la CSP"
```

---

### Task 11: Frontend — latido de progreso cada 30 s

**Files:**
- Modify: `frontend/src/lib/progress/tracker.ts` (valor por defecto de `flushAt`)
- Test: `frontend/src/lib/progress/tracker.test.ts` (o el archivo de pruebas existente del tracker: `grep -rl "ProgressTracker" frontend/src --include=*.test.ts`)

**Interfaces:**
- Produces: `new ProgressTracker(send)` envía al acumular **30 s** reproducidos (antes 15); el tope del servidor es `min(30, 2·transcurrido + 2)` s por latido (`ProgressPolicy.MAX_BEAT_SECONDS = 30`), así que un latido de 30 s tras 30 s reales sigue contando entero.

- [ ] **Step 1: Escribir la prueba**

`flushesEveryThirtySecondsByDefault`: `tick(0)`, luego `tick` de 1 en 1 hasta 29 → `send` no llamada; `tick(30)` → una llamada con `deltaSeconds: 30` y `position: 30`. Mantener (o ajustar a 30) cualquier prueba existente que fije 15 como valor por defecto; las que pasan `flushAt` explícito no cambian.

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd frontend && pnpm vitest run src/lib/progress`
Expected: FAIL (envía a los 15 s).

- [ ] **Step 3: Implementar**

`constructor(private readonly send: (b: Beat) => void, private readonly flushAt = 30)` y actualizar el comentario de la clase y el de `useProgressBeacon` si cita los 15 s. En `memory/decisions/0050-progreso-del-estudiante-latido-y-servidor.md` añadir una línea «Actualización 2026-10-15: el cliente acumula 30 s por latido (antes 15) para reducir a la mitad las peticiones; el tope del servidor no cambia».

- [ ] **Step 4: Ejecutar y ver que pasa**

Run: `cd frontend && pnpm vitest run src/lib/progress`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/progress memory/decisions/0050-progreso-del-estudiante-latido-y-servidor.md
git commit -m "perf(progreso): latido cada 30 s en lugar de 15 (mitad de peticiones al backend)"
```

---

### Task 12: Documentación, memoria y verificación completa

**Files:**
- Modify: `docs/deploy.md` (nueva §22 «Vídeo S3 por el borde de Cloudflare (Worker `aulasvirtuales-media`)»: 22.1 generar la clave; 22.2 desplegar el Worker; 22.3 variables del backend y recreación de `app`; 22.4 `STORAGE_ORIGINS` y redespliegue de los Workers; 22.5 comprobaciones con `curl` (200/206, `cf-cache-status`, 400, 403) y la línea de arranque; 22.6 rollback y límites: caché 30 días de objetos borrados inalcanzable, rotación de clave, el informe de reproducción solo en registro)
- Modify: `README.md` (raíz: mencionar `media-worker/`), `.github`/CI si existiera (no existe: omitir)
- Create: `memory/decisions/0065-video-s3-entrega-por-el-borde.md` (ADR: contexto, decisión, consecuencias, alternativas descartadas: dominio público de R2, `fetch` con `cacheEverything`; enmienda a [[0028-video-s3-por-defecto-bunny-con-permiso]])
- Modify: `memory/decisions/README.md` (línea del ADR-0065), `memory/context/estado-actual.md` (entrada nueva con rama, estado y pendientes de despliegue; campo `actualizado`), `memory/knowledge/aprendizajes.md` (lecciones de la implementación), `memory/tasks/backlog.md` (sección «Vídeo S3 por el borde: fuera de alcance»: guarda `s3.` en el Worker, panel de métricas, TTL del token ligado a la duración, subproyecto 2)
- Modify: `memory/00-index.md` (enlace al ADR y a las specs en la línea de vídeo)

- [ ] **Step 1: Escribir §22 de `docs/deploy.md`, el ADR y las notas de memoria**

Las notas usan las properties (`tipo`, `estado`, `fecha`, `tags`) y wikilinks `[[ ]]` como el resto del vault.

- [ ] **Step 2: Verificación completa**

Run: `cd media-worker && pnpm typecheck && pnpm test`
Expected: PASS.
Run: `cd frontend && pnpm vitest run && pnpm lint && pnpm exec tsc --noEmit`
Expected: PASS, 0 errores.
Run: `cd backend && ./mvnw -q verify`
Expected: salida 0; anotar número de pruebas y clases de `target/surefire-reports` en [[estado-actual]].

- [ ] **Step 3: Commit**

```bash
git add docs README.md memory
git commit -m "docs(video): despliegue del Worker de entrega, ADR-0065 y memoria"
```
