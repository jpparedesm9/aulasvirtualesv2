# Cobros: dinero correcto — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que ninguna venta de membresía deje margen negativo: venta neta (tarifa del procesador y comisión al vender), reembolsos exactos, subida de plan con crédito en días, retiros que revalidan el saldo y ajuste manual del libro mayor.

**Architecture:** Los cambios viven en los módulos existentes `billing`, `membership` y `withdrawal`, sin dependencias nuevas entre ellos: `membership → billing` y `withdrawal → membership, billing` como hoy; `billing` sigue sin importar a ninguno de los dos (la SPI `billing.PayPalSubscriptionHandler` es el puente). Una migración aditiva V43 amplía `ledger_entry` y `billing_payment`. El reparto de una venta es una función pura (`billing.SaleCharges`) y el crédito de subida otra (`billing.internal.UpgradeCredit`).

**Tech Stack:** Java 21, Spring Boot, JdbcClient, Flyway, PostgreSQL, JUnit 5 + AssertJ + Testcontainers; Next.js, next-intl, Vitest.

**Spec:** `docs/superpowers/specs/2026-11-09-cobros-dinero-correcto-diseno.md`

## Global Constraints

- Migración **V43** con primera línea `-- compat: additive`. `ledger_entry` sigue siendo de solo añadir (el trigger `ledger_entry_no_update` no se toca).
- PayPal nunca dentro de una transacción de base de datos. Dinero en centavos enteros; redondeo al centavo más cercano, mitad hacia arriba. USD único.
- `ModularityTest` y `RlsInvariantTest` en verde: `billing` no importa `membership` ni `withdrawal`.
- Valores del diseño: tarifa estimada `billing.processor_fee_bp` = 540 y `billing.processor_fee_fixed_cents` = 30; `billing.hold_days` por defecto 14, rango 0–180; mes = 30 días y año = 365 días en el crédito de subida.
- La migración no sobrescribe valores ya guardados en `platform_setting`.
- Código, comentarios y documentación en español. Copia en `frontend/messages/es.json` y `en.json`; sin colores literales.
- Pruebas backend: `./mvnw -q test -Dtest=<Clase>` desde `backend/` (con Postgres local, añadir `-Dtest.external-db=jdbc:postgresql://127.0.0.1:5432/aulas_test`). Frontend desde `frontend/`: `pnpm exec vitest run <ruta>`, `pnpm exec tsc --noEmit`, `pnpm exec eslint <ruta>`.
- Rama `feat/cobros-dinero-correcto`. Los pasos «Commit» se ejecutan solo si el dueño del repositorio autorizó commits para esta ejecución; si no, el trabajo queda sin confirmar y se anota.

## Review Focus

1. Evento de venta con tarifa negativa, no numérica o mayor que el bruto → se trata como ausente y se estima; tarifa + comisión nunca superan el bruto (Task 2).
2. Pago con un `REFUND` antiguo (`external_ref` nulo, anterior a V43) que recibe otro reembolso → el tope cuenta el antiguo; nunca se debita más que el bruto (Task 3).
3. Dos eventos de reembolso del mismo pago procesados a la vez → el total debitado no supera el bruto (Task 3).
4. Subida con la suscripción vigente sin fin de periodo, con el fin ya pasado (`PAST_DUE`) o con el último cobro reembolsado → crédito 0 y cobro inmediato, sin excepción (Task 5).
5. Retención guardada con un valor entre 31 y 180 → se acepta y se aplica a la venta siguiente; las ventas ya asentadas no cambian de fecha (Task 4).

---

### Task 1: Migración V43

**Files:**
- Create: `backend/src/main/resources/db/migration/V43__dinero_correcto.sql`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/membership/MembershipSchemaTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/billing/BillingSchemaTest.java`

**Interfaces:**
- Produces: columna `ledger_entry.external_ref text`; `billing_payment.fee_cents int`, `fee_estimated boolean`, `commission_pct numeric(5,2)`, `commission_cents int` (nulas por defecto, `>= 0` cuando no son nulas). Tipos de asiento admitidos: los actuales más `PROCESSOR_FEE`, `SALE_COMMISSION`, `COMMISSION_REFUND`. Índices únicos `ledger_entry_sale_once (payment_id, kind) WHERE kind IN ('SALE','PROCESSOR_FEE','SALE_COMMISSION')` y `ledger_entry_external_ref (kind, external_ref) WHERE external_ref IS NOT NULL`. La restricción `UNIQUE (payment_id, kind)` original se elimina.

- [ ] **Step 1: Pruebas que fallan** en `MembershipSchemaTest`:

```java
@Test void ledgerAcceptsTheNewKindsAndSeveralRefundsPerPayment() {
    UUID p = insertMembershipPayment(1000);
    insertEntry(p, "SALE", 1000, null); insertEntry(p, "PROCESSOR_FEE", -84, null); insertEntry(p, "SALE_COMMISSION", -100, null);
    insertEntry(p, "REFUND", -400, "R-1"); insertEntry(p, "REFUND", -600, "R-2"); insertEntry(p, "COMMISSION_REFUND", 40, "R-1");
    assertThatThrownBy(() -> insertEntry(p, "SALE", 1000, null)).isInstanceOf(DuplicateKeyException.class);
    assertThatThrownBy(() -> insertEntry(p, "REFUND", -1, "R-1")).isInstanceOf(DuplicateKeyException.class);
}
```

y en `BillingSchemaTest`: `paymentChargesAreNullableAndNonNegative` (un pago sin cargos entra; `fee_cents = -1` viola el `CHECK`).

- [ ] **Step 2:** `./mvnw -q test -Dtest=MembershipSchemaTest,BillingSchemaTest` → FALLA (el `CHECK` rechaza `PROCESSOR_FEE`).
- [ ] **Step 3:** Escribir `V43__dinero_correcto.sql` con lo descrito en Interfaces. La restricción única original se localiza por catálogo (`pg_constraint`, tipo `u`, tabla `ledger_entry`) porque su nombre es el generado.
- [ ] **Step 4:** Misma orden → PASA. `./mvnw -q test -Dtest=RlsInvariantTest,BackupFlowTest` → PASA.
- [ ] **Step 5: Commit** `feat(cobros): V43, cargos por venta y referencia externa en el libro mayor`

---

### Task 2: Venta neta (tarifa del procesador y comisión al vender)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/billing/SaleCharges.java`
- Modify (bajo `backend/src/main/java/cloud/aulasvirtuales/lms/`): `billing/PayPalSubscriptionHandler.java` (record `Sale`), `billing/BillingTerms.java`, `billing/MembershipPayments.java`, `billing/internal/{BillingTermsImpl,BillingSettings,MembershipPaymentsImpl,PaymentStore,PayPalWebhookService}.java`, `settings/SettingKeys.java`, `settings/internal/SettingRegistry.java`, `membership/internal/{LedgerService,LedgerStore,MemberSubscriptionService}.java`
- Test (bajo `backend/src/test/java/cloud/aulasvirtuales/lms/`): Create `billing/SaleChargesTest.java`; modify `membership/internal/{LedgerServiceTest,MemberLifecycleTest}.java`

**Interfaces:**
- Consumes: columnas de Task 1.
- Produces:
  - `public record SaleCharges(int feeCents, boolean feeEstimated, int commissionPct, int commissionCents)` con `static SaleCharges of(int grossCents, Integer feeFromEvent, int estimatedFeeCents, int commissionPct)` y `int netCents(int grossCents)`.
  - `PayPalSubscriptionHandler.Sale(String saleId, int amountCents, Instant paidAt, Integer feeCents)` (`feeCents` nulo si el evento no trae un `transaction_fee.value` válido).
  - `BillingTerms.estimateProcessorFeeCents(int grossCents) → int`; el comentario de `commissionPct` pasa a «comisión por venta».
  - `MembershipPayments.recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt, SaleCharges charges) → Optional<UUID>`.
  - `MembershipPayments.charges(UUID paymentId) → Optional<PaymentCharges>` con `record PaymentCharges(int amountCents, int commissionCents)` (comisión 0 si la columna es nula).
  - `LedgerService.recordSale(UUID tenantId, UUID paymentId, int grossCents, SaleCharges charges, Instant paidAt) → boolean`; constantes `PROCESSOR_FEE`, `SALE_COMMISSION`, `COMMISSION_REFUND`.
  - `LedgerStore.Entry` gana el componente `String externalRef` (antes de `createdAt`); `insertIfAbsent` usa `ON CONFLICT DO NOTHING` sin objetivo.
  - Ajustes `SettingKeys.BILLING_PROCESSOR_FEE_BP = "billing.processor_fee_bp"` (rango 0–2000, por defecto 540) y `BILLING_PROCESSOR_FEE_FIXED_CENTS = "billing.processor_fee_fixed_cents"` (rango 0–500, por defecto 30).

- [ ] **Step 1: Pruebas que fallan** en `SaleChargesTest`:

```java
@Test void feeFromTheEventAndCommissionOnGross() {
    assertThat(SaleCharges.of(1000, 84, 0, 10)).isEqualTo(new SaleCharges(84, false, 10, 100));
    assertThat(SaleCharges.of(1000, 84, 0, 10).netCents(1000)).isEqualTo(816);
}
@Test void missingNegativeOrOversizedFeeIsEstimated() {   // Review Focus 1
    assertThat(SaleCharges.of(1000, null, 84, 10)).isEqualTo(new SaleCharges(84, true, 10, 100));
    assertThat(SaleCharges.of(1000, -5, 84, 10).feeEstimated()).isTrue();
    assertThat(SaleCharges.of(1000, 1001, 84, 10).feeEstimated()).isTrue();
}
@Test void feePlusCommissionNeverExceedGross() {
    assertThat(SaleCharges.of(100, 95, 0, 10)).isEqualTo(new SaleCharges(95, false, 10, 5));
    assertThat(SaleCharges.of(20, null, 31, 10)).isEqualTo(new SaleCharges(20, true, 10, 0));   // estimación recortada al bruto
}
@Test void commissionRoundsHalfUp() { assertThat(SaleCharges.of(995, 0, 0, 5).commissionCents()).isEqualTo(50); }
```

En `LedgerServiceTest`: `saleWritesThreeEntriesWithTheSameAvailability` (bruto 1000, cargos `(84,false,10,100)`, retención 14 ⇒ `SALE +1000`, `PROCESSOR_FEE −84`, `SALE_COMMISSION −100`, los tres con `available_at = paidAt + 14 días`; saldo pendiente 816) y `repeatedSaleWritesNothing`. En `MemberLifecycleTest`: `saleFreezesTheCommissionOfThePlanInForce` (venta con plan al 8 %; después la institución cambia de plan; los asientos y `billing_payment.commission_pct = 8` no cambian), `exemptTenantPaysTheProcessorFeeButNoCommission`, `saleWithoutFeeInTheEventIsEstimated` (`fee_estimated = true`, `fee_cents = 84` para 1000) y `aFailingCommissionLookupLeavesNoPaymentAndNoEntries` (el webhook relanza; no queda pago ni asiento).

- [ ] **Step 2:** `./mvnw -q test -Dtest=SaleChargesTest,LedgerServiceTest,MemberLifecycleTest` → FALLA (no compila: `SaleCharges` no existe).
- [ ] **Step 3: Implementar.** `PayPalWebhookService.parseSale` lee `resource.transaction_fee.value` con el mismo análisis que el importe (nulo ante cualquier fallo). `BillingTermsImpl.estimateProcessorFeeCents` = `round(bruto × bp / 10000) + fijo`. `MemberSubscriptionService.recordSale` resuelve `terms.commissionPct(tenantId)` y la estimación **antes** de abrir la transacción, y dentro de ella llama a `payments.recordSale(…, charges)` y a `ledger.recordSale(…)`; el resto del método no cambia. `PaymentStore.insertMembershipIfAbsent` escribe las cuatro columnas. `LedgerService.recordSale` omite un asiento de importe 0.
- [ ] **Step 4:** Misma orden → PASA. `./mvnw -q test -Dtest=ModularityTest,MembershipJoinTest,MembershipIncomeTest` → PASA.
- [ ] **Step 5: Commit** `feat(cobros): venta neta, tarifa del procesador y comisión fijadas al vender`

---

### Task 3: Reembolsos y reversiones exactos

**Files:**
- Modify: `billing/PayPalSubscriptionHandler.java` (record `Reversal`), `billing/internal/{PayPalWebhookService,PaymentStore}.java`, `membership/internal/{LedgerService,LedgerStore,MemberSubscriptionService}.java`
- Test: `billing/internal/MembershipBillingApiTest.java`, `membership/internal/LedgerServiceTest.java`

**Interfaces:**
- Consumes: `MembershipPayments.charges(UUID)`, constantes y `Entry.externalRef` de Task 2.
- Produces:
  - `Reversal(UUID paymentId, UUID tenantId, String kind, long amountCents, String externalRef)`.
  - `LedgerService.AVAILABLE_NOW = Instant.EPOCH`: fecha de todo asiento que cuenta de inmediato (reembolso, reversión, devolución de comisión, ajuste).
  - `LedgerService.recordReversal(UUID tenantId, UUID paymentId, String kind, long amountCents, String externalRef, PaymentCharges charges) → long` (centavos debitados; 0 si la referencia ya estaba o no queda nada por reembolsar).
  - `LedgerStore.sumOfPayment(UUID paymentId, String... kinds) → long` (suma con signo).
  - `PaymentStore.refundedCents(UUID paymentId) → long` (positivo; lee `REFUND` + `REVERSAL` de `ledger_entry`, el mismo acoplamiento de lectura que `hasLedgerEntry`, que se elimina). `markRefunded` se llama solo cuando `refundedCents >= amountCents`.
  - Nota del evento `"sin importe por reembolsar: no se asienta"` cuando el tope deja 0. La constante `EXTRA_PARTIAL_REFUND` desaparece.

- [ ] **Step 1: Pruebas que fallan** en `LedgerServiceTest` (pago de 1000 con comisión 100):

```java
@Test void partialRefundsAddUpAndReturnCommissionInProportion() {
    assertThat(ledger.recordReversal(t, p, REFUND, 400, "R-1", charges)).isEqualTo(400);
    assertThat(ledger.recordReversal(t, p, REFUND, 600, "R-2", charges)).isEqualTo(600);
    assertThat(sum(p, REFUND)).isEqualTo(-1000);
    assertThat(sum(p, COMMISSION_REFUND)).isEqualTo(100);
}
@Test void refundPlusReversalNeverExceedThePayment() {
    ledger.recordReversal(t, p, REFUND, 400, "R-1", charges);
    assertThat(ledger.recordReversal(t, p, REVERSAL, 1000, "EV-9", charges)).isEqualTo(600);
    assertThat(ledger.recordReversal(t, p, REFUND, 50, "R-3", charges)).isZero();
}
@Test void repeatedReferenceWritesNothing() {
    ledger.recordReversal(t, p, REFUND, 400, "R-1", charges);
    assertThat(ledger.recordReversal(t, p, REFUND, 400, "R-1", charges)).isZero();
    assertThat(sum(p, REFUND)).isEqualTo(-400);
}
@Test void legacyRefundWithoutReferenceCountsTowardsTheCap() {   // Review Focus 2
    insertLegacyRefund(p, -700);
    assertThat(ledger.recordReversal(t, p, REFUND, 500, "R-1", charges)).isEqualTo(300);
}
@Test void reversalEntriesAreAvailableWhateverTheJvmClockSays() {
    ledger.recordReversal(t, p, REFUND, 400, "R-1", charges);
    assertThat(entries(p, REFUND)).allMatch(e -> e.availableAt().equals(Instant.EPOCH));
}
```

En `MembershipBillingApiTest` (por webhook): `partialRefundKeepsThePaymentCompletedAndAFullOneMarksItRefunded`, `reversalIsKeyedByEventId` (el mismo evento `PAYMENT.SALE.REVERSED` dos veces ⇒ un asiento) y `concurrentRefundsOfOnePaymentNeverExceedIt` (dos hilos, reembolsos de 700 y 600 sobre 1000 ⇒ suma −1000; Review Focus 3).

- [ ] **Step 2:** `./mvnw -q test -Dtest=LedgerServiceTest,MembershipBillingApiTest` → FALLA.
- [ ] **Step 3: Implementar.** En `PayPalWebhookService.saleReversed`: `externalRef` = `resource.id` para `REFUNDED`, id del evento para `REVERSED`; dentro de la transacción y con la fila del pago bloqueada se ofrece a los manejadores y después se marca `REFUNDED` solo si `refundedCents >= amountCents`. Los pagos que no son `MEMBERSHIP` conservan su rama actual. En `LedgerService.recordReversal`: `debit = min(importe, bruto − ya reembolsado)`; devolución de comisión `= round(comisión × debit / bruto)` limitada a `comisión − ya devuelta`, con la misma `externalRef`. `MemberSubscriptionService.recordReversal` obtiene `charges` con `payments.charges(paymentId)` y devuelve la nota cuando el débito es 0 y la referencia es nueva. `recordAdjustment` pasa a fechar con `AVAILABLE_NOW`.
- [ ] **Step 4:** Misma orden → PASA.
- [ ] **Step 5:** Comprobar en el sandbox de PayPal la forma real de `PAYMENT.SALE.REVERSED` (qué es `resource.id`). Si trae un id propio de la reversión, usarlo como `externalRef` y dejar el id del evento como respaldo. Anotar el resultado para el ADR de Task 8. Sin sandbox disponible, queda el id del evento y se anota como pendiente.
- [ ] **Step 6: Commit** `fix(cobros): reembolsos parciales múltiples con tope y devolución de comisión`

---

### Task 4: Retiros sin comisión, saldo revalidado al aprobar y retención de 14 días

**Files:**
- Modify: `withdrawal/internal/{WithdrawalService,WithdrawalSettings}.java`, `shared/error/ErrorCode.java` y sus mensajes (`backend/src/main/resources/messages*.properties`), `billing/internal/BillingSettings.java`, `settings/internal/SettingRegistry.java`, `frontend/src/app/platform/console/billing/withdrawals/[id]/withdrawal-detail.tsx`, `frontend/src/app/tenant/(app)/admin/withdrawals/{withdrawals-view,request-form}.tsx`, `frontend/messages/{es,en}.json`
- Test: `withdrawal/internal/{WithdrawalRequestTest,WithdrawalTransitionsTest}.java`, `membership/internal/LedgerServiceTest.java`, `withdrawal-detail.test.tsx`, `withdrawals-view.test.tsx`

**Interfaces:**
- Produces: `ErrorCode.WITHDRAWAL_BALANCE_NEGATIVE(HttpStatus.CONFLICT, "error.withdrawal.balance-negative")` con propiedad `availableCents`; `WithdrawalSettings.Values.commissionPct()` siempre 0; `BillingSettings.holdDays()` por defecto 14; rango de `BILLING_HOLD_DAYS` 0–180.

- [ ] **Step 1: Pruebas que fallan.**
  - `WithdrawalRequestTest.newRequestHasNoCommission`: solicitud de 5000 ⇒ `commissionCents = 0`, `netCents = 5000`, un único asiento `WITHDRAWAL −5000`.
  - `WithdrawalTransitionsTest.approveIsRefusedWhileTheAvailableBalanceIsNegative`: saldo disponible 5000, solicitud de 5000, asiento `REFUND −600` posterior ⇒ aprobar responde 409 `WITHDRAWAL_BALANCE_NEGATIVE` con `availableCents = -600` y el retiro sigue `REQUESTED`; rechazar deja el saldo disponible en 4400.
  - `WithdrawalTransitionsTest.markPaidIsNeverBlockedByTheBalance`: aprobada, después `REFUND −600` ⇒ marcar pagada responde 200 y el saldo queda en −600.
  - `LedgerServiceTest.holdDaysUpTo180ApplyToTheNextSaleOnly`: ajuste a 45 ⇒ la venta siguiente queda disponible a los 45 días; la anterior conserva su fecha (Review Focus 5).
  - Frontend: el detalle del portal muestra una alerta de peligro con `withdrawals.negativeBalance` cuando `tenantAvailableCents < 0`; las vistas no muestran la fila de comisión cuando es 0.
- [ ] **Step 2:** `./mvnw -q test -Dtest='Withdrawal*Test,LedgerServiceTest'` y `pnpm exec vitest run src/app/platform/console/billing/withdrawals "src/app/tenant/(app)/admin/withdrawals"` → FALLAN.
- [ ] **Step 3: Implementar.** En `WithdrawalService.approve`, dentro de `locked(…)` y antes de `store.approve`, leer `balance.of(w.tenantId()).availableCents()` y lanzar el código nuevo si es negativo. `markPaid` no cambia. Copia `withdrawals.negativeBalance` = «El saldo disponible de la institución es negativo. No transfieras: rechaza la solicitud.» y su equivalente en inglés.
- [ ] **Step 4:** Mismas órdenes → PASAN; `pnpm exec tsc --noEmit` limpio.
- [ ] **Step 5: Commit** `feat(retiros): sin comisión, saldo revalidado al aprobar y retención de 14 días`

---

### Task 5: Subir de plan con crédito en días

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/billing/internal/UpgradeCredit.java`
- Modify: `billing/internal/{SubscriptionService,PaymentStore}.java`, `billing/internal/web/{TenantBillingController,BillingDtos}.java`, `frontend/src/app/tenant/(app)/admin/billing/billing-view.tsx`, `frontend/src/lib/billing/{types,hooks}.ts`, `frontend/messages/{es,en}.json`
- Test: Create `billing/internal/UpgradeCreditTest.java`; modify `billing/internal/SubscriptionFlowTest.java`, `billing-view.test.tsx`

**Interfaces:**
- Produces:
  - `record UpgradeCredit(long creditCents, long freeDays)` con `static UpgradeCredit of(long currentPeriodPriceCents, int currentPeriodDays, Instant nextBilling, long newPeriodPriceCents, int newPeriodDays, Instant now)` y `static final UpgradeCredit NONE = new UpgradeCredit(0, 0)`.
  - `SubscriptionService.previewChange(UUID tenantId, String planCode, SubscriptionPeriod period) → ChangePreview` con `record ChangePreview(boolean upgrade, long creditCents, Instant firstChargeAt)` (`firstChargeAt` = ahora si es subida sin crédito; fin del periodo actual si no es subida).
  - `GET /api/tenant/billing/checkout/preview?planCode=&period=` (mismo permiso que `POST /checkout`) → `ChangePreview`.
  - `PaymentStore.latestOfSubscription(UUID subscriptionId) → Optional<Payment>`.

- [ ] **Step 1: Pruebas que fallan** en `UpgradeCreditTest`:

```java
Instant now = Instant.parse("2026-01-01T00:00:00Z");
@Test void annualBasicWithElevenMonthsLeftBuys49DaysOfAnnualCampus() {
    UpgradeCredit c = UpgradeCredit.of(25_000, 365, now.plus(Duration.ofDays(334)), 169_000, 365, now);
    assertThat(c.creditCents()).isEqualTo(22_877);   // 25 000 × 334 / 365
    assertThat(c.freeDays()).isEqualTo(49);
}
@Test void lessThanOneDayOfCreditChargesNow() {
    assertThat(UpgradeCredit.of(2_500, 30, now.plus(Duration.ofHours(6)), 16_900, 30, now).freeDays()).isZero();
}
@Test void pastOrMissingNextBillingGivesNothing() {   // Review Focus 4
    assertThat(UpgradeCredit.of(2_500, 30, now.minusSeconds(1), 16_900, 30, now)).isEqualTo(UpgradeCredit.NONE);
    assertThat(UpgradeCredit.of(2_500, 30, null, 16_900, 30, now)).isEqualTo(UpgradeCredit.NONE);
}
```

En `SubscriptionFlowTest`: `upgradeStartsBillingAfterTheCreditDays` (Básico anual vigente con 334 días por delante; checkout de Campus anual ⇒ `FakePayPal` recibe `start_time` = ahora + 49 días ± 1 min; tras aprobar, el plan vigente es Campus), `upgradeFromACouponChargesNow` (`start_time` nulo), `upgradeAfterARefundedLastChargeGivesNoCredit`, `upgradeFromPastDueChargesNow`, `secondUpgradeKeepsTheValueOfTheFreeDays` (Básico → Pro con días gratis → Campus: crédito = días hasta el primer cobro de Pro × precio diario de Pro), `downgradeStillStartsAtPeriodEnd` y `previewMatchesWhatCheckoutSends`. Frontend: el diálogo de confirmación de una subida muestra el crédito con formato de moneda y la fecha del primer cobro que devuelve `preview`.

- [ ] **Step 2:** `./mvnw -q test -Dtest=UpgradeCreditTest,SubscriptionFlowTest` → FALLA.
- [ ] **Step 3: Implementar.** Precio del periodo: mensual = `plan.monthlyPriceCents()`, anual = `BillingSettings.annualPriceCents(mensual)`; días 30 o 365. `nextBilling` = `currentPeriodEnd` de la suscripción vigente. En `SubscriptionService.checkout`, cuando `isUpgrade(planActual, planNuevo)` y la vigente es `PAYPAL`: `startTime = freeDays >= 1 ? now + freeDays días : null`; en cualquier otro caso se conserva el cálculo actual. Crédito 0 si `latestOfSubscription` de la vigente está `REFUNDED`. `previewChange` llama a la misma función. Copia `admin.billing.upgradeBody`: «El nuevo plan se activa ahora mismo. Lo que queda de tu plan actual ({credit}) se descuenta en días: el primer cobro será el {date}.» y `upgradeBodyNow`: «El nuevo plan se activa y se cobra ahora mismo.»
- [ ] **Step 4:** Misma orden → PASA; `pnpm exec vitest run "src/app/tenant/(app)/admin/billing"` → PASA.
- [ ] **Step 5: Commit** `fix(cobros): subir de plan descuenta lo pagado en días en lugar de regalar el periodo`

---

### Task 6: Ajuste manual del libro mayor desde el portal

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/withdrawal/internal/web/PlatformLedgerController.java`, `frontend/src/app/platform/console/billing/subscriptions/[id]/ledger-adjustment-dialog.tsx`
- Modify: `membership/Ledger.java`, `membership/internal/LedgerService.java`, `frontend/src/app/platform/console/billing/subscriptions/[id]/tenant-billing-view.tsx`, `frontend/messages/{es,en}.json`
- Test: Create `withdrawal/internal/web/PlatformLedgerControllerTest.java`; modify `tenant-billing-view.test.tsx`

**Interfaces:**
- Consumes: `LedgerService.AVAILABLE_NOW` (Task 3).
- Produces: `Ledger.adjust(UUID tenantId, long amountCents, String note) → UUID`. `POST /api/platform/billing/tenants/{id}/ledger-adjustments` con cuerpo `{ "amountCents": long, "note": string }` → 201 `{ "id": uuid, "availableCents": long, "pendingCents": long }`; mismas reglas de acceso que `PlatformWithdrawalController`; auditoría `billing.ledger.adjust` en `platform_audit` con importe y nota. El controlador vive en `withdrawal` porque `billing` no puede depender de `membership`.

- [ ] **Step 1: Pruebas que fallan** en `PlatformLedgerControllerTest`: `adjustmentChangesTheBalanceAtOnceAndIsAudited` (+2500 ⇒ 201, saldo disponible +2500, fila de auditoría), `negativeAdjustmentIsAllowed`, `zeroAmountOrBlankNoteOrNoteOver500Is422`, `amountBeyondTenMillionCentsIs422`, `unknownTenantIs404`, `tenantUserIsForbidden`. Frontend: el botón «Registrar ajuste» abre el diálogo, exige nota y, al confirmar, refresca el saldo mostrado.
- [ ] **Step 2:** `./mvnw -q test -Dtest=PlatformLedgerControllerTest` → FALLA (404).
- [ ] **Step 3: Implementar.** `|amountCents|` entre 1 y 10 000 000; nota de 1 a 500 caracteres tras recortar.
- [ ] **Step 4:** Misma orden → PASA; `./mvnw -q test -Dtest=ModularityTest` → PASA; vitest del detalle → PASA.
- [ ] **Step 5: Commit** `feat(portal): ajuste manual del libro mayor con nota y auditoría`

---

### Task 7: Lo que se ve (ingresos netos, oferta, pagos del portal, textos)

**Files:**
- Modify: `membership/internal/{LedgerStore,LedgerService,MembershipOfferService}.java`, `membership/internal/web/{MembershipDtos,TenantMembershipController}.java`, `billing/MembershipPayments.java`, `billing/internal/PaymentStore.java`, `withdrawal/internal/PlatformPaymentsQueries.java`, `withdrawal/internal/web/PlatformPaymentsController.java`, `billing/internal/web/PlatformBillingController.java` (rama del reembolso manual), `frontend/src/app/tenant/(app)/admin/income/income-view.tsx`, la vista de la oferta de membresía, `frontend/src/app/platform/console/billing/payments/payments-view.tsx`, `frontend/src/components/landing/pricing-section.tsx`, `frontend/messages/{es,en}.json`
- Test: `membership/internal/{MembershipIncomeTest,MembershipOfferTest}.java`, las pruebas existentes de pagos del portal en `withdrawal/internal/web/`, `income-view.test.tsx`, `payments-view.test.tsx`

**Interfaces:**
- Consumes: asientos y columnas de Tasks 1–3; `BillingTerms.estimateProcessorFeeCents` y `commissionPct`.
- Produces:
  - `LedgerStore.MonthTotal(String month, long grossCents, long refundsCents, long feesCents, long commissionCents, long netCents)`; `commissionCents` ya descuenta `COMMISSION_REFUND`; `netCents = bruto − reembolsos − tarifas − comisión`.
  - `MonthView` y `PaymentRow` ganan `feeCents`, `commissionCents`, `netCents`; `MembershipPayment` gana `feeCents` y `commissionCents` (0 si nulos).
  - `OfferView` gana `estimatedNetCents` (precio − tarifa estimada − comisión del plan vigente; 0 si el precio es 0).
  - Pagos del portal: categoría y filtro `ADDON_PACK`; total «comisión de la plataforma» = `Σ SALE_COMMISSION − Σ COMMISSION_REFUND` del rango, en positivo; el reembolso manual de un `ADDON_PACK` produce su fila `REFUND` como el de `PLATFORM_PLAN`.

- [ ] **Step 1: Pruebas que fallan.** `MembershipIncomeTest.monthShowsGrossFeesCommissionAndNet` (venta de 1000 con cargos 84 y 100 y reembolso de 400 ⇒ mes: bruto 1000, reembolsos 400, tarifas 84, comisión 60, neto 456). `MembershipOfferTest.offerShowsWhatTheInstitutionReceives` (precio 1000, plan al 8 % ⇒ `estimatedNetCents = 836`). Portal: `packPaymentsHaveTheirOwnBucketAndTheirRefundRow` y `platformCommissionComesFromSales`. Frontend: columnas nuevas en ingresos; línea «Recibes ≈ {amount} por cobro» en la oferta; filtro de paquetes en pagos.
- [ ] **Step 2:** `./mvnw -q test -Dtest='MembershipIncomeTest,MembershipOfferTest,PlatformPayments*Test'` y vitest de las tres vistas → FALLAN.
- [ ] **Step 3: Implementar.** Copia: `landing.pricingCommission` → «Vende membresías: {pct} % de comisión por venta»; `admin.billing.sellAnyPlan` → «Vende membresías en cualquier plan: pagas comisión por venta y la tarifa del procesador de pagos.»; el texto del ajuste `billing.withdrawal_commission_pct` en el portal → «Comisión por venta (planes sin comisión propia)». Buscar con `grep -n "al retirar" frontend/messages/es.json` y `grep -n "withdraw" frontend/messages/en.json` y corregir cada aparición que hable de comisión.
- [ ] **Step 4:** Mismas órdenes → PASAN; `pnpm exec tsc --noEmit` y `pnpm exec eslint src` limpios.
- [ ] **Step 5: Commit** `feat(cobros): ingresos netos, estimación en la oferta y pagos del portal por comisión de venta`

---

### Task 8: Verificación completa y documentación

**Files:**
- Create: `memory/decisions/0104-venta-neta-comision-al-vender-y-credito-de-subida.md`
- Modify: `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md` si lista los ADR, `docs/deploy.md`, `CHANGELOG.md`, `infra/smoke-withdrawals.sh` si comprueba la comisión del retiro

- [ ] **Step 1:** `cd backend && ./mvnw -B verify` → BUILD SUCCESS. `cd frontend && pnpm test && pnpm exec tsc --noEmit && pnpm exec eslint src` → sin fallos.
- [ ] **Step 2:** ADR-0104 con la skill `obsidian:obsidian-markdown` y las properties `tipo: adr`, `estado: aceptada`, `fecha`, `tags`: decisión, alternativas descartadas (acreditar bruto y subir comisiones; comisión al retirar; cobrar la subida sin crédito; bloquear «marcar pagado») y consecuencias; wikilinks a [[0060-modelo-de-negocio-dos-modos-de-institucion]], [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]], [[0068-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] y [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]]; resultado de la comprobación de sandbox de Task 3.
- [ ] **Step 3:** `estado-actual.md` (campo `actualizado` y qué cambió) y `aprendizajes.md` (sección «Cobros: dinero correcto»).
- [ ] **Step 4:** `docs/deploy.md`, sección nueva: V43 aditiva; **paso manual** tras desplegar: en el portal, revisar `billing.hold_days` (ponerlo en 14 si está guardado en 7) y `billing.withdrawal_commission_pct` (ahora es la comisión global por venta); ajustes nuevos de tarifa estimada; sin variables de entorno nuevas. `CHANGELOG.md` con la entrada de la versión.
- [ ] **Step 5: Commit** `docs(cobros): ADR-0104, despliegue y memoria de «dinero correcto»`
