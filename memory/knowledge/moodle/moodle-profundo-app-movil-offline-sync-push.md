---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, app-movil]
---

# App móvil oficial - Offline, sincronización, push y contrato mínimo para una API propia

Parte del mapa [[moodle-00-mapa]]. Tercera de la serie: [[moodle-profundo-app-movil-arquitectura-login]] (transporte, login), [[moodle-profundo-app-movil-funciones-ws]] (inventario) y esta. Amplía la sección 5 de [[moodle-profundo-contrato-app-movil-api]] (push) con la lectura del cliente. Relacionadas: [[moodle-mensajeria-calendario-social]], [[moodle-cuestionario]], [[moodle-tareas]], [[moodle-mod-forum]], [[moodle-profundo-diseno-equivalente-spring-postgresql]], [[moodle-sintesis-nueva-plataforma]].

> [!info] Fuentes
> **[código app]** = `moodlehq/moodleapp` HEAD `9d52da9` (5.3.0), rutas relativas a `src/`. **[código servidor]** = Moodle 5.0.11. **[observado]** = laboratorio ([[moodle-ejecucion-api-webservices]]). **[no verificado]** = inferencia. No se ejecutó la app: el comportamiento descrito sale de leer el código, no de trazas de ejecución.

## 1. Qué se guarda en el dispositivo

| Almacén | Dónde | Contenido |
|---|---|---|
| BD global `MoodleMobile` | `core/services/database/app.ts` | `sites_2` (cuentas), `cron` (última ejecución por handler), `core_config` (ajustes de la app), `filepool_files_queue` (cola de descargas), `notification_*` (locales), `core_storage` |
| BD por cuenta `Site-<md5(url+usuario)>` | `core/classes/sites/site.ts:124` | **`wscache_2`**, `core_site_config`, `core_site_last_viewed`, `sync`, `filepool_files`, `filepool_files_links`, `filepool_packages`, `course_status`, `course_viewed_modules`, `course_manual_completion`, `course_activity_log`, `check_updates_times`, `questions_2`, `question_answers`, `users`, `user_preferences`, `h5p_*`, `core_xapi_*`, `core_reminders`, `editor_draft` + **tablas de acciones offline de cada addon** (sección 4) |
| Sistema de ficheros | `core/services/file.ts`, carpeta `filepool` (`filepool.ts:403`) | Ficheros descargados y adjuntos pendientes de subir |
| Almacén seguro | plugin `secureStorage` | `token`, `privateToken` por `siteId` |

`wscache_2` (`core/services/database/sites.ts:90-120`): `id` (= md5 de método+argumentos), `data` (JSON), `key` (`cacheKey` lógico), `expirationTime`, `component`, `componentId`. Está marcada `canBeCleared`: el usuario puede vaciar la caché sin perder acciones offline (`storagemanager`).

## 2. Caché de lecturas WS (la capa "offline-first" de lectura)

[código app, `core/classes/sites/authenticated-site.ts`]

| Mecanismo | Detalle |
|---|---|
| Clave | `md5(método:args ordenados)` (`getCacheId`, `:1090`); además un `cacheKey` lógico para invalidar un grupo |
| Memoria + BD | Caché en memoria (`memoryCache`) y persistente en `wscache_2` |
| Caducidad | Por frecuencia: USUALLY 7 min, OFTEN 20 min, SOMETIMES 1 h, RARELY 12 h (`moodle.config.json:7-10`), **x1.5 en datos móviles** (`getExpirationDelay`, `:1600-1611`). Sin red se ignora la caducidad (`forceCache`, `:1156`) |
| *Stale-while-revalidate* | `updateInBackground`: entrega lo cacheado y refresca en segundo plano; caducidad extendida **1 semana** (`callWSInBackgroundExpirationTime`, `:1162-1170`) |
| Caché de emergencia | Si la llamada falla con error de **red** o de servidor (no por permisos) y `emergencyCache` no es `false`, devuelve el dato caducado (`getFromWS`, `:785-830`) |
| Errores cacheados | `nopermission`, `required_capability_exception`, `notingroup` se guardan para que el offline muestre lo mismo (`:760-790`) |
| Invalidación | `invalidateWsCacheForKey`, por `component/componentId` (p. ej. al terminar una sync) o global; pone `expirationTime = 0` (`:1299-1353`). Evento `WS_CACHE_INVALIDATED` |
| Peticiones idénticas | Fusiona las que están en vuelo (`ongoingRequests`) |
| Escrituras | `write()` nunca usa caché (`emergencyCache=false`) |
| Texto filtrado | Con `fetchOriginalToo` pide además el contenido **sin filtros** (para editar offline sin HTML de filtros) |
| Desactivar offline | Si el admin añade `NoDelegate_CoreOffline` a `disabledfeatures`, `offlineDisabled=true`: sin caché, sin descargas, sin acciones offline (`site.ts:669`, `authenticated-site.ts:431,481`) |

## 3. Descarga de cursos y actualización incremental

### 3.1 Prefetch por módulo

Cada actividad registra un `CoreCourseModulePrefetchHandler` (`core/features/course/classes/module-prefetch-handler.ts`) con: `getFiles`, `prefetch` (llama a todos los WS que la actividad necesita con `ONLY_NETWORK`, guardando en `wscache_2` con `component/componentId`, y mete los ficheros en el *filepool*), `invalidateModule`, `isDownloadable` y **`updatesNames`**, la expresión regular de las "áreas" cuyo cambio invalida la descarga. Ejemplos [código app]: `quiz` = `configuration|*files|grades|gradeitems|questions|attempts`; `assign` = `configuration|*files|submissions|grades|gradeitems|outcomes|comments`; `forum` = `configuration|*files|discussions`; `scorm` = `...|tracks`; `wiki` = `*files|pages`; `label` = `*files`.

El estado del paquete (`DOWNLOADABLE_NOT_DOWNLOADED`, `DOWNLOADING`, `DOWNLOADED`, `OUTDATED`, `NOT_DOWNLOADABLE`, `core/constants.ts:27-50`) se guarda en `filepool_packages` por `component#id`, y el curso agrega el de sus módulos (`filepool.ts:987-1015`). El usuario pulsa "descargar curso/sección/actividad" (`CoreCourseHelper`, ajustes `NoDelegate_CoreCourseDownload`).

### 3.2 Detección de cambios: `core_course_check_updates`

`CoreCourseModulePrefetchDelegate.fetchCourseUpdates` (`core/features/course/services/module-prefetch-delegate.ts:244-320`):

1. Construye `tocheck = [{contextlevel:'module', id: cmid, since: <momento de la última descarga>}]` solo para módulos cuyo handler soporta `check_updates`.
2. Llama `core_course_check_updates(courseid, tocheck)` en bloques de **10** (`splitRequest`, `:273`) con `emergencyCache:false` (si hay datos distintos y no hay red, **falla** en vez de afirmar que está al día).
3. La respuesta es `instances[{id, updates:[{name, timeupdated, itemids}]}]`. Si algún `name` coincide con `updatesNames` del handler, el módulo pasa a `OUTDATED`.
4. Guarda en `check_updates_times` la hora de la última comprobación; si falla la red, usa la caché y marca como desactualizado todo módulo descargado **después** de esa hora.

[código servidor] 21 módulos implementan `*_check_updates_since` (`mod/*/lib.php`: assign, book, choice, data, feedback, folder, forum, glossary, h5pactivity, imscp, label, lesson, lti, page, quiz, resource, scorm, url, wiki, workshop, bigbluebuttonbn) y `course/externallib.php:3540` agrega los resultados. El contrato es: "dado un contexto y un `since`, devuelve **qué áreas** cambiaron". La app no pide el delta de datos: solo se entera de que debe volver a descargar.

### 3.3 Filepool (descarga de ficheros)

`core/services/filepool.ts` (3000+ líneas): descarga con cola priorizada.

| Aspecto | Comportamiento |
|---|---|
| Cola | Tabla `filepool_files_queue` (PK `siteId,fileId`), ordenada por `priority desc, added` (`:200`); procesa en segundo plano; prioridad 0-999 (`:654`) |
| Identidad | `fileId` = hash de la URL **sin** revisión ni token; la misma URL con otra revisión se considera el mismo fichero (`:1613`) |
| Enlaces | `filepool_files_links` relaciona ficheros con `component/componentId`; permite borrar por componente y compartir ficheros entre actividades |
| ¿Está desactualizado? | `isFileOutdated` (`:2504-2521`): `stale=1`, o `timemodified` del servidor > el guardado (o `downloadTime`), o `revision` mayor. Sin `timemodified`/`revision` -> "desconocido": se redescarga si el admin lo permite |
| Auto-descarga | Ficheros <= **2 MB** siempre; <= **20 MB** solo con WiFi (`:404-405`, `:2926-2927`); lo mayor pide confirmación. Los `streamed` (audio/vídeo) no se bajan antes de abrir (`shouldDownloadFileBeforeOpen`) |
| URLs | `fixPluginfileURL` reescribe a `webservice/pluginfile.php?token=` o `tokenpluginfile.php/<key>/` con `offline=1` (`core/static/url.ts:648-681`) |
| Subida | `webservice/upload.php` multipart a la zona *draft* con `itemid=0`; el `itemid` devuelto se pasa al WS de negocio como `attachmentsid`/`itemid` (`ws.ts:1040-1100`; foro: `forum-sync.ts:577-615`) |

## 4. Acciones offline: cola por addon

### 4.1 Patrón común [código app]

```
acción de usuario
   |-- sin red --------------------------> guardar en tabla offline (+ adjuntos en el FS)
   |-- con red --> WS --ok--> listo
                       |-- error de red/servidor (NO WS) --> guardar offline
                       '-- error de WS (4xx funcional) ----> mostrar al usuario (no guardar)
cron o "sincronizar ahora"
   --> sync del addon: leer pendientes -> comprobar conflicto -> subir adjuntos -> WS online -> borrar pendiente
        error de WS al subir  --> **descartar** la acción y avisar (addOfflineDataDeletedWarning)
        error de red          --> conservar para reintentar
```

Ejemplos del patrón: `AddonModAssign.saveSubmission` (`addons/mod/assign/services/assign.ts:1006-1053`), `AddonModForum` `storeOffline` (`forum.ts:1085-1126`), `CoreCourseLogHelper.log` (`core/features/course/services/log-helper.ts:134-155`). Regla de oro: `if (error && !CoreWSError.isWebServiceError(error)) storeOffline()`.

### 4.2 Qué se puede hacer offline (tablas por addon)

| Addon / feature | Tabla(s) offline | Acciones encoladas | Conflicto |
|---|---|---|---|
| **Entrega (assign)** | `addon_mod_assign_submissions`, `..._submissions_grading` | Guardar borrador de entrega (texto + ficheros), "enviar a calificar", eliminar entrega, calificación del docente | Ver 4.3 (`onlinetimemodified`) |
| **Cuestionario (quiz)** | `addon_mod_quiz_attempts`, `question_answers`, `questions_2` | Intento completo sin conexión: responder, navegar, **finalizar**; requiere `allowofflineattempts` del quiz y navegación libre | Ver 4.4 (`sequencecheck`) |
| **Foro** | `addon_mod_forum_discussions`, `addon_mod_forum_replies` | Nueva discusión, respuesta (y borrado de una respuesta aún pendiente), valoraciones (ratings) | Ver 4.5 |
| **Lección** | `addon_mod_lesson_retakes`, `..._page_attempts`, `..._retakes_finished_sync` | Responder páginas de un reintento | Reproduce intentos ordenados por `timemodified` (`lesson-sync.ts:339-391`) |
| **SCORM** | `addon_mod_scorm_offline_attempts`, `..._offline_scos_tracks` | Intentos y *tracks* de SCOs (modo offline de paquetes descargados) | Colisión de números de intento: **renumera** los offline tras los online (`changeAttemptNumber`, `scorm-sync.ts:300-345`), guarda una *snapshot* del estado y avisa si el intento en línea quedó incompleto (`:656,701`) |
| **Taller (workshop)** | `addon_mod_workshop_submissions`, `..._assessments`, `..._evaluate_submissions`, `..._evaluate_assessments` | Entrega, evaluaciones y calificaciones de pares | `timemodified` en línea >= offline: **descarta** (`workshop-sync.ts:303-306,440,526,598`) |
| **Base de datos (data)** | `addon_mod_data_entry_1` | Crear/editar/borrar entradas, aprobar | Igual que workshop (`data-sync.ts:296-320`) |
| **Glosario** | `addon_mod_glossary_entrues` (sic), `..._entry_glossaryid` | Añadir/editar/borrar entradas | WS error -> descarta |
| **Feedback** | `addon_mod_feedback_answers` | Respuestas por página; envío | Si el `timemodified` de la "completed" en línea > el offline: descarta (`feedback-sync.ts:263`) |
| **Choice**, **Survey** | `addon_mod_choice_responses`, `addon_mod_survey_answers` | Votar/borrar voto; responder | WS error -> descarta |
| **Wiki** | `addon_mod_wiki_new_pages_store` | Crear páginas nuevas | WS error -> descarta |
| **Mensajes** | `addon_messages_offline_messages`, `..._offline_conversation_messages` | Enviar mensajes | Reintenta si falla la red; error de WS -> descarta con aviso (`messages-sync.ts:237-250,348-372`) |
| **Calendario** | `addon_calendar_offline_events`, `..._deleted_events` | Crear, editar y borrar eventos | WS error -> descarta |
| **Blog**, **Notas** | `addon_blog_entries`, `addon_blog_entries_removed`; `addon_notes_offline_notes`, `..._deleted_offline_notes` | Crear/editar/borrar entradas y notas | Idem |
| **Comentarios**, **Ratings** | `core_comments_offline_comments`, `..._deleted_...`; `rating_ratings` | Añadir/borrar comentarios; valorar | Idem |
| **Finalización manual** | `course_manual_completion` | Marcar actividad completada | Reintenta |
| **Registro de vistas** | `course_activity_log` | Todas las `*_view_*` (`log-helper.ts`) | Duplicadas se deduplican por `ws+data` (`:264-275`) |
| **xAPI / H5P** | `core_xapi_statements`, `core_xapi_states`; `h5p_*` | Sentencias xAPI de H5P; paquetes H5P descargados | Reintenta |
| **Preferencias de usuario** | `user_preferences` | `core_user_update_user_preferences` | Reintenta |
| **Borradores del editor** | `editor_draft` | Texto en edición (no es cola; evita perder trabajo) | n/a |

Intervalo de sincronización base: `CoreSyncBaseProvider.syncInterval = 300000` ms (5 min), usado por `isSyncNeeded()` antes de abrir una actividad (`core/classes/base-sync.ts:58,236`). La hora de la última sync y los avisos se guardan en la tabla `sync` (`component`, `id`).

### 4.3 Entrega (assign): concurrencia optimista con `timemodified`

`AddonModAssignSyncProvider.syncSubmission` (`addons/mod/assign/services/assign-sync.ts:309-420`):

1. Descarga el estado actual (`mod_assign_get_submission_status`, `ONLY_NETWORK`).
2. Si `submission.timemodified !== offlineData.onlinetimemodified` (el borrador cambió en el servidor desde que el usuario empezó a editar offline) -> **descarta la versión offline** y avisa ("La entrega fue modificada en Moodle"), `:329`. **Gana el servidor.**
3. Si no, prepara los datos de cada plugin de entrega (texto, ficheros: sube adjuntos a borrador y arma `itemid`), llama `mod_assign_save_submission` y, si el usuario la envió y la tarea usa borradores, `mod_assign_submit_for_grading` (con `acceptsubmissionstatement`).
4. Elimina el registro offline; un error de WS -> también elimina y avisa (`:372-387`).
5. Si se envió, invalida la caché de la actividad.

Al guardar, la app guarda en el registro offline el `timemodified` de la entrega en línea (`saveSubmission(..., timemodified, ...)`, `assign.ts:1006-1013`).

### 4.4 Cuestionario (quiz): intentos offline y `sequencecheck`

- Solo si el quiz expone `allowofflineattempts` (campo de `mod_quiz_get_quizzes_by_courses`, aportado por la regla `quizaccess_offlineattempts` del servidor), **no** tiene navegación secuencial y el sitio no desactiva offline (`quiz.ts:1625-1630`). Si había un intento offline sin terminar y luego el profesor lo desactivó, se sigue en modo offline (`player.ts:376-380`).
- El servidor exige un *preflight* `confirmdatasaved=1` (la regla `offlineattempts` avisa de que si el dispositivo no sincroniza se pierden datos; `accessrules/offlineattempts/.../offlineattempts.ts:34-60`).
- Durante el intento, la app **bloquea** la sync del quiz (`CoreSync.blockOperation`, `player.ts:366`) y guarda respuestas en `question_answers`; al terminar, `processAttempt(..., finish)`.
- Sync (`addons/mod/quiz/services/quiz-sync.ts:296-440`): recupera los intentos en línea; si el intento ya no existe o **ya está finalizado en el servidor** -> descarta lo offline con aviso. Si no, baja las preguntas en línea y **valida cada una con `sequencecheck`** (`validateQuestions`, `:444-480`): si el `:sequencecheck` offline no coincide con el del servidor (la pregunta cambió de estado, p. ej. fue enviada desde otro dispositivo), **descarta esa respuesta** y avisa; si la pregunta ya no está (navegación pasada), también. Con las válidas: `mod_quiz_process_attempt(finish=…)` y, si no finaliza, `mod_quiz_view_attempt` para registrar la página actual.
- Las respuestas se envían como pares `name/value` del formulario de Moodle (`q<usageid>:<slot>_answer`), incluyendo `:sequencecheck` que el servidor valida (ver [[moodle-motor-preguntas]]).

### 4.5 Foro y resto: "WS error = se pierde la acción"

`syncForumDiscussions` (`addons/mod/forum/services/forum-sync.ts:174-330`): por cada discusión nueva sube adjuntos (`uploadOrReuploadFiles`), llama `mod_forum_add_discussion` (una vez por grupo si "todos los participantes"); si **todas** las llamadas fallan con error de WS, borra el pendiente y lo avisa; si es error de red, relanza (se mantiene). No hay *merge*: la discusión nueva no puede entrar en conflicto con nada.

### 4.6 Resumen de resolución de conflictos

| Estrategia | Dónde | Descripción |
|---|---|---|
| **Servidor gana por `timemodified`** | assign, workshop, data, feedback | Si el recurso cambió en línea desde que se editó offline, se descarta lo offline |
| **Estado en servidor terminal** | quiz | Intento finalizado/inexistente -> descartar |
| **Validación por contador de secuencia** | quiz (`sequencecheck`) | Descartar solo la pregunta cuyo contador no coincide |
| **Sin conflicto posible (creación)** | foro, glosario, blog, notas, calendario, mensajes | Se envía; si el servidor rechaza, se descarta con aviso |
| **Repetición ordenada** | lección, SCORM | Se reproducen eventos en orden de `timemodified`/intento |
| **Bloqueo local** | `CoreSync.blockOperation(component, id)` (`core/services/sync.ts`) | Mientras se edita/juega, la sync de esa actividad se pospone |
| **Sin fusión de contenido** | todos | No hay merge de texto: se conserva una versión entera o ninguna |

> [!important] Qué NO hace la app
> No hay resolución de conflictos con interacción del usuario ni *merge* de campos: la política es "servidor gana; descartar y avisar". Los avisos se agregan en `warnings[]` por sincronización y se muestran al terminar (`CoreSyncBaseProvider.addOfflineDataDeletedWarning`, `core/classes/base-sync.ts`). Mensajes, SCORM, wiki y notas emiten sus propios avisos (`warningmessagenotsent`, `warningofflinedatadeleted`...).

## 5. Orquestación: cron y red

| Pieza | Detalle [código app] |
|---|---|
| `CoreCronDelegate` (`core/services/cron.ts`) | Registra *handlers* (uno por addon: `sync-cron.ts`), con `getInterval()` (por defecto **1 h**, mínimo **4 min**, `:37-39`), cada ejecución con timeout de 2 min (`MAX_TIME_PROCESS`) y se ejecutan **en cola** (una a la vez). Fallo -> reintento en 4 min |
| Ejecución | Solo mientras la app se está ejecutando y hay red (usa `window.setTimeout`); los `isSync()` respetan el ajuste "sincronizar solo con WiFi" (`CoreConfigSettingKey.SYNC_ONLY_ON_WIFI`) |
| "Sincronizar ahora" | `forceSyncExecution` ejecuta todos los handlers con `canManualSync` (pantalla Ajustes -> Sincronización) |
| Handlers que no sincronizan | `site-info-cron` (cada 3 h refresca `get_site_info`), `register-cron`/`unregister-cron` de push (reintento de registro/baja) |
| Estado de red | `CoreNetwork` (WiFi, celular, offline) para umbrales de descarga y expiración de caché |

La app **no** usa Background Sync del SO ni WorkManager: la sincronización solo corre con la app abierta (cron en JS). [no verificado] a nivel de plugins nativos; no hay referencias a tareas en segundo plano en `src/`.

## 6. Notificaciones push

### 6.1 Cliente [código app, `core/features/pushnotifications/services/pushnotifications.ts`]

| Tema | Detalle |
|---|---|
| Plugin | `@moodlehq/phonegap-plugin-push` (fork) -> FCM en Android e iOS (el token es FCM en ambas; **no** hay APNs directo). `Push.init({android:{sound,icon,...}, ios:{alert,badge,sound}})` (`:293-320`, `:604`) |
| Registro en Moodle | En `LOGIN` y al recibir el token (`registrationId`): `core_user_add_user_device` con `appid` (= `app_id` de `moodle.config.json`: `com.moodle.moodlemobile`), `name` = fabricante, `model`, **`platform` = `<plataforma>-fcm`** (`android-fcm`, `ios-fcm`), `version`, `pushid` (token FCM), `uuid` (id del dispositivo), `publickey` (`:331-350`, `:658-720`) |
| Clave pública E2E | Si el servidor tiene `core_user_update_user_device_public_key` (`wsAvailable`), la app envía la clave del plugin (sealed box) para que el servidor cifre el payload; si el dispositivo ya existe (`warningcode: existingkeyforthisuser`) actualiza la clave; si `devicedoesnotexist` borra el registro local y reintenta (`:724-780`) |
| Baja | `core_user_remove_user_device(appid, uuid)` al borrar la cuenta; si no hay red guarda un **desregistro pendiente** (con el token en secure storage) y lo reintenta (`:487-540`, `handlers/unregister-cron.ts`). Esta función se permite incluso con sesión caducada (`ALLOWED_LOGGEDOUT_WS`, `authenticated-site.ts:108`) |
| Re-registro | Cuando cambia el ajuste de sonido y a diario (`register-cron.ts:61`, 1 día) |
| Recepción | `onMessageReceived` (`:397`): resuelve la cuenta con `data.site` (id) o `data.siteurl`; si llega **con la app en primer plano** crea una **notificación local** (con estilo de mensajería en Android si `extrafeatures`); si el usuario la pulsó, `notificationClicked` navega |
| Clic | `CorePushNotificationsDelegate` elige entre *click handlers* por prioridad: `AddonMessagesPushClickHandler` (200; abre la conversación `convid` o el usuario `userfromid`), handlers de assign, quiz, forum, lesson, feedback, badges, competency, cursos (matrícula, solicitudes), y **`AddonNotificationsPushClickHandler`** (prioridad 0, *fallback*: marca leída, muestra `customdata.extendedtext` o abre `customdata.appurl` con `appurlopenin`) |
| Contadores | Insignia del icono = suma de contadores por addon y cuenta (`addon_pushnotifications_badge`); mensajes no leídos y notificaciones no leídas actualizan el badge |
| Analítica | Eventos `moodle_notification_open`/`dismiss` (opcional, `enableanalytics`) |

### 6.2 Servidor y contrato del payload [código servidor, `message/output/airnotifier/message_output_airnotifier.php`]

(Mecánica de envío, cifrado y AirNotifier: ver [[moodle-profundo-contrato-app-movil-api]] sección 5.)

- El servidor busca los dispositivos del usuario con `appid = $CFG->airnotifiermobileappname` y `enable=1` (`:111-120`); **`device` en la petición = `platform` registrada** (por eso la app envía `android-fcm`/`ios-fcm`, que el AirNotifier de Moodle HQ entiende).
- `$extra` es el mensaje entero menos `fullmessage*`: `site = md5(wwwroot + username)` (`:68,85`), **idéntico al `siteId` de la app** (`md5(siteUrl + username)`): así el cliente asocia la push con la cuenta correcta sin llamar al servidor. Además `notification` (1 = notificación, 0 = mensaje; la app lo lee como `notif` [no verificado el renombrado, probablemente por el plugin/AirNotifier]), `userfromid`, `userfromfullname`, `convid`, `moodlecomponent`, `name`, `smallmessage`, `contexturl`, `customdata`, `date`, `sitefullname`.
- Límite 4000 bytes (`:144-146`); limpieza del dispositivo si AirNotifier responde 404 "Unregistered token" (`:164-168`).
- Con cifrado, solo se envían cifrados (sealed box) `userfromfullname`, `userfromid`, `sitefullname`, `smallmessage`, `subject`, `contexturl` y se borran `customdata`, `usertoid`, `replyto*`, adjuntos... (`:182-215`): **la app debe volver a pedir los datos por API** cuando necesita el contenido que se omitió.

## 7. CONTRATO MÍNIMO propuesto para una API propia (app móvil / PWA)

Derivado de las 19 funciones "núcleo" y las ~270 obligatorias del inventario ([[moodle-profundo-app-movil-funciones-ws]]), con la nomenclatura REST propia. Equivalencia aproximada: **MVP ~65 endpoints**, **v2 ~60**.

### 7.1 Convenciones transversales (decidir antes de escribir endpoints)

| Tema | Propuesta | Origen en Moodle |
|---|---|---|
| Versionado | `/api/v1`; `GET /api/public/config` devuelve `apiVersion`, `minAppVersion`, `recommendedAppVersion`; HTTP **426** si el cliente es menor | `tool_mobile_minimumversion` (solo cliente) |
| Errores | `application/problem+json` con HTTP 4xx/5xx, `code` estable (p. ej. `token_expired`, `user_suspended`, `policy_not_accepted`, `password_change_required`, `profile_incomplete`, `forbidden`, `not_in_group`, `validation_failed`, `conflict`, `maintenance`) | `errorcode` en 200 |
| Auth | OAuth2/OIDC: access JWT 15-60 min + refresh rotativo y revocable por dispositivo; PKCE para SSO | `login/token.php`, `launch.php` |
| Capacidades | `GET /api/me` incluye `features[]` y `endpoints[]` habilitados, límites (`maxUploadBytes`, `quotaBytes`), `serverTime` | `get_site_info.functions/advancedfeatures` |
| Paginación | **Cursor**: `?limit=&cursor=` (por defecto `limit=20`), respuesta `{items, nextCursor}`; *offset* solo en listas pequeñas. Tamaños de página de la app oficial: mensajes 50, notificaciones 20, foro 10, entradas de data/glosario 25, participantes 50, búsqueda 10, workshop 10 | Moodle mezcla `limitfrom/limitnum`, `page/perpage` y `offset/limit` (+`nextoffset`): 21+38+12 usos en la app |
| Delta/sync | Todo listado acepta `?updatedSince=<epoch ms>` y devuelve `tombstones[]` (ids borrados); recursos con `ETag`/`version` (`If-None-Match`) | `core_course_check_updates` (solo "qué áreas cambiaron") |
| Concurrencia | `If-Match: <version>` en PUT/PATCH de borradores; **409** con el estado actual si no coincide | `onlinetimemodified`, `sequencecheck` |
| Idempotencia | Cabecera `Idempotency-Key` obligatoria en POST encolables offline (entrega, mensaje, respuesta, comentario) | Moodle no la tiene: reintenta y descarta por error |
| Lotes | `POST /api/batch` (hasta 10-20 sub-peticiones, respuesta por ítem) | `tool_mobile_call_external_functions` |
| Ficheros | `POST /api/files` -> `{uploadId}` (borrador, `Content-Length` máximo del usuario) y URLs de descarga **prefirmadas** de corta vida | `webservice/upload.php`, `pluginfile.php?token=` |
| Contenido enriquecido | Devolver HTML saneado + `format`; el texto original en `?raw=true` para edición | `moodlewssettingfilter` + `fetchOriginalToo` |
| Idioma | `Accept-Language` | `moodlewssettinglang` |
| Rate limit | `429` + `Retry-After` y que el cliente lo respete | `ws.ts:841` |

### 7.2 Fase 0 - arranque, identidad y dispositivo (obligatoria)

| Endpoint | Equivalente Moodle | Notas |
|---|---|---|
| `GET /public/config` | `tool_mobile_get_public_config` | Sin auth: nombre, logo, `loginType`, IdPs, `minAppVersion`, mantenimiento, soporte, idiomas |
| `POST /auth/token` (password) | `login/token.php` | Devuelve access + refresh |
| `POST /auth/refresh`, `POST /auth/logout` | (no existe; reconexión manual) | Rotación y revocación |
| `GET /auth/authorize` + `POST /auth/token` (code+PKCE) | `launch.php` + `moodlemobile://token=` | SSO con IdP; esquema/universal link |
| `POST /auth/password-reset`, `POST /auth/signup`, `POST /auth/resend-confirmation` | `core_auth_request_password_reset`, `auth_email_signup_user`, `core_auth_resend_confirmation_email` | Públicos |
| `GET /me` | `core_webservice_get_site_info` | Perfil + capacidades + límites |
| `GET /me/settings` | `tool_mobile_get_config` | Features deshabilitadas, menú personalizado, cierre de sesión forzado/automático, política de la app |
| `POST /devices`, `PUT /devices/{id}/public-key`, `DELETE /devices/{id}` | `core_user_add_user_device`, `..._update_user_device_public_key`, `..._remove_user_device` | `{platform: android-fcm\|ios-fcm\|web-push, pushToken, publicKey, appId, model}`; baja permitida con token caducado |
| `PUT /me/preferences`, `GET /me/preferences` | `core_user_get/update_user_preferences` | |
| `GET /me/policies`, `POST /me/policies/accept` | `core_user_agree_site_policy`, `tool_policy_*` | Bloquea con `code=policy_not_accepted` |
| `POST /batch` | `tool_mobile_call_external_functions` | |
| `GET /auth/magic-link` | `tool_mobile_get_autologin_key` | URL de un solo uso (60 s) para abrir contenido web |

### 7.3 Fase 1 - MVP del estudiante

| Dominio | Endpoints | Equivalente Moodle (función de la app) |
|---|---|---|
| **Cursos** | `GET /me/courses?classification=inprogress\|future\|past\|favourites\|hidden&search=` ; `GET /me/courses/recent` ; `PUT/DELETE /me/courses/{id}/favourite` ; `GET /courses/{id}` ; `GET /courses/{id}/contents` (secciones+módulos, `ETag`) ; `GET /courses/{id}/navigation` ; `GET /courses/{id}/participants` ; `GET /users/{id}` | `core_enrol_get_users_courses`, `core_course_get_enrolled_courses_by_timeline_classification`, `core_course_get_recent_courses`, `core_course_set_favourite_courses`, `core_course_get_courses_by_field`, `core_course_get_contents`, `core_course_get_user_navigation_options`, `core_enrol_get_enrolled_users`/`core_user_get_course_user_profiles`, `core_user_view_user_profile` |
| **Actividad (genérico)** | `GET /activities/{cmid}` (con `permissions`) ; `POST /activities/{cmid}/views` ; `GET /courses/{id}/updates?since=` | `core_course_get_course_module(_by_instance)`, `mod_*_get_*_access_information`, `mod_*_view_*`, `core_course_check_updates` |
| **Finalización** | `GET /courses/{id}/completion` ; `PUT /activities/{cmid}/completion` | `core_completion_get_activities_completion_status`, `..._update_activity_completion_status_manually` |
| **Recursos** | `GET /courses/{id}/resources` (page, url, folder, book, label, resource) ; `GET /files/{id}` presignado | `mod_resource/page/url/folder/book/label_get_*_by_courses` + `view_*` |
| **Tareas** | `GET /assignments/{id}` ; `GET /assignments/{id}/submission` ; `PUT /assignments/{id}/submission` (borrador, `If-Match`) ; `POST /assignments/{id}/submission/submit` ; `DELETE /assignments/{id}/submission` ; `GET /assignments/{id}/feedback` | `mod_assign_get_assignments`, `..._get_submission_status`, `..._save_submission`, `..._submit_for_grading`, `..._remove_submission`, `..._start_submission` |
| **Cuestionarios** | `GET /quizzes/{id}` (con `allowOffline`) ; `GET /quizzes/{id}/attempts` ; `POST /quizzes/{id}/attempts` ; `GET /attempts/{id}?page=` ; `PATCH /attempts/{id}/answers` (autoguardado, idempotente, con `sequenceCheck`) ; `POST /attempts/{id}/finish` ; `GET /attempts/{id}/review` | `mod_quiz_get_quizzes_by_courses`, `..._get_user_quiz_attempts`, `..._start_attempt`, `..._get_attempt_data`, `..._save_attempt`, `..._process_attempt`, `..._get_attempt_review`, `..._get_attempt_access_information`, `..._get_user_best_grade` |
| **Foros** | `GET /forums/{id}` ; `GET /forums/{id}/discussions?cursor=` ; `POST /forums/{id}/discussions` ; `GET /discussions/{id}/posts` ; `POST /discussions/{id}/posts` ; `PATCH/DELETE /posts/{id}` ; `PUT /discussions/{id}/read` | `mod_forum_get_forums_by_courses`, `..._get_forum_discussions`, `..._add_discussion`, `..._get_discussion_posts`, `..._add_discussion_post`, `..._update_discussion_post`, `..._delete_post`, `..._set_read_state` (5.3), `..._get_forum_access_information` |
| **Calificaciones** | `GET /me/grades` (por curso) ; `GET /courses/{id}/grades` ; `GET /courses/{id}/grades/{itemId}` | `gradereport_overview_get_course_grades`, `gradereport_user_get_grade_items`, `gradereport_user_get_access_information` |
| **Mensajería** | `GET /conversations?type=&cursor=` ; `GET /conversations/{id}/messages?cursor=` ; `POST /conversations/{id}/messages` ; `PUT /conversations/{id}/read` ; `GET /conversations/unread-counts` ; `POST /conversations` (directa) ; contactos/bloqueos (v2) | `core_message_get_conversations`, `..._get_conversation_messages`, `..._send_messages_to_conversation`, `..._send_instant_messages`, `..._mark_all_conversation_messages_as_read`, `..._get_conversation_counts`, `..._get_unread_conversation_counts` |
| **Notificaciones** | `GET /notifications?cursor=` ; `PUT /notifications/{id}/read` ; `PUT /notifications/read-all` ; `GET /notifications/unread-count` ; `GET/PUT /me/notification-preferences` | `core_message_get_messages` (tipo notificaciones), `..._mark_notification_read`, `..._mark_all_notifications_as_read`, `..._get_unread_notification_count`, `..._get_user_notification_preferences` |
| **Calendario** | `GET /calendar/events?from=&to=&courseId=` ; `GET /calendar/upcoming` ; `POST/PUT/DELETE /calendar/events` | `core_calendar_get_calendar_monthly_view`, `..._get_calendar_upcoming_view`, `..._get_action_events_by_timesort`, `..._submit_create_update_form`, `..._delete_calendar_events` |
| **Archivos** | `POST /files` (borrador) ; `GET /me/files` ; `DELETE /files/{id}` | `webservice/upload.php`, `core_user_get_private_files_info`, `core_files_get_files`, `core_files_delete_draft_files` |
| **Búsqueda** | `GET /courses/search?q=` ; `GET /search?q=` | `core_course_search_courses`, `core_search_get_results` |
| **Privacidad** | `GET/POST /me/data-requests` | `tool_dataprivacy_*` (requisito legal) |

### 7.4 Fase 2 (diferible)

Lección, workshop, SCORM, H5P (descarga de paquete + `xapi statements`), wiki, glosario, base de datos, feedback, choice, survey, LTI/BigBlueButton (URLs de unión), insignias, competencias, blog, notas privadas, comentarios/ratings/etiquetas, bloques del dashboard (`core_my_view_page`, `core_block_get_dashboard_blocks`), recordatorios, informes de H5P, xAPI, búsqueda global avanzada, calificar (rol docente: `mod_assign_save_grade(s)`, calificador, gestión de entregas), `GET /me/reports`.

### 7.5 Modelo offline recomendado

Resumen de lo que conviene copiar y lo que conviene mejorar respecto a la app oficial:

| Capa | Recomendación | Copiar de Moodle | Mejorar |
|---|---|---|---|
| **Caché de lectura** | IndexedDB (Dexie) o SQLite; clave = `método+URL+params`; TTL por tipo (7 min / 20 min / 1 h / 12 h), SWR y "caché de emergencia" ante error de red | Las 4 frecuencias y el x1.5 en datos móviles; invalidar por `component/componentId`; cachear también errores de permisos | Usar `ETag/If-None-Match` (304) en vez de comparar JSON; clave de usuario |
| **Delta** | `updatedSince` y `tombstones`; por actividad `GET /courses/{id}/updates?since=` devolviendo **áreas** cambiadas | Áreas (`configuration`, `contentfiles`, `questions`, `grades`...) y `since` por módulo, bloques de 10 | Devolver también los **datos** cambiados (no solo "hay cambios"); versionado de actividad |
| **Cola de acciones (outbox)** | Tabla local por usuario: `{id, tipo, recurso, baseVersion, payload, adjuntos, idempotencyKey, estado, intentos}`; reproducir en orden por recurso; 4xx = error definitivo (descartar y notificar), 5xx/red = reintento con *backoff* | Patrón "error de WS -> avisar; error de red -> guardar"; `blockOperation` mientras el usuario edita; **no sincronizar** el quiz que se está jugando | `Idempotency-Key` y `If-Match` en el protocolo; **conflicto visible** al usuario con copia local en vez de perderla; sync también en segundo plano (Background Sync/WorkManager) |
| **Cuestionarios offline** | Solo si el quiz lo permite (`allowOffline`), sin navegación secuencial; descargar intento + preguntas; guardar respuestas con `sequenceCheck` por pregunta; subir en bloque al terminar | Todo el modelo de `sequencecheck` y la política "descartar la respuesta incoherente con aviso" | Marca temporal de cada respuesta y envío incremental al recuperar conexión; fijar el tiempo límite con hora del servidor |
| **Entregas** | Borrador local con `baseVersion = timemodified`; adjuntos en cola de subida; al sincronizar: `409` si el servidor cambió | `onlinetimemodified` y "servidor gana" | Ofrecer "reaplicar" o "guardar como copia" |
| **Ficheros** | Almacén local con `fileId` estable (sin token/revisión), `revision`/`timemodified`, estados `notdownloaded/downloading/downloaded/outdated`, cola con prioridad, umbrales 2 MB / 20 MB(WiFi) | El modelo completo del filepool | URLs prefirmadas; límites de almacenamiento y limpieza LRU (la app no tiene LRU: borra por componente) |
| **Push** | `PushGateway` abstracto; FCM/APNs/Web Push; payload mínimo (`id`, `type`, `siteId`, `deepLink`) y la app descarga el contenido | `site = md5(...)` -> id de cuenta en el payload; registro/baja con reintento y baja permitida con token caducado; cierre de dispositivos que devuelven "unregistered" | No enviar contenido sensible; confirmar entrega |
| **PWA** | Service Worker (estrategia `stale-while-revalidate` para GET, `NetworkOnly`+cola para POST), IndexedDB | Los patrones de arriba | Cuidado: iOS limita Background Sync y cuota de almacenamiento |

## Lecciones para la nueva plataforma

1. **Modelo de lectura**: caché TTL + SWR + emergencia da el 80 % de la experiencia offline sin lógica por actividad. Implementar primero esto en el cliente (Next.js/PWA con SW + IndexedDB) y reservar el "offline de escritura" para cuestionarios, entregas, mensajes y respuestas de foro.
2. **Distinguir error definitivo de transitorio en el protocolo** (4xx vs 5xx/timeout): toda la política de offline de Moodle depende de `isWebServiceError`. En una API propia debe ser explícito y estable.
3. **Concurrencia optimista**: Moodle compara `timemodified`; mejor `version`/`ETag` por recurso y `409 Conflict` con el estado servidor (así el cliente puede mostrar "tu copia vs servidor" en vez de descartar en silencio).
4. **Quiz offline = contrato propio**: contador por pregunta (`sequencecheck`), intento ya cerrado, navegación libre, `allowOffline` explícito, preflight de aviso. Replicarlo exactamente; si no, descartar las respuestas que el servidor ya considera cerradas.
5. **Descubrimiento incremental** mejor que `check_updates`: Moodle solo devuelve nombres de áreas y obliga a bajar todo de nuevo. Con `updatedSince` y *tombstones* el cliente aplica diffs (menos datos en móvil).
6. **Idempotencia y reintentos**: Moodle reintenta sin clave de idempotencia (riesgo de duplicados al responder foro o mensaje tras un timeout). `Idempotency-Key` resuelve el problema; el servidor guarda la clave 24 h.
7. **Sync en segundo plano**: la app oficial solo sincroniza con la app abierta. Con Background Sync/WorkManager y push silencioso se mejora la fiabilidad de entregas y quizzes.
8. **Push**: el servidor identifica la cuenta por `md5(wwwroot+username)`; en la nueva plataforma usar el `userId`/`tenantId` real o un `accountRef` opaco, y permitir **varias cuentas por dispositivo**. Mantener la baja de dispositivo siempre permitida, aunque el token esté caducado.
9. **Dimensionar el contrato**: Fase 0 + MVP son ~65 endpoints REST; no hace falta replicar las ~270 funciones obligatorias, porque muchos pares `get_X_by_courses` + `view_X` + `get_X_access_information` se pliegan en recursos con `permissions` embebidos.
10. **Probar con la app oficial como contra-ejemplo**: el repositorio de la app trae suites Behat (`local_moodleappbehat`) que describen flujos reales; reutilizar los nombres de escenarios como casos de aceptación del nuevo cliente.

## Rutas clave en el código

| Ruta (relativa a `moodleapp/src/` salvo indicación) | Línea(s) | Contenido |
|---|---|---|
| `core/classes/sites/authenticated-site.ts` | 575-650, 657-830, 1090, 1150-1200, 1299-1353, 1600-1611 | Lectura con caché, emergencia, SWR, invalidación, frecuencias |
| `core/services/database/sites.ts` | 22-30, 86-170 | `sites_2`, `wscache_2`, `core_site_config`, `core_site_last_viewed` |
| `core/services/filepool.ts` | 67-200, 403-412, 987-1015, 2504-2521, 2926-2960 | Cola de descargas, umbrales, estado de paquetes, `isFileOutdated` |
| `core/services/database/filepool.ts` | 15-120 | Tablas `filepool_*` |
| `core/features/course/services/module-prefetch-delegate.ts` | 244-320, 1603-1650 | `core_course_check_updates`, bloques de 10, tipos |
| `core/features/course/services/log-helper.ts` | 134-300 | Cola de `view_*` |
| `core/classes/base-sync.ts` | 58, 95-250 | `syncInterval`, avisos, `isSyncNeeded`, `syncOnSites` |
| `core/services/sync.ts` | todo | Registro `sync`, `blockOperation` |
| `core/services/cron.ts` | 37-60, 100-250 | Intervalos, cola, WiFi, timeout |
| `addons/mod/assign/services/assign-sync.ts` | 150-420 | Sync de entregas (`onlinetimemodified`) |
| `addons/mod/assign/services/assign.ts` | 1006-1053 | `saveSubmission` offline |
| `addons/mod/quiz/services/quiz-sync.ts` | 250-480 | Sync de intentos y `sequencecheck` |
| `addons/mod/quiz/services/quiz.ts` | 1625-1630, 1759-1790, 1913-1945 | `isQuizOffline`, `processAttempt` online/offline |
| `addons/mod/quiz/pages/player/player.ts` | 366-380 | Bloqueo de sync y decisión offline |
| `addons/mod/quiz/accessrules/offlineattempts/services/handlers/offlineattempts.ts` | 30-90 | Preflight `confirmdatasaved` |
| `addons/mod/forum/services/forum-sync.ts` | 174-330, 577-615 | Sync de discusiones y adjuntos |
| `addons/mod/workshop/services/workshop-sync.ts` | 281-631 | Descartes por `timemodified` |
| `addons/mod/data/services/data-sync.ts` | 290-330 | Idem datos |
| `addons/mod/feedback/services/feedback-sync.ts` | 205-270 | Idem feedback |
| `core/features/pushnotifications/services/pushnotifications.ts` | 118-195, 331-350, 397-480, 487-545, 604-780 | Registro, recepción, baja, clave pública |
| `core/features/pushnotifications/services/handlers/{register,unregister}-cron.ts` | 61 | Re-registro diario |
| `addons/messages/services/handlers/push-click.ts`, `addons/notifications/services/handlers/push-click.ts` | 15-120; 35-100 | Clic de push |
| `moodle.config.json` | 7-10, 91-107 | Frecuencias de caché, cola WS |
| Servidor: `message/output/airnotifier/message_output_airnotifier.php` | 68-215 | Payload, plataforma, cifrado, límites |
| Servidor: `user/externallib.php` | 1281 | `add_user_device` |
| Servidor: `course/externallib.php` | 3504-3700 | `check_updates` |
| Servidor: `mod/*/lib.php` (`*_check_updates_since`) | - | 21 módulos |
