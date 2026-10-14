---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, cobros, paypal, webhook, suscripciones]
---

# ADR-0061 — PayPal Subscriptions API con webhook verificado, conciliación y tablas globales de cobros

## Contexto
[[0060-modelo-de-negocio-dos-modos-de-institucion]] exige cobros recurrentes: planes mensuales y anuales de la plataforma hoy, y membresías mensuales de los miembros de una comunidad después (subproyecto B). PayPal es el único proveedor y sus credenciales las guarda el superadmin en `platform_setting` (cifradas, [[0022-portal-superadmin-separado]]).

## Decisión
- **Subscriptions API**, no Orders: un producto en PayPal, un *billing plan* por (plan × periodo) creado perezosamente al primer checkout, y una suscripción que el administrador aprueba una vez; PayPal cobra y reintenta. Sin SDK: cliente `RestClient` propio.
- **Webhook** `POST /api/webhooks/paypal` en la app pública (fuera de la resolución de tenant, como el de Bunny), firma verificada con `verify-webhook-signature` sobre los bytes crudos, cuerpo acotado, **idempotente** por id de evento (`paypal_event`), y nunca se resuelve la institución por `custom_id` sino por el id de suscripción. El webhook se registra desde el portal.
- **Cinturón y tirantes:** conciliación al volver del checkout (`GET` de la suscripción) y repaso programado cada 6 h en `app`; el webhook no es la única fuente de verdad.
- **Cambio de plan sin prorrateo:** nueva suscripción con `start_time` = fin del periodo actual y cancelación de la anterior; subir aplica al instante (la plataforma regala los días), bajar o cambiar periodo aplica al fin del periodo. Sin `revise` de PayPal.
- **Gracia:** pago fallido ⇒ `PAST_DUE` manteniendo el derecho `grace_days` (7); después `EXPIRED` ⇒ `FREE`.
- **Derecho derivado:** `Entitlements.current(tenantId)` (caché 30 s, invalidada por `SubscriptionChanged`) es la única puerta que consultan `identity` (tope de usuarios, con bloqueo asesor por institución) y los consumidores de IA (`requireAi`). El gateway de IA no cambia.
- **Tablas globales sin RLS** (`billing_plan`, `tenant_subscription`, `billing_payment`, `billing_coupon`, `billing_coupon_redemption`, `paypal_event`) con `tenant_id` sin cascada: el portal las lista entre instituciones y los registros de dinero **no entran en el respaldo** ni se restauran desde un paquete.
- Cupones con códigos aleatorios, límite de intentos y un solo mensaje de error.

## Alternativas descartadas
- Orders API con renovación manual (churn; inservible para membresías mensuales de miembros).
- SDK Java de PayPal (abandonado, pesado).
- Tablas con RLS por institución (el portal tendría que recorrer `runAs` por tenant para listar).
- `revise` de PayPal para cambiar de plan (exige reaprobación y no cambia de frecuencia mensual↔anual).

## Consecuencias
- `app` necesita `PUBLIC_API_BASE_URL` para construir la URL del webhook; sandbox y live tienen webhooks distintos (registrar dos veces).
- `app` escribe un ajuste de plataforma (`paypal.product_id`), hasta ahora solo lo hacía `platform-app`.
- Nuevo fake `FakePayPal` en los tests; `RlsInvariantTest` y `BackupFlowTest` excluyen las tablas de cobros.
- Reembolsos y prorrateo quedan manuales.

Relacionado: [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0022-portal-superadmin-separado]] · [[0037-aviso-persistido-correo-derivado]]
