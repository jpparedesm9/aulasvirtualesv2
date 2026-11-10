# Cobros: cancelación de suscripciones — plan de implementación

> **Nota de integración (2026-11-10):** al integrar `main` (`97f5a8ed`) en la rama, la migración de este proyecto pasó de `V44__cancelacion.sql` a **`V45__cancelacion.sql`** (`main` ya tenía `V44__theme_catalog_contrast.sql`, aplicada en producción) y su ADR de 0105 a **[[0107-baja-con-intencion-primero-y-sucesora]]** (`main` ya tenía 0105 y 0106). La etiqueta prevista pasa de `v2.1.0` a **`v2.2.0`**. Los asuntos de commit citados abajo conservan el nombre con el que se hicieron.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que una baja nunca se pierda ni siga cobrando: intención registrada antes de PayPal con reintento, corte del cobro al suspender usuarios e instituciones, «mantener mi suscripción», cancelación y reembolso por la institución, y motivo de baja.

**Architecture:** la baja se guarda en la propia fila de la suscripción (`member_subscription` y `tenant_subscription`) como petición + confirmación de PayPal; `cancel_at_period_end` sigue siendo la marca «no se renueva». Un tic de 10 minutos del repaso de `billing` reintenta lo pendiente. `identity` y `tenancy` publican eventos de cambio de estado tras el commit; `membership` y `billing` reaccionan. «Mantener» es una fila sucesora que empieza a cobrar al fin del periodo de la cancelada.

**Tech Stack:** Java 21, Spring Boot, `JdbcClient`, Flyway, PostgreSQL, Testcontainers, `FakePayPal`; Next.js, next-intl, Vitest (Node 24 de `~/.nvm/versions/node/v24.14.0/bin`).

**Spec:** `docs/superpowers/specs/2026-11-10-cobros-cancelacion-de-suscripciones-diseno.md` (la autoridad; ante un conflicto con este plan, manda el spec).

Rutas de backend relativas a `backend/src/main/java/cloud/aulasvirtuales/lms/` salvo que empiecen por `backend/` o `frontend/`.

## Global Constraints

- PayPal nunca dentro de una transacción de base de datos. Toda escritura relee la fila bajo su bloqueo (`membership:sub:<id>` o el de institución de billing) en una transacción corta, como hace hoy `MemberSubscriptionService`.
- Toda operación es idempotente ante webhooks, reintentos y dobles clics.
- Módulos (`ModularityTest`): `identity` y `tenancy` no importan `membership` ni `billing`; `billing` no importa `membership`; solo se usa el paquete raíz de otro módulo. Reacciones entre módulos: evento publicado tras el commit o SPI (`PayPalSubscriptionHandler`).
- El libro mayor es de solo añadir; un reembolso se asienta una vez, con el id del reembolso de PayPal como `external_ref` (`LedgerService.recordReversal`).
- Tablas de dinero y suscripciones: globales, sin RLS, con `tenant_id` explícito.
- Migración única `V45__cancelacion.sql`, cabecera `-- compat: additive` (columnas nulas y un índice más laxo; el backend anterior sigue funcionando). Si quien implementa encuentra que no lo es, la etiqueta como `breaking` y lo reporta.
- Mensajes de error y avisos en `messages.properties` y `messages_en.properties`; textos de interfaz en `frontend/messages/es.json` y `en.json`. Sin rayas largas ni punto y coma en los textos.
- Cancelar son dos clics como máximo; el motivo es opcional y nunca bloquea. Nada de ofertas de retención.
- Acceso tras la baja: hasta `current_period_end`, sin gracia (ya es así en `inForce` para las marcadas).
- Commits en español con prefijo convencional y `Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>`. Nunca `git push`.
- Pruebas existentes que afirmen la conducta antigua (502 al fallar PayPal en la baja, `CANCELLED` al suspender la institución) se actualizan a la del spec dentro de la tarea que la cambia.

## Review Focus

Casos que el spec implica y que más probablemente muerdan; cada uno tiene su prueba en la tarea indicada.

1. **Doble clic en cancelar, o cancelar mientras llega el webhook de PayPal:** una sola petición registrada, un solo aviso, sin error (Tarea 3).
2. **PayPal caído durante horas con la baja pedida:** el miembro la ve hecha y ningún repaso le alarga el periodo aunque PayPal siga diciendo `ACTIVE` (Tarea 3).
3. **Cobro ejecutado segundos antes de pedir la baja cuyo aviso llega después:** se conserva y extiende el periodo; no se reembolsa (Tarea 4).
4. **La respuesta del reembolso y su webhook llegan a la vez:** un solo asiento `REFUND` (Tarea 5).
5. **Usuario suspendido que tenía una cancelada vigente y su sucesora ya aprobada:** ninguna de las dos vuelve a cobrar (Tarea 9).

---

### Task 1: Datos de la baja (V45) y lectura en los almacenes

**Files:**
- Create: `backend/src/main/resources/db/migration/V45__cancelacion.sql`
- Create: `billing/CancelOrigin.java`, `billing/Cancellation.java`
- Modify: `membership/internal/MemberSubscriptionStore.java`, `billing/internal/SubscriptionStore.java`, `billing/internal/PaymentStore.java`
- Test: pruebas de los dos almacenes (o las de integración equivalentes que ya existan) y prueba de migración junto a las de V43

**Interfaces:**
- Produces:
  - `enum CancelOrigin { SELF, ADMIN, USER_SUSPENDED, TENANT_SUSPENDED, PAYPAL, PLATFORM }`
  - `record Cancellation(Instant requestedAt, CancelOrigin origin, String reasonCode, String reasonText, UUID actor, String note, Instant confirmedAt)` con `boolean pending()` (= `confirmedAt == null`).
  - `MemberSub` y `Sub` ganan `Cancellation cancellation` (nula si no se pidió) y `MemberSub` gana `UUID succeedsId`. Los `with(...)` existentes conservan ambos.
  - En los dos almacenes: `boolean requestCancel(UUID id, Cancellation c)` (pone `cancel_at_period_end = true` y los campos solo si `cancel_requested_at IS NULL`; devuelve si escribió), `void confirmCancel(UUID id, Instant at)` (solo si está pendiente), `List<…> pendingCancels(int limit)` (abiertas, de PayPal con id, pedidas y sin confirmar, las más antiguas primero).
  - `MemberSubscriptionStore`: `List<MemberSub> openAllOf(UUID tenantId, UUID userId)` (ordenadas por `created_at`), `Optional<MemberSub> successorOf(UUID id)` (abierta con `succeeds_id = id`). `openOf` pasa a devolver la más antigua de las abiertas.
  - `PaymentStore.Payment` gana `boolean lateCharge`.

- [ ] **Step 1: prueba de migración** que falla: tras V45 existen en ambas tablas `cancel_requested_at`, `cancel_origin`, `cancel_reason_code`, `cancel_reason_text`, `cancel_actor`, `cancel_note`, `cancel_confirmed_at`; en `member_subscription`, `succeeds_id`; en `billing_payment`, `late_charge boolean NOT NULL DEFAULT false`; el índice `member_sub_one_open` ya no existe y `member_sub_one_renewing` es único sobre `(tenant_id, user_id) WHERE status IN ('PENDING','ACTIVE','PAST_DUE') AND NOT cancel_at_period_end`.
- [ ] **Step 2:** ejecutar y ver que falla.
- [ ] **Step 3: escribir V45.** `cancel_origin` con `CHECK` sobre los seis valores; `cancel_reason_code` ≤ 40, `cancel_reason_text` y `cancel_note` ≤ 500 (`CHECK char_length`); `succeeds_id uuid REFERENCES member_subscription(id)`. Filas ya marcadas (`cancel_at_period_end`) quedan con los campos nulos.
- [ ] **Step 4: pruebas de almacén** que fallan: `requestCancel` dos veces escribe una; `confirmCancel` sobre una no pendiente no cambia nada; `pendingCancels` no devuelve confirmadas, terminales ni sin id de PayPal; con una marcada y una sucesora abiertas, insertar una **tercera** abierta sin marcar lanza `DataIntegrityViolationException`; `openAllOf` devuelve las dos y `successorOf` la segunda.
- [ ] **Step 5:** implementar records, columnas en `COLS`/`map`/`insert`/`update` y los métodos. Pruebas del módulo verdes.
- [ ] **Step 6:** `./mvnw -q -B -Dtest='*Store*,*Migration*,ModularityTest' test` verde. Commit `feat(cobros): V44 y datos de la baja en las suscripciones`.

### Task 2: Reembolso de una venta en PayPal

**Files:**
- Modify: `billing/internal/paypal/PayPalClient.java`, `billing/PayPalGateway.java` y su implementación, el doble `FakePayPal` de pruebas
- Test: prueba del cliente junto a las existentes de `PayPalClient`; prueba del gateway

**Interfaces:**
- Produces:
  - `PayPalClient.Refund refundSale(PayPalConfig c, String saleId, String requestId)` con `record Refund(String id, String state, int amountCents)`. Reembolso total: `POST /v1/payments/sale/{saleId}/refund` con cuerpo `{}` y cabecera `PayPal-Request-Id: requestId` (idempotencia). **Verificar ruta, cuerpo y forma de la respuesta contra la documentación vigente de PayPal antes de escribir** y dejar el enlace en el Javadoc; si difiere, manda la documentación.
  - `PayPalGateway.RefundResult refundSale(String saleId, String idempotencyKey)` con `record RefundResult(String refundId, int amountCents)`; un fallo lanza `DomainException(PAYPAL_ERROR)` con la propiedad `status`.
  - `PayPalGateway.createSubscription(String planId, String customId, Instant startTime, String returnUrl, String cancelUrl)` (sobrecarga con inicio futuro; la existente delega con `null`).
  - `FakePayPal`: registra los reembolsos por `saleId`, devuelve el mismo `refundId` para la misma clave de idempotencia y permite programar un fallo, igual que hace hoy con las bajas.

- [ ] **Step 1:** pruebas que fallan: el cliente envía la cabecera de idempotencia y analiza id e importe; un 4xx/5xx se traduce en `PAYPAL_ERROR` con `status`; el gateway con la misma clave devuelve el mismo `refundId`; `createSubscription` con `startTime` lo envía como `start_time`.
- [ ] **Step 2:** ver que fallan. **Step 3:** implementar. **Step 4:** verdes.
- [ ] **Step 5:** commit `feat(cobros): reembolso de una venta e inicio futuro en la pasarela de PayPal`.

### Task 3: Baja de membresía con intención primero y reintento rápido

**Files:**
- Modify: `membership/internal/MemberSubscriptionService.java`, `MembershipNotifier.java`, `MembershipNotificationTypes.java`, `MembershipPayPalHandler.java`, `membership/internal/web/TenantMembershipController.java`, `MembershipDtos.java`, `billing/PayPalSubscriptionHandler.java`, `billing/internal/BillingReconciler.java`, `messages*.properties`, `application.yml`
- Create: `billing/CancelReason.java`
- Test: la prueba existente del ciclo de vida de la membresía, `BillingReconcilerTest`

**Interfaces:**
- Consumes: Task 1.
- Produces:
  - `record CancelReason(String code, String text)` en `billing` (lo usan los dos módulos). Códigos válidos del miembro: `PRICE`, `NOT_USING`, `CONTENT`, `TECHNICAL`, `OTHER` (o nulo). Código desconocido o texto > 500: 400 `VALIDATION`. El texto se recorta; vacío = nulo.
  - `MemberSub cancelByMember(UUID tenantId, UUID userId, CancelReason reason)`.
  - Método reutilizado por las tareas 5, 6, 7 y 9: `MemberSub requestCancel(MemberSub s, CancelOrigin origin, CancelReason reason, UUID actor, String note)`.
  - `PayPalSubscriptionHandler.retryPendingCancels()` (nuevo en el SPI) y un segundo tic en `BillingReconciler`: `@Scheduled(fixedDelayString = "${app.billing.cancel-retry-delay:PT10M}", initialDelayString = "${app.billing.cancel-retry-initial-delay:PT2M}")`, bajo el mismo candado de sesión que el repaso; hasta 500 filas por pasada.
  - `POST /api/tenant/membership/me/cancel` acepta cuerpo opcional `{reasonCode, reasonText}`.
  - Vista del miembro y fila de `GET /members`: `cancelRequestedAt`, `cancelOrigin`, `cancelReasonCode`, `cancelReasonText`; solo la fila de administración lleva además `cancelPending`.
  - Aviso nuevo silenciable a administradores `membership.member-cancelled` (miembro, fecha de fin, motivo).

**Algoritmo de `requestCancel`** (sustituye a «PayPal primero» de `cancelByMember`):
1. Transacción bajo el bloqueo de la fila: si no está abierta o ya tiene baja pedida, devolver la fila tal cual (sin aviso). `PENDING` propia del miembro: 409 `BILLING_STATE` como hoy. Si no es de PayPal: petición confirmada en el acto y `expireNow` (como hoy). Si es de PayPal: petición con `confirmedAt = null`.
2. Fuera de la transacción: `tryCancel`. Si confirma, `confirmCancel`. **Nunca se devuelve 502 al miembro.**
3. Si no queda periodo pagado por delante (`current_period_end` nulo o pasado) y la baja está confirmada: `expireNow`. Sin confirmar, queda abierta y marcada (`inForce` ya la da por no vigente); `expireIfDue` la cerrará al confirmar.
4. Avisos tras el commit, una sola vez: al miembro `cancelled` (origen `SELF` o `PAYPAL`) y a los administradores `memberCancelled` con el motivo (origen `SELF`).

**Otros cambios obligados en el mismo servicio:**
- `activate(...)`: con baja pedida **no mueve** `current_period_start` ni `current_period_end` (hoy los toma de PayPal y alargaría el periodo); reintenta la baja y, si PayPal confirma, `confirmCancel`.
- `remoteEnded(...)`: si marca por primera vez, registra origen `PAYPAL` ya confirmado; si la baja estaba pendiente, la confirma.
- `keepOpenFlagged(...)`: registra origen `PLATFORM` pendiente si no había petición.
- `retryPendingCancels()`: por cada `pendingCancels`, lee PayPal; `notCharging` o 404 ⇒ `confirmCancel`; si sigue cobrando, `tryCancel` y confirma si lo logra. Un fallo en una fila se registra y sigue con la siguiente.

- [ ] **Step 1: pruebas que fallan** (con `FakePayPal`):
  - baja con PayPal bien: marcada, `cancellation.origin == SELF`, motivo guardado, `confirmedAt` no nulo, `isActiveMember` verdadero hasta el fin, avisos `cancelled` y `memberCancelled` una vez;
  - baja con PayPal fallando: **no lanza**, fila marcada y `pending()`; `retryPendingCancels()` con PayPal ya bien la confirma;
  - *Review Focus 1:* dos `cancelByMember` seguidos, y uno cruzado con `apply(CANCELLED)`: una petición, un aviso de cada tipo, sin excepción;
  - *Review Focus 2:* baja pendiente y `reconcile` con PayPal `ACTIVE` y `nextBillingTime` un mes después: `currentPeriodEnd` no cambia;
  - baja durante la gracia (periodo vencido) con PayPal fallando: `isActiveMember` falso de inmediato; al confirmar pasa a `EXPIRED`;
  - cancelación desde PayPal: origen `PAYPAL`, sin motivo, confirmada;
  - `FREE`/`MANUAL`: inmediata, origen `SELF`;
  - motivo con código desconocido o texto de 501 caracteres: 400.
- [ ] **Step 2:** ver que fallan. **Step 3:** implementar. **Step 4:** pruebas del módulo `membership` y `BillingReconcilerTest` verdes; actualizar la prueba que esperaba 502.
- [ ] **Step 5:** commit `feat(membresías): la baja se registra antes de PayPal, se reintenta cada 10 minutos y guarda motivo y origen`.

### Task 4: Cobro que llega con la baja pedida

**Files:**
- Modify: `billing/MembershipPayments.java` y su implementación, `billing/internal/PaymentStore.java`, `billing/internal/PayPalWebhookService.java`, `membership/internal/MemberSubscriptionService.java`, `billing/PayPalSubscriptionHandler.java` (Javadoc)
- Test: prueba del ciclo de vida de la membresía, `PayPalWebhookServiceTest`

**Interfaces:**
- Consumes: Tasks 1–3.
- Produces:
  - `Optional<UUID> MembershipPayments.recordLateCharge(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt)`: inserta el pago `MEMBERSHIP` con `late_charge = true`, sin cargos; vacío si la venta ya estaba.
  - `List<LateCharge> MembershipPayments.lateChargesToRefund(int limit)` con `record LateCharge(UUID paymentId, String paypalSaleId)`, y el equivalente en `PaymentStore` para los de plan: pagos `late_charge` aún `COMPLETED`.
  - Regla de «cobro tardío»: la suscripción tiene `cancellation.requestedAt` y `sale.paidAt()` es **posterior** a él.

**Conducta (membresía y plan, igual):**
- Cobro tardío: se inserta el pago con `late_charge`, **sin asientos en el libro mayor** y sin extender el periodo ni avisar «pago recibido»; fuera de la transacción se llama a `paypal.refundSale(saleId, "late-" + saleId)` y se reintenta la baja. El saldo de la institución no se toca en ningún momento: la tarifa que PayPal no devuelve la absorbe la plataforma.
- Cuando llega el webhook del reembolso de un pago `late_charge`: se marca `REFUNDED` y `recordReversal` **no asienta nada** (nota en el evento: «cobro tardío: lo absorbe la plataforma»).
- Si `refundSale` falla: se registra con `log.warn` y el tic de 10 minutos (Task 3) reintenta `lateChargesToRefund` con la misma clave de idempotencia.
- Cobro con `paidAt` anterior o igual a la petición: flujo normal de hoy (venta neta, periodo extendido); la baja sigue pedida y vale para el fin del periodo nuevo. Aquí `activate` **sí** debe mover el periodo: la regla de Task 3 («con baja pedida no mueve el periodo») se aplica a las conciliaciones, no a la que sigue a un cobro legítimo recién asentado.

- [ ] **Step 1: pruebas que fallan:**
  - cobro tardío de membresía: pago `late_charge`, `FakePayPal` recibió un reembolso total, `ledger.balance` igual que antes, `currentPeriodEnd` igual;
  - su webhook `PAYMENT.SALE.REFUNDED`: pago `REFUNDED`, cero asientos nuevos;
  - `refundSale` falla y el tic lo reintenta con éxito; un segundo tic no reembolsa de nuevo;
  - *Review Focus 3:* `paidAt` un segundo antes de `requestedAt`, webhook después: asientos `SALE`/`PROCESSOR_FEE`/`SALE_COMMISSION`, periodo extendido, sin reembolso, la baja sigue pedida;
  - cobro tardío de un plan de institución: pago `late_charge`, reembolso pedido, sin aviso «pago recibido», periodo igual.
- [ ] **Step 2–4:** fallan, implementar, verdes (módulos `billing` y `membership`).
- [ ] **Step 5:** commit `feat(cobros): un cobro posterior a la baja se reembolsa solo y lo absorbe la plataforma`.

### Task 5: La institución cancela a un miembro y reembolsa el último pago

**Files:**
- Create: `membership/internal/MemberCancellationService.java`
- Modify: `billing/MembershipPayments.java` y su implementación, `membership/internal/MemberSubscriptionService.java`, `membership/internal/web/TenantMembershipController.java`, `MembershipDtos.java`, `MembershipNotifier.java`, `shared/error/ErrorCode.java`, `messages*.properties`
- Test: `MemberCancellationServiceTest`, prueba web del controlador

**Interfaces:**
- Consumes: Tasks 1–3, `Ledger.balance`, `LedgerService.recordReversal`.
- Produces:
  - `Optional<LastSale> MembershipPayments.lastSale(UUID memberSubscriptionId)` con `record LastSale(UUID paymentId, String paypalSaleId, int amountCents, int commissionCents, String status, Instant paidAt, boolean lateCharge)` (el cobro más reciente).
  - `GET /api/tenant/membership/members/{userId}/cancel-preview` → `{cancellable, periodEnd, refundable, refundDebitCents, refundBlocked}`; `refundBlocked` ∈ `null`, `NO_PAYMENT`, `PERIOD_ENDED`, `ALREADY_REFUNDED`, `INSUFFICIENT_BALANCE`.
  - `POST /api/tenant/membership/members/{userId}/cancel` con `{refundLastPayment: boolean, note: string ≤ 500}` → `{member, refund}`; `refund` ∈ `NONE`, `DONE`, `FAILED`. Ambos con `@perm.has('membership:manage')`.
  - `MemberSubscriptionService.endNowAfterRefund(MemberSub s)`: cierra la fila (`EXPIRED`) y emite `MembershipChanged`, sin los avisos `expired`/`memberLeft`.
  - Aviso al miembro `membership.cancelled-by-admin` (dice si hubo reembolso y hasta cuándo tiene acceso).
  - `ErrorCode.MEMBERSHIP_REFUND_NOT_ALLOWED` (409) con el motivo en la propiedad `reason`.

**Reglas:**
- `refundDebitCents = amountCents − commissionCents` (bruto menos la comisión que se devuelve; la tarifa del procesador no se recupera).
- Reembolsable solo si: hay último cobro `COMPLETED` no `late_charge`, sin ningún `REFUND`/`REVERSAL` asentado, `current_period_end` futuro, y `balance.available + balance.pending ≥ refundDebitCents`.
- Orden: `requestCancel(origin ADMIN, actor, note)` (si ya estaba cancelada, se salta); con reembolso pedido y permitido: `paypal.refundSale(saleId, "admin-" + paymentId)` fuera de transacción; con éxito, en una transacción con la fila del pago bloqueada, `recordReversal(REFUND, amountCents, refundId)` y después `endNowAfterRefund`. El webhook posterior trae el mismo `refundId`: `hasReference` lo descarta y billing marca el pago `REFUNDED` como hoy.
- Reembolso pedido pero no permitido: 409 `MEMBERSHIP_REFUND_NOT_ALLOWED` **antes** de cancelar nada. PayPal rechaza el reembolso: la cancelación queda hecha y la respuesta trae `refund: FAILED`.
- Auditoría con la API de auditoría existente (ver su uso en `withdrawal/internal/LedgerAdjustmentService`): acción `membership.subscription.cancel`, con actor, miembro, nota y resultado del reembolso.

- [ ] **Step 1: pruebas que fallan:**
  - cancelar sin reembolso: origen `ADMIN`, nota y actor guardados, acceso hasta el fin, aviso al miembro;
  - con reembolso: `FakePayPal` reembolsó la venta, saldo baja exactamente `refundDebitCents`, `isActiveMember` falso en el acto, `refund: DONE`;
  - *Review Focus 4:* tras el reembolso llega `PAYMENT.SALE.REFUNDED` con el mismo id: sigue habiendo un solo `REFUND` y un solo `COMMISSION_REFUND` y el pago queda `REFUNDED`; y al revés (webhook antes de asentar): igual;
  - saldo insuficiente, periodo vencido, ya reembolsado, sin pagos: `cancel-preview` dice el motivo y el `POST` con reembolso responde 409 sin cancelar;
  - PayPal rechaza el reembolso: cancelada, `refund: FAILED`, saldo intacto, acceso hasta el fin;
  - miembro que ya había cancelado y conserva acceso: se le puede reembolsar; pierde el acceso;
  - sin `membership:manage`: 403 en ambos endpoints.
- [ ] **Step 2–4:** fallan, implementar, verdes.
- [ ] **Step 5:** commit `feat(membresías): la institución cancela el cobro de un miembro y puede reembolsar el último pago`.

### Task 6: Suspender a un usuario corta su cobro

**Files:**
- Create: `identity/UserStatusChanged.java`, `membership/internal/MembershipSuspensionListener.java`
- Modify: la implementación de `UserAccounts.update` en `identity/internal` (publica el evento), `membership/internal/MemberSubscriptionService.java` (`sweepStep`), `MembershipNotifier.java`, `MembershipNotificationTypes.java`, `messages*.properties`
- Test: prueba de integración nueva `UserSuspensionCancelsMembershipTest`, `ModularityTest`

**Interfaces:**
- Consumes: Task 3 (`requestCancel`).
- Produces:
  - `record UserStatusChanged(UUID tenantId, UUID userId, UserAccount.UserStatusView from, UserAccount.UserStatusView to)`, publicado **tras el commit** por `update(...)` cuando el estado cambia de verdad, sea cual sea el llamador.
  - Oyente en `membership`: con `to == SUSPENDED`, `requestCancel(origin USER_SUSPENDED)` sobre cada abierta de PayPal del usuario en esa institución, y aviso al miembro `membership.cancelled-by-suspension` («tu suscripción se canceló y no habrá más cobros»).
  - Red de seguridad en `sweepStep`: una abierta de PayPal sin baja pedida cuyo usuario está `SUSPENDED` recibe la misma baja (por si el oyente falló).

**Reglas:** levantar la suspensión no hace nada: la fila marcada sigue vigente hasta su fin (`isActiveMember` no mira el estado de la cuenta) y el cobro no se reanuda. Un fallo del oyente se registra y no deshace la suspensión.

- [ ] **Step 1: pruebas que fallan:**
  - `PATCH /api/tenant/users/{id}` a `SUSPENDED` por API, sin más llamadas: `FakePayPal` recibió la baja, fila marcada con origen `USER_SUSPENDED`, aviso enviado;
  - con PayPal fallando: suspensión hecha, baja pendiente, el tic la confirma;
  - volver a `ACTIVE` dentro del periodo: `isActiveMember` verdadero, ninguna llamada nueva a PayPal, sigue marcada;
  - `PENDING → ACTIVE` del alta pública (vía `activateAccount`) no cancela nada;
  - el barrido cancela la de un usuario suspendido cuyo evento se perdió.
- [ ] **Step 2–4:** fallan, implementar, verdes; `ModularityTest` verde.
- [ ] **Step 5:** commit `feat(membresías): suspender a un usuario cancela su cobro en PayPal`.

### Task 7: Plan de la institución: motivo, intención primero y «Mantener mi plan»

**Files:**
- Modify: `billing/internal/SubscriptionService.java`, `billing/internal/web/TenantBillingController.java`, `BillingDtos.java`, `billing/internal/BillingReconciler.java`, `messages*.properties`
- Test: `SubscriptionServiceTest`, prueba web del controlador

**Interfaces:**
- Consumes: Task 1, Task 3 (tic de reintento, `CancelReason`).
- Produces:
  - `void cancel(UUID tenantId, UUID actor, CancelReason reason)`; códigos válidos: `PRICE`, `NOT_USING`, `MISSING_FEATURE`, `SWITCHING`, `OTHER`. `POST /api/tenant/billing/cancel` acepta `{reasonCode, reasonText}` opcional.
  - `void cancelForSuspension(UUID tenantId)` (lo usa Task 8): la misma baja con origen `TENANT_SUSPENDED`, sin motivo ni aviso «cancelaste tu plan».
  - `Checkout keep(UUID tenantId, UUID actor)` y `POST /api/tenant/billing/keep`: contrata el mismo plan y periodicidad de la vigente cancelada, con inicio en su `current_period_end`. 409 `BILLING_STATE` si la vigente no está cancelada, no es de PayPal, ya hay un cambio programado o el plan ya no se puede contratar.
  - `BillingReconciler` reintenta en el tic de 10 minutos las `pendingCancels` de `tenant_subscription` con la misma lógica que Task 3.
  - El resumen (`Overview` y su DTO) expone `cancelRequestedAt`, `cancelReasonCode`, `cancelReasonText`, `cancelOrigin` y `keepAvailable`.

**Reglas:**
- La vigente (`ending`): petición registrada en la transacción **antes** de PayPal; si PayPal no confirma, queda pendiente y `cancel` no lanza. Las aún no vigentes siguen como hoy.
- `isUpgrade(from, to)` devuelve `false` cuando `from.id().equals(to.id())`: mantener el mismo plan nunca es subida ni da crédito, tenga o no tope de usuarios. `previewChange` hereda la corrección.
- `activate(...)` con baja pedida no mueve el periodo (misma regla que Task 3).

- [ ] **Step 1: pruebas que fallan:**
  - cancelar con motivo: guardado, plan vigente hasta el fin, después `plans.free()`;
  - cancelar con PayPal fallando: no lanza, pendiente, el tic confirma;
  - `keep` sobre un plan sin tope de usuarios: `Start.upgrade == false`, sin crédito, inicio en el fin del periodo; tras aprobar, el plan no tiene hueco;
  - `isUpgrade(p, p)` falso para un plan con `maxUsers == null`;
  - `keep` sin plan cancelado: 409.
- [ ] **Step 2–4:** fallan, implementar, verdes.
- [ ] **Step 5:** commit `feat(cobros): motivo de baja del plan, baja que no se pierde y mantener el mismo plan sin crédito`.

### Task 8: Suspender una institución corta su plan y las membresías de sus miembros

**Files:**
- Create: `tenancy/TenantStatusChanged.java`, `billing/internal/TenantSuspensionListener.java`, `membership/internal/TenantSuspensionListener.java`
- Modify: `tenancy/internal/TenantAdminService.java`, `membership/internal/MemberSubscriptionService.java`, `MemberSubscriptionStore.java`, `MembershipNotifier.java`, `messages*.properties`
- Test: `TenantSuspensionCancelsBillingTest` (integración), pruebas existentes de `closeForSuspendedTenant`

**Interfaces:**
- Consumes: Tasks 1, 3 y 7 (`cancelForSuspension`).
- Produces:
  - `record TenantStatusChanged(UUID tenantId, TenantStatus from, TenantStatus to)`, publicado tras el commit por `setStatus`.
  - `int MemberSubscriptionStore.requestCancelForTenant(UUID tenantId, Cancellation c)`: una sola sentencia que marca y registra la petición (origen `TENANT_SUSPENDED`, sin confirmar) en todas las abiertas de PayPal de la institución sin baja pedida; devuelve cuántas.

**Reglas:**
- El oyente de `billing` llama a `cancelForSuspension`. El de `membership` **no llama a PayPal**: solo `requestCancelForTenant` y un aviso por miembro (`membership.cancelled-by-tenant-suspension`). Las llamadas a PayPal las hace el tic de 10 minutos (500 filas por pasada: mil membresías en dos pasadas, dentro de la hora que pide el spec).
- `closeForSuspendedTenant` deja de cerrar en `CANCELLED`: el paso del barrido para instituciones suspendidas pasa a registrar la misma baja. Las filas conservan su periodo: si la institución se reactiva antes del fin, `isActiveMember` vuelve a ser verdadero sin tocar nada. Una `PENDING` se cierra como hoy.
- Reactivar la institución no reanuda ningún cobro.
- Si el módulo de avisos no entrega a miembros de una institución suspendida, no forzarlo: reportarlo como preocupación en el informe de la tarea.

- [ ] **Step 1: pruebas que fallan:**
  - suspender una institución con plan de PayPal y tres membresías: plan marcado con origen `TENANT_SUSPENDED` y baja en `FakePayPal`; las tres membresías con petición pendiente en el acto y confirmadas tras un `retryPendingCancels()`; ninguna en `CANCELLED`;
  - con PayPal fallando para una: esa sigue pendiente y se confirma en el tic siguiente;
  - reactivar dentro del periodo: los miembros vuelven a ser vigentes; nada vuelve a cobrar;
  - 600 membresías (`FakePayPal`): dos tics las dejan todas confirmadas.
- [ ] **Step 2–4:** fallan, implementar, actualizar las pruebas que esperaban `CANCELLED`, verdes; `ModularityTest` verde.
- [ ] **Step 5:** commit `feat(cobros): suspender una institución cancela su plan y las membresías de sus miembros`.

### Task 9: «Mantener mi suscripción» del miembro

**Files:**
- Modify: `membership/internal/MembershipJoinService.java`, `MemberSubscriptionService.java`, `MemberSubscriptionStore.java`, `membership/internal/web/TenantMembershipController.java`, `MembershipDtos.java`, `MembershipNotifier.java`, `messages*.properties`
- Test: `MembershipKeepTest` (integración)

**Interfaces:**
- Consumes: Tasks 1–3, 6 y 8; `PayPalGateway.createSubscription(..., startTime, ...)` de Task 2.
- Produces:
  - `POST /api/tenant/membership/me/keep` → `{approveUrl}`. 409 `BILLING_STATE` si la vigente no tiene baja pedida, no le queda periodo, o la oferta está inactiva o es gratuita.
  - Vista del miembro: `keepAvailable`, `keepPriceCents` (precio de la oferta vigente) y `successor: {status, priceCents, firstChargeAt}` (nula si no hay).

**Reglas:**
- La sucesora es una fila `PENDING` con `succeeds_id` = la cancelada, precio de la oferta de hoy, creada en PayPal con `startTime` = `current_period_end` de la cancelada. No crea cuenta ni consume cupo (`created_account = false`). Una sucesora `PENDING` anterior del mismo miembro se cierra antes de crear otra.
- Al aprobarse: `ACTIVE` con `current_period_start = current_period_end = startTime` (inicio futuro: el primer periodo termina en el primer cobro, misma regla que ADR-0104). Sin avisos de bienvenida ni «miembro nuevo»; un aviso `membership.kept` al miembro.
- `isActiveMember` y `activeMemberIds`: vigente si **alguna** abierta del usuario está en vigor.
- Al vencer la cancelada con sucesora activa: pasa a `EXPIRED` **sin** avisos `expired` ni `memberLeft`.
- Cancelar con sucesora: `cancelByMember` actúa sobre la sucesora; si aún no cobró nunca, se cierra en `CANCELLED` (baja en PayPal con la misma regla de intención primero) y el miembro queda como antes de «mantener».
- Suspensión del usuario (Task 6) y de la institución (Task 8) alcanzan también a la sucesora.

- [ ] **Step 1: pruebas que fallan:**
  - mantener y aprobar: dos filas abiertas, `isActiveMember` verdadero antes, durante y después del relevo; `FakePayPal` creó la sucesora con `start_time` igual al fin de la cancelada; un solo cobro por periodo;
  - precio de la oferta distinto del que pagaba: `keepPriceCents` es el nuevo y la sucesora lo usa;
  - no aprobar: a las 24 h la sucesora se cierra y la cancelada sigue con su fecha;
  - cancelar la sucesora antes de empezar: `CANCELLED`, baja en PayPal, `keepAvailable` vuelve a ser verdadero;
  - al vencer la cancelada con sucesora activa: sin `expired` ni `memberLeft`, matrículas intactas;
  - *Review Focus 5:* usuario con cancelada vigente y sucesora aprobada es suspendido: ambas con baja pedida y la sucesora cancelada en PayPal;
  - oferta desactivada: `keepAvailable` falso y 409.
- [ ] **Step 2–4:** fallan, implementar, verdes (módulos `membership` y `enrollment`).
- [ ] **Step 5:** commit `feat(membresías): mantener la suscripción cancelada con una sucesora que cobra al fin del periodo`.

### Task 10: Interfaz del miembro y de la institución (membresías)

**Files:**
- Modify: `frontend/src/app/tenant/(app)/profile/membership/my-membership.tsx`, `frontend/src/lib/membership/api.ts` y tipos, `frontend/src/app/tenant/(app)/admin/income/income-view.tsx`, el diálogo de suspender de la lista de usuarios de administración (bajo `frontend/src/app/tenant/(app)/admin/users/`), `frontend/messages/es.json`, `en.json`
- Create: `frontend/src/app/tenant/(app)/admin/income/cancel-member-dialog.tsx`
- Test: pruebas Vitest junto a cada componente

**Interfaces:**
- Consumes: endpoints de las tareas 3, 5 y 9.

**Qué debe verse:**
- «Mi membresía»: plan, precio, próximo cobro o «Termina el {fecha}». Un botón: «Cancelar suscripción» (diálogo con el texto «No se te volverá a cobrar. Conservas el acceso hasta el {fecha}.», lista de motivos opcional y texto libre de hasta 500) o «Mantener mi suscripción» (antes de salir a PayPal avisa de que hay que aprobar de nuevo, de la fecha del primer cobro y del precio si cambió). Con sucesora: «Tu suscripción continúa. Primer cobro el {fecha}.» y opción de cancelarla.
- Lista de miembros (Ingresos): columna de estado con precedencia baja pendiente de confirmar › pago fallido › cancelada, termina el {fecha} › activa; origen y motivo de la baja; acción «Cancelar suscripción» que abre `cancel-member-dialog` (nota opcional, casilla «Reembolsar el último pago» con la cifra de `cancel-preview` o desactivada con su explicación). Resumen de motivos de baja de los últimos 30 días (conteo por código, calculado con los datos de la lista o con un endpoint propio si la paginación lo impide).
- Diálogo de suspender usuario: con `membership:manage`, consulta `cancel-preview`; si el usuario paga, muestra «Este miembro tiene una suscripción activa. Se cancelará su cobro.» y la casilla de reembolso; al confirmar con reembolso llama primero al `POST …/cancel` y después al `PATCH` de estado. Sin ese permiso: solo la línea «Si tiene una suscripción activa, se cancelará su cobro.»

- [ ] **Step 1:** pruebas que fallan para cada estado y diálogo (botón correcto por estado; el motivo no es obligatorio; casilla desactivada con cada `refundBlocked`; orden de llamadas al suspender con reembolso; sin permiso no hay casilla).
- [ ] **Step 2–4:** fallan, implementar, `pnpm vitest run`, `pnpm tsc --noEmit` y `pnpm eslint src` limpios.
- [ ] **Step 5:** commit `feat(membresías): cancelar, mantener y reembolsar desde la interfaz`.

### Task 11: Interfaz del plan y bajas pendientes en el portal

**Files:**
- Modify: `frontend/src/app/tenant/(app)/admin/billing/billing-view.tsx`, `frontend/src/lib/billing/api.ts`, `frontend/src/app/platform/console/billing/subscriptions/[id]/tenant-billing-view.tsx`, `withdrawal/internal/PlatformPaymentsQueries.java`, `withdrawal/internal/web/PlatformPaymentsController.java`, `WithdrawalDtos.java`, `frontend/messages/*.json`
- Create: `frontend/src/app/platform/console/billing/pending-cancellations/page.tsx` y su vista; enlace en la navegación de cobros del portal
- Test: Vitest de las vistas; prueba de integración del endpoint

**Interfaces:**
- Consumes: Tasks 4 y 7.
- Produces: `GET /api/platform/billing/pending-cancellations` (rol de plataforma, como los demás de ese controlador) → lista de `{kind: MEMBERSHIP|PLAN|LATE_CHARGE, tenantId, tenantName, subscriptionId, requestedAt, origin, ageHours}`: bajas pedidas sin confirmar de las dos tablas y cobros tardíos aún sin reembolsar. Lectura por SQL desde `withdrawal`, que ya depende de `membership` y `billing`.

**Qué debe verse:**
- «Plan y uso»: «Cancelar plan» con motivo opcional, o «Mantener mi plan» cuando está cancelado (lleva a PayPal).
- Portal: página «Bajas pendientes» con la lista, antigüedad y las de más de 24 h destacadas; vacía dice que no hay ninguna. En el detalle de cobros de una institución: origen y motivo de la baja de su plan.

- [ ] **Step 1:** pruebas que fallan (endpoint: incluye los tres tipos y excluye las confirmadas; vistas: destacado a las 24 h, estado vacío, botón correcto en «Plan y uso»).
- [ ] **Step 2–4:** fallan, implementar, backend y frontend verdes, tipos y lint limpios.
- [ ] **Step 5:** commit `feat(cobros): motivo y mantener plan en la interfaz y bajas pendientes en el portal`.

### Task 12: Documentación y verificación completa

**Files:**
- Create: `memory/decisions/0107-baja-con-intencion-primero-y-sucesora.md` (properties `tipo`, `estado`, `fecha`, `tags`; wikilinks)
- Modify: `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`, `docs/deploy.md` (§38), `CHANGELOG.md` («Sin publicar»)

- [ ] **Step 1:** `./mvnw -B verify` en `backend/` y, en `frontend/`, `pnpm vitest run`, `pnpm tsc --noEmit`, `pnpm eslint src`. Anotar cifras exactas. `MailDispatcherTest.closeWaitsNoLongerThanShutdownWait` es inestable y preexistente: si es el único fallo, repetir esa prueba sola y documentarlo, sin tapar ningún otro.
- [ ] **Step 2:** ADR-0107: intención antes de PayPal, cobro tardío absorbido por la plataforma, sucesora en vez de reactivar en PayPal (y por qué se descartó suspender/reactivar), eventos de `identity` y `tenancy`, reembolso con saldo suficiente. Enlaza [[0104-venta-neta-comision-al-vender-y-credito-de-subida]].
- [ ] **Step 3:** `docs/deploy.md` §38: V45 y su etiqueta de compatibilidad, propiedad nueva `app.billing.cancel-retry-delay`, comprobar que el webhook registrado de PayPal incluye `PAYMENT.SALE.REFUNDED`, humo con sesión, y lo que falta verificar en sandbox (reembolso de una venta de suscripción, baja, suscripción con inicio futuro). Aviso de reversión: con sucesoras creadas, un backend anterior falla para esos miembros.
- [ ] **Step 4:** `estado-actual.md` (campo `actualizado`), `aprendizajes.md`, `backlog.md` (pendientes y menores aplazados), `CHANGELOG.md`.
- [ ] **Step 5:** commit `docs(cobros): ADR-0105, despliegue y memoria de la cancelación de suscripciones`.

---

## Decisiones de este plan que el spec dejaba abiertas o que lo matizan

1. La baja vive en columnas de la propia suscripción, no en una tabla aparte.
2. El reintento rápido es un segundo tic de `BillingReconciler` cada 10 minutos (el spec pide 15 como máximo).
3. La cancelación masiva al suspender una institución marca la intención en una sentencia y deja las llamadas a PayPal al tic.
4. El cobro tardío no toca el libro mayor de la institución (pago marcado `late_charge`), en vez de asentar venta y reembolso con devolución de tarifa. El spec dice «venta más reembolso»; el resultado para la institución es el mismo (saldo intacto) y evita un tipo de asiento nuevo.
5. El «aviso al superadministrador» de un cobro tardío es su aparición en «Bajas pendientes» del portal y una línea de log, no un correo: no hay hoy canal de avisos a la plataforma.
6. El reembolso iniciado por la institución se asienta al responder PayPal; el webhook posterior se descarta por referencia.
7. El plan del spec §4.5 (institución) va después de §4.6 (plan) en el orden de tareas, porque la suspensión reutiliza la baja del plan.
