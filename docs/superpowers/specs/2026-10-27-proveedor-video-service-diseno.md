# Proveedor de vídeo propio (`VIDEO_SERVICE`) en AulasVirtuales — diseño

Fecha: 2026-10-27 · Estado: **instrucciones aprobadas por el usuario, pendientes de implementar por otro agente** · ADR: [[0084-proveedor-de-video-propio-video-service]] (enmienda [[0028-video-s3-por-defecto-bunny-con-permiso]], [[0047-comentarios-de-video-sobre-el-motor-del-foro]], [[0050-progreso-del-curso]]; reutiliza [[0048-busqueda-semantica-del-foro-sin-pgvector]]) · Migración `V37__video_service.sql` · Plan: `docs/superpowers/plans/2026-10-27-proveedor-video-service.md` · Tarea de despliegue: [[0008-despliegue-proveedor-video-service]]

Specs previos: `2026-10-07-material-de-curso-y-bunny-diseno.md`, `2026-10-08-video-s3-por-defecto-diseno.md`, `2026-10-14-video-s3-entrega-por-el-borde-diseno.md`, `2026-10-14-video-s3-preparacion-en-el-navegador-diseno.md`. Base de código: `main` en `d1ae139d` (última migración `V36__calendar_feed.sql`; **V10 no existe y no puede añadirse**; la siguiente es **V37**).

Contrato del servicio de vídeo (repositorio `VideoProcessor`, `main` en `eb72845`, desplegado en producción el 2026-10-27), **copiado en este repositorio** en `docs/integration/video-service/`: `videos.md` (§17 subida directa, §4 reproducción, §5 webhooks, §14 análisis), `VerifyWebhook.java` + `VerifyWebhookTest.java`, `webhook-vector.json`, `playback-vector.json`, `verify-webhook.ts` y los `*.example.json`. Este documento copia de ese contrato **todo lo que AulasVirtuales necesita**; cuando haya duda, manda el contrato. Quien implemente no necesita acceso al repositorio del servicio.

> Regla para quien implemente: **no inventar campos ni códigos**. Todo nombre de campo, código de error, cabecera y regex de este documento está verificado contra el código del servicio. Lo que no esté aquí ni en `videos.md` no existe.

## 1. Problema y objetivo

AulasVirtuales tiene tres proveedores de vídeo: `S3` (por defecto: PUT prefirmado al bucket y `<video>` nativo con `Range`), `BUNNY` (con permiso por institución: TUS, transcodificación y reproductor en iframe) y `YOUTUBE`. No hay transcodificación propia, ni HLS, ni transcripción, ni conocimiento del vídeo. `MediaService` ramifica con `if` (no existe una abstracción de proveedor).

Kiwikoders tiene ahora un **servicio de vídeo propio** (gateway `https://video-api.kiwikoders.com`, entrega `https://video.kiwikoders.com`) que recibe el vídeo por PUT prefirmado al **mismo bucket R2 que ya usa AulasVirtuales** (perfil de almacenamiento parametrizable en el panel del servicio), lo transcodifica a HLS adaptativo en GPU, lo sirve con un reproductor embebible inteligente (reproduce el original mientras procesa y cambia a HLS cuando está listo), avisa por webhooks firmados y, opcionalmente, **analiza** el vídeo (transcripción Whisper + visión + síntesis Claude) produciendo resumen, capítulos, conceptos, preguntas, transcripción y *chunks* listos para indexar.

**Objetivo:** que ese servicio sea el **cuarto proveedor, `VIDEO_SERVICE`, y el predeterminado** de AulasVirtuales:

1. El superadministrador lo configura en la consola de plataforma (clave API y secretos cifrados, igual que Bunny).
2. Con el servicio configurado, **todo vídeo nuevo va al servicio** salvo que el superadministrador fije otro proveedor a una institución.
3. La subida va del navegador al bucket con el PUT prefirmado que emite **nuestra API** (sin pasar por el backend de AV), y el estado llega por webhook firmado más sondeo.
4. La reproducción usa el **embed** del servicio con un token firmado localmente por el backend de AV, integrado con el progreso del curso y con los comentarios anclados al segundo.
5. El **registro del vídeo** vive en `media_video` como hasta ahora (una fila por vídeo, `external_id` = id del servicio) y la **transcripción y el conocimiento** del vídeo se **copian a la base de datos de AulasVirtuales** (tablas nuevas con RLS) y se indexan con embeddings para búsqueda semántica dentro del curso y para el panel de conocimiento del alumno.

**No objetivos** (van a seguimientos, §13): migrar vídeos existentes de S3/Bunny al servicio; subtítulos dentro del embed; miniaturas firmadas en la lista de ítems; usar los *chunks* como contexto del tutor de IA (se deja la fachada preparada); subida multiparte reanudable; editor del conocimiento por el docente.

## 2. El servicio de vídeo: lo que AulasVirtuales consume

### 2.1 Hosts, autenticación, límites

| Entorno | Gateway (API de proyecto) | Entrega (embed, HLS, `info`) |
|---|---|---|
| Producción | `https://video-api.kiwikoders.com` | `https://video.kiwikoders.com` |
| Staging | `https://video-api-staging.kiwikoders.com` | `https://video-staging.kiwikoders.com` |

- Toda llamada `/v1/*` lleva `Authorization: Bearer vp_<base64url de 32 bytes>` (clave de proyecto, se muestra **una sola vez** al crearla en el panel del servicio). La clave identifica al proyecto; AV usa **un proyecto** (respuesta del usuario) y **una colección por institución** (`collection` = UUID del tenant).
- Errores: siempre `{"error":{"code","message"}}` (a veces con campos extra al mismo nivel: `analysis`, `analysisId`, `arev`).
- Límite de tasa del proyecto: aplica a `POST /v1/videos`, `.../upload/complete`, `.../upload/renew`, `.../reprocess` y `.../analysis` (`429 RATE_LIMITED`). No aplica a `GET`, `POST .../playback` ni `/v1/allowed-origins`.
- Cuerpo máximo 1 MiB (`413 PAYLOAD_TOO_LARGE`). Subida directa: hasta **5 000 000 000 bytes** (`413 UPLOAD_TOO_LARGE`), un solo PUT (sin multiparte).
- Caché de 60 s en la entrega: tras `complete`, `ready`, un cambio de `allowedOrigins` o una rotación de secreto, la entrega puede tardar hasta un minuto en reflejarlo.

### 2.2 Crear un vídeo con subida directa — `POST /v1/videos`

Cuerpo **estricto** (campo desconocido → `400 VALIDATION_ERROR`). AV envía exactamente:

```json
{
  "externalId": "<uuid de media_video.id>",
  "collection": "<uuid del tenant>",
  "title": "<título del ítem, ≤200>",
  "source": { "upload": { "filename": "<nombre, 1..255>", "sizeBytes": 734003200, "contentType": "video/mp4", "profile": "<media.videoservice.profile, solo si está fijado>" } },
  "retainOriginal": true,
  "autoProcess": true,
  "uploadTtlSec": 86400,
  "durationSec": 1234.5,
  "metadata": { "tenantId": "<uuid>", "itemId": "<uuid>" },
  "analysis": { "enabled": true, "language": "es" }
}
```

Reglas que AV debe respetar antes de llamar (si no, `400`):
- `externalId`: `^[A-Za-z0-9._:-]{1,128}$` (un UUID cumple). Único por proyecto; una repetición con el mismo `source.upload` devuelve `200` con la vista y un bloque `upload` nuevo (replay); con cualquier diferencia, `409 EXTERNAL_ID_CONFLICT`.
- `source.upload.filename`: 1..255, sin `/`, `\`, caracteres de control ni de formato (U+200B, U+202E, U+2028/2029). Solo se usa para la extensión de la clave del objeto.
- `source.upload.sizeBytes`: entero ≥ 1, **exactamente `file.size`** (el bucket rechaza con `403` un PUT de otro tamaño).
- `source.upload.contentType`: `^video\/[a-z0-9.+-]+$`, **minúsculas**, sin `;charset`. Se firma en la URL: el navegador debe enviar exactamente ese `Content-Type`.
- `source.upload.profile`: nombre del perfil de almacenamiento del proyecto; si se omite, el servicio usa `defaultOutputProfileId` del proyecto; si no hay ninguno, `422 NO_OUTPUT_PROFILE`.
- `durationSec` (opcional, > 0): acota la capacidad y el *timeout*; AV lo envía cuando el navegador lo conoce.
- `analysis.enabled:true` con el análisis apagado en el proyecto → `403 ANALYSIS_NOT_ENABLED`; con el análisis apagado en el despliegue → `501 ANALYSIS_DISABLED`. En ambos casos **no se crea nada**: AV reintenta sin `analysis` (ver §3.3 paso 2).
- `language` del análisis: `^[a-z]{2,3}(-[A-Za-z]{2,4})?$`.

Respuesta `201`:

```json
{ "id":"vid_<ULID>", "status":"awaiting_upload", "statusUrl":"/v1/videos/vid_...",
  "upload": { "protocol":"s3-put", "method":"PUT", "url":"https://<endpoint del bucket>/.../vp/vid_.../source/original.mp4?X-Amz-...",
              "headers":{"content-type":"video/mp4"}, "expiresAt":"2026-10-26T14:00:00Z", "maxBytes":734003200,
              "completeUrl":"/v1/videos/vid_.../upload/complete", "renewUrl":"/v1/videos/vid_.../upload/renew" } }
```

- `upload.expiresAt` es la caducidad de la **URL** (`min(3600, uploadTtlSec)` s); la **reserva** dura `uploadTtlSec` (24 h). La URL se renueva con `renew` sin tocar la reserva.
- Otros errores de creación: `403 PROFILE_FORBIDDEN`, `429 UPLOAD_LIMIT_REACHED` (500 reservas pendientes por proyecto), `429 CONCURRENCY_LIMIT`, `429 BUDGET_EXCEEDED`, `422 INPUT_TOO_LONG`, `400 UNKNOWN_PRESET`.
- **Nunca** registrar, loguear ni devolver al navegador en JSON de depuración la `upload.url` (lleva la firma).

### 2.3 PUT del navegador al bucket

```js
await fetch(upload.url, { method: 'PUT', headers: upload.headers, body: file })
```

- Cabeceras firmadas: `content-length;content-type;host`. El navegador pone `Content-Length` del archivo; AV envía solo `Content-Type` igual al de `upload.headers`. Cualquier otra cabecera firmada o un tipo/tamaño distinto → `403` **del bucket** (no de la API).
- **El bucket necesita una regla CORS** para los orígenes de la aplicación, si no, el PUT falla con error de red. **AV ya la gestiona**: `storage/internal/BucketCorsPreparer.prepare(s3, bucket, baseDomain)` (botón «Preparar bucket», `POST /api/platform/settings/storage/prepare`) escribe en ese mismo bucket una regla `PUT/GET/HEAD`, `AllowedHeaders *`, orígenes `https://<base>` y `https://*.<base>` (y `*` si el proveedor rechaza el patrón), y `PutBucketCors` **sustituye la configuración entera**. Esa regla ya cubre el PUT del servicio (que solo exige `Content-Type`). Lo que falta son los **dominios propios verificados** de las instituciones: §3.8 amplía `BucketCorsPreparer` para incluirlos. No hay ningún paso manual de CORS en el panel del servicio ni en R2 (§10.1).

### 2.4 Completar y renovar

`POST /v1/videos/:id/upload/complete` (cuerpo opcional y estricto `{durationSec}`; cuenta para el límite de tasa):

| Resultado | Significado para AV |
|---|---|
| `202 {"id","status":"processing","statusUrl"}` | Arrancó ahora. Vídeo → `PROCESSING`. |
| `200` con la vista completa | Ya estaba `processing` o `ready` (idempotente). Aplicar la vista. |
| `409 UPLOAD_NOT_FOUND` | El objeto aún no está en el bucket. **Reintentar** (el navegador reintenta; el cron del servicio también completará solo a los 120 s con `autoProcess`). |
| `422 UPLOAD_SIZE_MISMATCH`, `422 UPLOAD_INVALID` | **Final**: el servicio borra el objeto, el vídeo pasa a `failed` y llega `video.upload_failed`. Vídeo → `FAILED`. |
| `410 UPLOAD_EXPIRED` | Reserva caducada o ya fallida por caducidad. Vídeo → `FAILED` (`error = UPLOAD_EXPIRED`). |
| `409 UPLOAD_NOT_PENDING` | Vídeo `created` sin reserva o `failed` por otra causa. Vídeo → `FAILED`. |
| `404 NOT_FOUND` | Borrado o de otro proyecto. Vídeo → `FAILED` (`remote-not-found`). |
| `422 UPLOAD_PROFILE_MISSING`, `422 NO_OUTPUT_PROFILE` | Configuración rota en el servicio. `MEDIA_PROVIDER_ERROR` (502) al docente; el vídeo sigue `CREATED` y lo barre la limpieza. |
| `429 RATE_LIMITED/CONCURRENCY_LIMIT/BUDGET_EXCEEDED`, `422 INPUT_TOO_LONG`, `502 STORAGE_ERROR` | Capacidad o bucket: la reserva y el objeto siguen; reintentar más tarde (dentro de la reserva). `MEDIA_PROVIDER_ERROR` 502. |

`POST /v1/videos/:id/upload/renew` (sin cuerpo): `200 {"upload":{...}}` con URL nueva para el mismo objeto; errores `410 UPLOAD_EXPIRED`, `409 UPLOAD_NOT_PENDING`, `404`, `422 UPLOAD_PROFILE_MISSING`, `429 RATE_LIMITED`.

### 2.5 Consultar y borrar

`GET /v1/videos/:id` (es **la verdad**; el webhook solo avisa):

```json
{ "id":"vid_..", "status":"awaiting_upload|created|processing|ready|failed|deleted", "reprocessing":false,
  "externalId":"<uuid>", "collection":"<uuid tenant>", "title":"...",
  "source":{"kind":"profile","profile":"r2-prod","key":"vp/vid_../source/original.mp4"},
  "currentRevision":1, "durationSec":1234.5, "renditions":[{"name","width","height","fps","avgBitrateKbps","bytes","segments"}], "bytes":123456789,
  "error":{"code":"UPLOAD_EXPIRED","message":"..."}|null, "metadata":{...}|null,
  "analysis":{"status":"none|queued|running|ready|failed","stage":"assets|transcribe|describe|synthesize|publish"|null,"arev":1,"readyAt":"ISO"|null,"error":{"code"}|null}|null,
  "upload":{"expiresAt":"ISO","sizeBytes":734003200,"filename":"leccion-7.mp4"}|null }
```

- `durationSec`, `renditions` y `bytes` son `null` hasta que exista una revisión lista. Ignorar campos desconocidos (leer con `JsonNode` como hace `BunnyHttpClient`).
- `DELETE /v1/videos/:id?deleteFiles=true` → `200 {"deleted":true,"filesDeleted":bool,"video":{...}}`. Es idempotente, libera el `externalId`, cancela trabajos y análisis. Con `deleteFiles=true` borra todo `vp/<id>/` (revisiones, análisis y el original subido). Un `404` cuenta como hecho.
- `GET /v1/allowed-origins` → `200 {"origins":[...],"max":50}`; `PUT /v1/allowed-origins {"origins":[...]}` **sustituye toda la lista** (cuerpo estricto; lista idéntica en el mismo orden = no-op). Formato de cada origen: `https://host[:puerto]` exacto o `https://*.dominio.tld[:puerto]`; el `*` es la primera etiqueta entera y cubre uno o más niveles, **no** cubre el dominio desnudo (listarlo aparte), y deben seguirle al menos dos etiquetas. Sin `:443` explícito. No registrar comodines sobre sufijos públicos.
- `GET /v1/storage-profiles` → `{profiles:[{name,...}]}` sin credenciales (sirve para «Probar conexión» y para validar `media.videoservice.profile`).

### 2.6 Reproducción (entrega)

```
<delivery>/p/<projectId>/<exp>/<sig>/<videoId>/<recurso>      recursos: master.m3u8 | poster.jpg | info | original | <dir>/index.m3u8 | <dir>/init.mp4 | <dir>/seg_NNNNN.m4s
<delivery>/embed/<videoId>?t=<projectId>.<exp>.<sig>[&start=<s>][&autoplay=1][&progress=<2..300>]
```

- `exp` = epoch en segundos, `^(0|[1-9][0-9]{0,11})$`, **como máximo `now + 86400 + 300`**. `sig` = 64 hex minúsculas. Ids estrictos (`prj_`/`vid_` + ULID Crockford de 26 mayúsculas).
- **Firma (token v1)**: `sig = hex_minúsculas(HMAC-SHA256(clave = bytes UTF-8 del secreto, mensaje = "v1\n" + videoId + "\n" + exp))`. **El secreto se usa como sus bytes UTF-8, no se decodifica de hex.** Java de referencia (verbatim del contrato, `java.base`):

```java
public static String sign(String secret, String videoId, long exp) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    byte[] out = mac.doFinal(("v1\n" + videoId + "\n" + exp).getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(out);
}
public static String embedUrl(String delivery, String projectId, String secret, String videoId, long ttlSec) throws Exception {
    long exp = Instant.now().getEpochSecond() + ttlSec;
    return delivery + "/embed/" + videoId + "?t=" + projectId + "." + exp + "." + sign(secret, videoId, exp);
}
```

  Vectores de prueba: `docs/integration/playback-vector.json` del repositorio del servicio (copiarlo a `backend/src/test/resources/videoservice/`).
- El **secreto de reproducción** se obtiene **una sola vez** rotándolo en el panel del servicio (`POST /panel/v1/projects/:id/playback/rotate-secret` → `{"playbackSecret":"<64 hex>"}`); rotarlo invalida todos los tokens anteriores (con hasta 60 s de caché en la entrega).
- Embed: `<iframe src=embedUrl allow="fullscreen; autoplay" allowfullscreen>`. La página envía `Content-Security-Policy: ... frame-ancestors <allowedOrigins | 'none'>`: **el origen de la institución debe estar en `allowedOrigins`** o el iframe no carga (§3.8). `progress` fija el intervalo de `timeupdate` (por defecto 30 s).
- **Eventos iframe → padre**: `window.parent.postMessage({source:"vp-player", name, detail}, targetOrigin)`. El oyente filtra `event.origin === <origen de entrega>` y `event.data.source === "vp-player"`.

| `name` | `detail` | Cuándo |
|---|---|---|
| `ready` | `{duration: s\|null}` (original) o `{hls:true}` | Puede reproducir / HLS disponible mientras sonaba el original |
| `play`, `pause`, `ended` | — | Cambios de estado |
| `timeupdate` | `{currentTime, duration}` | Cada `progress` s de reproducción efectiva |
| `error` | `{code:"network"\|"media"\|"failed"}` | Fallo |
| `tokenexpired` | `{currentTime}` | El servidor respondió `403` (token caducado). Se emite **una vez** y el reproductor se queda en pausa hasta recibir `setSource`. |

- **Comandos padre → iframe**: `iframe.contentWindow.postMessage(cmd, deliveryOrigin)` con `{"source":"vp-host","name":"play"}`, `{"source":"vp-host","name":"pause"}`, `{"source":"vp-host","name":"seek","time":120}` (≥ 0), `{"source":"vp-host","name":"setSource","base":"/p/<pid>/<exp>/<sig>/<vid>","startAt":42.3}` (`base` debe ser ruta o URL **del origen de entrega** con esa forma). El iframe solo obedece a su ventana padre.
- El reproductor deja de sondear `info` tras 30 min en `awaiting_upload`/`processing`: montar el iframe **después** de `complete`. Hoy AV solo reproduce en `READY` (backend `MediaService.playbackUrl`/`MaterialService.playback` y frontend `video-player.tsx` con `ready = status === 'READY'`); §3.5 abre `PROCESSING` para `VIDEO_SERVICE` en los tres sitios.

### 2.7 Webhooks

- `POST <webhookUrl del proyecto>` con `Content-Type: application/json`, `X-Video-Event: <evento>`, `X-Video-Timestamp: <epoch s del envío; cada reintento trae el suyo>`, `X-Video-Signature: sha256=<64 hex minúsculas>`.
- **Firma**: `"sha256=" + hex(HMAC-SHA256(secreto UTF-8, X-Video-Timestamp + "." + bytes CRUDOS del cuerpo))`. Verificar sobre los bytes crudos (`@RequestBody byte[]` o `request.getInputStream()`), **antes** de parsear JSON.
- **Verificación**: rechazar si falta una cabecera, si el *timestamp* no es un entero canónico no negativo, si la firma no cumple `^sha256=[0-9a-f]{64}$`, si `|now − ts| > 300` s; comparar en tiempo constante; solo entonces parsear. Implementación de referencia **verbatim**: `docs/integration/VerifyWebhook.java` del servicio (`verify(secret, timestampHeader, byte[] rawBody, signatureHeader, nowSec, toleranceSec)`, `DEFAULT_TOLERANCE_SEC = 300`) con 55 vectores en `docs/integration/webhook-vector.json`: **copiar ambos** al backend de AV (clase `VideoServiceSignatures`, recurso de test `videoservice/webhook-vector.json`).
- Respuesta esperada: 2xx en < 10 s. Reintentos: 6 intentos en total a +1, +5, +15, +60 y +180 min. **Al menos una vez y desordenados**: deduplicar por `video.id` + evento (análisis: `analysis.id` + evento); **nunca degradar `ready` a `processing`**; releer `GET /v1/videos/:id`.
- Secreto: uno por proyecto, base64url de 32 bytes, se muestra **una sola vez** al crear el proyecto o al rotarlo (`POST /panel/v1/projects/:id/webhook/rotate-secret`). La URL se fija en el proyecto (panel del servicio → webhook).
- No se envía nada si el vídeo fue borrado antes de la entrega. `job.*` no se envían para vídeos.

| Evento | Cuándo | Cuerpo |
|---|---|---|
| `video.upload_completed` | Subida verificada y `r1` arrancada (por `complete` o por el cron). Una vez por vídeo. | `{event, video}` |
| `video.upload_failed` | `UPLOAD_EXPIRED`, `UPLOAD_SIZE_MISMATCH` o `UPLOAD_INVALID` (código en `video.error.code`). No llega además `video.failed`. | `{event, video}` |
| `video.ready` | Una revisión terminó (la primera o un reproceso). | `{event, rev, video}` |
| `video.failed` | La primera revisión falló o fue cancelada. | `{event, rev, video}` |
| `video.reprocess_failed` | Un reproceso falló; el vídeo sigue `ready`. | `{event, rev, video}` |
| `video.analysis_ready` | Análisis terminado y archivos en el bucket. | `{event, arev, analysis, video}` |
| `video.analysis_failed` | Fallo final del análisis (no para `CANCELED`). | `{event, arev, analysis, video}` |

`video` es la vista completa de §2.5 **en el momento del envío**; `metadata` y `externalId` vienen dentro.

### 2.8 Análisis (transcripción y conocimiento)

- Interruptores del **proyecto** (panel del servicio): `analysisEnabled`, `analysisEnabledDefault`, `analysisLanguage`, `analysisOutputLanguage`, `analysisMinutesLimit`. Coste ≈ **0,19 USD por hora de clase**; cuenta contra `monthlyBudgetUsd`. Dura de minutos a un par de horas: es asíncrono.
- `GET /v1/videos/:id/analysis[?arev=n]` (siempre `Cache-Control: no-store`):

```json
{ "id":"van_..","status":"ready","stage":"publish","arev":1,"readyAt":"ISO","error":null,
  "language":"es","outputLanguage":"es",
  "inputs":{"sourceRevision":1,"assetsVersion":"1","asrModel":"...","visionModel":"...","synthModel":"...","promptVersion":"1.1"},
  "stats":{"audioChunks":6,"frames":58,"tokens":{...},"estimatedUsd":0.2018,"chunks":212,"analysisCostUsd":0.1818},
  "artifacts":{"knowledge":"<URL prefirmada>","chunks":"...","transcript":"...","frames":"...","markdown":"..."} }
```

  Errores: `404` (sin análisis o `arev` desconocido), `409 ANALYSIS_NOT_READY` (con campo `analysis` al mismo nivel), `409 PROFILE_MISSING`. Las URLs de `artifacts` son GET prefirmadas de **3600 s**: descargarlas **sin** `Authorization`, **no almacenarlas ni loguearlas**.
- `POST /v1/videos/:id/analysis` (cuerpo opcional `{reanalyze?, regenerateAssets?}`) → `202 {"analysisId","arev","status":"queued"}`; `409 ANALYSIS_EXISTS` si ya hay uno `ready` y no se pide `reanalyze`. Cuenta para el límite de tasa.
- **`knowledge.json`** (`schemaVersion` 1, `additionalProperties:false`): `videoId`, `arev`, `sourceRevision`, `language|null`, `outputLanguage`, `durationSec`, `summary:{oneLine, paragraph, detailed}`, `chapters[]:{index≥1, title, startSec, endSec, summary, keyPoints[], frameRefs[]}` (mínimo 1), `concepts[]:{term, definition, firstSeenSec, chapter}`, `highlights[]:{sec, title, why}`, `questions[]:{sec, text}`, `transcript:{segments:[{start,end,text}]}`, `visual[]:{t, kind(slide|whiteboard|code|screen|person|other), text, description}`, `inputs`, `stats`. Tiempos en segundos. El texto lo escribe un modelo y puede contener errores.
- **`chunks.jsonl`**: una línea JSON por *chunk* con `id, videoId, arev, kind, chapter, startSec, endSec, text, lang`. `id` = `<videoId>:a<arev>:c<NNNN>` (estable dentro de un `arev`), `kind` ∈ `transcript|visual|chapter|summary|concept`, `chapter` entero o `null`, `startSec < endSec`. Tamaño ≈ 1–2 MB por hora.
- **`knowledge.md`**: Markdown con capítulos `[mm:ss]`. **`transcript.json`**: `{language, segments:[{start,end,text,words:[{word,start,end}]}], provider, model}`.
- Flujo de indexado recomendado por el contrato: verificar firma → responder `200` rápido → `GET .../analysis?arev=<arev>` → descargar `artifacts.chunks` sin auth → partir por `\n` → *embed* de cada `text` → *upsert* por `id` → **solo después** borrar los *chunks* de `arev` anteriores. Deduplicar por `analysis.id` + evento.

## 3. Comportamiento

### 3.1 Consola de plataforma: ajustes del servicio de vídeo

Pantalla nueva `/console/settings/video-service` («Vídeo (servicio propio)»), clon de `/console/settings/bunny` (mismo patrón `page.tsx` → `lazy-*-form.tsx` → `*-form.tsx`, `useApiForm`, `CopyField`, tarjeta de estado con `Badge`s, botón «Probar conexión»). Claves de plataforma (`platform_setting`, cifradas las secretas con `SETTINGS_MASTER_KEY`, auditadas sin valores, recarga en caliente ≤ 30 s):

| Clave | Secreta | Validador (`SettingRegistry`) | Qué es |
|---|---|---|---|
| `media.videoservice.api_base_url` | no | `apiBaseUrl` (https; http solo en loopback) | Gateway, p. ej. `https://video-api.kiwikoders.com` |
| `media.videoservice.delivery_base_url` | no | `apiBaseUrl` | Entrega, p. ej. `https://video.kiwikoders.com` |
| `media.videoservice.project_id` | no | `^prj_[0-9A-HJKMNP-TV-Z]{26}$` | Id del proyecto (va en los tokens de reproducción) |
| `media.videoservice.api_key` | **sí** | `^vp_[A-Za-z0-9_-]{20,256}$` | Clave de proyecto `vp_…` |
| `media.videoservice.playback_secret` | **sí** | `^[0-9a-f]{64}$` | Secreto de reproducción (de la rotación en el panel del servicio) |
| `media.videoservice.webhook_secret` | **sí** | `^[A-Za-z0-9_-]{32,256}$` | Secreto de webhooks del proyecto |
| `media.videoservice.profile` | no | `^[^\p{Cc}]{1,100}$` | Nombre del perfil de almacenamiento (opcional; si vacío, el proyecto usa su perfil por defecto) |
| `media.videoservice.analysis` | no | `^(on\|off)$` | Pedir análisis al crear cada vídeo. **Ausente = `on`** (decisión §11) |
| `media.videoservice.analysis_language` | no | `^[a-z]{2,3}(-[A-Za-z]{2,4})?$` | Idioma del habla (opcional; si vacío, el servicio detecta) |

- `VideoServiceConfig.isConfigured()` = `api_base_url`, `delivery_base_url`, `project_id`, `api_key` y `playback_secret` presentes. `canVerifyWebhooks()` = `webhook_secret` presente. `analysisRequested()` = `analysis` ausente o `on`.
- La tarjeta de estado muestra: configurado, reproducción lista, webhooks listos, **orígenes sincronizados** (resultado de la última sincronización, §3.8) y el **coste del análisis** («≈ 0,19 USD por hora de vídeo, se cobra al proyecto del servicio»).
- `CopyField`s: la URL del webhook (`<app.media.videoservice.webhook-base-url>/api/webhooks/video-service`), los orígenes que AV registrará en el proyecto (lista calculada, §3.8) y la regla CORS del bucket que hay que pegar en el panel del servicio (§10.1).
- «Probar conexión» → `POST /api/platform/settings/video-service/test` (10/min por IP como `storage/test`): paso `auth` = `GET /v1/allowed-origins` (401 → «clave inválida»); paso `profile` (solo si hay `profile`) = `GET /v1/storage-profiles` y que el nombre exista; paso `delivery` = `HEAD <delivery>/assets/player.js` (debe ser 200). Audita `videoservice.test` con `ok/step/ms`.
- «Sincronizar orígenes ahora» → `POST /api/platform/settings/video-service/sync-origins` (§3.8), 10/min.
- Guardar una clave de proyecto distinta **no** bloquea aunque haya vídeos (al contrario que la biblioteca de Bunny, guard M-3): los vídeos están en un solo proyecto y la clave solo autentica. Cambiar `project_id` con vídeos existentes **sí** se bloquea (`error.media.project-in-use`) porque los tokens de reproducción llevan el id y los vídeos pertenecen a ese proyecto.

### 3.2 Destino de un vídeo nuevo (lo decide el backend)

`tenant_quota.bunny_enabled` (booleano) se sustituye por `tenant_quota.video_provider text NULL CHECK IN ('S3','BUNNY','VIDEO_SERVICE')` (V37 hace el *backfill*: `true` → `'BUNNY'`, `false` → `NULL`, y **borra la columna**).

| `tenant_quota.video_provider` | Servicio configurado | Bunny configurado | Destino |
|---|---|---|---|
| `NULL` (por defecto) | sí | da igual | **VIDEO_SERVICE** |
| `NULL` | no | da igual | **S3** |
| `'VIDEO_SERVICE'` | sí | — | VIDEO_SERVICE |
| `'VIDEO_SERVICE'` | no | — | S3 (la ficha avisa) |
| `'BUNNY'` | — | sí | BUNNY |
| `'BUNNY'` | — | no | S3 (la ficha avisa) |
| `'S3'` | — | — | S3 |

- `QuotaService.videoDestination()` implementa la tabla. `current()` sigue acotando `videoMax` con `assets.maxUploadBytes(COURSE_VIDEO)` solo para S3; para `VIDEO_SERVICE` el tope por vídeo es `min(<máximo por vídeo efectivo>, 5 000 000 000)`, donde el máximo efectivo es el de siempre (`tenant_quota.max_video_bytes` > ajuste `material.default.max_video_bytes` > `BUILTIN_MAX_VIDEO_BYTES` = **1 GiB**). Es decir: por defecto **1 GiB por vídeo**, y el superadministrador lo sube por institución o por plataforma hasta los 5 GB del servicio. (`BUILTIN_BUNNY_CUT_MAX_BYTES` = 5 GiB es solo la base del corte anti-coste de Bunny y no interviene.)
- Ficha de institución (`/console/tenants/[id]`, `TenantVideoCard`): el `Switch` pasa a ser un `Select` con cuatro opciones: «Por defecto de la plataforma (→ <destino efectivo>)», «Almacenamiento (S3)», «Bunny Stream», «Servicio de vídeo». Se guarda con `PUT /api/platform/tenants/{id}/video-provider {"videoProvider": "S3"|"BUNNY"|"VIDEO_SERVICE"|null}`. Alertas si la elección no está configurada. `Badge` con el destino efectivo.
- Cambiar el destino no toca los vídeos existentes (como hoy con Bunny).
- Docentes y alumnos no eligen nada; `MaterialQuotaDto.videoProvider` pasa a admitir `'VIDEO_SERVICE'`.

### 3.3 Subida con `VIDEO_SERVICE`

1. `POST /api/tenant/courses/{courseId}/material/video-uploads` (mismo endpoint, mismo cuerpo `{sectionId, title?, filename, sizeBytes, contentType, durationSeconds?}` — se **añade** `durationSeconds` opcional, `@Min(1) @Max(86_400)`, que hoy solo viaja en `complete`). Backend (`MaterialService.createVideoUpload`, `@Transactional(NOT_SUPPORTED)`):
   1. Tx corta: sección → curso, `access.requireEdit`, `d = quotas.videoDestination()`, `quotas.checkVideoUpload(sizeBytes)`; si `d == VIDEO_SERVICE`: normalizar `contentType` a minúsculas sin parámetros (`videoContentTypeForService`), validar `^video/[a-z0-9.+-]+$` (si no, `VIDEO_FORMAT_UNSUPPORTED`), `sizeBytes ≤ 5 000 000 000` (si no, `UPLOAD_TOO_LARGE`), y **generar aquí el `UUID videoId`** que será `media_video.id` y el `externalId` remoto.
   2. **Fuera de transacción**: `videos.createRemoteUpload(videoId, tenantId, title, filename, sizeBytes, contentType, durationSeconds)` → `POST /v1/videos` (§2.2) con `analysis` si `config.analysisRequested()`. Si responde `403 ANALYSIS_NOT_ENABLED` o `501 ANALYSIS_DISABLED`, **repetir una vez sin `analysis`** y auditar `videoservice.analysis.unavailable` (una vez por hora como máximo, con *rate-limit* en memoria). Devuelve `RemoteUpload(externalId, grant, reservationExpiresAt)`.
   3. Tx: `lockedEditableSection` → `quotas.lockInstitution()` → `checkVideoUpload` → `videos.registerVideoService(videoId, remote, title, sizeBytes, me)` (fila `media_video` con `provider='VIDEO_SERVICE'`, `external_id = vid_…`, `status='CREATED'`, `declared_size_bytes`, `upload_expires_at = reservationExpiresAt`) → `items.save(CourseItem.video(...))` (DRAFT). Si esta tx falla: `videos.discardRemoteUpload(...)` = `DELETE /v1/videos/<vid>?deleteFiles=true` (mejor esfuerzo, errores solo al log).
   4. Respuesta `VideoUploadTicket` con `provider:"VIDEO_SERVICE", itemId, videoId, uploadUrl, headers, expiresAt` (los campos de Bunny y `assetId` nulos). `Cache-Control: no-store`. El `toString`/log del ticket nunca incluye `uploadUrl`.
2. Navegador (`upload-task.ts`): si `ticket.provider === 'VIDEO_SERVICE'` → mismo camino que S3 (`putWithProgress(uploadUrl, headers, file)`), con dos diferencias: (a) si faltan menos de 5 min para `expiresAt` **antes** de empezar el PUT, pedir `POST /api/tenant/items/{itemId}/video-upload/renew` (devuelve un ticket nuevo del mismo proveedor); (b) al terminar el PUT, `POST /api/tenant/items/{itemId}/video-upload/complete` con `{durationSeconds}` si se conoce; ante `409 VIDEO_UPLOAD_NOT_VISIBLE` reintentar `complete` hasta 5 veces con 3 s entre intentos; tras ello, dejar la tarea en `processing` igualmente (el cron del servicio completará y llegará el webhook). La tarea queda en estado `processing` y entra en `#poll` (el sondeo existente de `tenant/courses/<c>/material`, hasta 2 h) hasta `READY` → `done` o `FAILED` → `fail(PROCESSING_FAILED)`.
   - **No** se ejecuta la preparación MP4 (`prepareVideoUpload`) con `VIDEO_SERVICE`: el servicio transcodifica cualquier formato. `add-file-dialog` acepta `video/*` (como con Bunny) y, si el navegador no da `file.type`, deriva el tipo de la extensión (`mp4→video/mp4, m4v→video/x-m4v, mov→video/quicktime, webm→video/webm, mkv→video/x-matroska, avi→video/x-msvideo, wmv→video/x-ms-wmv, mpg|mpeg→video/mpeg, ts→video/mp2t, 3gp→video/3gpp`, resto `video/mp4`). Si el navegador conoce la duración (`<video>` metadata, ya se hace en la preparación S3; extraer esa lectura a `readDuration(file)` reutilizable) se envía `durationSeconds`.
   - `resumable: false` (no hay pausa/reanudación), igual que S3. `cancel()` antes de `#uploaded` borra el ítem (`DELETE tenant/items/<id>`), lo que borra el vídeo remoto (§3.6). `retry()` tras un PUT fallido: borrar ítem y volver a `#begin` (como S3).
3. Backend `completeVideoUpload(itemId, durationSeconds)` para `VIDEO_SERVICE` (`NOT_SUPPORTED`): fuera de tx `videos.completeVideoServiceUpload(videoId, durationSeconds)` → `POST .../upload/complete`; mapear según §2.4 (`202/200` → aplicar vista y `PROCESSING`; `409 UPLOAD_NOT_FOUND` → lanzar `VIDEO_UPLOAD_NOT_VISIBLE` (409 nuevo) sin tocar nada; finales → `FAILED` con `error` = código del servicio); después tx `lockedEditableItem` → `quotas.lockInstitution()` → aplicar la vista → `quotas.checkVideoAfterUpload()`. Idempotente. Publica `VideoStatusChanged` solo cuando cambia el estado.
4. `renewVideoUpload(itemId)` para `VIDEO_SERVICE`: `access.requireEdit`; fuera de tx `POST .../upload/renew`; `410` → marcar `FAILED (UPLOAD_EXPIRED)` y lanzar `VIDEO_UPLOAD_EXPIRED` (410 nuevo); `409 UPLOAD_NOT_PENDING` → `VIDEO_UPLOAD_NOT_PENDING` (409); éxito → ticket nuevo.
5. Reserva de cuota: `MediaVideoRepository.videoBytesInUse` pasa a `provider IN ('BUNNY','S3','VIDEO_SERVICE')` y para `VIDEO_SERVICE` cuenta `declared_size_bytes` en `CREATED/UPLOADING/PROCESSING` y **`declared_size_bytes + coalesce(size_bytes,0)`** en `READY` (`size_bytes` = `bytes` de la vista, el tamaño de las renditions HLS; el original se conserva en el bucket por `retainOriginal:true`, así que el consumo real es original + HLS). No hace falta el corte por sobre-cuota I-1 de Bunny: el servicio rechaza al completar cualquier tamaño distinto del declarado.

### 3.4 Estado: webhook + sondeo (la API es la verdad)

- Endpoint nuevo `POST /api/webhooks/video-service`, calcado de `BunnyWebhookController`:
  1. Leer cuerpo acotado a **64 KB** (`readBounded`; la vista del vídeo con `renditions`, `metadata` ≤ 4 KB y `analysis` cabe de sobra); mayor → `401` vacío.
  2. `VideoServiceSignatures.verifyWebhook(config.webhookSecret(), tsHeader, body, sigHeader, nowSec, 300)` (copia verbatim de `VerifyWebhook.java`); secreto ausente, cabeceras ausentes, firma o ventana inválidas → **`401` vacío** (sin cuerpo, sin pistas).
  3. Parsear con `mapper.readTree(body)`; error de JSON → `200`. Leer `event` (o la cabecera `X-Video-Event`), `video.id`, `video.externalId`, `analysis.id`, `arev`. `video.id` debe cumplir `^vid_[0-9A-HJKMNP-TV-Z]{26}$`; si no, `200`.
  4. `UUID tenant = jdbc.queryForObject("SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)", UUID.class, videoId)` (función `SECURITY DEFINER` nueva, V37; la política `definer_lookup` ya existe). Nulo → `200`.
  5. `TenantContext.runAs(tenant, …)`: tx corta `findByProviderAndExternalId(VIDEO_SERVICE, id)`; si no existe → `200`. Debounce como Bunny: para eventos `video.upload_*`, `video.ready`, `video.failed`, `video.reprocess_failed` saltar la relectura si `recentlyRead` (READY, o no-CREATED y `updated_at` < 10 s); para `video.analysis_*` saltar solo si `analysis_status` ya es `ready`/`failed` con ese `arev`.
  6. `media.refreshFromProvider(videoId)` (§ siguiente). **Siempre `200`** salvo el `401` de firma. Nunca loguear cuerpo, firma ni secreto.
- Registro en `SecurityConfig` (`permitAll` del `POST` y lista `ignored` del `BearerTokenResolver`, líneas 37 y 66), `RateLimitFilter` (300/min, junto a `bunny-stream`), ya exento de `TenantContextFilter` por el prefijo `/api/webhooks/`.
- **`refreshFromProvider` para `VIDEO_SERVICE`** (`MediaService`, fuera de tx la llamada HTTP, luego `lockById` + `applyRemote`): `GET /v1/videos/<ext>`; `404` → `markFailed("remote-not-found")`; vista → mapeo de estado:

| `status` del servicio | `media_video.status` | Otros campos |
|---|---|---|
| `awaiting_upload`, `created` | `CREATED` (no retrocede desde `PROCESSING`) | `upload_expires_at` |
| `processing` | `PROCESSING` | `encode_progress = 50` (no hay progreso fino) |
| `ready` | `READY` (terminal; nunca retrocede) | `duration_seconds = round(durationSec)`, `size_bytes = bytes`, `encode_progress = 100`, `thumbnail_url = NULL` |
| `failed` | `FAILED` | `error = error.code` (`UPLOAD_EXPIRED`, `UPLOAD_SIZE_MISMATCH`, `UPLOAD_INVALID`, otros) |
| `deleted` | `FAILED` | `error = "remote-deleted"` |

  Además siempre: `analysis_status = analysis.status` (`none` si `analysis` es nulo), `analysis_arev = analysis.arev`, `analysis_error = analysis.error.code`, **con una excepción**: si la fila tiene `analysis_error = 'INGEST_FAILED'` y `analysis.arev` de la API es el mismo `analysis_arev`, se conservan `analysis_status='failed'` y el error (la ingesta de ese `arev` ya se dio por imposible, §3.9); un `arev` nuevo en la API sobrescribe todo y pone `analysis_ingest_failures = 0`. `applyRemote` devuelve si cambió algo y publica `VideoStatusChanged` solo al cambiar `status` (eso dispara «publicar cuando esté listo», `onVideoStatusChanged`, sin cambios).
- **Sondeo de respaldo** (`MediaJobs.pollPending`): la consulta pasa a `provider IN ('BUNNY','VIDEO_SERVICE')` y despacha por proveedor; `MediaScheduler.poll()` corre si Bunny **o** el servicio están configurados. Mismo ritmo (`PT2M`, 50 por institución, `FOR UPDATE SKIP LOCKED`). Para `VIDEO_SERVICE` se sondean también los vídeos `READY` con `analysis_status IN ('queued','running')` (para conocer el análisis sin webhook), con un segundo `UPDATE … RETURNING` acotado a 20 por tick.
- **Subidas abandonadas**: `cleanup()` extiende el bloque Bunny: si el servicio está configurado, `staleUploads` incluye `VIDEO_SERVICE` en `CREATED` con `created_at < now − staleUploadAge` (48 h; la reserva del servicio caduca a las 24 h, así que `GET` ya dirá `failed`); `confirmAbandoned` hace `GET` y confirma si `failed`, `deleted` o `404`; `removeAbandonedVideos` borra el ítem y encola el borrado remoto. Las sentencias `provider='BUNNY'` de `lockAbandoned`/`deleteAbandoned` pasan a recibir el proveedor por parámetro.

### 3.5 Reproducción

- `GET /api/tenant/items/{id}/playback` para `VIDEO_SERVICE`: requiere `status ∈ {PROCESSING, READY}` (en `PROCESSING` el embed reproduce el original mientras procesa, que es la gracia del reproductor; en `CREATED` → `VIDEO_NOT_READY` 409, como hoy). Devuelve:

```json
{ "type":"iframe", "protocol":"video-service", "embedUrl":"<delivery>/embed/<vid>?t=<pid>.<exp>.<sig>&progress=5", "base":"<delivery>/p/<pid>/<exp>/<sig>/<vid>", "playerOrigin":"<delivery>", "expiresAt":"ISO" }
```

  `PlaybackView` gana los campos nulos `protocol`, `base`, `playerOrigin` (Bunny: `protocol:"bunny"`, YouTube: `"youtube"`; ambos sin `base`). TTL del token: `app.media.videoservice.playback-ttl` (por defecto **`PT2H`**, máximo `PT24H`); `exp = now + ttl`. Firma local con `VideoServiceSignatures.playbackToken(secret, videoId, exp)` (§2.6). No se llama al servicio para reproducir.
  - `start`: el frontend añade `&start=<initialTime>` al `embedUrl` cuando hay posición de reanudación (`position > 5` y no a < 5 s del final, misma regla que el nativo): así el embed **sí reanuda**, a diferencia de Bunny (ADR 0050 se enmienda en esto).
- Frontend `video-player.tsx`: rama `data.type === 'iframe' && data.protocol === 'video-service'` → `<VideoFrame src={embedUrl + start}>` con `allow="fullscreen; autoplay"`, `useIframeProgress('video-service', …)` y **también** `<LazyVideoCommentsPanel control={iframeControl}>` (hoy solo en la rama `file`).
  - `iframe-protocols.ts`, protocolo `video-service`: no envía suscripción; acepta solo mensajes con `e.origin === playerOrigin` y `e.data.source === 'vp-player'`; `timeupdate` → `{type:'tick', time: detail.currentTime, duration: detail.duration}`; `pause`/`ended` → `{type:'stop'}`; `tokenexpired` → callback `onTokenExpired(detail.currentTime)`; `error` → callback `onError(code)`.
  - **Renovación**: en `tokenexpired`, el componente llama a `reload()` de `usePlayback` (nuevo `GET playback`) y, al llegar, envía `{"source":"vp-host","name":"setSource","base":<base nuevo>,"startAt":<currentTime>}` al iframe. Sin recargar el iframe.
  - **`IframeVideoControl`** (nuevo, `lib/material/iframe-video-control.ts`) implementa `NativeVideoControl {currentTime(), seek(seconds, play?), pause()}` sobre `postMessage` (`seek` + `play`, `pause`) y mantiene `currentTime` con el último `timeupdate` (por eso `progress=5`: error máximo 5 s, aceptable para anclar comentarios; decisión §11). Lo consumen el panel de comentarios y el panel de conocimiento (§3.9).
  - CSP: `frame-src` y `connect-src` reciben los orígenes de `VIDEO_SERVICE_ORIGINS` (variable nueva del frontend: origen de entrega **y** origen del endpoint del bucket para el PUT; §6).
- `VideoSpaces.byItem` (comentarios, ADR 0047) admite `provider ∈ {S3, VIDEO_SERVICE}` con `status == READY` (en `PROCESSING` no se anclan comentarios: la duración aún no es fiable).
- `ProgressService.knownDuration` ya lee `media_video.duration_seconds`, que se rellena en `READY`; mientras `PROCESSING` usa la duración enviada por el reproductor (`timeupdate.duration`). Sin cambios en `ProgressPolicy`.
- `reportPlayback` sigue siendo solo S3 (404 para los demás): sin cambios.

### 3.6 Borrado

`removeItem` → `videos.delete(videoId)`: para `VIDEO_SERVICE`, `deletions.enqueue(provider='VIDEO_SERVICE', libraryId=<project_id>, externalId=<vid_…>)` dentro de la misma tx (idempotente). `MediaJobs.processDeletions()` despacha por `provider`: `DELETE /v1/videos/<id>?deleteFiles=true` (`200` o `404` = hecho; `VideoServiceException` → `failed(id, msg)` con el *backoff* existente). Borra el original, las revisiones HLS y el análisis del bucket; las filas de conocimiento de AV caen por `ON DELETE CASCADE` al borrar `media_video` (como hoy, `media_video` se borra con el ítem). Nota del contrato: un PUT tardío con una URL ya emitida puede dejar un huérfano bajo `vp/<id>/source/`; para cubrirlo, la primera ejecución con `200` no marca `done` sino que reprograma **un** reintento de cortesía a `+1 h` (columna `attempts` y `next_attempt_at` existentes; `done` tras el segundo `200`/`404`).

### 3.7 Cuota

Ver §3.3.5 y §3.2. El máximo por vídeo efectivo de la institución sigue mandando (por defecto 1 GiB; el servicio corta a 5 GB decimales: AV usa el menor de los dos). `checkVideoAfterUpload` se ejecuta en `complete` como con S3.

**Exceso al pasar a `READY` (decisión):** al crear y al completar solo se reserva y comprueba `declared_size_bytes`; en `READY` el consumo pasa a ser original + HLS (hasta ~2× lo declarado) y **no se comprueba nada entonces**: una institución al borde del límite puede quedar por encima. Se acepta: el siguiente `checkVideoUpload` lo bloquea y la ficha de cuota lo muestra en rojo. No se corta ni se borra ningún vídeo por esto (no hay equivalente al corte I-1 de Bunny). Alternativas descartadas por ahora: reservar una estimación del HLS al crear (penaliza siempre) o degradar el vídeo en `READY` (pierde trabajo pagado).

### 3.8 Orígenes permitidos: sincronización automática

El embed solo carga desde orígenes en `allowedOrigins` del proyecto. AV **es dueña de esa lista** (un proyecto = AV):

- Lista deseada = `https://*.<app.tenancy.base-domain>` + `https://<hostname>` por cada `tenant_domain` con `kind='CUSTOM' AND verification_status='VERIFIED'` de instituciones activas, ordenada (comodín primero, luego alfabético), **máximo 50** (`max` de la respuesta): si hay más, se envían los 50 primeros, se audita `videoservice.origins.overflow` con el número y la tarjeta de estado lo muestra en rojo. (Seguimiento en el servicio: subir el tope; §13.)
- `VideoServiceOriginsSync` (`@Component` en `media/internal/videoservice/`): `sync()` = `GET /v1/allowed-origins` → si la lista normalizada difiere, `PUT`; devuelve `SyncResult(origins, max, changed, overflow)`. Se ejecuta (a) `@Scheduled(fixedDelay=PT10M, initialDelay=PT2M)` en `MediaScheduler` si el servicio está configurado (solo en los procesos con `app.scheduling.enabled`, es decir `app`, no `platform-app`), (b) al pulsar «Sincronizar orígenes ahora» y (c) al guardar los ajustes del servicio (`PUT settings/video-service` → `sync()` tras `settings.update`, errores solo en la respuesta, no bloquean el guardado). Un `tenant_domain` recién verificado tarda ≤ 10 min en poder reproducir (y ≤ 1 min más por la caché de la entrega): documentarlo en la ayuda de dominios.
- Las instancias de `app` ×2 pueden coincidir: `PUT` idéntico es no-op en el servicio; da igual.
- **CORS del bucket, misma lista:** `BucketCorsPreparer.prepare(s3, bucket, baseDomain)` pasa a recibir además los dominios propios verificados (`prepare(s3, bucket, baseDomain, List<String> extraOrigins)`; la regla sigue siendo `PUT/GET/HEAD`, `AllowedHeaders *`, y conserva la caída a `*` si el proveedor rechaza el patrón). `VideoServiceOriginsSync.sync()`, cuando la lista cambia y el almacenamiento S3 está configurado, vuelve a ejecutar `prepare` con la lista nueva (tope: R2 admite hasta 100 reglas/orígenes; si se supera, cae a `*`). «Preparar bucket» de la pantalla de almacenamiento usa la misma lista, así que ya no borra los dominios propios. Esto es lo único que toca el módulo `storage`.

### 3.9 Conocimiento del vídeo (transcripción, resumen, capítulos, búsqueda)

**Ingesta** (`VideoKnowledgeJobs.tick()`, `@Scheduled(fixedDelay=PT1M)` en `MediaScheduler`, por institución activa, bloqueo consultivo `media-knowledge:<tenant>`):
1. Tx de lectura: `media_video` con `provider='VIDEO_SERVICE' AND analysis_status='ready' AND analysis_arev > coalesce((select arev from media_video_knowledge k where k.video_id = v.id), 0)` (máximo 5 por tick e institución).
2. Fuera de tx, `VideoKnowledgeIngest.fetch(externalId, arev)`: `GET /v1/videos/<id>/analysis?arev=<arev>`; `409 ANALYSIS_NOT_READY` o `404` → saltar (se reintenta al tick siguiente). Cada fallo (HTTP, descarga, validación) incrementa `media_video.analysis_ingest_failures` en una tx corta; con **10** fallos para el mismo `arev`, `analysis_status='failed'`, `analysis_error='INGEST_FAILED'` (persistente y respetado por la relectura, §3.4) y el vídeo sale de la selección; un éxito pone el contador a 0; descargar `artifacts.knowledge` (tope **8 MB**), `artifacts.chunks` (tope **32 MB**) y `artifacts.markdown` (tope **1 MB**) con `HttpClient` **sin** `Authorization`, *timeout* total 60 s por archivo, sin redirecciones. Validar `knowledge.schemaVersion == 1`, `knowledge.videoId == externalId`, `knowledge.arev == arev`; `chunks`: cada línea con `id` que empiece por `<videoId>:a<arev>:`, `startSec < endSec`, `kind` del enum; líneas inválidas se descartan y se cuentan.
3. Tx de escritura (`REQUIRES_NEW`): *upsert* `media_video_knowledge` (una fila por vídeo, se sustituye entera), borrar `media_video_chunk` del vídeo con `arev` distinto, *upsert* los *chunks* por `(video_id, chunk_id)` con `text_hash = sha256(text)`. Los embeddings de *chunks* cuyo `text_hash` no cambió se conservan (la clave es `chunk_id` del servicio, estable dentro de un `arev`; entre `arev` cambian y se reindexan).
4. Publicar `VideoKnowledgeReady(videoId, arev)` (evento de aplicación, para invalidar caché del ítem si la hay).

**Embeddings** (`VideoChunkIndexJobs.tick()`, `@Scheduled(fixedDelay=PT2M)`, calcado de `SemanticIndexJobs`): puertas `app.media.videoservice.index.enabled` (por defecto `true`) y `ai.status().embedding()`; sonda `embed(["sonda"])` para `model_id`/`dimensions`; lotes de 64 textos, máximo 256 por institución y tick; `ai.embed(...)` **fuera** de toda transacción (`maxWait` 5 s); `store.save` en tx nueva por vector; textos venenosos apartados en memoria (3 intentos, 6 h). Pendientes = *chunks* sin fila en `media_video_chunk_embedding`, o con `model_id`/`dimensions` distintos, o con `text_hash` distinto. Reutiliza `forum_dot(real[], real[])`.

**API** (bajo `/api/tenant`, mismas reglas de visibilidad que `playback`: `visibleVideoItem`):
- `GET /items/{itemId}/knowledge` → `VideoKnowledgeDto {videoId, arev, language, outputLanguage, durationSec, summary{oneLine,paragraph,detailed}, chapters[], concepts[], highlights[], questions[], transcript{segments[]}, hasMarkdown}`; `404` si no hay conocimiento. `Cache-Control: private, max-age=300`.
- `GET /items/{itemId}/knowledge/markdown` → `text/markdown` (descarga, solo editores del curso: `access.requireEdit`).
- `GET /courses/{courseId}/videos/search?q=<1..200 chars>&limit=<1..20, def 10>` → `access.requireView`; embed de `q` fuera de tx (`AiGateway.embed`, `maxWait` 3 s; sin embeddings → `503 VIDEO_SEARCH_NOT_READY` como la búsqueda del foro); SQL: `forum_dot(e.vector, :q) / e.norm` sobre `media_video_chunk_embedding e JOIN media_video_chunk c JOIN course_item i ON i.video_id = c.video_id` limitado a los ítems **visibles para el usuario** en ese curso (secciones e ítems publicados salvo editores), `model_id = :model`, candidatos ≤ 2 000, `ORDER BY score DESC LIMIT :limit`; respuesta `[{itemId, itemTitle, chunkId, kind, chapter, startSec, endSec, snippet (≤ 300 chars), score}]`. Rate limit 30/min por IP (patrón nuevo en `RateLimitFilter`).
- Fachada pública del módulo `material` para el futuro tutor de IA: `Materials.videoKnowledge(courseId)` → `List<VideoKnowledgeSummary(itemId, title, oneLine, chapters[{title,startSec}])>` y `Materials.searchVideoChunks(courseId, float[] query, int limit)`. **Sin consumidor en este diseño** (seguimiento §13).

**UI**:
- Alumno/docente, en el aula (`item-content.tsx` → rama `VideoPlayer` con `VIDEO_SERVICE`): debajo del reproductor, `LazyVideoKnowledgePanel` con pestañas **Resumen** (`oneLine` destacado + `paragraph`; «Ver más» → `detailed`), **Capítulos** (lista `title · mm:ss`, clic → `control.seek(startSec, true)`; el capítulo actual se resalta con `currentTime`), **Conceptos** (`term` → `definition`, clic → `seek(firstSeenSec)`), **Preguntas** (`questions[]`, clic → `seek(sec)`), **Transcripción** (segmentos con `mm:ss`, clic → `seek(start)`; búsqueda local por texto). Si no hay conocimiento: no se muestra nada (sin «cargando» eterno; la consulta es `enabled: status === 'READY'`, `retry: false`, `gcTime: 5 min`). Para el docente, botón «Descargar Markdown».
- Caja **«Buscar en los vídeos»** en la página de contenido del curso (junto a la búsqueda existente del foro si la hay; si no, en la cabecera de la lista de secciones): resultados con título del ítem, `kind`, `mm:ss` y `snippet`; clic → navega al ítem con `?t=<startSec>` y el reproductor arranca ahí (`start` del embed; para S3 nativo, `initialTime`). «No disponible todavía» ante `503`.
- Insignia «Transcrito» en `item-meta.tsx` cuando el ítem tiene conocimiento (`ItemView.video.hasKnowledge`, booleano nuevo en `VideoInfo`).

## 4. Modelo de datos — `V37__video_service.sql`

Aditiva salvo la sustitución de `tenant_quota.bunny_enabled`. Un backend anterior **no puede leer** filas con `provider='VIDEO_SERVICE'` (enum): la reversión es restaurar el volcado (igual que V13).

```sql
-- 1. Proveedor
ALTER TABLE media_video DROP CONSTRAINT media_video_provider_check;
ALTER TABLE media_video ADD CONSTRAINT media_video_provider_check CHECK (provider IN ('BUNNY','YOUTUBE','S3','VIDEO_SERVICE'));
CREATE UNIQUE INDEX media_video_video_service_uq ON media_video(external_id) WHERE provider = 'VIDEO_SERVICE';
CREATE INDEX media_video_video_service_pending_idx ON media_video(created_at) WHERE provider = 'VIDEO_SERVICE' AND status IN ('CREATED','UPLOADING','PROCESSING');
-- media_video_asset_ck ((provider='S3') = (asset_id IS NOT NULL)) ya obliga asset_id NULL para VIDEO_SERVICE: correcto.

-- 2. Subida y análisis en la fila del vídeo
ALTER TABLE media_video
  ADD COLUMN upload_expires_at timestamptz,
  ADD COLUMN analysis_status   text NOT NULL DEFAULT 'none' CHECK (analysis_status IN ('none','queued','running','ready','failed')),
  ADD COLUMN analysis_arev     integer CHECK (analysis_arev IS NULL OR analysis_arev >= 1),
  ADD COLUMN analysis_error    text CHECK (analysis_error IS NULL OR length(analysis_error) <= 64),
  ADD COLUMN analysis_ingest_failures integer NOT NULL DEFAULT 0 CHECK (analysis_ingest_failures >= 0);
CREATE INDEX media_video_analysis_pending_idx ON media_video(updated_at) WHERE provider = 'VIDEO_SERVICE' AND analysis_status IN ('queued','running','ready');

-- 3. Búsqueda del tenant para el webhook (SECURITY DEFINER; la política definer_lookup de V12 ya cubre media_video)
CREATE OR REPLACE FUNCTION media_video_tenant_by_provider(p_provider text, p_external_id text) RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
  SELECT tenant_id FROM public.media_video WHERE provider = p_provider AND external_id = p_external_id LIMIT 1
$$;
-- Sin GRANT ni REVOKE, exactamente como media_video_tenant(text) en V12: el rol de runtime recibe EXECUTE por las default privileges.

-- 4. Destino por institución
ALTER TABLE tenant_quota ADD COLUMN video_provider text CHECK (video_provider IN ('S3','BUNNY','VIDEO_SERVICE'));
UPDATE tenant_quota SET video_provider = 'BUNNY' WHERE bunny_enabled;
ALTER TABLE tenant_quota DROP COLUMN bunny_enabled;

-- 5. Cola de borrados remotos: proveedor
ALTER TABLE media_remote_deletion ADD COLUMN provider text NOT NULL DEFAULT 'BUNNY' CHECK (provider IN ('BUNNY','VIDEO_SERVICE'));
-- Para VIDEO_SERVICE, library_id = project_id (prj_…): la UNIQUE(library_id, external_id) existente sigue valiendo.

-- 6. Conocimiento del vídeo (RLS forzada, como V22)
CREATE TABLE media_video_knowledge (
  video_id        uuid PRIMARY KEY REFERENCES media_video(id) ON DELETE CASCADE,
  tenant_id       uuid NOT NULL,
  analysis_id     text NOT NULL,
  arev            integer NOT NULL CHECK (arev >= 1),
  language        text,
  output_language text NOT NULL,
  duration_sec    numeric(10,3) NOT NULL CHECK (duration_sec > 0),
  summary         jsonb NOT NULL,
  chapters        jsonb NOT NULL,
  concepts        jsonb NOT NULL,
  highlights      jsonb NOT NULL,
  questions       jsonb NOT NULL,
  transcript      jsonb NOT NULL,
  markdown        text,
  inputs          jsonb,
  received_at     timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE media_video_chunk (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL,
  video_id   uuid NOT NULL REFERENCES media_video(id) ON DELETE CASCADE,
  arev       integer NOT NULL CHECK (arev >= 1),
  chunk_id   text NOT NULL,
  kind       text NOT NULL CHECK (kind IN ('transcript','visual','chapter','summary','concept')),
  chapter    integer,
  start_sec  numeric(10,3) NOT NULL,
  end_sec    numeric(10,3) NOT NULL,
  text       text NOT NULL,
  lang       text,
  text_hash  bytea NOT NULL,
  CONSTRAINT media_video_chunk_range_ck CHECK (start_sec < end_sec),
  CONSTRAINT media_video_chunk_uq UNIQUE (video_id, chunk_id)
);
CREATE INDEX media_video_chunk_video_idx ON media_video_chunk(video_id, start_sec);
CREATE TABLE media_video_chunk_embedding (
  chunk_id    uuid PRIMARY KEY REFERENCES media_video_chunk(id) ON DELETE CASCADE,
  tenant_id   uuid NOT NULL,
  video_id    uuid NOT NULL REFERENCES media_video(id) ON DELETE CASCADE,
  model_id    text NOT NULL,
  dimensions  integer NOT NULL CHECK (dimensions > 0),
  vector      real[] NOT NULL,
  norm        real NOT NULL CHECK (norm > 0),
  text_hash   bytea NOT NULL,
  embedded_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT media_video_chunk_embedding_dims_ck CHECK (cardinality(vector) = dimensions)
);
CREATE INDEX media_video_chunk_embedding_video_idx ON media_video_chunk_embedding(video_id, model_id);
-- RLS en las tres tablas, idéntica a forum_post_embedding (V22):
--   ALTER TABLE t ENABLE ROW LEVEL SECURITY; ALTER TABLE t FORCE ROW LEVEL SECURITY;
--   CREATE POLICY tenant_isolation ON t USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
```

`MediaVideo` (entidad): campos nuevos `uploadExpiresAt`, `analysisStatus`, `analysisArev`, `analysisError`, `analysisIngestFailures`; fábrica `videoService(id, externalId, title, declaredBytes, createdBy, uploadExpiresAt)` (estado `CREATED`); `applyRemoteVideoService(VideoServiceVideoView view)` con la tabla de §3.4 (devuelve si cambió algo; `READY` terminal; `markFailed` no degrada `READY`). `MediaBackupContributor`: para `VIDEO_SERVICE` el validador admite `external_id ~ '^vid_[0-9A-HJKMNP-TV-Z]{26}$'`. Las tres tablas nuevas se añaden al respaldo con validador de `tenant_id`.

`TenantQuota`: `bunnyEnabled` → `@Enumerated(STRING) @Column(name="video_provider") MediaProvider videoProvider` (nullable; `YOUTUBE` no es un valor válido: validar en el controlador).

## 5. Backend: componentes

Paquete nuevo `cloud.aulasvirtuales.lms.media.internal.videoservice` (todo package-private salvo lo que `material` necesita a través de `Videos`):

| Clase | Papel |
|---|---|
| `VideoServiceProperties` (`@ConfigurationProperties("app.media.videoservice")`) | `webhookBaseUrl` (def. `https://api.${APP_BASE_DOMAIN}`), `connectTimeout` 5 s, `requestTimeout` 10 s, `playbackTtl` PT2H (≤ PT24H, si no, falla el arranque), `pollDelay` PT2M, `originsSyncDelay` PT10M, `knowledge.maxKnowledgeBytes` 8 MB, `knowledge.maxChunksBytes` 32 MB, `knowledge.maxMarkdownBytes` 1 MB, `knowledge.downloadTimeout` 60 s, `index.enabled` true, `index.batchSize` 64, `index.maxPerTick` 256. `webhookUrl()` = base + `/api/webhooks/video-service`. |
| `VideoServiceConfig` (record) | Valores de §3.1 recortados; `isConfigured()`, `canVerifyWebhooks()`, `analysisRequested()`, `deliveryOrigin()`, `withProposed(...)`, `toString()` enmascarado. |
| `VideoServiceConfigProvider` (`@Component`) | `current()` desde `settings.snapshot()` (en `DataAccessException` devuelve vacío y loguea solo la clase), `require()` → `MEDIA_NOT_CONFIGURED`. |
| `VideoServiceHttpClient` (`@Component`) | Copia de `BunnyHttpClient`: `HttpClient` sin redirecciones, plazo total con `nanoTime`, cuerpo ≤ 256 KB, `reader` de hilos virtuales, mensajes fijos sin clave ni cuerpo; `Authorization: Bearer <api_key>`, `Accept: application/json`, `Content-Type: application/json` en POST/PUT. Métodos: `createUpload(cfg, CreateUploadRequest)`, `getVideo(cfg, id)` (`404` → `Optional.empty()`), `completeUpload(cfg, id, Double durationSec)`, `renewUpload(cfg, id)`, `deleteVideo(cfg, id)` (`404` OK), `getAllowedOrigins(cfg)`, `putAllowedOrigins(cfg, List<String>)`, `listStorageProfiles(cfg)`, `getAnalysis(cfg, id, int arev)`. Las respuestas de error se envuelven en `VideoServiceException(int status, String code, String message)` con `code` = `error.code` del cuerpo (o `""`). |
| `VideoServiceSignatures` (estática) | `playbackToken(secret, videoId, exp)` (§2.6) y `verifyWebhook(...)` (= `VerifyWebhook.verify`, verbatim). |
| `VideoServiceConnectionTester` | «Probar conexión» (§3.1). |
| `VideoServiceOriginsSync` | §3.8. |
| `VideoServiceWebhookController` (`…media.internal.web`) | §3.4. |
| `PlatformVideoServiceController` (`/api/platform/settings/video-service`, `GET`, `PUT`, `POST /test`, `POST /sync-origins`) + `VideoServiceSettingsDtos` | §3.1. `PLATFORM_ADMIN` + `app.platform.admin-api-enabled`. |
| `VideoKnowledgeIngest`, `VideoKnowledgeStore`, `VideoChunkStore`, `VideoKnowledgeJobs`, `VideoChunkIndexJobs` | §3.9. |
| `VideoServiceStatus` (enum) | `fromApi(String)` → `VideoStatus` según §3.4; desconocido → sin cambio. |

Cambios en código existente:
- `SettingKeys`: constantes `VIDEO_SERVICE_*` y `List<String> VIDEO_SERVICE`. `SettingRegistry.DEFINITIONS`: las nueve entradas de §3.1.
- `MediaProvider`: `VIDEO_SERVICE`. `Videos` (interfaz pública): `boolean videoServiceConfigured()`, `RemoteUpload createRemoteUpload(UUID videoId, UUID tenantId, String title, String filename, long sizeBytes, String contentType, Integer durationSeconds)`, `VideoView registerVideoService(UUID videoId, RemoteUpload r, String title, long declaredBytes, UUID createdBy)`, `void discardRemoteUpload(RemoteUpload r)`, `UploadGrant renewVideoServiceUpload(UUID videoId)`, `VideoView completeVideoServiceUpload(UUID videoId, Integer durationSeconds)`, `PlaybackUrl playbackUrl(UUID)` ahora devuelve `PlaybackUrl(String embedUrl, String protocol, String base, String playerOrigin, Instant expiresAt)` (Bunny y YouTube rellenan `protocol` y dejan `base`/`playerOrigin` nulos). Records nuevos en `media`: `RemoteUpload(String externalId, UploadGrant grant, Instant reservationExpiresAt)`, `UploadGrant(String url, Map<String,String> headers, Instant expiresAt)`.
- `MediaService`: despacho por proveedor en `delete`, `refreshFromProvider`, `staleUploads/confirmAbandoned/lockAbandoned/deleteAbandoned`, `playbackUrl`; `onVideoServiceWebhook(String videoId, String event, Integer arev)`.
- `MediaVideoRepository.videoBytesInUse` (§3.3.5), `MediaJobs.pollPending/processDeletions` (§3.4, §3.6), `RemoteDeletions.enqueue(provider, libraryId, externalId)`, `MediaScheduler` (puertas y dos `@Scheduled` nuevos).
- `QuotaService`, `TenantQuota`, `PlatformQuotaController`, `QuotaDtos` (§3.2): `VideoProviderUpdate(MediaProvider videoProvider /* nullable */)`, `VideoProviderDto(UUID tenantId, MediaProvider videoProvider /* override o null */, MediaProvider effectiveProvider, boolean bunnyConfigured, boolean videoServiceConfigured, long s3MaxVideoBytes, long videoServiceMaxVideoBytes)`.
- `MaterialService` (§3.3, §3.5), `MaterialController` (`durationSeconds` en `CreateVideoUpload`; endpoints de §3.9), `MaterialViews` (`VideoUploadTicket.videoService(itemId, UploadGrant)`, `PlaybackView` con tres campos nuevos, `VideoInfo.hasKnowledge`), `VideoSpaces.byItem` (§3.5).
- `ErrorCode`: `VIDEO_UPLOAD_NOT_VISIBLE(409, "error.video.upload-not-visible")`, `VIDEO_UPLOAD_EXPIRED(410, "error.video.upload-expired")`, `VIDEO_UPLOAD_NOT_PENDING(409, "error.video.upload-not-pending")`, `VIDEO_SEARCH_NOT_READY(503, "error.video.search-not-ready")` (+ `messages*.properties`).
- `SecurityConfig` (37, 66), `RateLimitFilter` (webhook 300/min; `video-service/test` y `sync-origins` 10/min; búsqueda 30/min).
- `AbstractIntegrationTest`: no necesita propiedad nueva (la URL del gateway viene de los ajustes); el fake se configura por `VideoServiceTestSettings.configure(settings, rootId, FakeVideoService.get().baseUrl())`.
- `application.yml`: bloque `app.media.videoservice` con las propiedades y sus variables (`MEDIA_VIDEOSERVICE_WEBHOOK_BASE_URL`, `MEDIA_VIDEOSERVICE_PLAYBACK_TTL`, `MEDIA_VIDEOSERVICE_POLL_DELAY`, `MEDIA_VIDEOSERVICE_ORIGINS_SYNC_DELAY`, `MEDIA_VIDEOSERVICE_INDEX_ENABLED`).

## 6. Frontend: componentes

- `lib/api/types.ts`: `MediaProvider` + `'VIDEO_SERVICE'`; `VideoServiceVideoUploadTicket {provider:'VIDEO_SERVICE'; itemId; videoId; uploadUrl; headers; expiresAt}` en la unión `VideoUploadResponse`; `PlaybackDto` + `protocol?: 'bunny'|'youtube'|'video-service'`, `base?`, `playerOrigin?`; `VideoProviderDto` nuevo; `MaterialQuotaDto.videoProvider` + `'VIDEO_SERVICE'`; `MaterialVideoInfo.hasKnowledge`; `VideoServiceSettings`, `VideoServiceTestResult`, `OriginsSyncResult`; `VideoKnowledgeDto`, `VideoSearchHit`.
- Consola: `app/platform/console/settings/video-service/{page,lazy-video-service-form,video-service-form}.tsx`; nav `platform-shell.tsx:50` (`{ href: '/console/settings/video-service', label: t('videoService'), icon: Clapperboard }`); i18n `platformVideoService` (es/en) y la etiqueta `videoService` junto a `bunny`.
- Ficha de institución: `tenant-video-card.tsx` → `Select` (§3.2); i18n `platformVideo` (`destinationVIDEO_SERVICE`, `optionDefault`, `optionS3`, `optionBUNNY`, `optionVIDEO_SERVICE`, `notConfiguredVideoService`).
- Subida: `upload-task.ts` (`#startPut` común a S3 y `VIDEO_SERVICE`; renovación previa; reintento de `complete` ante `VIDEO_UPLOAD_NOT_VISIBLE`; `processing` + `#poll`), `add-file-dialog.tsx` (rama `VIDEO_SERVICE`: `accept="video/*"`, sin preparación MP4, `readDuration(file)` mejor esfuerzo), `hooks.ts` `hasPendingVideos` (BUNNY **o** VIDEO_SERVICE en CREATED/UPLOADING/PROCESSING), `item-row.tsx` (`interrupted` también para `VIDEO_SERVICE` + `CREATED` sin tarea), `video-status.tsx` (textos de estado ya existen por `VideoStatus`).
- Reproducción: `video-player.tsx` (la condición `ready = status === 'READY'` pasa a `status === 'READY' || (provider === 'VIDEO_SERVICE' && status === 'PROCESSING')`, con el aviso «procesando» visible **encima** del reproductor mientras `PROCESSING`; rama `video-service`, `start`, renovación por `setSource`, comentarios con `IframeVideoControl` solo en `READY`), `iframe-protocols.ts` + `use-iframe-progress.ts` (protocolo `video-service`, `onTokenExpired`, sin suscripción), `lib/material/iframe-video-control.ts` (nuevo), `components/ui/video-frame.tsx` (prop `allow`, por defecto `"fullscreen; autoplay"`).
- Conocimiento: `lazy-video-knowledge-panel.tsx` + `video-knowledge-panel.tsx` (pestañas §3.9), `video-search.tsx` (caja de búsqueda), lectura de `?t=` en la página del ítem → `initialTime`/`start`.
- CSP/env: `lib/env.ts` `VIDEO_SERVICE_ORIGINS` (zod string, vacío por defecto); `lib/security/csp.ts`: `CspOrigins` gana `frameOnlyOrigins?: string[]`, que `buildCsp` añade **solo** a `frame-src` (hoy `media-src` se construye a partir de `frameOrigins`, así que pasar ahí el origen de entrega lo metería también en `media-src`); `proxy.ts` pasa `VIDEO_SERVICE_ORIGINS` a `connectOrigins` (PUT al bucket y, por si acaso, la entrega) y a `frameOnlyOrigins`; `wrangler.jsonc`/`wrangler.admin.jsonc` (`vars.VIDEO_SERVICE_ORIGINS`), `infra/docker-compose.prod.yml` (frontend env), `infra/.env.example`.
- Presupuesto de bundle (250 KB gzip por ruta, gate en `pnpm build`): el panel de conocimiento y el formulario de consola van con `next/dynamic` como todo lo demás.

## 7. Seguridad

1. **Secretos**: la clave API, el secreto de reproducción y el de webhooks solo viven en `platform_setting` cifrados; nunca en `.env`, en el repositorio, en logs ni en respuestas (el `GET` de ajustes devuelve `last4`). El frontend nunca recibe la clave: toda llamada al gateway sale del backend.
2. **URLs prefirmadas** (subida y artefactos): no se persisten ni se loguean; el ticket de subida llega al navegador por respuesta `no-store` y `JSON.stringify(task)` lo oculta (test existente a extender).
3. **Webhook**: HMAC sobre bytes crudos, ventana ±300 s, comparación en tiempo constante, `401` vacío sin oráculo, cuerpo ≤ 64 KB, siempre `200` después (sin reintentos inútiles), la API es la verdad (nunca se aplica el `status` del cuerpo).
4. **Tokens de reproducción**: firmados localmente, `exp` ≤ 24 h, un token por sesión de reproducción (`gcTime: 0` ya en `usePlayback`), renovación sin recargar. El `project_id` no es secreto (va en la URL).
5. **postMessage**: el oyente filtra origen de entrega y `source === 'vp-player'`; los comandos se envían con `targetOrigin = playerOrigin`, nunca `'*'`.
6. **RLS**: tablas nuevas con `FORCE ROW LEVEL SECURITY`; el webhook resuelve el tenant con la función `SECURITY DEFINER` y corre en `TenantContext.runAs`; los trabajos recorren `activeTenantIds()` con `runAs`.
7. **CSP**: solo los orígenes de `VIDEO_SERVICE_ORIGINS` en `frame-src`/`connect-src`; el bucket **solo** en `connect-src`.
8. **Contenido del análisis**: texto generado por un modelo; se renderiza como texto plano (nunca HTML) en el panel; el Markdown se descarga, no se renderiza.
9. **Privacidad**: el audio y los fotogramas del vídeo viajan al servicio y de ahí a Workers AI y Anthropic (vía AI Gateway) **solo** si `media.videoservice.analysis = on`; el texto de los *chunks* viaja al proveedor de embeddings de AV. Debe constar en la ayuda de la pantalla de ajustes y en `docs/deploy.md`.
10. **SSRF**: las URLs del gateway y la entrega las fija el superadministrador con validador `apiBaseUrl` (https); las URLs de artefactos vienen del gateway autenticado y se descargan sin credenciales con cliente sin redirecciones y topes de tamaño.

## 8. Pruebas que debe dejar la implementación

Backend (`./mvnw test`, Testcontainers Postgres 17 con RLS real):
- `support/FakeVideoService` (calcado de `FakeBunny`): servidor HTTP en `127.0.0.1:0`, rutas `POST /v1/videos`, `GET|DELETE /v1/videos/{id}`, `POST /v1/videos/{id}/upload/{complete|renew}`, `GET|PUT /v1/allowed-origins`, `GET /v1/storage-profiles`, `GET /v1/videos/{id}/analysis`, y `GET /artifacts/{id}/{knowledge.json|chunks.jsonl|knowledge.md}` (URLs «prefirmadas» del fake); valida `Authorization: Bearer <API_KEY>`; helpers `reset()`, `video(id)`, `setStatus(id, status, durationSec, bytes)`, `setAnalysis(id, status, arev)`, `setKnowledge(id, arev, knowledgeJson, chunksJsonl, markdown)`, `failWith(method, path, status, code)`, `count(method, path)`, `webhookBody(id, event)`, `sign(secret, ts, body)`. Constantes `API_KEY`, `PROJECT_ID`, `PLAYBACK_SECRET`, `WEBHOOK_SECRET`.
- `support/VideoServiceTestSettings.configure/clear`.
- Unitarias: `VideoServiceSignaturesTest` (vectores de `playback-vector.json` y los 55 de `webhook-vector.json`), `VideoServiceConfigProviderTest`, `VideoServiceHttpClientTest` (plazo total, cuerpo > 256 KB, `error.code`, sin claves en mensajes), `VideoServiceStatusTest`, `MediaVideoTest.applyRemoteVideoService` (READY terminal, `deleted` → FAILED, analysis), `PlatformVideoServiceControllerTest` (enmascarado, `project-in-use`, test, sync).
- Flujo (`material/internal`): `VideoServiceUploadFlowTest` (ticket con `provider=VIDEO_SERVICE` y `no-store`; `externalId` = id del vídeo; `collection` = tenant; cuota en ticket y en `complete`; `409 UPLOAD_NOT_FOUND` → `VIDEO_UPLOAD_NOT_VISIBLE` sin cambios; `422 UPLOAD_SIZE_MISMATCH` → FAILED; `410` en renew → FAILED + 410; fallo del servicio al crear no deja ítem; fallo de la tx tras crear llama a `DELETE ?deleteFiles=true`; `analysis` omitido tras `403 ANALYSIS_NOT_ENABLED`; `durationSeconds` viaja a `durationSec`; solo editores; cruce de tenants 404; concurrencia con `ExecutorService` como `VideoUploadFlowTest`), `VideoServiceWebhookFlowTest` (`@RecordApplicationEvents`: 401 por cabecera ausente/firma/ventana/cuerpo > 64 KB; `200` para vídeo desconocido sin llamar al fake; `ready` publica `VideoStatusChanged` una vez y nunca retrocede; `upload_failed` → FAILED con código; `analysis_ready` deja `analysis_status/arev`; aislamiento de tenant; sin relectura dentro de 10 s), `VideoServicePlaybackFlowTest` (token válido según `playback-vector`, `exp` = now+TTL, `PROCESSING` reproduce, `CREATED` 409, `base`/`playerOrigin`, `hasKnowledge`), `VideoServiceDeletionFlowTest` (cola con `provider`, `DELETE ?deleteFiles=true`, 404 = hecho, reintento de cortesía), `VideoServiceProviderSelectionTest` (tabla de §3.2 completa, `PUT video-provider` con `null`, V37 *backfill*), `VideoServiceOriginsSyncTest` (lista calculada, comodín primero, no-op si igual, tope 50 y auditoría), `VideoKnowledgeIngestTest` (ingesta completa, topes de tamaño, líneas inválidas, `arev` nuevo sustituye y conserva embeddings con mismo hash, 10 fallos → `INGEST_FAILED`), `VideoChunkIndexJobsTest` y `VideoSearchFlowTest` (ranking con `forum_dot`, solo ítems visibles, `503` sin embeddings, rate limit), `MediaVideoTenantLookupRlsTest` extendido a la función nueva, `MediaVideoRepositoryTest.videoBytesInUse` con `VIDEO_SERVICE`.

Frontend (`pnpm test`, `pnpm typecheck`, `pnpm lint`, `pnpm build`):
- `upload-task-video-service.test.ts` (secuencia `queued → uploading → processing → done`, renovación previa, reintentos de `complete`, PUT con cabeceras exactas, `JSON.stringify` sin URL firmada, cancel/retry), `iframe-protocols.test.ts` (protocolo `video-service`, origen incorrecto ignorado, `tokenexpired`), `iframe-video-control.test.ts`, `video-player.test.tsx` (rama `video-service`, `start`, `setSource` tras renovar, panel de comentarios), `video-service-form.test.tsx`, `tenant-video-card.test.tsx`, `video-knowledge-panel.test.tsx`, `video-search.test.tsx`, `csp.test.ts` (`VIDEO_SERVICE_ORIGINS` en `frame-src`/`connect-src` y no en `media-src`).
- e2e Playwright `material-video-service.spec.ts` con `e2e/support/fake-video-service-api.ts` (como `fake-bunny-api.ts`; el PUT al «bucket» se intercepta con `page.route`; el embed se simula con una página estática que emite `vp-player` `timeupdate`), incluyendo `expectAccessible` (axe).

## 9. Compatibilidad y migración

- Vídeos existentes (S3, Bunny, YouTube) no cambian. Las instituciones con `bunny_enabled=true` pasan a `video_provider='BUNNY'` (misma conducta).
- Orden de despliegue (§10.2): backend primero (V37 + código), **inmediatamente** los dos Workers (un frontend antiguo no entiende `provider:"VIDEO_SERVICE"` en tickets ni `protocol` en playback, y necesita `VIDEO_SERVICE_ORIGINS` en la CSP), después configurar el servicio en la consola. Hasta que el servicio esté configurado, todo sigue yendo a S3 (o Bunny), así que el despliegue es seguro.
- Reversión: no hay migración inversa (restaurar el volcado previo), como V13.

## 10. Despliegue (contenido para `docs/deploy.md` §33 «Proveedor de vídeo propio (V37)»)

### 10.1 Pasos manuales en el panel del servicio de vídeo (los hace el operador del servicio)

1. Proyecto: crear (o reutilizar) el proyecto de AulasVirtuales en el panel del servicio (`https://video-api.kiwikoders.com`). Anotar su `prj_…`.
2. Perfil de almacenamiento: el **mismo bucket R2 que ya usa AulasVirtuales** (endpoint, región `auto`, bucket, credenciales de escritura y, recomendado, credenciales de solo lectura), `rootPrefix` p. ej. `video/`; marcarlo como perfil por defecto del proyecto (`defaultOutputProfileId`) **o** anotar su nombre para `media.videoservice.profile`. Pulsar «Probar» en el panel (comprueba conexión y CORS del bucket).
3. **CORS del bucket**: nada que hacer a mano. Lo escribe AV (`BucketCorsPreparer`, «Preparar bucket» en `/console/settings/storage`, y la sincronización de orígenes de §3.8 con los dominios propios). Comprobar tras el despliegue que «Probar» del perfil en el panel del servicio informa CORS correcto para `https://*.aulasvirtuales.cloud`.
4. Clave API: crear una clave con etiqueta `aulasvirtuales-prod`; **se muestra una sola vez**.
5. Secreto de reproducción: «Rotar secreto de reproducción» → copiar los 64 hex (una sola vez).
6. Webhook: fijar la URL `https://api.aulasvirtuales.cloud/api/webhooks/video-service` y «Rotar secreto de webhook» → copiar (una sola vez). Las retransmisiones pendientes con el secreto antiguo dejan de valer en el acto.
7. Análisis: dejar `analysisEnabled=true` y `analysisEnabledDefault=false` en el proyecto (AV pide el análisis vídeo a vídeo); fijar `analysisLanguage`/`analysisOutputLanguage` = `es` si procede; fijar `analysisMinutesLimit` y `monthlyBudgetUsd` según presupuesto (≈ 0,19 USD/h).
8. Orígenes: no hace falta tocarlos a mano; AV los sincroniza (§3.8). Comprobar en el panel que aparecen `https://*.aulasvirtuales.cloud` y los dominios propios tras el primer `sync`.

### 10.2 Despliegue de AulasVirtuales

1. Volcado previo: `pre-v37-<fecha>.dump` en `/root/backups/` del CT 103.
2. Probar V37 sobre una copia (consultas de comprobación: `media_video_provider_check` nuevo, función `media_video_tenant_by_provider`, columna `tenant_quota.video_provider` con el *backfill* (`SELECT count(*) FROM tenant_quota WHERE video_provider='BUNNY'` = número anterior de `bunny_enabled=true`), RLS forzada en las tres tablas nuevas).
3. Variables nuevas (backend, todas opcionales): `MEDIA_VIDEOSERVICE_WEBHOOK_BASE_URL` (def. `https://api.<APP_BASE_DOMAIN>`), `MEDIA_VIDEOSERVICE_PLAYBACK_TTL` (`PT2H`), `MEDIA_VIDEOSERVICE_POLL_DELAY` (`PT2M`), `MEDIA_VIDEOSERVICE_ORIGINS_SYNC_DELAY` (`PT10M`), `MEDIA_VIDEOSERVICE_INDEX_ENABLED` (`true`). Frontend (los dos Workers, `vars` en `wrangler.jsonc` y `wrangler.admin.jsonc`, y `infra/docker-compose.prod.yml`): `VIDEO_SERVICE_ORIGINS="https://video.kiwikoders.com https://<endpoint del bucket R2>"` (el endpoint S3 de la cuenta, `https://<account>.r2.cloudflarestorage.com`, o el dominio público del bucket si el perfil lo usa).
4. Reconstruir `app` ×2 y `platform-app` (Flyway aplica V37); `pnpm build` y redesplegar los dos Workers (`pnpm cf:build && pnpm cf:deploy:public && pnpm cf:deploy:admin`, con `CLOUDFLARE_ACCOUNT_ID` exportado).
5. Consola `/console/settings/video-service`: pegar URLs, `prj_…`, clave, secretos, perfil; «Probar conexión» (debe pasar `auth`, `profile`, `delivery`); «Sincronizar orígenes ahora» (tarjeta en verde); comprobar la auditoría.
6. Humo: subir un vídeo corto en una institución de prueba → fila de subida → `PROCESSING` → reproducir el original en el embed → `READY` (webhook o sondeo ≤ 2 min) → HLS; comprobar progreso del curso (`timeupdate`), un comentario anclado, y (si el análisis está `on`) el panel de conocimiento a los pocos minutos y «Buscar en los vídeos» tras el primer tick de embeddings. Borrar el ítem y comprobar en el panel del servicio que el vídeo pasa a `deleted`.
7. Vigilar: `media_remote_deletion` con `provider='VIDEO_SERVICE'` y `attempts > 3`; logs `videoservice` (solo clases y códigos, nunca claves); coste del análisis en el panel del servicio.

### 10.3 Reversión

Restaurar el volcado y desplegar el backend anterior; vaciar los ajustes `media.videoservice.*` deja el destino en S3 sin revertir nada (los vídeos ya en el servicio quedan en `PROCESSING/READY` y siguen reproduciéndose mientras haya ajustes; sin ajustes, `MEDIA_NOT_CONFIGURED` al reproducir).

## 11. Decisiones tomadas en este diseño (revisables)

1. **Nombre** `VIDEO_SERVICE` (enum y tipos), prefijo de ajustes `media.videoservice.*`, ruta de consola `/console/settings/video-service`, etiqueta «Vídeo (servicio propio)». Sin marca en el código para poder renombrar el producto después.
2. **Predeterminado**: con el servicio configurado, toda institución sin `video_provider` va al servicio (petición del usuario). `bunny_enabled` desaparece en V37 (un solo origen de verdad).
3. **Análisis por defecto `on`** cuando la clave `media.videoservice.analysis` no existe, porque la transcripción es parte del objetivo; el coste se muestra en la pantalla de ajustes y se puede apagar. El interruptor `analysisEnabledDefault` del proyecto queda en `false` para que mande AV.
4. **Token de reproducción de 2 h** firmado localmente, con renovación por `setSource` (sin recargar el iframe). `progress=5` para que `currentTime` del control sea útil para comentarios y capítulos.
5. **La API es la verdad**: los webhooks solo disparan `GET /v1/videos/:id`; el cuerpo nunca se aplica. Sondeo de respaldo cada 2 min como Bunny.
6. **Conocimiento copiado a AV** (no consultado en vivo): tablas propias con RLS y embeddings `real[]` con `forum_dot` (sin pgvector, ADR 0048). Los artefactos se descargan una vez por `arev`.
7. **CORS del bucket**: la gestiona AV con `BucketCorsPreparer` (regla única `PUT/GET/HEAD`, `*` cabeceras, comodín del dominio base + dominios propios verificados; caída a `*` si el proveedor rechaza patrones). Sin pasos manuales ni regla aparte para el servicio: `PutBucketCors` sustituye la configuración entera y dos gestores se pisarían.
8. **Sin miniaturas** para `VIDEO_SERVICE` (`thumbnail_url` nulo): el póster requiere token. Seguimiento.
9. **Tope de orígenes 50**: se envían los 50 primeros y se avisa; subir el límite es un cambio en el servicio (seguimiento allí).
10. **`retainOriginal: true`** (reprocesos posibles y reproducción del original mientras procesa). La cuota cuenta original + HLS.
11. **Tope por vídeo**: el máximo efectivo de siempre (1 GiB por defecto) acotado a 5 GB; el exceso de cuota al pasar a `READY` se acepta (§3.7).
12. **Ingesta fallida**: contador persistente `analysis_ingest_failures` en `media_video`; a los 10 fallos del mismo `arev`, `INGEST_FAILED` prevalece sobre la relectura hasta que el servicio publique otro `arev`.
13. **Contrato copiado al repositorio** (`docs/integration/video-service/`, commit `eb72845` del servicio) para que la implementación no dependa de otro repositorio.

## 12. Lo que necesita al usuario (no lo puede hacer el agente implementador)

- Ejecutar §10.1 en el panel del servicio (proyecto, perfil, clave, secretos, webhook, presupuesto de análisis) y pegar los valores en la consola de AV (§10.2.5). Los secretos **nunca** pasan por el repositorio ni por el chat.
- Aprobar el coste del análisis (≈ 0,19 USD por hora de vídeo) o dejar `media.videoservice.analysis = off`.
- Aprobar la ventana de despliegue (V37 sin reversión automática).

## 13. Seguimientos (fuera de este diseño)

- Subir el tope de `allowedOrigins` del servicio (50) o admitir `PUT` incremental (cambio en `VideoProcessor`).
- Póster firmado en la lista de ítems (`poster.jpg` con token corto, o un endpoint de AV que lo sirva).
- Subtítulos: generar WebVTT desde `transcript.json` y que el embed del servicio los acepte (cambio en el reproductor del servicio) — o reproductor `<vp-player>` en la página de AV con `tracks`.
- Tutor de IA con contexto del vídeo: consumir `Materials.videoKnowledge/searchVideoChunks` desde el módulo `ai`.
- Migración de vídeos S3/Bunny existentes al servicio (`source: {profile, key}` del mismo bucket: el servicio puede transcodificar sin volver a subir).
- Edición del conocimiento por el docente (ocultar capítulos, corregir títulos) y visibilidad por ítem.
- Reanálisis desde la consola de la institución (`POST /v1/videos/:id/analysis {reanalyze:true}`) con control de coste.
- Subida multiparte reanudable cuando el servicio la ofrezca (fase 3 del servicio).
