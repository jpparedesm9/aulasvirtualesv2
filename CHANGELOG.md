# Registro de cambios

Una línea por módulo y por etiqueta `vX.Y.Z` (reglas de versión y de migraciones en `CONTRIBUTING.md`). Lo más reciente
arriba. Lo que aún no tiene etiqueta va en «Sin publicar».

## Sin publicar

- backend: periodo académico (ADR-0109, **V49 `academic_period`, `additive`**; en la rama, aún sin fusionar ni desplegar): periodos con estado `PLANNED`/`ACTIVE`/`CLOSED` (`/api/tenant/periods`: lista, alta, `PATCH`, `PUT /{id}/status`, borrado) y permiso nuevo `period:manage` (solo MANAGER); periodo del curso (`PATCH /courses/{id}` con `periodId` o `clearPeriod`) y de la cohorte (informativo); filtro `GET /courses?period=current|all|none|<uuid>` (por defecto, periodos activos y cursos sin periodo); `CourseDto` y «Mis cursos» llevan `periodId` y `readOnly`, `CourseAccess` lleva `readOnly` y `canViewAsEditor`. **Al cerrar un periodo sus cursos quedan en solo lectura:** toda escritura (curso, matrículas, paralelos, métodos, material, tareas, foro, comentarios de vídeo, eventos del curso, grabaciones) responde 409 `COURSE_READ_ONLY` tras el permiso de siempre, también editar, mover, quitar del periodo o borrar el curso; las lecturas, la asistencia, las reuniones y la moderación siguen; las tareas automáticas (matrícula por cohorte y membresía, vencimientos, paralelos de destino, material programado, publicación de vídeos y grabaciones, recordatorios de tareas y eventos, avisos de actividades) saltan esos cursos y el primer repaso tras reabrir aplica lo pendiente. No se asigna un curso a un periodo cerrado (409 `PERIOD_CLOSED`), un periodo con cursos no se borra (409 `PERIOD_IN_USE`) y no se borra una cohorte conectada a un curso cerrado. El respaldo incluye los periodos (`docs/deploy.md` §40).
- frontend: pantalla «Periodos» (`/admin/periods`: crear, editar, activar, cerrar con la cuenta de cursos que pasan a solo lectura, reabrir y borrar uno sin cursos); selector de periodo en los Ajustes del curso y en el diálogo de la cohorte; filtro «Periodos activos» / «Todos los periodos» / «Sin periodo» / un periodo en la lista de cursos; sección «Anteriores» en «Mis cursos» y en el inicio; aviso «Periodo cerrado: este curso es de solo lectura» en el curso, las tareas, los paralelos, el foro y los comentarios de vídeo, con los controles de escritura desactivados (sin formulario de entrega, calificación desactivada) y la lectura del curso intacta para quien lo edita sin estar matriculado.
- backend: paralelos en el curso (ADR-0106 y ADR-0108, **V46 `assignment_grade`, V47 `course_groups`, V48 `event_group`, todas `additive`**, renumeradas al integrar `main`; aún sin desplegar): grupos del curso con modo «No separar» (`NONE`) / «Visibles» / «Separados» (`PUT /courses/{id}/groups/mode`), pertenencia con origen, paralelo al matricular, en métodos de matrícula y en el CSV, audiencia de eventos por paralelo y un docente asignado que solo ve y califica a los suyos; permiso nuevo `assignment:grade` (MANAGER, EDITING_TEACHER, TEACHER) y `group:manage` / `group:access_all`: «Profesor sin edición» (y todo rol personalizado de arquetipo TEACHER) **gana calificar y pierde entregar tareas**; un rol personalizado con `course:update` y un arquetipo distinto de MANAGER, EDITING_TEACHER o TEACHER **solo pierde calificar** (entregar nunca pudo: quien puede editar el curso tampoco entregaba); «Profesor» y el administrador no cambian (`docs/deploy.md` §39).
- backend (revisión final de paralelos): un docente restringido a sus paralelos no matricula, no edita matrículas, no da de baja, no importa (tampoco la vista previa) ni busca a quién matricular (403), con o sin campo de paralelo; fijar o quitar el paralelo de destino de un método exige además `group:manage` sin restricción; la lista de asistencia de un evento de todo el curso solo nombra y cuenta, para un restringido, a quienes ve; restaurar un respaldo de un esquema anterior concede a cada rol los permisos por defecto de su arquetipo que le falten y lo avisa en el informe (uno de la versión actual se restaura tal cual); quien deja de ser docente conserva un solo paralelo; matricular a varias personas sin paralelo es todo o nada; una docente restringida no se auto-matricula por un método con paralelo de destino (403).
- frontend (revisión final de paralelos): la lista de participantes no ofrece «Matricular», «Importar», «Editar matrícula» ni «Desmatricular» a un docente restringido y le muestra el aviso de la restricción; un curso sin paralelos no hace ninguna petición más.
- frontend: pantalla de paralelos en `/courses/{id}/groups` (desde «Gestionar»: crear, mover varios a la vez, selector de modo, aviso de docentes sin paralelo), columna y filtro «Paralelo» en participantes, entregas y participación, selector de paralelo al matricular y en los métodos, vista previa del CSV con paralelo, audiencia «Un paralelo» en eventos y el paralelo propio del estudiante.
- backend: el respaldo de la institución incluye el avance de los estudiantes y las entregas de tareas con su nota y sus archivos (estos, solo en respaldos «con archivos»); un paquete anterior se sigue restaurando. Sin migración.
- frontend: la pantalla de respaldos dice lo que el paquete incluye y lo que no (los mensajes del foro y las insignias siguen fuera).
- backend: cancelación de suscripciones (ADR-0107, **V45 `additive`**, renumerada desde V44 al integrar `main`; aún sin desplegar): la baja se registra antes de llamar a PayPal y, si PayPal falla, queda pendiente y se reintenta cada 10 minutos (`app.billing.cancel-retry-delay`); un cobro posterior a la baja se reembolsa solo y lo absorbe la plataforma; «mantener» crea una sucesora que cobra al fin del periodo; suspender un usuario o una institución corta los cobros; la institución cancela y reembolsa el último pago de un miembro; motivo y origen de cada baja. Un backend anterior se comporta mal con miembros que mantuvieron su suscripción o con cobros tardíos (`docs/deploy.md` §38).
- backend (revisión final de cancelación): el repaso de 6 h cancela el plan de toda institución suspendida que no tenga la baja pedida (también las ya suspendidas al desplegar, junto con sus membresías); toda fila que queda abierta porque PayPal no la canceló lleva su baja registrada, la reintenta el tic rápido y un cobro posterior se reembolsa como tardío; los totales del portal netan a cero los cobros tardíos de membresía reembolsados y la lista de pagos de la institución no los muestra; un 408 o 429 de PayPal cuenta como caída; el reembolso por la institución solo vale si la última venta pagó el periodo en curso.
- frontend: cancelar con motivo opcional y «Mantener mi suscripción» / «Mantener mi plan»; cancelar el cobro de un miembro con reembolso y suspender con aviso; estado de cobro por miembro y resumen de motivos; portal con «Bajas pendientes» y motivo de baja en el detalle de la institución; dos cobros tardíos de la misma suscripción ya no comparten clave de React en «Bajas pendientes».

## v2.1.0 (2026-11-10)

- backend: validación de contraste WCAG de los temas (rechaza con 422 solo los pares que empiezan a incumplir o empeoran; **V44 aditiva**: oscurece `fg.muted` y `fg.subtle` del tema `aurora` del catálogo); ajuste de plataforma `accessibility.contact_email` con `GET /api/public/accessibility` (anónimo, `no-store`) y `GET`/`PUT /api/platform/settings/accessibility`.
- frontend: modo de ahorro de datos por dispositivo (cookie `av_ds`, cabecera `Save-Data`): vídeo e imágenes pesadas a petición, sin precarga de enlaces y sondeos 5 veces más lentos; tablas apiladas en 14 vistas de la institución y ninguna ruta se desplaza en horizontal a 320 px; contorno de foco sólido, los diálogos devuelven el foco a quien los abrió, enlaces de salto en el aula y la sala; el editor de temas muestra la razón de contraste en vivo; declaración pública `/accesibilidad` por institución (tras desplegar hay que fijar el contacto en `/console/settings/accessibility`; sin él responde 404); proyecto `mobile` de Playwright y etiquetas WCAG 2.1 A/AA en axe (`make e2e-mobile`).

## v2.0.0 (2026-11-10)

- backend: cobros con dinero correcto (ADR-0104, **V43 `breaking`**: el backend anterior no puede asentar ventas ni reembolsos de membresía sobre V43, así que no hay rollback de imagen y la etiqueta sube la `X`; se despliega sin solapamiento de versiones y un fallo se corrige hacia adelante, `docs/deploy.md` §37). Cada cobro de membresía asienta la venta neta (`SALE`, `PROCESSOR_FEE`, `SALE_COMMISSION`) con la tarifa real de PayPal o una estimada (`billing.processor_fee_bp`, `billing.processor_fee_fixed_cents`) y la comisión del plan se cobra al vender; los retiros pasan a comisión 0 y aprobar revalida el saldo (409 `WITHDRAWAL_BALANCE_NEGATIVE`); reembolsos parciales y múltiples con `external_ref` y devolución proporcional de comisión (`COMMISSION_REFUND`); subir de plan acredita los días ya pagados (`GET /api/tenant/billing/checkout/preview`) y la suscripción nueva termina su primer periodo en el primer cobro; ajuste manual del libro mayor (`POST /api/platform/billing/tenants/{id}/ledger-adjustments`) con auditoría atómica; `billing.hold_days` por defecto 14. Tras desplegar, revisar en el portal `billing.hold_days` y `billing.withdrawal_commission_pct` (ahora comisión global por venta).
- frontend: ingresos de la institución por mes y por pago con bruto, tarifa, comisión y neto; «Recibes ≈ X por cobro» en la oferta de membresía; el diálogo de cambio de plan muestra el crédito y la fecha del primer cobro y decide si es subida con la vista previa del backend; pagos del portal con categoría de paquetes y comisión de la plataforma por venta; ajuste manual del libro mayor y aviso «no transfieras» en el detalle del retiro; textos «comisión por venta, más la tarifa del procesador».

## v1.2.0 (2026-11-06)

- backend: modelo de precios v2 (ADR-0101, V42 aditiva). Un solo eje de precio (usuarios activos al mes: entraron o se crearon en 30 días); planes con cupos mensuales de IA, reuniones, grabación, transcripción y vídeo, comisión por plan y dominio propio; venta de cursos en todos los planes; medición por institución y mes (`tenant_usage_month`) desde el gateway de IA, la búsqueda semántica, la búsqueda en vídeos, las reuniones (minutos × participantes al terminar), las grabaciones y la transcripción; créditos que no caducan y paquetes con PayPal Orders (`POST /api/tenant/billing/packs/{code}/checkout`, `/packs/return`, webhook `PAYMENT.CAPTURE.COMPLETED`); anual con meses gratis (`billing.annual_free_months`); `app.billing.enforce-quotas` (por defecto `false`: solo mide). Exención de cobros por institución desde el portal (ADR-0103, `PUT /api/platform/billing/tenants/{id}/exemption`) y créditos manuales. Planes STANDARD y COMMUNITY ocultos pero vigentes.
- frontend: «Plan y uso» con banda de exención, uso del mes (barras), paquetes con compra y retorno, planes con lo que incluyen y la comisión; portal con exención, uso, créditos regalados, cupos y comisión por plan y «meses gratis del anual»; sección pública de precios con la copia nueva, cupos por plan, paquetes y tres preguntas frecuentes; aviso en la sala cuando no quedan minutos de grabación.
- backend: cupones de invitación por correo (V41 aditiva: `billing_coupon.recipient_email`, `grant_days`, `sent_at`, `batch_id`). `POST /api/platform/billing/coupons/send` crea un cupón de un solo uso por correo y envía el código con enlace al registro; `POST /coupons/{id}/send` reenvía. Los cupones pueden durar N días (`grantDays`) en vez de un periodo. El registro público acepta `couponCode` y lo canjea al crear la institución (SPI `tenancy.RegistrationCoupons`, de mejor esfuerzo). ADR-0102.
- frontend: tarjeta «Enviar cupones por correo» y columnas Destinatario/Duración con reenvío en `/console/billing/coupons`; campo opcional «Duración (días)» en el cupón manual; el asistente de registro precarga `?cupon=` en el campo «Código de invitación» y la pantalla final confirma el plan activado.

## v1.1.8 (2026-11-05)

- frontend: en la vista de mes, el día elegido en el minicalendario se marca con borde y la vista baja hasta su lista. Sin cambios de backend: se publica solo en los Workers.

## v1.1.7 (2026-11-05)

- frontend: el calendario tiene columna lateral izquierda con «Nuevo evento», minicalendario (salta a cualquier día y sincroniza agenda y mes), filtros, «Suscribirse» y zona horaria; en móvil el minicalendario es un desplegable. La pestaña Calendario del curso ya no muestra la tarjeta del curso y usa todo el ancho. Sin cambios de backend: se publica solo en los Workers.

## v1.1.6 (2026-11-05)

- frontend: «Entrar a la reunión» abre la sala en una pestaña nueva (`target="_blank"`, `rel="noopener"`); sigue siendo una carga completa, así que la sala recibe su CSP. Sin cambios de backend: se publica solo en los Workers.

## v1.1.5 (2026-11-05)

- backend: la reunión ya no graba al empezar (`record_on_start` = false): solo se graba cuando el anfitrión pulsa «grabar» en la sala. Las reuniones ya creadas con grabación automática la conservan hasta que se cree otra (cambio de hora o de evento). Sin migraciones; solo backend.

## v1.1.4 (2026-11-05)

- backend: las grabaciones de reuniones se publican solas. Al quedar `READY`, si el evento tiene curso y unidad, la grabación se publica como vídeo en «Clases síncronas» de esa unidad, visible a los estudiantes de inmediato (`Materials.publishRecordingAsSystem`, sin usuario en sesión, ítem `PUBLISHED`). Si falla (cuota de vídeo, unidad borrada) queda `READY` para publicarla a mano. Sin migraciones; solo backend.

## v1.1.3 (2026-11-05)

- frontend: «Entrar a la reunión» es un enlace normal (carga completa) y no una navegación suave de Next: la sala recibe su CSP (orígenes de RealtimeKit) y el permiso de cámara y micrófono. Sin cambios de backend ni de migraciones: se publica solo en los Workers.

## v1.1.2 (2026-11-05)

- backend: la bandeja de grabaciones de RealtimeKit se lee, prueba y vacía con la clave R2 de la bandeja (ajustes), no con la del bucket principal; sin copia servidor-a-servidor con clave propia (streaming). Corrige «Probar conexión» (`inbox-unreachable`) y la importación de grabaciones. Sin migraciones; solo backend.

## v1.1.1 (2026-11-05)

- frontend: navegación del curso (ADR-0098). `/courses` es una sola lista con alternador «Mis cursos / Todos los cursos», búsqueda y categoría compartidas, sin cursos repetidos; la lista de unidades cambia de unidad sin recargar la página (Atrás funciona) y la página de la unidad gana «Unidad anterior» y «Siguiente unidad»; en el aula «Volver a {unidad}» lleva a la unidad del recurso, el título del curso a la rejilla y el índice enlaza a la página de cada unidad. Sin cambios de backend ni de migraciones: se publica solo en los Workers.

## v1.1.0 (2026-11-05)

- backend: curso organizado por unidades y apartados (ADR-0097). Migración **V40** (`-- compat: additive`): columna `course_item.block` (`RESOURCES | ACTIVITIES | ASSESSMENT | PROJECT | LIVE`, relleno por institución) y `event.section_id` opcional con índice parcial; `block` en todas las altas de ítems y en `move`; SPI `Materials.section`; la vista de estudiante incluye las unidades programadas como marcadores bloqueados (sin ítems ni resumen); `EventView.section` oculto al estudiante si la unidad no está publicada; las grabaciones se publican en «Clases síncronas» y proponen la unidad del evento.
- frontend: la ficha del curso abre en la pestaña «Unidades» (rejilla con progreso y estado); página nueva `/courses/{id}/units/{unidad}` con los cinco apartados y las clases en vivo («Unirse a la clase», grabaciones); índice del aula agrupado por apartado con el orden de lectura coherente; editor del docente por apartados («Agregar» por apartado, submenú «Apartado», «Nueva clase», `?unit=`); campo «Unidad» en el diálogo de evento e insignia en el calendario; búsqueda del contenido plegada bajo la rejilla. Presupuesto: ficha 314/321 KB, unidad 262/300 KB, aula 273/300 KB. Componentes `DropdownMenuSub*` y `DropdownMenuCheckboxItem` en el design system.
- docs: spec `docs/superpowers/specs/2026-11-04-curso-por-unidades-diseno.md`, plan y ADR-0097; memoria actualizada; E2E «unidades» en `frontend/e2e/material-flows.spec.ts`.

## v1.0.1 (2026-11-05)

- infra: el humo de `deploy.sh` pide `/.well-known/jwks.json` con el `Host` del dominio base; en `v1.0.0` daba 404 y el script terminaba con error aunque el despliegue estaba sano.

## v1.0.0 (2026-11-05)

- infra: desarrollo con Docker (`make up`, perfil `full`, `infra/dev/seed.sh`), compose de producción por etiqueta de imagen (`compose.prod.yml`), `deploy.sh` y `rollback.sh`, respaldos cifrados con `age` cada 6 h fuera del servidor con prueba de restauración semanal, `status.sh` y tareas programadas. Se retiran el S3 local de desarrollo y el compose de servidor único (`docker-compose.prod.yml`).
- backend: `MigrationHeaderTest` exige la cabecera `-- compat: additive|breaking` en las migraciones desde V40.
- docs: `docs/deploy.md` §0–§6 pasan al procedimiento por etiqueta; `infra/README.md`, `CONTRIBUTING.md` y este archivo.

## Antes de las etiquetas

Hasta el 2026-11-04 el backend se desplegaba subiendo el código por `tar | ssh`; el historial de funciones está en
`memory/context/estado-actual.md` y en `docs/deploy.md` (una sección por módulo, hasta V39). La primera etiqueta
(propuesta: `v1.0.0`, sobre un commit **sin migraciones nuevas** respecto a V39) la crea el operador al estrenar
`deploy.sh` (`docs/deploy.md` §6.12).
