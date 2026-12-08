# Reuniones con Nexora en lugar de RealtimeKit (diseño 3)

Fecha: 2026-12-06. Estado: **aprobado por el usuario el 2026-12-06** (con el tope de personas por sala configurable por el operador, §4.9). Plan: `docs/superpowers/plans/2026-12-06-reuniones-con-nexora.md`.

Quién lo pidió y por qué: el usuario (2026-12-04, ADR 0019 de ComputeHub) decidió que AulasVirtuales deje de usar Cloudflare RealtimeKit (0,002 USD por minuto-participante) y use **Nexora**, la videoconferencia propia sobre el SFU de Cloudflare, que ComputeHub ofrece como servicio «Reuniones» (0,001 USD por minuto-participante, precio fijado en staging). Decisión del 2026-12-06: **primero clases en vivo sin grabar**; la grabación llega con el diseño 4 de Nexora.

Contexto verificado (2026-12-06):

- Las reuniones de RealtimeKit están en `main` y desplegadas desde 2026-11-04 con el interruptor `tenant_quota.meetings_enabled` **apagado en todas las instituciones**; nada se ha probado contra RealtimeKit real ([[0095-reuniones-realtimekit-grabadas-a-r2]]). No hay usuarios que migrar.
- Nexora está desplegado **solo en staging** (`nexora-staging.kiwikoders.com`), conectado al hub de staging, con una reunión real de 2 personas. Producción de Nexora y del hub **no existen** (claves nuevas por decidir). Sin verificar en Nexora: 100 personas, cámara real, Safari, Firefox, iOS y Android, el cobro en el hub tras los crones y la prueba de corte.
- Referencias: `Nexora/docs/integracion.md`, `Nexora/docs/api.md`; en ComputeHub `memory/tasks/0065-abrir-reuniones-en-staging-y-poner-secretos.md`.

## 1. Objetivos

1. Un evento ONLINE con «Reunión en la plataforma» puede usar Nexora: el backend crea la reunión, emite el token de cada persona y la sala se muestra con `<nexora-meeting>`.
2. Los minutos de reunión de cada institución se miden con los datos de Nexora y alimentan el mismo cupo (`UsageMeter.addMeetingMinutes`, ADR 0101).
3. El superadmin conecta Nexora pegando **solo la clave `nx_`**, como hoy conecta el servicio de vídeo.
4. RealtimeKit sigue funcionando para los eventos que ya lo usan y para los que necesiten grabar, hasta que exista la grabación de Nexora.
5. La activación es por institución, empezando por `testing`.

## 2. No objetivos

- **Grabación de reuniones Nexora** (diseño 4 de Nexora: el pipeline de R2, importación y publicación automática, ADR 0099, solo aplica a RealtimeKit por ahora).
- Borrar el código de RealtimeKit, su página de ajustes o sus dependencias (queda para cuando la grabación esté resuelta).
- Cambiar Nexora, el hub o su contrato. Si falta algo en Nexora, se anota en su backlog, no se resuelve aquí (el tope de personas configurable, §4.9, es la única dependencia conocida).
- Cambiar la asistencia de certificados: sigue contando a quien **entró** (token emitido), como hoy.
- Producción: este diseño no abre Nexora ni el hub de producción; eso lo aprueba el usuario paso a paso.

## 3. Enfoques considerados

| | Qué es | Contra |
|---|---|---|
| A | Sustituir RealtimeKit de golpe (borrar el cliente y poner Nexora) | Pierde la grabación sin alternativa; sin vuelta atrás si Nexora falla en móviles o Safari (sin verificar) |
| **B (elegido)** | **Proveedor por evento**: `event.meeting_provider` admite `NEXORA` además de `REALTIMEKIT`; un proveedor por defecto de la plataforma y un anulador por institución | Dos clientes conviven un tiempo; hay que mantener ambos caminos de entrada |
| C | Un interruptor global de proveedor | No permite probar en `testing` sin afectar a todas las instituciones |

Se elige B: la columna ya existe con ese propósito, permite empezar por `testing` y vuelve atrás cambiando un valor.

## 4. Diseño

### 4.1 Datos (migración `V66`, aditiva)

- `event.meeting_provider`: el `CHECK` pasa a `IN ('REALTIMEKIT','NEXORA')`.
- `event.meeting_ref text` (nuevo): id de la reunión en Nexora (`mtg_…`, **no es uuid**). Para un evento `NEXORA`, `event.meeting_id` (uuid) vale **el id del propio evento**: es la clave propia de AulasVirtuales («este evento ya tiene reunión»), con la que siguen funcionando `setLive`, `liveByMeeting`, `claimLive`, `clearMeeting` y `event_meeting_join` sin tocar `EventStore.Row`; el id real de Nexora vive solo en `meeting_ref`, que se lee y escribe con métodos propios del almacén. `CHECK`: `meeting_ref IS NULL OR meeting_provider = 'NEXORA'`. Índice único parcial sobre `meeting_ref`. `clearMeeting` también pone `meeting_ref` a `NULL`.
- `tenant_quota.meetings_provider text NULL` (`NULL` = el de la plataforma; valores `REALTIMEKIT`, `NEXORA`).
- `event_meeting_session (tenant_id, session_id text, event_id, minutes int, created_at, PK (session_id))` con RLS (`tenant_isolation`): una fila por sesión de Nexora ya medida; da idempotencia a la medición (§4.5). Registrarla en `RlsInvariantTest` y decidir si entra al respaldo (como `event_meeting_join`, fuera).
- `event_meeting_join` **no cambia**: para eventos Nexora guarda `meeting_id = event.id` (un evento tiene una sola reunión de Nexora, mismo grano). *Si falla:* si tras cambiar la hora se crea otra reunión Nexora para el mismo evento, las entradas anteriores siguen contando como «entró» (`ON CONFLICT DO NOTHING`): es inofensivo.
- `event_tenant_by_meeting` no se usa con Nexora: el webhook lleva `metadata = tenantId/eventId` (§4.4).

### 4.2 Cliente de Nexora (paquete `calendar/internal/nexora`)

Sin SDK (no existe en Java): un `RestClient` con las llamadas de `Nexora/docs/api.md`. Como `RealtimeKitClient`, sus excepciones solo llevan el motivo corto y el estado HTTP, nunca cuerpos ni tokens.

| Llamada | Uso |
|---|---|
| `POST /v1/meetings` | Crear la reunión (§4.3) |
| `POST /v1/meetings/{id}/participants` | Token de una persona |
| `GET /v1/meetings/{id}` y `GET …/sessions` | Reconciliar avisos perdidos (§4.5) |
| `POST /v1/meetings/{id}/end` y `DELETE` | Cerrar al cambiar hora o duración, y al borrar el evento |
| `GET /v1/key` | «Probar conexión»: `200 {"ok":true,"service":"meetings"}`; los `402/403/429` del inquilino se nombran |
| `GET /v1/integration` y `POST /v1/integration/connect` | Registrar la URL del webhook y recoger el secreto |

Errores de ComputeHub (mismo criterio que el ADR 0146 del vídeo): `402 TENANT_SUSPENDED`, `403 SERVICE_DISABLED` y `429`/presupuesto se convierten en códigos propios (`MEETING_SERVICE_SUSPENDED`, `MEETING_SERVICE_DISABLED`, `MEETING_SERVICE_BUDGET_EXCEEDED`) y la sala los muestra con texto propio, distintos de `MEETING_PROVIDER_ERROR`.

### 4.3 Entrada (`MeetingService.join`)

Se conserva el orden de comprobaciones, la ventana (15 min antes → fin + 2 h), `ensureMeeting` con el bloqueo de la fila del evento (`POST /v1/meetings` no es idempotente) y la entrada registrada para minutos y asistencia. Se extrae una interfaz pequeña (`MeetingBackend`: crear reunión, emitir token, terminar) con dos implementaciones; `MeetingService` elige por `event.meeting_provider`.

| Dato de AulasVirtuales | Campo de Nexora |
|---|---|
| título del evento | `title` |
| `tenantId/eventId` | `metadata` (≤ 512; vuelve en los webhooks) |
| ¿puede editar el evento? | `role`: `host` o `participant` |
| id del usuario | `externalId` |
| nombre visible (o «Participante») | `name` |
| fin de la ventana (fin del evento + 2 h) | `expiresAt` (≤ 7 días) |
| tamaño | **no se envía `maxParticipants`**: Nexora aplica el tope de la institución (100 por defecto; el operador lo sube en Nexora, §4.9) |
| perfil de medios | `mediaProfile`: `classroom` por defecto (`CALENDAR_NEXORA_MEDIA_PROFILE`; añadido el 2026-12-08, ADR-0152). Si Nexora lo rechaza con `400 VALIDATION_ERROR`, la reunión se crea sin perfil |
| permisos | **no se envía `permissions`**: el valor por defecto de Nexora ya deja `canShareScreen` apagado para participantes y el resto encendido. Se fijan al crear: no se pueden cambiar después |

`MeetingJoin` gana `provider` y `serverUrl` (la dirección de Nexora); `recordingAllowed` es `false` con Nexora. Cambiar la hora o la duración de un evento con reunión Nexora la termina y la descarta, como hoy con RealtimeKit.

### 4.4 Webhook (`POST /api/webhooks/nexora`)

- La ruta se añade en los tres sitios donde hoy está la de RealtimeKit: `permitAll` y la exención de CSRF en `SecurityConfig`, y el límite de 300 por minuto por IP en `RateLimitFilter` (con su prueba en `RateLimitFilterTest`). La URL base pública del webhook sale de `APP_BASE_DOMAIN`, como la de RealtimeKit (`calendar.realtimekit.webhook-base-url` en `application.yml`).
- Público, autentica por firma: `Nexora-Signature: t=<seg>,v1=<HMAC-SHA256 hex de "t.cuerpo">`, con **el texto del secreto** como clave, sobre los bytes recibidos (tope de 256 KB como el de RealtimeKit), rechazando un `t` de más de 5 minutos. Se verifica con el vector de prueba de `Nexora/docs/api.md` («Firma»). `400` solo si la firma no vale o el cuerpo es inválido; `200` en lo demás.
- Sustituye al verificador RSA con refresco de claves: aquí hay un solo secreto compartido.
- El tenant y el evento salen de `metadata` (`tenantId/eventId`); se confirma que el evento existe en ese tenant, o se ignora el aviso con `200`. Para el estado «en curso» además `meeting_ref` debe coincidir con `data.meetingId`; **la medición de minutos no lo exige**: un `meeting.ended` tardío de una reunión que se descartó al cambiar la hora del evento igualmente se mide.
- `meeting.started` / `meeting.ended` actualizan «en curso» (`meeting_live_since`); `meeting.ended` mide minutos (§4.5). `participant.joined/left` se ignoran en esta versión.
- La entrega es **al menos una vez y sin orden**: la medición es idempotente por sesión (§4.5).

### 4.5 Medición de minutos

Con RealtimeKit se estima `duración × personas que entraron`. Con Nexora llega el dato real: `meeting.ended` trae `participantMinutes` (2 decimales) y `sessionId`. Se mide `ceil(participantMinutes)` con `UsageMeter.addMeetingMinutes`, tras insertar la sesión en `event_meeting_session` (si ya existe, no se mide otra vez). Si `meeting.ended` no llega: el barrido de `CalendarJobs` ya limpia eventos «en curso» pasada su duración + 2 h; para Nexora, antes de limpiar, consulta `GET /v1/meetings/{id}/sessions` y mide las sesiones cerradas que falten.

### 4.6 Ajustes y consola

- Claves nuevas `meetings.nexora.*` en `SettingKeys` / `SettingRegistry`: `api_key` (**secreta**, `nx_…`), `base_url` (opcional, «Avanzado»; por defecto la de Nexora de ese entorno; en local `http://localhost:8794`) y `webhook_secret` (**secreta**, no la escribe nadie: la rellena la conexión).
- Página `/console/settings/nexora` (copia de `settings/video-service/`): campo de la clave, «Probar conexión» (`GET /v1/key`), «Conectar» (registra `https://<host del API>/api/webhooks/nexora` con `POST /v1/integration/connect` y guarda el secreto).
- Una tarea cada 10 min vuelve a llamar a `connect` (idempotente; devuelve el secreto vigente) para recoger un secreto rotado desde ComputeHub, como la del servicio de vídeo.
- La clave `nx_` la crea el usuario en la consola de ComputeHub (proyecto de AulasVirtuales, servicio Reuniones) y **nunca pasa por el chat**.

### 4.7 Elección del proveedor

- Ajuste de plataforma `meetings.provider` (`REALTIMEKIT` por defecto, `NEXORA`), anulable por institución con `tenant_quota.meetings_provider`, editable junto a `meetings_enabled` en la consola (acción de auditoría `calendar.meetings.update`).
- El frontend deja de enviar `meetingProvider: 'REALTIMEKIT'` y envía `'PLATFORM'`; el backend lo resuelve al proveedor vigente de la institución. `'REALTIMEKIT'` sigue aceptándose.
- Asignar `NEXORA` exige Nexora conectada (`MEETINGS_NOT_CONFIGURED` si no).
- Cambiar el proveedor no toca eventos ya creados.

### 4.8 Frontend

- `/meet/[eventId]`: `rtk-meeting.tsx` queda para eventos `REALTIMEKIT`; un `nexora-meeting.tsx` nuevo carga `${serverUrl}/ui/v1/nexora-meeting.js` y pone `<nexora-meeting token locale>` en un contenedor de altura definida. Escucha `left`: `left`, `ended`, `kicked`, `suspended`, `replaced` y `error` llevan a la pantalla del evento con el texto de cada motivo (hoy el kit decide con `roomLeft`).
- No se cambia la `key` ni se mueve el elemento durante la clase (saldría de la reunión).
- CSP y `Permissions-Policy` solo en `/meet/*`: variable nueva `NEXORA_ORIGINS` (como `REALTIMEKIT_ORIGINS`, y se suma a la misma lista `realtimeOrigins` de `buildCsp`) que añade el host a `connect-src` con su gemela `wss://` (más `worker-src`/`media-src blob:` que esa lista ya concede). **`script-src` no cambia:** ya es `'nonce-…' 'strict-dynamic'`, así que el script de Nexora se carga con el nonce en su etiqueta. Sin `unsafe-inline` ni `style-src`; `img-src` no cambia (AulasVirtuales no envía `picture`).
- Presupuesto de bundle: la ruta de Nexora pesa ~39 KB frente a ~585 KB del kit; el límite de 840 KB de `/tenant/meet/[eventId]` no se toca hasta retirar RealtimeKit.
- Textos nuevos en `messages/es.json` y `en.json` (motivos de salida, errores del servicio de Nexora, página de ajustes).

### 4.9 Tope de personas por sala (decisión del usuario, 2026-12-06)

«Debería ser por defecto 100, pero si son más el operador debería poder configurarlo en Nexora.»

- **AulasVirtuales no configura nada**: crea la reunión sin `maxParticipants` y la sala admite lo que el operador haya fijado para el proyecto de AulasVirtuales en Nexora (100 mientras no lo cambie). No hay ajuste de tope en AV.
- **Dependencia en Nexora (no existe hoy):** el 100 está fijo en el esquema (`maxParticipants` con `.max(100)`, y 101 asientos en la sala). Hace falta un tope **por inquilino**, con 100 por defecto, que solo cambia el operador (por el contrato del hub, desde la consola de ComputeHub) y que pasa a ser el valor por defecto de `maxParticipants` al crear una reunión. Está anotado como tarea en el backlog de Nexora (`0017`); este diseño no la construye.
- **Hasta que exista**, AulasVirtuales funciona con 100 por sala. Una sala llena rechaza a la persona con `NOT_ALLOWED` (cierre `1008`) y el propio componente de Nexora muestra el aviso; AulasVirtuales no reintenta automáticamente.
- **Sin medir por encima de 100:** Nexora solo se ha probado hasta 3 personas en vivo. Antes de subir el tope de una institución hay que medir esa cifra (tarea `0003` de Nexora); el costo de SFU crece con ella.

## 5. Seguridad

- El token de participante solo viaja en la respuesta de `join` (sin registrar, sin guardar; `toString` enmascarado) y se pasa al elemento como atributo; no va a URL ni a almacenamiento.
- La clave `nx_` y el secreto del webhook se cifran como los demás ajustes secretos y no se registran.
- El navegador nunca llama a `/v1`: es de servidor a servidor y no envía CORS.
- Los webhooks son datos no confiables hasta verificar la firma; `metadata` solo se usa después de verificarla.

## 6. Pruebas (primero la prueba, después el código)

- `FakeNexora` en `src/test/.../support` (como `FakeRealtimeKit`): crear reunión, token, sesiones, `connect`, errores `402/403/429`.
- Backend: cliente, `MeetingService` con ambos proveedores, ventana y `MEETING_CLOSED`, interruptor y anulador por institución, webhook (firma válida e inválida, `t` viejo, metadata ajena, duplicado, evento desconocido), medición idempotente, barrido de avisos perdidos, `RlsInvariantTest` con la tabla nueva, migración `V66`.
- Frontend: sala Nexora (mock del elemento: `left` con cada motivo), selección del componente por proveedor, página de ajustes, `proxy.test.ts` y `csp` con `NEXORA_ORIGINS`.
- **Contra Nexora real (staging):** una reunión de 2 personas desde AulasVirtuales en local, comparando los minutos de AV con los de la consola de ComputeHub. Gasta SFU: la aprueba el usuario.

## 7. Orden y despliegue

1. Construir y probar en local contra el simulado (sin aprobaciones).
2. Prueba real contra Nexora de **staging** con una clave `nx_` del proyecto de AulasVirtuales en el hub de staging (aprobación del usuario).
3. Antes de activarlo a usuarios: en Nexora, el cobro verificado en «Uso y cobro», la prueba de corte, una sala con ~100 personas, y móviles y Safari.
4. Producción: depende del hub y de Nexora de producción (claves nuevas), que aún no existen; se aprueba paso a paso. Se despliega con la etiqueta `vX.Y.Z` y su `approve` (flujo de AulasVirtuales); `docs/deploy.md` gana una sección.
5. Activación: `testing` primero, después el resto.

## 8. Preguntas abiertas (del usuario)

- ~~¿Hay cursos con más de 100 personas?~~ Resuelta (§4.9): 100 por defecto y el operador puede subirlo en Nexora.
- ¿Los eventos sin grabación deben decir en la sala o en el evento que **no se graba**? (RealtimeKit mostraba el aviso de grabación.)

## 9. Lo que decidí yo (para revisar al leer)

1. Interfaz `MeetingBackend` con dos implementaciones, en vez de ramas dentro de `MeetingService`. *Si falla:* más código del necesario; se pliega al retirar RealtimeKit.
2. `meeting_ref text` nuevo en lugar de convertir `meeting_id` (los ids de Nexora no son uuid).
3. Medir con `participantMinutes` de `meeting.ended` y no con el recuento de entradas. *Si falla:* una sesión de 24 h con gente que no sale se mide completa (es lo que factura Nexora).
4. `event_meeting_join.meeting_id = event.id` para eventos Nexora.
5. La asistencia de certificados sigue contando la entrada (token) y no `participant.left`; afinarla con la asistencia real de Nexora queda como seguimiento.
6. `canShareScreen` apagado para participantes (valor por defecto de Nexora; el anfitrión puede todo).

## 10. Lo que queda al implementador

Nombre y número de la migración (siguiente libre tras `V65`), textos exactos, forma de la tarea de recogida del secreto, y cómo se presenta el motivo de salida en la pantalla del evento.
