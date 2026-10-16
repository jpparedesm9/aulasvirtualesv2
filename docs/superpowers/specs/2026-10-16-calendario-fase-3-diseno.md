# Calendario de eventos, fase 3: vista de mes, asistencia, audiencia por cohorte y suscripción

Fecha: 2026-10-16 · Estado: spec para revisión · Parte de: [fase 1](2026-10-15-calendario-de-eventos-diseno.md) (ADR-0072) y [fase 2](2026-10-15-calendario-fase-2-recurrencia-diseno.md) (ADR-0074), ambas en producción · Referencia: el calendario de comunidad de Skool (vista de mes, «Going», eventos para un nivel o grupo) y la suscripción a calendarios externos por URL (`webcal://`).

## Intención

Con las fases 1 y 2, el docente agenda clases puntuales y recurrentes y el estudiante las ve como agenda. La fase 3 completa lo que tiene Skool y lo que la gente espera de un calendario:

- **Ver el mes de un vistazo** (la cuadrícula que el usuario echó en falta al compararnos con Skool).
- **Saber quién va**: el estudiante responde «Asistiré» o «No asistiré» y el docente ve cuántos y quiénes.
- **Agendar para un grupo**: una tutoría solo para la cohorte «Turno noche», no para todo el curso.
- **Tenerlo en su propio calendario**: un enlace que Google, Outlook o Apple Calendar refrescan solos, sin descargar `.ics` evento a evento.
- **Una portada bien encuadrada**: recortar la imagen al subirla.

**Éxito:** el estudiante abre el calendario en vista de mes y ve sus clases y entregas del mes; marca «Asistiré» en la clase del martes; el docente ve «12 asistirán, 3 no»; una tutoría para una cohorte no aparece a quien no es de ella; el estudiante pega su enlace en Google Calendar una vez y las clases nuevas le aparecen solas.

## Descomposición

Cuatro piezas independientes, cada una con su propio plan, su revisión y su despliegue, en este orden:

| Subproyecto | Qué | Backend | Migración | Por qué en este orden |
|---|---|---|---|---|
| **3A** | Vista de mes y recorte de portada | No | No | Lo más visible y barato; solo frontend. Incluye recortar la ruta del curso, que está a 2 KB de su presupuesto. |
| **3B** | Asistencia («Asistiré» / «No asistiré») | Sí | V34 | Lo más pedido tras la vista; independiente del resto. |
| **3C** | Audiencia por cohorte | Sí | V35 | Cambia quién ve cada evento: toca acceso, avisos y consultas. Antes que el feed, para que el feed nazca con la audiencia final. |
| **3D** | Suscripción al calendario (feed `.ics` por usuario) | Sí | V36 | La más delicada en seguridad (enlace secreto sin sesión); al final, sobre las reglas de visibilidad ya cerradas. |

## 3A — Vista de mes y recorte de portada

### Decisiones
| Tema | Decisión |
|---|---|
| Dónde | En la pestaña Calendario del curso y en `/calendar`. Un conmutador «Agenda / Mes» en la cabecera; la elección viaja en la URL (`?vista=mes`) junto al `?evento=` existente. Por defecto, Agenda (no cambia lo que ya se conoce). |
| Cuadrícula | 7 columnas que empiezan en **lunes**, 5 o 6 filas; días fuera del mes atenuados. Navegación «‹», «›» y «Hoy»; título «noviembre de 2026» en el idioma del usuario. Todos los días se calculan en la **zona del usuario**, como la agenda. |
| Contenido de un día | Hasta **3** entradas (hora + título del evento; las entregas con su estilo de «Entrega»), y «+N más» si hay más. El día de hoy, marcado. |
| Interacción | Clic en un evento: abre el diálogo de detalle existente (`?evento=ID`). Clic en un día (o «+N más»): debajo de la cuadrícula aparece la lista de ese día con las mismas tarjetas de la agenda. |
| Datos | Una sola consulta `GET /api/tenant/calendar?from&to` por mes visible, del lunes anterior al día 1 al domingo posterior al último (≤ 42 días, dentro del máximo de 92). Sin cambios en el backend. |
| Móvil (< 640 px) | Cuadrícula compacta: cada día muestra solo puntos (hasta 3) y el número; tocar un día muestra su lista debajo. |
| Accesibilidad | `role="grid"` con cabeceras de día; cada celda con nombre accesible completo («martes 3 de noviembre, 2 eventos»); flechas para moverse entre días, Inicio/Fin de semana, RePág/AvPág de mes; Intro abre la lista del día. |
| Presupuesto | La vista de mes se carga con `React.lazy` (como el diálogo de crear/editar), así no cuenta en la ruta. Además, 3A **recorta la ruta `/tenant/courses/[id]`** (hoy 323 KB frente a la excepción de 325) con lo ya anotado en el backlog: `ForumMarkdown` duplicado en los chunks del muro y del calendario y el panel de métodos con MEMBERSHIP; objetivo ≤ 315 KB para dejar margen a 3B. |
| Recorte de portada | Al elegir la imagen en el diálogo del evento, un paso de recorte con proporción fija **3:1**, la misma con que se muestra la portada en el detalle y en la vista previa: arrastrar para encuadrar y un control de zoom (también con teclado). Al aceptar se genera en el navegador (canvas) una imagen de como mucho 1600 px de ancho (WebP; JPEG si el navegador no lo codifica) y se sube esa; la original no sale del navegador. Sin librería nueva. Cancelar el recorte vuelve a «sin cambios». El backend no cambia (sigue validando tipo y tamaño). |

### Pruebas
Cuadrícula de un mes que empieza en domingo y de un febrero de 4 semanas exactas; zona del usuario distinta de la del navegador (`Asia/Tokyo` frente a UTC) con un evento a medianoche; «+N más»; navegación de mes y «Hoy»; teclado en la cuadrícula; `?vista=mes` al recargar; recorte: proporción 3:1 del resultado, tamaño máximo, cancelar, imagen más pequeña que el recorte. Presupuesto: `npm run build` con «✔ Presupuesto OK» y la ruta del curso ≤ 315 KB.

## 3B — Asistencia

### Decisiones
| Tema | Decisión |
|---|---|
| Respuestas | **Asistiré** (`GOING`) o **No asistiré** (`NOT_GOING`); sin «Tal vez», sin cupo ni lista de espera. Se puede cambiar o retirar la respuesta. |
| Quién responde | Cualquiera que **vea** el evento y sea de su audiencia (miembro con matrícula vigente del curso, o usuario de la institución si es de institución). Mientras el evento **no haya terminado**; después, la respuesta queda congelada (422 `EVENT_ATTENDANCE_CLOSED`). |
| Quién ve qué | Todos ven los totales («12 asistirán»). Solo quien puede editar el evento ve la **lista** (nombre y respuesta) y cuántos de la audiencia no han respondido. |
| Series | La respuesta es **por ocurrencia**. Al responder en una ocurrencia de una serie se ofrece «también para las siguientes de la serie» (`scope=ALL`: escribe la misma respuesta en todas las ocurrencias futuras de la serie que aún no hayan terminado). |
| Avisos | Ninguno nuevo: responder no avisa al docente (evita ruido). |
| Datos | Tabla `event_attendance` (`tenant_id`, `event_id` FK `event` ON DELETE CASCADE, `user_id` FK `app_user` ON DELETE CASCADE, `status`, `responded_at`; PK `(event_id, user_id)`), RLS forzada. Borrar el evento o la ocurrencia borra sus respuestas. Entra en el respaldo tras `event`. |
| API | `PUT /api/tenant/events/{id}/attendance?scope=THIS|ALL` con `{ "status": "GOING" | "NOT_GOING" }`; `DELETE` del mismo recurso para retirarla. `EventView` gana `attendance: { going, notGoing, mine }`. `GET /api/tenant/events/{id}/attendees` (solo editores): `{ going: [{id, name}], notGoing: [...], noResponse: n }`. |
| Rendimiento | En las listas (`/calendar`, `upcoming`) los totales y la respuesta propia se cargan en **una consulta por lista** (agregado por `event_id IN (...)`), no una por evento. |
| Frontend | En la tarjeta y en el detalle, dos botones de alternancia «Asistiré» / «No asistiré» (`aria-pressed`) con los totales; en el detalle, para editores, la lista de asistentes. |

### Pruebas
Responder, cambiar y retirar; 403 a quien no ve el evento; 422 tras terminar; totales correctos para todos y lista solo para editores; `scope=ALL` en una serie (solo futuras no terminadas); borrar una ocurrencia borra sus respuestas; respaldo con `event_attendance`; una consulta de agregado en el rango (sin N+1); migración V34 (RLS, PK, CHECK de `status`).

## 3C — Audiencia por cohorte

### Decisiones
| Tema | Decisión |
|---|---|
| Qué es | Un evento (o una serie) puede limitarse a **una cohorte** de la institución (las de V9: `cohort`, `cohort_member`). Sin cohorte, como hoy: todo el curso o toda la institución. |
| Quién lo ve | Evento de curso con cohorte: los miembros con matrícula vigente del curso **que además sean de la cohorte**. Evento de institución con cohorte: los miembros de la cohorte. Quien puede editar el evento lo ve siempre. |
| Dónde aplica | En `canSee`, en la consulta del calendario y de próximos eventos, en la audiencia de los avisos (creado, recordatorio, cancelado) y en la asistencia de 3B. Un único sitio decide la audiencia y todos lo usan. |
| Elegir la cohorte | En el diálogo, «Para: Todo el curso / Una cohorte [selector]». Las cohortes ofrecidas: en un curso, las que tienen al menos un miembro matriculado en él; en la institución, todas. El docente no necesita `cohort:view`: el calendario expone `GET /api/tenant/calendar/cohorts?courseId=` con id y nombre de las cohortes elegibles. |
| Series | La cohorte vive en la serie y se copia a sus ocurrencias; cambiarla con «Todos» la cambia en las futuras (es un cambio de contenido: no regenera). |
| Si se borra la cohorte | `cohort_id` pasa a nulo (`ON DELETE SET NULL`): el evento vuelve a verse en todo su ámbito. Se acepta porque la cohorte acota relevancia, no es un permiso de confidencialidad (los miembros del curso ya comparten el curso). Se documenta. |
| Cambios de miembros | La audiencia se calcula al consultar: entrar o salir de una cohorte cambia lo que se ve al momento. Los avisos ya enviados no se retiran. |
| Datos | `event.cohort_id` y `event_series.cohort_id` (FK `cohort` ON DELETE SET NULL), índice por `cohort_id`. La matrícula expone una interfaz pública nueva `Cohorts` (miembros de una cohorte; cohortes de un usuario; cohortes con miembros en un curso). |
| Frontend | El selector en el diálogo y una etiqueta con el nombre de la cohorte en la tarjeta y el detalle. |

### Pruebas
Un alumno del curso fuera de la cohorte no ve el evento (ni en la lista, ni por id: 404, ni en `.ics`, ni recibe avisos); uno dentro sí; el editor siempre; institución con cohorte; entrar en la cohorte lo hace visible; borrar la cohorte lo abre a todo el ámbito; serie con cohorte y cambio con «Todos»; elegibles por curso; migración V35.

## 3D — Suscripción al calendario

### Decisiones
| Tema | Decisión |
|---|---|
| Qué es | Cada usuario puede generar un **enlace secreto** de su calendario: `https://<institución>/api/public/calendar/feed/<token>.ics` (y su forma `webcal://`). Google Calendar, Outlook y Apple Calendar lo consultan solos cada cierto tiempo. |
| Contenido | Los eventos que **ese usuario ve** (mismas reglas que `/calendar`, incluida la cohorte de 3C), desde 30 días atrás hasta 180 días adelante, como mucho 500; cada evento con el mismo `VEVENT` que el `.ics` actual (`UID` estable, `SEQUENCE`). Sin entregas (siguen en la plataforma). `X-WR-CALNAME` con el nombre de la institución. |
| Token | 32 bytes aleatorios en base64url; en la base solo su **hash SHA-256**. Uno por usuario: generar uno nuevo invalida el anterior; también se puede **revocar**. Nunca se registra en logs. |
| Seguridad | Ruta pública (los calendarios externos no envían sesión), protegida por el token. La institución sale del host. Usuario suspendido o borrado ⇒ 404 (como un token inválido). Límite de peticiones por IP en el filtro existente. `Cache-Control: private, max-age=900`. La consulta corre «como ese usuario» en modo de solo lectura. El token **no** entra en el respaldo de la institución. |
| Dónde se gestiona | En `/calendar`, un botón «Suscribirse» abre un diálogo: el enlace con «Copiar», instrucciones breves para Google, Outlook y Apple, «Generar un enlace nuevo» (avisa de que el anterior deja de funcionar) y «Desactivar». |
| Datos | Tabla `calendar_feed` (`tenant_id`, `user_id` único FK `app_user` ON DELETE CASCADE, `token_hash` único, `created_at`, `last_used_at`), RLS forzada. La ruta pública ya resuelve la institución por el host (como el resto de `/api/public/**`), así que la búsqueda por hash corre bajo la RLS de esa institución: un token de otra institución no se encuentra. |
| API | `POST /api/tenant/calendar/feed` (crea o rota; devuelve el enlace una sola vez), `GET` (si existe y cuándo se usó; nunca el token), `DELETE` (desactivar). `GET /api/public/calendar/feed/{token}.ics`. |

### Pruebas
El feed devuelve solo lo que el usuario ve (cohorte incluida) y en la ventana; token rotado ⇒ el viejo da 404; revocado ⇒ 404; usuario suspendido ⇒ 404; otra institución (otro host) con el mismo token ⇒ 404; el hash, no el token, en la base; límite de peticiones; sin el token en logs; tope de 500; migración V36.

## Fuera de la fase 3
Cupo de asistentes y lista de espera, «Tal vez», avisos al docente por cada respuesta; audiencia por varios grupos a la vez o por grupos propios del curso; entregas dentro del feed; sincronización bidireccional con Google u Outlook (OAuth); vista de semana; arrastrar eventos en la cuadrícula para moverlos.

## Riesgos y preguntas abiertas
- **Presupuesto de la ruta del curso** (323/325 KB): 3A debe recortarla antes de que 3B añada los botones de asistencia a la tarjeta.
- **Borrar una cohorte abre sus eventos a todo el ámbito**: aceptado (ver 3C); si alguna institución usa cohortes como límite de confidencialidad, cambiar a `ON DELETE CASCADE` o bloquear el borrado.
- **El enlace del feed es un secreto en una URL**: quien lo tenga ve los eventos de ese usuario hasta que lo rote; por eso se puede rotar y desactivar, y el diálogo lo advierte.
- **Avisos en español en el bundle inglés**: heredado de las fases 1 y 2.
