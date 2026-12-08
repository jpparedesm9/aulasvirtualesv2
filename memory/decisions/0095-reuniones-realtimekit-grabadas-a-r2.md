---
tipo: adr
estado: aceptada
fecha: 2026-11-03
tags: [decision, calendario, reuniones, realtimekit, cloudflare, grabaciones, r2, video]
---

# ADR-0095: Reuniones en la plataforma con RealtimeKit, grabadas como MP4 directo a R2

## Contexto
El calendario ([[0072-calendario-de-eventos-fase-1]] a [[0080-calendario-fase-3d-suscripcion]]) solo admite eventos ONLINE con un enlace externo. Se quiere que la plataforma aloje la reunión (estilo Google Meet) y que toda sesión quede grabada para publicarla como contenido del curso. El usuario pidió grabar «directamente a S3» y, si se podía, «en HLS para ahorrar la conversión» del servicio de vídeo ([[0084-proveedor-de-video-propio-video-service]]).

Hechos verificados el 2026-11-03 en la documentación de Cloudflare RealtimeKit: la grabación compuesta es **MP4 H.264+AAC 720p** (o WebM); no hay grabación HLS a bucket (la «interactiva» ID3 produce un `.tar`); `storage_config` admite R2/S3/Azure/DO/GCS por reunión o por app; `record_on_start` graba desde el primer participante y para a los 60 s sin nadie (varias grabaciones por evento); webhook `recording.statusUpdate` firmado RSA-SHA256 (`rtk-signature`); la transcripción propia no tiene español. Y en nuestro código: VideoProcessor **rechaza entrada HLS** y siempre transcodifica; el proveedor `S3` de `media_video` reproduce MP4 nativo al instante por el Worker `media.aulasvirtuales.cloud` ([[0065-video-s3-entrega-por-el-borde]]).

Spec: `docs/superpowers/specs/2026-11-03-reuniones-realtimekit-diseno.md` (aprobada). Plan: `docs/superpowers/plans/2026-11-03-reuniones-realtimekit.md` (16 tareas, pendiente de ejecutar).

## Decisión
1. **Sin conversión:** la grabación MP4 de RealtimeKit se registra como `asset COURSE_VIDEO` y, al publicarla, como `media_video` proveedor `S3`. El ahorro no viene de HLS sino de **no transcodificar** salvo que el docente pida subtítulos y búsqueda (seguimiento: enviar al servicio de vídeo con `source: {profile, key}` sin re-subir).
2. **Bandeja R2 separada** (`aulasvirtuales-rtk-inbox`) con credencial limitada a ese bucket para RealtimeKit; el backend hace `CopyObject` a la clave canónica `t/<tenant>/prv/<año>/<assetId>` del bucket principal (o streaming si R2 no copia entre buckets) y borra la bandeja. Respaldo: descarga de la URL de RealtimeKit (7 días) solo si la bandeja falló. **Regla de ciclo de vida en el bucket bandeja:** borrar los objetos a los 30 días (el backend mueve lo que importa; lo que queda pertenece a grabaciones descartadas o fallidas); es un paso manual de `docs/deploy.md` §34.1 punto 8.
3. **Dueño de la grabación:** el evento hasta publicarla; el vídeo del curso después (`asset_id ON DELETE CASCADE` en `event_recording`; se publica una sola vez; borrar desde el evento solo si no está publicada).
4. **Reunión perezosa** (se crea en la primera entrada, un `meeting_id` por ocurrencia), **ventana** 15 min antes → fin + 2 h, token por entrada que caduca al cerrar la ventana; cambiar hora o duración descarta la reunión creada.
5. **Quién entra = quién ve el evento**; anfitrión = quien lo edita. Sin invitados externos ni sala de espera.
6. **Interruptor por institución** `tenant_quota.meetings_enabled` (apagado por defecto) como puerta del cobro futuro.
7. **Todo en el módulo `calendar`**; `storage` gana importaciones de objeto; `material` gana `publishRecording` y el interruptor (Modulith). `media` y el Worker de media no cambian.
8. `Permissions-Policy` se relaja (cámara, micrófono, pantalla) **solo** en `/meet/*`.

## Consecuencias
- Coste por uso de RealtimeKit (0,002 $/min participante y 0,010 $/min grabación tras la cuota gratis); por eso el interruptor por institución.
- Riesgo documentado: la guía dice `storage_config.type: "cloudflare"` para R2 y la referencia OpenAPI no lo lista. La tarea 0 del plan lo verifica en staging; este ADR se completa con el resultado (tipo que funcionó, copia entre buckets sí/no, nombres de presets).
- Una grabación que empezó en una reunión descartada (editar la hora con gente dentro) y de la que no llegó ningún webhook se pierde del evento (queda 7 días en RealtimeKit). Aceptado.
- Las grabaciones no publicadas no cuentan en la cuota de vídeo; no hay retención automática (en [[backlog]]).
- El kit de UI se muestra en su idioma por defecto si no admite español. Estado en [[estado-actual]].


## Estado de la implementación (2026-11-04)
- Rama `feat/reuniones-realtimekit` (worktree `.claude/worktrees/reuniones-realtimekit`), base `main` `5595573d`; **19 commits** `5595573d..1fe69a5f`, más el de memoria y despliegue de la Tarea 15 (`5e2db4d9`) y 3 commits de la oleada de arreglos finales de la revisión de rama (HEAD final: el último commit de la rama `feat/reuniones-realtimekit`, `git log -1`). Migración `V39__event_meeting.sql` (Flyway 38 → 39).
- Backend: tareas 1–10 (V39, ajustes y cliente REST, interruptor por institución, evento con reunión, entrada, webhook, importación de objetos, importación de grabaciones con sondeo, API del docente, consola de plataforma). Frontend: tareas 11–14 (diálogo y tarjeta, sala `/meet/[eventId]`, sección «Grabaciones», página de ajustes). Cada tarea pasó revisión (varias con una ronda de correcciones).
- Pruebas (pasada final, 2026-11-04): tras la oleada de arreglos finales: suite backend 2975 tests y 0 fallos (con `ModularityTest`), suite frontend 318 archivos / 3804 tests, `typecheck`, `lint`, `pnpm build` y presupuesto de bundle en verde (`/tenant/courses/[id]` 320/321 KB, `/tenant/meet/[eventId]` 764/840 KB); `docker build` del backend sin credenciales OK en la pasada anterior. La oleada añade: el importador borra el asset que creó si la fila ya no es suya (evento borrado durante la importación o importador superado), test de costura `RecordingPipelineFlowTest`, `isError && !data` en el panel de grabaciones, invalidación del material del curso al publicar, `toString` enmascarado de `RealtimeKitUpdate`, mensaje de «grabación lista» y correcciones del runbook.
- **NO fusionada y NO desplegada.** **No verificado:** nada contra RealtimeKit real ni en un navegador (la sala se probó con el kit mockeado y el backend con un `FakeRealtimeKit`). Runbook de despliegue y humo: `docs/deploy.md` §34. Estado: [[estado-actual]].

## Desviaciones y decisiones tomadas durante la implementación
Cada una con su coste si resultó errada.
1. **Arrendamiento (lease) en el futuro de 45 min + sondeo de 5 min.** Para reclamar una fila `IMPORTING`, `RecordingImportJob` deja `updated_at = now() + 45 min`; «tocar `updated_at = now()`» no distingue una fila reclamada de una libre. Reclamable si `updated_at <= now()`; un intento fallido vuelve a `now()`; el barrido toma las `IMPORTING` con `updated_at < now() − 5 min`. *Si falla:* tras la caída de un importador la fila queda bloqueada ≈50–65 min (45 de arrendamiento + 5 de reposo + el tick de 15); un intento fallido registrado libera el arrendamiento y se reintenta en ≈5–20 min (reposo de 5 min + tick), no en 50–65.
2. **`FOR UPDATE SKIP LOCKED` y sondeo de 200 ms para los que esperan.** La creación perezosa de la reunión no hace esperar a los demás en la BD (retendrían conexiones de Hikari, pool 10/8, hasta 15 s): solo el creador retiene una conexión; los demás reintentan fuera de transacción cada ≈200 ms leyendo `meeting_id`, hasta `requestTimeout + 5 s`. *Si falla:* el creador sigue reteniendo una conexión hasta 15 s por evento que arranca a la vez; ante una caída de RealtimeKit cada intento concurrente hace su propia llamada fallida (acotado). Futuro: semáforo global o circuit breaker.
3. **`downloadUrl` fuera del flujo del webhook; URL de respaldo solo de la API autenticada.** Una firma válida de Cloudflare solo prueba «viene de Cloudflare», no «de nuestra app»: confiar en una URL del payload abría una importación hostil (SSRF). `RecordingImportRequested` no lleva URL; la ruta de respaldo la pide a `GET …/recordings/{id}`. *Si falla:* si la API no devuelve `download_url`, el respaldo falla con `download-expired` (estado de error ya previsto); la ruta principal (bandeja) no usa URL.
4. **`importFromUrl` endurecido:** solo https, sin redirecciones (`Redirect.NEVER`), tope de 5 GiB y plazo total real de 30 min con un vigilante (el `timeout` de `HttpRequest` solo cubre las cabeceras). Sin filtrado de hosts: solo recibe URLs de la API autenticada. *Si falla:* una URL legítima con redirección a un CDN fallaría con `download-failed`.
5. **Verificador de webhook:** usa la clave obsoleta si el refresco falla tras el TTL (1 h), intervalo mínimo de refresco por firma fallida de 30 s (single-flight) y caché negativa de 5 s. *Si falla:* tras una rotación de clave, hasta 30 s de entregas legítimas con `400` (RealtimeKit las reintenta con `5xx`, no con `4xx`); durante una caída persistente del endpoint de claves solo se acepta la clave vieja.
6. **`publishRecording` idempotente + `setPublished` condicional.** Si el asset ya respalda un `media_video` con ítem en el mismo curso devuelve ese ítem; la unicidad real la impone `setPublished … WHERE published_item_id IS NULL AND status = 'READY'` (el que pierde la carrera recibe 409 `RECORDING_ALREADY_PUBLISHED`). Evita que una caída entre `publishRecording` y `setPublished` deje un evento imborrable (FK `media_video.asset_id`). `Videos.findByAsset` se añadió a la API pública de `media`. *Si falla:* un ítem puede quedar sin enlazar a la fila hasta el reintento.
7. **Borrado de assets tras el commit, en transacciones aisladas.** `EventService.delete` ejecuta cada `Assets.delete` después de confirmar el borrado del evento (`REQUIRES_NEW`, `try/catch` por asset; los ids se leen antes). *Si falla:* una caída entre el commit y el borrado deja un asset huérfano en R2 (aceptado en el resto de rutas); `regenerate` y el borrado de curso/tenant no limpian assets de grabación.
8. **Borrado de una grabación solo en `READY`/`FAILED`** (y no publicada); `RECORDING`/`UPLOADING`/`IMPORTING` → 409 `RECORDING_NOT_READY`. *Si falla:* una grabación atascada en `IMPORTING` no se puede borrar hasta que llegue a `FAILED`.
9. **`event_recording` fuera de los respaldos** (datos derivados de assets y de RealtimeKit; `event.meeting_*` sí se respalda). *Si falla:* tras restaurar, las grabaciones hay que reimportarlas a mano; solución: un `BackupContributor` posterior.
10. **Ventana de la sala 15 min antes → fin + 2 h** (`EventStore.Row.meetingOpensAt/ClosesAt`) y token que caduca al cierre; `max_seconds = closesAt − ahora`, entre 60 y 86 400. *Si falla:* ajustar las dos constantes.
11. **Presupuesto de bundle:** `/tenant/courses/[id]` 319 → **321 KB** (medido 320: 256 inicial + 64 perezoso; el selector del diálogo y el botón de entrada suman ≈1 KB; el panel «Grabaciones» va en un chunk `React.lazy`, que el presupuesto no cuenta); `/tenant/meet/[eventId]` límite **840 KB** (medido 764 KB: el kit pesa ≈585 KB, perezosos y solo en esa ruta). Se sube el límite, no se recorta funcionalidad (precedente [[0093-aula-comoda-poster-en-endpoint-aparte-y-mini-reproductor-css]]). El presupuesto cuenta `next/dynamic` pero no `React.lazy`.
12. **CSP y `Permissions-Policy` relajadas solo en `/meet/*`:** `REALTIMEKIT_ORIGINS` entra en `connect-src` (con su gemela `wss://`), `blob:` en `media-src` y `worker-src 'self' blob:`; `camera/microphone/display-capture=(self)`. `img-src`, `font-src` y `style-src` **no** se amplían. Valor **provisional** `https://*.realtime.cloudflare.com wss://*.realtime.cloudflare.com`. *Si falla:* la sala no conecta o se ve rota (`style-src` solo con nonce) hasta ajustar la lista (se corrige en `wrangler.jsonc`/`.env`, sin cambio de código salvo `style-src`).
13. **`meetingsEnabled` viaja en la página del calendario** (`CalendarQueryService.Page`), sin petición extra; la tarjeta y el diálogo lo reciben por props (obligatorio solo en `EventDialog`; por defecto `false` en el resto). *Si falla:* un llamador futuro que lo olvide oculta la opción en silencio.
14. **`MEETINGS_NOT_ENABLED` solo al asignar el proveedor** (crear o cambiar a `REALTIMEKIT`), no al editar un evento que ya lo tiene; la entrada (`join`) lo vuelve a comprobar. *Si falla:* un evento ya con reunión se puede seguir editando con el interruptor apagado (inofensivo: no se puede entrar).
15. **Otras decisiones menores:** `RecordingImportQueue` usa un `ThreadPoolTaskExecutor` privado `calendar-import` (un bean `Executor` apagaría el `applicationTaskExecutor` de Spring Boot); el listener es `@EventListener` que solo encola (un `@TransactionalEventListener` no se dispara si el evento se publica en `afterCommit`); `toString` enmascarado en `MeetingJoin` y en el playback (Spring MVC loguea los records por `toString` a DEBUG: se detectó una fuga real del token); `inboxOk` de «Probar» significa «el backend alcanza la bandeja», no «credenciales de RealtimeKit válidas»; el 422 de validación de ajustes lleva la clave en `field`; el evento de salida del kit es `meeting.self.on('roomLeft')` y navega solo en `left/ended/kicked/rejected`; dependencias del kit fijadas exactas (`@cloudflare/realtimekit-react` 2.0.4 y `-react-ui` 2.0.3).

## Pendiente de verificar
**Tarea 0 del plan (manual, en staging, con credenciales de Cloudflare):** no se ejecutó. El código la deja concentrada en un sitio por punto. Detalle operativo en `docs/deploy.md` §34.5.
1. `storage_config.type: "cloudflare"` aceptado por la API de RealtimeKit para R2 (la guía lo dice, la referencia OpenAPI no lo lista). Alternativa `type: "aws"` con `host` `<account_id>.r2.cloudflarestorage.com` y `region: "auto"`. Constante `RealtimeKitClient.STORAGE_TYPE`.
2. Forma real del JSON de `recording.statusUpdate` y de `GET recordings/{id}` (camelCase/snake_case, unidades de `duration`/`fileSize`): `RecordingPayloadParser` y `RealtimeKitClient`.
3. Ubicación de `realtimekit_bucket_config` dentro de `recording_config`.
4. `CopyObject` entre buckets en R2 (el backend cae a streaming si no; solo probado con mocks). Conexión: [[0017-almacenamiento-s3]].
5. Lista real de orígenes de red del kit (`REALTIMEKIT_ORIGINS`) y comportamiento de `style-src`.
6. Que la clave pública del webhook sea X.509 PEM (`BEGIN PUBLIC KEY`). El patrón de webhook como disparador y sondeo como verdad sigue a [[0085-video-service-webhook-como-disparador-y-sondeo-como-verdad]].
7. Idioma del kit (probablemente inglés).

8. Nombres de campo de las peticiones `createMeeting`/`addParticipant` y rutas de respuesta `data.id`/`data.token` (`RealtimeKitClient`).
9. Que la sonda `GET …/presets` de «Probar conexión» exista y no dé falsos negativos (`RealtimeKitClient.probe`).
10. Nombre del evento `roomLeft` y valores de `LeaveRoomState` del kit (desviación 15; `rtk-meeting.tsx`).

Además, confirmar los nombres reales de los presets y que el de participante no pueda iniciar/parar la grabación ni expulsar. Al cerrar cada punto, completar esta sección con el resultado (tipo de `storage_config` que funcionó, copia entre buckets sí/no, presets, orígenes).

## Despliegue (2026-11-04)
Fusionada en `main` (`03438ea6`) y desplegada en producción con el interruptor apagado en todas las instituciones: respaldo previo, V39 ensayada en una copia y aplicada (Flyway 38 → 39), backend ×2 + `platform-app` sanos y los dos Workers redesplegados. Sigue sin verificarse nada contra RealtimeKit real (los 10 puntos de `docs/deploy.md` §34.5). Al desplegar el backend también salió el SDK 0.3.1 ([[0094-video-sdk-0-3-limites-ayudas-y-descargas-en-el-sdk]]).

## Corrección (2026-11-05): ya no graba al empezar
La decisión 1 del contexto («`record_on_start` graba desde el primer participante») se invierte: `record_on_start` = false y la grabación la inicia el anfitrión con el botón de la sala (v1.1.5). Requiere que el preset del anfitrión tenga permiso de grabar (preset en RealtimeKit); sin verificar contra RealtimeKit real que una grabación iniciada a mano use el `storage_config` de la reunión. Las reuniones creadas antes conservan la grabación automática.

## Actualización (2026-12-07): la bandeja R2 es opcional
Con el nombre del bucket de la bandeja vacío no hay bandeja: no se envía `storage_config`, la grabación se queda 7 días en RealtimeKit y `RecordingImportJob` la importa por la URL de la API autenticada; «Probar» devuelve `inboxOk: null`. Necesario porque el almacén principal puede pasar a OVHcloud y la bandeja es un bucket R2. Ver [[0150-almacenamiento-independiente-del-proveedor]].
