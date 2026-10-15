---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, cobros, membresia, libro-mayor, matricula, paypal]
---

# ADR-0064 — Membresía de la institución: matrícula por membresía y libro mayor

Plan: `docs/superpowers/plans/2026-10-14-cobros-b-membresias-de-institucion.md` (17 tareas, rama `feat/cobros-b-membresias`, migración V28). Desviaciones de la implementación: sección «Desviaciones al implementar» al final de esta nota. Despliegue: `docs/deploy.md` §21.

## Contexto
[[0060-modelo-de-negocio-dos-modos-de-institucion]] fija que una institución en modo comunidad vende una membresía mensual de toda la institución y que la plataforma gana en el retiro. Hoy no hay alta pública de usuarios, ni matrícula institucional, ni registro del dinero por institución. Spec: `docs/superpowers/specs/2026-10-14-cobros-b-membresias-de-institucion-diseno.md`.

## Decisión
- Un módulo nuevo `membership`; `billing` entrega a `membership` los eventos de PayPal que no son de planes de plataforma y `membership` los atiende (sin ciclo de módulos; mecanismo real en «Desviaciones al implementar»).
- Suscripción del miembro en **PayPal Subscriptions** con un *billing plan* por (institución, precio), creado perezosamente; el miembro conserva el precio con el que contrató.
- El acceso es un **método de matrícula `MEMBERSHIP`** por curso, sincronizado con la membresía vigente (patrón de cohorte); al vencer la matrícula se suspende y se conserva el progreso. No hay rol en el nodo raíz.
- **Libro mayor de solo añadir** `ledger_entry` con asiento único por (pago, tipo); saldo disponible = asientos con `available_at <= now()`; retención `billing.hold_days` (7 por defecto) por reembolsos y disputas.
- Alta pública solo en instituciones con venta abierta: cuenta PENDING hasta la primera aprobación de PayPal (precio > 0) o la confirmación del correo (precio 0).
- El plan `COMMUNITY` pasa a `active=true`.

## Alternativas descartadas
- Rol de miembro en el nodo raíz (abre cursos ocultos y borradores; además el rol no tiene ciclo de vida propio para suspender sin borrar progreso).
- Comisión al vender o PayPal Commerce Platform con reparto automático (onboarding por institución).
- Tablas con RLS para los registros de dinero (el portal las lista entre instituciones).
- `@ApplicationModuleListener` para recibir los eventos de PayPal: no existe la tabla `event_publication` de Spring Modulith, y un oyente asíncrono no puede devolver la nota ni propagar el fallo para que PayPal reintente (se usa la SPI síncrona `billing.PayPalSubscriptionHandler`).
- Sincronizar la matrícula desde `membership` hacia `enrollment`: crearía un ciclo de módulos (`enrollment` ya consulta `membership`); la sincronía vive en `enrollment` y escucha `MembershipChanged`.
- Candado asesor `pg_advisory_lock` *bloqueante* retenido durante cada llamada (p. ej. al crear el plan de PayPal): con el pool de 8 conexiones, los hilos en espera retendrían conexiones y agotarían el pool; `SessionAdvisoryLock` intenta, suelta la conexión, duerme y reintenta.

## Consecuencias
- Reembolsos y disputas pueden dejar el saldo negativo.
- Una institución que vence su plan no corta a sus miembros: solo cierra altas nuevas.
- El alta pública abre una superficie de abuso (cuentas anónimas): límites contados en BD de **10 altas por IP y hora** (huella SHA-256 salada con la institución, `client_ip_hash`; nunca la IP) y **200 por institución y hora**, además de 5 por IP y minuto en el filtro.
- `billing` lee `ledger_entry` solo para consultar (acoplamiento de datos aceptado, P2b); nunca escribe en él.
- Las cuentas PENDING de miembros solo existen bajo `COMMUNITY`, que no tiene tope de usuarios: el alta pública no compite con el tope del plan.
- Los reembolsos se atribuyen al mes de la venta; un pago admite un reembolso por tipo (`REFUND`, `REVERSAL`).
- **Suspender una institución da de baja en PayPal sus membresías** (barrido; estado local `CANCELLED` solo con la baja confirmada, abierta y marcada si no); reactivarla no las resucita: los miembros vuelven a unirse.
- Ola final de la revisión (F1–F4): tope por IP y cupo de 200/h (F1); baja de membresías de instituciones suspendidas (F2); una PENDING de más de 20 h no se reanuda, se cierra por la vía del barrido y empieza otra alta, para no cobrar a quien el cierre de las 24 h dejaría sin cuenta (F3); `member_subscription.created_account` hace que el cierre de una PENDING solo borre la cuenta que creó el alta pública, nunca la de una persona que ya existía (F4).

## Desviaciones al implementar
Lo que se construyó difiere de la decisión original en estos puntos (plan: R1–R16 y rulings de la revisión por tarea):
- **SPI síncrona en vez de `@ApplicationModuleListener` (R1).** No existe la tabla `event_publication` y un oyente asíncrono no puede devolver la nota ni propagar el fallo para que PayPal reintente. `billing.PayPalSubscriptionHandler` (raíz de `billing`, implementada por `membership`, inyectada con `ObjectProvider`) recibe el webhook, los reembolsos y el barrido; `billing` sigue sin depender de `membership`.
- **Acoplamiento deliberado de lectura (P2b).** `billing` lee `ledger_entry` solo para consultar (`PaymentStore.hasLedgerEntry`, un `EXISTS`): así anota en `paypal_event` un segundo reembolso parcial («ajustar a mano») sin que `membership` tenga que alcanzar `PayPalEventStore`. Es una dependencia de datos, no de módulos, y está aceptada.
- **API de `billing` para B sin `billing.internal` (R2).** `PayPalGateway`, `BillingTerms`, `MembershipPayments` y `PayPalStatus` viven en la raíz de `billing`; el proyecto no usa `@NamedInterface`.
- **`enrollment → membership`, no al revés (R3).** `MembershipEnrollmentSync` vive en `enrollment` y consulta `membership.Memberships`; lo contrario sería un ciclo. El método `MEMBERSHIP` es uno por curso (índice único parcial), se crea perezosamente y está protegido de ediciones manuales.
- **Sincronía de matrículas por lotes con bloqueo.** Cada lote toma un candado asesor de transacción *bloqueante* y vuelve a leer el estado del miembro dentro del lote (una foto vieja no reactiva a un miembro vencido). Un curso oculto (R7) conserva sus matrículas `MEMBERSHIP`; la visibilidad de categorías la repara el repaso periódico (~10 min).
- **Barrido dentro del repaso de A con rotación justa (R4).** Corre bajo el candado de sesión `billing:reconcile` y sin transacción exterior; el orden por `member_subscription.swept_at` evita que filas marcadas sin cambios acaparen el límite de cada vuelta.
- **Plan de PayPal bajo candado de sesión (R5).** `membership:plan:<institución>` es de sesión en una conexión propia (`SessionAdvisoryLock`) y la escritura del id queda condicionada al precio, para no llamar a PayPal dentro de una transacción.
- **Cuenta PENDING y confirmación (R6, R8, R12).** `identity` gana `createPending` y `deleteIfPending`; el enlace de confirmación reutiliza `password_reset_token` vía `auth.AccountConfirmations` (24 h); un alta abandonada con la misma contraseña se reanuda; una PENDING gratuita sin confirmar se cierra a las 24 h.
- **Reembolsos atribuidos al mes de la venta (P4).** Los ingresos por mes se calculan desde `billing_payment.paid_at` y el reembolso resta en el mes de la venta original.
- **`PAST_DUE` puede volver a `ACTIVE` durante los reintentos de PayPal (P7),** como en A: el miembro está dentro de la gracia y PayPal suspende la suscripción si fallan.
- **Pagos de membresía fuera de las vistas de A (R11)** y reembolso manual del portal rechazado para `MEMBERSHIP`: los reembolsos entran solo por webhook.
- **Reembolsos parciales múltiples (R10):** un `REFUND` y un `REVERSAL` por pago (único por pago y tipo); el segundo parcial queda como nota. Pendiente en [[backlog]].
- **Extras de V28 (R9):** `expiring_notified_at`, `swept_at`, `created_account` y `client_ip_hash` (F4, F1), trigger de solo añadir en `ledger_entry`, `ON DELETE CASCADE` en los `tenant_id` y `billing.hold_days` acotado a 0..30.

Aprendizajes en [[aprendizajes]] (sección «Cobros B»); estado en [[estado-actual]].

Relacionado: [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0061-paypal-subscriptions-y-webhook]] · [[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]] · [[0023-matricula-metodos-roles-con-origen]] · [[0065-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]]
