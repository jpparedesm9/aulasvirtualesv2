# aulasvirtuales-scorm — contenido SCORM en un dominio aparte

Worker de Cloudflare en `aulas-contenido.kiwikoders.com` (un dominio registrable distinto de `aulasvirtuales.cloud`, ADR-0117) que
sirve los paquetes SCORM descomprimidos (los lee por la API S3 del almacén) y la **contenedora**: la página que expone la API SCORM con
[`scorm-again`](https://github.com/jcputney/scorm-again) (MIT, versión fijada en `package.json`) y habla con el aula solo por `postMessage`.
Diseño: `docs/superpowers/specs/2026-11-14-frente-e-entrega-3-scorm-diseno.md` §6. Mismo patrón que `media-worker/`. Cambio de proveedor de almacenamiento y primer despliegue sin binding: `docs/deploy.md` §59 (ADR 0150).

## Rutas y token

- `GET|HEAD /p/<token>/<ruta>`: un archivo de `t/<tenant>/scorm/<packageId>/<ruta>`. El token va **en la ruta** para que los enlaces
  relativos del paquete funcionen.
- `GET /player/<token>`: la contenedora (`generated/player.html`).

```
token = "v1." + tenantId + "." + packageId + "." + userId + "." + base64url(origen, sin relleno) + "." + exp + "." + hex(sig)
sig   = HMAC-SHA256(SCORM_SIGNING_KEY, "v1\n" + tenantId + "/" + packageId + "\n" + userId + "\n" + origen + "\n" + exp)
```

Lo firma el backend (`ContentTokens`, 6 h). Vector compartido: `test/token.test.ts` ↔ `ContentTokensTest.sharedVectorWithTheWorker`.

Respuestas: 200/206/416, 400 (token mal formado), 403 (firma o caducidad), 404 (fuera del paquete, carpeta o inexistente), 405, 502
(bucket), 503 (sin secreto). Cabeceras: tipo por extensión (`src/mime.ts` = `ScormMime`), `nosniff`, `Referrer-Policy: no-referrer`,
nunca cookies, sin CSP restrictiva salvo `frame-ancestors` del origen firmado (`'self' <origen>` en `/p/`, `<origen>` en `/player/`).

**Ruta → clave** (`src/paths.ts`, el mismo contrato que `LaunchPaths.decodeStrict`): una sola decodificación `%XX` estricta (hex ASCII,
UTF-8 válido, `+` no es espacio), sin segmentos vacíos, `.`, `..`, `\` ni controles, y NFC.

**Caché del borde:** sin `Range`, Cache API con la clave `/_s/<tenant>/<packageId>/<ruta>` (sin token, es por persona) y
`public, max-age=2592000, immutable`; `frame-ancestors` se añade después de leer la caché, que no lo guarda. Con `Range`, el tramo se lee
del bucket sin caché (206). Al navegador, `private, max-age=3600`.

## Contenedora

`player/main.ts` → `player/bridge.ts` (`scorm-again`) → `pnpm build:player` (esbuild, JS en línea) → `generated/player.html` **y**
`backend/src/main/resources/scorm/player.html` (la ruta de desarrollo `/api/dev/scorm/**`). Las dos copias se versionan y una prueba
comprueba que son iguales: tras cambiar `player/` hay que ejecutar `pnpm build:player` y versionar ambas.

Protocolo `postMessage`: `player/protocol.ts` (el frontend lo copia). La contenedora toma el origen del aula del token de su ruta, solo
acepta mensajes de ese origen y de `window.parent`, y envía `commit` en cada `Commit`/`LMSCommit`, `terminate` en `Terminate`/`LMSFinish`,
`commit` cada 30 s si hubo cambios y lo pendiente al cerrarse (`pagehide`); en `REVIEW`/`PREVIEW` no envía `commit`. Envuelve los métodos
de la API y envía en el acto (sin esperar las promesas de scorm-again), así que lo que el módulo guarda al descargarse también sale.

`pnpm run deploy` y `pnpm dry-run` regeneran antes la contenedora; `generatedPlayerIsFreshForTheSources` falla si la versionada está desfasada. `pnpm run deploy` además pasa `pnpm test` y `pnpm typecheck` antes de `wrangler deploy` (y `make check` los corre también).

## Configuración

- `wrangler.jsonc`: dominio personalizado `aulas-contenido.kiwikoders.com` **y** ruta
  `aulas-contenido.kiwikoders.com/*` en la zona `kiwikoders.com` (que tiene que estar en la misma cuenta de Cloudflare). No declara `r2_buckets`.
- Secreto `SCORM_SIGNING_KEY` (`openssl rand -hex 32`), el mismo valor que `SCORM_SIGNING_KEY` del backend; nunca en `vars`.
- Secreto `STORAGE_S3`: JSON con los seis campos. La clave debe ser **de solo lectura** (el Worker solo hace `HEAD` y `GET`).
  Sin él, o si no es un JSON válido, el Worker responde 503 sin llamar al almacén. `src/storage-config.ts` es idéntico al de `media-worker/` (lo comprueba una prueba).
  Se pone en cada Worker con `pnpm wrangler secret put STORAGE_S3` **antes** de desplegar una versión sin binding (§59.5 y §59.9 de `docs/deploy.md`).

  ```json
  {"endpoint":"https://s3.<region>.<proveedor>","region":"<region>","bucket":"<bucket>","accessKeyId":"…","secretAccessKey":"…","pathStyle":true}
  ```

## Comandos

```bash
pnpm install
pnpm test            # Vitest: el Worker con dobles en memoria; la contenedora con scorm-again real en jsdom
pnpm typecheck       # tsc sobre src/ y test/ (workerd) y sobre player/ (DOM)
pnpm build:player    # regenera generated/player.html y la copia del backend
pnpm dry-run         # empaqueta en dist/ sin desplegar
pnpm wrangler secret put SCORM_SIGNING_KEY
pnpm wrangler secret put STORAGE_S3
pnpm run deploy      # o `make deploy-workers WORKERS=scorm`
```

## Prueba de integración contra un S3 real

`test/s3-bucket.integration.test.ts` se omite salvo que exista `STORAGE_CONTRACT_ENDPOINT`. Contra un MinIO local:

```bash
docker run -d --rm -p 127.0.0.1:9000:9000 -e MINIO_ROOT_USER=minio -e MINIO_ROOT_PASSWORD=minio12345 <imagen minio> server /data
STORAGE_CONTRACT_ENDPOINT=http://127.0.0.1:9000 STORAGE_CONTRACT_REGION=us-east-1 STORAGE_CONTRACT_BUCKET=contract \
STORAGE_CONTRACT_ACCESS_KEY=minio STORAGE_CONTRACT_SECRET_KEY=minio12345 STORAGE_CONTRACT_PATH_STYLE=true \
pnpm vitest run test/s3-bucket.integration.test.ts
```
