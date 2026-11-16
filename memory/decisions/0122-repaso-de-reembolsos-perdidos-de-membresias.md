---
tipo: adr
estado: aceptada
fecha: 2026-11-16
tags: [decision, cobros, paypal, webhook, repaso, membresias, libro-mayor, reembolsos]
---

# ADR-0122: un repaso diario recupera los reembolsos de membresías cuyo webhook se perdió

## Contexto

[[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]] dejó fuera de alcance los reembolsos y reversiones perdidos. Un reembolso solo entraba por el webhook `PAYMENT.SALE.REFUNDED`. Si se pierde:

- **Membresías (dinero en juego):** el libro mayor no debita el reembolso. Pasados `billing.hold_days` (14 por defecto) el cobro queda **retirable** y la institución podría retirar dinero ya devuelto al socio; lo pierde la plataforma.
- **Planes de la plataforma:** el pago queda `COMPLETED` en lugar de `REFUNDED`. Solo es una etiqueta; no mueve saldo.

Pedido por el usuario dentro del orden «1 → 2 → 4» de los pendientes del agente (2026-11-16, «Sí, adelante»).

## Decisión

- **`LostRefundRecovery`** (billing), `@Scheduled` cada **24 h** (`app.billing.lost-refunds-delay`), en **una sola réplica** con `SessionTryLock` (`billing:lost-refunds`), nunca dentro de una transacción.
- Repasa los cobros de **membresía** `COMPLETED`, no tardíos, pagados en los últimos **`hold_days` + 7** días (`PaymentStore.membershipSalesToVerify`, los más antiguos primero: los que antes se vuelven retirables; tope 2000 por pasada).
- Por cada uno pregunta a PayPal **`GET /v1/payments/sale/{id}`** (`PayPalClient.saleState`; la misma familia v1 que el reembolso de cobros tardíos). Por venta y no por suscripción: `billing` tiene el id de venta, no el de la suscripción del miembro (que vive en `membership`).
  - **`refunded`:** `PayPalWebhookService.replayRefund` → el mismo `saleReversed` del webhook, sin importe (= el pago entero) y con referencia externa `recovered-refund:<venta>`. El libro mayor debita como mucho lo que queda del pago, así que **si el webhook llega después no debita otra vez**. El pago pasa a `REFUNDED`. `WARN` «… recuperado por el repaso (no llegó su webhook)».
  - **`partially_refunded`:** PayPal no dice cuánto. **No se adivina**: `WARN` para revisarlo a mano (se repite cada día mientras siga en la ventana).
  - **otro estado distinto de `completed`:** `WARN` para revisarlo.
- **Caídas de PayPal:** tras 5 seguidas la pasada se detiene; un rechazo de una venta concreta se salta.
- **Sin migración.**

## Alternativas descartadas

- **`GET /v1/billing/subscriptions/{id}/transactions`** (lo que usa [[0121-relleno-de-ventas-perdidas-de-paypal-en-el-repaso]]): exige el id de la suscripción del miembro, que está en `membership`; obligaría a otra puerta entre módulos.
- **Repasar también los planes de la plataforma:** su reembolso no mueve saldo; más llamadas a PayPal sin beneficio.
- **Estimar el importe de un reembolso parcial:** un error en el libro mayor es peor que una revisión manual.
- **Cada 6 h dentro del repaso de cobros:** cuadruplica llamadas y avisos repetidos; un día de margen sobra con 14 de retención.

## Pendiente

> [!success] Supuesto comprobado en el sandbox (2026-11-16 14:12Z)
> Reembolsada la venta `5LE16506TE356910G` del plan diario `I-J1CYTT5XBTAF`: `GET /v1/payments/sale/{id}` responde `refunded` con el mismo id (`RESULTADO estado-venta: OK`); en transacciones figura `REFUNDED`. El webhook `PAYMENT.SALE.REFUNDED` trae `id` (del reembolso, `6K02…`), `sale_id`, `amount.total` y `total_refunded_amount`: la forma que lee `saleReversed`.

- **Reversiones (contracargos):** no se sabe qué estado devuelve la venta; caen en «otro estado» y se avisan, sin debitar.

## Pruebas

`LostRefundRecoveryTest` (membresías, contra `FakePayPal`): reembolso perdido debitado una vez y el webhook tardío no añade nada; reembolso parcial sin tocar el libro mayor; venta `completed` intacta y una de hace 40 días ni se consulta; PayPal caído sin cambios ni excepciones.
