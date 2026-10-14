---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, cobros, paypal, suscripciones, repaso, webhook]
---

# ADR-0063 — Ciclo de vida de PayPal: un solo plan vivo y bajas confirmadas

## Contexto
[[0061-paypal-subscriptions-y-webhook]] eligió Subscriptions API y cambio de plan sin prorrateo (una suscripción nueva con `start_time` al fin del periodo, y cancelación de la anterior). Eso deja, por diseño, varias suscripciones de PayPal por institución en el tiempo, y cada cancelación o cobro duplicado es **dinero real**. La revisión de las tareas de backend encontró fallos de doble cobro, bajas que se daban por hechas sin confirmar y un repaso que cancelaba lo que PayPal aún cobraba.

## Decisión
- **Una sola suscripción de PayPal viva por institución.** En la primera activación, bajo bloqueo asesor por institución, se **retiran todas las demás abiertas** (pendientes, programadas, sobrantes). La que reemplaza (`replaces`) conserva su semántica de subida o bajada.
- **Bajas confirmadas.** Primero se cancela en PayPal; solo tras la confirmación pasa a `CANCELLED`/`EXPIRED` en local. Si PayPal falla, la fila queda abierta y marcada `cancel_at_period_end` y el repaso la reintenta; el derecho ya es `FREE` porque una marcada fuera de periodo no concede ([[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]]). Una suscripción terminal en local pero `ACTIVE` o `SUSPENDED` en PayPal se cancela en PayPal.
- **Checkout acotado.** Responde 409 `BILLING_STATE` mientras exista un cambio programado aprobado (hay que cancelarlo antes). Límite por institución de 10 suscripciones por hora (429, contado en BD y por tanto válido entre réplicas) además del límite por IP.
- **Repaso sin transacción externa.** `TransactionTemplate` con propagación `REQUIRED` se une a la transacción exterior y mantendría todos los bloqueos asesores durante todo el barrido; el repaso corre sin transacción, con un candado consultivo **de sesión** (`pg_try_advisory_lock`) en una conexión dedicada, de modo que solo una réplica concilia. Orden de bloqueos: candado de sesión del repaso → institución → suscripciones por id; los bloqueos de plan → producto global van aparte y nunca en sentido inverso. Cada suscripción y cada institución se escribe en su propia transacción corta. Las llamadas HTTP a PayPal **nunca** van dentro de una transacción de BD.
- **Leer PayPal antes de vencer.** Una suscripción de PayPal vencida **sin marca de baja** se lee en PayPal primero: `ACTIVE` ⇒ se aplica la renovación y no vence; otro estado ⇒ se cancela si aún cobra y vence tras la confirmación. Las marcadas se cancelan en PayPal y vencen tras confirmar. Las `PENDING` de más de 24 h se cancelan también en PayPal.
- **Reinicio de entorno.** `PUT /api/platform/settings/paypal` que cambia `mode` o `clientId` borra `paypal.product_id` y `paypal.webhook_id` y pone a NULL los ids de plan de PayPal de todos los planes (y audita `paypal.environment.reset`); sandbox y live no comparten ids. Las suscripciones del entorno anterior no se migran.
- **Webhook verificado con el texto original.** Análisis estricto (un solo objeto JSON, sin claves duplicadas ni restos) y luego el **texto original** incrustado como `webhook_event` en la verificación, porque PayPal recalcula el CRC sobre lo recibido y una reserialización cambiaría números (`1.10` → `1.1`). Idempotencia por id de evento y por id de venta único.

## Alternativas descartadas
- Marcar `CANCELLED` en local y reintentar la baja de PayPal aparte (el cliente seguiría cobrado sin verlo).
- Envolver el repaso en `@Transactional` o `tx.execute` (retiene bloqueos y conexiones durante llamadas HTTP lentas).
- Vencer por fecha sin leer PayPal (cancela una suscripción que PayPal sigue cobrando cuando el webhook de renovación se perdió).
- Reconstruir el sobre de verificación serializando el árbol parseado (falsos negativos del CRC con números flotantes).
- Documentar un SQL manual para pasar de sandbox a live (la reinicialización es una operación del portal, no de la base).

## Consecuencias
- Un repaso con un fallo de PayPal reintenta cada pasada (6 h); el aviso de «vencida» se retrasa hasta confirmar la baja.
- El candado de sesión exige conexión directa o en modo sesión a Postgres (no PgBouncer en modo transacción); documentado en `docs/deploy.md` §20.3.
- Una suscripción aprobada tarde en PayPal tras haber sido retirada conserva su primer cobro sin reembolso ni aviso: queda en [[backlog]].
- Quien cancela un cambio programado deja a la institución en `FREE` al fin del periodo (la actual ya estaba marcada): se avisa en la interfaz y falta un camino «mantener plan actual».

Relacionado: [[0061-paypal-subscriptions-y-webhook]] · [[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]] · [[0037-aviso-persistido-correo-derivado]]
