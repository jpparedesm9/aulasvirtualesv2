# Almacenamiento independiente del proveedor Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ninguna pieza de la plataforma depende de funciones exclusivas de Cloudflare R2: cambiar de almacén S3 es configuración (portal + un secreto por Worker), y una batería de contrato dice si un proveedor sirve antes de usarlo.

**Architecture:** Los Workers de vídeo y de SCORM dejan el binding de R2 y leen el bucket por API S3 firmada (SigV4) con una clave de solo lectura que llega en un secreto JSON `STORAGE_S3`. El Worker de vídeo sirve además los archivos públicos en `s3.aulasvirtuales.cloud`. El backend gana un sondeo de capacidades que condiciona «Guardar» y una batería de contrato sobre `S3ObjectStorage` que corre contra MinIO en la CI y contra un bucket real a demanda. RealtimeKit deja de exigir su bandeja R2.

**Tech Stack:** Cloudflare Workers (TypeScript, Vitest 5, wrangler 4, `aws4fetch`), Spring Boot 4.1 / Java 21 (AWS SDK v2, `java.net.http.HttpClient`, Testcontainers con MinIO), Next.js + next-intl, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-07-almacenamiento-independiente-del-proveedor-diseno.md` (aprobado 2026-12-07).

## Global Constraints

- Todo comentario de código en **inglés**, formato Natural Docs (`Class:` / `Function:` / `Parameters:` / `Returns:` / `Throws:`, sin `@param`); si se toca un archivo con comentarios en español, se traducen. Textos de UI, mensajes de error, claves i18n y la memoria Obsidian, en español.
- Primero la prueba, después el código. Pruebas nuevas en el mismo paquete que lo que prueban.
- Las claves de ajuste **no se renombran**: siguen siendo `storage.r2.*` (el cifrado de los secretos usa el nombre como dato autenticado). **Sin migración Flyway.**
- Ninguna rama «si es R2…» en código de aplicación. Un solo camino de lectura en los Workers: API S3.
- Nunca registrar ni devolver credenciales ni el contenido de `STORAGE_S3`; los mensajes de error llevan paso y estado HTTP, nada más.
- Un objeto fuera de `t/<uuid>/pub/<año>/<uuid>` jamás se sirve sin token. El backend no transporta bytes de entrega.
- Versiones de dependencias fijadas exactas (como el resto de `package.json`); Node 24 (`nvm use 24`); suites con locale UTF-8.
- Imagen de MinIO: una etiqueta `RELEASE.*` fija, la misma en Testcontainers y en la CI; comprobar con `docker pull` que existe.
- Trabajo directo a `main`, un commit por tarea. **No hacer `git push`, no empujar etiquetas, no desplegar, no ejecutar `wrangler secret put` ni llamar a un bucket real** sin la orden expresa del usuario. La tarea 11 es manual y del usuario.

## Review Focus

1. **Secreto `STORAGE_S3` ausente, mal formado o incompleto** (JSON roto, falta un campo, endpoint sin `https://`): el Worker responde `503` `no-store`, sin excepción y sin ninguna petición al almacén (T1, T3).
2. **El almacén responde `403`, `500` o se cae:** `502` `no-store` y nada se guarda en caché; solo `404` es «no existe» (T1, T3).
3. **El almacén ignora `Range`** (devuelve `200` con el objeto entero) o devuelve menos bytes: error, nunca un vídeo corrupto servido o cacheado (T1).
4. **Peticiones al host público fuera de `pub/`:** `prv/`, claves de SCORM, `..` literal o codificado (`%2e%2e`), barras dobles, mayúsculas en el uuid: `404` con **cero** lecturas del bucket (T2).
5. **Guardar con un almacén que no pasa el sondeo** (credenciales malas, bucket inexistente): no se guarda nada, la configuración anterior sigue vigente, el mensaje nombra el paso, los objetos de prueba se borran y la credencial no aparece en la respuesta; **vaciar** la configuración sigue siendo posible (T6).

---

### Task 1: `media-worker` lee por API S3

**Files:**
- Create: `media-worker/src/storage-config.ts`, `media-worker/src/s3-bucket.ts`
- Modify: `media-worker/src/index.ts`, `media-worker/wrangler.jsonc` (quitar `r2_buckets`), `media-worker/package.json` (dependencia `aws4fetch`), `media-worker/worker-configuration.d.ts` (regenerar con `pnpm types`), `media-worker/README.md`
- Test: `media-worker/test/storage-config.test.ts`, `media-worker/test/s3-bucket.test.ts`, `media-worker/test/s3-bucket.integration.test.ts`, `media-worker/test/index.test.ts`

**Interfaces:**
- Consumes: `BucketLike`, `ObjectMeta` de `media-worker/src/types.ts` (sin cambios).
- Produces:
  - `interface S3Config { endpoint: string; region: string; bucket: string; accessKeyId: string; secretAccessKey: string; pathStyle: boolean }`
  - `parseStorageConfig(raw: string | undefined): S3Config | null`
  - `encodeKey(key: string): string`
  - `objectUrl(config: S3Config, key: string): string`
  - `s3Bucket(config: S3Config, fetcher?: typeof fetch): BucketLike`
  - Secreto del Worker: `STORAGE_S3` (JSON con los seis campos de `S3Config`).

- [ ] **Step 1: Pruebas de `parseStorageConfig`, `encodeKey` y `objectUrl`** (`test/storage-config.test.ts`)

```ts
const OK = { endpoint: 'https://s3.bhs.io.cloud.ovh.net', region: 'bhs', bucket: 'aulas', accessKeyId: 'AK', secretAccessKey: 'SK', pathStyle: true };

it('acepta el JSON completo y quita la barra final del endpoint', () => {
  expect(parseStorageConfig(JSON.stringify({ ...OK, endpoint: OK.endpoint + '/' }))).toEqual(OK);
});
it.each([
  undefined, '', '   ', '{', '[]', 'null',
  JSON.stringify({ ...OK, endpoint: 'http://s3.example' }),      // https only
  JSON.stringify({ ...OK, endpoint: 'https://s3.example/path' }), // origin only, no path
  JSON.stringify({ ...OK, bucket: '' }),
  JSON.stringify({ ...OK, secretAccessKey: undefined }),
  JSON.stringify({ ...OK, pathStyle: 'yes' }),
])('devuelve null con %s', (raw) => { expect(parseStorageConfig(raw as string | undefined)).toBeNull(); });

it('codifica cada segmento con RFC 3986 estricto y conserva las barras', () => {
  expect(encodeKey("t/x/a b/c+d/(é)'!*.html")).toBe('t/x/a%20b/c%2Bd/%28%C3%A9%29%27%21%2A.html');
});
it('estilo de ruta y estilo de host virtual', () => {
  expect(objectUrl(OK, 'k/a b')).toBe('https://s3.bhs.io.cloud.ovh.net/aulas/k/a%20b');
  expect(objectUrl({ ...OK, pathStyle: false }, 'k')).toBe('https://aulas.s3.bhs.io.cloud.ovh.net/k');
});
```

- [ ] **Step 2: Ejecutar y ver que fallan.** Run: `cd media-worker && pnpm vitest run test/storage-config.test.ts` · Expected: FAIL (módulo inexistente).

- [ ] **Step 3: Implementar `media-worker/src/storage-config.ts`** con las cuatro exportaciones. `pathStyle` debe ser booleano; los demás, cadenas no vacías; `endpoint` es `https://` + host (+ puerto), sin ruta ni consulta. `http://` solo se admite si el host es `localhost` o `127.0.0.1` (pruebas contra MinIO).

- [ ] **Step 4: Pruebas del adaptador con `fetch` falso** (`test/s3-bucket.test.ts`). El falso registra `{ method, url, headers }` y devuelve la respuesta programada.

```ts
it('head: 200 → tamaño, ETag y tipo; pide HEAD a la URL del objeto, firmado', async () => {
  const f = fakeFetch(new Response(null, { status: 200, headers: { 'content-length': '10', etag: '"e1"', 'content-type': 'video/mp4' } }));
  expect(await s3Bucket(OK, f.fetch).head('t/a')).toEqual({ size: 10, etag: '"e1"', contentType: 'video/mp4' });
  expect(f.calls[0]).toMatchObject({ method: 'HEAD', url: 'https://s3.bhs.io.cloud.ovh.net/aulas/t/a' });
  expect(f.calls[0].headers.get('authorization')).toMatch(/^AWS4-HMAC-SHA256 Credential=AK\/\d{8}\/bhs\/s3\/aws4_request/);
});
it('head: sin content-type usa application/octet-stream; 404 → null', ...);
it.each([403, 500, 503])('head y getRange lanzan con %i (no es «no existe»)', ...);
it('getRange: envía Range: bytes=8-15 y devuelve los 8 bytes de un 206', ...);
it('getRange: 404 → null', ...);
it('getRange: un 200 (Range ignorado) lanza', ...);
it('getRange: un 206 con menos bytes de los pedidos lanza', ...);
it('la Authorization nunca contiene la clave secreta', ...);
```

- [ ] **Step 5: Ejecutar y ver que fallan.** Run: `pnpm vitest run test/s3-bucket.test.ts` · Expected: FAIL.

- [ ] **Step 6: Implementar `media-worker/src/s3-bucket.ts`.** `pnpm add aws4fetch` y fijar la versión exacta que resuelva. `new AwsClient({ accessKeyId, secretAccessKey, service: 's3', region })`, `client.sign(objectUrl(config, key), { method, headers })` y `fetcher(signedRequest)`. Firma en cabeceras, nunca en la URL. Consumir o cancelar el cuerpo de toda respuesta que no se devuelva.

- [ ] **Step 7: Prueba de integración contra un S3 real** (`test/s3-bucket.integration.test.ts`), con `describe.skipIf(!process.env.STORAGE_CONTRACT_ENDPOINT)`. Lee `STORAGE_CONTRACT_ENDPOINT`, `_REGION`, `_BUCKET`, `_ACCESS_KEY`, `_SECRET_KEY`, `_PATH_STYLE` (`true`/`false`). En `beforeAll` crea el bucket con un `PUT /<bucket>` firmado (ignora `409`) y sube bajo `_contract/<uuid>/` un objeto de 20 bytes con `content-type: video/mp4` en la clave `…/a b/c+d/(é).mp4`; en `afterAll` lo borra. Afirma: `head` devuelve tamaño 20 y `video/mp4`; `getRange(key, 5, 10)` devuelve exactamente los bytes 5..14; `head` de una clave inexistente es `null`.

- [ ] **Step 8: Cablear `index.ts` y `wrangler.jsonc`.** Borrar `r2Bucket`. Declarar `STORAGE_S3?: string` junto a `MEDIA_SIGNING_KEY`. `const storage = parseStorageConfig(env.STORAGE_S3)`; si `!env.MEDIA_SIGNING_KEY || !storage` → `503` con `cache-control: no-store`; si no, `bucket: s3Bucket(storage)`. Quitar `r2_buckets` del `wrangler.jsonc` y cambiar su comentario (secretos: `MEDIA_SIGNING_KEY` y `STORAGE_S3`). `pnpm types`. Antes, la prueba `test/index.test.ts` (falla primero): con `globalThis.fetch` sustituido por un espía, `worker.fetch(request, env, ctx)` devuelve `503` con `cache-control: no-store` y **cero** llamadas al espía en cada caso de `it.each`: sin `STORAGE_S3`, con `'{'`, con un JSON sin `bucket`, y con `STORAGE_S3` válido pero sin `MEDIA_SIGNING_KEY`.

- [ ] **Step 9: Verificar.** Run: `pnpm test && pnpm typecheck && pnpm dry-run` · Expected: todo PASS; el `dry-run` no lista ningún binding R2. Con MinIO local: `docker run -d --rm -p 9000:9000 -e MINIO_ROOT_USER=minio -e MINIO_ROOT_PASSWORD=minio12345 minio/minio:<etiqueta fija> server /data` y `STORAGE_CONTRACT_ENDPOINT=http://127.0.0.1:9000 STORAGE_CONTRACT_REGION=us-east-1 STORAGE_CONTRACT_BUCKET=contract STORAGE_CONTRACT_ACCESS_KEY=minio STORAGE_CONTRACT_SECRET_KEY=minio12345 STORAGE_CONTRACT_PATH_STYLE=true pnpm vitest run test/s3-bucket.integration.test.ts` · Expected: PASS.

- [ ] **Step 10: README y commit.** En `media-worker/README.md`: el Worker ya no usa binding; formato de `STORAGE_S3`; la clave es de solo lectura.

```bash
git add media-worker && git commit -m "feat(media-worker): read the bucket through the S3 API instead of the R2 binding"
```

### Task 2: Archivos públicos en `s3.aulasvirtuales.cloud`

**Files:**
- Create: `media-worker/src/public.ts`
- Modify: `media-worker/src/types.ts` (`HandlerEnv.publicHost`), `media-worker/src/handler.ts` (despacho por host), `media-worker/src/index.ts`, `media-worker/wrangler.jsonc`, `media-worker/test/fakes.ts`
- Test: `media-worker/test/public.test.ts`

**Interfaces:**
- Consumes: `BucketLike`, `CacheLike`, `HandlerEnv` (T1 no los cambia).
- Produces: `HandlerEnv.publicHost: string` (vacío = sin host público); `PUBLIC_KEY_PATTERN = /^t\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\/pub\/\d{4}\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/`; `handlePublic(request: Request, env: HandlerEnv): Promise<Response>`; var `PUBLIC_HOST`.

Valores fijos: tope `PUBLIC_MAX_BYTES = 32 * 1024 * 1024`; caché del borde `public, max-age=86400`; navegador `public, max-age=3600`; clave de caché `${origin}/_p/${key}`.

- [ ] **Step 1: Pruebas** (`test/public.test.ts`; `env()` de `fakes.ts` gana `publicHost: 's3.aulasvirtuales.cloud'`).

```ts
const PUB = 't/00000000-0000-0000-0000-000000000001/pub/2026/00000000-0000-0000-0000-000000000002';
const PH = 'https://s3.aulasvirtuales.cloud';

it('sirve un objeto público sin token, con sus cabeceras', async () => {
  const e = env(); e.bucket.put(PUB, pattern(100), 'image/png');
  const r = await handle(get(`${PH}/${PUB}`), e);
  expect(r.status).toBe(200);
  expect(r.headers.get('content-type')).toBe('image/png');
  expect(r.headers.get('cache-control')).toBe('public, max-age=3600');
  expect(r.headers.get('x-content-type-options')).toBe('nosniff');
  expect(r.headers.get('access-control-allow-origin')).toBe('*');
  expect(r.headers.get('content-security-policy')).toBe("default-src 'none'; sandbox");
  expect(sameBytes(await body(r), pattern(100))).toBe(true);
});
it('la segunda petición sale de la caché (/_p/) sin leer el bucket', ...);   // e.bucket.reads.length no crece
it('HEAD devuelve cabeceras y content-length sin cuerpo', ...);
it.each([
  `/${KEY}`,                                   // prv
  `/t/00000000-0000-0000-0000-000000000001/scorm/x/index.html`,
  `/${PUB}/../../prv/2026/x`, `/${PUB.replace('/pub/', '/pub/../prv/')}`,
  `/${PUB.replace('pub', '%70ub')}`, `/${PUB}%2e%2e`, `//${PUB}`, `/${PUB.toUpperCase()}`, `/${PUB}/`, '/', '/v/' + PUB,
])('404 sin tocar el bucket: %s', async (path) => {
  const e = env();
  expect((await handle(get(PH + path), e)).status).toBe(404);
  expect(e.bucket.heads + e.bucket.reads.length).toBe(0);
});
it('405 con POST; 404 si el objeto no existe; 404 si pesa más de 32 MiB; 502 no-store si el bucket falla', ...);
it('el host público no acepta /v/<clave> con token, y el host de media no sirve claves públicas sin token', ...);
```

- [ ] **Step 2: Ejecutar y ver que fallan.** Run: `pnpm vitest run test/public.test.ts` · Expected: FAIL.

- [ ] **Step 3: Implementar.** En `handle`: `if (env.publicHost && new URL(request.url).hostname === env.publicHost) return handlePublic(request, env);` antes de todo lo demás. `handlePublic`: la clave es `url.pathname.slice(1)` **tal cual llega** (sin decodificar); se valida con `PUBLIC_KEY_PATTERN` antes de cualquier lectura. Lee `head` y luego el objeto entero con `getRange(key, 0, size)`; guarda la respuesta en caché con `waitUntil`. La entrada de caché no lleva cabeceras por petición.

- [ ] **Step 4: `index.ts` y `wrangler.jsonc`.** `publicHost: env.PUBLIC_HOST ?? ''`. En `vars`: `"PUBLIC_HOST": "s3.aulasvirtuales.cloud"`. En `routes`, dos entradas más: `{ "pattern": "s3.aulasvirtuales.cloud", "custom_domain": true }` y `{ "pattern": "s3.aulasvirtuales.cloud/*", "zone_name": "aulasvirtuales.cloud" }`. `pnpm types`.

- [ ] **Step 5: Verificar y commit.** Run: `pnpm test && pnpm typecheck && pnpm dry-run` · Expected: PASS.

```bash
git add media-worker && git commit -m "feat(media-worker): serve public assets on the storage public host"
```

### Task 3: `scorm-worker` lee por API S3

**Files:**
- Create: `scorm-worker/src/storage-config.ts` (copia exacta del de T1), `scorm-worker/src/s3-bucket.ts`
- Modify: `scorm-worker/src/index.ts`, `scorm-worker/wrangler.jsonc`, `scorm-worker/package.json`, `scorm-worker/worker-configuration.d.ts`, `scorm-worker/README.md`
- Test: `scorm-worker/test/storage-config.test.ts` (copia del de T1), `scorm-worker/test/s3-bucket.test.ts`, `scorm-worker/test/s3-bucket.integration.test.ts`, `scorm-worker/test/index.test.ts`

**Interfaces:**
- Consumes: `BucketLike`, `ObjectHead`, `StoredObject`, `ByteRange` de `scorm-worker/src/types.ts` (sin cambios); el contrato de `storage-config.ts` de T1.
- Produces: `s3Bucket(config: S3Config, fetcher?: typeof fetch): BucketLike` con `head(key)` y `get(key, range?)`.

El adaptador se duplica a propósito (los dos Workers son paquetes separados, como ya pasa con `parseRange`). `storage-config.ts` y su prueba deben ser idénticos byte a byte a los de `media-worker`: la prueba `storage-config.test.ts` de **este** Worker añade un caso que lee `../../media-worker/src/storage-config.ts` y compara su texto con el propio (mismo patrón que `protocol.test.ts`).

- [ ] **Step 1: Pruebas del adaptador con `fetch` falso.**

```ts
it('get sin rango: 200 → cuerpo en streaming, size de content-length y ETag', ...);
it('get con rango {offset:4,length:6}: envía Range: bytes=4-9; con 206 y Content-Range "bytes 4-9/100" → size 100', ...);
it('get con rango: un 200 (Range ignorado) lanza', ...);
it('get y head: 404 → null; 403 y 500 lanzan', ...);
it('claves con espacios, +, paréntesis y Unicode se codifican por segmento', async () => {
  const f = fakeFetch(new Response('x', { status: 200, headers: { 'content-length': '1', etag: '"e"' } }));
  await s3Bucket(OK, f.fetch).get('t/x/scorm/p/Módulo 1/intro (v2)+a.html');
  expect(f.calls[0].url).toBe('https://s3.bhs.io.cloud.ovh.net/aulas/t/x/scorm/p/M%C3%B3dulo%201/intro%20%28v2%29%2Ba.html');
});
```

- [ ] **Step 2: Ejecutar y ver que fallan.** Run: `cd scorm-worker && pnpm vitest run test/s3-bucket.test.ts test/storage-config.test.ts` · Expected: FAIL.

- [ ] **Step 3: Implementar** `storage-config.ts` (copia) y `s3-bucket.ts`; `pnpm add aws4fetch` con la **misma versión exacta** que T1.

- [ ] **Step 4: Prueba de integración** (`test/s3-bucket.integration.test.ts`), mismas variables y mismo `skipIf` que T1: sube `…/Módulo 1/intro (v2)+a.html` (30 bytes) bajo `_contract/<uuid>/`; afirma `head` (tamaño 30), `get` entero (30 bytes iguales) y `get` con `{ offset: 10, length: 5 }` (5 bytes, `size` 30).

- [ ] **Step 5: Cablear.** En `index.ts`: borrar `r2Bucket`; `STORAGE_S3?: string`; sin configuración válida, pasar al manejador `signingKey: ''` (ya responde `503` `no-store`) y un `bucket` que lanza. Antes, la prueba `test/index.test.ts` (falla primero), igual que la de T1: sin `STORAGE_S3`, con JSON roto o incompleto, o sin `SCORM_SIGNING_KEY` → `503` `no-store` y cero llamadas a `fetch`. Quitar `r2_buckets` del `wrangler.jsonc`, actualizar comentarios, `pnpm types`.

- [ ] **Step 6: Verificar, README y commit.** Run: `pnpm build:player && pnpm test && pnpm typecheck && pnpm dry-run` · Expected: PASS, sin binding R2. Integración contra MinIO como en T1 · Expected: PASS.

```bash
git add scorm-worker && git commit -m "feat(scorm-worker): read packages through the S3 API instead of the R2 binding"
```

### Task 4: CI de los dos Workers con MinIO

**Files:**
- Modify: `.github/workflows/ci.yml`, `Makefile` (objetivo `check`)

**Interfaces:**
- Consumes: las pruebas de integración de T1 y T3 y sus variables `STORAGE_CONTRACT_*`.
- Produces: trabajo `media` en la CI; salida `media` del filtro de cambios.

- [ ] **Step 1: Filtro de cambios.** Añadir `media` a la lista `for key in backend frontend scorm infra` y la línea `echo "media=$(touches "$self|^media-worker/")"`. El patrón de `scorm` gana `|^media-worker/src/storage-config\.ts$` (el archivo compartido).

- [ ] **Step 2: Trabajo `media`**, copia del trabajo `scorm` con `media-worker` en las rutas y nombre «Worker de vídeo (tipos, pruebas)». En **ambos** trabajos, antes de «Pruebas»: un paso que arranca MinIO con `docker run -d` (etiqueta fija, puerto 9000, usuario `minio`, clave `minio12345`) y espera a `http://127.0.0.1:9000/minio/health/live`; el paso «Pruebas» exporta las seis variables `STORAGE_CONTRACT_*` (bucket `contract`, región `us-east-1`, `PATH_STYLE=true`).

- [ ] **Step 3: `Makefile`.** `check` ejecuta también `cd media-worker && pnpm install --frozen-lockfile && pnpm test && pnpm typecheck`; actualizar su texto de ayuda.

- [ ] **Step 4: Verificar y commit.** Run: `actionlint .github/workflows/ci.yml` (el trabajo `infra` ya lo usa) · Expected: sin errores.

```bash
git add .github/workflows/ci.yml Makefile && git commit -m "ci: test both edge workers against MinIO"
```

### Task 5: Batería de contrato de `ObjectStorage`

**Files:**
- Modify: `backend/pom.xml` (módulo de MinIO de Testcontainers, `scope` test, versión del BOM; el nombre del artefacto sigue la convención del repo, `testcontainers-postgresql`), `Makefile`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/ObjectStorageContract.java` (abstracta), `MinioObjectStorageContractTest.java`, `ExternalObjectStorageContractTest.java`, y `backend/src/test/java/cloud/aulasvirtuales/lms/support/MinioSupport.java`

**Interfaces:**
- Consumes: `S3ObjectStorage(S3Clients, StorageConfigProvider)`, `S3Clients(StorageConfigProvider)`, `StorageProperties` (constructor de 9 argumentos).
- Produces:
  - `MinioSupport.start(): StorageProperties` (contenedor único por JVM, bucket creado, `pathStyle=true`, `conditionalPut=true`).
  - `abstract class ObjectStorageContract { protected abstract StorageProperties props(); }`: construye `S3ObjectStorage` sobre un `StorageConfigProvider` simulado que devuelve `props()`; trabaja bajo `_contract/<uuid>/` y lo borra en `@AfterEach`.
  - Objetivo `make storage-contract`.

- [ ] **Step 1: Escribir la batería.** Un método por comportamiento; los prefirmados se ejecutan con `java.net.http.HttpClient`.

| Prueba | Afirma |
|---|---|
| `presignedPutThenHeadReturnsSizeAndType` | PUT con las cabeceras de `putHeaders(type)` → `200`; `head` da tamaño y tipo iguales |
| `presignedPutTwiceIsRejectedWhenConditional` | con `conditionalPut`, el segundo PUT a la misma URL → `412` (se salta con `Assumptions` si `props().conditionalPut()` es falso) |
| `presignedGetReturnsBytes` / `presignedGetCarriesContentDisposition` | cuerpo igual; cabecera `Content-Disposition` igual a la pedida |
| `headOfMissingKeyIsEmpty`, `readOfMissingKeyThrowsMissingObject` | `Optional.empty()`; `MissingObjectException` |
| `listKeysReturnsOnlyThePrefix`, `listKeysRejectsBlankPrefix` | 3 claves bajo el prefijo y 1 fuera; `IllegalArgumentException` |
| `deleteAllRemovesEveryKey`, `deleteIsIdempotent` | `listKeys` vacío después; borrar dos veces no lanza |
| `uploadAndDownloadRoundTripAFile` | bytes iguales |
| `putStreamSinglePut`, `putStreamMultipartWithUnknownLength` | 1 KiB con longitud; 17 MiB con `sizeBytes = -1` (dos partes); `head` da el tamaño |
| `copyObjectWithinTheBucketOrReportsUnsupported` | copia con el tipo nuevo, o `CopyUnsupportedException` |
| `headObjectGetObjectDeleteObjectOnTheOwnBucket`, `headBucketSucceeds` | coherentes con lo subido |
| `keysWithSpacesPlusAndUnicodeRoundTrip` | clave `…/Módulo 1/a+b (c).txt`: subir, `head`, leer |
| `rangeIsHonoured` | GET prefirmado con `Range: bytes=2-5` → `206` y 4 bytes |

- [ ] **Step 2: `MinioObjectStorageContractTest extends ObjectStorageContract`** (`props()` = `MinioSupport.start()`) y **`ExternalObjectStorageContractTest`** con `@EnabledIfEnvironmentVariable(named = "STORAGE_CONTRACT_ENDPOINT", matches = ".+")`, que arma `StorageProperties` con las seis variables y `conditionalPut` según `STORAGE_CONTRACT_CONDITIONAL_PUT` (por defecto `true`).

- [ ] **Step 3: Ejecutar.** Run: `cd backend && ./mvnw -B test -Dtest='MinioObjectStorageContractTest'` · Expected: PASS (todas). Si alguna falla, el fallo es de `S3ObjectStorage` o de la prueba: arreglar el que corresponda y anotarlo en el commit; no relajar la afirmación.

- [ ] **Step 4: `make storage-contract`.** Falla con un mensaje claro si falta alguna variable `STORAGE_CONTRACT_*`; ejecuta `./mvnw -B test -Dtest='External*Test'` en `backend/` (hoy solo `ExternalObjectStorageContractTest`; T6 añade `ExternalStorageProbeTest` con el mismo prefijo) y `pnpm vitest run test/s3-bucket.integration.test.ts` en cada Worker. Línea `##` de ayuda en español.

- [ ] **Step 5: Commit.**

```bash
git add backend/pom.xml backend/src/test Makefile && git commit -m "test(storage): contract suite for ObjectStorage against MinIO and, on demand, a real bucket"
```

### Task 6: Ajustes nuevos y sondeo de capacidades

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/StorageProbe.java`
- Delete: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/StorageConnectionTester.java`
- Modify: `settings/SettingKeys.java`, `settings/internal/SettingRegistry.java`, `storage/internal/StorageConfigProvider.java`, `storage/internal/web/StorageSettingsDtos.java`, `storage/internal/web/PlatformStorageController.java`
- Test: `storage/internal/StorageProbeMinioTest.java`, `ExternalStorageProbeTest.java`, `StorageConfigProviderTest.java`, `storage/internal/web/PlatformStorageControllerTest.java`, `settings/internal/SettingRegistryTest.java`

**Interfaces:**
- Consumes: `MinioSupport.start()` (T5), `S3Clients.build(StorageProperties)`, `PlatformSettings.update/validate/recordAudit`.
- Produces:
  - `SettingKeys.STORAGE_PATH_STYLE = "storage.r2.path_style"`, `SettingKeys.STORAGE_CONDITIONAL_PUT = "storage.r2.conditional_put"`, ambos en `SettingKeys.STORAGE`, no secretos, valores `on` / `off`.
  - `StorageProbe.probe(StorageProperties p): ProbeResult`
  - `record ProbeResult(boolean ok, boolean conditionalPut, List<StepResult> steps, long elapsedMs)`
  - `record StepResult(String step, boolean required, Outcome outcome, String message, long elapsedMs)`; `enum Outcome { OK, FAILED, UNSUPPORTED }`
  - Pasos, en este orden: `roundtrip`, `range`, `list-delete`, `multipart`, `presigned` (obligatorios); `conditional-put`, `copy`, `cors` (opcionales).
  - `StorageUpdate` gana `String pathStyle` (`on`/`off`); `POST …/test` devuelve `ProbeResult`; `PUT` rechazado → `422` `VALIDATION` con propiedad `step`.

Reglas del sondeo: objetos bajo `_platform_healthcheck/<uuid>/`, borrados en `finally` (mejor esfuerzo). `ok` = todos los obligatorios en `OK`. Un obligatorio que falla **detiene** el sondeo (los siguientes no se informan); un opcional nunca lo detiene. `message` es `"HTTP <estado> <código>"` o el nombre de la excepción, con las dos credenciales tachadas, máximo 200 caracteres. `multipart`: dos partes, la primera de 5 MiB. `presigned`: PUT y GET prefirmados ejecutados por HTTP; el GET con `response-content-disposition`. `conditional-put`: PUT prefirmado con `If-None-Match: *` sobre una clave nueva (`200`) y otra vez sobre la misma: `412` → `OK`; `200` → `UNSUPPORTED`; error en el primero → `UNSUPPORTED`. `copy`: `CopyObject` dentro del bucket; `501`/`NotImplemented` → `UNSUPPORTED`. `cors`: **solo lectura** (`GetBucketCors`); respuesta o «sin configuración CORS» → `OK`; `501`/`NotImplemented`/`405` → `UNSUPPORTED`. `conditionalPut` = el paso `conditional-put` salió `OK`. Tiempo total acotado: 60 s.

- [ ] **Step 1: Pruebas de ajustes.** En `SettingRegistryTest`: `storage.r2.path_style` y `storage.r2.conditional_put` aceptan `on`/`off` y rechazan otro valor. En `StorageConfigProviderTest`:

```java
@Test void portalValuesOverrideEnvForPathStyleAndConditionalPut() {
    StorageProperties env = new StorageProperties("https://e", "auto", "b", "ak", "sk", true, "", 1, true);
    StorageProperties p = StorageConfigProvider.merge(env, Map.of(SettingKeys.STORAGE_PATH_STYLE, "off", SettingKeys.STORAGE_CONDITIONAL_PUT, "off"));
    assertThat(p.pathStyle()).isFalse();
    assertThat(p.conditionalPut()).isFalse();
}
@Test void withoutPortalValuesTheEnvWins() { /* merge(env, Map.of()) keeps true/true */ }
```

- [ ] **Step 2: Ejecutar y ver que fallan**, luego implementar claves, registro y `merge`. Run: `./mvnw -B test -Dtest='SettingRegistryTest,StorageConfigProviderTest'` · Expected: PASS.

- [ ] **Step 3: Pruebas del sondeo contra MinIO** (`StorageProbeMinioTest`).

```java
@Test void everyRequiredStepPassesOnMinio() {
    ProbeResult r = probe.probe(MinioSupport.start());
    assertThat(r.ok()).isTrue();
    assertThat(r.steps()).extracting(StepResult::step)
        .containsExactly("roundtrip", "range", "list-delete", "multipart", "presigned", "conditional-put", "copy", "cors");
    assertThat(r.steps()).filteredOn(StepResult::required).allMatch(s -> s.outcome() == Outcome.OK);
    assertThat(r.conditionalPut()).isTrue();
}
@Test void wrongSecretFailsAtRoundtripAndStops() {          // same endpoint, secretKey "wrong-secret-0000"
    assertThat(r.ok()).isFalse();
    assertThat(r.steps()).hasSize(1);
    assertThat(r.steps().get(0)).extracting(StepResult::step, StepResult::outcome).containsExactly("roundtrip", Outcome.FAILED);
    assertThat(r.steps().get(0).message()).doesNotContain("wrong-secret-0000").doesNotContain(p.accessKey());
}
@Test void missingBucketFailsAtRoundtrip() { ... }
@Test void unconfiguredPropertiesFailWithoutNetwork() { ... }   // blank endpoint and keys → ok=false, step "roundtrip"
@Test void nothingIsLeftUnderTheHealthcheckPrefix() { ... }     // after a passing and a failing probe, listing the prefix is empty
@Test void theLiveCorsRuleIsNotRewritten() { ... }              // skipped with Assumptions if the store has no CORS API
```

`ExternalStorageProbeTest`: la misma primera prueba contra el bucket de `STORAGE_CONTRACT_*` (misma anotación que en T5), sin exigir `conditionalPut`; imprime el resultado paso a paso en el registro de la prueba.

- [ ] **Step 4: Ejecutar y ver que fallan; implementar `StorageProbe`; borrar `StorageConnectionTester`** y actualizar sus usos. Run: `./mvnw -B test -Dtest='StorageProbeMinioTest'` · Expected: PASS.

- [ ] **Step 5: Pruebas del controlador** (`PlatformStorageControllerTest`, con `StorageProbe` simulado).

```java
@Test void saveRunsTheProbeAndStoresTheDetectedConditionalPut()   // probe ok, conditionalPut=false → settings.update receives storage.r2.conditional_put=off
@Test void saveIsRejectedWhenARequiredStepFails()                 // 422 VALIDATION, property step="multipart"; settings.update never called
@Test void saveProbesTheProposedConfigurationNotTheStoredOne()    // captor: endpoint and pathStyle from the body
@Test void blankingTheConfigurationSkipsTheProbe()                // proposed !isConfigured() → saved without probing
@Test void testEndpointReturnsTheProbeResultAndAuditsOkAndElapsedOnly()
```

- [ ] **Step 6: Ejecutar y ver que fallan; implementar.** `StorageUpdate.toValues()` y `applyTo()` incluyen `pathStyle`. En `update`: `proposed = body.applyTo(config.current())`; si `proposed.isConfigured()`, sondear; si `!ok`, lanzar; si `ok`, añadir `STORAGE_CONDITIONAL_PUT` (`on`/`off`) a los valores y guardar. Auditoría de `storage.test`: `ok`, primer paso fallido y milisegundos; nunca mensajes.

- [ ] **Step 7: Verificar y commit.** Run: `./mvnw -B verify` · Expected: PASS (incluye `ModularityTest`).

```bash
git add backend && git commit -m "feat(storage): capability probe gates saving the storage connection"
```

### Task 7: Pantalla de almacenamiento del portal

**Files:**
- Modify: `frontend/src/app/platform/console/settings/storage/storage-form.tsx`, `frontend/src/lib/api/types.ts`, `frontend/messages/es.json`, `frontend/messages/en.json`
- Test: `frontend/src/app/platform/console/settings/storage/storage-form.test.tsx`

**Interfaces:**
- Consumes: `ProbeResult` de T6 (JSON: `ok`, `conditionalPut`, `steps[{ step, required, outcome, message, elapsedMs }]`, `elapsedMs`); campo `pathStyle` (`on`/`off`) en el cuerpo; ajuste `storage.r2.path_style` en `fields`.
- Produces: tipos `StorageProbeStep`, `StorageProbeResult` en `types.ts`. **`StorageTestResult` no se toca** (lo reutilizan Bunny, correo, IA y el servicio de vídeo).

Textos (es; en inglés, su traducción): título «Almacenamiento S3»; `endpoint` «Endpoint S3», ayuda «URL del servicio, por ejemplo https://s3.bhs.io.cloud.ovh.net»; `regionHelp` «La que indique tu proveedor (por ejemplo bhs, o auto en R2).»; `publicBaseUrlHelp` «Dominio por el que se sirven los archivos públicos, por ejemplo https://s3.aulasvirtuales.cloud»; `pathStyle` «Estilo de ruta», ayuda «Actívalo si el bucket va en la ruta de la URL y no en el nombre del host.»; pasos: `roundtrip` «Escribir, leer y borrar», `range` «Leer un tramo», `list-delete` «Listar y borrar en lote», `multipart` «Subida multiparte», `presigned` «URL prefirmadas», `conditional-put` «Escritura condicional», `copy` «Copia en el servidor», `cors` «CORS del bucket»; estados «correcto», «falló: {message}», «no soportado»; aviso de `conditional-put` no soportado: «Sin escritura condicional, una URL de subida puede reutilizarse durante 10 minutos.»; error al guardar: «No se guardó: el almacén no pasó «{step}».»

- [ ] **Step 1: Pruebas.**

```tsx
it('envía pathStyle on/off según el control', ...)               // PUT body.pathStyle === 'off' after unticking
it('tras «Probar» lista los ocho pasos con su estado y tiempo', ...)
it('marca como aviso, no como error, la escritura condicional no soportada', ...)
it('un guardado rechazado muestra el paso que falló y no muestra «guardado»', ...)  // 422 with step="multipart"
it('el control de estilo de ruta parte del valor guardado; sin valor, activado', ...)
```

- [ ] **Step 2: Ejecutar y ver que fallan.** Run: `cd frontend && pnpm vitest run src/app/platform/console/settings/storage` · Expected: FAIL.

- [ ] **Step 3: Implementar.** Control de estilo de ruta con el mismo componente de interruptor que ya usa la consola (el de «Reuniones en la plataforma» de la ficha de institución). Lista de resultados con icono **y** texto por estado (no solo color). El resumen sigue en un `Alert`: éxito si `ok`, peligro si no.

- [ ] **Step 4: Verificar y commit.** Run: `pnpm test && pnpm typecheck && pnpm lint` · Expected: PASS.

```bash
git add frontend && git commit -m "feat(console): storage screen shows the capability probe and the path-style setting"
```

### Task 8: `BucketInitializer` deja de reintentar la política donde no existe

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/BucketInitializer.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/BucketInitializerTest.java`

**Interfaces:** sin cambios públicos.

- [ ] **Step 1: Pruebas.**

```java
@ParameterizedTest @ValueSource(ints = {400, 403, 405, 501})
void anyProviderRejectionOfGetBucketPolicyEndsTheInitialisation(int status)   // S3Exception with that status → done, no retry scheduled, putBucketPolicy never called
@ParameterizedTest @ValueSource(ints = {400, 403, 405, 501})
void anyProviderRejectionOfPutBucketPolicyEndsTheInitialisation(int status)   // get → 404, put → status → done, no retry
@Test void aNetworkFailureStillRetries()                                      // SdkClientException → retry scheduled
@Test void a404OnGetStillWritesThePolicy()                                    // unchanged behaviour
```

- [ ] **Step 2: Ejecutar y ver que fallan; implementar.** Toda `S3Exception` al leer (salvo `404`) o al escribir la política termina la inicialización con un único registro `INFO` que dice que lo público se sirve por el dominio público configurado. Las excepciones que no son `S3Exception` siguen reintentando.

- [ ] **Step 3: Verificar y commit.** Run: `./mvnw -B test -Dtest='BucketInitializerTest'` · Expected: PASS.

```bash
git add backend && git commit -m "fix(storage): stop retrying the public-read policy on stores without bucket policies"
```

### Task 9: RealtimeKit sin bandeja

**Files:**
- Modify: `calendar/internal/realtimekit/RealtimeKitConfig.java`, `calendar/internal/realtimekit/RealtimeKitClient.java`, `calendar/internal/RecordingImportJob.java`, `calendar/internal/web/PlatformRealtimeKitController.java`, `calendar/internal/web/PlatformRealtimeKitDtos.java` (todo bajo `backend/src/main/java/cloud/aulasvirtuales/lms/`); `frontend/src/app/platform/console/settings/realtimekit/realtimekit-form.tsx`, `frontend/src/lib/api/types.ts`, `frontend/messages/es.json`, `frontend/messages/en.json`
- Test: `RealtimeKitClientTest`, `RecordingImportJobTest`, `PlatformRealtimeKitSettingsTest`, un `RealtimeKitConfigTest` nuevo junto a `RealtimeKitConfig`, `realtimekit-form.test.tsx`

**Interfaces:**
- Produces: `RealtimeKitConfig.hasInbox(): boolean` (= nombre del bucket no vacío); `TestResult(boolean apiOk, Boolean inboxOk, String error)` con `inboxOk == null` cuando no hay bandeja; en el frontend `inboxOk: boolean | null`.

- [ ] **Step 1: Pruebas.**

```java
// RealtimeKitConfigTest
@Test void configuredWithoutInbox()                       // account, app, token; blank bucket → isConfigured() true, hasInbox() false
@Test void anInboxBucketWithoutBothKeysIsNotConfigured()  // bucket set, a key blank → isConfigured() false
@Test void aBlankBucketIgnoresStoredKeys()                // bucket blank, keys set → hasInbox() false, isConfigured() true

// RealtimeKitClientTest
@Test void createMeetingOmitsStorageConfigWithoutInbox()  // body.recording_config has no "storage_config"; realtimekit_bucket_config.enabled stays true
@Test void createMeetingKeepsStorageConfigWithInbox()     // unchanged body

// RecordingImportJobTest
@Test void withoutInboxARowThatHasAnInboxKeyGoesStraightToTheDownloadUrl()  // importFromBucket never called; asset attached from the stubbed download
@Test void withInboxTheBehaviourIsUnchanged()                               // existing storageErrorDoesNotFallBackToDownload keeps passing

// PlatformRealtimeKitSettingsTest
@Test void testWithoutInboxReportsApiOnly()               // inboxOk null, error null when apiOk; bucketReachable never called
@Test void savingWithABlankInboxBucketLeavesItConfigured()
```

- [ ] **Step 2: Ejecutar y ver que fallan; implementar.** `isConfigured()` = cuenta, app y token, y además (`!hasInbox()` o las dos claves presentes). `createMeeting` solo añade `storage_config` si `c.hasInbox()`. En `RecordingImportJob.importAsset` la condición de la bandeja pasa a `cfg.hasInbox() && row.inboxKey() != null && !row.inboxKey().isBlank()`. En el controlador, sin bandeja no se llama a `bucketReachable`.

- [ ] **Step 3: Frontend.** Los tres campos de la bandeja dejan de marcarse como obligatorios; ayuda del bucket: «Opcional. Solo si el almacén de la plataforma es R2 de la misma cuenta; en blanco, las grabaciones se importan por la API de RealtimeKit.» La línea de la bandeja en el resultado de «Probar» solo aparece si `inboxOk !== null`; el resultado global es correcto si `apiOk && inboxOk !== false`. Prueba: `sin bandeja, «Probar» muestra solo la línea de la API y el resultado es correcto`.

- [ ] **Step 4: Verificar y commit.** Run: `cd backend && ./mvnw -B verify` y `cd frontend && pnpm test && pnpm typecheck && pnpm lint` · Expected: PASS.

```bash
git add backend frontend && git commit -m "feat(calendar): RealtimeKit works without an R2 inbox bucket"
```

### Task 10: CSP, runbook y memoria

**Files:**
- Modify: `frontend/wrangler.jsonc`, `frontend/wrangler.admin.jsonc`, `frontend/.env.example`, `infra/.env.example`, `docs/deploy.md` (sección nueva `## 59.` y notas en §0, §22.1, §34 y §47), `scorm-worker/README.md`, `media-worker/README.md`
- Create: `memory/decisions/0150-almacenamiento-independiente-del-proveedor.md`
- Modify: `memory/decisions/README.md`, `memory/00-index.md` si lista los ADR, `memory/context/estado-actual.md`, `memory/knowledge/infra-produccion.md`, `memory/knowledge/aprendizajes.md`
- Test: `frontend/src/proxy.test.ts` si fija el valor de `STORAGE_ORIGINS` (comprobar con `grep`)

- [ ] **Step 1: CSP.** En los dos `wrangler`, `STORAGE_ORIGINS` añade `https://s3.bhs.io.cloud.ovh.net` y conserva los tres orígenes actuales. Run: `cd frontend && pnpm test` · Expected: PASS.

- [ ] **Step 2: `docs/deploy.md` §59 «Cambiar de proveedor de almacenamiento».** Contenido, en este orden:
  1. Qué es un cambio de proveedor (portal + `STORAGE_S3` en dos Workers; sin versión de backend).
  2. Requisitos: bucket privado, dos claves (lectura y escritura para el backend; solo lectura para los Workers), endpoint en `STORAGE_ORIGINS`.
  3. `make storage-contract` con las seis variables, y cómo leer el resultado.
  4. Portal: rellenar, «Probar», «Guardar», «Preparar bucket».
  5. `pnpm wrangler secret put STORAGE_S3` en `media-worker` y `scorm-worker`, con el JSON de ejemplo (claves ficticias).
  6. Humo: subir y bajar un documento; ver un logo público; reproducir un paquete SCORM; reproducir un MP4 directo; respaldo de institución.
  7. Con datos: `rclone sync` al bucket vacío antes del paso 4 y `rclone copy` después (nunca un segundo `sync`: borraría lo escrito en el almacén nuevo desde el cambio); ejemplo con dos remotos.
  8. Vuelta atrás: los mismos pasos con los valores anteriores.
  9. **Primer despliegue (fase 1, R2 por API S3), en este orden exacto:** crear en R2 un token de solo lectura del bucket; `secret put STORAGE_S3` en los dos Workers **antes** de etiquetar (un Worker sin binding y sin secreto responde `503`); quitar el dominio `s3.aulasvirtuales.cloud` del bucket R2 y su registro DNS (si no, `wrangler deploy` no puede crear el dominio del Worker; hasta el despliegue lo público da error); etiquetar y desplegar; humo.
  10. **Corte a OVH (fase 2):** pasos 2 a 7 con OVH; vaciar el nombre del bucket de la bandeja de RealtimeKit; borrar la regla WAF «Bloquear objetos privados de R2»; anotar el resultado de §6 del diseño.
  Actualizar §0 (regla WAF), §22.1 (ya no hace falta la misma cuenta ni el binding), §34 (bandeja opcional) y §47 (SCORM lee por S3).

- [ ] **Step 3: Memoria** (skill `obsidian-markdown`, wikilinks, properties `tipo`/`estado`/`fecha`/`tags`). ADR 0150: contexto, decisión (las nueve de §7 del diseño), consecuencias, alternativas descartadas (B y C), y qué enmienda de [[0017-almacenamiento-s3]], [[0065-video-s3-entrega-por-el-borde]], [[0095-reuniones-realtimekit-grabadas-a-r2]] y [[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]]. `estado-actual.md`: implementado en `main`, **sin desplegar y sin probar contra OVH**. `infra-produccion.md`: los Workers ya no usan binding; secreto `STORAGE_S3`. `aprendizajes.md`: el cifrado de ajustes ata el secreto al nombre de la clave; el sondeo no debe reescribir CORS.

- [ ] **Step 4: Commit.**

```bash
git add frontend docs memory infra media-worker scorm-worker && git commit -m "docs: storage provider switch runbook, ADR 0150 and CSP origin for OVH"
```

### Task 11: Despliegue y corte (manual, lo ordena el usuario)

No es trabajo de un agente sin orden expresa. Sigue `docs/deploy.md` §59.

- [ ] **Fase 1.** El usuario crea el token R2 de solo lectura y carga `STORAGE_S3` en los dos Workers; quita el dominio del bucket; da la orden de «desplegar» (CI verde, `approve`, etiqueta). Humo completo con R2. Criterio: todo funciona sin binding ni dominio del bucket.
- [ ] **Contrato contra OVH.** Con el bucket de prueba del usuario: `make storage-contract`. Si algo obligatorio falla, se arregla en código **antes** de la fase 2 y se añade el caso a la batería.
- [ ] **Fase 2.** Runbook §59.10. Criterio: ningún commit entre la fase 1 y el corte (salvo arreglos nacidos del paso anterior).
- [ ] **Cierre.** Completar el ADR 0150 y `estado-actual.md` con lo medido: qué pasos opcionales soporta OVH, tiempos del sondeo y resultado del humo.
