---
tipo: adr
estado: aceptada
fecha: 2026-11-15
tags: [decision, cobros, paypal, webhook, repaso, membresias, libro-mayor]
---

# ADR-0121: el repaso recupera de PayPal las ventas cuyo webhook se perdió

## Contexto

Bloque 3 del orden recomendado (ver [[estado-actual]]): «reforzar el aviso de PayPal». Una venta solo entraba por el webhook `PAYMENT.SALE.COMPLETED`. El repaso de cada 6 h relee el estado de cada suscripción en PayPal, pero no sus ventas. Si el webhook se pierde (PayPal reintenta unos días y lo da por perdido), pasan dos cosas:

- **Pago sin acceso.** Una renovación cobrada antes de la baja o una sucesora ya empezada se vence aunque se pagó. Con gracia 0, desde el primer minuto.
- **Libro mayor incompleto.** En membresías la fila puede alargarse por la fecha del próximo cobro, pero el pago no consta y no entra en el libro mayor. La institución no recibe ese dinero.

Estaba en el [[backlog]] como «Lo primero» de la cancelación de suscripciones ([[0107-baja-con-intencion-primero-y-sucesora]]).

## Decisión

- **`PayPalClient.listTransactions`:** llama a `GET /v1/billing/subscriptions/{id}/transactions?start_time&end_time`.
- **Puerta pública `billing.SaleRecovery.recover(paypalId)`:**
  - lee las transacciones de los últimos **35 días**;
  - salta las que ya constan en `billing_payment` por `paypal_sale_id`;
  - las `COMPLETED` que faltan entran por **el mismo camino que el webhook** (`PayPalWebhookService.replaySale` → plan de plataforma o el manejador SPI que la reclame);
  - solo se recuperan las `COMPLETED` **en USD con importe y hora de cobro legibles**; el resto se registra con `WARN` para revisarlo a mano;
  - **sin hora no se recupera:** el webhook trata una venta sin fecha como legítima, pero en un relleno eso podría conservar, sin reembolsarlo, un cobro tardío;
  - la hora se lee con o sin fracción de segundo y con desfase `Z`, `+00:00` o `+0000`.
- **Corte por caídas:** tras 5 caídas seguidas de PayPal, la recuperación falla al momento durante 10 minutos, sin ir a PayPal. El repaso salta esas filas sin vencerlas y no sostiene el candado esperando plazos. Un éxito lo reinicia.
- **Mismas reglas que el webhook:**
  - idempotente por id de venta;
  - un cobro tardío se reembolsa entero;
  - un cobro legítimo previo a la baja alarga o reabre la fila;
  - el aviso de «pago recibido» se envía una sola vez.
- **Dónde se llama:** en el repaso, en cada suscripción PayPal abierta que no sea `PENDING`, **antes de decidir si vence**:
  - planes: `BillingReconciler.sweepPayPal`;
  - membresías: `MemberSubscriptionService.sweepStep`.
  Si PayPal falla, esa fila no se procesa en la pasada: no se vence a ciegas y la siguiente pasada lo reintenta.
- **Coste:** una llamada más a PayPal por fila y pasada, dentro de los topes que ya existían (200 planes por pasada y la rotación de membresías).

Junto con esto, `PayPalClient.send` pasa a tener un **plazo total** por llamada. `HttpRequest.timeout` solo cubría hasta las cabeceras, y un cuerpo que no termina colgaba la hebra y el candado del repaso. Así se colgó la suite 50 minutos.

## Alternativas descartadas

- **Leer `billing_info.last_payment` en `getSubscription` y comparar:** solo da el último pago. No recupera dos ventas perdidas seguidas ni da su id para la idempotencia.
- **Recuperar solo las filas «en riesgo»** (baja pedida, sucesora): deja fuera el caso del libro mayor de membresías que se renuevan con normalidad.

## Riesgo y condición para desplegar

> [!success] Comprobado en el sandbox de PayPal (2026-11-16)
> Los dos supuestos se cumplen, con `infra/paypal-sandbox-probe.sh check` sobre una suscripción real del sandbox (plan Pro anual de la institución `testing`, pagada desde producción en modo sandbox):
> - **El `id` de la transacción es el id de venta del webhook:** la transacción `COMPLETED` y el `resource.id` de `PAYMENT.SALE.COMPLETED` traen el mismo id. Una venta recuperada y su webhook tardío no se duplican.
> - **PayPal admite la ventana de 35 días** en `GET /v1/billing/subscriptions/{id}/transactions` (HTTP 200).
> - **La hora llega con milisegundos y `Z`** (`2026-11-16T01:22:58.000Z`). `PAYPAL_TIME` la lee.
>
> De paso: una suscripción en `APPROVAL_PENDING` devuelve **404** en `transactions`. No afecta al relleno, que solo corre en filas que no son `PENDING`.
>
> Sigue pendiente de sandbox, aparte de este ADR: el doble cobro de la sucesora (punto 3) y lo de la cancelación (reembolso v1, `start_time` futuro, `PAYMENT.SALE.REFUNDED`).

## Consecuencias

- **Pruebas:**
  - planes, en `SubscriptionServiceTest`: renovación recuperada, sin duplicados con otra pasada ni con el webhook tardío, cobro tardío recuperado y reembolsado, y sin vencer si PayPal falla;
  - membresías, en `MembershipKeepTest`: renovación de la cancelada con su asiento y sucesora empezada;
  - plazo total: `PayPalClientDeadlineTest`.
  Las 6 pruebas del relleno fallan si se desactiva la recuperación.
- **Fuera de alcance:** recuperar reembolsos y reversiones perdidos, y la posible doble cobranza de la sucesora (necesita el sandbox).
- **Revisión independiente (2026-11-15):** sin fallos críticos. Se corrigieron tres importantes: el corte por caídas, la venta sin hora y la moneda. Quedan como menores:
  - el contador y el aviso «recuperada» cuentan también una carrera perdida con el webhook, aunque nada se duplica porque `ON CONFLICT` actúa bajo el bloqueo de la fila;
  - una llamada puede durar el doble del plazo si antes hay que pedir el token;
  - faltan pruebas de carrera simultánea con el webhook y de membresía reabierta por una venta recuperada.
