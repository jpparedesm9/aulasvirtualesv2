# aulasvirtuales-media — entrega de vídeo S3 por el borde

Worker de Cloudflare en `media.<dominio>` que sirve los vídeos privados desde la caché del borde en lugar del endpoint S3 del
proveedor. Ya **no usa ningún binding**: lee el bucket por la **API S3** (peticiones firmadas con SigV4, `HEAD` y `GET` con `Range`),
así que funciona con cualquier almacén compatible con S3. Valida un token HMAC que firma el backend y
cachea el objeto **por trozos de 8 MiB** con claves sin token, así que todos los alumnos de un mismo centro de datos comparten la caché.
Diseño: `docs/superpowers/specs/2026-10-14-video-s3-entrega-por-el-borde-diseno.md`. Despliegue: `docs/deploy.md` §22. Cambio de proveedor de almacenamiento y primer despliegue sin binding: `docs/deploy.md` §59 (ADR 0150).

## URL y token

`GET|HEAD https://media.<dominio>/v/<key>?exp=<epoch s>&sig=<hex>` con `key = t/<tenant>/prv/<año>/<assetId>` y
`sig = HMAC-SHA256(MEDIA_SIGNING_KEY, "v1\n" + key + "\n" + exp)` en hex minúsculas. Vigencia 1 h (`app.storage.edge.ttl`).
Respuestas: 200/206 (`Range` de un solo rango), 400 (forma), 403 (firma o caducidad), 404, 405, 416, 502 (bucket), 503 (sin secreto).

## Archivos públicos (`s3.<dominio>`)

El mismo Worker sirve el host de la variable `PUBLIC_HOST` (`s3.aulasvirtuales.cloud`): `GET|HEAD /<clave>` **sin token**, solo para claves
`t/<uuid>/pub/<año>/<uuid>` (logos, avatares, portadas). Todo lo demás, incluidos `prv/`, SCORM y respaldos, da `404` antes de tocar el
almacén, con cualquier proveedor. Respuesta con el tipo guardado en el objeto, `x-content-type-options: nosniff` y
`access-control-allow-origin: *`; el objeto entero (hasta 32 MiB) se guarda en la Cache API bajo `/_p/<clave>` (1 día en el borde, 1 hora en el
navegador). La forma de la URL pública no cambia. Antes del primer despliegue hay que quitar ese dominio del bucket R2 y su registro DNS
(`docs/deploy.md` §59.9); la regla WAF «Bloquear objetos privados de R2» deja de hacer falta.

## Configuración

- `wrangler.jsonc`: var `ALLOWED_ORIGIN_SUFFIX` (CORS para `<track>`); dominio
  personalizado `media.<dominio>` **y** ruta `media.<dominio>/*` (la ruta comodín del Worker público ganaría al dominio). No declara `r2_buckets`.
- Secreto `MEDIA_SIGNING_KEY` (`openssl rand -hex 32`), el mismo valor que `MEDIA_EDGE_SIGNING_KEY` en el backend.
- Secreto `STORAGE_S3`: JSON con los seis campos. La clave debe ser **de solo lectura** (el Worker solo hace `HEAD` y `GET`).
  Sin él, o si no es un JSON válido, el Worker responde 503 sin llamar al bucket.

  ```json
  {"endpoint":"https://s3.<region>.<proveedor>","region":"<region>","bucket":"<bucket>","accessKeyId":"…","secretAccessKey":"…","pathStyle":true}
  ```

  `endpoint` es solo el origen (`https://host[:puerto]`, sin ruta; `http://` únicamente para `localhost`/`127.0.0.1`). `pathStyle`
  `true` usa `https://host/<bucket>/<clave>`; `false`, `https://<bucket>.host/<clave>`.

## Comandos

```bash
pnpm install
pnpm test            # Vitest con dobles en memoria (sin Miniflare); la prueba de integración se omite sin STORAGE_CONTRACT_ENDPOINT
pnpm typecheck       # tsc sobre src/ y test/ (tipos generados en worker-configuration.d.ts: `pnpm types` tras cambiar wrangler.jsonc)
pnpm dry-run         # empaqueta en dist/ sin desplegar
pnpm wrangler secret put MEDIA_SIGNING_KEY
pnpm wrangler secret put STORAGE_S3
pnpm run deploy      # crea el dominio personalizado y la ruta en el primer despliegue
```

## Comprobación tras desplegar

Con una URL de reproducción (`GET /bff/tenant/items/<itemId>/playback` → `url`):

```bash
curl -sI "$URL" | grep -iE "^HTTP|accept-ranges|cf-cache-status"              # 200, bytes
curl -sI -H 'Range: bytes=0-1023' "$URL" | grep -iE "^HTTP|content-range"      # 206, bytes 0-1023/<size>
curl -sI "${URL%&sig=*}" | head -1                                              # 400 sin firma
curl -sI "${URL%??}zz" | head -1                                                # 400 (no hex); con hex distinto → 403
```

`cf-cache-status` solo aparece en respuestas que pasan por la caché HTTP de la zona; la caché por trozos vive en la Cache API del
Worker, así que la prueba de «segundo alumno» es el tiempo de respuesta y, en el panel, las lecturas de clase B del bucket.

## Prueba de integración contra un S3 real

`test/s3-bucket.integration.test.ts` se omite salvo que exista `STORAGE_CONTRACT_ENDPOINT`. Contra un MinIO local:

```bash
docker run -d --rm -p 127.0.0.1:9000:9000 -e MINIO_ROOT_USER=minio -e MINIO_ROOT_PASSWORD=minio12345 <imagen minio> server /data
STORAGE_CONTRACT_ENDPOINT=http://127.0.0.1:9000 STORAGE_CONTRACT_REGION=us-east-1 STORAGE_CONTRACT_BUCKET=contract \
STORAGE_CONTRACT_ACCESS_KEY=minio STORAGE_CONTRACT_SECRET_KEY=minio12345 STORAGE_CONTRACT_PATH_STYLE=true \
pnpm vitest run test/s3-bucket.integration.test.ts
```
