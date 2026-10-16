---
tipo: guia
actualizado: 2026-10-15
tags: [decision, guia]
---

# Decisiones (ADR)

Cada decisión relevante es un archivo `decisions/NNNN-titulo.md` con este formato:

```markdown
---
tipo: adr
estado: propuesta   # propuesta | aceptada | rechazada | reemplazada
fecha: YYYY-MM-DD
tags: [decision]
---

# ADR-NNNN: <título>

## Contexto
## Decisión
## Consecuencias
```

`dashboard.base` agrupa los ADR por `estado`.

## Últimas decisiones
- [[0028-video-s3-por-defecto-bunny-con-permiso]] — vídeo en S3 por defecto; Bunny solo con permiso (aceptada, 2026-10-08)
- [[0029-feedback-de-navegacion-sin-loading-tsx]] — navegación sin `loading.tsx` y datos en paralelo con `/me` (aceptada, 2026-10-09)
- [[0030-portada-por-bloques-json-validado]] — portada editable como bloques de JSON validado, sin HTML/CSS de usuario (aceptada, 2026-10-09)
- [[0031-modo-mantenimiento-por-institucion]] — mantenimiento por institución con bypass por permiso, 503 en la API y retención de plataforma (aceptada, 2026-10-09)
- [[0039-foro-motor-con-espacios]] — módulo `forum` con espacios (`forum_space`), no un módulo solo de comunidad ni un motor genérico (aceptada, 2026-10-12)
- [[0040-lectura-por-marca-de-agua]] — «no leído» con una marca de agua por tema (`forum_read`) y `last_activity_by` (aceptada, 2026-10-12)
- [[0041-moderacion-posterior]] — moderación posterior con lápidas; el autor no borra mientras haya contenido oculto; título oculto con la raíz (aceptada, 2026-10-12)
- [[0042-motor-del-foro-por-espacio-y-actividad]] — foro como actividad: `forum_space.kind` `ACTIVITY`, `forum_activity`, rutas duales, políticas, `close_at`/`due_at`, respuesta aceptada y avisos (aceptada, 2026-10-12)
- [[0043-responde-primero-filtro-de-lectura]] — «responde primero» con un único predicado de lectura solo en SQL (aceptada, 2026-10-12)
- [[0044-informe-de-participacion-y-csv]] — informe de participación sin filtro, acceso por `requireView` y CSV endurecido (aceptada, 2026-10-12)
- [[0045-invariantes-del-ciclo-de-vida-de-la-actividad]] — consigna no borrable, fechas pasadas ya avisadas, respuesta aceptada condicionada a la opción y estado `CLOSED` sin escritura (aceptada, 2026-10-12)
- [[0046-insignias-por-eventos-del-foro]] — insignias privadas del foro por eventos públicos, concedidas en una cola acotada tras el commit, sin ciclo `forum`↔`gamification` (aceptada, 2026-10-12)
- [[0047-comentarios-de-video-sobre-el-motor-del-foro]] — comentarios anclados a un segundo del vídeo S3 sobre el motor del foro: espacio `VIDEO`, `forum_video` diferido, título `m:ss`, orden y cursor propios, enlace `?item=&t=` (aceptada, 2026-10-13)
- [[0048-busqueda-semantica-del-foro-sin-pgvector]] — búsqueda por significado del foro con columna `real[]` y producto escalar en SQL en lugar de `pgvector`, indexado por trabajo programado, visibilidad compartida con la de palabras, estados `OK`/`NOT_READY`/`UNAVAILABLE` y cupo por persona (aceptada, 2026-10-13; rama pendiente de fusión)
- [[0049-foro-modal-de-tema-y-caja-de-comentario-estilo-skool]] — el tema se abre en un diálogo sobre la lista (`?tema=`) y la caja de comentario es una píldora con íconos (`Composer`) en lugar del editor Markdown; backend sin cambios (aceptada, 2026-10-13)
- [[0050-progreso-del-estudiante-latido-y-servidor]] — el cliente envía latidos y el servidor decide el completado al 90 % (`item_progress`, V23); puerto `ProgressRecorder` para evitar el ciclo `material` ↔ `forum`; porcentaje en Participantes (aceptada, 2026-10-13)
- [[0053-aula-del-estudiante-ruta-propia]] — aula a pantalla completa en `/courses/{id}/learn` con modo foco, portada de Contenido, sin pestañas por ahora y visor antiguo retirado; ítem inicial latcheado (aceptada, 2026-10-13)
- [[0056-tareas-actividad-assignment]] — tarea como actividad del curso sobre el patrón del foro: `ItemKind.ASSIGNMENT`, evento `ItemDeleting` previo a la cascada, un intento reemplazable hasta calificar, ventana autoritativa del servidor, entregas fuera de los respaldos (aceptada, 2026-10-13; rama `feat/tareas` sin fusionar)
- [[0057-endurecimiento-tras-revision-de-seguridad]] — decisiones tras la revisión de seguridad: coste de hash acotado y validado al restaurar, GUID de Bunny canónico en todo uso, freno de login del superadministrador con direcciones reconocidas (`V26`), correo crítico en carril propio sin cuotas, importación de matrícula con cuerpo acotado (aceptada, 2026-10-13)
- [[0058-portada-por-tema-y-portada-de-ejemplo]] — portada con composición propia por tema (héroe, arte SVG de relleno, formas), bloques `stats`/`programs`/`split`/`testimonials`, portada de ejemplo completa como portada por defecto y punto de partida del editor, excepción de bundle de 310 KB para el editor (propuesta, 2026-10-14)
- [[0059-correo-html-con-plantilla-comun]] — todos los correos (cuenta, institución, avisos y prueba) salen en HTML con una plantilla común `EmailLayout` más su versión en texto plano; estilo neutro, todo escapado (aceptada, 2026-10-14)

Volver a [[00-index]].
- [[0049-foro-modal-de-tema-y-caja-de-comentario-estilo-skool]] — el tema se abre en un diálogo sobre la lista (`?tema=`) y la caja de comentario es una píldora con íconos (`Composer`) en lugar del editor Markdown; backend sin cambios (aceptada, 2026-10-13)
- [[0051-cloudflare-email-sending-por-defecto]] — Cloudflare Email Sending como proveedor de correo por defecto (Brevo alternativa), envío en paralelo por petición y reintentos acotados ante 429/5xx (aceptada, 2026-10-13)
- [[0052-bienvenida-con-enlace-y-aviso-de-cambio]] — las cuentas creadas por un administrador reciben bienvenida con enlace «crear contraseña» (7 días) y toda cuenta un aviso al cambiar su contraseña (aceptada, 2026-10-13)
- [[0055-navegacion-coherente-menu-agrupado]] — la marca siempre lleva a la portada, menú lateral con agrupadores plegables estilo Moodle (Administración › Institución/Personas/Cursos/Apariencia) y migas de pan como único «volver» en las subpáginas del curso (aceptada, 2026-10-13)
- [[0060-modelo-de-negocio-dos-modos-de-institucion]] — dos modos de institución: planes por tramo de usuarios (FREE ≤5, BASIC 20, STANDARD 50, PRO 100; mensual/anual −15 %) o COMMUNITY $20/mes sin tope con inscripción pública estilo Skool y comisión del 10 % al retirar; IA solo con plan pagado; cupones del superadmin (aceptada, 2026-10-14)
- [[0061-paypal-subscriptions-y-webhook]] — PayPal Subscriptions API sin SDK, webhook verificado e idempotente en la app pública, conciliación al volver y cada 6 h, cambio de plan sin prorrateo (nueva suscripción con `start_time` al fin del periodo), gracia de 7 días, derecho derivado `Entitlements` y tablas globales de cobros fuera del respaldo (aceptada, 2026-10-14)
- [[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]] — `Entitlements` como única puerta (derecho derivado, caché de 30 s, `inForce` según la fuente), SPI `identity.UserSlotGuard` con bloqueo asesor por institución y recuento fresco, salir de `SUSPENDED` consume plaza, puerta de IA en el consumidor (`NOT_IN_PLAN`) e indicador `app.billing.enforce-plan` (aceptada, 2026-10-14)
- [[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]] — una sola suscripción de PayPal viva por institución, bajas confirmadas (PayPal primero, local después), checkout 409 con cambio programado y 10/h por institución, repaso sin transacción externa bajo candado de sesión leyendo PayPal antes de vencer, reinicio de entorno y webhook verificado con el texto original (aceptada, 2026-10-14)
- [[0064-gateway-ia-multiproveedor-cadena-y-desborde]] — Anthropic como tercer proveedor, cadena de hasta 5 modelos por sección y desborde inmediato por cupo (sin pesos; espera no FIFO).
- [[0065-video-s3-entrega-por-el-borde]] — Worker `aulasvirtuales-media` con binding R2, token HMAC firmado por el backend y caché por trozos de 8 MiB sin token; `Assets.streamUrl` con apagado por defecto (GET prefirmado); informe de arranque y cortes solo a registro y Micrometer; latido de progreso a 30 s (aceptada, 2026-10-15)
- [[0066-video-s3-preparacion-en-el-navegador]] — el navegador del docente prepara el MP4 antes de subirlo a S3: `moov` al principio (`qt-faststart` sin `co64`), bloqueo de HEVC y códecs fuera de la lista, aviso de bitrate > 5 Mbps y duración enviada al completar; el analizador falla sin bloquear (aceptada, 2026-10-15)
- [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] — membresía mensual de toda la institución por PayPal Subscriptions, acceso por método de matrícula `MEMBERSHIP` sincronizado desde `enrollment`, libro mayor de solo añadir con retención de 7 días, alta pública con cuenta PENDING hasta aprobar o confirmar correo; el webhook llega por la SPI síncrona `billing.PayPalSubscriptionHandler` (sin `event_publication`) y la creación del plan de PayPal va bajo candado de sesión (aceptada, 2026-10-14)
- [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] — retiros que paga el superadmin a mano, comisión del 10 % congelada al solicitar, reserva del dinero al pedir (`WITHDRAWAL = −neto`, `COMMISSION = −comisión`, fechados en la época), un retiro abierto por institución y 5 al día, datos bancarios cifrados con `SecretBox`, lecturas en claro auditadas en `platform_audit` y `withdrawal_event` y capacidad `withdrawal:manage`; módulo `withdrawal`, V31 (aceptada, 2026-10-14; desviaciones al implementar en su sección final)
- [[0069-secretbox-cifrado-de-datos-de-otros-modulos]] — `settings.SecretBox` público sobre la clave maestra con AAD prefijado `secretbox:` y contexto por módulo; «sin clave» como error de dominio; débitos de retiro con `available_at` en la época; cambiar `SETTINGS_MASTER_KEY` deja ilegibles los datos cifrados (aceptada, 2026-10-14)
- [[0070-ficha-del-curso-estilo-skool-comunidad-como-portada]] — la comunidad es la pestaña por defecto de la ficha del curso (muro embebido, `/community` redirige a `?tab=community`), pestañas Comunidad | Aula | Participantes | Acerca de, menú «Gestionar» para métodos y ajustes, columna derecha `CourseRail` con portada, resumen, progreso y «Continuar en el aula»; excepción de bundle de la ruta a 310 KB (aceptada, 2026-10-15)
- [[0071-feed-de-la-comunidad-estilo-skool-pildora-chips-y-tarjeta]] — feed del muro al estilo de Skool: píldora «Escribe algo…» con avatar (botón que abre «Nuevo tema»), chips de categoría con `aria-pressed`, fijados con borde `status-warning`, tarjeta con «Nuevo comentario hace X», avatares de los últimos participantes y miniatura de la raíz; `TopicSummary` gana `participants` y `thumbnail` sin migración; la ruta queda en 309 KB (aceptada, 2026-10-15)
- [[0072-calendario-de-eventos-fase-1]] — calendario de eventos, fase 1: módulo `calendar` con la tabla `event` (V32), eventos de curso (`course:update`) y de institución (capability `event:manage`), lugar en línea o presencial, portada `EVENT_COVER` en la cuota, entregas de `assignment`/`forum` por `DeadlineSource`, avisos `event.created`/`reminder` (24 h)/`cancelled` tras el commit en `REQUIRES_NEW`, `.ics` y Google Calendar, zona horaria del usuario en toda la plataforma (`/me` + `next-intl`), pestaña Calendario, `/calendar` y widget del rail; diálogo de crear/editar con `React.lazy` (no se monta al cargar); la ficha queda en 319 KB con excepción a 325 (aceptada, 2026-10-15; desviaciones en su tabla)
- [[0073-autoservicio-de-idioma-y-zona-horaria]] — autoservicio de idioma y zona horaria: `PATCH /api/tenant/me/preferences` (solo `USER`, sin capability, mismas reglas que la ruta de administración: omitido sin cambio, blanco ⇒ UTC, no IANA o idioma ajeno ⇒ 422); el nombre sigue siendo del administrador; `/profile` con `PreferencesForm` (sugerencias IANA y «Usar la de este dispositivo») para quien no tiene `users:manage`; el aviso de UTC del calendario sale a todos (fuera `canEditProfile`) ; ajustes del mismo día: idioma validado contra los de la institución, errores con `errors[].field`, sugerencias IANA solo tras hidratar en `TimezoneField` (también en el formulario del administrador), cookie de idioma solo si cambió y UTC elegido guardado como `Etc/UTC` (aceptada, 2026-10-15)
- [[0074-calendario-fase-2-eventos-que-se-repiten]] — calendario fase 2: eventos que se repiten como ocurrencias materializadas (tabla `event_series`, V33; `event.series_id`, `series_date`, `detached`), reglas diaria, semanal (días elegidos) y mensual con intervalo 1–4 y fin por fecha o por número de veces (máx. 100 y 366 días), hora de pared en la zona del evento, alcance `scope=THIS|ALL` al editar y borrar (desprender, desplazar la hora conservando ids o regenerar desde el ancla), hueco por día local (`series_date`, `excluded_dates`), «tras N veces» contado desde el ancla al regenerar, un solo aviso al crear la serie y `.ics?scope=ALL`; `count` pasado de 366 días ⇒ 422 y 409 si el día ancla nuevo lo ocupa una fila que se queda; ficha del curso en 323/325 KB (aceptada, 2026-10-15; desviaciones en su tabla)
- [[0075-calendario-fase-3a-vista-de-mes-y-recorte]] — calendario fase 3A (solo frontend, sin migración): vista de mes con cuadrícula accesible (lunes primero, zona del usuario, «+N más», lista del día, foco itinerante) y conmutador Agenda/Mes con `?vista=mes`, recorte de portada 3:1 en el navegador (canvas, WebP o JPEG, ≤ 1600 px; la spec decía 16:9 y se corrigió) y recorte de la ruta `/tenant/courses/[id]` de 323 a 312 KB (excepción 325 → 315; 313 KB con la vista de mes y el recortador) difiriendo diálogos con `React.lazy` (aceptada, 2026-10-16)
- [[0076-calendario-fase-3b-asistencia]] — calendario fase 3B (V34): «Asistiré» / «No asistiré» por ocurrencia (`event_attendance` con RLS forzada, FK en cascada y en el respaldo tras `event`), `PUT`/`DELETE` `/api/tenant/events/{id}/attendance?scope=THIS|ALL` y lista solo para editores (`/attendees`), totales y respuesta propia en una consulta por lista, solo mientras el evento no termine (422 `EVENT_ATTENDANCE_CLOSED`); desviaciones de la spec: 404 a quien no ve el evento, `canRespond`, `scope` en `DELETE`, regenerar una serie pierde las respuestas de las ocurrencias regeneradas; `/tenant/courses/[id]` en 314 KB frente a 315 (1 KB de margen) con la lista de asistentes en `React.lazy` (aceptada, 2026-10-16)
