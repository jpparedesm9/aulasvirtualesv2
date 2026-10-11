# Notificaciones (campana y correo inmediato) — diseño

Fecha: 2026-10-11 · Estado: diseño aprobado en conversación; spec pendiente de revisión · ADR previstos: [[0037-aviso-persistido-correo-derivado]], [[0038-sondeo-en-lugar-de-tiempo-real]] · Migración `V17__notifications.sql` · Plan: `docs/superpowers/plans/2026-10-11-notificaciones.md` (por escribir)

Base de código: `main` en `6b3dda8` (última migración: V16; módulo `mail` ya fusionado). Rama de trabajo: `feature/notificaciones`. Es el **proyecto 1 de 4** de la funcionalidad de foros: (1) notificaciones, (2) comunidad del curso, (3) foro académico, (4) IA y diferenciación. Esta spec **no incluye ninguna funcionalidad de foro**.

## 1. Problema y objetivo

La plataforma no tiene forma de avisar a un usuario de que algo le concierne. Ya existe el envío de correo (módulo `mail`, Brevo), pero ningún módulo tiene dónde registrar «este aviso es para esta persona» ni dónde ella pueda verlo, leerlo o silenciarlo. El foro (y, más adelante, tareas o calendario) lo necesita como pieza común.

**Objetivo.** Un módulo `notification` que ofrece a los demás módulos una API pequeña para avisar a usuarios y que da al usuario: una **campana** en la cabecera, una lista completa, **preferencias** por tipo de aviso y por curso, y **correo inmediato** cuando lo desee.

**No objetivos** (al backlog): resumen por correo (diario o semanal; el modelo queda preparado, ver `email_requested_at`), tiempo real por SSE o WebSocket, silenciar un hilo concreto (lo hará el foro), notificaciones push al móvil, avisos masivos redactados por un administrador, agrupación de avisos parecidos, combinaciones tipo+curso en las preferencias, y cualquier productor real de avisos (el primero será el foro).

## 2. Decisiones

| Tema | Decisión | Motivo |
|---|---|---|
| Fuente de verdad | El aviso es una **fila en la BD** (la campana); el correo es una entrega derivada y sin garantías | Decisión de producto: si un correo falla, no se envía; la campana no se pierde. Un resumen futuro solo lee filas |
| Cómo se publica | Llamada síncrona `Notifications.publish(...)` dentro de la transacción del productor | Las filas se revierten con el productor; contrato explícito y fácil de probar. Descartados: eventos en memoria (contrato implícito, sin tabla de eventos de Modulith) y bandeja de salida (contradice «sin cola duradera») |
| Modos de preferencia | Un modo por preferencia: `ALL` (campana + correo), `IN_APP` (solo campana), `NONE` | Evita «solo correo», que no tendría dónde releerse, y simplifica la pantalla |
| Precedencia | Obligatorio > curso > tipo > valor por defecto del tipo | Un anuncio del docente no se puede silenciar; silenciar un curso gana a un ajuste de tipo |
| Tipos | Los registra cada módulo productor (`NotificationTypes`); el módulo no conoce ninguno concreto | Sin dependencia de notificaciones hacia el foro |
| Textos | Se guardan código y parámetros; el texto se compone al leer (idioma de la petición) y al enviar el correo (idioma del destinatario) | Un cambio de idioma se aplica a los avisos ya recibidos |
| Actualización de la campana | Sondeo cada 60 s, pausado con la pestaña oculta | El BFF corre en Workers; simple y barato (ver §9) |
| Avisos masivos | Tope de correos inmediatos por `publish` (1500); el resto recibe solo campana | La cola de correo admite 2000 y drena ~40/s |
| Respaldo | Ambas tablas **fuera** del respaldo de la institución | Efímeras / re-derivables. Las preferencias vuelven a sus valores por defecto al restaurar |
| Aviso de prueba | Tipo `system.test` y botón para administradores | Sin productores hasta el foro, es la única forma de probar la cadena completa en producción |

## 3. Modelo de datos (`V17`)

Ambas tablas llevan `tenant_id`, RLS forzada por tenant y entran en `RlsInvariantTest.EXPECTED`.

**`notification`** — una fila por destinatario y aviso:
- `id uuid PK`, `tenant_id`, `user_id → app_user ON DELETE CASCADE`.
- `type text` (1–64 caracteres, código del tipo).
- `course_id uuid NULL → course ON DELETE CASCADE` (al borrar el curso desaparecen sus avisos).
- `actor_id uuid NULL → app_user ON DELETE SET NULL`.
- `params jsonb NOT NULL DEFAULT '[]'` con `CHECK` de que es un array de a lo sumo 5 elementos.
- `link text NULL` con `CHECK (link IS NULL OR (link LIKE '/%' AND link NOT LIKE '//%' AND length(link) <= 512))`: ruta interna, nunca un esquema.
- `created_at timestamptz DEFAULT now()`, `read_at timestamptz NULL`.
- `email_requested_at timestamptz NULL`: se marca al crear la fila cuando el destinatario tiene correo inmediato (modo `ALL`) **y** quedó dentro del tope. Los que quedaron fuera del tope, o los de un futuro modo resumen, la tienen vacía. No dice que el correo llegó, solo que se pidió.
- Índices: `(user_id, created_at DESC, id DESC)` para la lista; parcial `(user_id, created_at DESC) WHERE read_at IS NULL` para el contador; `(created_at)` para la retención; `(course_id) WHERE course_id IS NOT NULL` para la cascada.

**`notification_preference`** — solo excepciones:
- `id`, `tenant_id`, `user_id → app_user ON DELETE CASCADE`, `updated_at`.
- Exactamente un ámbito: `type text NULL` **o** `course_id uuid NULL → course ON DELETE CASCADE` (`CHECK ((type IS NULL) <> (course_id IS NULL))`).
- `mode text CHECK IN ('ALL','IN_APP','NONE')`.
- Únicos parciales: `(user_id, type) WHERE type IS NOT NULL` y `(user_id, course_id) WHERE course_id IS NOT NULL`. «Volver al valor por defecto» = borrar la fila.

**Resolución del modo** de un aviso para un destinatario:
1. Tipo obligatorio → su modo por defecto (que no puede ser `NONE`).
2. Si hay preferencia para el `course_id` del aviso → ese modo.
3. Si hay preferencia para el tipo → ese modo.
4. Modo por defecto del tipo.

`NONE` = no se crea fila. `IN_APP` = fila sin pedir correo. `ALL` = fila y correo inmediato (sujeto al tope).

## 4. API del módulo

Paquete público `cloud.aulasvirtuales.lms.notification`; el resto en `internal` y `internal.web` (límites Modulith verificados por `ModularityTest`).

- `enum NotificationMode { ALL, IN_APP, NONE }`.
- `record NotificationType(String code, NotificationMode defaultMode, boolean mandatory)`: el código cumple `^[a-z][a-z0-9_.-]{0,63}$`; un tipo obligatorio no puede tener `NONE` por defecto.
- `interface NotificationTypes { List<NotificationType> types(); }`: cada módulo productor aporta un `@Component` que la implementa. El módulo de notificaciones recoge todos; un código duplicado hace fallar el arranque.
- `record NotificationRequest(String type, Collection<UUID> recipients, UUID actorId, UUID courseId, List<String> params, String link)`.
- `interface Notifications { void publish(NotificationRequest request); }`.

**Claves de texto** (en `messages.properties` y `messages_en.properties`), por tipo: `notification.<código>.title`, `.body` (campana), `.email.subject`, `.email.body`, `.pref.label` y `.pref.description` (pantalla de preferencias). Los parámetros son posicionales (`{0}`, `{1}`…), como en `Messages.get(locale, clave, args…)`. Hay una clave común `notification.email.footer` con el enlace a las preferencias. Un **test de completitud** recorre todos los tipos registrados y comprueba que existen todas las claves en `es` y `en`.

**Tipo propio del módulo:** `system.test` (obligatorio, modo `ALL`), para el aviso de prueba.

## 5. Qué hace `publish`

Dentro de la transacción del llamador (si no hay ninguna abierta, abre la suya y envía los correos al terminar):

1. **Valida.** Tipo registrado, enlace con la forma de §3, a lo sumo 5 parámetros de a lo sumo 200 caracteres. Una violación lanza `IllegalArgumentException` (error de programación). Una lista de destinatarios vacía no hace nada.
2. **Filtra destinatarios:** quita al propio actor y los duplicados, y consulta `UserAccounts.findAllById` para descartar los que no estén `ACTIVE`; de ahí salen el correo y el idioma de cada uno.
3. **Resuelve el modo** de cada uno con **una sola consulta** de preferencias (los del usuario para ese tipo y ese curso).
4. **Inserta en lote** una fila por destinatario cuyo modo no sea `NONE`. Marca `email_requested_at` solo a los de modo `ALL` que caben en el tope `app.notifications.max-email-per-publish` (1500), en el orden recibido. Los que sobran tienen campana sin correo, y se deja un `WARN` con las cifras.
5. **Después del commit** (`afterCommit`), para cada fila con `email_requested_at`: compone asunto y cuerpo con las claves del tipo en el idioma del destinatario, añade el enlace absoluto `https://<host principal de su institución><link>` y el pie con el enlace a las preferencias, y lo entrega a `EmailSender` (envío asíncrono del módulo `mail`). Cada entrega captura su propia excepción y se registra con el destinatario enmascarado (`MaskedAddress`) (ver §13 a); un fallo no afecta a los demás ni al productor.

El host de la institución sale de la misma API de tenancy que usa `PasswordResetService`. Los correos son texto plano.

## 6. API HTTP (`/api/tenant/notifications`)

Para cualquier usuario autenticado de una institución (las cuentas de plataforma no tienen avisos). Todo se filtra por el usuario de la sesión; no hay parámetro de usuario; el aviso de otro usuario responde `404`.

| Método y ruta | Qué hace |
|---|---|
| `GET /` | Mis avisos, del más nuevo al más viejo. `limit` (defecto 20, máx. 50), `cursor` opaco (par `created_at`+`id`), `unread=true` opcional. Respuesta `{ items[], nextCursor }`. Cada ítem: `id`, `type`, `title`, `body` (compuestos con el idioma de la petición), `link`, `courseId`, `createdAt`, `read`. Un tipo desconocido (retirado) se muestra con un texto genérico |
| `GET /unread-count` | `{ count }` con tope 100 (`app.notifications.unread-cap`); la interfaz muestra «99+» |
| `POST /{id}/read`, `POST /read-all` | Marcar uno o todos como leídos (idempotente) |
| `GET /preferences` | `{ types[], courses[] }`: por tipo `code`, `label`, `description`, `mandatory`, `defaultMode`, `mode` efectivo; por curso silenciado `courseId` y `mode`. Los tipos internos `system.*` no se listan |
| `PUT /preferences/types/{code}` | Cuerpo `{ mode }` con `ALL`, `IN_APP`, `NONE` o `null` (borra la excepción). Tipo desconocido: `404`; obligatorio: `422` |
| `PUT /preferences/courses/{courseId}` | Igual. El curso debe existir en la institución (`404` si no) |
| `POST /test` | Solo con la capability `tenant:settings:manage`. Publica `system.test` al propio usuario y responde `204` |

## 7. Interfaz

- **Campana** en la cabecera del shell de institución, junto al selector de idioma (la del portal de plataforma no la lleva). `AppShell` recibe un hueco opcional. Botón con insignia de no leídos y etiqueta accesible («Avisos, 3 sin leer»). Abre un panel con los últimos 20, «Marcar todas como leídas» y un enlace a las preferencias. Pulsar un aviso lo marca como leído y navega a su enlace.
- **Sondeo:** el contador se pide cada 60 s, se pausa con la pestaña oculta y se refresca al volver a ella y al abrir el panel (constantes en un único módulo).
- **`/notifications`:** lista completa con «Cargar más» (un panel flotante no sirve a 375 px).
- **`/profile/notifications`:** una fila por tipo con un selector de tres modos (los obligatorios aparecen fijos como «Siempre»), debajo los cursos con selector para silenciarlos, y para administradores el botón «Enviar aviso de prueba». Los cambios se envían al instante con vuelta atrás y mensaje si fallan. Los nombres de curso los resuelve el frontend con la API de cursos que ya usa.
- Textos de interfaz en `es` y `en`; los textos de cada tipo vienen del backend. Accesibilidad verificada con la prueba automática.

## 8. Seguridad

- RLS forzada en ambas tablas; consultas siempre por `user_id` de la sesión; sin parámetros de usuario; `404` ante un `id` ajeno.
- `link` validado en la aplicación y por `CHECK`; `params` como texto plano con tope; la interfaz los escapa (React); el correo es texto plano.
- Los correos usan el host de la propia institución del destinatario.
- Registros de fallo con destinatario enmascarado (ver §13 a); nunca cuerpos ni parámetros.
- Borrado en cascada al borrar usuario o curso. Ambas tablas se añaden a la lista de **excluidas** de `BackupFlowTest` (su test de cobertura falla si una tabla con `tenant_id` no está registrada ni excluida).
- `POST /test` solo para administradores: no es un canal para enviar correo arbitrario (siempre va al propio usuario).

## 9. Retención, configuración y carga

Propiedades `app.notifications.*`: `retention` (90 días), `max-email-per-publish` (1500), `default-page-size` (20), `max-page-size` (50), `unread-cap` (100), `cleanup-delay` (24 h).

**Retención.** Una tarea periódica borra los avisos de más de `retention`, **institución por institución** (`TenantLookup.activeTenantIds()` + `TenantContext.runAs`, como `MaterialScheduler`), porque con la RLS forzada un `DELETE` sin tenant no ve filas. Se apaga con `app.scheduling.enabled=false`.

**Carga del sondeo.** Con 5000 usuarios conectados son unas 80 peticiones por segundo de una consulta acotada con índice parcial. Si creciera, el siguiente paso es SSE (ADR 0038 lo deja registrado).

**Avisos masivos.** Un `publish` a 5000 destinatarios inserta 5000 filas en lote (milisegundos a pocos cientos) y entrega 1500 correos; la cola de correo (2000) conserva 500 de margen para otros usos.

## 10. Pruebas

- **Unitarias:** precedencia de preferencias (incluidos obligatorios y curso sobre tipo), validación de enlace y parámetros, filtrado de actor, duplicados e inactivos, enmascarado (ver §13 a), registro de tipos (duplicado = fallo de arranque), completitud de claves `es`/`en`.
- **Integración (Testcontainers; tipos de prueba aportados por un `NotificationTypes` de test):** las filas se revierten con el productor; correo solo a quien corresponde, en su idioma y con enlace absoluto; desborde del tope (campana sin correo, `email_requested_at` vacío); aislamiento entre instituciones; `404` ante un aviso ajeno; paginación estable con empates de `created_at`; contador con tope; marcar leído; preferencias (obligatorio `422`, curso inexistente `404`, `null` borra la excepción, `system.*` no listado); retención por institución; `RlsInvariantTest`, `BackupFlowTest` y `ModularityTest`; flujos de contraseña y registro siguen en verde.
- **Frontend (Vitest):** campana (contador «99+», etiqueta accesible, abrir, marcar y navegar), pausa del sondeo con temporizadores simulados, lista con «Cargar más», preferencias (selectores, obligatorios fijos, vuelta atrás si falla, botón de prueba solo para administradores), accesibilidad, paridad `es`/`en`.
- **Antes de dar por terminado:** typecheck, lint, suites completas, control de bundle y revisión de código.

## 11. Despliegue y entrega

- Migración `V17__notifications.sql` aditiva: una versión anterior de la aplicación simplemente la ignora.
- `docs/deploy.md` §14 (qué hace, configuración, cómo probar con el aviso de prueba y el correo de Brevo), `infra/smoke-notifications.sh` (las rutas responden `401` sin sesión; con sesión de usuario, `GET /unread-count` y `GET /preferences` devuelven el formato esperado).
- ADR [[0037-aviso-persistido-correo-derivado]] y [[0038-sondeo-en-lugar-de-tiempo-real]]; actualización de `estado-actual`, `aprendizajes` y el índice en la memoria del proyecto.
- **Consecuencia visible:** hasta que exista el foro, la campana estará vacía salvo por el aviso de prueba. Es esperado.

## 12. Riesgos y puntos abiertos

- **Cola de correo compartida.** Un `publish` de 1500 correos ocupa gran parte de la cola de 2000; un pico simultáneo de otros correos (recuperaciones de contraseña) podría descartarse. Se mitiga con el tope; si se ve en producción, se baja el tope o se sube la capacidad de la cola.
- **Carga del sondeo** (§9) y su paso a SSE.
- **Preferencias fuera del respaldo:** tras restaurar una institución, los usuarios recuperan los valores por defecto. Aceptado.
- **Renombrar o retirar un tipo** deja filas con un código desconocido hasta que las limpia la retención; se muestran con un texto genérico.
- **Instancias múltiples:** nada de lo diseñado depende de estado en memoria (el sondeo y la retención son idempotentes), salvo la cola de correo, que ya es por instancia.
- **Dependencia de otras decisiones:** el agrupamiento de avisos parecidos (p. ej. diez respuestas en un hilo) y el modo resumen son del proyecto de la comunidad; este modelo los admite sin migrar.

## 13. Enmiendas durante la ejecución

Desviaciones decididas al implementar; donde difieren, mandan estas.

- **(a) Registros de fallo del correo:** llevan el id de usuario, el código del tipo y la clase de la excepción, **no** la dirección enmascarada (evita importar `mail.internal` y es más estricto con la privacidad). Enmienda el paso 5 de §5.
- **(b) `NotificationRequest.link`:** la aplicación rechaza además la barra invertida y los caracteres de control; el `CHECK` de la base queda como en §3.
- **(c) Inserción y cursor:** `NotificationStore.insertAll` usa un lote JDBC (`JdbcTemplate.batchUpdate`) y `Cursor` solo acepta años de 1 a 9999.
- **(d) `system.test`:** sus textos toman un único parámetro `{0}` (nombre visible) solo en `body` y `email.body`.
- **(e) Guard de clase:** `@PreAuthorize("hasRole('USER')")` excluye las cuentas de plataforma de `/api/tenant/notifications/**`; `POST /test` lo combina con la capacidad (`hasRole('USER') and @perm.has('tenant:settings:manage')`).
- **(f) Preferencias:** las filas de tipos y de cursos se deshabilitan mientras su petición está pendiente (sin carrera de actualización optimista).
- **(g) Lista y campana:** comparten estado mediante el evento del navegador `NOTIFICATIONS_CHANGED`.
- **(h) Bundle:** la campana subió la peor ruta de 291 KB a 297 KB (límite 300 KB); queda un margen de 3 KB, por lo que el shell no puede crecer más sin replantear el presupuesto.
