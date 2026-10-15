# Vídeo en S3: entrega por el borde de Cloudflare y medición de la reproducción — diseño

Fecha: 2026-10-14 · Estado: spec para revisión · Subproyecto 1 de 2 de «reproducción más eficiente de los vídeos S3»
(1 entrega por el borde → 2 preparación del vídeo en el navegador, spec `2026-10-14-video-s3-preparacion-en-el-navegador-diseno.md`).
Enmienda a [[0028-video-s3-por-defecto-bunny-con-permiso]] (§Decisión «se reproduce con un `<video>` nativo… desde el almacenamiento»).
Base de código: `main` en `4481cee`.

## 1. Problema y objetivo

Un vídeo S3 se reproduce con un GET prefirmado de 1 h contra el **endpoint S3 de R2** (`<cuenta>.r2.cloudflarestorage.com`), porque
`S3ObjectStorage.presignGet` firma sobre `endpointOverride`. Ese endpoint no pasa por la caché del borde de Cloudflare: cada estudiante y cada
salto (`Range`) viaja al origen, y treinta alumnos viendo la misma clase son treinta lectores del mismo objeto en el origen. No hay ninguna
métrica de reproducción (arranque, cortes), así que no se puede saber qué instituciones necesitan Bunny.

**Objetivo:** que los bytes de un vídeo S3 salgan del borde de Cloudflare (caché compartida por todos los alumnos de la misma zona), sin que
ningún byte pase por el backend, sin exponer el bucket y sin cambiar el reproductor; y medir el arranque y los cortes de cada reproducción.

**Éxito:** (a) con la entrega activa, la URL de reproducción apunta a `https://media.<dominio>` y el segundo alumno de una misma zona recibe el
vídeo desde la caché (cabecera `cf-cache-status: HIT` en los trozos); (b) sin configurar, todo sigue exactamente como hoy (GET prefirmado);
(c) cada reproducción deja una línea de registro con `startupMs` y `stalls`.

**No objetivos:** transcodificación, HLS o calidades adaptativas (Bunny con permiso sigue siendo la vía); migrar vídeos entre proveedores;
servir archivos (PDF, imágenes) por el borde; panel de métricas (solo registro y contadores).

## 2. Decisiones tomadas

| Tema | Decisión |
|---|---|
| Dónde se entrega | Worker nuevo `aulasvirtuales-media` en `media.<dominio>` con **binding R2** al bucket (lee sin API S3 ni credenciales), token HMAC propio y **Cache API por trozos**. |
| Por qué no el dominio público de R2 | La lectura pública de R2 es todo-o-nada por bucket (`docs/deploy.md` §0): serviría `prv/` sin firma. El Worker mantiene el bucket privado. |
| Por qué no `fetch` con `cf.cacheEverything` | Dependería del dominio público (mismo problema) y del tope de tamaño cacheable por plan (512 MB fuera de Enterprise); por trozos no hay tope y un salto solo trae los trozos que toca. |
| Token | `exp` (epoch s) + `sig` = HMAC-SHA256 hex de `"v1\n" + key + "\n" + exp` con una clave compartida (`MEDIA_EDGE_SIGNING_KEY`). Vigencia 1 h, como hoy; el reproductor ya renueva y reanuda al caducar. |
| Clave de caché | **Sin** el token: `/_c/<key>/<n>` por trozo y `/_m/<key>` para los metadatos. Un objeto es inmutable (PUT condicional `If-None-Match: *`, ADR-0017), así que los trozos se cachean 30 días. |
| Tamaño del trozo | 8 MiB fijo en código. |
| Configuración | Entorno del backend (`MEDIA_EDGE_BASE_URL`, `MEDIA_EDGE_SIGNING_KEY`), **no** el portal: la clave vive también en el Worker (`wrangler secret`) y cambiarla exige redesplegarlo; no tiene sentido editarla en caliente. Sin ambas variables la entrega por el borde está apagada y nada cambia. |
| Alcance de lo firmado | Solo assets `COURSE_VIDEO` `READY`; el Worker además exige que la clave tenga la forma `t/<uuid>/prv/<año>/<uuid>`. |
| CSP | `media.<dominio>` se añade a `STORAGE_ORIGINS` de ambos Workers (entra en `media-src` y `connect-src`); sin cambios de código en la CSP. |
| Latido de progreso | El cliente acumula **30 s** por latido (antes 15; `ProgressTracker.flushAt`), la mitad de peticiones al backend con mil alumnos simultáneos. El tope del servidor (`min(30, 2·transcurrido + 2)` s) ya lo admite; enmienda menor a [[0050-progreso-del-estudiante-latido-y-servidor]]. Decidido el 2026-10-15 al revisar la carga por alumno. |
| Métricas | El reproductor nativo mide `startupMs` (de `play` a `playing`) y `stalls` (`waiting` tras el primer `playing`) y lo envía una vez por montaje al terminar; el backend registra una línea y alimenta contadores Micrometer. Sin tabla nueva. |

## 3. Comportamiento

### 3.1 Worker `media-worker/` (paquete nuevo en la raíz del repositorio)

- `GET` y `HEAD` `/v/{key}?exp={epoch}&sig={hex}`. Cualquier otro método: 405. Otra ruta: 404.
- Validación en orden: forma de `key` (`^t/[0-9a-f-]{36}/prv/\d{4}/[0-9a-f-]{36}$`), `exp` entero y `sig` de 64 hex → si no, 400; `exp` pasado o firma
  distinta (comparación en tiempo constante) → 403 sin cuerpo; objeto inexistente → 404.
- Metadatos (`size`, `etag`, `contentType`): `caches.default.match('/_m/'+key)`; si falla, `BUCKET.head(key)` y se guarda en caché (JSON).
- `Range`: se admite un solo rango (`bytes=a-b`, `bytes=a-`, `bytes=-n`). Sin `Range` → 200 con el objeto entero. Rango no satisfacible → 416 con
  `Content-Range: bytes */size`. Varios rangos → se ignora la cabecera y se responde 200 (permitido por RFC 9110).
- Cuerpo: `ReadableStream` que, trozo a trozo (índices `floor(a/8MiB)..floor(b/8MiB)`), busca `/_c/<key>/<n>` en la Cache API; si no está,
  `BUCKET.get(key, {range:{offset, length}})`, lo guarda (`ctx.waitUntil`, `Cache-Control: public, max-age=2592000, immutable`) y entrega la
  porción pedida. El trozo siguiente solo se pide cuando el consumidor lo reclama (`pull`): si el navegador cancela un `bytes=0-`, no se leen
  los demás trozos.
- Cabeceras al cliente: `Content-Type` (el guardado en el objeto), `Accept-Ranges: bytes`, `Content-Length`, `Content-Range` (206), `ETag`,
  `Content-Disposition: inline`, `Cache-Control: private, max-age=3600`, `X-Content-Type-Options: nosniff`. CORS: si `Origin` termina en
  `ALLOWED_ORIGIN_SUFFIX` (`.aulasvirtuales.cloud`), `Access-Control-Allow-Origin: <origin>` y `Vary: Origin` (lo necesitará `<track>` más adelante;
  un `<video>` sin `crossorigin` no lo usa).
- Errores de R2 (5xx del binding): 502 con `Cache-Control: no-store`; nunca se cachea un error.
- `wrangler.jsonc`: `name: aulasvirtuales-media`, `main: src/index.ts`, `compatibility_date: 2026-09-01`, `workers_dev: false`, `preview_urls: false`,
  `r2_buckets: [{binding: BUCKET, bucket_name: aulasvirtualescloud}]`, `vars: {ALLOWED_ORIGIN_SUFFIX}`, rutas `media.aulasvirtuales.cloud`
  (`custom_domain: true`) **y** `media.aulasvirtuales.cloud/*` (misma razón que el portal admin: la ruta comodín del Worker público ganaría al
  dominio personalizado). Secreto `MEDIA_SIGNING_KEY`.
- Código en módulos puros y probables sin Miniflare: `token.ts` (verificación, Web Crypto), `range.ts` (análisis y plan de trozos), `handler.ts`
  (`handle(request, env, ctx)` con interfaces mínimas de bucket y caché) e `index.ts` (solo `export default { fetch }`). Pruebas con Vitest sobre
  dobles en memoria.

### 3.2 Backend

- `storage`: `EdgeDeliveryProperties` (`app.storage.edge.base-url`, `signing-key`, `ttl` por defecto 1 h; `enabled()` = ambas no vacías; `base-url`
  debe ser `https` sin ruta ni credenciales) y `EdgeUrlSigner` (HMAC-SHA256 hex; la clave nunca se registra).
- `Assets.streamUrl(UUID assetId, Duration ttl)`: 404 si no existe, 409 si no está `READY`, 404 si el propósito no es `COURSE_VIDEO`; con la
  entrega activa devuelve `<base>/v/<key>?exp=<epoch>&sig=<hex>`; si no, `downloadUrl(assetId, true, ttl)` (comportamiento actual).
- `MaterialService.playback` (rama S3) pasa a `assets.streamUrl(v.assetId(), S3_PLAYBACK_TTL)`; `expiresAt` como hoy. El resto (visibilidad,
  `VIDEO_NOT_READY`, `no-store`) no cambia.
- `POST /api/tenant/items/{itemId}/playback/report` con `{startupMs: 0..600000, stalls: 0..1000, playedSeconds: 0..86400}`: misma regla de
  visibilidad que `playback` (404 si no se puede ver); registra `video.playback tenant=<id> item=<id> video=<id> delivery=edge|presigned
  startupMs=… stalls=… playedSeconds=…` (INFO) y actualiza un contador `video.playback.reports{delivery}`, una `DistributionSummary`
  `video.playback.startup.ms{delivery}` y un contador `video.playback.stalls{delivery}`. Responde 204. Solo para vídeos S3 (los demás, 404).
- `app.tenancy.reserved-slugs` gana `media`.
- Arranque: una línea INFO «Entrega de vídeo por el borde activa en <base>» o «… inactiva (GET prefirmado)».

### 3.3 Frontend

- `NativeVideo`: `onPlayback` gana el evento `{type: 'report', startupMs, stalls, playedSeconds}` emitido una sola vez por montaje al terminar
  (`ended`), al ocultarse la página (`visibilitychange` → `hidden`: cerrar la pestaña o bloquear el móvil es la salida más común y no desmonta
  nada; enmienda de la revisión final, 2026-10-15) o al desmontar; `startupMs` se mide del primer `play` al primer `playing`; `stalls` cuenta `waiting` después del primer `playing`.
  Sin primer `play` no hay informe.
- `VideoPlayer` envía el informe con `fetch` y `keepalive` (como el latido) y descarta cualquier error en silencio. Vista previa del docente
  incluida (también reproduce desde el borde).
- CSP: solo configuración (`STORAGE_ORIGINS` en `wrangler.jsonc` y `wrangler.admin.jsonc`).

## 4. Seguridad

- El Worker nunca lee fuera de `t/<uuid>/prv/<año>/<uuid>` y solo con una firma que emite el backend tras la misma comprobación de visibilidad
  que hoy; un enlace compartido caduca a la hora, igual que el GET prefirmado.
- La clave HMAC es un secreto del Worker y del backend; no está en el portal ni en registros. Rotación: cambiar el secreto en ambos sitios y
  redesplegar (durante el cambio, las URL emitidas con la clave vieja fallan y el reproductor pide otra).
- Un objeto borrado puede seguir en la caché del borde hasta 30 días, pero no hay forma de pedirlo: el backend no firma assets que no existen.
- La caché nunca guarda errores ni respuestas con token; la clave de caché no incluye la query.
- `report` exige sesión y visibilidad del ítem; valores acotados; no escribe en la base de datos.
- El dominio público de R2 (`s3.<dominio>`) ya no sirve `prv/`: regla WAF personalizada aplicada el 2026-10-14 (ver [[infra-produccion]]). El Worker
  no necesita una ruta de guarda sobre `s3.`; si algún día la regla desapareciera, añadirla al Worker es una tarea de [[backlog]].

## 5. Despliegue (resumen; detalle en `docs/deploy.md` §22)

1. Generar la clave: `openssl rand -hex 32`.
2. Worker: `cd media-worker && pnpm install && pnpm wrangler secret put MEDIA_SIGNING_KEY && pnpm deploy` (crea el dominio personalizado y la ruta).
3. Backend: `MEDIA_EDGE_BASE_URL=https://media.aulasvirtuales.cloud` y `MEDIA_EDGE_SIGNING_KEY=<clave>` en `/opt/aulasvirtuales/infra/.env`;
   recrear `app` ×2.
4. Workers del frontend: `STORAGE_ORIGINS` con `https://media.aulasvirtuales.cloud` añadido; `pnpm cf:deploy:public` y `pnpm cf:deploy:admin`.
5. Comprobar: `curl -I` a una URL de reproducción → 200 con `accept-ranges: bytes`; segunda petición con `Range: bytes=0-1023` → 206 y
   `cf-cache-status: HIT`; sin `sig` → 400; `sig` alterada → 403.
6. Rollback: quitar las dos variables del backend y recrear `app`: vuelve el GET prefirmado sin tocar el Worker.

## 6. Pruebas exigidas

- Worker (Vitest): vector de firma compartido con el backend (misma clave, key y exp → mismo hex); 400/403/404/405/416; 200 completo; 206 con
  `bytes=a-b`, `bytes=a-`, `bytes=-n` y rangos que cruzan trozos; segundo acceso al mismo rango no toca el bucket (doble con contador);
  cancelación del consumidor no lee trozos posteriores; `HEAD` sin cuerpo; CORS solo con el sufijo permitido; 5xx del bucket → 502 sin cachear.
- Backend: `EdgeUrlSigner` reproduce el vector compartido; `streamUrl` apagado = `downloadUrl` inline; encendido = URL del borde con `exp`
  correcto; 404 para propósitos distintos de `COURSE_VIDEO`; `playback` S3 usa `streamUrl`; `report` 204/404/422 y la línea de registro;
  `media` reservado (`SlugPolicy`); `ModularityTest`, `RlsInvariantTest`, `MessageBundlesTest` siguen en verde.
- Frontend: `NativeVideo` emite un único `report` con `startupMs` y `stalls` correctos (simulando `play`/`playing`/`waiting`); `VideoPlayer` lo
  envía con `keepalive` y no rompe si falla; CSP de `proxy.test.ts` con el origen nuevo en `STORAGE_ORIGINS`.
