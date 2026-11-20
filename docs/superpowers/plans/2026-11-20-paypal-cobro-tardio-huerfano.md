# PayPal: el primer cobro tardío sobre una membresía ya cerrada deja de acreditarse (plan de implementación)

> **Para agentes:** SUB-HABILIDAD OBLIGATORIA: usar `superpowers:subagent-driven-development` para ejecutar este plan tarea por tarea. Cada tarea: TDD (prueba que falla primero), commit propio.

**Meta:** cerrar el ítem de prioridad ALTA del backlog «huérfano del cobro tardío de PayPal» (`memory/tasks/backlog.md`, grupo «PagoPlux, revisión final del Plan 1: seguimientos»): hoy, si el pagador aprueba en PayPal una membresía cuya fila local ya se cerró (`CANCELLED` sin haber tenido nunca periodo), PayPal cobra el primer ciclo, `MemberSubscriptionService.recordSale` lo registra como una venta normal, **lo acredita a la institución** (asientos `SALE`, `PROCESSOR_FEE`, `SALE_COMMISSION`) y **no se reembolsa al pagador**; la cuenta de un alta pública ya se borró, nadie lo ve y la página de retorno le dice que «la suscripción no se completó». Debe quedar: ese cobro se registra como **cobro tardío** (sin asientos), se **reembolsa entero** por la tubería que ya existe y la suscripción se cancela en PayPal.

**Arquitectura:** un cambio acotado en `cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionService` que reutiliza la tubería de «cobro tardío» (`PaymentStore.insertLateMembershipIfAbsent`, `LateChargeRefunds`, tic de reintento cada 10 min, lista «Bajas pendientes» del portal, `LATE_CHARGE_ABSORBED`). Sin migración. Una guarda en `closeNow` para una carrera estrecha y un texto de la página de retorno.

**Tecnología:** Spring Boot 4 / Java 21 / Testcontainers (`FakePayPal`, `MembershipTestSupport`); Next 16 / React 19 / vitest / next-intl.

**Spec / origen:** investigación de solo lectura de esta sesión (resumida en cada tarea); ADR [[0061-paypal-subscriptions-y-webhook]] y el de la facturación de membresías (ver `memory/decisions/`, buscar «cobro tardío» y «0107»); `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` §4.6 (el prepago PagoPlux ya rechaza una fila cerrada antes de escribir: no se toca); ADR de la ola 3 [[0134-pagoplux-anular-registro-y-descartar-cuarentena]].

**Fuera de alcance:** el hermano `PLATFORM_PLAN` (`SubscriptionService.closePending` deja la misma forma y `PayPalWebhookService.saleCompleted` acredita un plan), el pedido de paquetes (`PackOrderStore.complete` descarta en silencio una captura sobre un pedido cancelado), que `retireStranded` no marque ni reintente si PayPal no cancela, la nota `unknown subscription`, los huérfanos **ya acreditados** en producción (el plan solo da la consulta de detección y el remedio, ver R7), PagoPlux. Todo eso va al backlog.

## Global Constraints

- **Dinero:** un cobro tardío nunca escribe asientos del libro mayor ni comisión (la plataforma absorbe la tarifa de PayPal, ADR 0107); un cobro legítimo (primera venta de una fila `PENDING`, renovación de una `ACTIVE`) no cambia en nada. Idempotencia: clave de reembolso `late-<saleId>`, unicidad de la venta por `paypal_sale_id`.
- Sin migración (el mecanismo `late_charge` existe desde V45); la imagen anterior (N-1 = `v2.15.1` en los Workers y `v2.15.0` en el backend) debe seguir funcionando.
- Sin PII en logs ni notas: ids (venta, membresía, institución) y la clase de la excepción; nunca correo, nombre ni importe.
- Todo dentro de `write(tenantId, …)` como hoy (RLS); el reembolso, fuera de toda transacción.
- Frontend: i18n es/en con paridad; sin dependencias nuevas.
- Código y comentarios en español. No debilitar aserciones existentes.
- Commits en español, terminan con la línea `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Sin push ni merge.
- Comandos: backend `cd backend && ./mvnw -B test -Dtest='<Clases>'` (Docker en marcha); frontend con Node 24 (`export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`) `cd frontend && pnpm test <ruta>`, `pnpm lint`, `pnpm typecheck`.

## Rulings (decisiones ya tomadas; no reabrir)

- **R1 (qué es un cobro huérfano):** una venta de PayPal de una membresía cuya fila local está **cerrada** (`!status().open()`), **sin baja pedida** (`cancellation() == null`) y que **nunca tuvo periodo** (`currentPeriodEnd() == null`). Una fila así nunca fue miembro y no puede tener un cobro legítimo: el primer cobro legítimo la activa y le da periodo. Se decide por el estado de la fila y **no por la fecha del cobro** (una venta con fecha ilegible sigue siendo huérfana). Si es erróneo, un cobro legítimo se reembolsaría: el predicado exige las tres condiciones a la vez para que no pase.
- **R2 (qué no cambia):** una fila que sí tuvo periodo (cerrada o vencida después de estar activa) conserva las reglas de hoy: cobro tardío tras una baja pedida (`isLateCharge`) y renovación legítima que reabre una `EXPIRED` (`MembershipKeepTest`). Una fila `PENDING` abierta cobra con normalidad.
- **R3 (qué se hace):** se registra como cobro tardío con la misma ruta que un cobro posterior a la baja (`payments.recordLateCharge`, sin asientos, `late_charge = true`), se reembolsa entero con `refundLateCharge` (clave `late-<saleId>`, reintento del tic cada 10 min, visible en «Bajas pendientes» como `LATE_CHARGE` si falla) y se vuelve a pedir la cancelación en PayPal con el motivo «Membresía no vigente» (no «Baja pedida»). La fila sigue `CANCELLED` y la cuenta borrada no se recrea. Nunca se reabre la fila (regla explícita del proyecto, `MembershipKeepTest.aLateChargeOrARowExpiredLongAgoIsNeverReopened`).
- **R4 (visibilidad):** `warn` con ids (venta, membresía, institución) y una nota de evento nueva `ORPHAN_CHARGE` en `paypal_event`. Sin pantalla nueva: si el reembolso falla, queda en «Bajas pendientes» (ya existe). Coste: la plataforma absorbe la tarifa de PayPal de cada huérfano.
- **R5 (orden de eventos):** `PAYMENT.SALE.COMPLETED` antes o después de `BILLING.SUBSCRIPTION.ACTIVATED` termina igual (la conciliación posterior retira la suscripción con `retireStranded`; no cambia). Una segunda venta del mismo huérfano (la cancelación falló y PayPal cobra otro ciclo) también es huérfana y se reembolsa con su propia clave.
- **R6 (carrera con el cierre):** `closeNow` no cierra una fila `PENDING` bajo el bloqueo si ya hay una **venta no tardía** registrada para ella (`payments.lastSale(id)` presente): el cobro legítimo ganó la carrera y la conciliación posterior activa la fila. Si el cambio mínimo y seguro no es evidente en los siete caminos que cierran, la tarea lo dice y no inventa (ver su texto).
- **R7 (huérfanos ya acreditados):** sin código. `docs/deploy.md` da la consulta de detección de solo lectura y el remedio: reembolsar el cobro en el panel de PayPal; el aviso `PAYMENT.SALE.REFUNDED` ya se concilia solo (`saleReversed` → `recordReversal`, con devolución proporcional de la comisión). La consulta la ejecuta el dueño; no se ejecuta contra producción desde el plan.
- **R8 (página de retorno):** el texto `membership.return.failed` deja de decir solo «no se completó»: añade que si PayPal llegó a cobrar algo se reembolsa automáticamente y que conviene mirar el estado en PayPal antes de intentarlo de nuevo. No se promete un plazo.

## Review Focus

- Fila `CANCELLED` sin periodo + `PAYMENT.SALE.COMPLETED`: pago `late_charge = true`, **cero asientos**, un reembolso con la clave `late-<saleId>`, cancelación pedida a PayPal, la fila sigue `CANCELLED`; repetir el mismo evento no duplica ni el pago ni el reembolso.
- Cobro legítimo intacto: la primera venta de una `PENDING` abierta acredita y activa; una renovación de una `ACTIVE` acredita; una fila cerrada **con** periodo conserva el cobro tardío por baja pedida y la reapertura de una `EXPIRED` legítima.
- Venta con fecha ilegible (`paidAtKnown() == false`) sobre una fila huérfana: sigue siendo huérfana.
- El reembolso falla o PayPal cae: el pago queda pendiente de reembolso, el tic lo reintenta y aparece en «Bajas pendientes»; un `PAYMENT.SALE.REFUNDED` posterior se absorbe (`LATE_CHARGE_ABSORBED`) sin mover el libro mayor.
- La cancelación en PayPal falla tras el reembolso: no lanza, deja un `warn`, y el siguiente cobro de esa suscripción también se trata y reembolsa como huérfano (no se acredita nunca).
- Carrera: una venta ya registrada sobre una `PENDING` + un intento de cierre ⇒ la fila no se cierra; sin venta registrada, el cierre funciona como hoy.
- Orden de eventos y alta pública (cuenta ya borrada): el camino huérfano no necesita la cuenta.

## Task 1: el primer cobro sobre una fila cerrada sin periodo es un cobro tardío (backend)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/membership/internal/MemberSubscriptionService.java` (`recordSale`, `isLateCharge`/un predicado nuevo, `refundLateCharge` con el motivo de cancelación como parámetro).
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/membership/internal/MemberLifecycleTest.java` (y, si encaja mejor, una clase nueva `MembershipOrphanChargeTest` con `MembershipTestSupport`; ubicar helpers `pendingPaid`, `activeMember`, `webhook` y los de `FakePayPal`: `registerSale`, `activate`, `refundIds`, `refundRequestIds`, `failRefund`, `refundOutage`).

**Interfaces:**
- Produces: `private static boolean isOrphanCharge(MemberSub fresh)` (R1: `!fresh.status().open() && fresh.cancellation() == null && fresh.currentPeriodEnd() == null`); en `recordSale`, la comprobación pre-bloqueo y la de dentro del bloqueo tratan `isLateCharge(...) || isOrphanCharge(fresh)` como cobro tardío (la ruta existente `payments.recordLateCharge` → `refundLateCharge`); `refundLateCharge(MemberSub s, UUID paymentId, String cancelReason)` (el motivo «Baja pedida» de hoy pasa a ser un argumento; el huérfano usa «Membresía no vigente»); constante de nota `ORPHAN_CHARGE` (junto a `LATE_CHARGE`); `warn` con ids para el huérfano.
- Consume: `payments.recordLateCharge(tenantId, memberSubId, amountCents, saleId, paidAt)` (devuelve el id solo si la venta es nueva), `payments.refundLateCharge(paymentId)`, `subs.byId`, `chargedByPayPal`, `tryCancel`.

- [ ] **Step 1: pruebas que fallan**
  - `anApprovedLateSubscriptionOfAClosedPendingRowIsRefundedAndNeverCredited`: alta pública o con sesión, la fila `PENDING` se cierra (barrido de 24 h o cambio a PagoPlux), después llega la venta: `late_charge = true`, ningún asiento (`SALE`, `PROCESSOR_FEE`, `SALE_COMMISSION` ausentes), un reembolso con la clave `late-<saleId>`, la suscripción de PayPal cancelada con «Membresía no vigente», la fila `CANCELLED`.
  - `theOrphanChargeIsIdempotentAndOrderOfEventsDoesNotMatter` (el mismo evento dos veces; `ACTIVATED` antes y después de la venta ⇒ mismo resultado, un solo pago y un solo reembolso).
  - `anOrphanChargeWithAnUnreadablePaidAtIsStillOrphan` (`paidAtKnown() == false`).
  - `aFailedOrphanRefundStaysPendingAndIsRetriedByTheTick` (`failRefund` / `refundOutage`: el pago queda `late_charge` sin reembolsar; el tic de billing lo reintenta con la misma clave; aparece como `LATE_CHARGE` en `pendingCancellations`; un `PAYMENT.SALE.REFUNDED` posterior da la nota `LATE_CHARGE_ABSORBED` y no toca el libro mayor).
  - `aFailedCancelAfterTheOrphanRefundDoesNotThrowAndTheNextChargeIsOrphanToo`.
  - Guardas de regresión (deben pasar ya y seguir pasando): `aFirstSaleOfAnOpenPendingRowIsStillCreditedAndActivates`, `aRenewalOfAnActiveRowIsStillCredited`, `aClosedRowThatHadAPeriodKeepsTodaysRules` (cobro tardío por baja pedida; la reapertura de una `EXPIRED` legítima, como `MembershipKeepTest:475`).
- [ ] **Step 2: implementar** según las interfaces y R1 a R5; el `warn` lleva solo ids; no se toca la ruta legítima.
- [ ] **Step 3: verificar** — `./mvnw -B test -Dtest='MemberLifecycleTest,MembershipKeepTest,MembershipJoinTest,MembershipPagoPluxJoinTest,BillingReconcilerTest,<la clase nueva si se crea>'` ⇒ verde, salida limpia.
- [ ] **Step 4: commit** — `fix(membership): el primer cobro de PayPal sobre una membresía cerrada sin periodo es un cobro tardío (se reembolsa, no se acredita)`

## Task 2: guarda de `closeNow` contra la carrera con una venta ya registrada (backend)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/membership/internal/MemberSubscriptionService.java` (`closeNow` y, solo si hace falta, los llamadores que reaccionan al resultado).
- Test: `MemberLifecycleTest` o la clase de la tarea 1.

**Interfaces:**
- Consume: `payments.lastSale(memberSubscriptionId)` (la última venta no tardía; ya existe) y el bloqueo de fila de `locked(...)`.
- Produces: bajo el bloqueo, `closeNow` **no cierra** una fila `PENDING` que ya tiene una venta no tardía registrada (R6) y deja que la conciliación posterior la active; el resto de caminos de cierre se comporta como hoy.

- [ ] **Step 1: leer y decidir.** Los caminos que cierran una `PENDING` son siete (barrido `abandonPending`, alta pública que reutiliza la fila, alta con sesión a PagoPlux, sucesor «Keep», cancelar el miembro o la institución una `PENDING` sucesora, `cancelForSuspendedUser`, institución suspendida, fallo al crear en PayPal). Lee cada uno y decide el cambio mínimo y seguro: lo normal es que `closeNow` devuelva la fila sin cerrar y sin borrar la cuenta cuando hay una venta, y que el llamador no emita el aviso de cierre. **Si ese cambio no cabe en la estructura actual sin tocar más de lo previsto, para y responde `DONE_WITH_CONCERNS` o `NEEDS_CONTEXT` con lo que viste; no rediseñes.**
- [ ] **Step 2: pruebas que fallan:** `closeNowDoesNotCloseAPendingRowThatAlreadyHasASale` (venta registrada con la fila aún `PENDING` + intento de cierre por el barrido ⇒ la fila no se cierra, la cuenta no se borra, la conciliación la activa); `closeNowStillClosesAPendingRowWithoutASale` (regresión); y una por cada camino de cierre cuyo resultado la guarda haga distinto, si el Step 1 encuentra alguno.
- [ ] **Step 3: implementar y verificar** — `./mvnw -B test -Dtest='MemberLifecycleTest,MembershipJoinTest,MembershipPagoPluxJoinTest,MembershipKeepTest,TenantSuspensionCancelsBillingTest,UserSuspensionCancelsMembershipTest,MemberCancellationServiceTest,BillingReconcilerTest'` ⇒ verde.
- [ ] **Step 4: commit** — `fix(membership): closeNow no cierra una PENDING que ya tiene una venta registrada`

## Task 3: texto de la página de retorno (frontend)

**Files:**
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (`membership.return.failed`), y la prueba de la vista de retorno si afirma el texto (ubicar con `grep -rn "return.failed\|ReturnView" frontend/src`).

**Interfaces:** consume R8; sin cambios de API.

- [ ] **Step 1: prueba que falla** — la vista en estado `failed` muestra el texto nuevo (es y en) y sigue ofreciendo «Intentarlo de nuevo».
- [ ] **Step 2: implementar** — texto es: «La suscripción no se completó en PayPal. Si PayPal llegó a cobrarte algo, el importe se te reembolsará automáticamente; revisa el estado en tu cuenta de PayPal antes de intentarlo de nuevo.» y su equivalente en inglés.
- [ ] **Step 3: verificar** — `pnpm test <ruta>`, `pnpm lint`, `pnpm typecheck` y la prueba de paridad de i18n ⇒ verde.
- [ ] **Step 4: commit** — `fix(membership): la página de retorno avisa de que un cobro de PayPal sobre una suscripción no completada se reembolsa`

## Task 4: documentación y memoria

**Files:**
- Modify: `docs/deploy.md` (en la sección de PayPal/membresías: qué hace ahora un cobro sobre una fila cerrada, cómo se ve en «Bajas pendientes», la **consulta de detección de huérfanos ya acreditados** (de solo lectura, R7, etiquetada con el esquema que usa) y su remedio, el despliegue sin migración y qué hace el retroceso), `CHANGELOG.md` (añadir al apartado de la próxima versión, que es el de la ola 3 `v2.16.0`; una línea por módulo), `memory/decisions/0135-paypal-cobro-huerfano-sobre-membresia-cerrada.md` (ADR nuevo, `tipo: adr`; **0135 porque el 0134 es el de la ola 3 en esta misma rama**), `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md` (marcar hecho el ítem «ALTA — huérfano del cobro tardío de PayPal»; añadir al grupo de seguimientos los hermanos fuera de alcance: `PLATFORM_PLAN`, pedido de paquetes, `retireStranded` sin marca ni reintento, nota `unknown subscription`, la carrera de cierre si la tarea 2 se cerró con concerns), `memory/knowledge/aprendizajes.md`.

**Interfaces:** consume los nombres de las tareas 1 a 3; el ADR recoge R1 a R8 con el coste si es erróneo, las alternativas descartadas (no cerrar las `PENDING`; reabrir la fila al llegar el cobro; bandeja de operador con reembolso manual; releer PayPal justo antes de cerrar) y los límites (la tarifa de PayPal la absorbe la plataforma; los huérfanos ya acreditados exigen el remedio manual; PayPal no deja invalidar una suscripción sin aprobar, así que detectar y reembolsar es la única defensa completa).

- [ ] **Step 1: escribir** con wikilinks, properties (`tipo`, `estado`, `fecha`, `tags`) y la skill `obsidian:obsidian-markdown`; cada SQL etiquetado con su esquema y probado en un Postgres desechable con el DDL real si es nuevo.
- [ ] **Step 2: verificar** por `grep` que cada nombre, nota y ruta citados existe en el código y que el índice y el README de decisiones listan el ADR 0135.
- [ ] **Step 3: commit** — `docs(membership): cobro huérfano de PayPal sobre una membresía cerrada: deploy, ADR 0135 y memoria`
