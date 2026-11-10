---
tipo: adr
estado: aceptada
fecha: 2026-11-10
tags: [decision, cobros, cancelacion, suscripcion, paypal, reembolsos, suspension, membresia, plan]
---

# ADR-0107: Baja con la intención primero y sucesora en vez de reactivar

## Contexto
Tras [[0104-venta-neta-comision-al-vender-y-credito-de-subida]] (desplegado como `v2.0.0`), la revisión del código encontró que cancelar una suscripción tenía huecos que cuestan dinero o confianza: suspender un usuario o una institución no cortaba el cobro de PayPal; si PayPal fallaba al cancelar, el miembro recibía un 502 y la baja se perdía; quien cancelaba no podía arrepentirse hasta que terminara su periodo; la institución no podía cancelar el cobro de un miembro ni reembolsarlo (no había ninguna llamada de reembolso a PayPal); y nadie sabía por qué se iban. El diseño aprobado está en `docs/superpowers/specs/2026-11-10-cobros-cancelacion-de-suscripciones-diseno.md` y el plan en `docs/superpowers/plans/2026-11-10-cobros-cancelacion-de-suscripciones.md`. El objetivo de producto es el comportamiento de Amazon: aviso, sin más cobros y acceso hasta el último día pagado.

## Decisión

### Regla común de una baja (membresía y plan)
- **La intención se escribe antes de hablar con PayPal.** La baja queda registrada (`cancel_requested_at`, `cancel_origin`, motivo, quien la pidió, nota) y la fila marcada `cancel_at_period_end` en una transacción corta; después se llama a PayPal fuera de cualquier transacción. Si PayPal confirma se escribe `cancel_confirmed_at`; si no, la baja queda **pendiente de confirmar** y el usuario la ve como hecha. Ya no hay 502 por una baja.
- **Reintento rápido.** Un segundo tic de `BillingReconciler` reintenta las bajas pendientes cada 10 minutos (`app.billing.cancel-retry-delay`, `PT10M`; primer tic a los 2 minutos con `app.billing.cancel-retry-initial-delay`). El spec pide 15 minutos como máximo. El barrido de 6 h sigue como red de seguridad.
- **Ruling 7 y 10: el reintento se detiene solo ante una caída.** Una pasada se corta tras 5 fallos consecutivos que parezcan caída de PayPal (tiempo agotado, sin estado HTTP, 5xx, y también 408 y 429: con PayPal limitando peticiones la pasada debe detenerse). Un rechazo propio de una fila (los demás 4xx) se registra y se salta sin contar: cinco filas rechazadas para siempre al frente de una cola ordenada por antigüedad bloquearían todas las bajas y reembolsos automáticos.
- **Origen de la baja** (`CancelOrigin`): `SELF`, `ADMIN`, `USER_SUSPENDED`, `TENANT_SUSPENDED`, `PAYPAL`, `PLATFORM`. Motivo (`CancelReason`): código de una lista corta más texto libre de hasta 500 caracteres, opcional y nunca bloqueante.
- **Ruling 5: motivo inválido responde 422**, la convención del proyecto para `ErrorCode.VALIDATION`, no el 400 que decía el plan.
- **Acceso hasta el fin del periodo pagado, sin gracia.** Sin periodo pagado por delante (gratis, manual, periodo vencido) la baja es inmediata y el miembro recibe el aviso de «terminada» (`expired`), no el de «cancelada» (**Ruling 6**, porque «conservas el acceso hasta…» sería falso).

### Cobro tardío: lo absorbe la plataforma
- **Cobro tardío es todo cobro que PayPal ejecutó después de la hora registrada de la petición de baja, esté la baja confirmada o no** (`Cancellation.isLateCharge` solo mira `cancel_requested_at`). Se reembolsa entero y solo (`LateChargeRefunds`, clave de idempotencia `"late-" + id de la venta`, reintentado por la cola). No extiende el periodo.
- **El cobro no toca el libro mayor de la institución.** El pago se marca `late_charge` (columna nueva) y su saldo queda exactamente como si no hubiera existido; la tarifa que PayPal no devuelve la absorbe la plataforma. No se comprueba el saldo de la institución y este reembolso nunca se bloquea. El spec dejaba abierto «venta más reembolso» o «no entra»; se eligió lo segundo para no crear un tipo de asiento nuevo.
- **Qué cobro cuenta se decide por la hora de cobro que da PayPal** (`create_time`), nunca por la hora de llegada del webhook. **Ruling 11: una venta sin fecha legible se trata como legítima** (nunca se reembolsa sola) y se registra con aviso fuerte, porque reembolsar un cobro legítimo es peor que conservar uno tardío, que además sigue visible en la lista de pendientes del portal.
- **Un cobro legítimo previo a la baja extiende el periodo** (Ruling 9): dentro de `recordSale` se añade un mes si se cobró dentro de los 15 días finales del periodo o después, porque con la baja confirmada PayPal responde `CANCELLED` y ya no da fecha de próximo cobro. **Ruling 15 (y fix de la Tarea 7): una renovación legítima nunca queda varada.** Si el barrido o la baja confirmada ya dejó la fila `EXPIRED`, la venta legítima la reabre y le da su mes (membresía y plan, misma regla).
- **Ruling 8:** no existe `MembershipPayments.lateChargesToRefund`; `billing` no puede importar `membership`, así que la cola de `billing` reintenta todos los cobros tardíos y `MembershipPayments.refundLateCharge` hace el reembolso de membresía.
- **Ruling 4: el estado del reembolso debe ser `completed` o `pending`.** El gateway lanza `PAYPAL_ERROR` con cualquier otro estado y nunca se asienta un reembolso fallido. Aceptar `pending` como bueno es un riesgo conocido: si luego falla, el libro queda debitado hasta un ajuste manual.
- El «aviso al superadministrador» es la aparición en **Bajas pendientes** del portal (`GET /api/platform/billing/pending-cancellations`, destacada pasadas 24 h) y una línea de log; no hay hoy canal de avisos a la plataforma por correo.

### Sucesora en vez de reactivar
**«Mantener mi suscripción»** (`POST /api/tenant/membership/me/keep`) y **«Mantener mi plan»** (`POST /api/tenant/billing/keep`) no revivían la suscripción de PayPal, porque una cancelada no se puede revivir. Se crea una **suscripción nueva** en PayPal con `start_time` igual al fin del periodo pagado y el miembro la aprueba. En la membresía la nueva es una fila `member_subscription` con `succeeds_id` apuntando a la cancelada.
- **Descartado: suspender en PayPal y reactivar.** Permite mantener con un clic, pero la fecha del siguiente cobro tras reactivar no está verificada y es dinero.
- Una cancelada vigente y su sucesora conviven abiertas. El índice único `member_sub_one_open` se sustituye por `member_sub_one_renewing` (`tenant_id, user_id` para estados `PENDING`, `ACTIVE`, `PAST_DUE` con `NOT cancel_at_period_end`): como mucho una fila abierta **sin marcar** por miembro. **El índice solo no garantiza que nunca cobren dos a la vez:** admite una fila marcada cuya baja en PayPal sigue pendiente junto a su sucesora, y PayPal puede cobrar la marcada antes de confirmar la baja. Lo que protege el dinero en ese hueco es el reintento rápido de la baja y el reembolso automático de todo cobro tardío.
- **Dos reglas de la Tarea 9 (rondas 1 y 2):**
  1. **Una sucesora no tiene periodo hasta su primera venta registrada** (`current_period_start`/`end` nulos hasta entonces).
  2. **Su inicio local es el fin de la cancelada** a la que sucede, no el `start_time` ni el `next_billing_time` que devuelva PayPal. No se depende de que PayPal devuelva `start_time` o `next_billing_time` exactos; una sucesora aprobada pero no empezada no da acceso y no se puede mantener sobre ella. Cancelar una sucesora pendiente nunca da 502.
- **Mantener el mismo plan nunca es subida ni genera crédito** (corrección de `isUpgrade`).
- La baja por API de un miembro (`/members/{userId}/cancel`) detiene todas sus filas abiertas, incluida la sucesora.

### Eventos entre módulos
`identity` y `tenancy` no pueden importar `membership` ni `billing`, así que publican eventos tras el commit y los demás reaccionan:
- `identity.UserStatusChanged`: `MembershipSuspensionListener` cancela el cobro del miembro suspendido (origen `USER_SUSPENDED`) aunque el cambio llegue por API. El periodo pagado no se toca y levantar la suspensión no reanuda el cobro.
- `tenancy.TenantStatusChanged`: `billing.TenantSuspensionListener` cancela el plan de la institución y `membership.TenantSuspensionListener` marca en una sola sentencia la baja de todas sus membresías (origen `TENANT_SUSPENDED`); las llamadas a PayPal quedan para el tic de reintento, con el mismo mecanismo de pendientes.
- **Ruling 14: el aviso llega a cuentas suspendidas.** `NotificationType.deliverToSuspended` es un opt-in por tipo (hoy lo usa solo `membership.cancelled-by-suspension`; el aviso `membership.cancelled-by-tenant-suspension` va a miembros con cuenta activa): quien fue suspendido debe enterarse de que su cobro se canceló, y por defecto solo se entrega a cuentas activas.
- **Límite conocido:** la cola de correo masivo guarda 2000 mensajes, así que suspender una institución con más de unos 2000 miembros de pago podría perder algunos correos (los avisos en la aplicación se conservan).

### Reembolso del último pago por la institución
`POST /api/tenant/membership/members/{userId}/cancel` (permiso `membership:manage`) con la casilla de reembolso y `GET …/cancel-preview` con la cifra exacta.
- Se reembolsa el último cobro completo, entero, mientras su periodo siga en curso y no esté reembolsado; con reembolso el acceso termina en el acto. Se debita el bruto y se devuelve la comisión de la plataforma; la tarifa del procesador no se recupera ([[0104-venta-neta-comision-al-vender-y-credito-de-subida]]). Solo se permite con saldo total suficiente (incluido lo retenido). Suspender por API nunca reembolsa.
- **Ruling 13: la marca local `billing_payment.admin_refund_requested_at`** se escribe antes de llamar a PayPal (clave `"admin-" + id del pago`). Solo un pago marcado puede reanudar un reembolso a medias; la decisión nunca se deduce del libro mayor ni se pregunta a PayPal con un POST que mueve dinero. La columna se añadió a esta migración (entonces V44, hoy V45) en la Tarea 5.
- Se asienta una sola vez al responder PayPal; el webhook posterior se descarta por referencia (`external_ref` con el id del reembolso de PayPal, `LedgerService.recordReversal`). Si PayPal rechaza el reembolso la baja sigue y el administrador lo ve.
- **Ruling 12: la auditoría va en `platform_audit`** (`PlatformSettings.recordAudit`, con la institución en el detalle), el único registro de auditoría que existe. Las instituciones no pueden leer sus propias filas; solo el superadministrador. La acción es `membership.subscription.cancel`.

## Alternativas descartadas
- **Suspender y reactivar en PayPal para «mantener»:** ver arriba, fecha de cobro no verificada.
- **Asentar venta y reembolso con devolución de tarifa para el cobro tardío:** mismo resultado para la institución, pero exige un tipo de asiento nuevo.
- **Una tabla aparte para las bajas:** se guardan en columnas de la propia suscripción; las filas existentes quedan con valores nulos.
- **Reintento solo por el barrido de 6 h:** incumple el máximo de 15 minutos del spec.
- **Aviso al superadministrador por correo:** no existe canal de avisos de plataforma.

## Consecuencias
- Migración **V45** `-- compat: additive` (`V45__cancelacion.sql`; fue V44 en la rama hasta que se integró `main`, que ya tenía `V44__theme_catalog_contrast.sql`, y se renumeró; esta ADR fue la 0105 por la misma razón): siete columnas `cancel_*` en `member_subscription` y en `tenant_subscription`; `member_subscription.succeeds_id` con su índice; `billing_payment.late_charge` y `billing_payment.admin_refund_requested_at`; el índice único `member_sub_one_open` pasa a `member_sub_one_renewing`. **Nunca se ha aplicado en producción**, pero se editó después de su primer commit en esta rama (Tarea 5 añadió `admin_refund_requested_at`) y luego se renumeró: una base local que aplicó la antigua V44 de la rama debe recrearse (detalle en `docs/deploy.md` §38).
- **Reversión, honestamente.** Es `additive` porque un backend anterior arranca contra V45, pero se comporta mal para las filas nuevas: no entiende `cancel_*`, no reembolsa cobros tardíos, no reintenta bajas pendientes, y con una cancelada y su sucesora abiertas a la vez (dos filas abiertas del mismo miembro) falla para ese miembro. Por eso la vuelta atrás de esquema solo es limpia mientras ningún miembro haya mantenido su suscripción ni existan cobros tardíos. `rollback.sh` no se negará, porque solo rechaza migraciones `breaking`. Detalle y runbook en `docs/deploy.md` §38.
- La etiqueta siguiente sube la `Y` (funciones nuevas y migración `additive`, según `CONTRIBUTING.md`).
- **Al aceptarse este ADR nada de esto estaba en `main`, empujado ni desplegado** y producción corría `v2.0.0` (Flyway V43). El 2026-11-10 se integró con `main` (producción ya en `v2.1.0`, Flyway V44) y se fusionó en `main` local; sigue sin empujar y sin desplegar.
- **Todo se probó contra el doble `FakePayPal`; nada contra el sandbox real.** Pendiente: reembolso de una venta de suscripción v1 con `PayPal-Request-Id` (`/v1/payments` está marcado obsoleto por PayPal, pero los ids de venta vienen de v1), cancelación de suscripción, suscripción con `start_time` futuro y qué `start_time` y `next_billing_time` devuelve, forma y momento de `PAYMENT.SALE.REFUNDED`, y que el webhook registrado incluya ese evento. Tampoco hubo humo en un navegador.
- Reglas del plan que se matizan: el reembolso iniciado por la institución se asienta al responder PayPal, no al llegar el webhook; el plan de la institución (§4.5 del spec) va después del plan de membresía (§4.6) en el orden de tareas porque la suspensión reutiliza la baja del plan.
- Los menores aplazados de cada tarea están en [[backlog]], sección «Cobros: cancelación de suscripciones».

### Ronda final de revisión (2026-11-10)
- **Red de seguridad de la suspensión de la institución en billing.** El repaso de 6 h registra la baja del plan (origen `TENANT_SUSPENDED`) de toda institución SUSPENDED cuya suscripción de PayPal no tenga la baja pedida, como ya hacía membresía (`sweepStep`). Cubre el evento perdido entre el commit y el oyente y las instituciones ya suspendidas al desplegar: la primera pasada tras desplegar cancela sus planes y membresías (`docs/deploy.md` §38).
- **Toda fila que se deja abierta y marcada porque PayPal no la canceló lleva su baja registrada.** Lo que aún no rige al cancelar (cambio programado, checkout) con el origen de la acción; la sustituida o sobrante de un cambio de plan con origen `PLATFORM`. Así entran en el reintento rápido y en la lista del portal, y un cobro posterior es tardío y se reembolsa. Al confirmar PayPal la baja, lo que aún no rige (PENDING o `effective_from` futuro) se cierra `CANCELLED`, como ya hacía la conciliación.
- **Reembolso por la institución:** además del periodo de la fila, la última venta tiene que haber pagado el periodo en curso (cobrada desde su inicio, con un día de margen); si no, `PERIOD_ENDED`.
- **Totales del portal:** un cobro tardío reembolsado (también de membresía) tiene su fila REFUND por `refunded_at`; la lista y el recuento de pagos de la institución no muestran cobros tardíos.
