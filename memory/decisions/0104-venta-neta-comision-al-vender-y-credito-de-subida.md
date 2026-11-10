---
tipo: adr
estado: aceptada
fecha: 2026-11-10
tags: [decision, cobros, libro-mayor, comision, reembolsos, retiros, suscripcion, paypal]
---

# ADR-0104: Venta neta, comisión al vender y crédito de subida

## Contexto
El libro mayor de la institución ([[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]]) acreditaba el **bruto** de cada cobro y la plataforma cobraba su comisión **al retirar** ([[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]]). Eso dejaba el dinero mal contado: el saldo disponible incluía una tarifa del procesador que nunca llegaba a la plataforma, un reembolso parcial no devolvía comisión, un segundo reembolso no tenía cómo identificarse, y el retiro podía aprobarse con un saldo que un reembolso posterior había dejado negativo. Además, subir de plan cobraba el plan nuevo completo sin descontar lo ya pagado por el periodo en curso. El diseño aprobado está en `docs/superpowers/specs/2026-11-09-cobros-dinero-correcto-diseno.md`.

## Decisión
- **Venta neta.** Cada cobro de membresía asienta tres líneas en la misma transacción del pago y con la misma disponibilidad: `SALE` (+bruto), `PROCESSOR_FEE` (−) y `SALE_COMMISSION` (−). La tarifa es `transaction_fee.value` del evento de PayPal; si falta o no es válida se estima (`billing.processor_fee_bp` 540 y `billing.processor_fee_fixed_cents` 30) y el pago queda `fee_estimated`. La comisión es la del plan vigente sobre el bruto y queda congelada en el pago (`commission_pct`, `commission_cents`). Una institución exenta ([[0103-exencion-de-cobros-por-institucion]]) paga comisión 0 y sí la tarifa. El cálculo es la función pura `billing.SaleCharges`.
- **Comisión al vender, no al retirar.** Los retiros pasan a comisión 0 (bruto = neto). `billing.withdrawal_commission_pct` conserva su nombre pero ahora es la comisión global **por venta** de los planes sin comisión propia ([[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]]). El total de comisión del portal suma la de ventas y conserva la de retiros `PAID` anteriores al cambio.
- **Reembolsos parciales y múltiples.** Cada reembolso se identifica por `external_ref` (el id del reembolso de PayPal; para una reversión, el id del evento) con unicidad `(tipo, external_ref)`. El tope es bruto menos lo ya reembolsado (cuentan también los antiguos sin referencia). La comisión se devuelve de forma proporcional con `COMMISSION_REFUND`. Los asientos se fechan en la época para que cuenten de inmediato. El pago pasa a `REFUNDED` solo cuando lo reembolsado alcanza el bruto.
- **Retiros.** Aprobar revalida el saldo bajo el bloqueo de la institución y responde 409 `WITHDRAWAL_BALANCE_NEGATIVE` si el disponible es negativo. Marcar pagado **nunca** se bloquea (el dinero ya salió). El detalle del portal avisa «no transfieras» mientras la solicitud esté `REQUESTED` o `APPROVED`. `billing.hold_days` por defecto 14, rango 0 a 180.
- **Subir de plan con crédito.** El crédito es los días hasta el próximo cobro por el precio diario de catálogo del plan actual (mes de 30 días, año de 365). Se convierte en días del plan nuevo (redondeo hacia abajo) y PayPal empieza a cobrar al terminar esos días. `GET /api/tenant/billing/checkout/preview` y el diálogo muestran el crédito y la fecha del primer cobro. No hay crédito si la suscripción viene de cupón o es manual, está en mora (`PAST_DUE`) o su último cobro fue reembolsado. El cálculo es la función pura `billing.internal.UpgradeCredit`.
- **Ajuste manual del libro mayor.** `POST /api/platform/billing/tenants/{id}/ledger-adjustments`: importe con signo entre 1 y 10 000 000 centavos y nota de una línea (1 a 500 caracteres); el ajuste y su auditoría `billing.ledger.adjust` van en una sola transacción.

### Desviaciones tomadas durante la ejecución
1. La devolución de comisión se calcula sobre el **total acumulado** reembolsado, no por parcial: así un reembolso total devuelve la comisión exacta (sumar redondeos parciales pierde centavos).
2. Un pago cuya institución no coincide con la de su membresía **no se debita** y queda `COMPLETED` (el estado sigue al libro mayor); la nota del evento registra el rechazo.
3. Una suscripción vigente en mora no da crédito de subida.
4. La comisión se resuelve con el plan vigente al **procesar** el evento de venta, no en `paid_at`: un reintento tardío tras un cambio de plan congela la comisión del plan nuevo.
5. Las ventas anteriores a V43 quedan sin `SALE_COMMISSION` (no se rellenan): no hay instituciones reales con ventas.

### Comprobación en sandbox de PayPal
**No verificada.** Quedan dos puntos por comprobar contra el sandbox real: la forma de `PAYMENT.SALE.REVERSED` (hoy la referencia de una reversión es el id del evento, así que una reentrega con id nuevo debitaría otra vez, acotada por el tope) y que `next_billing_time` sea igual a `start_time` en una suscripción aprobada con inicio futuro (el código ya no depende de ello: con inicio futuro el primer periodo termina en `start_time`, y el doble de pruebas `FakePayPal` devuelve `next_billing_time` = `start_time`). Ver [[backlog]] y [[aprendizajes]].

## Alternativas descartadas
- **Acreditar el bruto y subir las comisiones al retirar:** deja el saldo disponible inflado por la tarifa del procesador y no resuelve los reembolsos.
- **Cobrar la comisión al retirar (lo anterior):** un reembolso posterior al retiro no tiene de dónde descontar y la plataforma asume el riesgo.
- **Cobrar la subida sin crédito:** la institución paga dos veces el mismo periodo.
- **Bloquear «marcar pagado» con saldo negativo:** el dinero ya salió; bloquear el registro solo falsea el estado. Se bloquea **aprobar**, que es donde aún se puede frenar.

## Consecuencias
- Migración **V43** `breaking` (`V43__dinero_correcto.sql`): `ledger_entry.external_ref`; tipos `PROCESSOR_FEE`, `SALE_COMMISSION` y `COMMISSION_REFUND`; la unicidad `(pago, tipo)` se limita a los asientos de venta y se añade `(tipo, external_ref)`; `billing_payment.fee_cents`, `fee_estimated`, `commission_pct` y `commission_cents`.
- V43 **no es compatible con el backend anterior**: este asienta con `ON CONFLICT (payment_id, kind)`, que ya no encuentra restricción (solo queda el índice parcial), así que sus webhooks de venta, reembolso y reversión de membresía responden 500 (PayPal reintenta un tiempo; lo que deje de reintentar se pierde). No hay vuelta atrás: `UNIQUE (payment_id, kind)` no se puede recrear en cuanto un pago tenga dos reembolsos. La recuperación es **corregir hacia adelante**; el despliegue normal es seguro porque `deploy.sh` retira las réplicas anteriores de `app` en el canario, antes de que Flyway aplique V43 (sin solapamiento de versiones). La etiqueta sube la `X` y `rollback.sh` se niega a volver atrás (`CONTRIBUTING.md`, «Migraciones: la cabecera `-- compat:`»; runbook en `docs/deploy.md` §37).
- Una suscripción nacida con inicio futuro (subida con crédito o cambio programado) termina su primer periodo en ese inicio, sin depender de `next_billing_time` de PayPal: cancelar justo después de subir no conserva un periodo sin pagar y una segunda subida no acredita días no cobrados.
- Las vistas muestran bruto, tarifa, comisión y neto por mes y por pago; la oferta de membresía dice «Recibes ≈ X por cobro»; los textos dicen «comisión por venta, más la tarifa del procesador».
- Pendientes conocidos en [[backlog]]; despliegue y paso manual en `docs/deploy.md` §37.

Relacionado: [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]] · [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] · [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] · [[0103-exencion-de-cobros-por-institucion]]
