---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, cobros, entitlements, tope-de-usuarios, ia, identity]
---

# ADR-0062 — Derecho derivado de la suscripción: tope de usuarios y puerta de IA

## Contexto
[[0060-modelo-de-negocio-dos-modos-de-institucion]] limita por plan el número de usuarios y el uso de la IA, y [[0061-paypal-subscriptions-y-webhook]] fija que el derecho se **deriva** de la suscripción (`Entitlements`). Al implementarlo aparecieron cuatro tensiones: quién consulta el derecho sin crear ciclos entre módulos, cómo se hace respetar el tope bajo concurrencia, qué cuenta como «en vigor» según la fuente de la suscripción, y cómo no romper la suite existente (que crea más de 5 usuarios por institución y usa IA sin plan).

## Decisión
- **`Entitlements` es la única puerta.** El derecho (plan, tope, IA, venta, estado, periodo) se calcula de la suscripción vigente de la institución, con caché de 30 s invalidada por `SubscriptionChanged`. Nada más lee `tenant_subscription` para decidir límites.
- **`inForce` depende de la fuente.** `COUPON` y `MANUAL` conceden solo hasta `current_period_end`; `PAYPAL` `ACTIVE` y sin marca de baja concede hasta el fin del periodo más `graceDays` (la renovación por webhook puede llegar tarde); una `ACTIVE` marcada `cancel_at_period_end` y una `PAST_DUE` fuera de gracia no conceden; `PENDING`, `CANCELLED` y `EXPIRED` nunca. La versión del plan que trataba igual a todas las fuentes dejaba a una suscripción regalada concediendo para siempre si el repaso se retrasaba.
- **SPI `identity.UserSlotGuard`.** `identity` publica la interfaz y la inyecta como `ObjectProvider` (sin implementación ⇒ sin tope); `billing` la implementa. Evita el ciclo `identity → billing → notification → identity`.
- **Tope bajo concurrencia.** El guard toma un **bloqueo asesor por institución** y cuenta **en fresco** (sin caché, que podía traer `usedUsers=0` recién aprovisionado), así N altas simultáneas nunca superan el tope. Contar cuenta `PENDING` y `ACTIVE`.
- **Salir de `SUSPENDED` consume plaza.** Toda transición que saque a un usuario de `SUSPENDED` (a `ACTIVE` o a `PENDING`) pasa por el guard; `PENDING → ACTIVE` no, porque `PENDING` ya ocupa plaza.
- **La IA se decide en el consumidor.** La búsqueda semántica del foro responde `NOT_IN_PLAN` y el indexador programado salta las instituciones sin IA; el gateway de IA ([[0032-gateway-ia-un-solo-punto-de-entrada]]) no cambia. `/api/auth/me` expone el derecho para que el frontend avise.
- **Indicador `app.billing.enforce-plan`** (por defecto `true`; el perfil de pruebas lo pone en `false`). En `false` el plan y el estado siguen siendo los reales pero no limitan: sin tope, IA y venta habilitadas. Las pruebas de cobros lo activan en `BillingTestSupport` y existe una prueba de «no impuesto».

## Alternativas descartadas
- Consultar `billing` directamente desde `identity` (ciclo de módulos; `ModularityTest` lo rechaza).
- Fiarse de la caché de 30 s para el tope (dos altas simultáneas o un alta tras el aprovisionamiento pasarían de largo).
- Un `inForce` indulgente igual para todas las fuentes (regalo eterno ante un repaso retrasado).
- Poner la puerta de IA en el gateway (mezcla política de producto con proveedores y su caché; el consumidor ya conoce la institución).

## Consecuencias
- **Riesgo operativo:** con `APP_BILLING_ENFORCE_PLAN=false` en producción **nadie queda limitado** (usuarios ilimitados, IA gratis, venta abierta) sin ningún aviso en pantalla; solo se mantiene para pruebas y transiciones. Falta un `WARN` al arrancar (ver [[backlog]]).
- El derecho puede ir hasta 30 s por detrás en una réplica y el contador `usedUsers` mostrado, igual; el guard no depende de él.
- Las instituciones existentes con más de 5 usuarios no pierden nada pero no pueden añadir hasta contratar o recibir un plan.
- Un fallo de `billing` hoy afecta a `/me` (500) ([[backlog]]).

Relacionado: [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0061-paypal-subscriptions-y-webhook]] · [[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]]
