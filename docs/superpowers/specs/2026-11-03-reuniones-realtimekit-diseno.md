# Reuniones en la plataforma con Cloudflare RealtimeKit, grabadas a R2 — diseño

Fecha: 2026-11-03 · Estado: **aprobado por el usuario el 2026-11-03, pendiente de implementar** · ADR previsto: [[0095-reuniones-realtimekit-grabadas-a-r2]] · Migración prevista: `V39__event_meeting.sql` · Plan: `docs/superpowers/plans/2026-11-03-reuniones-realtimekit.md` (16 tareas; sus «Rulings de diseño» concretan lo que este documento deja abierto).

Base de código: `main` en `1d5ec9c8` (última migración `V38__video_subtitles.sql`). Specs previos que este diseño reutiliza: `2026-10-15-calendario-de-eventos-diseno.md` (eventos), `2026-10-15-calendario-fase-2-recurrencia-diseno.md` (series), `2026-10-08-video-s3-por-defecto-diseno.md` y `2026-10-14-video-s3-entrega-por-el-borde-diseno.md` (vídeo S3 servido por el Worker `media.aulasvirtuales.cloud`), `2026-10-27-proveedor-video-service-diseno.md` (webhook + sondeo, ajustes cifrados).

> Regla para quien implemente: los nombres de campo, endpoints y eventos de RealtimeKit de este documento están tomados de la documentación oficial el 2026-11-03 (§2). Lo que no esté aquí ni en esa documentación no existe. Donde la documentación se contradice, el documento lo dice y manda la **verificación en staging** (§10, tarea 0).

## 1. Problema y objetivo

Hoy un evento del calendario puede ser `ONLINE` con una `location_url` externa (Meet, Zoom…). La clase ocurre fuera de la plataforma y no queda grabación en ella.

**Objetivo:** que el docente pueda marcar un evento como **«Reunión en la plataforma»**; que docente y alumnos entren a esa reunión desde AulasVirtuales (como lo harían en Google Meet); que **toda sesión se grabe sola** y la grabación aterrice **directamente en nuestro R2** como MP4; y que el docente, desde el evento, **decida publicarla** como contenido del curso, donde se reproduce al instante por la ruta de vídeo S3 ya existente (sin transcodificar).

**No objetivos** (seguimientos, §12): cobro por minutos; invitados externos sin cuenta; sala de espera; inicio/parada manual de la grabación; transcripción o resumen de RealtimeKit (sin español); subtítulos y búsqueda sobre la grabación (botón «Subtítulos y búsqueda» que la envíe al servicio de vídeo bajo demanda: seguimiento inmediato); emisión en directo (RTMP/HLS); chat persistente; borrado automático por antigüedad; migrar eventos ONLINE existentes.

**Anti-objetivos** (sería un fracaso aunque funcione): transcodificar la grabación para poder reproducirla; descargar la grabación por el backend para volver a subirla por defecto; dar a RealtimeKit una credencial que pueda escribir sobre los assets de las instituciones; que un alumno pueda ver una grabación que el docente no ha publicado.

## 2. RealtimeKit: lo que AulasVirtuales consume (verificado 2026-11-03)

### 2.1 Autenticación y recursos

- API REST en `https://api.cloudflare.com/client/v4/accounts/{account_id}/realtime/kit/{app_id}/…`, cabeceras `Authorization: Bearer <api_token>` (token de API de Cloudflare con permiso **Realtime Admin**) y `Content-Type: application/json`. Respuestas `{ "success": bool, "data": {…} }`.
- Un **app** por entorno (staging y producción separados; el usuario los crea en el panel de Cloudflare). Los **presets** (rol del participante: permisos y UI) pertenecen al app y se crean en el panel; se referencian por nombre. AulasVirtuales usa dos: uno de anfitrión (docente) y uno de participante (alumno). Sus nombres son ajustes de plataforma (§6).
- Sin SDK Java: el backend llama a la REST con `java.net.http.HttpClient`, igual que `BunnyHttpClient`.

### 2.2 Reunión

`POST …/meetings`. Campos que usamos:

```json
{
  "title": "<título del evento>",
  "record_on_start": true,
  "persist_chat": false,
  "recording_config": {
    "file_name_prefix": "<eventId sin guiones>_",
    "max_seconds": 0,
    "video_config": { "codec": "H264" },
    "audio_config": { "codec": "AAC", "channel": "stereo" },
    "storage_config": {
      "type": "cloudflare",
      "access_key": "<R2 access key id>",
      "secret": "<R2 secret access key>",
      "bucket": "<bucket bandeja>",
      "path": "<tenantId>/<eventId>",
      "account_id": "<Cloudflare account id>"
    }
  }
}
```

- `record_on_start: true`: la grabación empieza cuando entra el primer participante y se detiene sola a los **60 s sin nadie**. Cada tramo en que la sala tiene gente es una **sesión** con **su propia grabación** → un evento puede tener varias grabaciones.
- `max_seconds`: 60–86 400. Fijamos `closesAt − ahora` en segundos (fin de la ventana de entrada, §4.3, medido en el momento de crear la reunión), mínimo 60 y tope 86 400. Si el evento cambia después, §4.2.
- Salida: **MP4 H.264 + AAC, 1280×720**, ≈300 MB/hora. No hay salida HLS a bucket (la «grabación interactiva» produce un `.tar` de segmentos para metadatos ID3; no sirve para reproducir). `video_config.width/height` existen en la referencia; no los fijamos (720p es el valor documentado).
- Nombre del archivo: `<file_name_prefix>roomname_timestamp.mp4` dentro de `path`. **No controlamos el nombre**: el webhook lo devuelve (`output_file_name`).
- `storage_config.type = "cloudflare"` (R2) aparece en la guía «Upload Recording to Your Cloud»; la referencia OpenAPI del endpoint enumera `aws|azure|digitalocean|gcs|sftp` y no `cloudflare`. **Contradicción documentada**: la tarea 0 del plan la verifica en staging. Si `cloudflare` falla, se prueba `type: "aws"` con `host` = endpoint S3 de R2 (`<account_id>.r2.cloudflarestorage.com`) y `region: "auto"`. Si ninguna funciona, se usa `realtimekit_bucket_config` (bucket de RealtimeKit, 7 días) + descarga por el backend (§5.4, ruta de respaldo, que pasa a ser la principal) y se registra en el ADR.
- Las credenciales de `storage_config` son *write-only* en la API (no se devuelven). Se envían **en cada creación de reunión** (no se guardan en el panel de RealtimeKit): así la `path` lleva tenant y evento y no hay configuración manual por entorno.
- `data.id` = `meeting_id` (uuid). `data.status`: `ACTIVE | INACTIVE`.

### 2.3 Participante y token

`POST …/meetings/{meeting_id}/participants`:

```json
{
  "custom_participant_id": "<app_user.id>",
  "preset_name": "<preset anfitrión | participante>",
  "name": "<nombre visible>",
  "picture": "<URL del avatar, opcional>",
  "token": { "expires_on": "<RFC 3339>" }
}
```

Respuesta `data.token` (token de cliente), `data.id`, `data.expires_on`. Sin `token.expires_on` el token dura 100 días: **siempre** lo fijamos al fin de la ventana de entrada (§4.3). Un participante por (reunión, usuario): la API acepta repetir el alta; si devolviera conflicto, el backend reintenta con el endpoint de regenerar token (la referencia lo lista bajo `participants`; quien implemente lo confirma). Siempre se pide un token nuevo por entrada (no se guardan tokens).

### 2.4 Cliente web

Paquetes `@cloudflare/realtimekit-react` y `@cloudflare/realtimekit-react-ui`. Uso:

```tsx
const [meeting, initMeeting] = useRealtimeKitClient();
useEffect(() => { initMeeting({ authToken }); }, [authToken]);
<RealtimeKitProvider value={meeting}>
  <RtkMeeting mode="fill" meeting={meeting} showSetupScreen={true} />
</RealtimeKitProvider>
```

La UI kit son *web components*: solo cliente (`'use client'` + `next/dynamic` con `ssr: false`), fuera del presupuesto de bundle de las páginas normales (ruta propia, §7.3). La documentación no cubre Next.js ni idioma; el componente muestra su UI en inglés salvo que exponga configuración de textos (quien implemente lo comprueba; si no la hay, se acepta, §12).

### 2.5 Webhooks

Se registra **un webhook por app** (`POST …/webhooks` con `name`, `url`, `events`, `enabled`, o en el panel) apuntando a `https://<host del API>/api/webhooks/realtimekit`. Eventos suscritos: `recording.statusUpdate`, `meeting.started`, `meeting.ended`.

- Firma: cabecera **`rtk-signature`**, **RSA-SHA256 en Base64 sobre el cuerpo crudo**, clave pública PEM en `https://api.realtime.cloudflare.com/.well-known/webhooks.json` (`data.publicKey`). Se verifica sobre los bytes recibidos, nunca sobre JSON reserializado. La clave se cachea 1 h; ante una firma inválida se refresca una vez y se reverifica (rotación).
- Reintentos: `2xx` = entregado; `5xx` o error de red → reintento; otros `4xx` no se reintentan. Por eso el webhook responde `200` a todo lo que entiende y `400` solo a firma inválida o cuerpo ilegible; el trabajo pesado va fuera de la petición (§5.3).
- `recording.statusUpdate`: `recording` con `id`, `status` (`RECORDING | UPLOADING | UPLOADED | ERRORED`; la API además `INVOKED`, `PAUSED`), `downloadUrl`, `audioDownloadUrl`, `downloadUrlExpiry`, tiempos de inicio/fin, `fileSize`, `outputFileName`, `meetingId`, duración, `sessionId`; y `meeting` (`id`, `title`, `status`, `sessionId`…). Los nombres exactos del JSON del webhook (camelCase) se toman de la página de webhooks al implementar; el documento no los inventa.
- `meeting.started` / `meeting.ended`: `meeting.id`, `sessionId`; `ended` trae `reason` (`HOST_ENDED_MEETING | ALL_PARTICIPANTS_LEFT`). Solo se usan para el estado «en curso» del evento (§4.4); no son necesarios para la grabación.

### 2.6 Sondeo

`GET …/recordings/{recording_id}` devuelve el mismo estado y `download_url` (7 días). `GET …/sessions` lista sesiones (`associated_id` = reunión, `started_at`, `ended_at`, `status LIVE|ENDED`). Siguiendo [[0085-video-service-webhook-como-disparador-y-sondeo-como-verdad]]: el webhook dispara; un sondeo programado cierra lo que el webhook no cerró.

### 2.7 Precio (para el ADR, no para el código)

Tras la cuota gratis mensual (10 000 min participante, 100 min grabación): 0,002 $/min por participante con vídeo, 0,010 $/min de grabación. Clase de 1 h con 20 alumnos ≈ 3,1 $. Almacenamiento: el de R2 (≈300 MB/h).

## 3. Decisiones de arquitectura

1. **La grabación entra por una «bandeja» (bucket R2 propio, `aulasvirtuales-rtk-inbox`) y el backend la mueve a su sitio con una copia servidor-a-servidor.** RealtimeKit solo recibe una credencial R2 **limitada a ese bucket** (los tokens R2 se limitan por bucket, no por prefijo): nunca puede tocar `aulasvirtualescloud`. Al `UPLOADED`, el backend crea el `asset` canónico (`COURSE_VIDEO`, `PRIVATE`, `READY`) y hace `CopyObject` bandeja → bucket principal con la clave `t/<tenant>/prv/<yyyy>/<assetId>` que el Worker de media ya sabe firmar y servir; luego borra el objeto de la bandeja. Sin descarga, sin transcodificación, sin cambios en el Worker. *Si R2 rechazara `CopyObject` entre buckets* (quien implemente lo prueba en la tarea 0), el backend copia por streaming GET→PUT dentro de la red de Cloudflare: cambia una línea de implementación, no el diseño.
2. **La grabación es un `asset` + una fila `event_recording`; se convierte en `media_video` (proveedor `S3`) solo al publicarla.** Publicar = `videos.registerS3(assetId, …)` + `markS3Ready(size, duration)` + ítem de vídeo en la sección elegida: exactamente la ruta de un vídeo S3 subido por el navegador, por eso reproduce, cuenta progreso y admite comentarios sin código nuevo. **Dueño del objeto:** mientras no está publicada, el evento; al publicarla, el vídeo del curso (`media_video_asset_uq` en V13 ya impone un `media_video` por asset). Consecuencias, todas *mi decisión*:
   - Una grabación se publica **una sola vez** (409 `RECORDING_ALREADY_PUBLISHED` si `published_item_id` sigue vivo). Para ponerla en otra sección, se mueve el ítem como cualquier otro.
   - `event_recording.asset_id … ON DELETE CASCADE`: si el docente borra el vídeo del curso, `MediaService.delete` borra `media_video` y el `asset` como hoy y la fila de la grabación desaparece del evento con él. Borró el vídeo a propósito; no hay segunda copia.
   - Borrar la grabación **desde el evento** solo se permite si no está publicada (409 `RECORDING_PUBLISHED`: «elimínala desde el curso»). Sin publicar: se borra la fila y el asset (`Assets.delete`).
   - Las grabaciones **no publicadas no cuentan en la cuota de vídeo** del tenant (son `asset` sin `media_video`); sí se listan con su tamaño al docente. Al publicar pasa por `quotas.checkVideoUpload(size)`.
   - Spring Modulith: `calendar` no puede usar `material.internal`. `Materials` (API pública de `material`) gana dos operaciones: `publishRecording(sectionId, assetId, title, sizeBytes, durationSeconds, createdBy) → itemId` (hace el `registerS3` + `markS3Ready` + ítem dentro de `material`, con cuota y bloqueo de sección como `createS3VideoUpload`) y `meetingsEnabled(tenantId)` / `setMeetingsEnabled(...)` sobre `tenant_quota` (que es entidad de `material`). `ModularityTest` debe seguir en verde.
3. **Un evento = una reunión de RealtimeKit, creada perezosamente** en la primera entrada (no al crear el evento): una serie con 40 ocurrencias no crea 40 reuniones. Se guarda `event.meeting_id`. Bloqueo de fila al crearla para no duplicar.
4. **La sala solo abre en una ventana de tiempo** alrededor del evento (§4.3): sin ella, `record_on_start` grabaría a cualquier curioso a cualquier hora y pagaríamos minutos.
5. **Quién puede entrar = quién puede ver el evento** (misma regla que el calendario: matriculados del curso y editores; eventos de institución: cualquier usuario de la institución). Anfitrión = quien puede editar el evento (`EventAccess.canEdit`: docente del curso o `event:manage`). Sin invitados externos.
6. **Interruptor por institución** `tenant_quota.meetings_enabled` (defecto `false`), que el superadmin activa desde la consola: hoy es la puerta para no pagar minutos de quien no lo ha pedido; mañana es donde se engancha el cobro. *Mi decisión*, por «luego pensaremos cómo cobrar».
7. **La bandeja de RealtimeKit (`realtimekit_bucket_config`) se deja activada** (7 días en el bucket de RealtimeKit): es la red de seguridad si nuestra bandeja falla (§5.4). No cuesta nada documentado.
8. **Ajustes de plataforma cifrados** como los del servicio de vídeo (`SettingKeys` + `SettingRegistry`, AES-GCM con `SETTINGS_MASTER_KEY`), con página en la consola del superadmin. Nada en variables de entorno salvo lo que ya existe.

## 4. Modelo y flujo de la reunión

### 4.1 Migración `V39__event_meeting.sql`

```sql
ALTER TABLE event
  ADD COLUMN meeting_provider text CHECK (meeting_provider IS NULL OR meeting_provider = 'REALTIMEKIT'),
  ADD COLUMN meeting_id uuid,                      -- id de la reunión en RealtimeKit; NULL hasta la primera entrada
  ADD COLUMN meeting_live_since timestamptz;       -- meeting.started → ahora; meeting.ended → NULL
CREATE UNIQUE INDEX event_meeting_id_uq ON event(meeting_id) WHERE meeting_id IS NOT NULL;
-- location_kind='ONLINE' y location_url = URL de la plataforma siguen cumpliendo event_location_ck.

CREATE TABLE event_recording (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id         uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  event_id          uuid NOT NULL REFERENCES event(id) ON DELETE CASCADE,
  rtk_recording_id  uuid NOT NULL UNIQUE,
  rtk_meeting_id    uuid NOT NULL,                 -- reunión que la produjo (puede ya no ser event.meeting_id, §4.2)
  rtk_session_id    uuid,
  status            text NOT NULL CHECK (status IN ('RECORDING','UPLOADING','IMPORTING','READY','FAILED')),
  error             text CHECK (error IS NULL OR length(error) <= 64),
  asset_id          uuid REFERENCES asset(id) ON DELETE CASCADE,    -- NOT NULL cuando READY (CHECK); borrar el asset borra la fila (§3.2)
  inbox_key         text,                                           -- <path>/<output_file_name> en la bandeja
  size_bytes        bigint CHECK (size_bytes IS NULL OR size_bytes >= 0),
  duration_seconds  integer CHECK (duration_seconds IS NULL OR duration_seconds >= 0),
  started_at        timestamptz,
  stopped_at        timestamptz,
  published_item_id uuid REFERENCES course_item(id) ON DELETE SET NULL,  -- última publicación (informativo)
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT event_recording_ready_ck CHECK (status <> 'READY' OR asset_id IS NOT NULL)
);
CREATE INDEX event_recording_event_idx ON event_recording(tenant_id, event_id, created_at);
CREATE INDEX event_recording_pending_idx ON event_recording(updated_at) WHERE status IN ('RECORDING','UPLOADING','IMPORTING');
CREATE INDEX event_recording_meeting_idx ON event_recording(rtk_meeting_id);
-- RLS forzada con tenant_isolation como `event` (V32).

-- Búsqueda del tenant desde el webhook (sin tenant en sesión), mismo patrón que media_video_tenant_by_provider (V37).
-- Primero la reunión vigente del evento; si no, una reunión anterior que ya dejó grabaciones (§4.2).
CREATE OR REPLACE FUNCTION event_tenant_by_meeting(p_meeting_id uuid) RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
  SELECT tenant_id FROM public.event WHERE meeting_id = p_meeting_id
  UNION ALL
  SELECT tenant_id FROM public.event_recording WHERE rtk_meeting_id = p_meeting_id
  LIMIT 1
$$;

ALTER TABLE tenant_quota ADD COLUMN meetings_enabled boolean NOT NULL DEFAULT false;
```

Si el nombre real de la tabla de ítems no es `course_item`, quien implemente usa el real (la FK es lo que importa). RLS forzada y `GRANT` por *default privileges* como V32. **La política `definer_lookup`** (la que permite que la función `SECURITY DEFINER` vea filas cuando el dueño no es superusuario) sigue el patrón real de `V12__media_bunny.sql:40`, y hay que crearla sobre `event` **y** `event_recording` (V32 no la creó sobre `event`).

`EventStore.insert` hoy deja el id a `DEFAULT gen_random_uuid()` + `RETURNING`: pasa a aceptar el id generado en Java (necesario para componer `location_url`, §4.2).

### 4.2 Crear y editar el evento

- `EventService.Spec` gana `meetingProvider` (`null | REALTIMEKIT`). Reglas (`EventRules`): `REALTIMEKIT` exige `locationKind = ONLINE` y que `tenant_quota.meetings_enabled` sea `true` (si no, `MEETINGS_NOT_ENABLED`, 409). Con `REALTIMEKIT`, el backend **ignora** la `locationUrl` enviada y fija `location_url = https://<host del tenant>/meet/<eventId>` (el id se genera en Java antes de insertar; el host del tenant se obtiene como lo hace el enlace de las notificaciones del calendario). Así el ICS y los recordatorios ya existentes llevan el enlace correcto sin tocarlos.
- Series: el proveedor se copia a cada ocurrencia (cada una tendrá su propia reunión perezosa y su `location_url` con su id). `PATCH … scope=ALL` lo propaga como los demás campos.
- **Si cambian `starts_at` o `duration_minutes` de un evento que ya tiene `meeting_id`**, el backend pone `meeting_id = NULL`: la próxima entrada crea una reunión nueva con `max_seconds` y ventana coherentes (no hace falta averiguar si RealtimeKit admite editar `recording_config`). La reunión vieja no se borra en RealtimeKit (sin coste). Sus grabaciones que **ya tienen fila** siguen llegando al evento porque el webhook también resuelve por `event_recording.rtk_meeting_id` (§4.1). Una grabación de la reunión vieja de la que **aún no llegó ningún webhook** cuando se anuló `meeting_id` se pierde del evento (queda 7 días en el bucket de RealtimeKit): caso raro (editar la hora con gente dentro), aceptado y documentado en el ADR. *Mi decisión.*
- Quitar el proveedor (`meetingProvider: null` con `locationUrl` nueva) deja la reunión de RealtimeKit huérfana: no se borra en RealtimeKit (sin coste), se pone `meeting_id = NULL`; las grabaciones existentes se conservan.
- **`tenant_quota.meetings_enabled` apagado después**: `join` responde 409 `MEETINGS_NOT_ENABLED` (la regla se comprueba al crear/editar **y** al entrar); los eventos siguen existiendo con su URL, que muestra «Reuniones desactivadas en esta institución».
- Borrar el evento: `ON DELETE CASCADE` en `event_recording`. No hay limpieza de assets `COURSE_VIDEO` huérfanos (la de `MaterialService` solo barre `COURSE_MATERIAL`), así que `EventService.delete` borra antes, vía `Assets.delete`, el asset de cada grabación **no publicada**; las publicadas pertenecen al vídeo del curso y no se tocan.

### 4.3 Entrar: `POST /api/tenant/events/{id}/meeting/join`

Respuesta `{ "token": "...", "role": "HOST|PARTICIPANT", "expiresAt": "...", "title": "..." }`.

1. `EventAccess` comprueba que el usuario ve el evento (404 si no) y `meeting_provider = REALTIMEKIT` (409 `MEETING_NOT_AVAILABLE` si no).
2. **Ventana**: desde `starts_at − 15 min` hasta `starts_at + duration + 2 h`. Fuera: 409 `MEETING_CLOSED` con `opensAt`/`closesAt` para que la UI lo diga. *Mi decisión* sobre los márgenes.
3. Si `meeting_id IS NULL`: `SELECT … FOR UPDATE` de la fila, `POST …/meetings` (§2.2) con `max_seconds` según §2.2, guardar `meeting_id`. Error de RealtimeKit → 502 `MEETING_PROVIDER_ERROR` (sin guardar nada).
4. `role = HOST` si `EventAccess.canEdit`, si no `PARTICIPANT`. `POST …/participants` con `custom_participant_id = app_user.id`, `name` = nombre visible, `picture` = URL del avatar si lo hay, `preset_name` según rol, `token.expires_on` = fin de la ventana. Se devuelve el token **sin guardarlo** ni registrarlo en logs.
5. Auditoría: una línea de log de aplicación (sin token). Sin notificación.

Todo fuera de transacción salvo el paso 3 (como `createRemoteUpload`: `NOT_SUPPORTED` + bloqueo corto).

### 4.4 Estado «en curso»

`meeting.started` → `event.meeting_live_since = now()`; `meeting.ended` → `NULL`. `EventView` gana `meeting: { provider, live: bool, joinable: bool, opensAt, closesAt }` (sin `meeting_id`, que es interno). Si el webhook se pierde, `live` miente hasta el siguiente `ended`: aceptable (solo pinta un punto «en curso»).

## 5. Grabaciones

### 5.1 Entrada por webhook: `POST /api/webhooks/realtimekit`

- `permitAll` + exento de CSRF en `SecurityConfig`, junto a `/api/webhooks/video-service`; y límite de tasa en `RateLimitFilter` como los demás webhooks. Verificación de firma (§2.5) sobre `byte[]` crudo antes de parsear. Firma inválida → 400. Evento desconocido → 200 (ignorar).
- Resuelve el tenant con `event_tenant_by_meeting(meeting.id)`; si no hay evento → 200 e ignorar (reunión ajena o huérfana), con log.
- Con el tenant fijado (como hace `onVideoServiceWebhook`), `recording.statusUpdate` hace *upsert* de `event_recording` por `rtk_recording_id`:
  - `RECORDING` → fila en `RECORDING` (si no existía), `started_at`.
  - `UPLOADING` → `UPLOADING`.
  - `UPLOADED` → `IMPORTING`, `inbox_key = <path>/<outputFileName>`, `size_bytes`, `duration_seconds`, `stopped_at`; se guarda también `downloadUrl` + caducidad **en memoria del trabajo** (no en la tabla: caduca y es un secreto de acceso) y se **encola la importación** (§5.3). Devolver 200 ya.
  - `ERRORED` → `FAILED`, `error = "rtk-errored"`.
  - Estados que no avanzan (un `RECORDING` tras `UPLOADED`) se ignoran: el orden es `RECORDING < UPLOADING < IMPORTING < READY`; `FAILED` solo desde no-READY.
- Grabaciones de menos de 5 s pueden llegar `ERRORED` (documentado): se registran `FAILED` y la UI las muestra tachadas con «grabación vacía»; el docente puede eliminarlas.

### 5.2 Nomenclatura en la bandeja

`path = <tenantId>/<eventId>`, `file_name_prefix = <eventId sin guiones>_` (solo alfanumérico y guion bajo, como pide la documentación). La clave esperada es `path + "/" + outputFileName`. Si `HEAD` sobre esa clave falla, el importador lista `path/` y toma el objeto cuyo nombre contiene el prefijo y el `recording id`/timestamp más cercano a `stopped_at`; si tampoco, usa la ruta de respaldo (§5.4).

### 5.3 Importación (trabajo asíncrono, reintentable)

Un `MediaJobs`-style job (`RecordingImportJob`) por fila `IMPORTING`, disparado por el webhook y por el sondeo:

1. `HEAD` del objeto en la bandeja (cliente S3 **del bucket bandeja**: `S3Clients` gana un segundo cliente/bucket, mismas credenciales del backend, que tendrán permiso sobre ambos buckets).
2. Crear `asset` (`purpose COURSE_VIDEO`, `visibility PRIVATE`, `content_type video/mp4`, `filename = <título del evento>-<fecha>.mp4`, `size` del HEAD, `status READY`, `storage_key = t/<tenant>/prv/<yyyy>/<assetId>`). Hace falta un método nuevo en `Assets`: `registerExisting(...)` o equivalente, porque hoy solo existe el flujo de presign. Quien implemente lo añade siguiendo `requestUpload` + «completar».
3. `CopyObject` bandeja → principal con esa clave (si falla por «cross-bucket no soportado», streaming GET→PUT; no reintentar la copia a medias: la clave canónica se sobrescribe entera).
4. `DeleteObject` en la bandeja (fallo aquí = log, no reintento del paso 3).
5. `event_recording.status = READY`, `asset_id`. Notificación `event.recording_ready` al creador del evento (y a los docentes del curso, si existe la noción; si no, solo al creador), enlace al calendario del curso. Tipo registrado en `CalendarNotificationTypes`, modo por defecto el de `event.created`.

Idempotencia: la fila se bloquea (`FOR UPDATE SKIP LOCKED`) y se comprueba `status = IMPORTING` antes de cada ejecución; el `asset` se crea una sola vez (si ya hay `asset_id`, se salta al paso 3). Fallo → `error` corto (`inbox-missing`, `copy-failed`, `download-failed`) y hasta **10 reintentos** con el sondeo de 15 min; después `FAILED`.

### 5.4 Ruta de respaldo

Si el objeto no está en la bandeja (storage_config rechazado, fallo de RealtimeKit al subir a nuestro bucket), el job pide `GET …/recordings/{id}` y, si hay `download_url` vigente, hace streaming de esa URL → `PUT` en la clave canónica (hasta 5 GB; sin cargar en memoria). Es la **única** descarga por el backend y solo cuando la ruta principal falló. Si no hay URL (caducó a los 7 días), `FAILED` con `download-expired`.

### 5.5 Sondeo (`CalendarScheduler`, cada 15 min, misma cadencia que los recordatorios)

- Filas `RECORDING`/`UPLOADING` con `updated_at` de hace más de 30 min → `GET …/recordings/{id}` y aplicar el estado como si fuera el webhook (`UPLOADED` → importar).
- Filas `IMPORTING` → reintentar el job.
- Eventos con `meeting_id` y `meeting_live_since` de hace más de `duration + 2 h` → `NULL` (webhook `ended` perdido).

### 5.6 API del docente

Todas bajo `EventAccess.canEdit` (403 si no):

- `GET /api/tenant/events/{id}/recordings` → lista `[ { id, status, error, startedAt, stoppedAt, durationSeconds, sizeBytes, publishedItemId } ]`, orden cronológico.
- `GET /api/tenant/events/{id}/recordings/{rid}/playback` → `{ url, expiresAt }` con `Assets.streamUrl(assetId)` (URL firmada del Worker, 1 h). 409 `RECORDING_NOT_READY` si no está `READY`.
- `POST /api/tenant/events/{id}/recordings/{rid}/publish` `{ "sectionId": "...", "title": "..." }` → `Materials.publishRecording(...)` (§3.2) en esa sección del **curso del evento** (409 `EVENT_WITHOUT_COURSE` para eventos de institución; 404 si la sección no es del curso; 409 `RECORDING_ALREADY_PUBLISHED`; 409 `RECORDING_NOT_READY`). Pasa por la cuota como cualquier vídeo S3. Devuelve el ítem creado y guarda `published_item_id`.
- `DELETE /api/tenant/events/{id}/recordings/{rid}` → solo si no está publicada (409 `RECORDING_PUBLISHED` si `published_item_id` no es NULL): borra la fila y el asset (`Assets.delete`). Confirmación en la UI. Una publicada se elimina desde el curso (y su fila cae por el `CASCADE`).

Los alumnos no tienen endpoints de grabación: ven el ítem publicado como cualquier vídeo.

## 6. Ajustes de plataforma y consola

Claves nuevas en `SettingKeys` / `SettingRegistry` (prefijo `meetings.realtimekit.`):

| Clave | Secreta | Validación |
|---|---|---|
| `account_id` | no | 32 hex |
| `app_id` | no | uuid |
| `api_token` | **sí** | no vacío |
| `inbox_bucket` | no | nombre de bucket R2 |
| `inbox_access_key` | **sí** | no vacío |
| `inbox_secret_key` | **sí** | no vacío |
| `preset_host` | no | no vacío, defecto `group_call_host` |
| `preset_participant` | no | no vacío, defecto `group_call_participant` |

`account_id` también sirve para el `storage_config` (R2 y RealtimeKit están en la misma cuenta). Si los nombres de preset por defecto del panel difieren, el superadmin los escribe (la página los muestra).

Página `/console/settings/realtimekit` (copia de `settings/video-service/`): formulario, «Probar conexión» (`GET …/meetings?limit=1` o `GET …/presets`: 200 = OK; y `HEAD` del bucket bandeja con las credenciales del backend) y texto con la URL del webhook que hay que registrar en el panel de RealtimeKit (`https://<host del API>/api/webhooks/realtimekit`) y los eventos a marcar. El registro del webhook se hace **a mano** en el panel (una vez por entorno), como el del servicio de vídeo.

Interruptor por institución: `tenant_quota.meetings_enabled` editable en `PlatformQuotaController` (acción de auditoría `calendar.meetings.update`), junto al selector de proveedor de vídeo en la consola.

Con la plataforma sin configurar (`api_token` vacío), `meetings_enabled` no puede activarse (409 `MEETINGS_NOT_CONFIGURED`) y la opción no aparece en el diálogo del evento.

## 7. Frontend

### 7.1 Diálogo del evento (`event-dialog.tsx`)

Con `locationKind = ONLINE` y la institución con reuniones activas (`/me` o la respuesta del curso expone `meetingsEnabled`; quien implemente elige el lugar más barato, la regla es no añadir una petición), aparece un selector de dos opciones: **«Enlace externo»** (campo URL como hoy) y **«Reunión en la plataforma»** (sin campo; texto: «La reunión se abre 15 min antes y se graba automáticamente»). Al guardar, envía `meetingProvider`. Al editar, muestra el estado actual; cambiar de plataforma a externo pide confirmación («Las grabaciones existentes se conservan»).

### 7.2 Calendario y tarjeta del evento

Donde hoy se muestra el enlace ONLINE (vista de mes, próximos del curso, detalle en el diálogo), para `meeting.provider = REALTIMEKIT` se muestra el botón **«Entrar a la reunión»** → `/tenant/meet/<eventId>` (abre en la misma pestaña). Deshabilitado fuera de la ventana, con «Se abre a las HH:MM» / «La reunión ya terminó». Punto «En curso» si `meeting.live`.

### 7.3 Página de la reunión `/tenant/(app)/meet/[eventId]`

- Ruta propia a pantalla completa (sin menú lateral), `'use client'`, carga el kit con `next/dynamic` `ssr: false`. Está **fuera del presupuesto de bundle** general: se le fija su propio límite en la configuración del presupuesto (quien implemente lo mide; el kit es grande).
- Al montar: `POST …/meeting/join`; errores con pantalla propia (cerrada: hora de apertura y botón al curso; sin permiso; proveedor caído). Con token: `initMeeting({ authToken })` y `<RtkMeeting mode="fill" showSetupScreen />`.
- Al salir de la sala (evento de salida del kit): volver al calendario del curso (o al calendario de la institución). Si el kit no expone el evento, botón «Volver al curso» fijo encima.
- Cabecera mínima nuestra: título del evento y aviso permanente «Esta reunión se graba» (los participantes deben saberlo; el kit además muestra su indicador de grabación).
- Móvil: el kit es responsivo; se verifica con el preset de móvil del navegador.

### 7.4 Grabaciones del docente

En el mismo sitio donde los editores ven la asistencia del evento (`attendees-panel.tsx`), una pestaña/sección **«Grabaciones»** con la lista (§5.6): estado (grabando / subiendo / importando / lista / fallida), duración, tamaño, botones «Ver» (reproductor `<video>` nativo con la URL firmada, en un diálogo), «Publicar en el curso…» (selector de sección del curso + título prellenado «<título del evento> — <fecha>»; tras publicar, enlace al ítem) y «Eliminar» (confirmación). Las filas en curso se refrescan cada 30 s mientras la sección está abierta.

### 7.5 CSP y orígenes

RealtimeKit abre WebSockets y WebRTC contra dominios de Cloudflare y carga recursos del kit. Se añade una variable `REALTIMEKIT_ORIGINS` en `wrangler.jsonc` (y `wrangler.admin.jsonc` no la necesita) que `csp.ts` incorpora a `connect-src` (incluidos `wss:` de esos hosts), `media-src` (`blob:` para las pistas locales) y `worker-src`/`child-src` si el kit usa *workers*. **La lista exacta de orígenes no está documentada**: quien implemente la obtiene observando la red en staging con el kit funcionando y la deja en `docs/deploy.md`.

**`Permissions-Policy`**: `frontend/src/proxy.ts` envía hoy `camera=(), microphone=(), geolocation=()` en todas las rutas, lo que impide que la sala arranque. Para `/meet/*` (y solo ahí) la cabecera pasa a `camera=(self), microphone=(self), display-capture=(self), geolocation=()` (compartir pantalla necesita `display-capture`). Test en el de `proxy.ts`.

**Presupuesto de bundle**: la ruta `/tenant/courses/[id]` está en 319 KB «sin margen» (`frontend/scripts/check-bundle.mjs`, que suma los chunks perezosos). El selector del diálogo y el botón «Entrar» son pequeños; la sección «Grabaciones» (§7.4) se carga con `React.lazy` **y aun así cuenta**. Si la medición supera el límite, se sube el límite de esa ruta en lo medido con un ADR breve (precedente [[0093-aula-comoda-poster-en-endpoint-aparte-y-mini-reproductor-css]]); no se recorta funcionalidad para caber. `/meet/[eventId]` tiene su propio límite.

### 7.6 Textos

`messages/es.json` y `en.json` para todo lo anterior. El kit se muestra en su idioma por defecto si no admite español (§12).

## 8. Seguridad

- Token de RealtimeKit por entrada, caduca con la ventana, nunca persistido ni logado.
- Credencial R2 de la bandeja: token de API de R2 con **Object Read & Write** limitado al bucket `aulasvirtuales-rtk-inbox`. Credenciales del backend: permiso sobre `aulasvirtualescloud` y la bandeja (se amplía el token existente o se crea otro; `docs/deploy.md`).
- Webhook: RSA-SHA256 con clave pública publicada; la verificación usa `java.security` sin dependencias nuevas; clave cacheada con refresco único ante fallo; cuerpo máximo 256 KB.
- La bandeja no es servible: el Worker solo firma claves `t/<uuid>/prv/<yyyy>/<uuid>` del bucket principal.
- Quién ve qué: unirse requiere ver el evento; grabaciones requieren editar el evento; publicadas → reglas del material.
- `custom_participant_id` = id interno del usuario (no el email).

## 9. Pruebas

- **Backend:** `V39MigrationTest` (patrón V32–V38); `EventRules` (proveedor exige ONLINE y tenant activo); `MeetingJoinFlowTest` con un `FakeRealtimeKit` (como `FakeVideoService`): creación perezosa única bajo concurrencia, ventana, roles, token caduca al fin de ventana; `RealtimeKitWebhookTest` con par RSA generado en el test (firma válida/ inválida/ cuerpo alterado/ rotación de clave); `RecordingImportJobTest` con S3 falso en memoria (copia, idempotencia, bandeja vacía → respaldo, respaldo sin URL → FAILED); `RecordingPublishTest` (ítem S3 READY, cuota, sección de otro curso → 404); sondeo (filas estancadas).
- **Frontend:** Vitest del diálogo (selector), de la tarjeta (ventana) y de la página de reunión con el kit *mockeado*; `csp.test.ts` con los orígenes nuevos; presupuesto de bundle.
- **Staging (tarea 0 y tarea final):** reunión real entre dos navegadores, grabación en la bandeja, importación, «Ver» y «Publicar». Sin e2e Playwright de la sala (WebRTC real): se documenta el humo manual en `docs/deploy.md`.

## 10. Verificaciones que mandan sobre este documento (tarea 0 del plan, antes de escribir código)

1. `storage_config.type = "cloudflare"` aceptado por `POST …/meetings` en el app de staging y objeto aparece en la bandeja tras una reunión de prueba de 1 min. Si no, §2.2 (alternativas) y ADR.
2. `CopyObject` entre buckets de la misma cuenta en R2. Si no, streaming (§3.1).
3. Nombres reales de los presets por defecto del app y que el preset de participante **no** permita iniciar/parar grabación ni expulsar.
4. Nombres exactos (camelCase) del JSON de `recording.statusUpdate`.
5. Orígenes de red del kit (§7.5).

## 11. Despliegue (`docs/deploy.md`, sección nueva)

Crear app de RealtimeKit (staging y producción), presets, webhook; crear bucket bandeja y su token R2; ampliar el token del backend; cargar ajustes en la consola; activar `meetings_enabled` en `testing`; variable `REALTIMEKIT_ORIGINS` en el Worker del frontend; migración V39 con respaldo previo como siempre.

## 12. Seguimientos (no en este trabajo)

- **«Subtítulos y búsqueda»** sobre una grabación publicada: `createVideo` al servicio de vídeo con `source: {profile, key}` (el bucket principal ya es un origen registrado) y cambiar el `media_video` a `VIDEO_SERVICE` al estar listo. Siguiente proyecto.
- Cobro por minutos (RealtimeKit factura por participante-minuto y por minuto grabado).
- Retención automática de grabaciones no publicadas; mostrar su tamaño en la consola.
- Idioma del kit (si Cloudflare lo expone), tema con los colores de la institución.
- Invitados externos por enlace, sala de espera, grabación manual.
- Asistencia automática a partir de `meeting.participantJoined` (hoy la asistencia es manual del docente).

## 13. Lo que queda al implementador

Nombres de clases y paquetes (sugerido: módulo `calendar` para evento/entrada/grabaciones/importación y un subpaquete `calendar/internal/realtimekit` para el cliente y el webhook; `storage` gana `Assets.registerExisting` y el segundo cliente S3; `material` gana en `Materials` las dos operaciones de §3.2; `media` no cambia; `ModularityTest` en verde); forma exacta de los DTO; textos; qué componente muestra la lista de grabaciones; estrategia de reintento concreta del job; el host del tenant para `location_url` sale de `TenantInfo.primaryHostname()`.
