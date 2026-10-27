# Videos: crear, reproducir e incrustar

Guía práctica de la API de **videos** (`/v1/videos`) y de la entrega de reproducción con token (Worker de entrega + reproductor). Complementa [`README.md`](README.md), que cubre la API de **jobs** (transcodificar un archivo y escribir HLS en tu bucket). Un video es una capa por encima del job: tú das el origen y el servicio lleva el estado, las revisiones, la reproducción protegida y los webhooks; tu bucket sigue siendo la fuente de verdad de los archivos.

El comportamiento descrito sale del código (`gateway/src/videoRoutes.ts`, `uploads.ts`, `videoSync.ts`, `playback.ts`, `origins*.ts`, `analysis/*`, `delivery/src/*`, `player/src/*`). Lo que depende del despliegue (dominio, caché) está marcado.

## Índice

1. [Conceptos](#1-conceptos)
2. [Crear un video](#2-crear-un-video)
3. [Consultar y listar](#3-consultar-y-listar)
4. [Estados](#4-estados)
5. [Reproducción: tokens y URLs](#5-reproducción-tokens-y-urls)
6. [Firmar el token en tu backend (TypeScript y Java)](#6-firmar-el-token-en-tu-backend-typescript-y-java)
7. [Incrustar el reproductor](#7-incrustar-el-reproductor)
8. [Eventos y comandos del reproductor](#8-eventos-y-comandos-del-reproductor)
9. [Ajustes del proyecto: `allowedOrigins` y `defaultTtlSec`](#9-ajustes-del-proyecto-allowedorigins-y-defaultttlsec)
10. [El original mientras se procesa](#10-el-original-mientras-se-procesa)
11. [Reprocesar](#11-reprocesar)
12. [Borrar](#12-borrar)
13. [Webhooks de video](#13-webhooks-de-video)
14. [Análisis de video: transcripción, lectura visual y resumen para tu RAG](#14-análisis-de-video)
15. [Códigos de error](#15-códigos-de-error)
16. [Comportamientos conocidos](#16-comportamientos-conocidos)
17. [Subida directa: el navegador sube el archivo al bucket](#17-subida-directa-el-navegador-sube-el-archivo-al-bucket) (crear con `source.upload`, completar, renovar, respaldo del cron, CORS del bucket, inicio rápido con `curl` y flujo multi-comunidad)

---

## 1. Conceptos

- **Video** (`vid_<ULID>`): lo que tu aplicación muestra. Tiene un origen (un objeto de tu bucket, una URL https, o un archivo que tu usuario **sube directo a tu bucket** con una URL firmada: sección [17](#17-subida-directa-el-navegador-sube-el-archivo-al-bucket)), un `externalId` opcional (tu propio id, único por proyecto) y una `collection` opcional (un agrupador libre, por ejemplo el curso).
- **Revisión** (`r1`, `r2`, ...): una corrida de transcodificación. La salida de cada revisión vive en tu bucket bajo `<rootPrefix>vp/<videoId>/r<n>/` y **no cambia nunca** después de escrita. Reprocesar crea una revisión nueva; la actual se sigue sirviendo hasta que la nueva termine bien.
- **Token de reproducción**: una firma HMAC por video y por vencimiento. Va **en la ruta** de la URL de reproducción, no en una cabecera, así que sirve igual para `<video>`, hls.js, ExoPlayer o AVPlayer. Lo firma tu backend (o te lo firma el gateway con `POST /v1/videos/:id/playback`).
- **Análisis** (`van_<ULID>`, `a1`, `a2`, ...): opcional, por video. Transcripción con tiempos, lectura visual de los fotogramas, capítulos y resumen, en archivos listos para indexar en tu RAG, bajo `<rootPrefix>vp/<videoId>/analysis/a<k>/`. Se produce **después** de `video.ready` y no afecta al video: sección [14](#14-análisis-de-video).
- **Worker de entrega**: otro Worker (`delivery`) que valida el token y sirve el HLS, el póster, el original y la página del iframe, leyendo de tu bucket. El gateway sabe su dirección por `DELIVERY_BASE_URL` (en esta guía, `$DELIVERY`).

Autenticación: igual que en jobs, `Authorization: Bearer vp_...` con la API key del proyecto. Un video de otro proyecto responde `404 NOT_FOUND`, igual que uno inexistente.

## 2. Crear un video

```bash
curl -sS -X POST "$GATEWAY/v1/videos" \
  -H "Authorization: Bearer $PROJECT_API_KEY" -H 'content-type: application/json' -d '{
  "source": { "profile": "r2-prod", "key": "uploads/abc.mp4" },
  "externalId": "curso-42-leccion-7",
  "collection": "curso-42",
  "title": "Lección 7",
  "durationSec": 720,
  "webhookUrl": "https://app.ejemplo.com/hooks/video",
  "metadata": { "lessonId": 7 }
}'
# 202 {"id":"vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W","status":"processing","statusUrl":"/v1/videos/vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W"}
```

> **¿El archivo todavía no está en un bucket?** Si lo sube tu usuario desde el navegador, no lo copies por tu servidor: pide una URL firmada con `source.upload` y deja que el navegador haga el `PUT` directo al bucket. El flujo completo (crear, subir, completar, avisos) está en la sección [17](#17-subida-directa-el-navegador-sube-el-archivo-al-bucket); aquí se describen los otros dos orígenes.

| Campo | Obligatorio | Notas |
|---|---|---|
| `source` | sí | `{ "profile": "<nombre>", "key": "<clave relativa al rootPrefix>" }` (el objeto debe existir ya), `{ "url": "https://..." }` (https pública) o `{ "upload": { "filename", "sizeBytes", "contentType", "profile"? } }` (subida directa, sección [17](#17-subida-directa-el-navegador-sube-el-archivo-al-bucket)). Un `url` que apunta a un bucket de uno de tus perfiles se resuelve como `profile` + `key`. Con `url` el original **no** se puede servir ni reprocesar |
| `externalId` | no | 1-128 caracteres de `A-Z a-z 0-9 . _ : -`. Único por proyecto: repetir la petición con el mismo origen devuelve el video existente (`200`); con otro origen es `409 EXTERNAL_ID_CONFLICT` (en una subida, «el mismo origen» es el mismo nombre de archivo, tamaño, tipo y perfil: 17.6) |
| `collection`, `title` | no | Hasta 200 caracteres |
| `preset`, `overrides` | no | Como en jobs. Por defecto, el `defaultPreset` del proyecto (`abr-h264-v2` si nadie lo cambió) |
| `output` | no | `{ "profile": "<nombre>" }`: dónde escribir la salida. Por defecto, el perfil del origen (en una subida directa, el perfil donde se sube el archivo); con origen `url`, el `defaultOutputProfileId` del proyecto (si no hay: `422 NO_OUTPUT_PROFILE`) |
| `webhookUrl` | no | https pública. Por defecto, el `webhookUrl` del proyecto. Se guarda con el video |
| `durationSec` | recomendado | Como en jobs: acota timeout y estimación de costo. En una subida directa se usa al crear y, de nuevo, al completar (17.4) |
| `metadata` | no | JSON libre (hasta 4096 bytes) |
| `autoProcess`, `retainOriginal`, `uploadTtlSec` | no | **Solo con `source.upload`** (con cualquier otro origen, `400 VALIDATION_ERROR`): si el servicio procesa solo al ver el archivo (por defecto `true`), si conserva el original (por defecto `true`) y cuánto dura la reserva de la subida en segundos (3600 a 172 800, 86 400 por defecto). Sección [17.2](#172-crear-la-reserva) |
| `analysis` | no | `{ "enabled": true, "language": "es" }` (`language` opcional): pide el análisis del video cuando quede `ready` (sección [14](#14-análisis-de-video)). Sin él, se usa el valor por defecto del proyecto (`analysisEnabledDefault`). Pedirlo con el análisis apagado en el proyecto o en el despliegue es `403 ANALYSIS_NOT_ENABLED` / `501 ANALYSIS_DISABLED` y no se crea nada |

Idempotencia: usa un `externalId` estable. Si dos peticiones con el mismo `externalId` llegan a la vez, una crea y la otra recibe el video existente; en la rara carrera en que la creación ganadora se deshace antes de que la otra la lea, responde `409 EXTERNAL_ID_CONFLICT_RETRY` y basta repetir.

Si la creación falla a medias, el servicio no deja nada ejecutándose; una creación interrumpida por completo (el Worker murió entre dos pasos) la barre el cron a los 10 minutos y deja el video `failed` con `CREATION_INTERRUPTED`.

## 3. Consultar y listar

```bash
curl -sS "$GATEWAY/v1/videos/$VIDEO_ID" -H "Authorization: Bearer $PROJECT_API_KEY"
```

```json
{
  "id": "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W",
  "status": "ready",
  "reprocessing": false,
  "externalId": "curso-42-leccion-7",
  "collection": "curso-42",
  "title": "Lección 7",
  "source": { "kind": "profile", "profile": "r2-prod", "key": "uploads/abc.mp4" },
  "currentRevision": 1,
  "durationSec": 720,
  "renditions": [
    { "name": "1080p", "width": 1920, "height": 1080, "fps": 30, "avgBitrateKbps": 910, "bytes": 547000000 },
    { "name": "720p", "width": 1280, "height": 720, "fps": 30, "avgBitrateKbps": 560, "bytes": 337000000 }
  ],
  "bytes": 1210000000,
  "error": null,
  "metadata": { "lessonId": 7 },
  "createdAt": "2026-10-22T13:00:00Z",
  "readyAt": "2026-10-22T13:06:12Z",
  "analysis": { "status": "running", "stage": "transcribe", "arev": 1, "readyAt": null, "error": null },
  "upload": null
}
```

- `upload` es `null` salvo mientras el video espera su subida (`status: "awaiting_upload"`): entonces trae `{ "expiresAt", "sizeBytes", "filename" }` (17.7).
- `renditions` y `bytes` son los de la **revisión actual** (`null` mientras no hay).
- `source` de un video por `url` es solo `{ "kind": "url" }`: la URL no se expone (puede venir firmada).
- `error` (cuando `failed`): `{ "code", "message" }` del job que falló (o `CANCELED`, `CREATION_INTERRUPTED`).
- `analysis` es el estado del análisis **más nuevo** del video (`status`: `none`, `queued`, `running`, `ready` o `failed`; sección 14.3) y `null` si el video no tiene el análisis activado y nunca tuvo uno.
- La vista nunca contiene URLs de reproducción ni presignadas; para reproducir, pide un token (sección 5).

Listar, del más nuevo al más viejo:

```bash
curl -sS "$GATEWAY/v1/videos?collection=curso-42&status=ready&limit=50" -H "Authorization: Bearer $PROJECT_API_KEY"
# {"videos":[...],"nextCursor":"MTc5...."}      -> siguiente página: ...&cursor=<nextCursor>
curl -sS "$GATEWAY/v1/videos?externalId=curso-42-leccion-7" -H "Authorization: Bearer $PROJECT_API_KEY"
```

Filtros: `status` (`awaiting_upload|created|processing|ready|failed|deleted`; `created` **no** incluye los que esperan una subida: esos son `awaiting_upload`), `collection`, `externalId`, `limit` (1-100, 25 por defecto), `cursor` (opaco; uno inválido es `400 VALIDATION_ERROR`). Los borrados quedan fuera salvo `status=deleted`.

## 4. Estados

| `status` del video | Significa |
|---|---|
| `awaiting_upload` | Reservado para una subida directa: el archivo aún no está verificado y no hay job. Dura hasta que completas la subida (o el respaldo del cron lo hace) o hasta que vence la reserva (17.9). Es **el mismo estado `created`** con una reserva de subida: la vista lo muestra aparte |
| `created` | Fila creada, aún sin job (sin reserva de subida). Es momentáneo; si pasan 10 min sin revisión el cron lo falla (`CREATION_INTERRUPTED`). Los videos que esperan una subida no entran en este barrido |
| `processing` | La primera revisión se está transcodificando |
| `ready` | Hay una revisión actual servible (`currentRevision`) |
| `failed` | La primera revisión falló y no hay otra a la que volver (`error` dice por qué), o la subida falló (`error.code`: `UPLOAD_EXPIRED`, `UPLOAD_SIZE_MISMATCH`, `UPLOAD_INVALID`) |
| `deleted` | Borrado (suave). Ya no se sirve ni se lista |

- **`reprocessing: true`** mientras hay una revisión en curso (`pending_revision`). El `status` no cambia: un video `ready` sigue `ready` y se sigue reproduciendo la revisión actual. Si el reprocesado falla, el video sigue `ready` en la misma revisión (y se envía `video.reprocess_failed`); si termina bien, la revisión nueva pasa a ser la actual.
- El endpoint `info` del Worker de entrega usa otra vista, la que necesita el reproductor: `state: "awaiting_upload" | "processing" | "ready" | "failed"` (`ready` = hay revisión actual). `awaiting_upload` es nuevo: despliega el reproductor y la entrega **antes** que el gateway (17.12).

## 5. Reproducción: tokens y URLs

### 5.1 Anatomía de las URLs

```
<delivery>/p/<projectId>/<exp>/<sig>/<videoId>/<recurso>
<delivery>/embed/<videoId>?t=<projectId>.<exp>.<sig>
```

- `<exp>`: vencimiento del token, segundos Unix. `<sig>`: 64 caracteres hex en minúsculas.
- Recursos permitidos, y solo estos: `master.m3u8`, `poster.jpg`, `info`, `original`, y `<dir>/index.m3u8`, `<dir>/init.mp4`, `<dir>/seg_NNNNN.m4s` (con `<dir>` de 2 a 12 caracteres `a-z0-9`, por ejemplo `1080p` o `audio`, y `NNNNN` de cinco dígitos). Lo demás es `404`. Solo `GET`, `HEAD` y `OPTIONS`.
- Los reproductores resuelven las URLs relativas del `master.m3u8` contra la URL del master, así que el token viaja solo en cada petición sin que tengas que reescribir nada.
- El **mismo** token vale para todos los recursos de ese video hasta `exp`.

### 5.2 El algoritmo del token (versión `v1`)

```
sig = hex_minúscula( HMAC-SHA256( clave = bytes UTF-8 del secreto,
                                  mensaje = "v1\n" + videoId + "\n" + exp ) )
```

- El mensaje usa saltos de línea `\n` literales; `exp` va como número decimal sin ceros a la izquierda.
- **El secreto se usa como sus bytes UTF-8. NO se decodifica de hex**, aunque el secreto generado por el servicio sea una cadena de 64 caracteres hex: esos 64 caracteres son la clave.
- `exp` en segundos Unix. El token **está vencido cuando `exp <= ahora`** (en el instante `exp` ya no vale). Se rechaza antes de mirar la firma.
- **Vida máxima: 24 h.** El Worker de entrega rechaza con el mismo `403` cualquier token con `exp > ahora + 86 400 + 300` (24 h más 300 s de tolerancia por desfase de reloj), aunque la firma sea correcta y también si lo firmaste tú. Un token "de un año" no sirve: firma uno nuevo por sesión de reproducción.
- La comparación en el servidor es en tiempo constante; una firma que no sea 64 hex minúsculas se rechaza sin comparar.
- Vectores de prueba generados con el `signPlayback` real: [`playback-vector.json`](playback-vector.json) (incluye un secreto con `ñ` y un emoji, para comprobar la codificación UTF-8). Tu implementación debe reproducir las 4 firmas.

### 5.3 Dos formas de obtener un token

**A. Que lo firme el gateway** (simple; una petición por reproducción):

```bash
curl -sS -X POST "$GATEWAY/v1/videos/$VIDEO_ID/playback" \
  -H "Authorization: Bearer $PROJECT_API_KEY" -H 'content-type: application/json' -d '{ "ttlSec": 7200 }'
```

```json
{
  "embedUrl": "https://video-delivery.ejemplo.com/embed/vid_01J9...?t=prj_01J8....1790007200.5d35...",
  "hlsUrl": "https://video-delivery.ejemplo.com/p/prj_01J8.../1790007200/5d35.../vid_01J9.../master.m3u8",
  "originalUrl": "https://video-delivery.ejemplo.com/p/prj_01J8.../1790007200/5d35.../vid_01J9.../original",
  "expiresAt": "2026-10-22T15:00:00Z"
}
```

El cuerpo es opcional: sin `ttlSec` se usa el `defaultTtlSec` del proyecto. `hlsUrl` es `null` hasta que hay una revisión lista; `originalUrl` es `null` si el video salió de una `url`. Un video borrado responde `404`.

**B. Firmarlo tú, sin llamar al gateway** (lo normal en producción: cero latencia y cero carga). Necesitas el **secreto de reproducción** del proyecto, que el administrador obtiene **una sola vez** al rotarlo:

```bash
curl -sS -X POST "$GATEWAY/admin/projects/$PROJECT_ID/rotate-playback-secret" -H "X-Admin-Key: $ADMIN_KEY"
# {"playbackSecret":"..."}   <- guárdalo en tu gestor de secretos; no se puede volver a leer
```

Rotarlo invalida todos los tokens firmados con el anterior (con el retraso de la sección 16). El secreto vive solo en tu backend: nunca lo envíes a un navegador o a una app.

### 5.4 TTL recomendado y renovación

- `ttlSec` / `defaultTtlSec`: de 60 a 86 400 segundos (24 h); 21 600 (6 h) por defecto.
- Los tokens que firmas tú tienen el mismo máximo: el Worker de entrega rechaza (`403`, sin leer la base) todo `exp` a más de 86 400 + 300 s del momento de la petición. Más largo no se acepta.
- Elige un TTL mayor que la duración del video más un margen (para que un usuario que pausa no pierda la sesión), y no más largo de lo que toleres que un enlace filtrado siga funcionando.
- Un token vencido responde `403` a cualquier petición. El reproductor lo detecta y emite el evento **`tokenexpired`** (sección 8): tu página pide un token nuevo a tu backend y llama al comando **`setSource`** con la base nueva y `startAt` = la posición donde estaba; la reproducción sigue sin recargar la página.

## 6. Firmar el token en tu backend (TypeScript y Java)

### TypeScript (Node 18+)

```ts
import { createHmac } from "node:crypto";

/** Token de reproducción v1: hex minúscula de HMAC-SHA256(secreto, "v1\n" + videoId + "\n" + exp). */
export function signPlayback(secret: string, videoId: string, exp: number): string {
  // El secreto se usa como sus bytes UTF-8 (NO se decodifica de hex).
  return createHmac("sha256", Buffer.from(secret, "utf8")).update(`v1\n${videoId}\n${exp}`, "utf8").digest("hex");
}

/** URLs de un video; exp en segundos Unix. */
export function playbackUrls(delivery: string, projectId: string, secret: string, videoId: string, ttlSec = 21_600) {
  const exp = Math.floor(Date.now() / 1000) + ttlSec;
  const sig = signPlayback(secret, videoId, exp);
  return {
    embedUrl: `${delivery}/embed/${videoId}?t=${projectId}.${exp}.${sig}`,
    base: `${delivery}/p/${projectId}/${exp}/${sig}/${videoId}`, // + /master.m3u8, /original, /poster.jpg
    exp,
  };
}
```

### Java 21 (solo `java.base`)

```java
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class SignPlayback {
    private SignPlayback() {}

    /** Token de reproducción v1: hex minúscula de HMAC-SHA256(secreto, "v1\n" + videoId + "\n" + exp). */
    public static String sign(String secret, String videoId, long exp) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        // El secreto se usa como sus bytes UTF-8 (NO se decodifica de hex).
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] out = mac.doFinal(("v1\n" + videoId + "\n" + exp).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(out);
    }

    /** exp en segundos Unix: ahora + ttl. */
    public static String embedUrl(String delivery, String projectId, String secret, String videoId, long ttlSec) throws Exception {
        long exp = System.currentTimeMillis() / 1000 + ttlSec;
        return delivery + "/embed/" + videoId + "?t=" + projectId + "." + exp + "." + sign(secret, videoId, exp);
    }
}
```

Ambos fragmentos se comprobaron contra los cuatro casos de [`playback-vector.json`](playback-vector.json) (Node 24 y Java 21; compila el Java con `-encoding UTF-8` si lo pruebas con el caso de `ñ`). Pruébalos tú también con tu copia antes de salir a producción.

## 7. Incrustar el reproductor

### 7.1 `<iframe>` (la forma más simple y aislada)

```html
<iframe
  src="https://video-delivery.ejemplo.com/embed/vid_01J9...?t=prj_01J8....1790007200.5d35..."
  allow="fullscreen; autoplay"
  allowfullscreen
  style="width:100%; aspect-ratio:16/9; border:0"
  title="Lección 7"></iframe>
```

- `embedUrl` sale de la sección 5. Parámetros opcionales de la página: `&start=<segundos>` (empezar ahí), `&autoplay=1` (el navegador puede exigir un gesto del usuario o audio silenciado para autoplay) y `&progress=<segundos>` (cada cuántos segundos de reproducción **efectiva** sale el evento `timeupdate`; un entero de 2 a 300, 30 por defecto; cualquier otro valor se ignora y se usa 30). Con `progress=5` tu página puede guardar la posición de reanudación sin esperar 30 s.
- La página solo se muestra dentro de los orígenes de `allowedOrigins` (sección 9): la respuesta lleva `Content-Security-Policy: ... frame-ancestors <orígenes>` (o `'none'` si la lista está vacía). No lleva `X-Frame-Options` a propósito.
- La página y el reproductor se sirven desde el origen de entrega, así que dentro del iframe todo es del mismo origen y no necesita CORS.

### 7.2 `<vp-player>` (elemento personalizado, sin iframe)

```html
<script type="module" src="https://video-delivery.ejemplo.com/assets/player.js"></script>
<vp-player
  base="https://video-delivery.ejemplo.com/p/prj_01J8.../1790007200/5d35.../vid_01J9..."
  poster="https://video-delivery.ejemplo.com/p/prj_01J8.../1790007200/5d35.../vid_01J9.../poster.jpg"
  start="30"
  autoplay></vp-player>
```

- Atributos: `base` (la base `<delivery>/p/<pid>/<exp>/<sig>/<vid>`, sin recurso final; sin query ni fragmento) o `src` (una URL `.../master.m3u8` o `.../original`, que se recorta a su base); `poster`, `start`, `autoplay`, `controls="false"` para ocultar los controles. Se leen al crearse el reproductor; cambiar `base`/`src` después reemplaza la fuente.
- Métodos: `play()`, `pause()`, `seek(segundos)`, `setSource(base, startAt?)` (devuelve `false` si la base no es válida).
- Eventos: `CustomEvent` con el nombre del evento (sección 8), que burbujean fuera del shadow DOM.
- A diferencia del iframe, aquí el reproductor corre en **tu** origen y pide el HLS al origen de entrega: hace falta **CORS** (tu origen en `allowedOrigins`, sección 9) o el navegador bloqueará las peticiones.
- Los archivos de `/assets/` (`player.js`, `embed.js` y sus chunks con hash) son públicos, sin token, con `Access-Control-Allow-Origin: *`.

### 7.3 Sin el reproductor del servicio

`hlsUrl` es un HLS estándar: sirve hls.js, ExoPlayer o AVPlayer (ver [`README.md`, sección 7.3](README.md#73-reproducción)). Con el token en la ruta no hace falta ninguna cabecera especial. Para hls.js desde otro origen necesitas CORS (sección 9).

## 8. Eventos y comandos del reproductor

### 8.1 Eventos (iframe → tu página)

El iframe hace `window.parent.postMessage(mensaje, origenDestino)` con

```json
{ "source": "vp-player", "name": "timeupdate", "detail": { "currentTime": 42.3, "duration": 720 } }
```

| `name` | `detail` | Cuándo |
|---|---|---|
| `ready` | `{ "duration": <s o null> }` (original) o `{ "hls": true }` | El video está listo para reproducir. Si el original ya se está reproduciendo cuando aparece el HLS, se emite además `{ "hls": true }` (una vez) para avisarte de que hay HLS; el reproductor cambia solo en el siguiente momento seguro (sección 10). Ese `{ "hls": true }` se anuncia una sola vez, cuando el HLS pasa a estar disponible, **aunque el cambio posterior falle** y el reproductor se quede en el original: no lo tomes como prueba de que ya se reproduce el HLS |
| `play`, `pause`, `ended` | - | Cambios de reproducción |
| `timeupdate` | `{ currentTime, duration }` | Cada 30 s de reproducción **efectiva** (no cuenta pausas ni búsquedas), o cada `progress` segundos si la página de incrustación lleva `&progress=<2..300>` (7.1): sirve para analítica y para guardar el punto de reanudación, no para una barra de progreso |
| `error` | `{ "code": "network" \| "media" \| "failed" }` | Fallo de red, de decodificación, o la base/fuente no es válida |
| `tokenexpired` | `{ "currentTime": <s> }` | El servidor respondió `403`: el token venció (o el secreto se rotó). También cuando una petición falla sin estado legible (error de red) y el `exp` de la base ya pasó según el reloj del dispositivo. Se emite una vez; el reproductor se pausa hasta que le des una fuente nueva |

`origenDestino` es el primer ancestro del iframe (`location.ancestorOrigins[0]`); si el navegador no lo da, el origen del `referrer`; en último caso `*`. Escucha filtrando `event.origin` (el origen de entrega) y `event.data.source === "vp-player"`.

### 8.2 Comandos (tu página → iframe)

`iframe.contentWindow.postMessage(comando, "https://video-delivery.ejemplo.com")`:

```json
{ "source": "vp-host", "name": "play" }
{ "source": "vp-host", "name": "pause" }
{ "source": "vp-host", "name": "seek", "time": 120 }
{ "source": "vp-host", "name": "setSource", "base": "/p/prj_01J8.../1790028800/9ab1.../vid_01J9...", "startAt": 42.3 }
```

El iframe solo obedece a su ventana padre (y, si conoce su origen, solo a ese origen). En `setSource`, `base` es la base del token nuevo (la misma forma `/p/<pid>/<exp>/<sig>/<vid>`, como ruta o como URL **del origen de entrega**; cualquier otro origen se rechaza). `startAt` (opcional, segundos) es dónde seguir.

### 8.3 Renovación del token, completa

```html
<iframe id="vp" src="..." allow="fullscreen; autoplay"></iframe>
<script>
  const DELIVERY = "https://video-delivery.ejemplo.com";
  const frame = document.getElementById("vp");
  window.addEventListener("message", async (event) => {
    if (event.origin !== DELIVERY || event.data?.source !== "vp-player") return;
    if (event.data.name !== "tokenexpired") return;
    const { base } = await (await fetch("/api/lecciones/7/playback-base")).json(); // tu backend firma un token nuevo
    frame.contentWindow.postMessage(
      { source: "vp-host", name: "setSource", base, startAt: event.data.detail.currentTime },
      DELIVERY,
    );
  });
</script>
```

Con `<vp-player>` es lo mismo con `el.addEventListener("tokenexpired", e => el.setSource(nuevaBase, e.detail.currentTime))`. La base que devuelva tu backend es `<delivery>/p/<pid>/<exp>/<sig>/<vid>` (la parte de `base` de la sección 6, o la `hlsUrl`/`originalUrl` de `POST /playback` sin el recurso final).

## 9. Ajustes del proyecto: `allowedOrigins` y `defaultTtlSec`

Los fija el administrador:

```bash
curl -sS -X PATCH "$GATEWAY/admin/projects/$PROJECT_ID" -H "X-Admin-Key: $ADMIN_KEY" -H 'content-type: application/json' -d '{
  "allowedOrigins": ["https://app.ejemplo.com", "https://cursos.ejemplo.com:8443"],
  "defaultTtlSec": 21600,
  "defaultPreset": "abr-h264-v2",
  "defaultOutputProfileId": "sp_01J...",
  "webhookUrl": "https://app.ejemplo.com/hooks/video"
}'
```

- **`allowedOrigins`**: hasta **50** entradas, cada una de una de estas dos formas, en minúsculas, sin ruta, sin barra final y sin `http`:
  - **Exacta**: `https://host[:port]` (`https://app.ejemplo.com`, `https://cursos.ejemplo.com:8443`).
  - **Comodín de subdominio**: `https://*.dominio.tld[:port]`. El `*` es **la primera etiqueta entera** y cubre **uno o más niveles** de subdominio: `https://*.ejemplo.com` admite `https://a.ejemplo.com` y `https://a.b.ejemplo.com`, pero **no** `https://ejemplo.com` (el dominio base se lista aparte, como exacta). Tras el `*` debe haber al menos dos etiquetas (`*.ejemplo.com` sí; `*.com`, `*` suelto o `https://*` no) y el puerto tiene que ser **igual** al de la entrada (sin puerto = el 443 implícito). Un parecido no cuenta: `https://evilejemplo.com` y `https://ejemplo.com.evil.com` no encajan.
  - Se guardan en minúsculas y sin duplicados. Una entrada inválida o más de 50 es `400 VALIDATION_ERROR`.

  > **Política: no registres comodines sobre sufijos compartidos** (`*.github.io`, `*.pages.dev`, `*.vercel.app`, `*.co.uk`...). El servicio solo comprueba la forma (dos etiquetas tras el `*`), **no** sabe qué sufijos son públicos: `https://*.github.io` admitiría a cualquiera que publique una página ahí. Usa comodines solo sobre dominios **tuyos**.

  Controla **dos** cosas y solo dos (más abajo, qué **no** controla):
  1. La directiva `frame-ancestors` del CSP de la página `/embed/...`: quién puede incrustar el iframe. Lista vacía = `'none'` (nadie).
  2. CORS en las respuestas de `/p/...`: si el `Origin` de la petición está en la lista, se responde `Access-Control-Allow-Origin: <ese origen>` (más `Vary: Origin` y `Access-Control-Expose-Headers`); si no, la respuesta no lleva cabeceras CORS. `OPTIONS` responde `204` con los métodos `GET, HEAD, OPTIONS`. Excepción: los errores fijos de la cadena del token en `/p/...` (`403 forbidden` y `404 not_found`) llevan `Access-Control-Allow-Origin: *` para cualquier origen, para que un `<vp-player>` en otro origen pueda leer el `403` y emitir `tokenexpired`; no llevan ningún dato del proyecto. Las respuestas correctas siguen limitadas a `allowedOrigins`, y `/embed/` nunca lleva `*`.
  
  **No** es autenticación: el token lo es. Un cliente que no es un navegador ignora CORS y `frame-ancestors`. Con la lista vacía, el `<iframe>` no se puede mostrar en ningún sitio y `<vp-player>` en otro origen no podrá leer el HLS; configúrala antes de integrar. **Tampoco** controla el CORS de **tu bucket** (el `PUT` de una subida directa lo gobierna la configuración CORS del bucket: 17.10). Un cambio llega a los espectadores en **hasta unos 60 s** (el Worker de entrega recuerda la lista 60 s).
- **Con la clave del proyecto** (sin pasar por el administrador): `GET` y `PUT /v1/allowed-origins`, sección [9.1](#91-api-de-orígenes-con-la-clave-del-proyecto). Pensado para un backend que da de alta el dominio propio de cada comunidad.
- **`defaultTtlSec`**: TTL (60-86 400) que usa `POST /v1/videos/:id/playback` cuando no envías `ttlSec`. No afecta a los tokens que firmas tú.
- `defaultPreset`: preset de los videos nuevos que no lo traen (debe ser uno conocido). `defaultOutputProfileId`: perfil de salida para videos con origen `url` (debe ser un perfil del proyecto, si no `400 VALIDATION_ERROR`; `null` lo quita). `webhookUrl`: destino por defecto de los eventos de video (`null` lo quita).
- Perfil de almacenamiento: el Worker de entrega lee tu bucket con las credenciales del perfil. Puedes darle una credencial **solo de lectura** distinta de la de escritura con `readCredentials` (`PATCH /admin/projects/:id/storage-profiles/:profileId` con `{ "readCredentials": { "accessKeyId": "...", "secretAccessKey": "..." } }`; `null` la quita y entonces se usan las normales).

### 9.1 API de orígenes con la clave del proyecto

Un backend multi-comunidad no puede pedir a un administrador que registre cada dominio. Con la clave de API del proyecto (`Authorization: Bearer vp_...`, sin ningún id de proyecto en la ruta: la clave solo alcanza **su** lista):

```bash
curl -sS "$GATEWAY/v1/allowed-origins" -H "Authorization: Bearer $PROJECT_API_KEY"
# 200 {"origins":["https://app.ejemplo.com","https://*.cursos.ejemplo.com"],"max":50}

curl -sS -X PUT "$GATEWAY/v1/allowed-origins" -H "Authorization: Bearer $PROJECT_API_KEY" -H 'content-type: application/json' -d '{
  "origins": ["https://app.ejemplo.com", "https://*.cursos.ejemplo.com", "https://aula.comunidad-42.org"]
}'
# 200 {"origins":[...la lista guardada, normalizada...],"max":50}
```

- **`PUT` reemplaza la lista completa** (no hay «añadir»): evita carreras de «leer y añadir». Guarda tu lista maestra en tu base y envía siempre la lista entera. Para quitar un dominio, envía la lista sin él; `{ "origins": [] }` la vacía.
- Mismas reglas que en el administrador (sección 9, comodines incluidos): minúsculas y sin duplicados (se conserva la primera aparición); una entrada inválida o más de 50 es `400 VALIDATION_ERROR` y **no se escribe nada**. El cuerpo no admite más campos que `origins`.
- Un `PUT` idéntico (mismas entradas **en el mismo orden**) responde `200` sin escribir ni auditar; cambiar solo el orden cuenta como un cambio.
- Cada cambio real se audita como `project.allowed_origins_changed` (se ve en el panel; el actor es el sistema, `via = system`, con `source: "api_key"`, el `keyId` de la clave que lo hizo y el número de entradas `count`; nunca la lista ni la clave).
- Llega a los espectadores en hasta unos 60 s (caché de la entrega).
- Sin clave o con una inválida o revocada, `401 UNAUTHORIZED`.

## 10. El original mientras se procesa

Mientras la primera revisión se transcodifica (y también después), `.../original` sirve el archivo de origen **desde tu bucket**, con soporte de `Range` (`206`, `Content-Range`, `Accept-Ranges: bytes`), así el usuario ve el video casi al instante:

```bash
curl -sS -H 'Range: bytes=0-1023' -o /dev/null -D - "$ORIGINAL_URL"      # HTTP/2 206, content-range: bytes 0-1023/<tamaño>
```

- El `info` del video dice qué hay: `{"state":"processing","sources":{"hls":null,"original":"original"},...}`; al terminar, `sources.hls` pasa a `"master.m3u8"`. El reproductor del servicio consulta `info`, reproduce el original y cambia a HLS cuando está listo.
- **Cuándo cambia del original al HLS (solo en un momento seguro).** El reproductor **nunca** cambia de fuente en mitad de la reproducción. Cuando aparece el HLS mientras el original **se está reproduciendo**, sigue con el original (y emite `ready` con `{ "hls": true }`, 8.1) y cambia a HLS **en el siguiente momento seguro**: cuando el espectador **pausa**, o cuando el original **termina**. Si el HLS aparece cuando el original **ya está en pausa o terminado**, cambia **de inmediato**; y si el espectador aún no había empezado a reproducir, cambia sin más. Al cambiar conserva la posición (0 si había terminado), el estado de pausa, el volumen, el silencio y la velocidad. Una pausa causada por una búsqueda no cuenta como momento seguro. Si el HLS no se puede montar, el original vuelve en el mismo punto, sin reintentos ni error.
- **Mientras el video espera su subida** (`awaiting_upload`) el `info` dice `{"state":"awaiting_upload","sources":{"hls":null,"original":null},...}` y el reproductor muestra «Subiendo el video...» (y sigue consultando). **No hay original** que servir: `…/original` responde `404` aunque el token sea válido, porque el objeto aún no está confirmado. Lo mismo tras una subida fallida (el servicio borró el objeto): `state: "failed"` y `…/original` `404`. Las rutas HLS (`master.m3u8`, segmentos) responden `404` hasta que hay una revisión lista.
- Solo se sirve si el origen es un objeto de un perfil (`sources.original` es `null` para orígenes por `url`).
- Con `retainOriginal: false` en una subida directa, el original se **borra al quedar el video `ready`**: durante el procesamiento se reproduce, después `…/original` da `404` (y el reproductor ya usa el HLS). Con `true` (por defecto) se conserva y permite reprocesar (sección 11).
- El `Content-Type` se reenvía solo si es de video (`video/mp4`, `video/webm`, `video/quicktime`, `video/x-matroska`); otro tipo sale como `application/octet-stream`. La respuesta es `Cache-Control: private, no-cache`.
- Un original que el navegador no sabe reproducir (códec, contenedor) no se transcodifica al vuelo: el reproductor muestra "procesando" hasta que haya HLS.

## 11. Reprocesar

```bash
curl -sS -X POST "$GATEWAY/v1/videos/$VIDEO_ID/reprocess" \
  -H "Authorization: Bearer $PROJECT_API_KEY" -H 'content-type: application/json' -d '{ "preset": "abr-h264-v2" }'
# 202 {"id":"vid_...","status":"ready","pendingRevision":2,"statusUrl":"/v1/videos/vid_..."}
```

El cuerpo es opcional (`preset`, `overrides`); sin él, mismo preset de la revisión actual. Reglas:

- Solo un video `ready` o `failed` y con revisión (`409 REPROCESS_NOT_ALLOWED` si no, o si está borrado). Uno solo a la vez: `409 REPROCESS_IN_PROGRESS`.
- Necesita el original: solo videos con origen en un perfil (`422 SOURCE_NOT_REPROCESSABLE` para `url` o si el perfil ya no existe). Una subida directa creada con `retainOriginal: false` **no se puede reprocesar** una vez `ready`: su original ya se borró y el intento responde `422 INPUT_UNREACHABLE` (no queda ningún reprocesado a medias).
- La revisión nueva escribe en `vp/<id>/r<n>/`; **no pisa nada**. Mientras tanto se sirve la actual. Al terminar bien, la nueva pasa a ser la actual (`video.ready` con `rev: n`); si falla, `video.reprocess_failed` y sigue la actual.
- Las URLs de segmentos son por revisión y sus caches (30 días, inmutables) nunca se mezclan entre revisiones.

## 12. Borrar

```bash
curl -sS -X DELETE "$GATEWAY/v1/videos/$VIDEO_ID?deleteFiles=true" -H "Authorization: Bearer $PROJECT_API_KEY"
# 200 {"deleted":true,"filesDeleted":true,"video":{...,"status":"deleted"}}
```

- El borrado es **suave y primero**: el video pasa a `deleted` (deja de servirse y de listarse, y su `externalId` queda libre para otro video) y se cancela lo que siga corriendo para él. Borrar dos veces no hace nada más (y un reintento termina un borrado interrumpido).
- `deleteFiles=false` (por defecto) deja los archivos en tu bucket. `deleteFiles=true` borra todo lo que hay bajo `<rootPrefix>vp/<videoId>/` (todas las revisiones) en el bucket de salida y, si el video salió de una **subida directa**, también **su original** (`vp/<videoId>/source/`: es del servicio, lo creó la subida), incluso si el video aún espera la subida o falló. **Nunca** borra el original de un origen `profile` + `key` (es tuyo), aunque estuviera bajo ese prefijo. `filesDeleted` dice si se completó; si es `false`, repite el `DELETE`. Un fallo al borrar archivos nunca hace fallar la petición.
- Borrar un video con un análisis en curso lo cancela (`CANCELED`, sin webhook); `deleteFiles=true` borra también `analysis/` (los archivos del análisis viven bajo `vp/<videoId>/`).
- `GET /v1/videos/:id` de un video borrado sigue respondiendo (`status: "deleted"`); la reproducción y `POST /playback` dan `404`.

## 13. Webhooks de video

Si el video (o el proyecto) tiene `webhookUrl`, el servicio envía un `POST` firmado por estos eventos (cabecera `X-Video-Event`):

| Evento | Cuándo |
|---|---|
| `video.ready` | Una revisión terminó bien (la primera, o un reprocesado) |
| `video.failed` | La primera revisión falló (o se canceló, o la creación se interrumpió): no hay nada que reproducir |
| `video.reprocess_failed` | Un reprocesado falló; el video sigue `ready` en su revisión anterior |
| `video.analysis_ready` | El análisis del video terminó y sus archivos están en tu bucket (sección 14.6) |
| `video.analysis_failed` | El análisis falló de forma definitiva (no se envía si se canceló porque borraste el video) |
| `video.upload_completed` | Una subida directa se verificó y arrancó la primera revisión (por tu `complete` o por el respaldo del cron). **Una vez por video** (17.4) |
| `video.upload_failed` | Una subida directa falló: la reserva venció (`UPLOAD_EXPIRED`), el tamaño no coincide (`UPLOAD_SIZE_MISMATCH`) o el archivo no es un video (`UPLOAD_INVALID`); el código va en `video.error.code`. **No** se envía además `video.failed` |

Cuerpo:

```json
{
  "event": "video.ready",
  "rev": 2,
  "video": { "id": "vid_01J9...", "status": "ready", "reprocessing": false, "currentRevision": 2, "...": "la vista de la sección 3" }
}
```

- `rev` es la revisión que originó el evento; `video` es la vista del video **en el momento del envío**, no en el momento en que ocurrió el evento. En un reintento tardío (los reintentos van a 1, 5, 15, 60 y 180 minutos) puede traer un `currentRevision` o un `status` más nuevos que `rev`: tu receptor debe reconciliar con `video`, no asumir que `rev` es la actual. Si el video se borra antes de la entrega, no se envía nada.
- Los eventos `video.analysis_*` llevan otro cuerpo, `{ event, arev, analysis, video }` (sección 14.6); los `rev` de arriba no se aplican a ellos.
- Los eventos `video.upload_*` llevan exactamente `{ "event", "video" }`: **sin `rev`** (no pertenecen a ninguna revisión) y con la vista del video **en el momento del envío**. En `video.upload_failed`, `video.error` es `{ "code", "message" }`. Ejemplos exactos (una prueba del gateway comprueba que son lo que el servicio envía): [`upload-completed.example.json`](upload-completed.example.json) y [`upload-failed.example.json`](upload-failed.example.json). Van a la `webhookUrl` del video y, si no tiene, a la del proyecto; si no hay ninguna, no se envía nada, y si el video se borra antes de la entrega tampoco. Tu `metadata` y tu `externalId` vuelven dentro de `video`, para enrutar sin consultar tu base.
- **Orden y duplicados de los eventos de subida.** Son «al menos una vez» y pueden llegar **desordenados** (un reintento tardío de `video.upload_completed` puede llegar después de `video.ready`). Trátalos como un aviso: reconcilia con `video.status` (que es el del momento del envío) y **nunca bajes** un video `ready` a `processing`. Deduplica con `video.id` + `X-Video-Event`.
- Los eventos `job.*` **no** se envían para los jobs de un video; solo los `video.*`.
- Cabeceras, firma (`X-Video-Signature`, `X-Video-Timestamp`), idempotencia ("al menos una vez"), reintentos y verificadores listos para copiar (Node/Next.js y Java, con su vector): las mismas que las de los jobs, en [`README.md`, sección 5](README.md#5-el-contrato-del-webhook), [`verify-webhook.ts`](verify-webhook.ts) y [`VerifyWebhook.java`](VerifyWebhook.java). Se firma el **cuerpo crudo**.
- El webhook es un aviso; el estado verdadero está en `GET /v1/videos/:id`. Úsalo de respaldo si dudas de una entrega.

## 14. Análisis de video

El servicio puede, además de transcodificar, **analizar** cada video: una transcripción con tiempos, qué se ve en pantalla en cada tramo (diapositivas, pizarra, código, con el texto que aparece), capítulos, un resumen en tres niveles y los conceptos nombrados. Todo se entrega en un formato listo para tu **RAG**: trozos de texto con `startSec` y `endSec`, que tú incrustas (embeddings) e indexas. Lo pedagógico (cuadros sinópticos, evaluaciones, el tutor) lo construyes tú sobre eso; el servicio entrega la materia prima.

Lo esencial:

- El análisis ocurre **después** de `video.ready` y **nunca afecta al video**: si falla, el video sigue `ready` y reproduciéndose; solo el análisis queda `failed`.
- Es **opt-in en dos niveles**: el proyecto enciende la función (interruptor del proyecto) y cada video se analiza solo si lo pides (al crearlo, después, o por defecto del proyecto).
- Es **asíncrono**: tarda de minutos a un par de horas según la duración y la carga. Nunca esperes en línea; recoge el resultado por webhook (o sondeando de vez en cuando).
- Los archivos resultantes viven en **tu bucket**, bajo `<rootPrefix>vp/<videoId>/analysis/a<k>/`, y no cambian nunca una vez escritos. Un reanálisis crea `a<k+1>` y deja el anterior.

> **Privacidad: al activar el análisis, parte del contenido sale del servicio.** El **audio** del video (troceado en MP3 de hasta 10 minutos) se envía a **Cloudflare Workers AI** (Whisper) para transcribirlo, y los **fotogramas clave** del video y el **texto de la transcripción** se envían a **Anthropic** (Claude) a través del AI Gateway de Cloudflare del operador (`ai.kiwikoders.com`, con la clave de Anthropic del operador: tú no pones ninguna). Anthropic no entrena con los datos de su API. Los fotogramas llegan a Anthropic como URLs presignadas de tu bucket, válidas 1 hora. Por eso el proyecto lo **activa a sabiendas** (nada se envía a ningún proveedor de un proyecto que no lo haya encendido), y es tu responsabilidad informar a quienes aparecen o hablan en los videos de que se procesan así. En los registros y la base del servicio quedan solo estados, contadores y códigos de error: ningún texto de la transcripción, del OCR ni de los modelos. El operador mantiene **desactivado el registro de peticiones y respuestas** del AI Gateway para este servicio, de modo que tampoco quedan ahí la transcripción ni las URLs de los fotogramas.

### 14.1 Inicio rápido

1. **Enciende la función en el proyecto.** Un propietario o administrador del proyecto lo hace en el panel (**Ajustes > Análisis de video**), o el operador por la API de administración:

   ```bash
   curl -sS -X PATCH "$GATEWAY/admin/projects/$PROJECT_ID" -H "X-Admin-Key: $ADMIN_KEY" -H 'content-type: application/json' \
     -d '{ "analysisEnabled": true, "analysisLanguage": "es", "analysisOutputLanguage": "es" }'
   ```

   Si el despliegue tiene el análisis apagado, todo lo que lo pida responde `501 ANALYSIS_DISABLED` (consúltalo con el operador). El tope de minutos mensuales (`analysisMinutesLimit`) lo fija solo un operador.

2. **Crea el video pidiendo el análisis:**

   ```bash
   curl -sS -X POST "$GATEWAY/v1/videos" -H "Authorization: Bearer $PROJECT_API_KEY" -H 'content-type: application/json' -d '{
     "source": { "profile": "r2-prod", "key": "uploads/abc.mp4" },
     "externalId": "curso-42-leccion-7",
     "durationSec": 3480,
     "webhookUrl": "https://app.ejemplo.com/hooks/video",
     "analysis": { "enabled": true, "language": "es" }
   }'
   ```

3. **Espera los webhooks.** Primero llega `video.ready` (como siempre); cuando el análisis termina llega `video.analysis_ready` con el `arev` (la versión) del análisis, o `video.analysis_failed`.
4. **Lee el análisis (`GET .../analysis`) y descarga los trozos:** `GET /v1/videos/$VIDEO_ID/analysis` devuelve URLs presignadas de los archivos (14.4); descarga `chunks.jsonl`, incrusta cada línea e indexa (ejemplo completo en 14.7).

### 14.2 Cómo pedir el análisis desde tu backend

Tres formas, todas con la API key del proyecto y con el interruptor del proyecto encendido (si no: `403 ANALYSIS_NOT_ENABLED`).

**1. Automático al crear.** `POST /v1/videos` con `"analysis": { "enabled": true, "language": "es" }` (`language` es opcional: un código como `es` o `pt-BR`; sin él se usa el del proyecto, luego el de la pista de audio y, si no hay, Whisper lo detecta). Si **no** envías `analysis`, el video se analiza solo cuando el proyecto tiene encendido `analysisEnabledDefault`; con `"analysis": { "enabled": false }` se omite aunque el proyecto lo tenga por defecto. El análisis se encola solo cuando el video queda `ready`. Es el camino de "cada clase subida tiene su resumen". Un `POST` repetido con el mismo `externalId` (la respuesta idempotente de la sección 2) vuelve a comprobar los interruptores (`403`/`501` si piden `enabled: true` y están apagados) y **nunca cambia** el ajuste de análisis del video ya creado.

**2. Bajo demanda, después.** `POST /v1/videos/:id/analysis` sobre un video `ready` (lo crearas con o sin análisis). Activa el análisis para ese video y lo encola:

```bash
curl -sS -X POST "$GATEWAY/v1/videos/$VIDEO_ID/analysis" -H "Authorization: Bearer $PROJECT_API_KEY"
# 202 {"analysisId":"van_01JB3V8Q2M7K4R9T5X6N0P1S2D","arev":1,"status":"queued"}
```

Es el camino de "el profesor pidió el resumen" o de analizar tu catálogo existente poco a poco. El cuerpo es opcional; la petición es **idempotente**: si ya hay un análisis `queued` o `running` del video, responde `202` con el mismo `analysisId`. Si el video ya tiene uno `ready`, responde `409 ANALYSIS_EXISTS` (con `analysisId` y `arev` junto a `error`) salvo que envíes `{ "reanalyze": true }`. Solo se pide sobre un video `ready` con revisión actual lista: uno en proceso, fallido o borrado responde `409 VIDEO_NOT_READY` (y un id que no es de tu proyecto, `404`).

**3. Reanálisis.** `POST /v1/videos/:id/analysis {"reanalyze": true}` cuando quieras repetirlo (por ejemplo, después de que el operador cambie el modelo o el prompt): crea `a<k+1>` y el anterior sigue disponible con `?arev=`. Por defecto reutiliza el audio y los fotogramas ya extraídos del análisis `ready` anterior si siguen siendo los de la misma revisión y la misma versión del extractor; con `{ "reanalyze": true, "regenerateAssets": true }` los extrae de nuevo. (`regenerateAssets` solo tiene efecto cuando la petición crea un análisis nuevo.) Tras un análisis `failed`, repite el `POST` (con `reanalyze: true` si antes había uno `ready`) para crear otro; si no hay ningún análisis `ready`, vuelve a extraer el audio y los fotogramas.

Los topes pueden negar la petición: `429 BUDGET_EXCEEDED` si se agotó el presupuesto mensual del proyecto o su tope de minutos de análisis, y `429 RATE_LIMITED` (el mismo límite de peticiones que los jobs). Tras un `429 BUDGET_EXCEEDED` el video **queda activado** para análisis: repite la petición cuando el presupuesto lo permita. Y si el tope se agota al quedar `ready` un video con análisis automático, el análisis queda `failed/BUDGET_EXCEEDED` y llega `video.analysis_failed`: pídelo después con la forma 2 cuando el presupuesto lo permita.

### 14.3 Estados: dónde ver el progreso

`GET /v1/videos/:id` (y la lista) trae el campo `analysis` con el análisis **más nuevo** del video:

```json
"analysis": { "status": "running", "stage": "describe", "arev": 1, "readyAt": null, "error": null }
```

| `status` | Significa |
|---|---|
| `none` | El video tiene el análisis activado pero aún no hay ninguno (sigue procesándose). Si el tope se agota al quedar `ready`, el análisis queda `failed/BUDGET_EXCEEDED` y llega `video.analysis_failed` |
| `queued` | Encolado, aún sin empezar |
| `running` | En curso; `stage` dice dónde está: `assets` (extracción de audio y fotogramas, en la GPU), `transcribe`, `describe` (fotogramas), `synthesize` (capítulos y resumen) o `publish` |
| `ready` | Terminado: `GET .../analysis` entrega los archivos |
| `failed` | Falló: `error.code` dice por qué (tabla de abajo) |

`analysis` es `null` solo si el video no tiene el análisis activado y nunca tuvo uno. Un reanálisis en curso o fallido **no quita** el análisis `ready` anterior: `GET .../analysis` sigue sirviendo el último `ready` (el campo `analysis` del video, en cambio, muestra el más nuevo).

Códigos de `analysis.error.code` (siempre solo el código, sin texto del contenido):

| Código | Qué pasó |
|---|---|
| `ASSETS_FAILED` | Falló la extracción de audio y fotogramas del HLS (o se agotaron sus reintentos) |
| `ASR_FAILED` | Falló la transcripción |
| `VISION_FAILED` | Falló la lectura de los fotogramas |
| `SYNTH_FAILED` | Falló la síntesis (capítulos, resumen, conceptos) |
| `PUBLISH_FAILED` | Falló la escritura final (p. ej. el perfil de almacenamiento ya no existe) |
| `BUDGET_EXCEEDED` | Se agotó el presupuesto mensual o el tope de minutos de análisis al quedar `ready` el video (análisis automático) o durante el proceso. No se consumió proveedor en la etapa que lo detectó |
| `CANCELED` | Borraste el video mientras se analizaba (no genera webhook) |

Cada etapa se reintenta sola varias veces con espera creciente antes de fallar, y guarda su resultado en tu bucket: un fallo en la síntesis no repite la transcripción.

### 14.4 Recoger el resultado

**Por webhook (lo normal).** Mismo destino, mismas cabeceras, firma y reintentos que los demás eventos de video (sección 13): `X-Video-Event: video.analysis_ready` o `video.analysis_failed`. Cuando llegue `video.analysis_ready`, llama a `GET /v1/videos/:id/analysis?arev=<el arev del evento>`.

**`GET /v1/videos/:id/analysis[?arev=n]`:**

```json
{
  "id": "van_01JB3V8Q2M7K4R9T5X6N0P1S2D",
  "status": "ready",
  "stage": "publish",
  "arev": 1,
  "readyAt": "2026-10-25T16:42:10Z",
  "error": null,
  "language": "es",
  "outputLanguage": "es",
  "inputs": { "sourceRevision": 1, "assetsVersion": "1", "asrModel": "@cf/openai/whisper-large-v3-turbo", "visionModel": "claude-haiku-5-5", "synthModel": "claude-sonnet-5-5", "promptVersion": "1.1" },
  "stats": { "audioChunks": 6, "frames": 58, "tokens": { "vision": { "in": 71000, "out": 6200 }, "synth": { "in": 25800, "out": 9100 } }, "estimatedUsd": 0.2018, "chunks": 212, "analysisCostUsd": 0.1818 },
  "artifacts": {
    "knowledge":  "https://…/vp/vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W/analysis/a1/knowledge.json?X-Amz-…",
    "chunks":     "https://…/vp/vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W/analysis/a1/chunks.jsonl?X-Amz-…",
    "transcript": "https://…/vp/vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W/analysis/a1/transcript.json?X-Amz-…",
    "frames":     "https://…/vp/vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W/analysis/a1/frames.json?X-Amz-…",
    "markdown":   "https://…/vp/vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W/analysis/a1/knowledge.md?X-Amz-…"
  }
}
```

- Sin `arev` sirve el análisis `ready` vigente del video; con `arev`, esa versión. La respuesta siempre lleva `Cache-Control: no-store`. Una lectura sigue funcionando aunque después se apague la función del proyecto.
- Las URLs de `artifacts` son **presignadas por 3600 s (1 hora)**: descarga con un `GET` normal **sin** cabecera `Authorization` (la firma va en la propia URL); cuando venzan, vuelve a pedir `GET .../analysis`. Se firman con las credenciales del perfil de almacenamiento: la URL deja ver el id de la clave de acceso (nunca el secreto); no las guardes ni las registres.
- **También puedes leer directo de tu bucket**, con tus propias credenciales: `<rootPrefix>vp/<videoId>/analysis/a<k>/chunks.jsonl` (y los demás nombres de 14.5). Es lo habitual si ya tienes un cliente S3.
- Errores: `404` si el video no existe (o está borrado), o no tiene ningún análisis (o no existe el `arev` pedido); `409 ANALYSIS_NOT_READY` con el campo `analysis` (`{ id, status, stage, arev, readyAt, error }`) junto a `error` si el análisis está en curso o falló; `409 PROFILE_MISSING` si se borró el perfil de almacenamiento donde está (no se pueden firmar sus URLs).

**Sondeo (respaldo del webhook).** Mira `analysis.status` en `GET /v1/videos/:id` cada pocos minutos (nunca por segundo) y, cuando sea `ready`, sigue como arriba. El webhook es un aviso: el estado verdadero es este.

### 14.5 Qué hay en cada archivo

Todo bajo `<rootPrefix>vp/<videoId>/analysis/a<k>/`. Los tiempos son **segundos desde el inicio del video**, en la misma línea de tiempo que el reproductor (la extracción sale del HLS ya escrito, no del original).

| Archivo | Para qué |
|---|---|
| `chunks.jsonl` | **El que indexas.** Una línea JSON por trozo, con tiempos, listo para incrustar |
| `knowledge.json` | La fuente de verdad estructurada: resumen, capítulos, conceptos, momentos destacados, preguntas, transcripción por segmentos y lectura visual. Esquema: [`contract/knowledge.schema.json`](../../contract/knowledge.schema.json) (JSON Schema 2020-12; `schemaVersion: 1`, cambia solo si cambia la forma) |
| `knowledge.md` | Lo mismo en Markdown legible (resumen, capítulos con `[mm:ss]`, conceptos, destacados y preguntas): para mostrar o descargar tal cual |
| `transcript.json` | La transcripción completa con **tiempos por palabra**: `{ language, segments: [{ start, end, text, words: [{ word, start, end }] }], provider, model }` |
| `frames.json` | La lectura de cada fotograma clave: `{ frames: [{ t, kind, text, description, changedFromPrevious }], usage, model, promptVersion }`, con `kind` ∈ `slide`, `whiteboard`, `code`, `screen`, `person`, `other`; `text` es el OCR literal y `description` una o dos frases |

Bajo el mismo prefijo hay además archivos de trabajo (`raw/`: el audio y los fotogramas extraídos y su `manifest.json`; `transcript/`, `frames/`, `windows/` y `global.json`: resultados parciales). **No son parte del contrato**: pueden cambiar entre versiones del extractor y no se firman en la API; no dependas de ellos. (`knowledge.json` referencia fotogramas en `chapters[].frameRefs`, rutas relativas a `vp/<videoId>/`, p. ej. `analysis/a1/raw/frames/12.480.jpg`; con reutilización apuntan al `a<j>` que extrajo el material, que el reanálisis no copia: para tenerlos bajo el análisis nuevo usa `regenerateAssets`.)

**`knowledge.json`** (abreviado):

```json
{
  "schemaVersion": 1,
  "videoId": "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W", "arev": 1, "sourceRevision": 1,
  "language": "es", "outputLanguage": "es", "durationSec": 3480.2,
  "summary": { "oneLine": "…", "paragraph": "…", "detailed": "…" },
  "chapters": [
    { "index": 1, "title": "La derivada como razón de cambio", "startSec": 0, "endSec": 412.5, "summary": "…", "keyPoints": ["…"], "frameRefs": ["analysis/a1/raw/frames/12.480.jpg"] }
  ],
  "concepts": [ { "term": "Velocidad instantánea", "definition": "…", "firstSeenSec": 95.1, "chapter": 1 } ],
  "highlights": [ { "sec": 1210.0, "title": "Definición formal", "why": "…" } ],
  "questions": [ { "sec": 1500.2, "text": "…" } ],
  "transcript": { "segments": [ { "start": 0.0, "end": 4.2, "text": "…" } ] },
  "visual": [ { "t": 12.0, "kind": "slide", "text": "…", "description": "…" } ],
  "inputs": { "assetsVersion": "1", "asrModel": "…", "visionModel": "…", "synthModel": "…", "promptVersion": "1.1" },
  "stats": { "audioChunks": 6, "frames": 58, "tokens": { "vision": { "in": 0, "out": 0 }, "synth": { "in": 0, "out": 0 } }, "estimatedUsd": 0.2018 }
}
```

- `language` es el idioma hablado del video (`null` si no se pudo fijar). `outputLanguage` es el de los títulos, resúmenes y definiciones: el `analysisOutputLanguage` del proyecto si lo fijó, si no el idioma hablado (y `es` si no hay).
- Los resúmenes, capítulos y conceptos los redacta un modelo: pueden contener errores; trátalos como ayuda, no como verdad. Sus **tiempos** se acotan antes de guardarlos (se descartan los que caen fuera del video, y los capítulos quedan ordenados y contiguos, de 0 a `durationSec`), y los de los fotogramas y los segmentos vienen siempre de la extracción y de Whisper, nunca los inventa el modelo.

**`chunks.jsonl`** (una línea por trozo; el cliente añade el vector). Tres líneas de ejemplo (los textos se acortan aquí):

```jsonl
{"id":"vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W:a1:c0001","videoId":"vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W","arev":1,"kind":"summary","chapter":null,"startSec":0,"endSec":3480.2,"text":"Introducción a la derivada como razón de cambio: de la velocidad media a la instantánea, con la regla de la potencia.","lang":"es"}
{"id":"vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W:a1:c0009","videoId":"vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W","arev":1,"kind":"transcript","chapter":2,"startSec":412.5,"endSec":471.8,"text":"Entonces, si la posición es x al cuadrado, la velocidad instantánea es dos x. Fíjense que no estamos dividiendo entre cero, estamos tomando el límite cuando h tiende a cero (…)","lang":"es"}
{"id":"vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W:a1:c0010","videoId":"vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W","arev":1,"kind":"visual","chapter":2,"startSec":430,"endSec":498.5,"text":"[slide] Diapositiva con la definición formal de la derivada como límite del cociente incremental.\nTexto en pantalla: f'(x) = lim h→0 [f(x+h) − f(x)] / h","lang":"es"}
```

- `id`: `<videoId>:a<k>:c<NNNN>`, numerado desde 1 en el orden del archivo (por `startSec`; a igual instante: `summary`, `chapter`, `transcript`, `visual`, `concept`). Estable dentro de un `arev`; cambia al cambiar de `arev`. Úsalo como id del punto en tu índice: reindexar el mismo análisis lo sobrescribe.
- `kind`: `transcript` (ventanas de 200 a 400 palabras de segmentos completos, solapadas un segmento: la última, o una que se cierra antes porque el siguiente segmento no cabe, puede tener menos; un segmento de más de 400 palabras va solo), `visual` (OCR más descripción de un fotograma: `[<tipo>] <descripción>` y, si hay, `Texto en pantalla: <OCR>`; el rótulo «Texto en pantalla:» va siempre en español), `chapter` (título, resumen y puntos clave del capítulo), `summary` (una línea por cada nivel del resumen, sobre todo el video) y `concept` (`término: definición`, sobre el rango de su capítulo).
- `chapter`: el índice del capítulo en que empieza el trozo; `null` en los `summary`. `lang`: el idioma hablado en los `transcript`, `outputLanguage` en los demás.
- Todo trozo cumple `startSec < endSec`. Los trozos `transcript` empiezan y terminan en el borde de un segmento de Whisper (los tiempos por palabra están en `transcript.json`).
- **Enlace profundo:** como todo trozo lleva `startSec`, tu tutor puede enlazar al segundo exacto con el comando `seek` del reproductor ([sección 8.2](#82-comandos-tu-página--iframe)): `{ "source": "vp-host", "name": "seek", "time": <startSec> }`. Los `summary` empiezan en 0 y los `concept` en el inicio de su capítulo.
- Tamaño: del orden de 1 a 2 MB por hora de clase.

### 14.6 El webhook `video.analysis_ready` (y `video.analysis_failed`)

Se envía a `videos.webhook_url`, o si no al `webhookUrl` del proyecto, con las mismas cabeceras (`X-Video-Event`, `X-Video-Timestamp`, `X-Video-Signature`), la misma firma sobre el **cuerpo crudo**, el mismo "al menos una vez" y los mismos reintentos (1, 5, 15, 60 y 180 min) que los demás eventos de video: [`README.md`, sección 5](README.md#5-el-contrato-del-webhook) y los verificadores listos [`verify-webhook.ts`](verify-webhook.ts) y [`VerifyWebhook.java`](VerifyWebhook.java). Cuerpo (ejemplo completo: [`analysis-ready.example.json`](analysis-ready.example.json)):

```json
{
  "event": "video.analysis_ready",
  "arev": 1,
  "analysis": { "id": "van_01JB3V8Q2M7K4R9T5X6N0P1S2D", "status": "ready", "stage": "publish", "arev": 1, "readyAt": "2026-10-25T16:42:10Z", "error": null },
  "video": { "id": "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W", "status": "ready", "...": "la vista de la sección 3, con su campo analysis" }
}
```

- `analysis` es la vista del análisis **que originó el evento**; `video` es la vista del video **en el momento del envío**, y su campo `analysis` es el del análisis más nuevo del video (puede ser otro `arev` si pediste un reanálisis mientras tanto). Para el evento, manda `arev` y `analysis`.
- `video.analysis_failed` lleva el mismo cuerpo con `analysis.status: "failed"` y `analysis.error: { "code": "ASR_FAILED" }` (solo el código). Se envía tras un fallo definitivo, **salvo** `CANCELED` (el video se borró: no se avisa de nada). Si el video se borra antes de la entrega, no se envía nada.
- `video.analysis_ready` se intenta enviar en el mismo instante en que el análisis queda listo; si falla, los reintentos los hace el cron. `video.analysis_failed` lo envía el cron, normalmente en el minuto siguiente.
- **Idempotencia:** deduplica con la pareja `analysis.id` + `X-Video-Event`. El cuerpo no lleva ningún texto del análisis: solo estados.

### 14.7 Ejemplo: al recibir `video.analysis_ready`, indexar `chunks.jsonl`

El flujo, en ambos lenguajes: (1) verifica la firma sobre el cuerpo crudo con los verificadores de la carpeta (no los dupliques); (2) responde `200` enseguida y haz el trabajo lento fuera de la petición; (3) `GET /v1/videos/:id/analysis?arev=<arev>`; (4) descarga `chunks.jsonl` desde la URL presignada; (5) parte las líneas, incrusta cada `text` y súbelo a tu índice con los metadatos `{ videoId, arev, kind, startSec, endSec, chapter }`; (6) **solo después** borra los puntos de los `arev` anteriores de ese video, para que nunca haya un hueco en las búsquedas.

> Ilustrativos: `embed` y `index` son tu cliente de embeddings y tu índice vectorial (pgvector, Qdrant, ...). El TypeScript se compiló con `tsc --strict` y el Java con `javac` 21 y Jackson antes de publicarlos; lo demás (colas, reintentos, persistencia) adáptalo a tu proyecto.

**TypeScript (Node 18+; con `verify-webhook.ts` copiado a tu proyecto)**

```ts
import { verifyWebhook } from "./verify-webhook"; // docs/integration/verify-webhook.ts

const GATEWAY = process.env.VIDEO_GATEWAY_URL!; // p. ej. https://video-api.kiwikoders.com
const API_KEY = process.env.VIDEO_API_KEY!; // vp_... (solo en el backend)
const WEBHOOK_SECRET = process.env.VIDEO_WEBHOOK_SECRET!;

type Chunk = {
  id: string; videoId: string; arev: number;
  kind: "transcript" | "visual" | "chapter" | "summary" | "concept";
  chapter: number | null; startSec: number; endSec: number; text: string; lang: string;
};

// Lo tuyo: embeddings, índice vectorial, deduplicación de eventos y una cola de trabajos.
declare function embed(texts: string[]): Promise<number[][]>;
declare const index: {
  upsert(points: { id: string; vector: number[]; text: string; metadata: Record<string, unknown> }[]): Promise<void>;
  deleteWhere(filter: { videoId: string; arevBelow: number }): Promise<void>;
};
declare function firstTime(key: string): Promise<boolean>; // INSERT con restricción única
declare function enqueue(job: string, payload: unknown): Promise<void>;

/** Descarga chunks.jsonl de un análisis listo y lo indexa; después borra las versiones anteriores del video. */
export async function indexAnalysis(videoId: string, arev: number): Promise<void> {
  const res = await fetch(`${GATEWAY}/v1/videos/${videoId}/analysis?arev=${arev}`, {
    headers: { Authorization: `Bearer ${API_KEY}` },
  });
  if (!res.ok) throw new Error(`GET analysis: ${res.status}`); // 409 ANALYSIS_NOT_READY: reintenta más tarde
  const { artifacts } = (await res.json()) as { artifacts: { chunks: string } };

  const file = await fetch(artifacts.chunks); // URL presignada: SIN Authorization
  if (!file.ok) throw new Error(`chunks.jsonl: ${file.status}`);
  const chunks = (await file.text())
    .split("\n")
    .filter((line) => line.trim() !== "")
    .map((line) => JSON.parse(line) as Chunk);

  for (let i = 0; i < chunks.length; i += 64) {
    const batch = chunks.slice(i, i + 64);
    const vectors = await embed(batch.map((c) => c.text));
    await index.upsert(
      batch.map((c, j) => ({
        id: c.id, // <videoId>:a<k>:c<NNNN>: reindexar el mismo análisis lo sobrescribe
        vector: vectors[j]!,
        text: c.text,
        metadata: { videoId: c.videoId, arev: c.arev, kind: c.kind, startSec: c.startSec, endSec: c.endSec, chapter: c.chapter },
      })),
    );
  }
  await index.deleteWhere({ videoId, arevBelow: arev }); // solo ahora: sin huecos para quien busca
}

// app/api/hooks/video/route.ts (Next.js, Node.js; el mismo receptor de README.md 6.2)
export async function POST(req: Request): Promise<Response> {
  const raw = await req.text(); // CRUDO, antes de parsear
  const ok = verifyWebhook(
    WEBHOOK_SECRET,
    req.headers.get("x-video-timestamp") ?? "",
    raw,
    req.headers.get("x-video-signature") ?? "",
    Math.floor(Date.now() / 1000),
  );
  if (!ok) return new Response("invalid signature", { status: 401 });

  const event = JSON.parse(raw) as { event: string; arev: number; analysis: { id: string; error: { code: string } | null }; video: { id: string } };
  if (event.event === "video.analysis_ready" && (await firstTime(`${event.analysis.id}:${event.event}`))) {
    await enqueue("index-analysis", { videoId: event.video.id, arev: event.arev }); // el trabajo lento, fuera de la petición
  } else if (event.event === "video.analysis_failed" && (await firstTime(`${event.analysis.id}:${event.event}`))) {
    await enqueue("analysis-failed", { videoId: event.video.id, code: event.analysis.error?.code ?? null });
  }
  return new Response(null, { status: 200 }); // 2xx en < 10 s
}
```

**Java 21 (con Jackson, como en Spring Boot; con `VerifyWebhook.java` copiado a tu proyecto)**

```java
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class AnalysisIndexer {

    /** Tu cliente de embeddings. */
    public interface Embedder { List<float[]> embed(List<String> texts) throws IOException, InterruptedException; }

    /** Tu índice vectorial. */
    public interface VectorIndex {
        void upsert(String id, float[] vector, String text, Map<String, Object> metadata);
        void deleteOlderRevisions(String videoId, int arev);
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int BATCH = 64;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String gateway;   // p. ej. https://video-api.kiwikoders.com
    private final String apiKey;    // vp_... (del gestor de secretos)
    private final Embedder embedder;
    private final VectorIndex index;

    public AnalysisIndexer(String gateway, String apiKey, Embedder embedder, VectorIndex index) {
        this.gateway = gateway;
        this.apiKey = apiKey;
        this.embedder = embedder;
        this.index = index;
    }

    /**
     * Llamar tras verificar la firma con VerifyWebhook.verify(...) sobre el cuerpo crudo, ya fuera de la petición
     * (en tu cola): body.path("event") == "video.analysis_ready", videoId = body.path("video").path("id"),
     * arev = body.path("arev"). Deduplica antes con analysis.id + event.
     */
    public void indexAnalysis(String videoId, int arev) throws IOException, InterruptedException {
        HttpRequest get = HttpRequest.newBuilder(URI.create(gateway + "/v1/videos/" + videoId + "/analysis?arev=" + arev))
                .header("Authorization", "Bearer " + apiKey)
                .GET()
                .build();
        HttpResponse<String> res = http.send(get, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IOException("GET analysis: " + res.statusCode()); // 409 ANALYSIS_NOT_READY: reintenta más tarde
        }
        String chunksUrl = JSON.readTree(res.body()).path("artifacts").path("chunks").asText();

        // URL presignada: SIN cabecera Authorization.
        HttpResponse<String> file = http.send(
                HttpRequest.newBuilder(URI.create(chunksUrl)).GET().build(), HttpResponse.BodyHandlers.ofString());
        if (file.statusCode() != 200) {
            throw new IOException("chunks.jsonl: " + file.statusCode());
        }
        List<JsonNode> chunks = new ArrayList<>();
        for (String line : file.body().split("\n")) {
            if (!line.isBlank()) {
                chunks.add(JSON.readTree(line));
            }
        }

        for (int i = 0; i < chunks.size(); i += BATCH) {
            List<JsonNode> batch = chunks.subList(i, Math.min(i + BATCH, chunks.size()));
            List<float[]> vectors = embedder.embed(batch.stream().map(c -> c.path("text").asText()).toList());
            for (int j = 0; j < batch.size(); j++) {
                JsonNode c = batch.get(j);
                Map<String, Object> metadata = Map.of(
                        "videoId", c.path("videoId").asText(),
                        "arev", c.path("arev").asInt(),
                        "kind", c.path("kind").asText(),
                        "startSec", c.path("startSec").asDouble(),
                        "endSec", c.path("endSec").asDouble(),
                        "chapter", c.path("chapter").isNull() ? -1 : c.path("chapter").asInt()); // -1: sin capítulo (summary)
                // id = <videoId>:a<k>:c<NNNN>: reindexar el mismo análisis lo sobrescribe.
                index.upsert(c.path("id").asText(), vectors.get(j), c.path("text").asText(), metadata);
            }
        }
        index.deleteOlderRevisions(videoId, arev); // solo ahora: sin huecos para quien busca
    }
}
```

El receptor del webhook es el de [`README.md`, sección 6.1](README.md#61-spring-boot-java-21) (verifica con `VerifyWebhook.verify` sobre `byte[]`, deduplica y encola); en la tarea encolada para `video.analysis_ready` llama a `indexAnalysis(videoId, arev)`.

### 14.8 Costo y límites de gasto

Es un **estimado**, no una factura (precios de las páginas oficiales de los proveedores del 2026-10-24, por una hora de clase a 1080p con unos 60 fotogramas distintos y unos 25 000 tokens de entrada en la síntesis; aún no medido con clases reales):

| Etapa | Con qué | Por hora de clase |
|---|---|---|
| Extracción de audio y fotogramas | RunPod, 1 a 2 min a 0,69 USD/h | ~0,02 USD |
| Transcripción | Workers AI `whisper-large-v3-turbo`, 0,0005 USD por minuto de audio | ~0,03 USD |
| Lectura visual | Claude Haiku 5.5, 0,10 / 0,50 USD por millón de tokens (entrada / salida), ~1 200 tokens por fotograma | ~0,012 USD |
| Síntesis | Claude Sonnet 5.5, 2 / 10 USD por millón de tokens, dos pasadas | ~0,13 USD |
| **Total** | | **~0,19 USD** (transcodificar esa hora cuesta ~0,11 USD) |

- Un video de 6 h cuesta unas 6 veces más. La estimación real de cada análisis queda en `stats.estimatedUsd` (todo, incluida la extracción) y `stats.analysisCostUsd` (la parte que se suma al uso de análisis: transcripción y modelos).
- El costo del análisis cuenta contra el **mismo** presupuesto mensual del proyecto (`monthlyBudgetUsd`) que los jobs y la creación de videos: al alcanzarlo, `429 BUDGET_EXCEEDED`. Además, el operador puede fijar un tope de **minutos analizados al mes** (`analysisMinutesLimit`, solo él). El extractor es un job normal: cuenta en `maxConcurrentJobs`.
- El uso (minutos analizados y costo estimado del mes) se ve en **Uso** del panel.
- Los modelos los elige el operador por entorno; un proyecto no los elige.

### 14.9 Comportamientos a conocer

- **El análisis es del video, no de la revisión.** Reprocesar el video con otro preset **no** reanaliza ni invalida el análisis (el contenido es el mismo): el análisis anota de qué revisión salió (`inputs.sourceRevision`).
- **`GET .../analysis` sin `arev` sirve el último `ready`**; mientras un reanálisis corre o falla, sigue sirviendo el anterior. `?arev=` permite leer cualquier versión `ready`; los archivos de cada `a<k>` son inmutables.
- **Apagar la función en el proyecto no cancela** los análisis en curso (se terminan y se cobran): solo impide los nuevos. `analysisEnabledDefault` solo tiene efecto con la función encendida.
- **Borrar el video cancela su análisis** (`CANCELED`, sin webhook) y el trabajo de extracción asociado. `DELETE ... ?deleteFiles=true` borra `vp/<id>/` completo, incluido `analysis/` (sección 12).
- **Presupuesto**: la revisión de topes se hace al encolar y antes de cada etapa salvo la publicación final (que ya no gasta); un análisis que lo agota a mitad termina `failed/BUDGET_EXCEEDED`.
- **Los archivos de análisis no tienen una URL pública ni de reproducción**: son tuyos, en tu bucket. Quien tenga acceso a tu bucket tiene la transcripción; trátala como el contenido del video.
- **Calidad**: la transcripción (Whisper) y la lectura visual (Claude) no son perfectas, sobre todo con ruido, varios hablantes, términos técnicos o código pequeño en pantalla; los nombres propios pueden salir mal. Aún no se ha medido con grabaciones reales de aula.

## 15. Códigos de error

Mismo formato que en jobs: `{ "error": { "code", "message" } }`.

| Código | HTTP | Dónde | Qué hacer |
|---|---|---|---|
| `VALIDATION_ERROR`, `INVALID_JSON` | 400 | Todas | Corrige la petición (el mensaje lista los campos). `deleteFiles` solo admite `true` o `false` |
| `UNAUTHORIZED` | 401 | `/v1/*` | API key inválida o revocada |
| `PROFILE_FORBIDDEN` | 403 | Crear | El perfil de `source` u `output` no existe o no es de tu proyecto |
| `ANALYSIS_NOT_ENABLED` | 403 | Crear (con `analysis.enabled: true`), pedir análisis | El análisis de video está apagado en tu proyecto (`analysisEnabled`). No se creó nada: pide al administrador que lo encienda |
| `NOT_FOUND` | 404 | `GET`, `DELETE`, `reprocess`, `playback`, `analysis` | El video no existe, es de otro proyecto, o (en `playback` y `GET .../analysis`) está borrado. En `GET .../analysis`: el video no tiene ningún análisis, o no existe el `arev` pedido |
| `EXTERNAL_ID_CONFLICT` | 409 | Crear | Ese `externalId` ya existe con **otro** origen (en una subida: otro nombre de archivo, tamaño, tipo o perfil). Usa otro id o el mismo origen. Un video con la subida fallida conserva su `externalId` hasta que lo borres |
| `EXTERNAL_ID_CONFLICT_RETRY` | 409 | Crear | Una creación concurrente con el mismo `externalId` se deshizo. Repite la petición |
| `VIDEO_DELETED` | 409 | Crear | Un `DELETE` del mismo video llegó mientras se creaba: el video queda borrado y su job cancelado |
| `REPROCESS_IN_PROGRESS` | 409 | Reprocesar | Ya hay un reprocesado en curso. Espera a `reprocessing: false` |
| `REPROCESS_NOT_ALLOWED` | 409 | Reprocesar | Solo un video `ready` o `failed` con revisión, y no borrado |
| `VIDEO_NOT_READY` | 409 | Pedir análisis | Solo se analiza un video `ready` (uno en proceso, fallido o borrado responde esto). Espera a `video.ready` y repite |
| `ANALYSIS_EXISTS` | 409 | Pedir análisis | El video ya tiene un análisis `ready` (el cuerpo trae `analysisId` y `arev`, junto a `error`). Léelo con `GET .../analysis` o envía `reanalyze: true` |
| `ANALYSIS_NOT_READY` | 409 | Consultar análisis | El análisis está en curso o falló (el cuerpo trae `analysis`, junto a `error`, con su `status` y, si falló, `error.code`). Espera a `video.analysis_ready` |
| `PROFILE_MISSING` | 409 | Consultar análisis | Se borró el perfil de almacenamiento donde está el análisis: no se pueden firmar sus URLs |
| `PAYLOAD_TOO_LARGE` | 413 | Crear, completar, reprocesar, playback | El cuerpo pasa de 1 MiB |
| `UPLOAD_LIMIT_REACHED` | 429 | Crear (`source.upload`) | El proyecto ya tiene **500** subidas esperando su archivo (`MAX_PENDING_UPLOADS_PER_PROJECT`). No se crea nada: completa, borra o deja caducar alguna y repite. La repetición de un `externalId` que ya existe no lo recibe (17.6) |
| `UPLOAD_TOO_LARGE` | 413 | Crear (`source.upload`) | `sizeBytes` pasa de 5 000 000 000 bytes (5 GB; `UPLOAD_MAX_BYTES`), incluidos números enormes. No se crea nada. Un archivo mayor necesita otra vía (hoy: copiarlo tú a tu bucket y usar `source.profile` + `key`) |
| `UPLOAD_NOT_FOUND` | 409 | Completar | El archivo aún no está en el bucket (o aún no terminó de subir). No cambia nada: sube el archivo y repite `complete` |
| `UPLOAD_NOT_PENDING` | 409 | Completar, renovar | El video no espera una subida: ya falló por otro motivo que la caducidad, o no es una subida (en `renew`, también si ya falló por caducidad o ya empezó a procesarse; `complete` en este último caso responde `200`, sección 16) |
| `UPLOAD_EXPIRED` | 410 | Completar, renovar | La reserva (`uploadTtlSec`) venció (`complete` y `renew`), o el video ya falló por caducidad (solo `complete`: `renew` sobre ese video responde `409 UPLOAD_NOT_PENDING`). Crea una subida nueva |
| `UPLOAD_SIZE_MISMATCH` | 422 | Completar | El objeto subido no tiene el `sizeBytes` declarado. El objeto se borra y el video queda `failed` (con `video.upload_failed`) |
| `UPLOAD_INVALID` | 422 | Completar | El bucket dice que el objeto no es de tipo `video/*`. El objeto se borra y el video queda `failed` (con `video.upload_failed`) |
| `UPLOAD_PROFILE_MISSING` | 422 | Completar, renovar | El perfil de almacenamiento de la subida ya no existe (no debería pasar: un perfil con videos no se puede borrar, `PROFILE_IN_USE`) |
| `STORAGE_ERROR` | 502 | Completar | No se pudo comprobar el objeto en tu bucket (red o permisos del perfil, o un `HEAD` sin `Content-Length` válido). No cambia nada: reintenta |
| `SOURCE_NOT_FOUND` | 422 | Crear | El objeto de `source.profile` + `key` no existe en el bucket. Sube el archivo y reintenta |
| `NO_OUTPUT_PROFILE` | 422 | Crear, completar, reprocesar | Origen `url` o subida sin perfil (`source.upload.profile`, `output.profile` ni `defaultOutputProfileId`) en el proyecto (o, al completar o reprocesar, el perfil de salida ya no existe) |
| `SOURCE_NOT_REPROCESSABLE` | 422 | Reprocesar | El origen es una `url` (o su perfil ya no existe): no hay original que leer |
| `RATE_LIMITED`, `CONCURRENCY_LIMIT`, `BUDGET_EXCEEDED` | 429 | Crear, completar, renovar (solo `RATE_LIMITED`), reprocesar | Los mismos límites que los jobs ([`README.md`, sección 8](README.md#8-códigos-de-error)). En una subida directa se comprueban al crear y otra vez al completar; si `complete` los rechaza, la subida **sigue en espera** y el objeto se queda: repite cuando haya capacidad |
| `RATE_LIMITED`, `BUDGET_EXCEEDED` | 429 | Pedir análisis | El mismo límite de peticiones que los jobs; `BUDGET_EXCEEDED`: se agotó el presupuesto mensual del proyecto o su tope de minutos de análisis |
| `ANALYSIS_DISABLED` | 501 | Crear (con `analysis.enabled: true`), pedir análisis | El análisis de video está desactivado en este despliegue. No se creó nada |
| `UNKNOWN_PRESET`, `INVALID_OVERRIDE`, `INPUT_UNREACHABLE`, `INPUT_TOO_LONG` | 400/422 | Crear, completar, reprocesar | Los de jobs (el video crea un job por dentro). En una subida, `UNKNOWN_PRESET` y `INPUT_TOO_LONG` (con `durationSec`) salen al **crear**; al completar, un fallo de la sonda (`INPUT_UNREACHABLE`) o `INPUT_TOO_LONG` deja la subida en espera |
| `PROFILE_IN_USE` | 409 | Admin: borrar o mover un perfil | Lo usa un job activo, un video no borrado (como origen), una revisión `processing` o `ready` de un video no borrado, la reserva de una subida que aún espera su archivo (como perfil de salida elegido al crear), o es el `defaultOutputProfileId` de un proyecto |

El Worker de entrega responde con cuerpos fijos, sin eco de la petición: `403 {"error":"forbidden"}` (token vencido, `exp` a más de 24 h + 300 s, firma incorrecta, proyecto desconocido: todos iguales), `404 {"error":"not_found"}` (ruta no permitida, video inexistente, de otro proyecto o borrado), `405 method_not_allowed`, `416 range_not_satisfiable` (con `Content-Range: bytes */<tamaño>`), `502 storage_unavailable` (tu bucket falló o rechazó la credencial) y `500 internal_error`.

Los códigos con los que falla un **análisis** (`ASSETS_FAILED`, `ASR_FAILED`, `VISION_FAILED`, `SYNTH_FAILED`, `PUBLISH_FAILED`, `BUDGET_EXCEEDED`, `CANCELED`) no son errores HTTP: llegan en `analysis.error.code` (sección 14.3).

Errores de la salida de un job (`ENCODE_FAILED`, etc.) llegan en `error.code` del video `failed`: ver [`README.md`, sección 8.2](README.md#82-en-error-de-un-job-failed).

## 16. Comportamientos conocidos

- **Un secreto rotado o un video borrado pueden seguir sirviéndose hasta 60 s.** El Worker de entrega guarda en memoria de cada instancia el proyecto (con su secreto) y el video durante 60 segundos. Tras `rotate-playback-secret`, los tokens firmados con el secreto anterior pueden seguir aceptándose hasta un minuto en algunas instancias (y los nuevos rechazarse durante ese lapso). Igual con un video recién borrado. Diseña el corte (por ejemplo, un secreto comprometido) contando con ese minuto.
- **`deleteFiles` nunca toca el original de un origen `profile`** (el original de una subida directa, que es del servicio, sí se borra: sección 12) y puede competir con un job en vuelo: si borras mientras la transcodificación sigue escribiendo, un objeto puede aparecer después del borrado. El borrado cancela el job, pero la carrera existe; **repite el `DELETE`** pasados unos minutos (es idempotente) y comprueba `filesDeleted`.
- **La caché de la API de Cache solo funciona en un dominio propio.** El Worker de entrega guarda playlists, segmentos y trozos de 2 MiB del original en la Cache API de Cloudflare, que **no hace nada en `workers.dev`**: ahí cada petición va a tu bucket. Funciona, pero más lento y con más lecturas. Para producción (y para medir rendimiento o aciertos de caché) usa un dominio propio en el Worker de entrega; las mediciones hechas en `workers.dev` no representan el comportamiento real.
- **Las claves de caché no llevan el token**: todos los espectadores de un video comparten las entradas, y es la validación del token (por petición) la que protege el acceso. Los segmentos y `init.mp4` se cachean 30 días porque cada revisión es inmutable; las playlists 5 minutos; el póster 1 día; `info` no se cachea hasta `ready` y después 1 minuto. Hacia el navegador todo va como `Cache-Control: private` (la URL lleva el token del espectador: ninguna caché compartida debe guardarla): segmentos e `init.mp4` `private, max-age=2592000, immutable`, playlists `private, max-age=300`, póster `private, max-age=86400`. Un objeto HLS de más de 16 MiB no se cachea: pasa en streaming desde tu bucket.
- **Ids estrictos en las URLs.** `/p/...` y `/embed/...` solo aceptan ids con la forma exacta que genera el servicio (`prj_` / `vid_` + ULID de 26 caracteres en mayúsculas): cualquier otra cosa es `404` sin consultar la base. Las búsquedas de un proyecto o video inexistente se recuerdan 60 s en una caché aparte y pequeña, así que una avalancha de ids inventados no desplaza a los proyectos y videos reales.
- **El análisis es asíncrono y de solo lectura para ti**: tarda de minutos a un par de horas, sus archivos viven en tu bucket y no cambian una vez escritos, y las URLs presignadas de `GET .../analysis` vencen a la hora (sección 14.4). Más comportamientos en 14.9.
- **El reproductor da 10 s a cada consulta de `info`**: si no responde, la cuenta como fallo de red y la reintenta en el siguiente sondeo.
- Los HLS ignoran `Range` (se sirve el objeto entero con `200`): son pequeños. Solo `original` admite rangos.
- El original vive en **tu** bucket y puedes sobrescribirlo bajo la misma clave. El servicio lo detecta (por el ETag) y falla cerrado en vez de mezclar versiones; la siguiente petición lee la nueva. La revisión HLS ya generada no cambia: para rehacerla, reprocesa.
- **Subida directa: la URL firmada sobrevive a un borrado.** Una URL firmada ya emitida sigue valiendo hasta su caducidad (como máximo 1 hora, nunca más allá de la reserva). Si borras el video con `deleteFiles=true` y alguien sube el archivo con esa URL después, aparece un objeto huérfano bajo `vp/<id>/source/`. Repite el `DELETE ...?deleteFiles=true` pasada una hora (es idempotente y vuelve a borrar ese prefijo). No hay una regla de ciclo de vida del bucket que apunte solo a `vp/*/source/` (las reglas de ciclo de vida son por prefijo, no admiten comodines en medio): no pongas una sobre `vp/`, que borraría también tus videos.
- **Subida directa: el `upload.expiresAt` de una repetición no es el de `GET`.** La respuesta `200` de repetir la creación trae `upload.expiresAt` = el vencimiento de la **URL** firmada (hasta 1 h) y los campos de la URL; el `upload.expiresAt` de `GET /v1/videos/:id` (y de la lista) es el vencimiento de la **reserva** (`uploadTtlSec`).
- **Subida directa: repetir tras caducar la reserva, antes del barrido.** Si el video aún figura `awaiting_upload` pero su reserva ya venció (el cron la falla en el siguiente barrido), repetir la creación responde `200` con la vista simple, **sin** URL nueva (`complete` y `renew` dicen `410`).
- **Subida directa: la repetición resuelve primero el perfil.** Al repetir la creación se resuelve el perfil de la subida antes de buscar el video: si el perfil se borró o ya no es el mismo, la repetición responde `403 PROFILE_FORBIDDEN`, `422 NO_OUTPUT_PROFILE` o `409 EXTERNAL_ID_CONFLICT` en vez de devolver el video existente. Los límites de capacidad, en cambio, se comprueban **después** de reconocer la repetición: una repetición idéntica no recibe un `429` de capacidad (`BUDGET_EXCEEDED`, `CONCURRENCY_LIMIT` ni `UPLOAD_LIMIT_REACHED`). El límite de peticiones (`429 RATE_LIMITED`) sí puede llegar, porque se aplica antes que todo lo demás.
- **Subida directa: `complete` sobre un video que no espera subida.** Un video que ya está `processing` o `ready` (incluido uno que no es una subida) responde `200` con la vista; `renew` sobre el mismo video responde `409 UPLOAD_NOT_PENDING`. En cambio, un video `failed` por caducidad responde `410 UPLOAD_EXPIRED`; uno `created` sin reserva o `failed` por otra causa, `409 UPLOAD_NOT_PENDING`; y uno de otro proyecto, borrado o inexistente, `404`.
- **Subida directa: `awaiting_upload` hasta 60 s de más en `info`.** El Worker de entrega recuerda el video 60 s: tras arrancar la revisión, `info` puede seguir diciendo `awaiting_upload` hasta un minuto y el reproductor sigue mostrando «Subiendo el video...». El reproductor sigue consultando y cambia solo.
- **Subida directa: un `complete` rechazado por capacidad no guarda el archivo para siempre.** Si `complete` responde `429` de presupuesto o de concurrencia, la subida sigue en espera y el archivo en el bucket, pero solo hasta que termina la reserva (`uploadTtlSec`): al caducar, el video falla con `UPLOAD_EXPIRED` y el archivo subido se borra. Completa (o vuelve a intentarlo) antes de esa hora.
- **Subida directa: el reproductor se rinde a los 30 minutos.** Deja de consultar `info` tras 30 minutos de `awaiting_upload` o `processing`; si la subida puede tardar más, monta el reproductor después de `complete`.
- **Subida directa: como máximo 500 reservas en espera por proyecto** (`429 UPLOAD_LIMIT_REACHED`, 17.8).
- **Subida directa: la URL firmada no se cancela al completar.** Sigue siendo válida hasta caducar: no la reutilices ni la guardes. Nunca aparece en una vista ni en un webhook.

## 17. Subida directa: el navegador sube el archivo al bucket

Cuando el archivo lo sube tu usuario (un profesor, un cliente), **no lo pases por tu servidor ni por el servicio**: el navegador lo envía **directo a tu bucket** con una URL firmada que el servicio emite. El servicio nunca ve los bytes, tú nunca ves las credenciales del bucket, y los límites de cuerpo de un Worker no aplican. Después tu backend avisa de que terminó (`complete`) y el servicio verifica el archivo, lo transcodifica y te avisa por webhook. Si tu backend no avisa (el navegador se cerró), un **respaldo del cron** lo completa solo (17.9).

```
tu backend                         servicio                          bucket (tuyo)
   | POST /v1/videos {source.upload}  |                                   |
   |--------------------------------->|  (reserva la clave, firma un PUT) |
   |<-- 201 awaiting_upload + upload -|                                   |
   | (la URL va al navegador)         |                                   |
   |                navegador --------------- PUT del archivo ----------->|
   | POST .../upload/complete         |                                   |
   |--------------------------------->|-- HEAD: tamaño y tipo ---------->|
   |<-- 202 processing ---------------|  (crea la revisión y el job)      |
   |<== webhook video.upload_completed|                                   |
   |<== webhook video.ready ----------|                                   |
```

### 17.1 Inicio rápido de punta a punta (`curl`)

Necesitas el bucket con CORS si el `PUT` lo hace un navegador (17.10); con `curl` no hace falta. Variables: `GATEWAY`, `PROJECT_API_KEY` y un perfil de almacenamiento del proyecto (`r2-prod` aquí) o un `defaultOutputProfileId`.

```bash
FILE=leccion-7.mp4
SIZE=$(wc -c < "$FILE" | tr -d ' ')

# 1. Reservar la subida (201)
RES=$(curl -sS -X POST "$GATEWAY/v1/videos" \
  -H "Authorization: Bearer $PROJECT_API_KEY" -H 'content-type: application/json' -d '{
  "source": { "upload": { "filename": "'"$FILE"'", "sizeBytes": '"$SIZE"', "contentType": "video/mp4", "profile": "r2-prod" } },
  "externalId": "curso-42-leccion-7",
  "collection": "curso-42",
  "title": "Lección 7",
  "durationSec": 720,
  "webhookUrl": "https://app.ejemplo.com/hooks/video",
  "metadata": { "lessonId": 7 }
}')
VIDEO_ID=$(jq -r .id <<<"$RES")
UPLOAD_URL=$(jq -r .upload.url <<<"$RES")        # no la guardes ni la registres: lleva la firma

# 2. Subir el archivo con el Content-Type EXACTO que firmó la URL (curl -T es un PUT y envía el Content-Length del archivo)
curl -sS --fail-with-body -T "$FILE" -H "Content-Type: $(jq -r '.upload.headers["content-type"]' <<<"$RES")" "$UPLOAD_URL"

# 3. Avisar de que terminó (202 {"id":"vid_...","status":"processing","statusUrl":"/v1/videos/vid_..."})
curl -sS -X POST "$GATEWAY/v1/videos/$VIDEO_ID/upload/complete" \
  -H "Authorization: Bearer $PROJECT_API_KEY" -H 'content-type: application/json' -d '{ "durationSec": 720 }'

# 4. Esperar: el webhook, o sondear cada pocos segundos (processing -> ready)
curl -sS "$GATEWAY/v1/videos/$VIDEO_ID" -H "Authorization: Bearer $PROJECT_API_KEY" | jq '{status, error}'
```

Tu receptor recibe, firmados como los demás eventos (sección 13), `video.upload_completed` en cuanto arranca el procesamiento y `video.ready` cuando hay HLS. Para reproducir, pide un token (sección 5): el reproductor ya puede mostrar el original mientras se procesa.

### 17.2 Crear la reserva

`POST /v1/videos` con `source.upload`:

```json
{
  "source": { "upload": { "filename": "leccion-7.mp4", "sizeBytes": 734003200, "contentType": "video/mp4", "profile": "r2-prod" } },
  "externalId": "curso-42-leccion-7", "collection": "curso-42", "title": "Lección 7",
  "metadata": { "lessonId": 7 },
  "autoProcess": true, "retainOriginal": true, "uploadTtlSec": 86400
}
```

Respuesta `201`:

```json
{
  "id": "vid_01JC4R8M2N6P0Q7S9T1V3W5X7Z",
  "status": "awaiting_upload",
  "statusUrl": "/v1/videos/vid_01JC4R8M2N6P0Q7S9T1V3W5X7Z",
  "upload": {
    "protocol": "s3-put",
    "method": "PUT",
    "url": "https://<bucket o endpoint>/.../vp/vid_01JC4R8M2N6P0Q7S9T1V3W5X7Z/source/original.mp4?X-Amz-Algorithm=...&X-Amz-Signature=...",
    "headers": { "content-type": "video/mp4" },
    "expiresAt": "2026-10-26T14:00:00Z",
    "maxBytes": 734003200,
    "completeUrl": "/v1/videos/vid_01JC4R8M2N6P0Q7S9T1V3W5X7Z/upload/complete",
    "renewUrl": "/v1/videos/vid_01JC4R8M2N6P0Q7S9T1V3W5X7Z/upload/renew"
  }
}
```

**`source.upload`** (objeto estricto: un campo desconocido es `400`):

| Campo | Obligatorio | Reglas |
|---|---|---|
| `filename` | sí | 1 a 255 caracteres, sin `/` ni `\`, sin caracteres de control, de formato (como U+200B o U+202E) ni separadores de línea o párrafo (U+2028, U+2029). Acentos y espacios valen. Solo sirve para el nombre y la extensión de la clave; el tipo lo decide `contentType` |
| `sizeBytes` | sí | Entero ≥ 1: el tamaño **exacto** del archivo (en el navegador, `file.size`). Mayor que 5 000 000 000 bytes (5 GB, `UPLOAD_MAX_BYTES`) es `413 UPLOAD_TOO_LARGE` (también un número enorme o fuera del rango de enteros seguros); 0, negativo o con decimales es `400` |
| `contentType` | sí | `video/` más subtipo, en minúsculas (`video/mp4`, `video/webm`, `video/quicktime`, `video/x-matroska`...). `Video/MP4` o `application/octet-stream` es `400` |
| `profile` | no | Nombre del perfil de almacenamiento donde se sube. Ver abajo |

- **Perfil de la subida:** `source.upload.profile`, si no `output.profile`, si no el `defaultOutputProfileId` del proyecto, si no `422 NO_OUTPUT_PROFILE`. Un nombre que no existe o es de otro proyecto es `403 PROFILE_FORBIDDEN`. La **salida** va a `output.profile` si lo envías y, si no, al mismo perfil de la subida.
- **Clave del original:** `<rootPrefix>vp/<videoId>/source/original.<ext>`. `<ext>` es la última extensión del `filename` en minúsculas si son 1 a 5 letras o dígitos (`Clase 7.MOV` da `mov`); si no, la del `contentType` (`mp4`, `webm`, `mov` o `mkv`); y `bin` para otros. Las salidas `r<n>/` viven en un hermano y nunca chocan con él.
- **Los tres campos de comportamiento** solo existen con `source.upload` (con cualquier otro origen son `400`):
  - `autoProcess` (por defecto `true`): `true` deja que el respaldo del cron complete la subida si tu backend no lo hace; con `false` **solo** tu `complete` la arranca (el cron igualmente la hace caducar).
  - `retainOriginal` (por defecto `true`): `true` conserva el original (se reproduce mientras se procesa y permite `POST .../reprocess`); `false` lo **borra al quedar `ready`** (política `delete` del job) y entonces **no se puede reprocesar**.
  - `uploadTtlSec` (entero de 3600 a 172 800, 86 400 por defecto): cuánto dura la **reserva**. No confundir con el vencimiento de la URL (17.3).
- `durationSec` (opcional, como en 2) acota la comprobación de capacidad y el job. `metadata`, `collection`, `externalId`, `webhookUrl`, `analysis`, `preset` y `overrides` funcionan igual que en los demás orígenes (un `preset` desconocido es `400 UNKNOWN_PRESET` ya al crear).
- **Capacidad.** Al crear se comprueban el presupuesto del mes, la concurrencia y `durationSec` frente al máximo del proyecto (`429 BUDGET_EXCEEDED`, `429 CONCURRENCY_LIMIT`, `422 INPUT_TOO_LONG`), **sin reservar nada**: así un usuario no sube 2 GB para fallar al completar. Se comprueban otra vez al completar (17.4).
- **Reservas en espera: como máximo 500 por proyecto.** Si el proyecto ya tiene 500 videos esperando su archivo (`awaiting_upload`), crear otra subida responde `429 UPLOAD_LIMIT_REACHED` y no crea nada. Cada subida que se completa, se borra o caduca libera su lugar (17.8).
- La idempotencia de la creación es por `externalId` (17.6).

### 17.3 Subir el archivo

El navegador hace el `PUT` a `upload.url` con **exactamente** los `upload.headers` y el archivo como cuerpo:

```js
const res = await fetch(upload.url, { method: upload.method, headers: upload.headers, body: file });
if (!res.ok) throw new Error(`subida: ${res.status}`);
```

(Para una barra de progreso usa `XMLHttpRequest`, que sí expone `upload.onprogress`; `fetch` no.)

- **La URL firma el tipo y el tamaño.** Lleva firmados `content-type` y `content-length` (`X-Amz-SignedHeaders=content-length;content-type;host`): el **bucket** rechaza con `403` un `PUT` cuyo tamaño o tipo difieren de lo declarado, o sin `Content-Type`. Se verificó contra R2 real: el mismo tamaño y tipo da `200`; un byte más o menos, otro tipo o sin tipo da `403` ([nota del spike](../superpowers/notes/2026-10-26-presign-put-spike.md); se probó con `fetch` de Node, la confirmación con un navegador real queda para el primer e2e). Por eso el `sizeBytes` que declaras debe ser el de `file.size`, y el `Content-Type`, el de `upload.headers`. No añadas otras cabeceras firmadas.
- **`upload.expiresAt` es el vencimiento de la URL**: como máximo 1 hora, y nunca más allá de la reserva (`min(3600, uploadTtlSec)`). Si el usuario tarda más, pide otra con `renew` (17.5): no hace falta recrear nada.
- Un `PUT` simple sirve hasta los 5 GB del tope; no hay subida por partes ni reanudable.
- El navegador necesita **CORS** en el bucket (17.10).

### 17.4 Completar

```bash
curl -sS -X POST "$GATEWAY/v1/videos/$VIDEO_ID/upload/complete" \
  -H "Authorization: Bearer $PROJECT_API_KEY" -H 'content-type: application/json' -d '{ "durationSec": 720 }'
# 202 {"id":"vid_...","status":"processing","statusUrl":"/v1/videos/vid_..."}      (la primera vez)
# 200 { ...la vista del video }                                                    (si ya había arrancado)
```

El cuerpo es opcional; si lo envías, solo admite `durationSec` (número > 0; si no, `400`). Úsalo cuando el navegador conoce la duración (`<video>.duration`): afina la estimación de costo y el timeout; sin él se usa el de la creación y, si tampoco hay, el máximo del proyecto.

El servicio hace un `HEAD` del objeto: debe existir, tener el `sizeBytes` declarado y, si el bucket informa su tipo, ser `video/*`. Después comprueba la capacidad del proyecto (con la mejor duración conocida), sondea el objeto, crea la revisión `r1` y su job, pone el video `processing` y encola `video.upload_completed`, todo en una operación.

| Resultado | Qué pasó | Qué hacer |
|---|---|---|
| `202` / `200` | Arrancó ahora / ya había arrancado (tú, otra petición o el cron) | Nada: es idempotente |
| `409 UPLOAD_NOT_FOUND` | El archivo aún no está (o el `PUT` no terminó) | Sube y repite; la subida sigue en espera |
| `422 UPLOAD_SIZE_MISMATCH` / `422 UPLOAD_INVALID` | Tamaño distinto o tipo que no es de video | **Definitivo**: el objeto se borra, el video queda `failed` con ese `error.code` y se envía `video.upload_failed`. Crea una subida nueva |
| `410 UPLOAD_EXPIRED` | La reserva venció (o el video ya falló por caducidad) | Crea otra. El cron deja el video `failed` |
| `409 UPLOAD_NOT_PENDING` | El video no espera una subida | Mira su `status` |
| `429` (`CONCURRENCY_LIMIT`, `BUDGET_EXCEEDED`, `RATE_LIMITED`) / `422 INPUT_TOO_LONG` / `422 INPUT_UNREACHABLE` / `502 STORAGE_ERROR` | Capacidad, límites o el bucket no respondió | **La subida sigue en espera y el objeto se queda**: repite cuando haya capacidad. Pero solo hasta que termina la reserva (`uploadTtlSec`): si al caducar sigue sin completarse, el video falla con `UPLOAD_EXPIRED` y **el archivo subido se borra** |

Si dos `complete` (o un `complete` y el cron) coinciden, **exactamente uno** arranca el video y el otro recibe `200`: hay una sola revisión, un solo job y un solo `video.upload_completed`. Un `DELETE` que llega a mitad hace que `complete` responda `404`.

Un archivo que dice ser video pero no lo es no se detecta aquí: `ffprobe` decide al procesar, y ese fallo llega como cualquier fallo de transcodificación (`video.failed`, no `video.upload_failed`).

### 17.5 Renovar la URL

```bash
curl -sS -X POST "$GATEWAY/v1/videos/$VIDEO_ID/upload/renew" -H "Authorization: Bearer $PROJECT_API_KEY"
# 200 {"upload":{ "protocol":"s3-put", "method":"PUT", "url":"...", "headers":{...}, "expiresAt":"...", "maxBytes":..., "completeUrl":"...", "renewUrl":"..." }}
```

Da otra URL firmada del **mismo** objeto, válida `min(3600, lo que quede de la reserva)` segundos. **No alarga la reserva** (`upload.expiresAt` de `GET` no cambia). Errores: `410 UPLOAD_EXPIRED` si la reserva ya venció; `409 UPLOAD_NOT_PENDING` si el video ya no espera (empezó a procesarse, falló, no es una subida); `404` si no es tuyo o está borrado.

### 17.6 Repetir la creación (`externalId`)

La idempotencia es por `externalId` (único por proyecto):

- **Misma petición** (mismo `filename`, `sizeBytes`, `contentType` y perfil de la subida) mientras el video **espera**: `200` con la vista y un bloque `upload` con una **URL nueva** (el vencimiento de esa URL, `min(3600, lo que quede de la reserva)`). El resto de campos de la repetición (título, TTL...) se ignoran.
- Si el video ya **avanzó** (`processing`, `ready`, `failed`): `200` con la vista simple, sin `upload`.
- **Cualquier diferencia** de `filename`, `sizeBytes`, `contentType` o perfil, o un `externalId` que antes se usó con otro tipo de origen: `409 EXTERNAL_ID_CONFLICT`. Nunca un retorno silencioso.
- Una repetición idéntica **no** pasa por la comprobación de capacidad: no recibe un `429` de capacidad (`BUDGET_EXCEEDED`, `CONCURRENCY_LIMIT` ni `UPLOAD_LIMIT_REACHED`); el `429 RATE_LIMITED` de la creación sí puede llegar, porque se comprueba antes de reconocer la repetición. El perfil de la subida también se resuelve antes (sección 16).
- Un video con la subida fallida conserva su `externalId`: para volver a intentar, bórralo (`DELETE`, opcionalmente con `deleteFiles=true`) o usa otro `externalId`.

### 17.7 La vista mientras espera

`GET /v1/videos/:id` de un video que espera la subida (ejemplo exacto, comprobado por una prueba del gateway: [`upload-awaiting.example.json`](upload-awaiting.example.json)):

```json
{
  "id": "vid_01JC4R8M2N6P0Q7S9T1V3W5X7Z",
  "status": "awaiting_upload",
  "reprocessing": false,
  "externalId": "curso-42-leccion-7",
  "source": { "kind": "profile", "profile": "r2-prod", "key": "vp/vid_01JC4R8M2N6P0Q7S9T1V3W5X7Z/source/original.mp4" },
  "currentRevision": null,
  "upload": { "expiresAt": "2026-10-27T13:00:00Z", "sizeBytes": 734003200, "filename": "leccion-7.mp4" },
  "...": "el resto, como en la sección 3"
}
```

- `upload.expiresAt` aquí es el vencimiento de la **reserva** (`uploadTtlSec`), no el de la URL. `upload` es `null` en cualquier otro estado.
- **La URL firmada no aparece nunca** en una vista, una lista ni un webhook: solo en las respuestas de crear, repetir y `renew`.
- Listas: `?status=awaiting_upload` trae solo los que esperan; `?status=created` ya **no** los incluye.
- `POST /v1/videos/:id/playback` funciona mientras espera: `hlsUrl` es `null` y `originalUrl` viene pero responde `404` mientras tanto; el reproductor muestra «Subiendo el video...» hasta que arranque el procesamiento (sección 10).
- **El reproductor deja de consultar a los 30 minutos** de `awaiting_upload` o `processing` (cuenta desde que empieza a consultar). Para una subida muy larga, monta el reproductor (o el `<iframe>`) **después** de `complete`, no al crear la reserva.
- `DELETE /v1/videos/:id?deleteFiles=true` cancela la subida y borra el objeto (sección 12).

### 17.8 Capacidad y límites

- Tamaño: hasta 5 000 000 000 bytes por subida (el tope de procesamiento de un archivo, 20 GB, es otro y no cambia).
- Presupuesto, concurrencia y duración: se comprueban al crear y al completar; **nada se reserva** entre ambos momentos, así que una subida creada puede toparse con un `429` al completar (queda en espera, 17.4). Si `complete` es rechazado por capacidad (presupuesto agotado o concurrencia saturada), el archivo subido se conserva **solo hasta que termina la reserva** (`uploadTtlSec`); al caducar se borra.
- El límite de peticiones (`RATE_LIMITED`) cuenta también `complete` y `renew`.
- Reservas en espera: como máximo **500** por proyecto a la vez (`MAX_PENDING_UPLOADS_PER_PROJECT`); la siguiente creación de una subida responde `429 UPLOAD_LIMIT_REACHED` hasta que alguna se complete, se borre o caduque. Solo cuentan los videos `awaiting_upload` del proyecto: los demás orígenes y estados no. Una repetición de un `externalId` existente nunca lo recibe. El tope es aproximado en el borde: varias creaciones simultáneas pueden pasarlo por poco.

### 17.9 Caducidad y respaldo del cron

Cada minuto, como **último paso** del cron, se revisan los videos que esperan su subida y piden algo al cron: los de reserva vencida y los de `autoProcess: true` que pasaron los 120 s de gracia. Los que siguen dentro de la gracia, o tienen `autoProcess: false` sin vencer, ni se seleccionan: por muchas reservas recientes que haya, no quitan el turno a las que sí lo necesitan. Hasta **10 por tick**, primero los nunca revisados y luego los revisados hace más tiempo (con N subidas así, cada una se revisa más o menos cada N/10 minutos). El paso tiene un **presupuesto de 20 s** por tick (no empieza otra fila después) y cada operación con tu bucket (el `HEAD`, el borrado del objeto) se abandona a los **10 s**: un bucket que no responde cuenta como un fallo del bucket y nunca retiene al cron. Para cada una:

- **Reserva vencida** (`uploadTtlSec`): el video pasa a `failed` con `UPLOAD_EXPIRED`, se borra el objeto de `vp/<id>/source/` y se envía `video.upload_failed`.
- **`autoProcess: true` y han pasado 120 s desde que se creó la reserva**: si el objeto está y es correcto, **lo completa el cron** (mismo resultado que tu `complete`: `processing` y un `video.upload_completed`). Si el objeto aún no está, no pasa nada y se vuelve a mirar más tarde. Un tamaño distinto lo falla (`UPLOAD_SIZE_MISMATCH`, `video.upload_failed`).
- **`autoProcess: false`**: el cron nunca la completa; solo la hace caducar.
- Los errores persistentes del bucket (credenciales, caída) los registra el servicio (`cron uploads failed <id>`) y no detienen a las demás subidas.
- Estos videos **no** los barre el cron de creaciones interrumpidas (`CREATION_INTERRUPTED`, 10 min): esperan hasta que vence su reserva.

### 17.10 CORS del bucket (requisito del cliente)

El `PUT` lo hace el navegador **desde tu página**, así que el bucket necesita una regla CORS que lo permita. Sin ella, el `PUT` falla con un error de red aunque la URL sea correcta: **es el fallo más probable de la primera subida**. Si el `PUT` lo hace un servidor (como `curl`), no hace falta.

Regla lista para copiar (Cloudflare R2: panel del bucket > Settings > CORS Policy > JSON; en S3 la misma regla va dentro de `{ "CORSRules": [ ... ] }`). Pon en `AllowedOrigins` los orígenes **de tu página**:

```json
[
  {
    "AllowedOrigins": ["https://app.ejemplo.com", "https://*.cursos.ejemplo.com"],
    "AllowedMethods": ["PUT"],
    "AllowedHeaders": ["Content-Type"],
    "MaxAgeSeconds": 3600
  }
]
```

- `AllowedMethods: ["PUT"]` y `AllowedHeaders: ["Content-Type"]` son lo mínimo. `Content-Length` lo pone el navegador solo y no se declara en R2; si tu proveedor lo exige para un `PUT` firmado, añádelo a `AllowedHeaders`.
- Un origen del bucket admite **como mucho un `*`** (documentación de R2), y los puertos no admiten comodín; el comodín `https://*.cursos.ejemplo.com` es válido. Los límites exactos (y el máximo de `MaxAgeSeconds`, 86 400 en R2, que los navegadores recortan) cambian con el proveedor: consulta su documentación vigente.
- **Los `allowedOrigins` del proyecto (sección 9) no son el CORS del bucket.** Son dos listas distintas: cada dominio que sube archivos debe estar en el CORS del bucket **y**, si incrusta el reproductor, en `allowedOrigins`. El servicio no toca la configuración de tu bucket.
- El panel avisa: **Almacenamiento**, botón **Probar conexión** de un perfil: con la conexión correcta y el proyecto con al menos un origen permitido, hace **una** petición `OPTIONS` (preflight de `PUT` con `Content-Type`) desde el **primer** origen permitido (si es un comodín, desde `https://prueba.<dominio>`) y muestra «CORS listo para subidas desde …», «CORS pendiente para subidas desde …» (con el recordatorio de permitir `PUT` y `Content-Type` desde ese origen) o «No se pudo comprobar CORS». Es **informativo**: no bloquea crear subidas (un backend que sube sin navegador no necesita CORS) y solo mira un origen: revisa tú los demás.

### 17.11 Flujo de un backend multi-comunidad

Un proyecto del servicio para toda tu plataforma, una `collection` por comunidad, y el dominio propio de cada comunidad registrado con la API de orígenes (9.1). Ilustrativo (el TypeScript compila con `tsc --strict`; el resto es tuyo):

```ts
const call = (path: string, method: string, body?: unknown) =>
  fetch(`${process.env.VIDEO_GATEWAY_URL}${path}`, {
    method, headers: { Authorization: `Bearer ${process.env.VIDEO_API_KEY}`, "content-type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });

// 1. Una comunidad estrena dominio: PUT reemplaza, así que envía SIEMPRE tu lista maestra completa (y súbelo también al CORS del bucket).
export const syncOrigins = (domains: string[]) => call("/v1/allowed-origins", "PUT", { origins: domains.map((d) => `https://${d}`) });

// 2. El profesor elige un archivo: reserva y entrega al navegador solo upload.url/headers (tu backend guarda el id del video).
export const startUpload = (c: { community: string; item: string; name: string; size: number; type: string }) =>
  call("/v1/videos", "POST", { source: { upload: { filename: c.name, sizeBytes: c.size, contentType: c.type } },
    externalId: `item-${c.item}`, collection: `comunidad-${c.community}`, metadata: { community: c.community, item: c.item } });

// 3. El navegador hizo el PUT: tu backend completa.
export const finishUpload = (videoId: string, durationSec?: number) => call(`/v1/videos/${videoId}/upload/complete`, "POST", { durationSec });

// 4. Webhook (tras verificar la firma): enruta por video.metadata y reconcilia con video.status; no bajes un ready.
// 5. Reproducir: firma el token en local (sección 6). 6. Quitar una comunidad: syncOrigins sin su dominio y DELETE de sus videos.
```

Pasos 4 a 6 son los de las secciones 13, 5-6 y 12; el servicio devuelve `metadata` y `externalId` en cada aviso para que enrutes sin consultar tu base.

### 17.12 Orden de despliegue y compatibilidad

`awaiting_upload` es un estado **nuevo** del `info` del Worker de entrega y del reproductor, y solo lo ven los videos creados con `source.upload`. El validador de un reproductor anterior **rechaza** un `state` desconocido, así que, al desplegar el servicio, publica **primero el reproductor y la entrega** y **después** el gateway (y antes que el gateway, la migración `0006` y el panel: [`docs/deploy.md`, 9.9](../deploy.md#99-subida-directa-orden-de-despliegue-y-vuelta-atrás)). Los consumidores que solo usan `profile` o `url` nunca reciben el estado nuevo.
