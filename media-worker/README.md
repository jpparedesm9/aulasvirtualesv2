# aulasvirtuales-media — entrega de vídeo S3 por el borde

Worker de Cloudflare en `media.<dominio>` que sirve los vídeos subidos a R2 (ADR-0028) desde la caché del borde en lugar del
endpoint S3 de R2. Lee el bucket por **binding** (sin API S3 ni credenciales), valida un token HMAC que firma el backend y
cachea el objeto **por trozos de 8 MiB** con claves sin token, así que todos los alumnos de un mismo centro de datos comparten la caché.
Diseño: `docs/superpowers/specs/2026-10-14-video-s3-entrega-por-el-borde-diseno.md`. Despliegue: `docs/deploy.md` §22.

## URL y token

`GET|HEAD https://media.<dominio>/v/<key>?exp=<epoch s>&sig=<hex>` con `key = t/<tenant>/prv/<año>/<assetId>` y
`sig = HMAC-SHA256(MEDIA_SIGNING_KEY, "v1\n" + key + "\n" + exp)` en hex minúsculas. Vigencia 1 h (`app.storage.edge.ttl`).
Respuestas: 200/206 (`Range` de un solo rango), 400 (forma), 403 (firma o caducidad), 404, 405, 416, 502 (bucket), 503 (sin secreto).

## Configuración

- `wrangler.jsonc`: binding `BUCKET` → bucket `aulasvirtualescloud`; var `ALLOWED_ORIGIN_SUFFIX` (CORS para `<track>`); dominio
  personalizado `media.<dominio>` **y** ruta `media.<dominio>/*` (la ruta comodín del Worker público ganaría al dominio).
- Secreto `MEDIA_SIGNING_KEY` (`openssl rand -hex 32`), el mismo valor que `MEDIA_EDGE_SIGNING_KEY` en el backend.

## Comandos

```bash
pnpm install
pnpm test            # Vitest con dobles en memoria (sin Miniflare)
pnpm typecheck       # tsc sobre src/ y test/ (tipos generados en worker-configuration.d.ts: `pnpm types` tras cambiar wrangler.jsonc)
pnpm dry-run         # empaqueta en dist/ sin desplegar
pnpm wrangler secret put MEDIA_SIGNING_KEY
pnpm deploy          # crea el dominio personalizado y la ruta en el primer despliegue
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
