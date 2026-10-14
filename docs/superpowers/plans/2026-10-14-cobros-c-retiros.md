# Cobros · Subproyecto C — Retiros, comisión y panel de pagos del portal · Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** El administrador de una institución con saldo disponible en el libro mayor solicita un retiro (PayPal o transferencia); el dinero queda reservado al instante con la comisión de la plataforma (10 % por defecto) congelada en la solicitud; el superadmin la aprueba, la rechaza o la marca pagada (a mano, fuera de la plataforma) desde el portal, con los datos bancarios cifrados y cada lectura auditada; el portal ve además el historial unificado de cobros, reembolsos y retiros y el libro mayor de cada institución.

**Architecture:** Nuevo módulo Spring Modulith `withdrawal` («Retiros») con tablas globales sin RLS (`V29`: `withdrawal`, `withdrawal_event`, FK y único parcial sobre `ledger_entry` de B). Cada escritura toma el bloqueo asesor `withdrawal:tenant:{id}` como primera sentencia de una transacción corta, relee el estado, lee el saldo con `membership.Ledger.balance` (B) y escribe la solicitud y sus asientos (`WITHDRAWAL` −neto, `COMMISSION` −comisión, `ADJUSTMENT` +bruto al devolver). El destino se cifra con una API pública nueva de `settings` (`SecretBox`, misma primitiva AES-GCM y misma `SETTINGS_MASTER_KEY` que los ajustes). Los avisos (campana + correo a la institución, correo a `billing.contact_email`) salen tras el commit. Frontend: «Retiros» en `/admin/withdrawals`; en el portal «Retiros» (cola y detalle), «Pagos» unificado y «Libro mayor» por institución dentro del grupo «Cobros».

**Tech Stack:** Spring Boot 4 + Spring Modulith 2.1 + JdbcClient + Flyway + Jackson 3 (`tools.jackson`) (backend); Next.js 16 + React 19 + TanStack Query + react-hook-form + zod/mini + next-intl + Vitest/axe (frontend); Testcontainers Postgres 17.

**Spec:** `docs/superpowers/specs/2026-10-14-cobros-c-retiros-diseno.md` (vinculante, incluidos los supuestos del §9). Se apoya en `docs/superpowers/specs/2026-10-14-cobros-b-membresias-de-institucion-diseno.md` (§3 `ledger_entry`, §4 `Ledger.balance`) y en A (`docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md`, enmiendas §17). ADR: `memory/decisions/0065-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados.md`.

## Global Constraints

- **Migración única `V29__withdrawals.sql`**, que corre **después de `V28__membership.sql` de B** (usa `ledger_entry`). Tablas **globales, sin RLS ni GRANT** (default privileges, como V27); `tenant_id … REFERENCES tenant(id) ON DELETE CASCADE` (E1 de A). `withdrawal` y `withdrawal_event` se añaden a la exclusión de `RlsInvariantTest.tenantTables` y a `excluded` de `BackupFlowTest`; nunca a `RlsInvariantTest.EXPECTED` ni al respaldo.
- **Módulo `withdrawal`** (`cloud.aulasvirtuales.lms.withdrawal`): depende solo de `membership` (solo `Ledger`), `settings` (`PlatformSettings`, `SettingKeys`, `SecretBox`), `notification`, `access` (`Permissions`), `tenancy` (`TenantLookup`, `TenantInfo`) y `shared`. Ningún módulo depende de `withdrawal`. `ModularityTest` en verde en cada tarea.
- **Capability `withdrawal:manage`** (`Capabilities.WITHDRAWAL_MANAGE`), separada de `membership:manage`; por defecto solo el rol `admin` (recibe `Capabilities.ALL` en `DefaultRoles`; V29 la rellena en los roles `admin` existentes). El portal usa `hasAuthority('PLATFORM_ADMIN')` como todo `/api/platform/**`.
- **Ajustes** (`SettingKeys`, editables en «Planes» del portal de A): `billing.withdrawal_commission_pct` (entero 0–50, **por defecto 10**; sustituye a `billing.payout_fee_pct` de A, V29 renombra la fila), `billing.withdrawal_min_cents` (entero 100–10 000 000, **por defecto 2000**), `billing.contact_email` (opcional, correo simple). La solicitud los lee con `PlatformSettings.fresh()`.
- **Dinero en `long`, centavos USD.** Comisión = `round(gross × pct / 100)` con redondeo de .5 hacia arriba, en enteros: `(gross * pct + 50) / 100` con `Math.multiplyExact`/`Math.addExact`; neto = `gross − comisión`. Porcentaje y comisión se **congelan** en la fila al solicitar; cambiar el ajuste no toca solicitudes existentes.
- **Una solicitud abierta (REQUESTED/APPROVED) por institución**: comprobación bajo el bloqueo + índice único parcial `withdrawal_one_open` como respaldo.
- **Bloqueo:** `pg_advisory_xact_lock(hashtextextended('withdrawal:tenant:' || tenantId, 0))` es la **primera sentencia** de toda transacción de escritura de C y el **único** bloqueo que C toma; nunca se toma dentro de una transacción que ya tenga bloqueos de `billing` o `membership` (orden de A: un bloqueo de familia nueva no se anida en otra).
- **Libro mayor de solo añadir.** C solo inserta en `ledger_entry` filas con `withdrawal_id` no nulo: `WITHDRAWAL` (−neto) y `COMMISSION` (−comisión) al solicitar, `ADJUSTMENT` (+bruto) al rechazar o cancelar. Nunca `UPDATE`/`DELETE`. Los **débitos llevan `available_at = 1970-01-01T00:00Z`** (cuentan como disponibles desde siempre: un débito jamás queda «pendiente», aunque otra transacción lea el saldo con un `now()` anterior); el `ADJUSTMENT` lleva `now()`. Índice único parcial `(withdrawal_id, kind)`. Aprobar y marcar pagada no escriben asientos.
- **Sin HTTP externo dentro de transacciones** (C no llama a PayPal); el cifrado se hace antes de abrir la transacción.
- **Avisos tras el commit** (después de que `TransactionTemplate.execute` devuelva); un fallo se registra con la clase de la excepción y nunca deshace la transición.
- **Datos bancarios:** cifrados con `SecretBox` (AAD `secretbox:withdrawal:{id}`); la API del tenant solo devuelve `destinationHint` («pa***@correo.com» / «···· 1234»); `Destination` y `Destinations.Input` tienen `toString()` redactado; nunca se escriben en logs, avisos, correos ni `platform_audit`; cada lectura descifrada del portal registra `withdrawal.destination.read` (sin datos).
- **Idempotencia:** repetir una transición ya hecha responde 200 sin cambios, sin aviso y sin auditoría; una transición inválida responde 409 `WITHDRAWAL_STATE`; `paid` repetido con otra referencia es 409; una referencia ya usada por otro retiro es 409 `CONFLICT` (`error.withdrawal.reference-taken`).
- **Códigos de error nuevos:** `WITHDRAWAL_STATE` (409), `WITHDRAWAL_OPEN` (409), `WITHDRAWAL_INSUFFICIENT` (409, propiedad `availableCents`), `WITHDRAWAL_BELOW_MIN` (422, propiedad `minCents`), `WITHDRAWAL_UNAVAILABLE` (503, sin `SETTINGS_MASTER_KEY`).
- **Límites:** 5 solicitudes por institución en 24 h contando filas (vale entre réplicas; 429 `RATE_LIMITED` con `retryAfterSeconds`) y `POST /api/tenant/withdrawals` 10/min por IP en `RateLimitFilter`.
- **Pruebas:** las de integración extienden `WithdrawalTestSupport extends BillingTestSupport` (mismo contexto de Spring que las de cobros: **ninguna** `@TestPropertySource`, `@MockitoBean` ni `@DirtiesContext` nueva, por el tope de conexiones de Postgres); cada prueba provisiona sus instituciones y las borra (cascada) y limpia los ajustes que toca; lo puro va en pruebas unitarias sin Spring.
- **Frontend:** i18n es/en con paridad (prueba de paridad por espacio de nombres nuevo); presupuesto ≤ 300 KB por ruta (`pnpm build` lo comprueba); formularios y vistas pesadas en `dynamic()`; WCAG 2.2 AA con `expectNoA11yViolations`. **Node 24** para `pnpm` (`nvm use 24` o `fnm use 24`; `engines.node >=24`).
- **Commits** en español con prefijo (`feat(withdrawal): …`, `test(withdrawal): …`, `feat(frontend): …`, `docs: …`), terminados con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- **Comandos:** backend `cd backend && ./mvnw -q test -Dtest=<Clase>` por tarea (Docker) o con `-Dtest.external-db=jdbc:postgresql://localhost:5433/aulas`; `./mvnw -q verify` al final. Frontend `cd frontend && pnpm test -- <ruta>`, `pnpm typecheck`, `pnpm lint`, `pnpm build`.

## Review Focus

1. **Dos solicitudes simultáneas contra el mismo saldo** nunca reservan más de lo disponible → Tarea 3, `WithdrawalRequestTest.concurrentRequestsNeverExceedTheBalance` (4 hilos de 6 000 sobre 10 000: exactamente 1 creada, saldo 4 000).
2. **Redondeo en el centavo** (`round(gross × pct / 100)`, .5 hacia arriba, sin `double`) y `gross = commission + net` siempre → Tarea 2, `WithdrawalMathTest` (1, 4, 5, 15, 105 centavos; 0 % y 100 %; desbordamiento), y Tarea 3, `WithdrawalRequestTest.roundsHalfUpAtOneCent` contra el `CHECK` de la tabla.
3. **Cambio del porcentaje después de solicitar** no altera la solicitud ni lo que se devuelve al rechazar → Tarea 4, `WithdrawalTransitionsTest.commissionChangeAfterRequestDoesNotTouchIt`.
4. **`paid` doble** (repetición, otra referencia, misma referencia en otro retiro, dos llamadas a la vez) → Tarea 4, `paidIsIdempotentWithTheSameReferenceAndConflictsOtherwise`, `paidReferenceIsUniqueAcrossWithdrawals` y `concurrentPaidCallsRecordOnePaidEvent`.
5. **Saldo negativo tras un reembolso posterior al retiro** bloquea la siguiente solicitud y el portal lo marca → Tarea 4, `negativeBalanceAfterARefundBlocksTheNextRequest`, y Tarea 7, `PlatformWithdrawalControllerTest.listFiltersAndMarksANegativeBalance`.
6. **Datos bancarios nunca en claro** en la API del tenant, la base, los logs, los avisos ni la auditoría → Tarea 3 `bankDestinationIsEncryptedAtRest`, Tarea 5 `noticesAndMailNeverCarryTheDestination`, Tarea 6 `tenantApiOnlyEverShowsTheHintAndNothingIsLogged`, Tarea 7 `detailDecryptsAndAuditsEveryReadWithoutTheData`.
7. **Rechazar o cancelar devuelve el dinero exactamente una vez**, aunque se repita o llegue a la vez → Tarea 4, `concurrentRejectsReturnTheMoneyOnce`, y Tarea 3, `cancelReturnsTheMoneyOnceAndIsIdempotent` (más el único parcial `(withdrawal_id, kind)` de la Tarea 1).
8. **Un débito nunca queda «pendiente»** (carrera de `available_at` frente al `now()` de otra transacción) → Tarea 2, `WithdrawalStoreTest.debitsCountAsAvailableImmediately`.

## Desviaciones respecto de la spec (resoluciones del plan)

La spec manda salvo donde es imposible o contradice el código real; estas resoluciones se recogen después en la spec (§10 nuevo, Tarea 14):

- **R1 · Módulo.** La spec no nombra el módulo. `billing` no puede alojar C: B pone `membership → billing` y C necesita `membership.Ledger` (sería un ciclo). C es un módulo nuevo `withdrawal`.
- **R2 · Ajuste de comisión.** A ya creó `billing.payout_fee_pct` (0–50, por defecto 10, «se usa en los retiros, fase C»). Se renombra a `billing.withdrawal_commission_pct` (constante `SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT`, campo `withdrawalCommissionPct` de `BillingSettingsView`/`BillingSettingsUpdate`); V29 renombra la fila guardada. Se conserva el rango 0–50 de A.
- **R3 · `billing.contact_email`** (§7) no existe: se añade como ajuste opcional, editable junto a los demás en «Planes». `billing.withdrawal_min_cents` admite 100–10 000 000.
- **R4 · Cifrado.** `SettingsCipher` es interno de `settings` (Modulith prohíbe usarlo desde otro módulo). Se publica `settings.SecretBox` (implementación `SecretBoxImpl` sobre el mismo `SettingsCipher` y la misma clave) con AAD prefijado `secretbox:` para que un blob de retiro no se pueda confundir con un ajuste.
- **R5 · Asientos.** La frase «`WITHDRAWAL` por el importe bruto (negativo) y `COMMISSION` como parte de ese bruto» se lee como **`WITHDRAWAL` = −neto y `COMMISSION` = −comisión** (suma = −bruto); la lectura literal (−bruto y además −comisión) descontaría dos veces la comisión. Aprobar y pagar no escriben asiento (el dinero ya está reservado); §3 «cada transición escribe su asiento» se aplica a las que mueven saldo (solicitar, rechazar, cancelar).
- **R6 · Quién escribe en `ledger_entry`.** B solo publica `Ledger.balance`. C inserta sus propias filas (siempre con `withdrawal_id`, tipos `WITHDRAWAL`/`COMMISSION`/`ADJUSTMENT`) desde `WithdrawalLedgerStore`; B es dueño de las filas con `payment_id`. V29 añade el FK de §4 y un único parcial `(withdrawal_id, kind)`.
- **R7 · `available_at` de los débitos = época** (ver Global Constraints). Sin esto, una transacción que empezó antes del commit de otra solicitud no vería su débito como disponible y podría reservar dos veces.
- **R8 · FK con cascada.** `withdrawal.tenant_id`, `withdrawal_event.*` y el FK nuevo `ledger_entry.withdrawal_id → withdrawal(id)` llevan `ON DELETE CASCADE` (E1 de A: las pruebas borran sus instituciones y dos rutas de cascada sobre `ledger_entry` con `NO ACTION` pueden fallar). Ningún flujo de producto borra un retiro.
- **R9 · Capacidad del portal.** No existen capacidades de plataforma: «`billing:manage` de plataforma» es `hasAuthority('PLATFORM_ADMIN')`, como todo el portal de A.
- **R10 · Auditoría.** No existe `audit_log` de institución y `platform_audit.actor` exige un `platform_user`. Las acciones de la institución (solicitar, cancelar) y también las del portal quedan en una tabla nueva de solo añadir `withdrawal_event`; las del portal se registran además en `platform_audit` (`withdrawal.approve|reject|paid|destination.read`).
- **R11 · Columnas añadidas a §4:** `paid_by`, `paid_at` (`decided_*` = aprobación o rechazo); FK de `decided_by`/`paid_by` a `platform_user`; `CHECK` de que `PAID` lleva referencia y fecha y `REJECTED` lleva motivo; `paid_reference` **único entre todos los retiros** (mitigación del doble pago de §8).
- **R12 · «Rate limit por institución»:** 5 solicitudes por institución y 24 h (contando también las canceladas, para que solicitar y cancelar no inunde al superadmin) + 10/min por IP.
- **R13 · «Pagos» del portal.** A ya tiene `/console/billing/payments` (solo pagos de planes). Se conserva la ruta y pasa a usar `GET /api/platform/payments` (unificado, con totales); «Marcar reembolsado» de A queda solo en filas `PLATFORM_PLAN` completadas. `GET /api/platform/billing/payments` de A no cambia.
- **R14 · Contador del portal (§7):** píldora con las solicitudes `REQUESTED` en «Cobros › Retiros» (`GET /api/platform/withdrawals/counts`) y tarjetas con el conteo en la cola.
- **R15 · Ruta de la institución.** «Retiros» vive en `/admin/withdrawals`, en el grupo «Institución» junto a «Plan y pagos»; si B ya creó «Ingresos», va justo después de esa entrada.
- **R16 · Sin salto directo.** `REQUESTED → PAID` no se admite (el diagrama de §3 pasa por `APPROVED`); responde 409.

## Dependencias de B (interfaces supuestas)

El plan de B (`docs/superpowers/plans/2026-10-14-cobros-b-membresias-de-institucion.md`) no existía al escribir este; C se apoya solo en esto, tomado de la spec de B. **Antes de la Tarea 1, comprobar cada punto contra el código de B ya fusionado; si un nombre difiere, cambiar solo el adaptador indicado:**

1. **`V28__membership.sql`** crea `ledger_entry` como en B §3: `id uuid PK`, `tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE` (E1 de A; si B la creó sin cascada, V29 la recrea con `ALTER TABLE ledger_entry DROP CONSTRAINT …, ADD … ON DELETE CASCADE`), `kind` con `CHECK` que incluye `WITHDRAWAL`, `COMMISSION`, `ADJUSTMENT`, `amount_cents bigint` con signo, `available_at timestamptz NOT NULL`, `payment_id uuid NULL`, `withdrawal_id uuid NULL` **sin FK**, `note text NULL`, `created_at`. `ADJUSTMENT` con `payment_id` nulo y cualquier signo está permitido (las pruebas siembran saldo así). `billing_payment.kind` admite `MEMBERSHIP`.
2. **`cloud.aulasvirtuales.lms.membership.Ledger`** (API pública del módulo `membership`):
   ```java
   public interface Ledger {
       /** Disponible = suma de asientos con available_at <= now(); pendiente = el resto. Sin caché; se une a la transacción del llamante. */
       LedgerBalance balance(UUID tenantId);   // record top-level membership.LedgerBalance(long availableCents, long pendingCents), como lo define el plan de B
   }
   ```
   C la usa **solo** desde `withdrawal.internal.TenantBalance` (único adaptador). Requisitos: sin caché y leída en la transacción del llamante (si B la cachea, C no puede usarla para reservar: la Tarea 3 lo detecta con la prueba de concurrencia).
3. `membership` no depende de `withdrawal`.
4. B ya añadió sus tablas a `RlsInvariantTest`/`BackupFlowTest`; C solo agrega `withdrawal` y `withdrawal_event` a esas mismas listas.
5. Frontend: si B creó «Ingresos» en `tenant-shell.tsx`, «Retiros» se inserta después; si no, después de «Plan y pagos» (R15).

## Estructura de archivos

Backend (`B` = `backend/src/main/java/cloud/aulasvirtuales/lms`, `T` = `backend/src/test/java/cloud/aulasvirtuales/lms`):

| Archivo | Responsabilidad |
|---|---|
| `backend/src/main/resources/db/migration/V29__withdrawals.sql` | `withdrawal`, `withdrawal_event`, FK y único sobre `ledger_entry`, renombre del ajuste, capability `withdrawal:manage` |
| `B/settings/SecretBox.java` + `B/settings/internal/SecretBoxImpl.java` | cifrado para otros módulos con la clave de los ajustes (R4) |
| `B/withdrawal/package-info.java` | módulo «Retiros» |
| `B/withdrawal/internal/{WithdrawalStatus,WithdrawalMethod}.java` | enums |
| `B/withdrawal/internal/WithdrawalMath.java` | comisión y neto en enteros |
| `B/withdrawal/internal/{Destination,Destinations}.java` | validación, pista y JSON del destino |
| `B/withdrawal/internal/Money.java` | «USD 12.34» para mensajes y avisos |
| `B/withdrawal/internal/WithdrawalSettings.java` | lectura tipada de los tres ajustes |
| `B/withdrawal/internal/WithdrawalStore.java` | `withdrawal` y `withdrawal_event` (JdbcClient) y el bloqueo |
| `B/withdrawal/internal/WithdrawalLedgerStore.java` | asientos de C en `ledger_entry` |
| `B/withdrawal/internal/TenantBalance.java` | adaptador de `membership.Ledger` |
| `B/withdrawal/internal/WithdrawalService.java` | solicitar, cancelar, aprobar, rechazar, pagar, leer destino |
| `B/withdrawal/internal/{WithdrawalNotifier,WithdrawalNotificationTypes}.java` | avisos y correo al contacto |
| `B/withdrawal/internal/PlatformPaymentsQueries.java` | historial unificado, totales y libro mayor del portal |
| `B/withdrawal/internal/web/{WithdrawalDtos,TenantWithdrawalController,PlatformWithdrawalController,PlatformPaymentsController}.java` | HTTP |
| `T/settings/internal/SecretBoxImplTest.java` | unitaria |
| `T/withdrawal/internal/{WithdrawalTestSupport,WithdrawalSchemaTest,WithdrawalMathTest,DestinationsTest,WithdrawalStoreTest,WithdrawalRequestTest,WithdrawalTransitionsTest,WithdrawalNotificationsTest}.java` | pruebas |
| `T/withdrawal/internal/web/{TenantWithdrawalControllerTest,PlatformWithdrawalControllerTest,PlatformPaymentsControllerTest}.java` | pruebas HTTP |

Frontend (`F` = `frontend/src`):

| Archivo | Responsabilidad |
|---|---|
| `F/lib/withdrawals/{types,api,keys,hooks,math}.ts` (+ `math.test.ts`) | contrato y cliente de la institución |
| `F/lib/platform-withdrawals/{types,api,keys,hooks}.ts` | contrato y cliente del portal (retiros, pagos, libro mayor) |
| `F/app/tenant/(app)/admin/withdrawals/{page,withdrawals-view,lazy-withdrawals-view,request-form}.tsx` (+ `withdrawals-view.test.tsx`) | «Retiros» de la institución |
| `F/app/platform/console/billing/withdrawals/{page,withdrawals-queue}.tsx` (+ test) | cola del portal |
| `F/app/platform/console/billing/withdrawals/[id]/{page,withdrawal-detail,lazy-withdrawal-detail}.tsx` (+ test) | detalle con datos para pagar y acciones |
| `F/app/platform/console/billing/payments/{page,payments-view}.tsx` (+ test, reescritos) | «Pagos» unificado |
| `F/app/platform/console/billing/ledger/[tenantId]/{page,ledger-view}.tsx` (+ test) | libro mayor de una institución |
| `F/components/app/{tenant-shell,platform-shell}.tsx` | navegación (y píldora del portal) |

---

### Task 1: Migración V29, capability, códigos de error, ajustes y `SecretBox`

**Files:**
- Create: `backend/src/main/resources/db/migration/V29__withdrawals.sql`
- Create: `B/settings/SecretBox.java`, `B/settings/internal/SecretBoxImpl.java`
- Modify: `B/access/Capabilities.java` (constante y `ALL`)
- Modify: `B/shared/error/ErrorCode.java`, `backend/src/main/resources/messages.properties`, `messages_en.properties` (`error.withdrawal.*`)
- Modify: `B/settings/SettingKeys.java`, `B/settings/internal/SettingRegistry.java` (R2, R3)
- Modify: `B/billing/internal/BillingSettings.java`, `B/billing/internal/web/BillingDtos.java` (`BillingSettingsView`, `BillingSettingsUpdate`), `B/billing/internal/web/PlatformBillingController.java` (`getSettings`)
- Modify: `T/RlsInvariantTest.java` (exclusión de `tenantTables`), `T/backup/internal/BackupFlowTest.java` (lista `excluded`)
- Test: `T/settings/internal/SecretBoxImplTest.java`, `T/withdrawal/internal/WithdrawalSchemaTest.java`

**Interfaces:**
- Consumes: `ledger_entry` de V28 (ver «Dependencias de B»); `SettingsCipher.encrypt(String aad, String plaintext)`, `decrypt(String aad, byte[])`, `configured()`.
- Produces:
  - Tablas `withdrawal`, `withdrawal_event`; `ledger_entry_withdrawal_fk`; índices `withdrawal_one_open`, `withdrawal_paid_reference`, `ledger_entry_withdrawal_kind`.
  - `Capabilities.WITHDRAWAL_MANAGE = "withdrawal:manage"`.
  - `ErrorCode.WITHDRAWAL_STATE|WITHDRAWAL_OPEN|WITHDRAWAL_INSUFFICIENT|WITHDRAWAL_BELOW_MIN|WITHDRAWAL_UNAVAILABLE`; clave `error.withdrawal.reference-taken` (para `CONFLICT` con `withMessageKey`).
  - `SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT = "billing.withdrawal_commission_pct"`, `BILLING_WITHDRAWAL_MIN_CENTS = "billing.withdrawal_min_cents"`, `BILLING_CONTACT_EMAIL = "billing.contact_email"`; `BILLING_PAYOUT_FEE_PCT` desaparece.
  - `public interface SecretBox { boolean available(); byte[] seal(String context, String plaintext); String open(String context, byte[] sealed); }` (paquete `cloud.aulasvirtuales.lms.settings`).
  - `BillingSettings.withdrawalCommissionPct()` (int, 10), `withdrawalMinCents()` (long, 2000), `contactEmail()` (`Optional<String>`); `BillingSettingsView(int annualDiscountPct, int graceDays, String salesContactUrl, int withdrawalCommissionPct, long withdrawalMinCents, String contactEmail)`.

- [ ] **Step 1: Prueba unitaria de `SecretBoxImpl`**

`T/settings/internal/SecretBoxImplTest.java`:

```java
package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class SecretBoxImplTest {

    private final SettingsCipher cipher = SettingsCipher.of(new byte[32]);
    private final SecretBoxImpl box = new SecretBoxImpl(cipher);

    @Test
    void roundTripsWithoutLeakingThePlaintextAndIsBoundToItsContext() {
        byte[] sealed = box.seal("withdrawal:1", "{\"accountNumber\":\"220133445566\"}");
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("220133445566");
        assertThat(box.open("withdrawal:1", sealed)).isEqualTo("{\"accountNumber\":\"220133445566\"}");
        assertThatThrownBy(() -> box.open("withdrawal:2", sealed)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aSettingSealedWithTheSameKeyCannotBeOpenedAsABoxValue() {
        byte[] setting = cipher.encrypt("withdrawal:1", "secreto");   // AAD sin el prefijo «secretbox:»
        assertThatThrownBy(() -> box.open("withdrawal:1", setting)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reportsAvailabilityAndRejectsABlankContext() {
        assertThat(box.available()).isTrue();
        assertThat(new SecretBoxImpl(SettingsCipher.unconfigured()).available()).isFalse();
        assertThatThrownBy(() -> box.seal(" ", "x")).isInstanceOf(IllegalArgumentException.class);
    }
}
```

- [ ] **Step 2: Prueba de esquema, capability y ajustes**

`T/withdrawal/internal/WithdrawalSchemaTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** V29: invariantes de dinero y de estado en el esquema. El borrado de la institución en {@code cleanUpBilling} prueba además la cascada (R8). */
class WithdrawalSchemaTest extends BillingTestSupport {

    private JdbcClient jdbc() { return JdbcClient.create(dataSource); }

    private UUID insert(String status, long gross, long commission, long net, String reference, String reason) {
        UUID id = UUID.randomUUID();
        jdbc().sql("""
                INSERT INTO withdrawal (id, tenant_id, requested_by, status, gross_cents, commission_pct, commission_cents, net_cents, method,
                                        destination_enc, destination_hint, paid_reference, paid_at, reject_reason)
                VALUES (:id, :t, :by, :s, :g, 10, :c, :n, 'PAYPAL', :enc, 'pa***@x.test', :ref,
                        CASE WHEN :ref::text IS NULL THEN NULL ELSE now() END, :why)""")
                .param("id", id).param("t", t.tenantId()).param("by", t.adminUserId()).param("s", status).param("g", gross)
                .param("c", commission).param("n", net).param("enc", new byte[] {1, 2, 3}).param("ref", reference).param("why", reason).update();
        return id;
    }

    private void ledger(UUID withdrawalId, String kind, long amount) {
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, withdrawal_id) VALUES (:id, :t, :k, :a, now(), :w)")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("k", kind).param("a", amount).param("w", withdrawalId).update();
    }

    @Test
    void moneyAndStateInvariantsAreEnforcedByTheSchema() {
        insert("REQUESTED", 10_000, 1_000, 9_000, null, null);
        assertThatThrownBy(() -> insert("APPROVED", 5_000, 500, 4_500, null, null)).isInstanceOf(DataIntegrityViolationException.class);   // una abierta
        assertThatThrownBy(() -> insert("CANCELLED", 5_000, 500, 4_000, null, null)).isInstanceOf(DataIntegrityViolationException.class);  // bruto ≠ comisión + neto
        assertThatThrownBy(() -> insert("PAID", 5_000, 500, 4_500, null, null)).isInstanceOf(DataIntegrityViolationException.class);       // PAID sin referencia
        assertThatThrownBy(() -> insert("REJECTED", 5_000, 500, 4_500, null, null)).isInstanceOf(DataIntegrityViolationException.class);   // REJECTED sin motivo
        insert("CANCELLED", 5_000, 500, 4_500, null, null);                                                                                 // cerrada: no es «abierta»
        insert("PAID", 5_000, 500, 4_500, "PP-SCHEMA-1", null);
        assertThatThrownBy(() -> insert("PAID", 5_000, 500, 4_500, "PP-SCHEMA-1", null)).isInstanceOf(DataIntegrityViolationException.class); // referencia única
    }

    @Test
    void ledgerEntriesOfAWithdrawalAreUniquePerKindAndMustPointToAWithdrawal() {
        UUID w = insert("REQUESTED", 10_000, 1_000, 9_000, null, null);
        ledger(w, "WITHDRAWAL", -9_000);
        ledger(w, "COMMISSION", -1_000);
        assertThatThrownBy(() -> ledger(w, "WITHDRAWAL", -9_000)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> ledger(UUID.randomUUID(), "ADJUSTMENT", 10_000)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void onlyTheAdminRoleHasWithdrawalManage() {
        String sql = """
                SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id
                 WHERE r.tenant_id = '%s' AND rc.capability_code = 'withdrawal:manage' AND r.code %s 'admin'""";
        assertThat(superuserCount(sql.formatted(t.tenantId(), "="))).isEqualTo(1);
        assertThat(superuserCount(sql.formatted(t.tenantId(), "<>"))).isZero();
    }

    @Test
    void withdrawalSettingsValidateTheirRangesAndTheOldKeyIsGone() {
        settings.validate(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, "10");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, "51")).isInstanceOf(DomainException.class);
        settings.validate(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, "2000");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, "99")).isInstanceOf(DomainException.class);
        settings.validate(SettingKeys.BILLING_CONTACT_EMAIL, "cobros@aulasvirtuales.cloud");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_CONTACT_EMAIL, "Cobros <cobros@x.test>")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate("billing.payout_fee_pct", "10")).isInstanceOf(DomainException.class);
    }

    @Test
    void portalBillingSettingsCarryTheWithdrawalFields() {
        try {
            MvcTestResult r = platformPut("/api/platform/billing/settings",
                    "{\"withdrawalCommissionPct\":12,\"withdrawalMinCents\":2500,\"contactEmail\":\"cobros@x.test\"}");
            assertThat(r.getResponse().getStatus()).isEqualTo(200);
            assertThat(TenantApi.body(r)).contains("\"withdrawalCommissionPct\":12").contains("\"withdrawalMinCents\":2500")
                    .contains("\"contactEmail\":\"cobros@x.test\"").doesNotContain("payoutFeePct");
            assertThat(platformPut("/api/platform/billing/settings", "{\"withdrawalMinCents\":50}").getResponse().getStatus()).isEqualTo(422);
        } finally {
            for (String k : new String[] {SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, SettingKeys.BILLING_CONTACT_EMAIL}) {
                settings.clear(rootId, k);
            }
        }
    }
}
```

> El 422 de `withdrawalMinCents: 50` sale de `@Min(100)`: `ProblemAdvice.handleMethodArgumentNotValid` responde con `ErrorCode.VALIDATION` (422) y la lista `errors`.

- [ ] **Step 3: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest='SecretBoxImplTest,WithdrawalSchemaTest'`
Expected: FAIL de compilación (`SecretBoxImpl`, `SettingKeys.BILLING_WITHDRAWAL_*` no existen).

- [ ] **Step 4: Migración**

`backend/src/main/resources/db/migration/V29__withdrawals.sql`:

```sql
-- Cobros, subproyecto C: retiros (spec docs/superpowers/specs/2026-10-14-cobros-c-retiros-diseno.md §4; plan R5–R11).
-- Tablas GLOBALES (sin RLS, sin GRANT: default privileges), como V27/V28: el portal las lista entre instituciones y son registros
-- de dinero que no entran en el respaldo. tenant_id con cascada (E1 de A) para que las pruebas borren sus instituciones.

CREATE TABLE withdrawal (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  requested_by     uuid NOT NULL,                                   -- app_user de la institución (sin FK: tabla con RLS)
  status           text NOT NULL CHECK (status IN ('REQUESTED','APPROVED','PAID','REJECTED','CANCELLED')),
  gross_cents      bigint NOT NULL CHECK (gross_cents > 0),
  commission_pct   numeric(5,2) NOT NULL CHECK (commission_pct BETWEEN 0 AND 100),
  commission_cents bigint NOT NULL CHECK (commission_cents >= 0),
  net_cents        bigint NOT NULL CHECK (net_cents >= 0),
  method           text NOT NULL CHECK (method IN ('PAYPAL','BANK')),
  destination_enc  bytea NOT NULL,                                  -- JSON del destino cifrado con SecretBox (AES-256-GCM)
  destination_hint text NOT NULL CHECK (length(destination_hint) BETWEEN 1 AND 80),
  requested_at     timestamptz NOT NULL DEFAULT now(),
  decided_by       uuid REFERENCES platform_user(id),               -- aprobación o rechazo
  decided_at       timestamptz,
  paid_by          uuid REFERENCES platform_user(id),
  paid_at          timestamptz,
  paid_reference   text CHECK (paid_reference IS NULL OR length(paid_reference) BETWEEN 1 AND 120),
  reject_reason    text CHECK (reject_reason IS NULL OR length(reject_reason) BETWEEN 1 AND 500),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  CHECK (gross_cents = commission_cents + net_cents),
  CHECK (status <> 'PAID' OR (paid_reference IS NOT NULL AND paid_at IS NOT NULL)),
  CHECK (status <> 'REJECTED' OR reject_reason IS NOT NULL)
);
CREATE UNIQUE INDEX withdrawal_one_open ON withdrawal (tenant_id) WHERE status IN ('REQUESTED','APPROVED');
-- Mitigación del doble pago (spec §8): una referencia de pago externo identifica un solo retiro.
CREATE UNIQUE INDEX withdrawal_paid_reference ON withdrawal (paid_reference) WHERE paid_reference IS NOT NULL;
CREATE INDEX withdrawal_tenant_idx ON withdrawal (tenant_id, requested_at DESC);
CREATE INDEX withdrawal_status_idx ON withdrawal (status, requested_at);

-- Historial de solo añadir (R10): quién hizo qué. actor_id es app_user (TENANT_USER) o platform_user (PLATFORM_USER).
CREATE TABLE withdrawal_event (
  id            uuid PRIMARY KEY,
  withdrawal_id uuid NOT NULL REFERENCES withdrawal(id) ON DELETE CASCADE,
  tenant_id     uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  action        text NOT NULL CHECK (action IN ('REQUESTED','APPROVED','REJECTED','PAID','CANCELLED')),
  actor_kind    text NOT NULL CHECK (actor_kind IN ('TENANT_USER','PLATFORM_USER')),
  actor_id      uuid NOT NULL,
  at            timestamptz NOT NULL DEFAULT now(),
  detail        text CHECK (detail IS NULL OR length(detail) <= 500)
);
CREATE INDEX withdrawal_event_withdrawal_idx ON withdrawal_event (withdrawal_id, at);

-- Asientos de C en el libro mayor de B (R6, R8): FK con cascada y un asiento por (retiro, tipo).
ALTER TABLE ledger_entry ADD CONSTRAINT ledger_entry_withdrawal_fk FOREIGN KEY (withdrawal_id) REFERENCES withdrawal(id) ON DELETE CASCADE;
CREATE UNIQUE INDEX ledger_entry_withdrawal_kind ON ledger_entry (withdrawal_id, kind) WHERE withdrawal_id IS NOT NULL;

-- Ajuste de A renombrado (R2): mismo rango y significado.
UPDATE platform_setting SET key = 'billing.withdrawal_commission_pct' WHERE key = 'billing.payout_fee_pct';
UPDATE platform_setting_version SET version = version + 1 WHERE id = 1;

-- ---------------------------------------------------------------- capability withdrawal:manage (solo el rol admin)
INSERT INTO capability(code, component, risk) VALUES ('withdrawal:manage', 'billing', 3);

-- Mismo bloque que V27: las migraciones corren con el dueño, por eso cada consulta filtra por tenant_id.
DO $$
DECLARE
  t record;
  sys bigint;
  r record;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    SELECT id INTO sys FROM scope_node WHERE tenant_id = t.id AND level = 10 ORDER BY id LIMIT 1;
    IF sys IS NULL THEN CONTINUE; END IF;
    FOR r IN SELECT id FROM role WHERE tenant_id = t.id AND code = 'admin' LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r.id, 'withdrawal:manage', sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
```

> Si `ledger_entry.tenant_id` de V28 no lleva `ON DELETE CASCADE` (ver «Dependencias de B», punto 1), añadir aquí, antes del FK nuevo: `ALTER TABLE ledger_entry DROP CONSTRAINT ledger_entry_tenant_id_fkey, ADD CONSTRAINT ledger_entry_tenant_id_fkey FOREIGN KEY (tenant_id) REFERENCES tenant(id) ON DELETE CASCADE;` (comprobar el nombre real con `\d ledger_entry`).

- [ ] **Step 5: `SecretBox`**

`B/settings/SecretBox.java`:

```java
package cloud.aulasvirtuales.lms.settings;

/**
 * Cifrado de datos sensibles de otros módulos (p. ej. el destino de un retiro) con la misma primitiva y la misma clave maestra
 * que los secretos de los ajustes ({@code SETTINGS_MASTER_KEY}, AES-256-GCM). El {@code context} se usa como dato autenticado:
 * un valor cifrado para un contexto no se abre con otro. No se inventa criptografía (spec cobros C §8).
 */
public interface SecretBox {

    /** {@code false} sin {@code SETTINGS_MASTER_KEY}: quien la use debe rechazar la operación antes de guardar nada. */
    boolean available();

    byte[] seal(String context, String plaintext);

    /** @throws IllegalStateException si el contexto o la clave no coinciden o el valor está alterado */
    String open(String context, byte[] sealed);
}
```

`B/settings/internal/SecretBoxImpl.java`:

```java
package cloud.aulasvirtuales.lms.settings.internal;

import cloud.aulasvirtuales.lms.settings.SecretBox;
import org.springframework.stereotype.Component;

/** {@link SecretBox} sobre {@link SettingsCipher}; el prefijo del AAD separa estos valores de los ajustes cifrados (cuyo AAD es la clave). */
@Component
class SecretBoxImpl implements SecretBox {

    private static final String PREFIX = "secretbox:";
    private final SettingsCipher cipher;

    SecretBoxImpl(SettingsCipher cipher) { this.cipher = cipher; }

    @Override
    public boolean available() { return cipher.configured(); }

    @Override
    public byte[] seal(String context, String plaintext) { return cipher.encrypt(aad(context), plaintext); }

    @Override
    public String open(String context, byte[] sealed) { return cipher.decrypt(aad(context), sealed); }

    private static String aad(String context) {
        if (context == null || context.isBlank()) throw new IllegalArgumentException("context is required");
        return PREFIX + context;
    }
}
```

- [ ] **Step 6: Capability, códigos de error, ajustes y DTO de ajustes**

`Capabilities.java`: junto a `BILLING_MANAGE`, `public static final String WITHDRAWAL_MANAGE = "withdrawal:manage";` y `WITHDRAWAL_MANAGE` al final de `ALL` (después de `BILLING_MANAGE`). `DefaultRoles` no cambia (el rol `admin` recibe `ALL`).

`ErrorCode.java`, antes de `INTERNAL_ERROR`:

```java
    WITHDRAWAL_STATE(HttpStatus.CONFLICT, "error.withdrawal.state"),
    WITHDRAWAL_OPEN(HttpStatus.CONFLICT, "error.withdrawal.open"),
    WITHDRAWAL_INSUFFICIENT(HttpStatus.CONFLICT, "error.withdrawal.insufficient"),
    WITHDRAWAL_BELOW_MIN(HttpStatus.UNPROCESSABLE_CONTENT, "error.withdrawal.below-min"),
    WITHDRAWAL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "error.withdrawal.unavailable"),
```

`messages.properties` (tras las `error.billing.*`):

```properties
error.withdrawal.state=La solicitud de retiro no admite esa operación en su estado actual.
error.withdrawal.open=Ya hay una solicitud de retiro abierta. Espere a que se resuelva o cancélela.
error.withdrawal.insufficient=El importe supera el saldo disponible ({0}).
error.withdrawal.below-min=El retiro mínimo es {0}.
error.withdrawal.unavailable=Los retiros no están disponibles en este momento. Inténtelo más tarde.
error.withdrawal.reference-taken=Esa referencia de pago ya se registró en otro retiro.
```

`messages_en.properties`:

```properties
error.withdrawal.state=The withdrawal request does not allow that operation in its current state.
error.withdrawal.open=There is already an open withdrawal request. Wait until it is resolved or cancel it.
error.withdrawal.insufficient=The amount exceeds the available balance ({0}).
error.withdrawal.below-min=The minimum withdrawal is {0}.
error.withdrawal.unavailable=Withdrawals are not available right now. Please try again later.
error.withdrawal.reference-taken=That payment reference is already recorded on another withdrawal.
```

`SettingKeys.java`: sustituir la línea de `BILLING_PAYOUT_FEE_PCT` y la lista `BILLING` por:

```java
    /** Comisión de la plataforma sobre cada retiro (antes {@code billing.payout_fee_pct}; V29 renombra la fila). */
    public static final String BILLING_WITHDRAWAL_COMMISSION_PCT = "billing.withdrawal_commission_pct";
    public static final String BILLING_WITHDRAWAL_MIN_CENTS = "billing.withdrawal_min_cents";
    /** Correo del superadmin que recibe las solicitudes de retiro nuevas (opcional). */
    public static final String BILLING_CONTACT_EMAIL = "billing.contact_email";
    public static final List<String> BILLING = List.of(BILLING_ANNUAL_DISCOUNT_PCT, BILLING_GRACE_DAYS, BILLING_SALES_CONTACT_URL,
            BILLING_WITHDRAWAL_COMMISSION_PCT, BILLING_WITHDRAWAL_MIN_CENTS, BILLING_CONTACT_EMAIL);
```

`SettingRegistry.java`: sustituir `def(SettingKeys.BILLING_PAYOUT_FEE_PCT, false, range(0, 50)));` por:

```java
            def(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, false, range(0, 50)),
            def(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, false, range(100, 10_000_000)),
            def(SettingKeys.BILLING_CONTACT_EMAIL, false, v -> EMAIL.matcher(v).matches() ? null : "dirección de correo no válida (sin nombre ni separadores)"));
```

`BillingSettings.java`: sustituir `payoutFeePct()` por:

```java
    public int withdrawalCommissionPct() { return intOr(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, 10); }
    public long withdrawalMinCents() {
        String s = v().get(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS);
        return s == null ? 2_000L : Long.parseLong(s);
    }
    public Optional<String> contactEmail() { return Optional.ofNullable(v().get(SettingKeys.BILLING_CONTACT_EMAIL)); }
```

`BillingDtos.java`: sustituir `BillingSettingsView` y `BillingSettingsUpdate` por:

```java
    public record BillingSettingsView(int annualDiscountPct, int graceDays, String salesContactUrl, int withdrawalCommissionPct, long withdrawalMinCents,
                                      String contactEmail) { }
    /** PUT parcial: null = sin cambio; texto vacío en {@code salesContactUrl}/{@code contactEmail} = borrar el ajuste. */
    public record BillingSettingsUpdate(@Min(0) @Max(90) Integer annualDiscountPct, @Min(0) @Max(30) Integer graceDays,
                                        @Size(max = 300) String salesContactUrl, @Min(0) @Max(50) Integer withdrawalCommissionPct,
                                        @Min(100) @Max(10_000_000) Long withdrawalMinCents, @Size(max = 254) String contactEmail) {
        public Map<String, String> toValues() {
            Map<String, String> m = new HashMap<>();
            if (annualDiscountPct != null) m.put(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, annualDiscountPct.toString());
            if (graceDays != null) m.put(SettingKeys.BILLING_GRACE_DAYS, graceDays.toString());
            if (salesContactUrl != null) m.put(SettingKeys.BILLING_SALES_CONTACT_URL, salesContactUrl.trim());
            if (withdrawalCommissionPct != null) m.put(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, withdrawalCommissionPct.toString());
            if (withdrawalMinCents != null) m.put(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, withdrawalMinCents.toString());
            if (contactEmail != null) m.put(SettingKeys.BILLING_CONTACT_EMAIL, contactEmail.trim());
            return m;
        }
    }
```

`PlatformBillingController.getSettings()`:

```java
        return new BillingSettingsView(settings.annualDiscountPct(), settings.graceDays(), settings.salesContactUrl().orElse(null),
                settings.withdrawalCommissionPct(), settings.withdrawalMinCents(), settings.contactEmail().orElse(null));
```

> El frontend de A (`plans-view.tsx`, `lib/api/types.ts`) sigue usando `payoutFeePct` hasta la Tarea 10; no se despliega nada entre tareas.

- [ ] **Step 7: Exclusiones de las invariantes**

`RlsInvariantTest.java`, en `tenantTables`: añadir `'withdrawal', 'withdrawal_event'` a la lista `NOT IN (...)` (la que ya tiene las tablas de cobros de A y de B), con el comentario existente «cobros: tablas globales que lista el portal».

`BackupFlowTest.java`, dentro de `excluded`, junto a la línea de cobros: `"withdrawal", "withdrawal_event", // retiros: registros de dinero globales, nunca se restauran (spec cobros C §4)`.

- [ ] **Step 8: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='SecretBoxImplTest,WithdrawalSchemaTest,BillingSchemaTest,PlanCatalogTest,RlsInvariantTest,BackupFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/resources/db/migration/V29__withdrawals.sql backend/src/main/java/cloud/aulasvirtuales/lms/settings backend/src/main/java/cloud/aulasvirtuales/lms/access/Capabilities.java backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/SecretBoxImplTest.java backend/src/test/java/cloud/aulasvirtuales/lms/withdrawal backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java
git commit -m "feat(withdrawal): migración V29 con retiros e historial, capability withdrawal:manage, ajustes de retiro y SecretBox

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 2: Módulo `withdrawal`: cálculo, destino, ajustes, stores y adaptador del libro mayor

**Files:**
- Create: `B/withdrawal/package-info.java`
- Create: `B/withdrawal/internal/{WithdrawalStatus,WithdrawalMethod,WithdrawalMath,Destination,Destinations,Money,WithdrawalSettings,WithdrawalStore,WithdrawalLedgerStore,TenantBalance}.java`
- Test: `T/withdrawal/internal/{WithdrawalMathTest,DestinationsTest}.java` (unitarias), `T/withdrawal/internal/WithdrawalTestSupport.java`, `T/withdrawal/internal/WithdrawalStoreTest.java`

**Interfaces:**
- Consumes: `membership.Ledger.balance(UUID) → LedgerBalance(long availableCents, long pendingCents)` (B); `PlatformSettings.fresh()`; `SettingKeys.BILLING_WITHDRAWAL_*`, `BILLING_CONTACT_EMAIL`; `tools.jackson.databind.ObjectMapper` (bean).
- Produces:
  - `enum WithdrawalStatus { REQUESTED, APPROVED, PAID, REJECTED, CANCELLED; boolean open(); }`, `enum WithdrawalMethod { PAYPAL, BANK }`.
  - `WithdrawalMath.split(long grossCents, int commissionPct) → Split(long grossCents, int commissionPct, long commissionCents, long netCents)`.
  - `record Destination(WithdrawalMethod method, String paypalEmail, String holderName, String bankName, String country, String accountType, String accountNumber, String documentId)` (`toString` redactado).
  - `Destinations`: `record Input(String paypalEmail, String holderName, String bankName, String country, String accountType, String accountNumber, String documentId)` (con `@Size`, `toString` redactado); `Destination normalize(WithdrawalMethod, Input)`; `static String hint(Destination)`; `String toJson(Destination)`; `Destination fromJson(String)`.
  - `Money.usd(long cents) → "USD 12.34"`.
  - `WithdrawalSettings.current() → Values(int commissionPct, long minCents, String contactEmail)`; constantes `DEFAULT_COMMISSION_PCT = 10`, `DEFAULT_MIN_CENTS = 2000`.
  - `WithdrawalStore`: `record Withdrawal(UUID id, UUID tenantId, UUID requestedBy, WithdrawalStatus status, long grossCents, BigDecimal commissionPct, long commissionCents, long netCents, WithdrawalMethod method, String destinationHint, Instant requestedAt, UUID decidedBy, Instant decidedAt, UUID paidBy, Instant paidAt, String paidReference, String rejectReason, Instant updatedAt)`; `record Event(UUID id, UUID withdrawalId, String action, String actorKind, UUID actorId, Instant at, String detail)`; `record Counts(int requested, int approved)`; métodos `lockTenant(UUID)`, `insert(Withdrawal, byte[])`, `byId(UUID)`, `openOf(UUID)`, `ofTenant(UUID, int page, int size)`, `page(WithdrawalStatus, UUID tenantId, int page, int size)`, `counts()`, `requestTimesSince(UUID, Instant)`, `destinationOf(UUID) → Optional<byte[]>`, `referenceTaken(String)`, `approve(UUID, UUID actor)`, `reject(UUID, UUID actor, String reason)`, `markPaid(UUID, UUID actor, String reference)`, `cancel(UUID)` (los cuatro devuelven `boolean`), `event(UUID withdrawalId, UUID tenantId, String action, String actorKind, UUID actorId, String detail)`, `events(UUID)`.
  - `WithdrawalLedgerStore`: `record Entry(UUID id, String kind, long amountCents, Instant availableAt, String note)`; `reserve(Withdrawal)`, `release(Withdrawal, String note)`, `ofWithdrawal(UUID)`; `DEBIT_AVAILABLE_AT` (época).
  - `TenantBalance.of(UUID) → Snapshot(long availableCents, long pendingCents)`.

- [ ] **Step 1: Pruebas unitarias del cálculo y del destino**

`T/withdrawal/internal/WithdrawalMathTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Review Focus 2: la comisión es round(bruto × pct / 100) con .5 hacia arriba, en enteros, y bruto = comisión + neto. */
class WithdrawalMathTest {

    @ParameterizedTest(name = "{0} c al {1} % → comisión {2}, neto {3}")
    @CsvSource({
            "10000, 10, 1000, 9000",              // caso de la spec: $100 → recibe $90
            "1, 10, 0, 1",                        // 0,1 c → 0
            "4, 10, 0, 4",                        // 0,4 c → 0
            "5, 10, 1, 4",                        // 0,5 c → 1 (mitad hacia arriba)
            "15, 10, 2, 13",                      // 1,5 c → 2
            "105, 10, 11, 94",                    // 10,5 c → 11
            "2000, 0, 0, 2000",
            "2000, 100, 2000, 0",
            "100000000, 50, 50000000, 50000000"}) // tope del DTO
    void splitsInIntegersRoundingHalfUp(long gross, int pct, long commission, long net) {
        WithdrawalMath.Split s = WithdrawalMath.split(gross, pct);
        assertThat(s.commissionCents()).isEqualTo(commission);
        assertThat(s.netCents()).isEqualTo(net);
        assertThat(s.commissionCents() + s.netCents()).isEqualTo(gross);
        assertThat(s.commissionPct()).isEqualTo(pct);
    }

    @Test
    void rejectsImpossibleInputsAndOverflowInsteadOfWrapping() {
        assertThatThrownBy(() -> WithdrawalMath.split(0, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WithdrawalMath.split(100, 101)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WithdrawalMath.split(100, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WithdrawalMath.split(Long.MAX_VALUE / 10, 50)).isInstanceOf(ArithmeticException.class);
    }
}
```

`T/withdrawal/internal/DestinationsTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DestinationsTest {

    private final Destinations destinations = new Destinations(JsonMapper.builder().build());

    static Destinations.Input paypal(String email) { return new Destinations.Input(email, null, null, null, null, null, null); }

    static Destinations.Input bank(String account) {
        return new Destinations.Input(null, " Instituto Andino ", "Banco del Pacífico", "ec", "SAVINGS", account, "1790012345001");
    }

    @Test
    void paypalIsLowercasedAndHintedWithoutTheFullAddress() {
        Destination d = destinations.normalize(WithdrawalMethod.PAYPAL, paypal(" Pagos@Instituto.TEST "));
        assertThat(d.paypalEmail()).isEqualTo("pagos@instituto.test");
        assertThat(d.accountNumber()).isNull();
        assertThat(Destinations.hint(d)).isEqualTo("pa***@instituto.test");
        assertThat(Destinations.hint(destinations.normalize(WithdrawalMethod.PAYPAL, paypal("a@b.co")))).isEqualTo("a***@b.co");
    }

    @Test
    void bankIsNormalizedAndOnlyTheLastFourCharactersAreHinted() {
        Destination d = destinations.normalize(WithdrawalMethod.BANK, bank("2201 3344-5566"));
        assertThat(d.accountNumber()).isEqualTo("220133445566");
        assertThat(d.country()).isEqualTo("EC");
        assertThat(d.holderName()).isEqualTo("Instituto Andino");
        assertThat(d.paypalEmail()).isNull();
        assertThat(Destinations.hint(d)).isEqualTo("···· 5566");
    }

    @Test
    void rejectsMissingOrMalformedFieldsNamingTheFieldButNeverTheValue() {
        assertField(() -> destinations.normalize(WithdrawalMethod.PAYPAL, paypal("no-es-correo")), "destination.paypalEmail");
        assertField(() -> destinations.normalize(WithdrawalMethod.BANK, bank("12")), "destination.accountNumber");
        assertField(() -> destinations.normalize(WithdrawalMethod.BANK,
                new Destinations.Input(null, "Ana Pérez", "Banco", "ECU", "SAVINGS", "12345678", "0102030405")), "destination.country");
        assertField(() -> destinations.normalize(WithdrawalMethod.BANK,
                new Destinations.Input(null, "Ana Pérez", "Banco", "EC", "CREDIT", "12345678", "0102030405")), "destination.accountType");
        assertField(() -> destinations.normalize(WithdrawalMethod.BANK,
                new Destinations.Input(null, "A", "Banco", "EC", "SAVINGS", "12345678", "0102030405")), "destination.holderName");
        assertField(() -> destinations.normalize(null, paypal("a@b.co")), "method");
    }

    private static void assertField(ThrowingCallable call, String field) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
            assertThat(e.properties()).containsEntry("field", field);
            assertThat(e.properties().toString()).doesNotContain("12345678").doesNotContain("no-es-correo");
        });
    }

    @Test
    void jsonRoundTripsAndToStringNeverShowsTheData() {
        Destination d = destinations.normalize(WithdrawalMethod.BANK, bank("220133445566"));
        assertThat(destinations.fromJson(destinations.toJson(d))).isEqualTo(d);
        assertThat(d.toString()).doesNotContain("220133445566").doesNotContain("Instituto");
        assertThat(bank("220133445566").toString()).doesNotContain("220133445566");
    }
}
```

- [ ] **Step 2: Ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='WithdrawalMathTest,DestinationsTest'`
Expected: FAIL de compilación (no existen las clases).

- [ ] **Step 3: Módulo, enums, cálculo, destino y dinero**

`B/withdrawal/package-info.java`:

```java
/** Retiros: solicitudes de la institución, comisión, aprobación manual del superadmin y panel de pagos del portal (spec cobros C). */
@org.springframework.modulith.ApplicationModule(displayName = "Retiros")
package cloud.aulasvirtuales.lms.withdrawal;
```

`B/withdrawal/internal/WithdrawalStatus.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

/** Estados de una solicitud (spec C §3). REQUESTED y APPROVED son «abiertos»: a lo sumo uno por institución. */
public enum WithdrawalStatus {
    REQUESTED, APPROVED, PAID, REJECTED, CANCELLED;

    public boolean open() { return this == REQUESTED || this == APPROVED; }
}
```

`B/withdrawal/internal/WithdrawalMethod.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

public enum WithdrawalMethod { PAYPAL, BANK }
```

`B/withdrawal/internal/WithdrawalMath.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

/** Comisión y neto de un retiro en enteros (spec C §4): comisión = round(bruto × pct / 100), .5 hacia arriba; neto = bruto − comisión. */
public final class WithdrawalMath {

    public record Split(long grossCents, int commissionPct, long commissionCents, long netCents) { }

    private WithdrawalMath() { }

    public static Split split(long grossCents, int commissionPct) {
        if (grossCents <= 0) throw new IllegalArgumentException("grossCents must be positive");
        if (commissionPct < 0 || commissionPct > 100) throw new IllegalArgumentException("commissionPct must be between 0 and 100");
        // (g·p + 50) / 100 es el redondeo de g·p/100 con la mitad hacia arriba para enteros no negativos; multiplyExact evita desbordar en silencio
        long commission = Math.addExact(Math.multiplyExact(grossCents, (long) commissionPct), 50L) / 100L;
        return new Split(grossCents, commissionPct, commission, grossCents - commission);
    }
}
```

`B/withdrawal/internal/Destination.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

/** Destino del pago ya validado y normalizado. Se guarda cifrado; {@link #toString()} nunca muestra los datos (logs, excepciones). */
public record Destination(WithdrawalMethod method, String paypalEmail, String holderName, String bankName, String country,
                          String accountType, String accountNumber, String documentId) {
    @Override
    public String toString() { return "Destination[" + method + ", redacted]"; }
}
```

`B/withdrawal/internal/Destinations.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Valida y normaliza el destino de un retiro, calcula la pista visible y lo serializa para cifrarlo (spec C §2 «Métodos» y «Datos
 * bancarios»). Los errores nombran el campo ({@code field}) y nunca el valor.
 */
@Component
public class Destinations {

    /** Cuerpo sin validar. {@link #toString()} redactado: un log accidental del DTO no expone datos bancarios. */
    public record Input(@Size(max = 254) String paypalEmail, @Size(max = 120) String holderName, @Size(max = 120) String bankName,
                        @Size(max = 8) String country, @Size(max = 16) String accountType, @Size(max = 64) String accountNumber,
                        @Size(max = 40) String documentId) {
        @Override
        public String toString() { return "Destinations.Input[redacted]"; }
    }

    private static final Pattern EMAIL = Pattern.compile(
            "^(?=.{3,254}$)[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.[A-Za-z]{2,}$");
    private static final Pattern COUNTRY = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern ACCOUNT = Pattern.compile("^[A-Z0-9]{4,34}$");      // número local o IBAN (hasta 34)
    private static final Pattern DOCUMENT = Pattern.compile("^[A-Za-z0-9.-]{3,40}$");
    private static final Set<String> ACCOUNT_TYPES = Set.of("CHECKING", "SAVINGS");

    private final ObjectMapper json;

    Destinations(ObjectMapper json) { this.json = json; }

    public Destination normalize(WithdrawalMethod method, Input in) {
        if (method == null) throw invalid("method");
        if (in == null) throw invalid("destination");
        if (method == WithdrawalMethod.PAYPAL) {
            String email = trim(in.paypalEmail());
            if (email == null || !EMAIL.matcher(email).matches()) throw invalid("destination.paypalEmail");
            return new Destination(method, email.toLowerCase(Locale.ROOT), null, null, null, null, null, null);
        }
        String holder = text(in.holderName(), "destination.holderName");
        String bank = text(in.bankName(), "destination.bankName");
        String country = trim(in.country());
        country = country == null ? null : country.toUpperCase(Locale.ROOT);
        if (country == null || !COUNTRY.matcher(country).matches()) throw invalid("destination.country");
        String type = trim(in.accountType());
        if (type == null || !ACCOUNT_TYPES.contains(type)) throw invalid("destination.accountType");
        String account = in.accountNumber() == null ? null : in.accountNumber().replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (account == null || !ACCOUNT.matcher(account).matches()) throw invalid("destination.accountNumber");
        String doc = trim(in.documentId());
        if (doc == null || !DOCUMENT.matcher(doc).matches()) throw invalid("destination.documentId");
        return new Destination(method, null, holder, bank, country, type, account, doc);
    }

    /** «pa***@correo.com» o «···· 1234»: lo único del destino que la institución vuelve a ver. */
    public static String hint(Destination d) {
        if (d.method() == WithdrawalMethod.PAYPAL) {
            String e = d.paypalEmail();
            int at = e.indexOf('@');
            return e.substring(0, Math.min(2, at)) + "***" + e.substring(at);
        }
        String a = d.accountNumber();
        return "···· " + a.substring(a.length() - 4);
    }

    String toJson(Destination d) { return json.writeValueAsString(d); }

    Destination fromJson(String s) { return json.readValue(s, Destination.class); }

    private static String text(String v, String field) {
        String s = trim(v);
        if (s == null || s.length() < 2 || s.length() > 120 || s.chars().anyMatch(Character::isISOControl)) throw invalid(field);
        return s;
    }

    private static String trim(String v) {
        if (v == null) return null;
        String s = v.trim();
        return s.isEmpty() ? null : s;
    }

    private static DomainException invalid(String field) { return new DomainException(ErrorCode.VALIDATION).withProperty("field", field); }
}
```

`B/withdrawal/internal/Money.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import java.util.Locale;

/** «USD 12.34» / «USD -0.50» para mensajes de error, avisos y correos (el frontend formatea con Intl). */
final class Money {
    private Money() { }

    static String usd(long cents) {
        long abs = Math.abs(cents);
        return String.format(Locale.ROOT, "USD %s%d.%02d", cents < 0 ? "-" : "", abs / 100, abs % 100);
    }
}
```

- [ ] **Step 4: Ver que pasan las unitarias**

Run: `cd backend && ./mvnw -q test -Dtest='WithdrawalMathTest,DestinationsTest'`
Expected: PASS.

- [ ] **Step 5: Base de pruebas de retiros y prueba de los stores**

`T/withdrawal/internal/WithdrawalTestSupport.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Base de las pruebas de retiros: hereda de {@link BillingTestSupport} (mismo contexto de Spring, instituciones que se borran en
 * cascada al terminar, token del portal) y añade saldo de prueba, sumas del libro mayor y limpieza de los ajustes de retiro.
 */
public abstract class WithdrawalTestSupport extends BillingTestSupport {

    protected static final String PAYPAL_DEST = "{\"paypalEmail\":\"pagos@instituto.test\"}";
    protected static final String BANK_DEST = """
            {"holderName":"Instituto Andino","bankName":"Banco del Pacífico","country":"EC","accountType":"SAVINGS",\
            "accountNumber":"2201 3344 5566","documentId":"1790012345001"}""";
    protected static final String ACCOUNT = "220133445566";
    protected static final String DOCUMENT = "1790012345001";

    @Autowired protected WithdrawalStore withdrawals;
    @Autowired protected WithdrawalLedgerStore withdrawalLedger;
    @Autowired protected TenantBalance tenantBalance;

    @AfterEach
    void clearWithdrawalSettings() {
        for (String k : List.of(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, SettingKeys.BILLING_CONTACT_EMAIL)) {
            settings.clear(rootId, k);
        }
    }

    protected JdbcClient jdbc() { return JdbcClient.create(dataSource); }

    /** Saldo de prueba con un ADJUSTMENT positivo (no depende de los pagos de B), disponible desde {@code availableAt}. */
    protected void credit(UUID tenantId, long cents, Instant availableAt) {
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, note) VALUES (:id, :t, 'ADJUSTMENT', :a, :at, 'saldo de prueba')")
                .param("id", UUID.randomUUID()).param("t", tenantId).param("a", cents)
                .param("at", OffsetDateTime.ofInstant(availableAt, ZoneOffset.UTC)).update();
    }

    protected void credit(UUID tenantId, long cents) { credit(tenantId, cents, Instant.now().minusSeconds(60)); }

    protected long ledgerSum(UUID tenantId) {
        return jdbc().sql("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE tenant_id = :t").param("t", tenantId).query(Long.class).single();
    }

    protected long ledgerCount(UUID withdrawalId, String kind) {
        return jdbc().sql("SELECT count(*) FROM ledger_entry WHERE withdrawal_id = :w AND kind = :k").param("w", withdrawalId).param("k", kind)
                .query(Long.class).single();
    }

    protected void setCommission(int pct) { settings.update(rootId, Map.of(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, String.valueOf(pct))); }

    protected void setMin(long cents) { settings.update(rootId, Map.of(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, String.valueOf(cents))); }

    /** POST /api/tenant/withdrawals como el administrador de {@link #t}. */
    protected MvcTestResult requestWithdrawal(long cents, String method, String destinationJson) {
        return api.post(admin, "/api/tenant/withdrawals", "{\"amountCents\":%d,\"method\":\"%s\",\"destination\":%s}".formatted(cents, method, destinationJson));
    }
}
```

`T/withdrawal/internal/WithdrawalStoreTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class WithdrawalStoreTest extends WithdrawalTestSupport {

    @Autowired PlatformTransactionManager txManager;

    private Withdrawal draft(long gross, long commission) {
        return new Withdrawal(UUID.randomUUID(), t.tenantId(), t.adminUserId(), WithdrawalStatus.REQUESTED, gross, BigDecimal.TEN, commission,
                gross - commission, WithdrawalMethod.PAYPAL, "pa***@x.test", null, null, null, null, null, null, null, null);
    }

    private <R> R inTx(Supplier<R> body) { return new TransactionTemplate(txManager).execute(s -> body.get()); }

    private Withdrawal reserved(long gross, long commission) {
        Withdrawal w = draft(gross, commission);
        inTx(() -> {
            withdrawals.lockTenant(t.tenantId());
            withdrawals.insert(w, new byte[] {9});
            withdrawalLedger.reserve(w);
            withdrawals.event(w.id(), t.tenantId(), "REQUESTED", "TENANT_USER", t.adminUserId(), null);
            return null;
        });
        return w;
    }

    @Test
    void lockTenantRequiresATransaction() {
        assertThatThrownBy(() -> withdrawals.lockTenant(t.tenantId())).isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test
    void transitionsOnlyHappenFromTheExpectedState() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = reserved(10_000, 1_000);
        Withdrawal read = withdrawals.byId(w.id()).orElseThrow();
        assertThat(read.status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(read.commissionPct()).isEqualByComparingTo("10");
        assertThat(read.requestedAt()).isNotNull();
        assertThat(withdrawals.openOf(t.tenantId())).map(Withdrawal::id).contains(w.id());
        assertThat(withdrawals.destinationOf(w.id())).hasValueSatisfying(b -> assertThat(b).containsExactly(9));
        assertThat(inTx(() -> withdrawals.markPaid(w.id(), rootId, "PP-1"))).isFalse();   // REQUESTED → PAID no (R16)
        assertThat(inTx(() -> withdrawals.approve(w.id(), rootId))).isTrue();
        assertThat(inTx(() -> withdrawals.approve(w.id(), rootId))).isFalse();
        assertThat(inTx(() -> withdrawals.cancel(w.id()))).isFalse();                      // una APPROVED no se cancela
        assertThat(inTx(() -> withdrawals.markPaid(w.id(), rootId, "PP-1"))).isTrue();
        Withdrawal paid = withdrawals.byId(w.id()).orElseThrow();
        assertThat(paid.status()).isEqualTo(WithdrawalStatus.PAID);
        assertThat(paid.paidReference()).isEqualTo("PP-1");
        assertThat(paid.paidBy()).isEqualTo(rootId);
        assertThat(paid.decidedBy()).isEqualTo(rootId);
        assertThat(withdrawals.openOf(t.tenantId())).isEmpty();
        assertThat(withdrawals.referenceTaken("PP-1")).isTrue();
        assertThat(withdrawals.referenceTaken("PP-2")).isFalse();
        assertThat(withdrawals.events(w.id())).extracting(WithdrawalStore.Event::action).containsExactly("REQUESTED");
    }

    @Test
    void reservationAndReleaseAreAppendOnlyEntriesOfTheWithdrawal() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = reserved(10_000, 1_000);
        assertThat(withdrawalLedger.ofWithdrawal(w.id())).extracting(WithdrawalLedgerStore.Entry::kind, WithdrawalLedgerStore.Entry::amountCents)
                .containsExactlyInAnyOrder(tuple("WITHDRAWAL", -9_000L), tuple("COMMISSION", -1_000L));
        assertThat(ledgerSum(t.tenantId())).isZero();
        inTx(() -> { withdrawalLedger.release(w, "rechazado"); return null; });
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
        // un segundo ADJUSTMENT del mismo retiro lo impide el único parcial (Review Focus 7)
        assertThatThrownBy(() -> inTx(() -> { withdrawalLedger.release(w, "otra vez"); return null; })).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aZeroCommissionWritesNoCommissionEntry() {
        credit(t.tenantId(), 5_000);
        Withdrawal w = reserved(5_000, 0);
        assertThat(withdrawalLedger.ofWithdrawal(w.id())).extracting(WithdrawalLedgerStore.Entry::kind).containsExactly("WITHDRAWAL");
    }

    @Test
    void debitsCountAsAvailableImmediately() {
        credit(t.tenantId(), 10_000);
        reserved(4_000, 400);
        // una lectura con un instante anterior al commit (el now() de otra transacción que empezó antes) ya ve el débito (Review Focus 8)
        long seenEarlier = jdbc().sql("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entry WHERE tenant_id = :t AND available_at <= now() - interval '10 seconds'")
                .param("t", t.tenantId()).query(Long.class).single();
        assertThat(seenEarlier).isEqualTo(6_000);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(6_000);
        assertThat(tenantBalance.of(t.tenantId()).pendingCents()).isZero();
    }

    @Test
    void pageCountsAndRequestTimes() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = reserved(3_000, 300);
        assertThat(withdrawals.page(WithdrawalStatus.REQUESTED, t.tenantId(), 0, 50)).extracting(Withdrawal::id).containsExactly(w.id());
        assertThat(withdrawals.page(WithdrawalStatus.PAID, t.tenantId(), 0, 50)).isEmpty();
        assertThat(withdrawals.page(null, t.tenantId(), 0, 50)).hasSize(1);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).hasSize(1);
        assertThat(withdrawals.counts().requested()).isGreaterThanOrEqualTo(1);
        assertThat(withdrawals.requestTimesSince(t.tenantId(), Instant.now().minusSeconds(3600))).hasSize(1);
    }
}
```

- [ ] **Step 6: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=WithdrawalStoreTest`
Expected: FAIL de compilación (`WithdrawalStore`, `WithdrawalLedgerStore`, `TenantBalance` no existen).

- [ ] **Step 7: Ajustes, stores y adaptador**

`B/withdrawal/internal/WithdrawalSettings.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Ajustes de retiro con sus valores por defecto (spec C §2). Se leen «en fresco»: el porcentaje que se congela es el vigente al solicitar. */
@Component
public class WithdrawalSettings {

    public static final int DEFAULT_COMMISSION_PCT = 10;
    public static final long DEFAULT_MIN_CENTS = 2_000L;

    /** {@code contactEmail} es nulo si el superadmin no lo configuró. */
    public record Values(int commissionPct, long minCents, String contactEmail) { }

    private final PlatformSettings settings;

    WithdrawalSettings(PlatformSettings settings) { this.settings = settings; }

    public Values current() {
        Map<String, String> v = settings.fresh().values();
        String pct = v.get(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT);
        String min = v.get(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS);
        return new Values(pct == null ? DEFAULT_COMMISSION_PCT : Integer.parseInt(pct), min == null ? DEFAULT_MIN_CENTS : Long.parseLong(min),
                v.get(SettingKeys.BILLING_CONTACT_EMAIL));
    }
}
```

`B/withdrawal/internal/WithdrawalStore.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Solicitudes de retiro ({@code withdrawal}) e historial ({@code withdrawal_event}); tablas globales sin RLS. El destino cifrado nunca
 * viaja en {@link Withdrawal}: solo {@link #destinationOf} lo devuelve, para que el portal lo descifre. Las transiciones son
 * condicionadas (devuelven {@code false} si el estado ya no era el esperado) y se llaman bajo {@link #lockTenant}.
 */
@Component
public class WithdrawalStore {

    public record Withdrawal(UUID id, UUID tenantId, UUID requestedBy, WithdrawalStatus status, long grossCents, BigDecimal commissionPct,
                             long commissionCents, long netCents, WithdrawalMethod method, String destinationHint, Instant requestedAt,
                             UUID decidedBy, Instant decidedAt, UUID paidBy, Instant paidAt, String paidReference, String rejectReason,
                             Instant updatedAt) { }

    public record Event(UUID id, UUID withdrawalId, String action, String actorKind, UUID actorId, Instant at, String detail) { }

    public record Counts(int requested, int approved) { }

    private static final String COLS = """
            id, tenant_id, requested_by, status, gross_cents, commission_pct, commission_cents, net_cents, method, destination_hint,
            requested_at, decided_by, decided_at, paid_by, paid_at, paid_reference, reject_reason, updated_at""";
    private final JdbcClient jdbc;

    WithdrawalStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Instant ts(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static OffsetDateTime odt(Instant i) { return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC); }

    static Withdrawal map(ResultSet rs, int n) throws SQLException {
        return new Withdrawal(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("requested_by", UUID.class),
                WithdrawalStatus.valueOf(rs.getString("status")), rs.getLong("gross_cents"), rs.getBigDecimal("commission_pct"),
                rs.getLong("commission_cents"), rs.getLong("net_cents"), WithdrawalMethod.valueOf(rs.getString("method")),
                rs.getString("destination_hint"), ts(rs, "requested_at"), rs.getObject("decided_by", UUID.class), ts(rs, "decided_at"),
                rs.getObject("paid_by", UUID.class), ts(rs, "paid_at"), rs.getString("paid_reference"), rs.getString("reject_reason"),
                ts(rs, "updated_at"));
    }

    /** Serializa toda escritura de retiros de la institución hasta el fin de la transacción. Primer y único bloqueo de C. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockTenant(UUID tenantId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('withdrawal:tenant:' || :t, 0))").param("t", tenantId.toString()).query().singleRow();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(Withdrawal w, byte[] destinationEnc) {
        jdbc.sql("""
                INSERT INTO withdrawal (id, tenant_id, requested_by, status, gross_cents, commission_pct, commission_cents, net_cents, method,
                                        destination_enc, destination_hint)
                VALUES (:id, :t, :by, 'REQUESTED', :gross, :pct, :comm, :net, :method, :enc, :hint)""")
                .param("id", w.id()).param("t", w.tenantId()).param("by", w.requestedBy()).param("gross", w.grossCents())
                .param("pct", w.commissionPct()).param("comm", w.commissionCents()).param("net", w.netCents()).param("method", w.method().name())
                .param("enc", destinationEnc).param("hint", w.destinationHint()).update();
    }

    @Transactional(readOnly = true)
    public Optional<Withdrawal> byId(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM withdrawal WHERE id = :id").param("id", id).query(WithdrawalStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<Withdrawal> openOf(UUID tenantId) {
        return jdbc.sql("SELECT " + COLS + " FROM withdrawal WHERE tenant_id = :t AND status IN ('REQUESTED','APPROVED')")
                .param("t", tenantId).query(WithdrawalStore::map).optional();
    }

    @Transactional(readOnly = true)
    public List<Withdrawal> ofTenant(UUID tenantId, int page, int size) {
        return jdbc.sql("SELECT " + COLS + " FROM withdrawal WHERE tenant_id = :t ORDER BY requested_at DESC, id OFFSET :off LIMIT :size")
                .param("t", tenantId).param("off", page * size).param("size", size).query(WithdrawalStore::map).list();
    }

    /** Cola del portal: las abiertas de la más antigua a la más nueva (orden de atención); el resto, de la más nueva a la más antigua. */
    @Transactional(readOnly = true)
    public List<Withdrawal> page(WithdrawalStatus status, UUID tenantId, int page, int size) {
        String order = status != null && status.open() ? "ASC" : "DESC";
        return jdbc.sql("""
                SELECT %s FROM withdrawal WHERE (:s::text IS NULL OR status = :s) AND (:t::uuid IS NULL OR tenant_id = :t)
                 ORDER BY requested_at %s, id OFFSET :off LIMIT :size""".formatted(COLS, order))
                .param("s", status == null ? null : status.name()).param("t", tenantId).param("off", page * size).param("size", size)
                .query(WithdrawalStore::map).list();
    }

    @Transactional(readOnly = true)
    public Counts counts() {
        return jdbc.sql("SELECT count(*) FILTER (WHERE status = 'REQUESTED') AS r, count(*) FILTER (WHERE status = 'APPROVED') AS a FROM withdrawal")
                .query((rs, n) -> new Counts(rs.getInt("r"), rs.getInt("a"))).single();
    }

    /** Instantes de las solicitudes de la institución desde {@code since}, de la más antigua a la más nueva (límite por institución, R12). */
    @Transactional(readOnly = true)
    public List<Instant> requestTimesSince(UUID tenantId, Instant since) {
        return jdbc.sql("SELECT requested_at FROM withdrawal WHERE tenant_id = :t AND requested_at > :since ORDER BY requested_at ASC")
                .param("t", tenantId).param("since", odt(since)).query((rs, n) -> ts(rs, "requested_at")).list();
    }

    @Transactional(readOnly = true)
    public Optional<byte[]> destinationOf(UUID id) {
        return jdbc.sql("SELECT destination_enc FROM withdrawal WHERE id = :id").param("id", id).query((rs, n) -> rs.getBytes(1)).optional();
    }

    @Transactional(readOnly = true)
    public boolean referenceTaken(String reference) {
        return Boolean.TRUE.equals(jdbc.sql("SELECT EXISTS (SELECT 1 FROM withdrawal WHERE paid_reference = :r)").param("r", reference)
                .query(Boolean.class).single());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean approve(UUID id, UUID actor) {
        return jdbc.sql("""
                UPDATE withdrawal SET status = 'APPROVED', decided_by = :a, decided_at = now(), updated_at = now()
                 WHERE id = :id AND status = 'REQUESTED'""").param("id", id).param("a", actor).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reject(UUID id, UUID actor, String reason) {
        return jdbc.sql("""
                UPDATE withdrawal SET status = 'REJECTED', decided_by = :a, decided_at = now(), reject_reason = :r, updated_at = now()
                 WHERE id = :id AND status IN ('REQUESTED','APPROVED')""").param("id", id).param("a", actor).param("r", reason).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markPaid(UUID id, UUID actor, String reference) {
        return jdbc.sql("""
                UPDATE withdrawal SET status = 'PAID', paid_by = :a, paid_at = now(), paid_reference = :r, updated_at = now()
                 WHERE id = :id AND status = 'APPROVED'""").param("id", id).param("a", actor).param("r", reference).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean cancel(UUID id) {
        return jdbc.sql("UPDATE withdrawal SET status = 'CANCELLED', updated_at = now() WHERE id = :id AND status = 'REQUESTED'")
                .param("id", id).update() == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void event(UUID withdrawalId, UUID tenantId, String action, String actorKind, UUID actorId, String detail) {
        jdbc.sql("""
                INSERT INTO withdrawal_event (id, withdrawal_id, tenant_id, action, actor_kind, actor_id, detail)
                VALUES (:id, :w, :t, :action, :kind, :actor, :detail)""")
                .param("id", UUID.randomUUID()).param("w", withdrawalId).param("t", tenantId).param("action", action).param("kind", actorKind)
                .param("actor", actorId).param("detail", detail).update();
    }

    @Transactional(readOnly = true)
    public List<Event> events(UUID withdrawalId) {
        return jdbc.sql("SELECT id, withdrawal_id, action, actor_kind, actor_id, at, detail FROM withdrawal_event WHERE withdrawal_id = :w ORDER BY at, id")
                .param("w", withdrawalId)
                .query((rs, n) -> new Event(rs.getObject("id", UUID.class), rs.getObject("withdrawal_id", UUID.class), rs.getString("action"),
                        rs.getString("actor_kind"), rs.getObject("actor_id", UUID.class), ts(rs, "at"), rs.getString("detail"))).list();
    }
}
```

`B/withdrawal/internal/WithdrawalLedgerStore.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Asientos de C en el libro mayor de B ({@code ledger_entry}, de solo añadir; R5–R7). Todos llevan {@code withdrawal_id}; el único
 * parcial {@code (withdrawal_id, kind)} impide reservar o devolver dos veces. Los débitos cuentan como disponibles desde la época.
 */
@Component
public class WithdrawalLedgerStore {

    /** Un débito nunca puede quedar «pendiente»: así ninguna lectura del saldo, con el now() que sea, deja de verlo. */
    static final OffsetDateTime DEBIT_AVAILABLE_AT = OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);

    public record Entry(UUID id, String kind, long amountCents, Instant availableAt, String note) { }

    private final JdbcClient jdbc;

    WithdrawalLedgerStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Reserva el bruto: WITHDRAWAL por −neto y COMMISSION por −comisión (cada uno solo si no es cero). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(Withdrawal w) {
        if (w.netCents() > 0) insert(w, "WITHDRAWAL", -w.netCents(), DEBIT_AVAILABLE_AT, "retiro " + w.id());
        if (w.commissionCents() > 0) {
            insert(w, "COMMISSION", -w.commissionCents(), DEBIT_AVAILABLE_AT,
                    "comisión " + w.commissionPct().stripTrailingZeros().toPlainString() + " % del retiro " + w.id());
        }
    }

    /** Devuelve el bruto completo con un ADJUSTMENT positivo, disponible desde ya (rechazo o cancelación). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(Withdrawal w, String note) {
        insert(w, "ADJUSTMENT", w.grossCents(), OffsetDateTime.now(ZoneOffset.UTC), note + " " + w.id());
    }

    @Transactional(readOnly = true)
    public List<Entry> ofWithdrawal(UUID withdrawalId) {
        return jdbc.sql("SELECT id, kind, amount_cents, available_at, note FROM ledger_entry WHERE withdrawal_id = :w ORDER BY created_at, kind")
                .param("w", withdrawalId)
                .query((rs, n) -> new Entry(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getLong("amount_cents"),
                        WithdrawalStore.ts(rs, "available_at"), rs.getString("note"))).list();
    }

    private void insert(Withdrawal w, String kind, long amount, OffsetDateTime availableAt, String note) {
        jdbc.sql("""
                INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, withdrawal_id, note)
                VALUES (:id, :t, :k, :a, :at, :w, :n)""")
                .param("id", UUID.randomUUID()).param("t", w.tenantId()).param("k", kind).param("a", amount).param("at", availableAt)
                .param("w", w.id()).param("n", note).update();
    }
}
```

`B/withdrawal/internal/TenantBalance.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.membership.Ledger;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Único punto de C que conoce la API de B («Dependencias de B», punto 2). Se llama dentro de la transacción y bajo el bloqueo del llamante. */
@Component
public class TenantBalance {

    public record Snapshot(long availableCents, long pendingCents) { }

    private final Ledger ledger;

    TenantBalance(Ledger ledger) { this.ledger = ledger; }

    public Snapshot of(UUID tenantId) {
        LedgerBalance b = ledger.balance(tenantId);
        return new Snapshot(b.availableCents(), b.pendingCents());
    }
}
```

- [ ] **Step 8: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='WithdrawalMathTest,DestinationsTest,WithdrawalStoreTest,ModularityTest'`
Expected: PASS. (Si `ModularityTest` falla por `withdrawal → membership.Ledger`, revisar que `Ledger` esté en el paquete raíz de `membership` y no en `internal`.)

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/withdrawal backend/src/test/java/cloud/aulasvirtuales/lms/withdrawal
git commit -m "feat(withdrawal): cálculo de comisión en enteros, destino validado y cifrable, stores de retiros y asientos del libro mayor

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Solicitar, resumen y cancelar (`WithdrawalService`)

**Files:**
- Create: `B/withdrawal/internal/WithdrawalService.java`
- Test: `T/withdrawal/internal/WithdrawalRequestTest.java`

**Interfaces:**
- Consumes: Tarea 2 (`WithdrawalStore`, `WithdrawalLedgerStore`, `TenantBalance`, `WithdrawalSettings`, `Destinations`, `WithdrawalMath`, `Money`); `SecretBox` (Tarea 1); `PlatformTransactionManager`.
- Produces:
  - `WithdrawalService.Summary(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, Withdrawal open)`, `WithdrawalService.Result(Withdrawal withdrawal, boolean changed)`.
  - `Summary summary(UUID tenantId)`, `List<Withdrawal> history(UUID tenantId, int page, int size)`, `Withdrawal request(UUID tenantId, UUID userId, long amountCents, WithdrawalMethod method, Destinations.Input destination)`, `Result cancel(UUID tenantId, UUID userId, UUID withdrawalId)`, `Destination destination(UUID withdrawalId)`, `TenantBalance.Snapshot balanceOf(UUID tenantId)`.
  - Constantes `REQUESTS_PER_DAY = 5`, `PROCESSING_HOURS = 24`, `TENANT_USER`, `PLATFORM_USER`; `static String context(UUID id)` = `"withdrawal:" + id`.

- [ ] **Step 1: Prueba**

`T/withdrawal/internal/WithdrawalRequestTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WithdrawalRequestTest extends WithdrawalTestSupport {

    @Autowired WithdrawalService service;

    private Withdrawal request(long cents) {
        return service.request(t.tenantId(), t.adminUserId(), cents, WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test"));
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    void requestReservesTheGrossAndFreezesTheCommission() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        assertThat(w.status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(w.grossCents()).isEqualTo(10_000);
        assertThat(w.commissionCents()).isEqualTo(1_000);
        assertThat(w.netCents()).isEqualTo(9_000);
        assertThat(w.commissionPct()).isEqualByComparingTo("10");
        assertThat(w.destinationHint()).isEqualTo("pa***@instituto.test");
        assertThat(ledgerSum(t.tenantId())).isZero();
        WithdrawalService.Summary s = service.summary(t.tenantId());
        assertThat(s.availableCents()).isZero();
        assertThat(s.open().id()).isEqualTo(w.id());
        assertThat(s.processingHours()).isEqualTo(24);
        assertThat(withdrawals.events(w.id())).extracting(WithdrawalStore.Event::action, WithdrawalStore.Event::actorKind)
                .containsExactly(tuple("REQUESTED", "TENANT_USER"));
    }

    @Test
    void belowTheMinimumAboveTheAvailableAndPendingMoneyAreRejected() {
        credit(t.tenantId(), 5_000);
        credit(t.tenantId(), 5_000, Instant.now().plusSeconds(86_400L * 7));   // retenido (billing.hold_days de B)
        assertThatThrownBy(() -> request(1_999)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_BELOW_MIN);
            assertThat(e.properties()).containsEntry("minCents", 2_000L);
        });
        assertThatThrownBy(() -> request(6_000)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_INSUFFICIENT);
            assertThat(e.properties()).containsEntry("availableCents", 5_000L);
        });
        WithdrawalService.Summary s = service.summary(t.tenantId());
        assertThat(s.availableCents()).isEqualTo(5_000);
        assertThat(s.pendingCents()).isEqualTo(5_000);
        assertThat(request(5_000).status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).hasSize(1);   // los rechazos no dejaron filas
    }

    @Test
    void onlyOneOpenRequestPerTenant() {
        credit(t.tenantId(), 10_000);
        request(3_000);
        assertCode(() -> request(3_000), ErrorCode.WITHDRAWAL_OPEN);
    }

    @Test
    void concurrentRequestsNeverExceedTheBalance() throws Exception {
        credit(t.tenantId(), 10_000);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                fs.add(pool.submit(() -> {
                    go.await();
                    try {
                        request(6_000);
                        created.incrementAndGet();
                    } catch (DomainException e) {
                        refused.incrementAndGet();   // WITHDRAWAL_OPEN o WITHDRAWAL_INSUFFICIENT; cualquier otra excepción hace fallar f.get
                    }
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(created.get()).isEqualTo(1);
        assertThat(refused.get()).isEqualTo(3);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(4_000);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(4_000);
    }

    @Test
    void cancelReturnsTheMoneyOnceAndIsIdempotent() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        WithdrawalService.Result r = service.cancel(t.tenantId(), t.adminUserId(), w.id());
        assertThat(r.changed()).isTrue();
        assertThat(r.withdrawal().status()).isEqualTo(WithdrawalStatus.CANCELLED);
        assertThat(service.cancel(t.tenantId(), t.adminUserId(), w.id()).changed()).isFalse();
        assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isEqualTo(1);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
        TestFixtures.ProvisionedTenant other = provision("wdo");
        assertCode(() -> service.cancel(other.tenantId(), other.adminUserId(), w.id()), ErrorCode.NOT_FOUND);
        assertThat(request(10_000).status()).isEqualTo(WithdrawalStatus.REQUESTED);   // lo devuelto se puede volver a pedir
    }

    @Test
    void requestsPerTenantAreLimitedPerDay() {
        setMin(100);
        credit(t.tenantId(), 100_000);
        for (int i = 0; i < WithdrawalService.REQUESTS_PER_DAY; i++) {
            Withdrawal w = request(100);
            service.cancel(t.tenantId(), t.adminUserId(), w.id());
        }
        assertThatThrownBy(() -> request(100)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
            assertThat((Long) e.properties().get("retryAfterSeconds")).isBetween(1L, 86_400L);
        });
    }

    @Test
    void roundsHalfUpAtOneCent() {
        setMin(100);
        credit(t.tenantId(), 1_000);
        Withdrawal w = request(105);   // 10 % de 105 = 10,5 → 11
        assertThat(w.commissionCents()).isEqualTo(11);
        assertThat(w.netCents()).isEqualTo(94);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(1_000 - 105);
    }

    @Test
    void bankDestinationIsEncryptedAtRestAndOnlyTheServiceReadsItBack() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 10_000, WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        assertThat(w.destinationHint()).isEqualTo("···· 5566");
        assertThat(superuserCount("""
                SELECT count(*) FROM withdrawal WHERE id = '%s' AND (position(convert_to('%s', 'UTF8') in destination_enc) > 0
                   OR position(convert_to('%s', 'UTF8') in destination_enc) > 0 OR destination_hint LIKE '%%%s%%')"""
                .formatted(w.id(), ACCOUNT, DOCUMENT, ACCOUNT))).isZero();
        Destination d = service.destination(w.id());
        assertThat(d.accountNumber()).isEqualTo(ACCOUNT);
        assertThat(d.documentId()).isEqualTo(DOCUMENT);
    }

    @Test
    void invalidDestinationsAreRejectedBeforeAnythingIsWritten() {
        credit(t.tenantId(), 10_000);
        assertCode(() -> service.request(t.tenantId(), t.adminUserId(), 5_000, WithdrawalMethod.BANK, DestinationsTest.bank("12")), ErrorCode.VALIDATION);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).isEmpty();
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=WithdrawalRequestTest`
Expected: FAIL de compilación (`WithdrawalService` no existe).

- [ ] **Step 3: Implementar**

`B/withdrawal/internal/WithdrawalService.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.SecretBox;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ciclo de vida de un retiro (spec C §3). Cada escritura es una transacción corta cuya primera sentencia es el bloqueo de la
 * institución; relee el estado bajo el bloqueo, decide y escribe la fila, sus asientos y su evento a la vez. Lo que no es de base de
 * datos (validar y cifrar el destino) va antes de abrirla; los avisos, después del commit (Tarea 5). Una transición repetida es un no-op.
 */
@Service
public class WithdrawalService {

    /** Solicitudes por institución en 24 h, contando canceladas y rechazadas (R12). */
    static final int REQUESTS_PER_DAY = 5;
    /** Compromiso mostrado a la institución: «se procesa en hasta 24 h» (spec C §1). */
    public static final int PROCESSING_HOURS = 24;
    static final String TENANT_USER = "TENANT_USER";
    static final String PLATFORM_USER = "PLATFORM_USER";

    public record Summary(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, Withdrawal open) { }

    /** La fila releída y si la llamada cambió algo (una repetición idempotente no avisa ni audita). */
    public record Result(Withdrawal withdrawal, boolean changed) { }

    private final WithdrawalStore store;
    private final WithdrawalLedgerStore ledger;
    private final TenantBalance balance;
    private final WithdrawalSettings settings;
    private final Destinations destinations;
    private final SecretBox box;
    private final TransactionTemplate tx;

    WithdrawalService(WithdrawalStore store, WithdrawalLedgerStore ledger, TenantBalance balance, WithdrawalSettings settings,
                      Destinations destinations, SecretBox box, PlatformTransactionManager txManager) {
        this.store = store;
        this.ledger = ledger;
        this.balance = balance;
        this.settings = settings;
        this.destinations = destinations;
        this.box = box;
        this.tx = new TransactionTemplate(txManager);
    }

    public Summary summary(UUID tenantId) {
        WithdrawalSettings.Values cfg = settings.current();
        TenantBalance.Snapshot b = balance.of(tenantId);
        return new Summary(b.availableCents(), b.pendingCents(), cfg.minCents(), cfg.commissionPct(), PROCESSING_HOURS, store.openOf(tenantId).orElse(null));
    }

    public List<Withdrawal> history(UUID tenantId, int page, int size) { return store.ofTenant(tenantId, page, size); }

    public Withdrawal request(UUID tenantId, UUID userId, long amountCents, WithdrawalMethod method, Destinations.Input input) {
        if (!box.available()) throw new DomainException(ErrorCode.WITHDRAWAL_UNAVAILABLE);
        Destination destination = destinations.normalize(method, input);
        WithdrawalSettings.Values cfg = settings.current();
        if (amountCents < cfg.minCents()) {
            throw new DomainException(ErrorCode.WITHDRAWAL_BELOW_MIN, Money.usd(cfg.minCents())).withProperty("minCents", cfg.minCents());
        }
        WithdrawalMath.Split split = WithdrawalMath.split(amountCents, cfg.commissionPct());
        UUID id = UUID.randomUUID();
        byte[] sealed = box.seal(context(id), destinations.toJson(destination));   // CPU, fuera de la transacción
        Withdrawal draft = new Withdrawal(id, tenantId, userId, WithdrawalStatus.REQUESTED, split.grossCents(), BigDecimal.valueOf(split.commissionPct()),
                split.commissionCents(), split.netCents(), method, Destinations.hint(destination), null, null, null, null, null, null, null, null);
        return tx.execute(s -> {
            store.lockTenant(tenantId);
            if (store.openOf(tenantId).isPresent()) throw new DomainException(ErrorCode.WITHDRAWAL_OPEN);
            Instant now = Instant.now();
            List<Instant> recent = store.requestTimesSince(tenantId, now.minus(Duration.ofHours(24)));
            if (recent.size() >= REQUESTS_PER_DAY) {
                Instant oldestCounted = recent.get(recent.size() - REQUESTS_PER_DAY);
                long retry = Math.max(1, Duration.between(now, oldestCounted.plus(Duration.ofHours(24))).toSeconds());
                throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retry);
            }
            long available = balance.of(tenantId).availableCents();   // bajo el bloqueo: ninguna otra solicitud de la institución escribe a la vez
            if (amountCents > available) {
                throw new DomainException(ErrorCode.WITHDRAWAL_INSUFFICIENT, Money.usd(Math.max(0, available))).withProperty("availableCents", available);
            }
            store.insert(draft, sealed);
            ledger.reserve(draft);
            store.event(id, tenantId, "REQUESTED", TENANT_USER, userId, null);
            return store.byId(id).orElseThrow();
        });
    }

    /** Solo desde REQUESTED (spec §3); devuelve el bruto con un ADJUSTMENT. Una ya cancelada es un no-op; la de otra institución, 404. */
    public Result cancel(UUID tenantId, UUID userId, UUID withdrawalId) {
        return tx.execute(s -> {
            store.lockTenant(tenantId);
            Withdrawal w = store.byId(withdrawalId).filter(x -> x.tenantId().equals(tenantId))
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (w.status() == WithdrawalStatus.CANCELLED) return new Result(w, false);
            if (w.status() != WithdrawalStatus.REQUESTED || !store.cancel(w.id())) throw state();
            ledger.release(w, "cancelado por la institución");
            store.event(w.id(), tenantId, "CANCELLED", TENANT_USER, userId, null);
            return new Result(store.byId(w.id()).orElseThrow(), true);
        });
    }

    /** Destino descifrado para el portal. Quien lo llama registra la lectura en la auditoría (Tarea 7). */
    public Destination destination(UUID withdrawalId) {
        byte[] sealed = store.destinationOf(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!box.available()) throw new DomainException(ErrorCode.WITHDRAWAL_UNAVAILABLE);
        return destinations.fromJson(box.open(context(withdrawalId), sealed));
    }

    public TenantBalance.Snapshot balanceOf(UUID tenantId) { return balance.of(tenantId); }

    static String context(UUID id) { return "withdrawal:" + id; }

    private static DomainException state() { return new DomainException(ErrorCode.WITHDRAWAL_STATE); }
}
```

- [ ] **Step 4: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='WithdrawalRequestTest,WithdrawalStoreTest,ModularityTest'`
Expected: PASS. Si `concurrentRequestsNeverExceedTheBalance` deja más de una creada, revisar que `Ledger.balance` de B no cachee ni abra su propia transacción con `REQUIRES_NEW` («Dependencias de B», punto 2).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/withdrawal backend/src/test/java/cloud/aulasvirtuales/lms/withdrawal
git commit -m "feat(withdrawal): solicitud de retiro con reserva bajo bloqueo, comisión congelada, destino cifrado, límite diario y cancelación

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Transiciones del portal: aprobar, rechazar y marcar pagada

**Files:**
- Modify: `B/withdrawal/internal/WithdrawalService.java`
- Test: `T/withdrawal/internal/WithdrawalTransitionsTest.java`

**Interfaces:**
- Consumes: Tareas 2 y 3.
- Produces: `Result approve(UUID withdrawalId, UUID actor)`, `Result reject(UUID withdrawalId, UUID actor, String reason)`, `Result markPaid(UUID withdrawalId, UUID actor, String reference)` (el `actor` es el `platform_user`).

- [ ] **Step 1: Prueba**

`T/withdrawal/internal/WithdrawalTransitionsTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WithdrawalTransitionsTest extends WithdrawalTestSupport {

    @Autowired WithdrawalService service;

    private Withdrawal request(TestFixtures.ProvisionedTenant tenant, long cents) {
        return service.request(tenant.tenantId(), tenant.adminUserId(), cents, WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test"));
    }

    private Withdrawal request(long cents) { return request(t, cents); }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    private static <R> List<R> race(int n, Callable<R> call) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<R>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) fs.add(pool.submit(() -> { go.await(); return call.call(); }));
            go.countDown();
            List<R> out = new ArrayList<>();
            for (Future<R> f : fs) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void approveThenPaidKeepsTheReservationAndRepeatsAreNoOps() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        assertThat(service.approve(w.id(), rootId).changed()).isTrue();
        assertThat(service.approve(w.id(), rootId).changed()).isFalse();
        WithdrawalService.Result paid = service.markPaid(w.id(), rootId, " PP-123 ");
        assertThat(paid.changed()).isTrue();
        assertThat(paid.withdrawal().status()).isEqualTo(WithdrawalStatus.PAID);
        assertThat(paid.withdrawal().paidReference()).isEqualTo("PP-123");
        assertThat(ledgerSum(t.tenantId())).isZero();               // pagar no mueve el saldo: ya estaba reservado (R5)
        assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isZero();
        assertThat(withdrawals.events(w.id())).extracting(WithdrawalStore.Event::action).containsExactly("REQUESTED", "APPROVED", "PAID");
    }

    @Test
    void paidIsIdempotentWithTheSameReferenceAndConflictsOtherwise() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        service.approve(w.id(), rootId);
        assertThat(service.markPaid(w.id(), rootId, "PP-123").changed()).isTrue();
        assertThat(service.markPaid(w.id(), rootId, "PP-123").changed()).isFalse();
        assertCode(() -> service.markPaid(w.id(), rootId, "PP-999"), ErrorCode.WITHDRAWAL_STATE);
        assertCode(() -> service.markPaid(w.id(), rootId, "   "), ErrorCode.VALIDATION);
        assertThat(withdrawals.byId(w.id()).orElseThrow().paidReference()).isEqualTo("PP-123");
        assertThat(withdrawals.events(w.id())).filteredOn(e -> e.action().equals("PAID")).hasSize(1);
    }

    @Test
    void paidReferenceIsUniqueAcrossWithdrawals() {
        TestFixtures.ProvisionedTenant other = provision("wdr");
        credit(t.tenantId(), 10_000);
        credit(other.tenantId(), 10_000);
        Withdrawal a = request(t, 5_000);
        Withdrawal b = request(other, 5_000);
        service.approve(a.id(), rootId);
        service.approve(b.id(), rootId);
        service.markPaid(a.id(), rootId, "PP-SAME");
        assertThatThrownBy(() -> service.markPaid(b.id(), rootId, "PP-SAME")).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT);
            assertThat(e.messageKey()).isEqualTo("error.withdrawal.reference-taken");
        });
        assertThat(withdrawals.byId(b.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.APPROVED);
    }

    @Test
    void concurrentPaidCallsRecordOnePaidEvent() throws Exception {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        service.approve(w.id(), rootId);
        List<WithdrawalService.Result> results = race(4, () -> service.markPaid(w.id(), rootId, "PP-RACE"));
        assertThat(results).filteredOn(WithdrawalService.Result::changed).hasSize(1);
        assertThat(withdrawals.events(w.id())).filteredOn(e -> e.action().equals("PAID")).hasSize(1);
    }

    @Test
    void rejectFromRequestedOrApprovedReturnsTheMoneyOnce() {
        credit(t.tenantId(), 10_000);
        Withdrawal a = request(4_000);
        WithdrawalService.Result r = service.reject(a.id(), rootId, "  Correo de PayPal incorrecto  ");
        assertThat(r.withdrawal().rejectReason()).isEqualTo("Correo de PayPal incorrecto");
        assertThat(service.reject(a.id(), rootId, "otra vez").changed()).isFalse();
        assertThat(ledgerCount(a.id(), "ADJUSTMENT")).isEqualTo(1);
        Withdrawal b = request(10_000);
        service.approve(b.id(), rootId);
        service.reject(b.id(), rootId, "La transferencia rebotó");   // «fallo de pago» desde APPROVED
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
        Withdrawal c = request(10_000);
        assertCode(() -> service.reject(c.id(), rootId, " "), ErrorCode.VALIDATION);
    }

    @Test
    void concurrentRejectsReturnTheMoneyOnce() throws Exception {
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        List<WithdrawalService.Result> results = race(4, () -> service.reject(w.id(), rootId, "duplicado"));
        assertThat(results).filteredOn(WithdrawalService.Result::changed).hasSize(1);
        assertThat(ledgerCount(w.id(), "ADJUSTMENT")).isEqualTo(1);
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
    }

    @Test
    void invalidTransitionsAreConflicts() {
        credit(t.tenantId(), 20_000);
        Withdrawal w = request(5_000);
        assertCode(() -> service.markPaid(w.id(), rootId, "PP-1"), ErrorCode.WITHDRAWAL_STATE);                  // REQUESTED → PAID (R16)
        service.approve(w.id(), rootId);
        assertCode(() -> service.cancel(t.tenantId(), t.adminUserId(), w.id()), ErrorCode.WITHDRAWAL_STATE);      // la institución no cancela una aprobada
        service.markPaid(w.id(), rootId, "PP-1");
        assertCode(() -> service.reject(w.id(), rootId, "tarde"), ErrorCode.WITHDRAWAL_STATE);
        assertCode(() -> service.approve(w.id(), rootId), ErrorCode.WITHDRAWAL_STATE);
        Withdrawal c = request(5_000);
        service.cancel(t.tenantId(), t.adminUserId(), c.id());
        assertCode(() -> service.approve(c.id(), rootId), ErrorCode.WITHDRAWAL_STATE);
        assertCode(() -> service.approve(UUID.randomUUID(), rootId), ErrorCode.NOT_FOUND);
    }

    @Test
    void commissionChangeAfterRequestDoesNotTouchIt() {
        setCommission(10);
        credit(t.tenantId(), 20_000);
        Withdrawal a = request(10_000);
        setCommission(25);
        service.approve(a.id(), rootId);
        Withdrawal paid = service.markPaid(a.id(), rootId, "PP-C1").withdrawal();
        assertThat(paid.commissionPct()).isEqualByComparingTo("10");
        assertThat(paid.commissionCents()).isEqualTo(1_000);
        assertThat(paid.netCents()).isEqualTo(9_000);
        assertThat(service.summary(t.tenantId()).commissionPct()).isEqualTo(25);
        Withdrawal b = request(10_000);   // ya al 25 %
        assertThat(b.commissionCents()).isEqualTo(2_500);
        setCommission(5);
        service.reject(b.id(), rootId, "prueba");
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);   // se devuelve exactamente el bruto, no un recálculo
    }

    @Test
    void negativeBalanceAfterARefundBlocksTheNextRequest() {
        setMin(100);
        credit(t.tenantId(), 10_000);
        Withdrawal w = request(10_000);
        service.approve(w.id(), rootId);
        service.markPaid(w.id(), rootId, "PP-N1");
        credit(t.tenantId(), -3_000);   // reembolso posterior al retiro (en B, un REFUND ligado a su pago)
        assertThat(service.summary(t.tenantId()).availableCents()).isEqualTo(-3_000);
        assertThatThrownBy(() -> request(2_000)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.WITHDRAWAL_INSUFFICIENT);
            assertThat(e.properties()).containsEntry("availableCents", -3_000L);
        });
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=WithdrawalTransitionsTest`
Expected: FAIL de compilación (`approve`, `reject`, `markPaid` no existen).

- [ ] **Step 3: Implementar**

En `WithdrawalService`, añadir `import java.util.function.Function;` y, antes de `destination(...)`:

```java
    /** REQUESTED → APPROVED. Aprobar no mueve saldo (R5). */
    public Result approve(UUID withdrawalId, UUID actor) {
        return locked(withdrawalId, w -> {
            if (w.status() == WithdrawalStatus.APPROVED) return new Result(w, false);
            if (w.status() != WithdrawalStatus.REQUESTED || !store.approve(w.id(), actor)) throw state();
            store.event(w.id(), w.tenantId(), "APPROVED", PLATFORM_USER, actor, null);
            return reread(w.id());
        });
    }

    /** REQUESTED o APPROVED → REJECTED con motivo; devuelve el bruto congelado con un ADJUSTMENT (una sola vez). */
    public Result reject(UUID withdrawalId, UUID actor, String reason) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty() || why.length() > 500) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "reason");
        return locked(withdrawalId, w -> {
            if (w.status() == WithdrawalStatus.REJECTED) return new Result(w, false);
            if (!w.status().open() || !store.reject(w.id(), actor, why)) throw state();
            ledger.release(w, "rechazado");
            store.event(w.id(), w.tenantId(), "REJECTED", PLATFORM_USER, actor, why);
            return reread(w.id());
        });
    }

    /**
     * APPROVED → PAID con la referencia del pago externo. Repetir con la misma referencia es un no-op; con otra, 409. Una referencia
     * ya usada por otro retiro es 409 (el único global la respalda entre instituciones).
     */
    public Result markPaid(UUID withdrawalId, UUID actor, String reference) {
        String ref = reference == null ? "" : reference.strip();
        if (ref.isEmpty() || ref.length() > 120) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "reference");
        return locked(withdrawalId, w -> {
            if (w.status() == WithdrawalStatus.PAID) {
                if (ref.equals(w.paidReference())) return new Result(w, false);
                throw state();
            }
            if (w.status() != WithdrawalStatus.APPROVED) throw state();
            if (store.referenceTaken(ref)) throw new DomainException(ErrorCode.CONFLICT).withMessageKey("error.withdrawal.reference-taken");
            if (!store.markPaid(w.id(), actor, ref)) throw state();
            store.event(w.id(), w.tenantId(), "PAID", PLATFORM_USER, actor, ref);
            return reread(w.id());
        });
    }

    /** Lee la institución fuera, abre la transacción, bloquea y relee la fila ya bajo el bloqueo antes de decidir. */
    private Result locked(UUID withdrawalId, Function<Withdrawal, Result> body) {
        UUID tenantId = store.byId(withdrawalId).map(Withdrawal::tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return tx.execute(s -> {
            store.lockTenant(tenantId);
            return body.apply(store.byId(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
        });
    }

    private Result reread(UUID withdrawalId) { return new Result(store.byId(withdrawalId).orElseThrow(), true); }
```

- [ ] **Step 4: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='WithdrawalTransitionsTest,WithdrawalRequestTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/withdrawal backend/src/test/java/cloud/aulasvirtuales/lms/withdrawal
git commit -m "feat(withdrawal): aprobar, rechazar con devolución única y marcar pagado con referencia única, idempotentes bajo el bloqueo

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Avisos a la institución y correo al contacto de la plataforma

**Files:**
- Create: `B/withdrawal/internal/WithdrawalNotificationTypes.java`, `B/withdrawal/internal/WithdrawalNotifier.java`
- Modify: `B/withdrawal/internal/WithdrawalService.java` (inyecta el notificador y avisa tras el commit)
- Modify: `backend/src/main/resources/messages.properties`, `messages_en.properties` (`notification.withdrawal.*`, `mail.withdrawal-requested.*`)
- Test: `T/withdrawal/internal/WithdrawalNotificationsTest.java`

**Interfaces:**
- Consumes: `Notifications.publish(NotificationRequest)`, `NotificationRequest(String type, Collection<UUID> recipients, UUID actorId, UUID courseId, List<String> params, String link)`, `NotificationRequest.clampParam(String)`, `NotificationTypes`/`NotificationType(code, NotificationMode.ALL, true)`, `Permissions.usersWithRole("admin")`, `TenantContext.runAs(UUID, Runnable)`, `TenantLookup.byId(UUID) → Optional<TenantInfo>` (`slug()`), `EmailSender.send(EmailMessage)`, `EmailLayout`, `Messages.get(Locale, String, Object...)`, `WithdrawalSettings.current().contactEmail()`.
- Produces: tipos `withdrawal.requested|approved|paid|rejected` (campana y correo, obligatorios); parámetros `{0}` bruto, `{1}` neto, `{2}` fecha `yyyy-MM-dd`, `{3}` referencia o motivo; enlace `/admin/withdrawals`. `WithdrawalNotifier.requested|approved|paid|rejected(Withdrawal)`.

- [ ] **Step 1: Prueba**

`T/withdrawal/internal/WithdrawalNotificationsTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WithdrawalNotificationsTest extends WithdrawalTestSupport {

    @Autowired WithdrawalService service;
    @Autowired RecordingEmailSender mails;
    @Autowired Messages messages;

    @BeforeEach
    void clearMails() { mails.clear(); }

    @AfterEach
    void restoreMails() { mails.clear(); }

    private long notices(String type, String extraWhere) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + type + "'" + extraWhere);
    }

    private Withdrawal requestPaypal(long cents) {
        return service.request(t.tenantId(), t.adminUserId(), cents, WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test"));
    }

    @Test
    void eachStepNotifiesTheInstitutionOnceAndRepeatsDoNot() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = requestPaypal(10_000);
        assertThat(notices("withdrawal.requested", " AND params->>0 = 'USD 100.00' AND params->>1 = 'USD 90.00'")).isEqualTo(1);
        service.approve(w.id(), rootId);
        service.approve(w.id(), rootId);
        assertThat(notices("withdrawal.approved", "")).isEqualTo(1);
        service.markPaid(w.id(), rootId, "PP-123");
        service.markPaid(w.id(), rootId, "PP-123");
        assertThat(notices("withdrawal.paid", " AND params->>3 = 'PP-123' AND link = '/admin/withdrawals'")).isEqualTo(1);
    }

    @Test
    void rejectionCarriesTheReasonAndCancellationDoesNotNotify() {
        credit(t.tenantId(), 10_000);
        Withdrawal a = requestPaypal(4_000);
        service.reject(a.id(), rootId, "Correo de PayPal incorrecto");
        assertThat(notices("withdrawal.rejected", " AND params->>3 = 'Correo de PayPal incorrecto'")).isEqualTo(1);
        Withdrawal b = requestPaypal(4_000);
        service.cancel(t.tenantId(), t.adminUserId(), b.id());
        assertThat(notices("withdrawal.rejected", "")).isEqualTo(1);
        assertThat(notices("withdrawal.approved", "")).isZero();
    }

    @Test
    void newRequestEmailsThePlatformContactWithoutTheDestination() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_CONTACT_EMAIL, "cobros@plataforma.test"));
        credit(t.tenantId(), 10_000);
        service.request(t.tenantId(), t.adminUserId(), 10_000, WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        EmailMessage m = mails.sent().stream().filter(x -> x.to().equals("cobros@plataforma.test")).findFirst().orElseThrow();
        assertThat(m.subject()).contains(t.slug()).contains("USD 100.00");
        assertThat(m.body() + m.html()).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT).doesNotContain("Instituto Andino");
    }

    @Test
    void noticesAndMailNeverCarryTheDestination() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 10_000, WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        service.approve(w.id(), rootId);
        service.markPaid(w.id(), rootId, "TRF-0001");
        assertThat(notices("withdrawal.requested", "") + notices("withdrawal.approved", "") + notices("withdrawal.paid", "")).isEqualTo(3);
        assertThat(superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND (params::text LIKE '%" + ACCOUNT
                + "%' OR params::text LIKE '%" + DOCUMENT + "%')")).isZero();
        assertThat(mails.sent()).allSatisfy(m -> assertThat(m.body()).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT));
    }

    @Test
    void aFailingMailNeverUndoesTheTransition() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_CONTACT_EMAIL, "cobros@plataforma.test"));
        mails.failing(true);
        credit(t.tenantId(), 10_000);
        Withdrawal w = requestPaypal(10_000);
        assertThat(withdrawals.byId(w.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(service.approve(w.id(), rootId).changed()).isTrue();
    }

    @Test
    void everyTypeHasItsTextsInBothLanguages() {
        for (String type : List.of("requested", "approved", "paid", "rejected")) {
            for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.ENGLISH)) {
                for (String part : List.of("title", "body", "email.subject", "email.body", "pref.label", "pref.description")) {
                    String key = "notification.withdrawal." + type + "." + part;
                    assertThat(messages.get(locale, key, "USD 1.00", "USD 0.90", "2026-10-14", "X")).as(key + " " + locale).isNotEqualTo(key);
                }
            }
        }
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=WithdrawalNotificationsTest`
Expected: FAIL (sin avisos: `notices(...)` = 0 y faltan las claves de texto).

- [ ] **Step 3: Tipos y notificador**

`B/withdrawal/internal/WithdrawalNotificationTypes.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** Avisos de retiros a la institución: campana y correo, obligatorios (spec C §7). */
@Component
class WithdrawalNotificationTypes implements NotificationTypes {

    static final String REQUESTED = "withdrawal.requested";
    static final String APPROVED = "withdrawal.approved";
    static final String PAID = "withdrawal.paid";
    static final String REJECTED = "withdrawal.rejected";

    @Override
    public List<NotificationType> types() {
        return Stream.of(REQUESTED, APPROVED, PAID, REJECTED).map(code -> new NotificationType(code, NotificationMode.ALL, true)).toList();
    }
}
```

`B/withdrawal/internal/WithdrawalNotifier.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailLayout;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Avisa a quien pidió el retiro y a los administradores (rol {@code admin}) y, en solicitudes nuevas, escribe al contacto de cobros
 * de la plataforma ({@code billing.contact_email}). Se llama siempre después del commit; un fallo se registra (solo la clase) y se
 * descarta. Nunca lleva el destino: solo importes, fecha, referencia o motivo.
 */
@Component
public class WithdrawalNotifier {

    private static final Logger log = LoggerFactory.getLogger(WithdrawalNotifier.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final String LINK = "/admin/withdrawals";
    private static final Locale PLATFORM_LOCALE = Locale.forLanguageTag("es");

    private final Notifications notifications;
    private final Permissions permissions;
    private final TenantLookup tenants;
    private final EmailSender email;
    private final Messages messages;
    private final WithdrawalSettings settings;

    WithdrawalNotifier(Notifications notifications, Permissions permissions, TenantLookup tenants, EmailSender email, Messages messages,
                       WithdrawalSettings settings) {
        this.notifications = notifications;
        this.permissions = permissions;
        this.tenants = tenants;
        this.email = email;
        this.messages = messages;
        this.settings = settings;
    }

    public void requested(Withdrawal w) {
        notifyTenant(w, WithdrawalNotificationTypes.REQUESTED, "");
        notifyPlatform(w);
    }

    public void approved(Withdrawal w) { notifyTenant(w, WithdrawalNotificationTypes.APPROVED, ""); }

    public void paid(Withdrawal w) { notifyTenant(w, WithdrawalNotificationTypes.PAID, w.paidReference()); }

    public void rejected(Withdrawal w) { notifyTenant(w, WithdrawalNotificationTypes.REJECTED, w.rejectReason()); }

    private void notifyTenant(Withdrawal w, String type, String extra) {
        try {
            TenantContext.runAs(w.tenantId(), () -> {
                LinkedHashSet<UUID> to = new LinkedHashSet<>();
                to.add(w.requestedBy());
                to.addAll(permissions.usersWithRole("admin"));
                notifications.publish(new NotificationRequest(type, to, null, null,
                        List.of(Money.usd(w.grossCents()), Money.usd(w.netCents()), DAY.format(Instant.now()), NotificationRequest.clampParam(extra)), LINK));
            });
        } catch (RuntimeException e) {
            log.warn("Aviso de retiro {} no enviado para la institución {} ({})", type, w.tenantId(), e.getClass().getSimpleName());
        }
    }

    private void notifyPlatform(Withdrawal w) {
        try {
            String to = settings.current().contactEmail();
            if (to == null) return;
            String slug = tenants.byId(w.tenantId()).map(TenantInfo::slug).orElse(w.tenantId().toString());
            String gross = Money.usd(w.grossCents());
            email.send(EmailLayout.of("Aulas Virtuales").lang("es")
                    .preheader(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.preheader", slug))
                    .heading(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.heading"))
                    .text(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.body", slug, gross, Money.usd(w.netCents()), WithdrawalService.PROCESSING_HOURS))
                    .detail(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.method"), w.method().name())
                    .footer(messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.footer"))
                    .build(to, messages.get(PLATFORM_LOCALE, "mail.withdrawal-requested.subject", slug, gross)));
        } catch (RuntimeException e) {
            log.warn("Correo de solicitud de retiro no enviado al contacto de la plataforma ({})", e.getClass().getSimpleName());
        }
    }
}
```

- [ ] **Step 4: Avisar tras el commit en el servicio**

En `WithdrawalService`: campo `private final WithdrawalNotifier notifier;`, parámetro nuevo `WithdrawalNotifier notifier` en el constructor (después de `SecretBox box`) con su asignación. Luego:

- En `request(...)`: sustituir `return tx.execute(s -> { … });` por `Withdrawal created = tx.execute(s -> { … });`, y después `notifier.requested(created);` y `return created;`.
- En `approve`, `reject` y `markPaid`: sustituir `return locked(withdrawalId, w -> { … });` por `Result r = locked(withdrawalId, w -> { … });` seguido de, respectivamente, `if (r.changed()) notifier.approved(r.withdrawal());`, `if (r.changed()) notifier.rejected(r.withdrawal());`, `if (r.changed()) notifier.paid(r.withdrawal());` y `return r;`.
- `cancel` no avisa (la acción es de la propia institución; spec §7 no lo pide).

`TransactionTemplate.execute` ya ha hecho commit cuando devuelve, así que el aviso nunca sale de una transacción revertida.

- [ ] **Step 5: Textos**

`messages.properties` (junto a los `notification.billing.*` y los `mail.*`):

```properties
notification.withdrawal.requested.title=Solicitud de retiro recibida: {0}
notification.withdrawal.requested.body=Recibimos su solicitud de retiro de {0}. Recibirá {1} tras la comisión. Se procesa en hasta 24 horas.
notification.withdrawal.requested.email.subject=Solicitud de retiro recibida: {0}
notification.withdrawal.requested.email.body=Recibimos su solicitud de retiro de {0} el {2}. Recibirá {1} tras la comisión de la plataforma.\n\nEl pago no es instantáneo: se procesa en hasta 24 horas.
notification.withdrawal.requested.pref.label=Retiro solicitado
notification.withdrawal.requested.pref.description=Confirmación de cada solicitud de retiro.
notification.withdrawal.approved.title=Retiro aprobado: {1}
notification.withdrawal.approved.body=Su retiro de {0} fue aprobado. Recibirá {1} en las próximas horas.
notification.withdrawal.approved.email.subject=Retiro aprobado: {1}
notification.withdrawal.approved.email.body=Su retiro de {0} fue aprobado el {2}. Le enviaremos {1} en las próximas horas y le avisaremos cuando esté pagado.
notification.withdrawal.approved.pref.label=Retiro aprobado
notification.withdrawal.approved.pref.description=Cuando la plataforma aprueba un retiro.
notification.withdrawal.paid.title=Retiro pagado: {1}
notification.withdrawal.paid.body=Enviamos {1} el {2}. Referencia del pago: {3}.
notification.withdrawal.paid.email.subject=Retiro pagado: {1}
notification.withdrawal.paid.email.body=Enviamos {1} por su retiro de {0} el {2}.\n\nReferencia del pago: {3}. Según el banco o PayPal, puede tardar un poco más en verse reflejado.
notification.withdrawal.paid.pref.label=Retiro pagado
notification.withdrawal.paid.pref.description=Cuando la plataforma envía el dinero.
notification.withdrawal.rejected.title=Retiro rechazado
notification.withdrawal.rejected.body=Su solicitud de retiro de {0} fue rechazada: {3}. El importe volvió a su saldo disponible.
notification.withdrawal.rejected.email.subject=Retiro rechazado: {0}
notification.withdrawal.rejected.email.body=Su solicitud de retiro de {0} fue rechazada el {2}.\n\nMotivo: {3}\n\nEl importe volvió a su saldo disponible; puede solicitarlo de nuevo con los datos corregidos.
notification.withdrawal.rejected.pref.label=Retiro rechazado
notification.withdrawal.rejected.pref.description=Cuando la plataforma rechaza un retiro.
mail.withdrawal-requested.subject=Nueva solicitud de retiro: {0} ({1})
mail.withdrawal-requested.preheader=La institución {0} solicitó un retiro.
mail.withdrawal-requested.heading=Nueva solicitud de retiro
mail.withdrawal-requested.body=La institución {0} solicitó retirar {1} (neto a pagar: {2}).\n\nRevísela en el portal, en Cobros › Retiros. El compromiso con la institución es procesarla en hasta {3} horas.
mail.withdrawal-requested.method=Método
mail.withdrawal-requested.footer=Recibe este correo porque es el contacto de cobros de la plataforma (ajuste «Contacto de cobros» en Cobros › Planes).
```

`messages_en.properties`:

```properties
notification.withdrawal.requested.title=Withdrawal request received: {0}
notification.withdrawal.requested.body=We received your request to withdraw {0}. You will receive {1} after the fee. It is processed within 24 hours.
notification.withdrawal.requested.email.subject=Withdrawal request received: {0}
notification.withdrawal.requested.email.body=We received your request to withdraw {0} on {2}. You will receive {1} after the platform fee.\n\nPayouts are not instant: they are processed within 24 hours.
notification.withdrawal.requested.pref.label=Withdrawal requested
notification.withdrawal.requested.pref.description=Confirmation of each withdrawal request.
notification.withdrawal.approved.title=Withdrawal approved: {1}
notification.withdrawal.approved.body=Your withdrawal of {0} was approved. You will receive {1} in the next few hours.
notification.withdrawal.approved.email.subject=Withdrawal approved: {1}
notification.withdrawal.approved.email.body=Your withdrawal of {0} was approved on {2}. We will send you {1} in the next few hours and let you know when it is paid.
notification.withdrawal.approved.pref.label=Withdrawal approved
notification.withdrawal.approved.pref.description=When the platform approves a withdrawal.
notification.withdrawal.paid.title=Withdrawal paid: {1}
notification.withdrawal.paid.body=We sent {1} on {2}. Payment reference: {3}.
notification.withdrawal.paid.email.subject=Withdrawal paid: {1}
notification.withdrawal.paid.email.body=We sent {1} for your withdrawal of {0} on {2}.\n\nPayment reference: {3}. Depending on the bank or PayPal, it may take a little longer to show up.
notification.withdrawal.paid.pref.label=Withdrawal paid
notification.withdrawal.paid.pref.description=When the platform sends the money.
notification.withdrawal.rejected.title=Withdrawal rejected
notification.withdrawal.rejected.body=Your withdrawal request of {0} was rejected: {3}. The amount is back in your available balance.
notification.withdrawal.rejected.email.subject=Withdrawal rejected: {0}
notification.withdrawal.rejected.email.body=Your withdrawal request of {0} was rejected on {2}.\n\nReason: {3}\n\nThe amount is back in your available balance; you can request it again with the corrected details.
notification.withdrawal.rejected.pref.label=Withdrawal rejected
notification.withdrawal.rejected.pref.description=When the platform rejects a withdrawal.
mail.withdrawal-requested.subject=New withdrawal request: {0} ({1})
mail.withdrawal-requested.preheader=The institution {0} requested a withdrawal.
mail.withdrawal-requested.heading=New withdrawal request
mail.withdrawal-requested.body=The institution {0} requested to withdraw {1} (net to pay: {2}).\n\nReview it in the portal, under Billing › Withdrawals. The commitment to the institution is to process it within {3} hours.
mail.withdrawal-requested.method=Method
mail.withdrawal-requested.footer=You receive this email because you are the platform billing contact («Billing contact» setting in Billing › Plans).
```

> Sin apóstrofos en los textos: `MessageFormat` los trata como escape.

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='WithdrawalNotificationsTest,WithdrawalTransitionsTest,WithdrawalRequestTest,ModularityTest'`
Expected: PASS. (Si existe una prueba global de que todo tipo registrado tiene sus textos —`NotificationTypeRegistry`—, también debe pasar.)

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/withdrawal backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/test/java/cloud/aulasvirtuales/lms/withdrawal
git commit -m "feat(withdrawal): avisos de solicitud, aprobación, pago y rechazo tras el commit y correo al contacto de cobros

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 6: API de la institución `/api/tenant/withdrawals`

**Files:**
- Create: `B/withdrawal/internal/web/WithdrawalDtos.java`, `B/withdrawal/internal/web/TenantWithdrawalController.java`
- Modify: `B/auth/internal/security/RateLimitFilter.java` (entrada nueva en `Map.ofEntries`)
- Test: `T/withdrawal/internal/web/TenantWithdrawalControllerTest.java`

**Interfaces:**
- Consumes: `WithdrawalService.summary|request|history|cancel` (Tareas 3–5); `TenantContext.require()`; `AuthenticatedPrincipal.current().userId()`.
- Produces:
  - `WithdrawalDtos.WithdrawalView(UUID id, WithdrawalStatus status, long grossCents, BigDecimal commissionPct, long commissionCents, long netCents, WithdrawalMethod method, String destinationHint, Instant requestedAt, Instant decidedAt, Instant paidAt, String paidReference, String rejectReason)`; `SummaryView(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, WithdrawalView open)`; `WithdrawalRequest(@NotNull @Min(1) @Max(100_000_000) Long amountCents, @NotNull WithdrawalMethod method, @NotNull @Valid Destinations.Input destination)`; `static WithdrawalView view(Withdrawal)`.
  - HTTP (`withdrawal:manage`): `GET /api/tenant/withdrawals/summary`; `POST /api/tenant/withdrawals` (201); `GET /api/tenant/withdrawals?page&size` (tamaño 1–100, por defecto 20); `POST /api/tenant/withdrawals/{id}/cancel`.

- [ ] **Step 1: Prueba**

`T/withdrawal/internal/web/TenantWithdrawalControllerTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalTestSupport;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@ExtendWith(OutputCaptureExtension.class)
class TenantWithdrawalControllerTest extends WithdrawalTestSupport {

    @Test
    void summaryShowsBalanceMinimumCommissionAndTheProcessingNotice() {
        credit(t.tenantId(), 10_000);
        credit(t.tenantId(), 2_000, Instant.now().plusSeconds(86_400));
        MvcTestResult r = api.get(admin, "/api/tenant/withdrawals/summary");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(r, "$.availableCents")).isEqualTo(10_000);
        assertThat(TenantApi.<Integer>json(r, "$.pendingCents")).isEqualTo(2_000);
        assertThat(TenantApi.<Integer>json(r, "$.minCents")).isEqualTo(2_000);
        assertThat(TenantApi.<Integer>json(r, "$.commissionPct")).isEqualTo(10);
        assertThat(TenantApi.<Integer>json(r, "$.processingHours")).isEqualTo(24);
        assertThat(TenantApi.body(r)).contains("\"open\":null");
    }

    @Test
    void tenantApiOnlyEverShowsTheHintAndNothingIsLogged(CapturedOutput output) {
        credit(t.tenantId(), 10_000);
        MvcTestResult created = requestWithdrawal(10_000, "BANK", BANK_DEST);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<Integer>json(created, "$.netCents")).isEqualTo(9_000);
        assertThat(TenantApi.<String>json(created, "$.destinationHint")).endsWith(" 5566");
        for (MvcTestResult r : List.of(created, api.get(admin, "/api/tenant/withdrawals"), api.get(admin, "/api/tenant/withdrawals/summary"))) {
            assertThat(TenantApi.body(r)).doesNotContain(ACCOUNT).doesNotContain("2201 3344").doesNotContain(DOCUMENT)
                    .doesNotContain("Instituto Andino").doesNotContain("destinationEnc");
        }
        // una petición inválida con los mismos datos tampoco los deja en los logs
        assertThat(requestWithdrawal(10_000, "BANK", BANK_DEST.replace("SAVINGS", "CREDIT")).getResponse().getStatus()).isEqualTo(422);
        assertThat(output.getAll()).doesNotContain(ACCOUNT).doesNotContain("2201 3344 5566").doesNotContain(DOCUMENT);
    }

    @Test
    void invalidBodiesAreUnprocessableAndWriteNothing() {
        credit(t.tenantId(), 10_000);
        assertThat(requestWithdrawal(0, "PAYPAL", PAYPAL_DEST).getResponse().getStatus()).isEqualTo(422);
        assertThat(requestWithdrawal(5_000, "PAYPAL", "{\"paypalEmail\":\"no-es-correo\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(requestWithdrawal(5_000, "BANK", "{\"holderName\":\"Ana Pérez\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(api.post(admin, "/api/tenant/withdrawals", "{\"amountCents\":5000,\"method\":\"PAYPAL\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).isEmpty();
    }

    @Test
    void domainErrorsCarryTheAmounts() {
        credit(t.tenantId(), 5_000);
        MvcTestResult low = requestWithdrawal(1_000, "PAYPAL", PAYPAL_DEST);
        assertThat(low.getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.body(low)).contains("WITHDRAWAL_BELOW_MIN").contains("\"minCents\":2000");
        MvcTestResult high = requestWithdrawal(6_000, "PAYPAL", PAYPAL_DEST);
        assertThat(high.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(high)).contains("WITHDRAWAL_INSUFFICIENT").contains("\"availableCents\":5000");
        assertThat(requestWithdrawal(5_000, "PAYPAL", PAYPAL_DEST).getResponse().getStatus()).isEqualTo(201);
        MvcTestResult again = requestWithdrawal(2_000, "PAYPAL", PAYPAL_DEST);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(again)).contains("WITHDRAWAL_OPEN");
    }

    @Test
    void cancelThroughTheApiIsIdempotentAndScopedToTheTenant() {
        credit(t.tenantId(), 10_000);
        String id = TenantApi.json(requestWithdrawal(10_000, "PAYPAL", PAYPAL_DEST), "$.id");
        MvcTestResult c = api.post(admin, "/api/tenant/withdrawals/" + id + "/cancel", "{}");
        assertThat(c.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(c, "$.status")).isEqualTo("CANCELLED");
        assertThat(api.post(admin, "/api/tenant/withdrawals/" + id + "/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        TestFixtures.ProvisionedTenant other = provision("wdc");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/withdrawals/" + id + "/cancel", "{}").getResponse().getStatus()).isEqualTo(404);
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/withdrawals/summary"), "$.availableCents")).isEqualTo(10_000);
        assertThat(TenantApi.<List<String>>json(api.get(admin, "/api/tenant/withdrawals"), "$[*].status")).containsExactly("CANCELLED");
    }

    @Test
    void requiresWithdrawalManage() {
        api.createUser(admin, "plain1");
        String plain = api.login("plain1@" + t.host().split("\\.")[0] + ".test", "ClaveUser123");
        assertThat(api.get(plain, "/api/tenant/withdrawals/summary").getResponse().getStatus()).isEqualTo(403);
        // cuerpo válido: con uno inválido la validación de argumentos (422) iría antes que @PreAuthorize
        assertThat(api.post(plain, "/api/tenant/withdrawals", "{\"amountCents\":5000,\"method\":\"PAYPAL\",\"destination\":" + PAYPAL_DEST + "}")
                .getResponse().getStatus()).isEqualTo(403);
        assertThat(api.get(null, "/api/tenant/withdrawals/summary").getResponse().getStatus()).isEqualTo(401);
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=TenantWithdrawalControllerTest`
Expected: FAIL (404 en todas las rutas).

- [ ] **Step 3: DTOs y controlador**

`B/withdrawal/internal/web/WithdrawalDtos.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.withdrawal.internal.Destinations;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalMethod;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStatus;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class WithdrawalDtos {
    private WithdrawalDtos() { }

    // ---- institución (spec C §5): del destino solo la pista
    public record WithdrawalView(UUID id, WithdrawalStatus status, long grossCents, BigDecimal commissionPct, long commissionCents, long netCents,
                                 WithdrawalMethod method, String destinationHint, Instant requestedAt, Instant decidedAt, Instant paidAt,
                                 String paidReference, String rejectReason) { }

    public record SummaryView(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, WithdrawalView open) { }

    public record WithdrawalRequest(@NotNull @Min(1) @Max(100_000_000) Long amountCents, @NotNull WithdrawalMethod method,
                                    @NotNull @Valid Destinations.Input destination) { }

    public static WithdrawalView view(Withdrawal w) {
        if (w == null) return null;
        return new WithdrawalView(w.id(), w.status(), w.grossCents(), w.commissionPct(), w.commissionCents(), w.netCents(), w.method(),
                w.destinationHint(), w.requestedAt(), w.decidedAt(), w.paidAt(), w.paidReference(), w.rejectReason());
    }
}
```

`B/withdrawal/internal/web/TenantWithdrawalController.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalService;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.SummaryView;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.WithdrawalRequest;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.WithdrawalView;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** «Retiros» de la institución (spec C §5). La institución sale siempre del host ({@link TenantContext}), nunca del cuerpo. */
@RestController
@RequestMapping("/api/tenant/withdrawals")
@PreAuthorize("@perm.has('withdrawal:manage')")
public class TenantWithdrawalController {

    private final WithdrawalService service;

    public TenantWithdrawalController(WithdrawalService service) { this.service = service; }

    @GetMapping("/summary")
    public SummaryView summary() {
        WithdrawalService.Summary s = service.summary(TenantContext.require());
        return new SummaryView(s.availableCents(), s.pendingCents(), s.minCents(), s.commissionPct(), s.processingHours(), WithdrawalDtos.view(s.open()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WithdrawalView request(@Valid @RequestBody WithdrawalRequest body) {
        return WithdrawalDtos.view(service.request(TenantContext.require(), AuthenticatedPrincipal.current().userId(), body.amountCents(), body.method(),
                body.destination()));
    }

    @GetMapping
    public List<WithdrawalView> history(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.history(TenantContext.require(), Math.min(Math.max(0, page), 1_000_000), Math.min(Math.max(1, size), 100)).stream()
                .map(WithdrawalDtos::view).toList();
    }

    @PostMapping("/{id}/cancel")
    public WithdrawalView cancel(@PathVariable UUID id) {
        return WithdrawalDtos.view(service.cancel(TenantContext.require(), AuthenticatedPrincipal.current().userId(), id).withdrawal());
    }
}
```

`RateLimitFilter.java`: en `Map.ofEntries(...)`, tras la entrada del checkout:

```java
                // Solicitud de retiro: además del límite por institución y día (WithdrawalService), un tope por IP
                Map.entry("/api/tenant/withdrawals", 10),
```

(Solo cuenta `POST` sobre la ruta exacta: el `GET` del historial y `/{id}/cancel` no se limitan aquí.)

- [ ] **Step 4: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='TenantWithdrawalControllerTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/withdrawal backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java backend/src/test/java/cloud/aulasvirtuales/lms/withdrawal
git commit -m "feat(withdrawal): API de retiros de la institución con resumen, solicitud, historial y cancelación

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 7: API del portal `/api/platform/withdrawals` (cola, detalle auditado, acciones, contador)

**Files:**
- Modify: `B/withdrawal/internal/web/WithdrawalDtos.java` (DTOs del portal)
- Create: `B/withdrawal/internal/web/PlatformWithdrawalController.java`
- Test: `T/withdrawal/internal/web/PlatformWithdrawalControllerTest.java`

**Interfaces:**
- Consumes: `WithdrawalService.approve|reject|markPaid|destination|balanceOf`; `WithdrawalStore.page|byId|counts|events`; `TenantLookup.byId(UUID) → Optional<TenantInfo>` (`slug()`, `name()`); `PlatformSettings.recordAudit(UUID actor, String action, String key, String detail)`.
- Produces:
  - `PlatformWithdrawalRow(UUID id, WithdrawalStatus status, long grossCents, BigDecimal commissionPct, long commissionCents, long netCents, WithdrawalMethod method, String destinationHint, Instant requestedAt, Instant decidedAt, Instant paidAt, String paidReference, String rejectReason, UUID tenantId, String tenantSlug, String tenantName, long tenantAvailableCents)`; `EventView(String action, String actorKind, UUID actorId, Instant at, String detail)`; `PlatformWithdrawalDetail(PlatformWithdrawalRow withdrawal, Destination destination, long tenantPendingCents, List<EventView> events)`; `WithdrawalCounts(int requested, int approved)`; `RejectRequest(@NotBlank @Size(max = 500) String reason)`; `PaidRequest(@NotBlank @Size(max = 120) String reference)`.
  - HTTP (`PLATFORM_ADMIN`, solo `platform-app`): `GET /api/platform/withdrawals?status&tenantId&page&size`; `GET /api/platform/withdrawals/counts`; `GET /api/platform/withdrawals/{id}` (audita `withdrawal.destination.read`); `POST /{id}/approve`, `POST /{id}/reject {reason}`, `POST /{id}/paid {reference}` (devuelven la fila; auditan `withdrawal.approve|reject|paid` solo si cambian).

- [ ] **Step 1: Prueba**

`T/withdrawal/internal/web/PlatformWithdrawalControllerTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalTestSupport;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformWithdrawalControllerTest extends WithdrawalTestSupport {

    private String requestBank(long cents) {
        MvcTestResult r = requestWithdrawal(cents, "BANK", BANK_DEST);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        return TenantApi.json(r, "$.id");
    }

    /** Entradas de auditoría con esa acción que mencionan el retiro (la tabla es compartida por toda la suite). */
    private long audited(String action, String withdrawalId) {
        List<Map<String, Object>> entries = JsonPath.read(TenantApi.body(platformGet("/api/platform/audit?limit=200")), "$");
        return entries.stream().filter(e -> action.equals(e.get("action")) && String.valueOf(e.get("detail")).contains(withdrawalId)).count();
    }

    @Test
    void listFiltersAndMarksANegativeBalance() {
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        MvcTestResult all = platformGet("/api/platform/withdrawals?tenantId=" + t.tenantId());
        assertThat(all.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(all)).contains(id).contains("\"tenantSlug\":\"" + t.slug() + "\"").contains("\"tenantAvailableCents\":0")
                .doesNotContain(ACCOUNT).doesNotContain(DOCUMENT);
        assertThat(TenantApi.body(platformGet("/api/platform/withdrawals?status=PAID&tenantId=" + t.tenantId()))).doesNotContain(id);
        assertThat(platformGet("/api/platform/withdrawals?status=NOPE").getResponse().getStatus()).isEqualTo(422);
        platformPost("/api/platform/withdrawals/" + id + "/approve", "{}");
        platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"PP-L1\"}");
        credit(t.tenantId(), -3_000);   // reembolso posterior al pago (Review Focus 5)
        assertThat(TenantApi.body(platformGet("/api/platform/withdrawals?status=PAID&tenantId=" + t.tenantId()))).contains("\"tenantAvailableCents\":-3000");
    }

    @Test
    void detailDecryptsAndAuditsEveryReadWithoutTheData() {
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        MvcTestResult d = platformGet("/api/platform/withdrawals/" + id);
        assertThat(d.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(d, "$.destination.accountNumber")).isEqualTo(ACCOUNT);
        assertThat(TenantApi.<String>json(d, "$.destination.documentId")).isEqualTo(DOCUMENT);
        assertThat(TenantApi.<String>json(d, "$.events[0].action")).isEqualTo("REQUESTED");
        assertThat(TenantApi.<Integer>json(d, "$.tenantPendingCents")).isZero();
        platformGet("/api/platform/withdrawals/" + id);
        assertThat(audited("withdrawal.destination.read", id)).isEqualTo(2);
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=200"))).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT);
        assertThat(platformGet("/api/platform/withdrawals/" + UUID.randomUUID()).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void approveRejectAndPaidAreIdempotentAndAuditedOnceEach() {
        credit(t.tenantId(), 20_000);
        String id = requestBank(10_000);
        assertThat(TenantApi.<String>json(platformPost("/api/platform/withdrawals/" + id + "/approve", "{}"), "$.status")).isEqualTo("APPROVED");
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/approve", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\" \"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.<String>json(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"PP-77\"}"), "$.status")).isEqualTo("PAID");
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"PP-77\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"PP-78\"}").getResponse().getStatus()).isEqualTo(409);
        String second = requestBank(5_000);
        assertThat(platformPost("/api/platform/withdrawals/" + second + "/reject", "{\"reason\":\"\"}").getResponse().getStatus()).isEqualTo(422);
        MvcTestResult rej = platformPost("/api/platform/withdrawals/" + second + "/reject", "{\"reason\":\"La cuenta no coincide con el titular\"}");
        assertThat(TenantApi.<String>json(rej, "$.status")).isEqualTo("REJECTED");
        assertThat(audited("withdrawal.approve", id)).isEqualTo(1);
        assertThat(audited("withdrawal.paid", id)).isEqualTo(1);
        assertThat(audited("withdrawal.reject", second)).isEqualTo(1);
        assertThat(platformPost("/api/platform/withdrawals/" + UUID.randomUUID() + "/approve", "{}").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void countsFeedThePortalBadge() {
        int before = TenantApi.<Integer>json(platformGet("/api/platform/withdrawals/counts"), "$.requested");
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/withdrawals/counts"), "$.requested")).isEqualTo(before + 1);
        platformPost("/api/platform/withdrawals/" + id + "/approve", "{}");
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/withdrawals/counts"), "$.requested")).isEqualTo(before);
    }

    @Test
    void institutionTokensCannotUseThePortalApi() {
        int status = mvc.get().uri("/api/platform/withdrawals").header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + admin)
                .exchange().getResponse().getStatus();
        assertThat(status).isIn(401, 403);
    }
}
```

> `countsFeedThePortalBadge` cuenta filas globales: no corre en paralelo con otras clases (la suite es secuencial, como las de A).

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PlatformWithdrawalControllerTest`
Expected: FAIL (404).

- [ ] **Step 3: DTOs del portal**

En `WithdrawalDtos`, añadir los imports `cloud.aulasvirtuales.lms.tenancy.TenantInfo`, `cloud.aulasvirtuales.lms.withdrawal.internal.Destination`, `cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore`, `jakarta.validation.constraints.NotBlank`, `jakarta.validation.constraints.Size`, `java.util.List`, y:

```java
    // ---- portal (spec C §5)
    public record PlatformWithdrawalRow(UUID id, WithdrawalStatus status, long grossCents, BigDecimal commissionPct, long commissionCents, long netCents,
                                        WithdrawalMethod method, String destinationHint, Instant requestedAt, Instant decidedAt, Instant paidAt,
                                        String paidReference, String rejectReason, UUID tenantId, String tenantSlug, String tenantName,
                                        long tenantAvailableCents) { }

    public record EventView(String action, String actorKind, UUID actorId, Instant at, String detail) { }

    /** El único DTO con el destino en claro: solo lo devuelve GET /api/platform/withdrawals/{id}, que audita cada lectura. */
    public record PlatformWithdrawalDetail(PlatformWithdrawalRow withdrawal, Destination destination, long tenantPendingCents, List<EventView> events) { }

    public record WithdrawalCounts(int requested, int approved) { }

    public record RejectRequest(@NotBlank @Size(max = 500) String reason) { }

    public record PaidRequest(@NotBlank @Size(max = 120) String reference) { }

    public static PlatformWithdrawalRow row(Withdrawal w, TenantInfo tenant, long tenantAvailableCents) {
        return new PlatformWithdrawalRow(w.id(), w.status(), w.grossCents(), w.commissionPct(), w.commissionCents(), w.netCents(), w.method(),
                w.destinationHint(), w.requestedAt(), w.decidedAt(), w.paidAt(), w.paidReference(), w.rejectReason(), w.tenantId(),
                tenant == null ? null : tenant.slug(), tenant == null ? null : tenant.name(), tenantAvailableCents);
    }

    public static EventView event(WithdrawalStore.Event e) { return new EventView(e.action(), e.actorKind(), e.actorId(), e.at(), e.detail()); }
```

- [ ] **Step 4: Controlador**

`B/withdrawal/internal/web/PlatformWithdrawalController.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.withdrawal.internal.Destination;
import cloud.aulasvirtuales.lms.withdrawal.internal.TenantBalance;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalService;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStatus;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.PaidRequest;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.PlatformWithdrawalDetail;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.PlatformWithdrawalRow;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.RejectRequest;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.WithdrawalCounts;
import jakarta.validation.Valid;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Portal: cola de retiros, detalle con los datos para pagar y acciones (spec C §5). Cada lectura descifrada y cada transición que
 * cambia algo queda en {@code platform_audit}, nunca con el destino.
 */
@RestController
@RequestMapping("/api/platform/withdrawals")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformWithdrawalController {

    private final WithdrawalService service;
    private final WithdrawalStore store;
    private final TenantLookup tenants;
    private final PlatformSettings platformSettings;

    public PlatformWithdrawalController(WithdrawalService service, WithdrawalStore store, TenantLookup tenants, PlatformSettings platformSettings) {
        this.service = service;
        this.store = store;
        this.tenants = tenants;
        this.platformSettings = platformSettings;
    }

    @GetMapping
    public List<PlatformWithdrawalRow> list(@RequestParam(required = false) String status, @RequestParam(required = false) UUID tenantId,
                                            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        List<Withdrawal> ws = store.page(parseStatus(status), tenantId, Math.min(Math.max(0, page), 1_000_000), Math.min(Math.max(1, size), 200));
        Map<UUID, Optional<TenantInfo>> infos = new HashMap<>();
        Map<UUID, Long> available = new HashMap<>();   // un saldo por institución distinta, no por fila
        return ws.stream().map(w -> WithdrawalDtos.row(w, infos.computeIfAbsent(w.tenantId(), tenants::byId).orElse(null),
                available.computeIfAbsent(w.tenantId(), id -> service.balanceOf(id).availableCents()))).toList();
    }

    @GetMapping("/counts")
    public WithdrawalCounts counts() {
        WithdrawalStore.Counts c = store.counts();
        return new WithdrawalCounts(c.requested(), c.approved());
    }

    @GetMapping("/{id}")
    public PlatformWithdrawalDetail detail(@PathVariable UUID id) {
        Withdrawal w = store.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Destination destination = service.destination(id);
        platformSettings.recordAudit(actor(), "withdrawal.destination.read", null, "withdrawal=" + id + " tenant=" + w.tenantId());
        TenantBalance.Snapshot b = service.balanceOf(w.tenantId());
        return new PlatformWithdrawalDetail(WithdrawalDtos.row(w, tenants.byId(w.tenantId()).orElse(null), b.availableCents()), destination,
                b.pendingCents(), store.events(id).stream().map(WithdrawalDtos::event).toList());
    }

    @PostMapping("/{id}/approve")
    public PlatformWithdrawalRow approve(@PathVariable UUID id) {
        WithdrawalService.Result r = service.approve(id, actor());
        if (r.changed()) audit("withdrawal.approve", r.withdrawal(), "");
        return row(r.withdrawal());
    }

    @PostMapping("/{id}/reject")
    public PlatformWithdrawalRow reject(@PathVariable UUID id, @Valid @RequestBody RejectRequest body) {
        WithdrawalService.Result r = service.reject(id, actor(), body.reason());
        if (r.changed()) audit("withdrawal.reject", r.withdrawal(), "");
        return row(r.withdrawal());
    }

    @PostMapping("/{id}/paid")
    public PlatformWithdrawalRow paid(@PathVariable UUID id, @Valid @RequestBody PaidRequest body) {
        WithdrawalService.Result r = service.markPaid(id, actor(), body.reference());
        if (r.changed()) audit("withdrawal.paid", r.withdrawal(), " reference=" + r.withdrawal().paidReference());
        return row(r.withdrawal());
    }

    private void audit(String action, Withdrawal w, String extra) {
        platformSettings.recordAudit(actor(), action, null, "withdrawal=" + w.id() + " tenant=" + w.tenantId() + " grossCents=" + w.grossCents() + extra);
    }

    private PlatformWithdrawalRow row(Withdrawal w) {
        return WithdrawalDtos.row(w, tenants.byId(w.tenantId()).orElse(null), service.balanceOf(w.tenantId()).availableCents());
    }

    private static WithdrawalStatus parseStatus(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return WithdrawalStatus.valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "status");
        }
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
```

- [ ] **Step 5: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformWithdrawalControllerTest,TenantWithdrawalControllerTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/withdrawal backend/src/test/java/cloud/aulasvirtuales/lms/withdrawal
git commit -m "feat(withdrawal): API del portal con cola, detalle descifrado y auditado, aprobar, rechazar, marcar pagado y contador

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 8: Portal: historial unificado de pagos `/api/platform/payments` y libro mayor `/api/platform/ledger/{tenantId}`

**Files:**
- Create: `B/withdrawal/internal/PlatformPaymentsQueries.java`, `B/withdrawal/internal/web/PlatformPaymentsController.java`
- Modify: `B/withdrawal/internal/web/WithdrawalDtos.java` (`PaymentsPage`, `TenantLedgerView`)
- Test: `T/withdrawal/internal/web/PlatformPaymentsControllerTest.java`

**Interfaces:**
- Consumes: tablas `billing_payment` (A; `kind` `PLATFORM_PLAN|MEMBERSHIP` tras V28), `ledger_entry` (B), `withdrawal`, `tenant`; `WithdrawalService.balanceOf`; `TenantLookup.byId`; en la prueba `PaymentStore.insertIfAbsent(PaymentStore.Payment)` y `PaymentStore.markRefunded(UUID)` (A).
- Produces:
  - `PlatformPaymentsQueries.PaymentRow(String type, UUID id, UUID tenantId, String tenantSlug, Instant at, long amountCents, Long commissionCents, String reference, String status)` (`type` ∈ `PLATFORM_PLAN|MEMBERSHIP|REFUND|WITHDRAWAL`; importe con signo de caja: cobros +, reembolsos −, retiros −neto); `Totals(long platformPlanCents, long membershipCents, long refundCents, long withdrawalCents, long commissionCents, long cashFlowCents)`; `LedgerRow(UUID id, String kind, long amountCents, Instant availableAt, Instant createdAt, UUID paymentId, UUID withdrawalId, String note)`; métodos `page(String type, UUID tenantId, Instant from, Instant to, int page, int size)`, `totals(String type, UUID tenantId, Instant from, Instant to)`, `ledger(UUID tenantId, int page, int size)`.
  - `WithdrawalDtos.PaymentsPage(List<PaymentRow> rows, Totals totals)`, `TenantLedgerView(UUID tenantId, String slug, String name, long availableCents, long pendingCents, List<LedgerRow> entries)`.
  - HTTP: `GET /api/platform/payments?type&tenantId&from&to&page&size`; `GET /api/platform/ledger/{tenantId}?page&size`.

- [ ] **Step 1: Prueba**

`T/withdrawal/internal/web/PlatformPaymentsControllerTest.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalMethod;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalService;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalTestSupport;
import cloud.aulasvirtuales.lms.withdrawal.internal.Destinations;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformPaymentsControllerTest extends WithdrawalTestSupport {

    @Autowired PaymentStore payments;
    @Autowired WithdrawalService service;

    private static final Destinations.Input PAYPAL = new Destinations.Input("pagos@instituto.test", null, null, null, null, null, null);

    private Withdrawal paidWithdrawal(long cents) {
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), cents, WithdrawalMethod.PAYPAL, PAYPAL);
        service.approve(w.id(), rootId);
        return service.markPaid(w.id(), rootId, "PP-T8-" + w.id()).withdrawal();
    }

    @Test
    void unifiedHistoryHasEveryKindOfMovementWithTotalsAndFilters() {
        UUID plan = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(plan, t.tenantId(), null, "PLATFORM_PLAN", 5_000, "SALE-C8-" + plan, "COMPLETED",
                Instant.now().minusSeconds(3_600), null));
        payments.markRefunded(plan);
        UUID member = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(member, t.tenantId(), null, "MEMBERSHIP", 3_000, "SALE-C8-" + member, "COMPLETED",
                Instant.now().minusSeconds(1_800), null));
        jdbc().sql("INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id, note) VALUES (:id, :t, 'REFUND', -1000, now(), :p, 'reembolso parcial')")
                .param("id", UUID.randomUUID()).param("t", t.tenantId()).param("p", member).update();
        credit(t.tenantId(), 10_000);
        paidWithdrawal(10_000);
        service.request(t.tenantId(), t.adminUserId(), 2_000, WithdrawalMethod.PAYPAL, PAYPAL);   // abierta: no es un movimiento todavía

        MvcTestResult r = platformGet("/api/platform/payments?tenantId=" + t.tenantId());
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<String>>json(r, "$.rows[*].type")).containsExactlyInAnyOrder("PLATFORM_PLAN", "REFUND", "MEMBERSHIP", "REFUND", "WITHDRAWAL");
        assertThat(TenantApi.<Integer>json(r, "$.totals.platformPlanCents")).isEqualTo(5_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.membershipCents")).isEqualTo(3_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.refundCents")).isEqualTo(-6_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.withdrawalCents")).isEqualTo(-9_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.commissionCents")).isEqualTo(1_000);
        assertThat(TenantApi.<Integer>json(r, "$.totals.cashFlowCents")).isEqualTo(-7_000);
        assertThat(TenantApi.body(r)).contains("\"tenantSlug\":\"" + t.slug() + "\"");

        MvcTestResult onlyW = platformGet("/api/platform/payments?type=WITHDRAWAL&tenantId=" + t.tenantId());
        assertThat(TenantApi.<List<String>>json(onlyW, "$.rows[*].type")).containsExactly("WITHDRAWAL");
        assertThat(TenantApi.<Integer>json(onlyW, "$.rows[0].commissionCents")).isEqualTo(1_000);
        assertThat(TenantApi.<Integer>json(onlyW, "$.totals.cashFlowCents")).isEqualTo(-9_000);
        assertThat(TenantApi.<List<Object>>json(platformGet("/api/platform/payments?tenantId=" + t.tenantId() + "&from=2099-01-01T00:00:00Z"), "$.rows")).isEmpty();
        assertThat(platformGet("/api/platform/payments?type=NOPE").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void ledgerOfATenantListsItsEntriesWithTheBalance() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 10_000, WithdrawalMethod.PAYPAL, PAYPAL);
        MvcTestResult r = platformGet("/api/platform/ledger/" + t.tenantId());
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.slug")).isEqualTo(t.slug());
        assertThat(TenantApi.<Integer>json(r, "$.availableCents")).isZero();
        assertThat(TenantApi.<List<String>>json(r, "$.entries[*].kind")).containsExactlyInAnyOrder("ADJUSTMENT", "WITHDRAWAL", "COMMISSION");
        assertThat(TenantApi.body(r)).contains(w.id().toString());
        assertThat(platformGet("/api/platform/ledger/" + UUID.randomUUID()).getResponse().getStatus()).isEqualTo(404);
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PlatformPaymentsControllerTest`
Expected: FAIL (404).

- [ ] **Step 3: Consultas**

`B/withdrawal/internal/PlatformPaymentsQueries.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lecturas del portal entre instituciones sobre tablas globales (spec C §5 «Pagos»): un movimiento por cobro de plan o de
 * membresía, por reembolso (manual de A o REFUND/REVERSAL del libro mayor de B) y por retiro pagado. El importe lleva el signo de la
 * caja de la plataforma: cobros +, reembolsos −, retiros −neto (la comisión, aparte).
 */
@Component
public class PlatformPaymentsQueries {

    public record PaymentRow(String type, UUID id, UUID tenantId, String tenantSlug, Instant at, long amountCents, Long commissionCents,
                             String reference, String status) { }

    public record Totals(long platformPlanCents, long membershipCents, long refundCents, long withdrawalCents, long commissionCents,
                         long cashFlowCents) { }

    public record LedgerRow(UUID id, String kind, long amountCents, Instant availableAt, Instant createdAt, UUID paymentId, UUID withdrawalId,
                            String note) { }

    private static final String MOVEMENTS = """
            SELECT b.id, b.tenant_id, b.kind AS type, b.paid_at AS at, b.amount_cents::bigint AS amount_cents, NULL::bigint AS commission_cents,
                   b.paypal_sale_id AS reference, b.status
              FROM billing_payment b
            UNION ALL
            SELECT b.id, b.tenant_id, 'REFUND', b.refunded_at, -b.amount_cents::bigint, NULL::bigint, b.paypal_sale_id, 'REFUNDED'
              FROM billing_payment b WHERE b.kind = 'PLATFORM_PLAN' AND b.refunded_at IS NOT NULL
            UNION ALL
            SELECT l.id, l.tenant_id, 'REFUND', l.created_at, l.amount_cents, NULL::bigint, p.paypal_sale_id, l.kind
              FROM ledger_entry l LEFT JOIN billing_payment p ON p.id = l.payment_id WHERE l.kind IN ('REFUND','REVERSAL')
            UNION ALL
            SELECT w.id, w.tenant_id, 'WITHDRAWAL', w.paid_at, -w.net_cents, w.commission_cents, w.paid_reference, w.status
              FROM withdrawal w WHERE w.status = 'PAID'""";

    private static final String FILTER = """
             WHERE (:type::text IS NULL OR m.type = :type) AND (:t::uuid IS NULL OR m.tenant_id = :t)
               AND (:from::timestamptz IS NULL OR m.at >= :from) AND (:to::timestamptz IS NULL OR m.at < :to)""";

    private final JdbcClient jdbc;

    PlatformPaymentsQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional(readOnly = true)
    public List<PaymentRow> page(String type, UUID tenantId, Instant from, Instant to, int page, int size) {
        return jdbc.sql("SELECT m.*, tn.slug FROM (" + MOVEMENTS + ") m JOIN tenant tn ON tn.id = m.tenant_id" + FILTER
                        + " ORDER BY m.at DESC, m.id OFFSET :off LIMIT :size")
                .param("type", type).param("t", tenantId).param("from", WithdrawalStore.odt(from)).param("to", WithdrawalStore.odt(to))
                .param("off", page * size).param("size", size)
                .query((rs, n) -> new PaymentRow(rs.getString("type"), rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                        rs.getString("slug"), WithdrawalStore.ts(rs, "at"), rs.getLong("amount_cents"), rs.getObject("commission_cents", Long.class),
                        rs.getString("reference"), rs.getString("status"))).list();
    }

    @Transactional(readOnly = true)
    public Totals totals(String type, UUID tenantId, Instant from, Instant to) {
        return jdbc.sql("""
                SELECT coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'PLATFORM_PLAN'), 0) AS plans,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'MEMBERSHIP'), 0) AS memberships,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'REFUND'), 0) AS refunds,
                       coalesce(sum(m.amount_cents) FILTER (WHERE m.type = 'WITHDRAWAL'), 0) AS withdrawals,
                       coalesce(sum(m.commission_cents), 0) AS commissions,
                       coalesce(sum(m.amount_cents), 0) AS cash
                  FROM (%s) m%s""".formatted(MOVEMENTS, FILTER))
                .param("type", type).param("t", tenantId).param("from", WithdrawalStore.odt(from)).param("to", WithdrawalStore.odt(to))
                .query((rs, n) -> new Totals(rs.getLong("plans"), rs.getLong("memberships"), rs.getLong("refunds"), rs.getLong("withdrawals"),
                        rs.getLong("commissions"), rs.getLong("cash"))).single();
    }

    @Transactional(readOnly = true)
    public List<LedgerRow> ledger(UUID tenantId, int page, int size) {
        return jdbc.sql("""
                SELECT id, kind, amount_cents, available_at, created_at, payment_id, withdrawal_id, note FROM ledger_entry
                 WHERE tenant_id = :t ORDER BY created_at DESC, id OFFSET :off LIMIT :size""")
                .param("t", tenantId).param("off", page * size).param("size", size)
                .query((rs, n) -> new LedgerRow(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getLong("amount_cents"),
                        WithdrawalStore.ts(rs, "available_at"), WithdrawalStore.ts(rs, "created_at"), rs.getObject("payment_id", UUID.class),
                        rs.getObject("withdrawal_id", UUID.class), rs.getString("note"))).list();
    }
}
```

> Si `JdbcClient` lanza «could not determine data type of parameter» con un filtro nulo, pasar el tipo explícito como en la nota de la Tarea 10 de A: `.param("type", type, java.sql.Types.VARCHAR)`, `.param("t", tenantId, java.sql.Types.OTHER)`, `Types.TIMESTAMP_WITH_TIMEZONE` para las fechas.

- [ ] **Step 4: DTOs y controlador**

En `WithdrawalDtos` (import `cloud.aulasvirtuales.lms.withdrawal.internal.PlatformPaymentsQueries`):

```java
    public record PaymentsPage(List<PlatformPaymentsQueries.PaymentRow> rows, PlatformPaymentsQueries.Totals totals) { }

    public record TenantLedgerView(UUID tenantId, String slug, String name, long availableCents, long pendingCents,
                                   List<PlatformPaymentsQueries.LedgerRow> entries) { }
```

`B/withdrawal/internal/web/PlatformPaymentsController.java`:

```java
package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.withdrawal.internal.PlatformPaymentsQueries;
import cloud.aulasvirtuales.lms.withdrawal.internal.TenantBalance;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalService;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.PaymentsPage;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.TenantLedgerView;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Portal: historial unificado con totales y libro mayor de una institución (spec C §5). */
@RestController
@RequestMapping("/api/platform")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformPaymentsController {

    private static final Set<String> TYPES = Set.of("PLATFORM_PLAN", "MEMBERSHIP", "REFUND", "WITHDRAWAL");

    private final PlatformPaymentsQueries queries;
    private final WithdrawalService service;
    private final TenantLookup tenants;

    public PlatformPaymentsController(PlatformPaymentsQueries queries, WithdrawalService service, TenantLookup tenants) {
        this.queries = queries;
        this.service = service;
        this.tenants = tenants;
    }

    @GetMapping("/payments")
    public PaymentsPage payments(@RequestParam(required = false) String type, @RequestParam(required = false) UUID tenantId,
                                 @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
                                 @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        String kind = type == null || type.isBlank() ? null : type.trim();
        if (kind != null && !TYPES.contains(kind)) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "type");
        return new PaymentsPage(queries.page(kind, tenantId, from, to, Math.min(Math.max(0, page), 1_000_000), Math.min(Math.max(1, size), 200)),
                queries.totals(kind, tenantId, from, to));
    }

    @GetMapping("/ledger/{tenantId}")
    public TenantLedgerView ledger(@PathVariable UUID tenantId, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "100") int size) {
        TenantInfo info = tenants.byId(tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        TenantBalance.Snapshot b = service.balanceOf(tenantId);
        return new TenantLedgerView(tenantId, info.slug(), info.name(), b.availableCents(), b.pendingCents(),
                queries.ledger(tenantId, Math.min(Math.max(0, page), 1_000_000), Math.min(Math.max(1, size), 200)));
    }
}
```

- [ ] **Step 5: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformPaymentsControllerTest,PlatformBillingControllerTest,ModularityTest'`
Expected: PASS (la API de pagos de A sigue igual).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/withdrawal backend/src/test/java/cloud/aulasvirtuales/lms/withdrawal
git commit -m "feat(withdrawal): historial unificado de cobros, reembolsos y retiros con totales y libro mayor por institución en el portal

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 9: Humo, despliegue y suite completa del backend

**Files:**
- Create: `infra/smoke-withdrawals.sh`
- Modify: `docs/deploy.md` (sección nueva tras la de B: `## 22. Cobros C: retiros (módulo withdrawal, V29)`; si B usó otro número, el siguiente libre), `infra/docker-compose.api.yml` (`SETTINGS_MASTER_KEY` obligatoria también en `app`), `backend/README.md` (párrafo «Retiros»)

- [ ] **Step 1: Humo**

`infra/smoke-withdrawals.sh`:

```bash
#!/usr/bin/env bash
# Comprobaciones del módulo de retiros.
# Uso: API=https://<slug>.aulasvirtuales.cloud [ADMIN_API=https://admin-api.aulasvirtuales.cloud PLATFORM_TOKEN=...] ./infra/smoke-withdrawals.sh
# API debe ser el host de una institución: api.<dominio> no resuelve institución y /api/tenant/** responde 404 allí.
set -euo pipefail
API="${API:?API es obligatoria (host de una institución)}"
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/tenant/withdrawals/summary" || true)
[[ "$code" == 401 ]] || fail "tenant/withdrawals/summary sin sesión: HTTP $code (esperado 401)"
ok "tenant/withdrawals/summary exige sesión"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{}' "$API/api/tenant/withdrawals" || true)
[[ "$code" == 401 ]] || fail "POST tenant/withdrawals sin sesión: HTTP $code (esperado 401)"
ok "POST tenant/withdrawals exige sesión"

if [[ -n "${ADMIN_API:-}" && -n "${PLATFORM_TOKEN:-}" ]]; then
  # Cierre real del portal en la app pública: con un token de plataforma válido debe seguir cerrado (401 sin token no prueba nada)
  code=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $PLATFORM_TOKEN" "$API/api/platform/withdrawals" || true)
  case "$code" in 401|403|404) ok "platform/withdrawals cerrado en la app pública (HTTP $code)" ;; *) fail "platform/withdrawals abierto en la app pública: HTTP $code" ;; esac
  body=$(curl -s -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/withdrawals/counts" || true)
  [[ "$body" == *'"requested"'* ]] || fail "platform/withdrawals/counts no responde: $body"
  ok "platform/withdrawals/counts responde"
  body=$(curl -s -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/payments?size=1" || true)
  [[ "$body" == *'"totals"'* ]] || fail "platform/payments no responde: $body"
  ok "platform/payments responde con totales"
fi
```

`chmod +x infra/smoke-withdrawals.sh`.

- [ ] **Step 2: Compose**

`infra/docker-compose.api.yml`, servicio `app`: `SETTINGS_MASTER_KEY: ${SETTINGS_MASTER_KEY:-}` pasa a `SETTINGS_MASTER_KEY: ${SETTINGS_MASTER_KEY:?SETTINGS_MASTER_KEY es obligatoria}` (la app pública cifra el destino al solicitar; sin clave, los retiros responden 503 `WITHDRAWAL_UNAVAILABLE`). `infra/.env.example` ya declara la variable; comprobar el recorrido `deploy.md` ↔ `.env.example` ↔ compose ↔ `app.settings.master-key` (aprendizaje de A).

- [ ] **Step 3: Despliegue**

`docs/deploy.md`, nueva sección `## 22. Cobros C: retiros (módulo withdrawal, V29)` con estas subsecciones, en este orden:

1. **Requisito**: B desplegado (V28 aplicada, `membership.Ledger` en el backend). C no se despliega antes que B.
2. **Respaldo y prueba de V29 sobre una copia**: `pg_dump` previo; aplicar V29 sobre la copia y comprobar `withdrawal` y `withdrawal_event` **sin RLS a propósito** (`SELECT relrowsecurity FROM pg_class WHERE relname IN ('withdrawal','withdrawal_event')` → `f`), `withdrawal:manage` en todos los roles `admin` (`SELECT count(*) FROM role_capability WHERE capability_code = 'withdrawal:manage'` = número de instituciones), y que `billing.payout_fee_pct` ya no existe y `billing.withdrawal_commission_pct` conserva su valor si lo había (`SELECT key, value_plain FROM platform_setting WHERE key LIKE 'billing.%'`).
3. **Variables**: `SETTINGS_MASTER_KEY` obligatoria en `app` y `platform-app` (la misma en ambos; cambiarla deja ilegibles los destinos guardados).
4. **Reconstruir** `app` ×2 y `platform-app`; después los Workers público y admin.
5. **Portal**: en «Cobros › Planes» revisar «Comisión de retiros» (10 %), «Retiro mínimo» ($20) y poner «Contacto de cobros»; con una institución de pruebas en modo comunidad y saldo disponible, solicitar un retiro pequeño, aprobarlo, marcarlo pagado con una referencia y comprobar el aviso en la institución, el correo al contacto, la fila en «Pagos» y la auditoría (`withdrawal.destination.read` al abrir el detalle).
6. **Vigilancia** la primera semana: `SELECT status, count(*) FROM withdrawal GROUP BY status` y `platform_audit` con `action LIKE 'withdrawal.%'`.
7. **Humo**: `API=https://<slug>.aulasvirtuales.cloud ADMIN_API=… PLATFORM_TOKEN=… ./infra/smoke-withdrawals.sh`.
8. **Reversión** (solo si no hay filas en `withdrawal`): escribir las sentencias exactas: `ALTER TABLE ledger_entry DROP CONSTRAINT ledger_entry_withdrawal_fk; DROP INDEX ledger_entry_withdrawal_kind; DROP TABLE withdrawal_event; DROP TABLE withdrawal; DELETE FROM role_capability WHERE capability_code = 'withdrawal:manage'; DELETE FROM capability WHERE code = 'withdrawal:manage'; UPDATE platform_setting SET key = 'billing.payout_fee_pct' WHERE key = 'billing.withdrawal_commission_pct'; DELETE FROM platform_setting WHERE key IN ('billing.withdrawal_min_cents','billing.contact_email'); DELETE FROM flyway_schema_history WHERE version = '29';` y desplegar el backend anterior.
9. **Aviso legal** (spec §8): custodiar y transferir fondos de terceros puede requerir licencia o contrato; no activar retiros reales sin la revisión legal del dueño.

`backend/README.md`: párrafo «Retiros» (módulo `withdrawal`, depende de `membership.Ledger`; los destinos se cifran con `SecretBox` y `SETTINGS_MASTER_KEY`; las pruebas extienden `WithdrawalTestSupport`).

- [ ] **Step 4: Suite completa**

Run: `cd backend && ./mvnw -q verify` (Docker) o `./mvnw -q test -Dtest.external-db=jdbc:postgresql://localhost:5433/aulas` sobre una BD fresca.
Expected: `EXIT=0`, 0 errores; solo los 2 fallos preexistentes y conocidos de `forum.V18MigrationTest` si aparecen. Anotar el total de pruebas para `estado-actual`.

- [ ] **Step 5: Commit**

```bash
git add infra/smoke-withdrawals.sh infra/docker-compose.api.yml docs/deploy.md backend/README.md
git commit -m "docs(withdrawal): humo, despliegue §22 y clave maestra obligatoria en la app pública

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Frontend: contrato, clientes y ajustes de retiro en «Planes»

**Files:**
- Create: `F/lib/withdrawals/{types,api,keys,hooks,math}.ts`, `F/lib/withdrawals/math.test.ts`
- Create: `F/lib/platform-withdrawals/{types,api,keys,hooks}.ts`
- Modify: `F/lib/api/types.ts` (`BillingSettingsView`, R2/R3), `F/lib/tenant/types.ts` (`Problem`: `availableCents?`, `minCents?`)
- Modify: `F/app/platform/console/billing/plans/plans-view.tsx`, `plans-view.test.tsx`
- Modify: `frontend/messages/es.json`, `en.json` (`platformBilling`: quitar `payoutFeePct`/`payoutFeeHelp`; añadir `withdrawalCommissionPct`, `withdrawalCommissionHelp`, `withdrawalMinUsd`, `withdrawalMinHelp`, `contactEmail`, `contactEmailHelp`, `errWithdrawalMin`, `errEmail`)

**Interfaces:**
- Consumes: Tareas 1, 6, 7, 8 (contrato HTTP); `api` de `@/lib/api/client`; `useApiMutation` de `@/lib/api/hooks`; `qs` de `@/lib/platform-billing/query`.
- Produces:
  - `lib/withdrawals/types.ts`: `WithdrawalStatus`, `WITHDRAWAL_STATUSES`, `WithdrawalMethod`, `BankAccountType`, `WITHDRAWAL_STATUS_TONE`, `WithdrawalView`, `WithdrawalSummary`, `DestinationInput`, `WithdrawalRequestBody`.
  - `lib/withdrawals/keys.ts`: `withdrawalsKey`, `withdrawalSummaryKey`, `withdrawalHistoryKey(page?)`, `HISTORY_SIZE = 20`.
  - `lib/withdrawals/api.ts`: `withdrawalsApi.summary()`, `history(page)`, `request(body)`, `cancel(id)`.
  - `lib/withdrawals/hooks.ts`: `useWithdrawalSummary(initial?)`, `useWithdrawalHistory(page, initial?)`, `useRequestWithdrawal()`, `useCancelWithdrawal()`.
  - `lib/withdrawals/math.ts`: `splitWithdrawal(grossCents, commissionPct) → { commissionCents, netCents }` (misma regla que `WithdrawalMath`).
  - `lib/platform-withdrawals/types.ts`: `PlatformWithdrawalRow`, `DestinationView`, `WithdrawalEventView`, `PlatformWithdrawalDetail`, `WithdrawalCounts`, `PaymentType`, `PAYMENT_TYPES`, `UnifiedPaymentRow`, `PaymentTotals`, `PaymentsPage`, `LedgerKind`, `LedgerRow`, `TenantLedgerView`.
  - `lib/platform-withdrawals/api.ts`: `platformWithdrawalsApi.list(params)`, `counts()`, `detail(id)`, `approve(id)`, `reject(id, reason)`, `paid(id, reference)`, `payments(params)`, `ledger(tenantId)`; `WithdrawalQueueParams`, `UnifiedPaymentsParams`.
  - `lib/platform-withdrawals/keys.ts`: `platformWithdrawalsKey`, `withdrawalQueueKey(params?)`, `withdrawalCountsKey`, `withdrawalDetailKey(id)`, `unifiedPaymentsKey(params?)`, `ledgerKey(tenantId)`.
  - `lib/platform-withdrawals/hooks.ts`: `useWithdrawalQueue`, `useWithdrawalCounts`, `useWithdrawalDetail`, `useApproveWithdrawal(id)`, `useRejectWithdrawal(id)`, `useMarkWithdrawalPaid(id)`, `useUnifiedPayments`, `useTenantLedger`.
  - `BillingSettingsView` = `{ annualDiscountPct; graceDays; salesContactUrl; withdrawalCommissionPct; withdrawalMinCents; contactEmail }`.

- [ ] **Step 1: Pruebas**

`F/lib/withdrawals/math.test.ts`:

```ts
import { splitWithdrawal } from './math';

describe('splitWithdrawal', () => {
  it.each([
    [10_000, 10, 1_000, 9_000],
    [1, 10, 0, 1],
    [4, 10, 0, 4],
    [5, 10, 1, 4],
    [15, 10, 2, 13],
    [105, 10, 11, 94],
    [2_000, 0, 0, 2_000],
    [2_000, 100, 2_000, 0],
  ])('%i c al %i %% → comisión %i, neto %i (igual que WithdrawalMath del backend)', (gross, pct, commission, net) => {
    expect(splitWithdrawal(gross, pct)).toEqual({ commissionCents: commission, netCents: net });
  });
});
```

En `plans-view.test.tsx`: el objeto `settings` pasa a `{ annualDiscountPct: 15, graceDays: 7, salesContactUrl: 'https://ventas.example.com', withdrawalCommissionPct: 5, withdrawalMinCents: 2000, contactEmail: null }`; en «sends only the changed settings fields» la última aserción pasa a `expect(screen.getByText(/se descuenta de cada retiro/i)).toBeInTheDocument();`; y se añade:

```tsx
  it('sends the withdrawal settings in cents and validates the billing contact', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const fee = screen.getByLabelText(/Comisión de retiros/);
    await userEvent.clear(fee);
    await userEvent.type(fee, '12');
    const min = screen.getByLabelText(/Retiro mínimo/);
    expect(min).toHaveValue('20.00');
    await userEvent.clear(min);
    await userEvent.type(min, '25');
    const contact = screen.getByLabelText(/Contacto de cobros/);
    await userEvent.type(contact, 'Cobros <x@y.test>');
    const form = fee.closest('form')!;
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Escribe un correo válido, sin nombre ni ángulos.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
    await userEvent.clear(contact);
    await userEvent.type(contact, 'cobros@plataforma.test');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ withdrawalCommissionPct: 12, withdrawalMinCents: 2500, contactEmail: 'cobros@plataforma.test' });
  });

  it('rejects a withdrawal minimum below one dollar', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const min = screen.getByLabelText(/Retiro mínimo/);
    await userEvent.clear(min);
    await userEvent.type(min, '0.50');
    await userEvent.click(within(min.closest('form')!).getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Indica un importe en USD entre 1 y 100000.')).toBeInTheDocument();
  });
```

- [ ] **Step 2: Ver que fallan**

Run: `cd frontend && pnpm test -- src/lib/withdrawals src/app/platform/console/billing/plans`
Expected: FAIL (`./math` no existe; los campos de retiro no están en el formulario).

- [ ] **Step 3: Contrato de la institución**

`F/lib/withdrawals/types.ts`:

```ts
/** Contrato de `/api/tenant/withdrawals` (backend: `withdrawal.internal.web.WithdrawalDtos`). */
export const WITHDRAWAL_STATUSES = ['REQUESTED', 'APPROVED', 'PAID', 'REJECTED', 'CANCELLED'] as const;
export type WithdrawalStatus = (typeof WITHDRAWAL_STATUSES)[number];
export type WithdrawalMethod = 'PAYPAL' | 'BANK';
export type BankAccountType = 'CHECKING' | 'SAVINGS';

export const WITHDRAWAL_STATUS_TONE: Record<WithdrawalStatus, 'warning' | 'info' | 'success' | 'danger' | 'neutral'> = {
  REQUESTED: 'warning', APPROVED: 'info', PAID: 'success', REJECTED: 'danger', CANCELLED: 'neutral',
};

/** Solicitud tal como la ve la institución: del destino solo la pista. `commissionPct` congelado al solicitar. */
export interface WithdrawalView {
  id: string; status: WithdrawalStatus; grossCents: number; commissionPct: number; commissionCents: number; netCents: number;
  method: WithdrawalMethod; destinationHint: string; requestedAt: string; decidedAt: string | null; paidAt: string | null;
  paidReference: string | null; rejectReason: string | null;
}

/** `availableCents` puede ser negativo (reembolsos posteriores a un retiro). */
export interface WithdrawalSummary {
  availableCents: number; pendingCents: number; minCents: number; commissionPct: number; processingHours: number; open: WithdrawalView | null;
}

export interface DestinationInput {
  paypalEmail?: string; holderName?: string; bankName?: string; country?: string; accountType?: BankAccountType; accountNumber?: string; documentId?: string;
}

export interface WithdrawalRequestBody { amountCents: number; method: WithdrawalMethod; destination: DestinationInput }
```

`F/lib/withdrawals/keys.ts`:

```ts
/** Raíz de las claves de retiros de la institución. Módulo puro: lo importan también las páginas de servidor. */
export const withdrawalsKey = ['withdrawals'] as const;
export const withdrawalSummaryKey = [...withdrawalsKey, 'summary'] as const;
/** Sin página devuelve la raíz de todas las páginas del historial (para invalidarlas juntas). */
export const withdrawalHistoryKey = (page?: number) => (page === undefined ? [...withdrawalsKey, 'history'] as const : [...withdrawalsKey, 'history', page] as const);
/** Filas por página del historial (el backend admite 1–100). */
export const HISTORY_SIZE = 20;
```

`F/lib/withdrawals/api.ts`:

```ts
import { api } from '@/lib/api/client';
import { HISTORY_SIZE } from './keys';
import type { WithdrawalRequestBody, WithdrawalSummary, WithdrawalView } from './types';

export const withdrawalsApi = {
  summary: () => api.get<WithdrawalSummary>('tenant/withdrawals/summary'),
  history: (page = 0) => api.get<WithdrawalView[]>(`tenant/withdrawals?page=${page}&size=${HISTORY_SIZE}`),
  request: (body: WithdrawalRequestBody) => api.post<WithdrawalView>('tenant/withdrawals', body),
  cancel: (id: string) => api.post<WithdrawalView>(`tenant/withdrawals/${encodeURIComponent(id)}/cancel`, {}),
};
```

`F/lib/withdrawals/hooks.ts`:

```ts
'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { withdrawalsApi } from './api';
import { withdrawalHistoryKey, withdrawalSummaryKey } from './keys';
import type { WithdrawalRequestBody, WithdrawalSummary, WithdrawalView } from './types';

export function useWithdrawalSummary(initialData?: WithdrawalSummary) {
  return useQuery({ queryKey: withdrawalSummaryKey, queryFn: withdrawalsApi.summary, initialData, staleTime: 10_000 });
}

/** `initialData` solo vale para la página 0 (la que trae la página de servidor). */
export function useWithdrawalHistory(page: number, initialData?: WithdrawalView[]) {
  return useQuery({ queryKey: withdrawalHistoryKey(page), queryFn: () => withdrawalsApi.history(page), initialData, staleTime: 10_000 });
}

/** Solicitar o cancelar cambia el saldo y el historial: se refrescan los dos. */
const invalidate = [withdrawalSummaryKey, withdrawalHistoryKey()];

export function useRequestWithdrawal() { return useApiMutation((body: WithdrawalRequestBody) => withdrawalsApi.request(body), invalidate); }
export function useCancelWithdrawal() { return useApiMutation((id: string) => withdrawalsApi.cancel(id), invalidate); }
```

`F/lib/withdrawals/math.ts`:

```ts
/** Igual que `WithdrawalMath.split` del backend: comisión = round(bruto × pct / 100) con .5 hacia arriba; neto = bruto − comisión. */
export function splitWithdrawal(grossCents: number, commissionPct: number): { commissionCents: number; netCents: number } {
  const commissionCents = Math.floor((grossCents * commissionPct + 50) / 100);
  return { commissionCents, netCents: grossCents - commissionCents };
}
```

- [ ] **Step 4: Contrato del portal**

`F/lib/platform-withdrawals/types.ts`:

```ts
import type { BankAccountType, WithdrawalMethod, WithdrawalStatus, WithdrawalView } from '@/lib/withdrawals/types';

/** Fila de la cola del portal (backend: `WithdrawalDtos.PlatformWithdrawalRow`): sin destino; `tenantAvailableCents` < 0 se marca. */
export interface PlatformWithdrawalRow extends WithdrawalView {
  tenantId: string; tenantSlug: string | null; tenantName: string | null; tenantAvailableCents: number;
}

/** Destino en claro: solo llega en el detalle, cuya lectura queda auditada. */
export interface DestinationView {
  method: WithdrawalMethod; paypalEmail: string | null; holderName: string | null; bankName: string | null; country: string | null;
  accountType: BankAccountType | null; accountNumber: string | null; documentId: string | null;
}

export interface WithdrawalEventView { action: WithdrawalStatus; actorKind: 'TENANT_USER' | 'PLATFORM_USER'; actorId: string; at: string; detail: string | null }

export interface PlatformWithdrawalDetail { withdrawal: PlatformWithdrawalRow; destination: DestinationView; tenantPendingCents: number; events: WithdrawalEventView[] }

export interface WithdrawalCounts { requested: number; approved: number }

export const PAYMENT_TYPES = ['PLATFORM_PLAN', 'MEMBERSHIP', 'REFUND', 'WITHDRAWAL'] as const;
export type PaymentType = (typeof PAYMENT_TYPES)[number];

/** Movimiento del historial unificado: importe con el signo de la caja de la plataforma (cobros +, reembolsos y retiros −). */
export interface UnifiedPaymentRow {
  type: PaymentType; id: string; tenantId: string; tenantSlug: string; at: string; amountCents: number; commissionCents: number | null;
  reference: string | null; status: string;
}

export interface PaymentTotals {
  platformPlanCents: number; membershipCents: number; refundCents: number; withdrawalCents: number; commissionCents: number; cashFlowCents: number;
}

export interface PaymentsPage { rows: UnifiedPaymentRow[]; totals: PaymentTotals }

export type LedgerKind = 'SALE' | 'REFUND' | 'REVERSAL' | 'WITHDRAWAL' | 'COMMISSION' | 'ADJUSTMENT';

/** Los débitos de un retiro llevan `availableAt` = 1970 (cuentan como disponibles desde siempre): la vista solo muestra fechas futuras. */
export interface LedgerRow {
  id: string; kind: LedgerKind; amountCents: number; availableAt: string; createdAt: string; paymentId: string | null; withdrawalId: string | null; note: string | null;
}

export interface TenantLedgerView { tenantId: string; slug: string; name: string; availableCents: number; pendingCents: number; entries: LedgerRow[] }
```

`F/lib/platform-withdrawals/api.ts`:

```ts
import { api } from '@/lib/api/client';
import { qs } from '@/lib/platform-billing/query';
import type { WithdrawalStatus } from '@/lib/withdrawals/types';
import type { PaymentType, PaymentsPage, PlatformWithdrawalDetail, PlatformWithdrawalRow, TenantLedgerView, WithdrawalCounts } from './types';

export interface WithdrawalQueueParams { status?: WithdrawalStatus; tenantId?: string; page?: number; size?: number }
export interface UnifiedPaymentsParams { type?: PaymentType; tenantId?: string; from?: string; to?: string; page?: number; size?: number }

const enc = encodeURIComponent;

/** Cliente del portal de retiros y pagos (BFF → `/api/platform/{withdrawals,payments,ledger}`, solo PLATFORM_ADMIN). */
export const platformWithdrawalsApi = {
  list: (params: WithdrawalQueueParams = {}) => api.get<PlatformWithdrawalRow[]>(`platform/withdrawals${qs(params)}`),
  counts: () => api.get<WithdrawalCounts>('platform/withdrawals/counts'),
  detail: (id: string) => api.get<PlatformWithdrawalDetail>(`platform/withdrawals/${enc(id)}`),
  approve: (id: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/approve`, {}),
  reject: (id: string, reason: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/reject`, { reason }),
  paid: (id: string, reference: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/paid`, { reference }),
  payments: (params: UnifiedPaymentsParams = {}) => api.get<PaymentsPage>(`platform/payments${qs(params)}`),
  ledger: (tenantId: string) => api.get<TenantLedgerView>(`platform/ledger/${enc(tenantId)}`),
};
```

`F/lib/platform-withdrawals/keys.ts`:

```ts
import type { UnifiedPaymentsParams, WithdrawalQueueParams } from './api';

export const platformWithdrawalsKey = ['platform', 'withdrawals'] as const;
/** Sin parámetros devuelve la raíz de todas las colas (para invalidarlas juntas). */
export const withdrawalQueueKey = (params?: WithdrawalQueueParams) => (params ? [...platformWithdrawalsKey, 'queue', params] as const : [...platformWithdrawalsKey, 'queue'] as const);
export const withdrawalCountsKey = [...platformWithdrawalsKey, 'counts'] as const;
export const withdrawalDetailKey = (id: string) => [...platformWithdrawalsKey, 'detail', id] as const;
/** Fuera de `['platform','billing','payments']`: `useMarkRefunded` de A reescribe esas cachés como arreglos de `PaymentRow` (R13). */
export const unifiedPaymentsKey = (params?: UnifiedPaymentsParams) => (params ? ['platform', 'payments', params] as const : ['platform', 'payments'] as const);
export const ledgerKey = (tenantId: string) => ['platform', 'ledger', tenantId] as const;
```

`F/lib/platform-withdrawals/hooks.ts`:

```ts
'use client';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { platformWithdrawalsApi, type UnifiedPaymentsParams, type WithdrawalQueueParams } from './api';
import { ledgerKey, unifiedPaymentsKey, withdrawalCountsKey, withdrawalDetailKey, withdrawalQueueKey } from './keys';
import type { PaymentsPage, PlatformWithdrawalDetail, PlatformWithdrawalRow, TenantLedgerView, WithdrawalCounts } from './types';

const STALE = 30_000;

export function useWithdrawalQueue(params: WithdrawalQueueParams, initialData?: PlatformWithdrawalRow[]) {
  return useQuery({ queryKey: withdrawalQueueKey(params), queryFn: () => platformWithdrawalsApi.list(params), initialData, staleTime: STALE });
}

/** Píldora del menú y tarjetas de la cola. Sin reintentos: si falla, simplemente no hay píldora. Una respuesta vacía cuenta como cero. */
export function useWithdrawalCounts(initialData?: WithdrawalCounts) {
  return useQuery({
    queryKey: withdrawalCountsKey, initialData, staleTime: 60_000, retry: false,
    queryFn: async () => (await platformWithdrawalsApi.counts()) ?? { requested: 0, approved: 0 },
  });
}

/**
 * Cada GET del detalle descifra el destino y deja una entrada de auditoría: nunca se vuelve a pedir solo (sin caducidad ni foco).
 * Tras una acción se actualiza la fila en la caché en lugar de volver a pedir el detalle.
 */
export function useWithdrawalDetail(id: string, initialData: PlatformWithdrawalDetail) {
  return useQuery({ queryKey: withdrawalDetailKey(id), queryFn: () => platformWithdrawalsApi.detail(id), initialData, staleTime: Infinity, refetchOnWindowFocus: false });
}

function useWithdrawalAction<TIn>(id: string, fn: (input: TIn) => Promise<PlatformWithdrawalRow>) {
  const qc = useQueryClient();
  return useApiMutation(fn, [withdrawalQueueKey(), withdrawalCountsKey, unifiedPaymentsKey()], {
    onSuccess: (row) => { qc.setQueryData<PlatformWithdrawalDetail>(withdrawalDetailKey(id), (old) => (old ? { ...old, withdrawal: row } : old)); },
  });
}

export function useApproveWithdrawal(id: string) { return useWithdrawalAction<void>(id, () => platformWithdrawalsApi.approve(id)); }
export function useRejectWithdrawal(id: string) { return useWithdrawalAction<string>(id, (reason) => platformWithdrawalsApi.reject(id, reason)); }
export function useMarkWithdrawalPaid(id: string) { return useWithdrawalAction<string>(id, (reference) => platformWithdrawalsApi.paid(id, reference)); }

export function useUnifiedPayments(params: UnifiedPaymentsParams, initialData?: PaymentsPage, enabled = true) {
  return useQuery({ queryKey: unifiedPaymentsKey(params), queryFn: () => platformWithdrawalsApi.payments(params), initialData, staleTime: STALE, enabled });
}

export function useTenantLedger(tenantId: string, initialData?: TenantLedgerView) {
  return useQuery({ queryKey: ledgerKey(tenantId), queryFn: () => platformWithdrawalsApi.ledger(tenantId), initialData, staleTime: STALE });
}
```

- [ ] **Step 5: Tipos compartidos y ajustes en «Planes»**

`F/lib/api/types.ts`: `export interface BillingSettingsView { annualDiscountPct: number; graceDays: number; salesContactUrl: string | null; withdrawalCommissionPct: number; withdrawalMinCents: number; contactEmail: string | null }`.

`F/lib/tenant/types.ts`, dentro de `Problem`, junto a `availableBytes`: `/** Retiros (WITHDRAWAL_INSUFFICIENT, WITHDRAWAL_BELOW_MIN). */ availableCents?: number; minCents?: number;` (y `retryAfterSeconds?: number` si no existe ya).

`plans-view.tsx`:

- En `ERR`, añadir `minInvalid: 'errWithdrawalMin', emailInvalid: 'errEmail'`; junto a `CODE_RE`, `const EMAIL_RE = /^[^\s@<>]+@[^\s@<>]+\.[A-Za-z]{2,}$/;`.
- `settingsSchema`: sustituir el campo `payoutFeePct` por `withdrawalCommissionPct: z.string().check(z.trim())`, `withdrawalMinUsd: z.string().check(z.trim())`, `contactEmail: z.string().check(z.trim(), z.maxLength(254))`, y el `refine` de `payoutFeePct` por:

```ts
  z.refine((v) => { const n = parseInteger(v.withdrawalCommissionPct); return n !== null && n <= 50; }, { path: ['withdrawalCommissionPct'], error: 'feeInvalid' }),
  z.refine((v) => { const c = usdToCents(v.withdrawalMinUsd); return c !== null && c >= 100 && c <= 10_000_000; }, { path: ['withdrawalMinUsd'], error: 'minInvalid' }),
  z.refine((v) => v.contactEmail === '' || EMAIL_RE.test(v.contactEmail), { path: ['contactEmail'], error: 'emailInvalid' }),
```

- `settingsDefaults`: `payoutFeePct: String(s.payoutFeePct)` pasa a `withdrawalCommissionPct: String(s.withdrawalCommissionPct), withdrawalMinUsd: centsToUsd(s.withdrawalMinCents), contactEmail: s.contactEmail ?? ''`.
- En `mutate`, sustituir las dos líneas de `fee`/`payoutFeePct` por:

```ts
      const fee = parseInteger(v.withdrawalCommissionPct) ?? settings.withdrawalCommissionPct;
      const min = usdToCents(v.withdrawalMinUsd) ?? settings.withdrawalMinCents;
      if (fee !== settings.withdrawalCommissionPct) body.withdrawalCommissionPct = fee;
      if (min !== settings.withdrawalMinCents) body.withdrawalMinCents = min;
      if (v.contactEmail !== (settings.contactEmail ?? '')) body.contactEmail = v.contactEmail;
```

- Sustituir el `Field` `bs-fee` por:

```tsx
          <Field htmlFor="bs-fee" label={t('withdrawalCommissionPct')} help={t('withdrawalCommissionHelp')} error={msg(errors.withdrawalCommissionPct?.message)}>
            <Input id="bs-fee" type="number" inputMode="numeric" min={0} max={50} step={1} {...register('withdrawalCommissionPct')} />
          </Field>
          <Field htmlFor="bs-min" label={t('withdrawalMinUsd')} help={t('withdrawalMinHelp')} error={msg(errors.withdrawalMinUsd?.message)}>
            <Input id="bs-min" inputMode="decimal" autoComplete="off" {...register('withdrawalMinUsd')} />
          </Field>
          <Field htmlFor="bs-contact" label={t('contactEmail')} help={t('contactEmailHelp')} error={msg(errors.contactEmail?.message)}>
            <Input id="bs-contact" type="email" autoComplete="off" spellCheck={false} {...register('contactEmail')} />
          </Field>
```

Textos (`platformBilling`), quitando `payoutFeePct` y `payoutFeeHelp`:

```json
"withdrawalCommissionPct": "Comisión de retiros (%)",
"withdrawalCommissionHelp": "Se descuenta de cada retiro de las instituciones y queda fija en la solicitud. De 0 a 50.",
"withdrawalMinUsd": "Retiro mínimo (USD)",
"withdrawalMinHelp": "Importe mínimo que una institución puede retirar. Entre 1 y 100000.",
"contactEmail": "Contacto de cobros",
"contactEmailHelp": "Correo que recibe cada solicitud de retiro nueva. Vacío para no enviar correos.",
"errWithdrawalMin": "Indica un importe en USD entre 1 y 100000.",
"errEmail": "Escribe un correo válido, sin nombre ni ángulos."
```

```json
"withdrawalCommissionPct": "Withdrawal fee (%)",
"withdrawalCommissionHelp": "Deducted from each institution withdrawal and fixed on the request. From 0 to 50.",
"withdrawalMinUsd": "Minimum withdrawal (USD)",
"withdrawalMinHelp": "Smallest amount an institution can withdraw. Between 1 and 100000.",
"contactEmail": "Billing contact",
"contactEmailHelp": "Email that receives each new withdrawal request. Empty to send no emails.",
"errWithdrawalMin": "Enter an amount in USD between 1 and 100000.",
"errEmail": "Enter a valid email address, without a name or angle brackets."
```

- [ ] **Step 6: Ejecutar**

Run: `cd frontend && pnpm test -- src/lib/withdrawals src/app/platform/console/billing/plans && pnpm typecheck && pnpm lint`
Expected: PASS (con Node 24).

- [ ] **Step 7: Commit**

```bash
git add frontend/src/lib/withdrawals frontend/src/lib/platform-withdrawals frontend/src/lib/api/types.ts frontend/src/lib/tenant/types.ts frontend/src/app/platform/console/billing/plans frontend/messages
git commit -m "feat(frontend): contrato y clientes de retiros, pagos y libro mayor; ajustes de comisión, mínimo y contacto de cobros

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 11: Frontend: «Retiros» de la institución (`/admin/withdrawals`)

**Files:**
- Create: `F/app/tenant/(app)/admin/withdrawals/{page,lazy-withdrawals-view,withdrawals-view,request-form}.tsx`, `F/app/tenant/(app)/admin/withdrawals/withdrawals-view.test.tsx`
- Modify: `F/components/app/tenant-shell.tsx` (entrada con `withdrawal:manage`), `F/components/app/__tests__/tenant-shell.test.tsx`
- Modify: `frontend/messages/es.json`, `en.json` (`admin.withdrawals.*`, `nav.withdrawals`)

**Interfaces:**
- Consumes: Tarea 10 (`lib/withdrawals/*`); `requireCapability`, `serverApi` (`@/lib/auth/server`); `useApiForm`; `usdToCents` (`@/lib/platform-billing/format`); `formatUsd` (`@/lib/billing/money`); componentes `Alert`, `AlertDialog`, `AlertDialogContent`, `Badge`, `Button`, `Card*`, `EmptyState`, `Field`, `Input`, `KeyValue`, `Pagination`, `PasswordInput`, `RadioGroup`, `Select`, `Stat`, `Table*`, `useToast`.
- Produces: ruta `/admin/withdrawals`; `WithdrawalsView({ initialSummary, initialHistory })`; `RequestForm({ summary })`.

- [ ] **Step 1: Prueba**

`F/app/tenant/(app)/admin/withdrawals/withdrawals-view.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { formatUsd } from '@/lib/billing/money';
import type { WithdrawalSummary, WithdrawalView } from '@/lib/withdrawals/types';
import es from '../../../../../../messages/es.json';
import en from '../../../../../../messages/en.json';
import { WithdrawalsView } from './withdrawals-view';

/** `Intl` separa el símbolo con un espacio duro; Testing Library lo normaliza a un espacio normal. */
const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
const summary = (over: Partial<WithdrawalSummary> = {}): WithdrawalSummary => ({
  availableCents: 10_000, pendingCents: 2_500, minCents: 2_000, commissionPct: 10, processingHours: 24, open: null, ...over,
});
const wd = (over: Partial<WithdrawalView> = {}): WithdrawalView => ({
  id: 'w-1', status: 'REQUESTED', grossCents: 10_000, commissionPct: 10, commissionCents: 1_000, netCents: 9_000, method: 'PAYPAL',
  destinationHint: 'pa***@instituto.test', requestedAt: '2026-10-14T10:00:00Z', decidedAt: null, paidAt: null, paidReference: null, rejectReason: null, ...over,
});

interface Call { url: string; method: string; body: unknown }
let calls: Call[];
/** Responde por «MÉTODO ruta» (sin query); el resto: el resumen por defecto o una lista vacía. */
function mockApi(routes: Record<string, () => Response> = {}) {
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input).replace('/bff/', '');
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    const route = routes[`${method} ${url.split('?')[0]}`];
    if (route) return route();
    if (url.startsWith('tenant/withdrawals/summary')) return Response.json(summary());
    return Response.json([]);
  });
}
const writes = () => calls.filter((c) => c.method !== 'GET');
const amount = () => screen.getByLabelText('Importe a retirar (USD)');

describe('WithdrawalsView', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows the balance, the 24 h notice and previews the net with the backend rounding', async () => {
    mockApi();
    const { container } = render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    expect(screen.getByText(usd(10_000))).toBeInTheDocument();
    expect(screen.getByText('El pago no es instantáneo: se procesa en hasta 24 h desde que lo solicitas.')).toBeInTheDocument();
    await userEvent.type(amount(), '100');
    expect(screen.getByText(`Recibirás ${usd(9_000)} (comisión 10 %). Se procesa en hasta 24 h.`)).toBeInTheDocument();
    await userEvent.clear(amount());
    await userEvent.type(amount(), '1.05');   // 10,5 c de comisión → 11
    expect(screen.getByText(`Recibirás ${usd(94)} (comisión 10 %). Se procesa en hasta 24 h.`)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('submits a PayPal request with the amount in cents', async () => {
    mockApi({ 'POST tenant/withdrawals': () => Response.json(wd(), { status: 201 }) });
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    await userEvent.type(amount(), '100');
    await userEvent.type(screen.getByLabelText('Correo de PayPal'), 'pagos@instituto.test');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: 'tenant/withdrawals', method: 'POST',
      body: { amountCents: 10_000, method: 'PAYPAL', destination: { paypalEmail: 'pagos@instituto.test' } } });
    expect(await screen.findByText('Solicitud enviada. Te avisaremos cuando se procese.')).toBeInTheDocument();
  });

  it('masks the account number, normalizes it and does not keep it after sending', async () => {
    mockApi({ 'POST tenant/withdrawals': () => Response.json(wd({ method: 'BANK', destinationHint: '···· 5566' }), { status: 201 }) });
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    await userEvent.type(amount(), '50');
    await userEvent.click(screen.getByRole('radio', { name: 'Transferencia bancaria' }));
    const account = screen.getByLabelText('Número de cuenta');
    expect(account).toHaveAttribute('type', 'password');
    await userEvent.type(screen.getByLabelText('Titular de la cuenta'), 'Instituto Andino');
    await userEvent.type(screen.getByLabelText('Banco'), 'Banco del Pacífico');
    await userEvent.type(screen.getByLabelText('País'), 'ec');
    await userEvent.type(account, '2201 3344-5566');
    await userEvent.type(screen.getByLabelText('Documento del titular'), '1790012345001');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ amountCents: 5_000, method: 'BANK', destination: {
      holderName: 'Instituto Andino', bankName: 'Banco del Pacífico', country: 'EC', accountType: 'SAVINGS', accountNumber: '220133445566', documentId: '1790012345001' } });
    await waitFor(() => expect(screen.queryByDisplayValue('2201 3344-5566')).toBeNull());
  });

  it('validates the amount against the minimum and the available balance before sending', async () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    await userEvent.type(amount(), '10');
    await userEvent.type(screen.getByLabelText('Correo de PayPal'), 'pagos@instituto.test');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    expect(await screen.findByText(`El retiro mínimo es ${usd(2_000)}.`)).toBeInTheDocument();
    await userEvent.clear(amount());
    await userEvent.type(amount(), '150');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    expect(await screen.findByText(`Supera tu saldo disponible (${usd(10_000)}).`)).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('an open request replaces the form, shows only the hint and can be cancelled while REQUESTED', async () => {
    mockApi({ 'POST tenant/withdrawals/w-1/cancel': () => Response.json(wd({ status: 'CANCELLED' })) });
    const { container } = render(<WithdrawalsView initialSummary={summary({ availableCents: 0, open: wd() })} initialHistory={[wd()]} />);
    expect(screen.queryByLabelText('Importe a retirar (USD)')).toBeNull();
    expect(screen.getByText('Solicitud en curso')).toBeInTheDocument();
    expect(screen.getAllByText(/pa\*\*\*@instituto\.test/).length).toBeGreaterThan(0);
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar solicitud' }));
    const dialog = await screen.findByRole('alertdialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar solicitud' }));
    await waitFor(() => expect(writes()).toEqual([{ url: 'tenant/withdrawals/w-1/cancel', method: 'POST', body: {} }]));
  });

  it('an approved request cannot be cancelled from here', () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary({ open: wd({ status: 'APPROVED' }) })} initialHistory={[]} />);
    expect(screen.queryByRole('button', { name: 'Cancelar solicitud' })).toBeNull();
    expect(screen.getByText(/La plataforma aprobó tu retiro/)).toBeInTheDocument();
  });

  it('below the minimum or with a negative balance there is no form', () => {
    mockApi();
    const { unmount } = render(<WithdrawalsView initialSummary={summary({ availableCents: 1_500 })} initialHistory={[]} />);
    expect(screen.getByText(`Necesitas al menos ${usd(2_000)} disponibles para solicitar un retiro.`)).toBeInTheDocument();
    unmount();
    render(<WithdrawalsView initialSummary={summary({ availableCents: -3_000 })} initialHistory={[]} />);
    expect(screen.getByText(/Tu saldo es negativo/)).toBeInTheDocument();
    expect(screen.queryByLabelText('Importe a retirar (USD)')).toBeNull();
  });

  it('the history shows the status, the payment reference and the rejection reason', () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[
      wd({ id: 'w-2', status: 'PAID', paidReference: 'PP-123', paidAt: '2026-10-15T10:00:00Z' }),
      wd({ id: 'w-3', status: 'REJECTED', rejectReason: 'Correo incorrecto' }),
    ]} />);
    expect(screen.getByText('Pagado')).toBeInTheDocument();
    expect(screen.getByText(/Referencia PP-123/)).toBeInTheDocument();
    expect(screen.getByText('Motivo: Correo incorrecto')).toBeInTheDocument();
  });
});

describe('admin.withdrawals messages', () => {
  it('keeps es and en in parity', () => {
    const keys = (o: Record<string, unknown>) => Object.keys(o).sort();
    expect(keys(en.admin.withdrawals)).toEqual(keys(es.admin.withdrawals));
  });
});
```

En `tenant-shell.test.tsx`, junto a `describe('TenantShell billing entry', …)` (usa sus ayudantes `shell`, `me` y `linkNames`):

```tsx
describe('TenantShell withdrawals entry', () => {
  it('shows «Retiros» only with withdrawal:manage and links to /admin/withdrawals', () => {
    const { unmount } = render(shell(me(['billing:manage'])));
    expect(linkNames()).not.toContain('Retiros');
    unmount();
    render(shell(me(['withdrawal:manage'])));
    expect(screen.getByRole('link', { name: 'Retiros', hidden: true })).toHaveAttribute('href', '/admin/withdrawals');
  });
});
```

- [ ] **Step 2: Ver que falla**

Run: `cd frontend && pnpm test -- 'src/app/tenant/(app)/admin/withdrawals' src/components/app/__tests__/tenant-shell.test.tsx`
Expected: FAIL (no existen la vista ni la entrada del menú).

- [ ] **Step 3: Página y vista**

`F/app/tenant/(app)/admin/withdrawals/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { HISTORY_SIZE } from '@/lib/withdrawals/keys';
import type { WithdrawalSummary, WithdrawalView } from '@/lib/withdrawals/types';
import { LazyWithdrawalsView } from './lazy-withdrawals-view';

export default async function WithdrawalsPage() {
  const t = await getTranslations('admin.withdrawals');
  const { data } = await requireCapability('/admin/withdrawals', 'withdrawal:manage', async (access) => {
    const [summary, history] = await Promise.all([
      serverApi<WithdrawalSummary>('/api/tenant/withdrawals/summary', access),
      serverApi<WithdrawalView[]>(`/api/tenant/withdrawals?page=0&size=${HISTORY_SIZE}`, access),
    ]);
    return { summary, history };
  });
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyWithdrawalsView initialSummary={data.summary} initialHistory={data.history} />
    </>
  );
}
```

`F/app/tenant/(app)/admin/withdrawals/lazy-withdrawals-view.tsx`:

```tsx
'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** Formulario (react-hook-form + zod), diálogo y tabla en un chunk aparte para que la ruta quede bajo el presupuesto. */
export const LazyWithdrawalsView = dynamic(() => import('./withdrawals-view').then((m) => m.WithdrawalsView), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="rect" className="h-28" /><Skeleton variant="rect" className="h-64" /><Skeleton variant="rect" className="h-40" />
    </div>
  ),
});
```

`F/app/tenant/(app)/admin/withdrawals/withdrawals-view.tsx`:

```tsx
'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, CardContent, CardDescription, CardHeader, EmptyState, KeyValue, Pagination, Stat,
  Table, TableBody, TableCell, TableHead, TableHeader, TableRow, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useCancelWithdrawal, useWithdrawalHistory, useWithdrawalSummary } from '@/lib/withdrawals/hooks';
import { HISTORY_SIZE } from '@/lib/withdrawals/keys';
import { WITHDRAWAL_STATUS_TONE, type WithdrawalSummary, type WithdrawalView } from '@/lib/withdrawals/types';
import { RequestForm } from './request-form';

export interface WithdrawalsViewProps { initialSummary: WithdrawalSummary; initialHistory: WithdrawalView[] }

/** «Retiros» (spec C §6): saldo, aviso de 24 h, formulario o solicitud abierta e historial. Del destino solo se ve la pista. */
export function WithdrawalsView({ initialSummary, initialHistory }: WithdrawalsViewProps) {
  const t = useTranslations('admin.withdrawals');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const [page, setPage] = useState(0);
  const [confirming, setConfirming] = useState(false);
  const { data: summary = initialSummary } = useWithdrawalSummary(initialSummary);
  const { data: history = [] } = useWithdrawalHistory(page, page === 0 ? initialHistory : undefined);
  const cancel = useCancelWithdrawal();
  const usd = (cents: number) => formatUsd(cents, locale);
  const day = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium' }) : '—');
  const open = summary.open;
  const negative = summary.availableCents < 0;
  const canRequest = !open && summary.availableCents >= summary.minCents;
  const hasMore = history.length >= HISTORY_SIZE;

  const confirmCancel = async () => {
    if (!open) return;
    await cancel.mutateAsync(open.id);
    toast({ title: t('cancelled'), tone: 'success' });
    setConfirming(false);
  };
  const onCancelError = (e: unknown) => {
    setConfirming(false);
    toast({ title: isApiError(e) && e.status === 409 ? t('errCannotCancel') : te('generic'), tone: 'danger' });
  };

  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-2">
        <Stat label={t('available')} value={usd(summary.availableCents)} tone={negative ? 'default' : 'success'} />
        <Stat label={t('pending')} value={usd(summary.pendingCents)} delta={t('pendingHelp')} />
      </div>
      <Alert tone="info">{t('processingNotice', { hours: summary.processingHours })}</Alert>

      {open ? (
        <Card>
          <CardHeader>
            <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('openTitle')}</h2>
            <CardDescription>{open.status === 'REQUESTED' ? t('openBodyREQUESTED') : t('openBodyAPPROVED')}</CardDescription>
          </CardHeader>
          <CardContent className="grid gap-6">
            <KeyValue columns={2} items={[
              { label: t('colStatus'), value: <Badge tone={WITHDRAWAL_STATUS_TONE[open.status]} dot>{t(`status${open.status}`)}</Badge> },
              { label: t('colRequested'), value: day(open.requestedAt) },
              { label: t('colGross'), value: usd(open.grossCents) },
              { label: t('colNet'), value: t('netWithFee', { net: usd(open.netCents), pct: open.commissionPct }) },
              { label: t('colDestination'), value: <span className="font-mono">{t(`method${open.method}`)} · {open.destinationHint}</span> },
            ]} />
            {open.status === 'REQUESTED' ? <div><Button variant="secondary" onClick={() => setConfirming(true)}>{t('cancelRequest')}</Button></div> : null}
          </CardContent>
        </Card>
      ) : canRequest ? (
        <RequestForm summary={summary} />
      ) : (
        <Alert tone={negative ? 'warning' : 'info'}>
          {negative ? t('negativeBalance', { amount: usd(summary.availableCents) }) : t('belowMinimum', { min: usd(summary.minCents) })}
        </Alert>
      )}

      <section aria-labelledby="wd-history" className="grid gap-5">
        <h2 id="wd-history" className="text-lg font-semibold tracking-tight text-fg-primary">{t('historyTitle')}</h2>
        {history.length === 0 && page === 0 ? <EmptyState illustration="empty" title={t('historyEmpty')} /> : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>{t('colRequested')}</TableHead><TableHead>{t('colGross')}</TableHead><TableHead>{t('colCommission')}</TableHead>
                <TableHead>{t('colNet')}</TableHead><TableHead>{t('colDestination')}</TableHead><TableHead>{t('colStatus')}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {history.map((w) => (
                <TableRow key={w.id}>
                  <TableCell>{day(w.requestedAt)}</TableCell>
                  <TableCell className="tabular-nums">{usd(w.grossCents)}</TableCell>
                  <TableCell className="tabular-nums">{usd(w.commissionCents)} <span className="text-xs text-fg-muted">({w.commissionPct} %)</span></TableCell>
                  <TableCell className="tabular-nums">{usd(w.netCents)}</TableCell>
                  <TableCell className="font-mono text-xs">{t(`method${w.method}`)} · {w.destinationHint}</TableCell>
                  <TableCell>
                    <Badge tone={WITHDRAWAL_STATUS_TONE[w.status]} dot>{t(`status${w.status}`)}</Badge>
                    {w.status === 'PAID' && w.paidReference ? <span className="block text-xs text-fg-muted">{t('paidRef', { ref: w.paidReference, date: day(w.paidAt) })}</span> : null}
                    {w.status === 'REJECTED' && w.rejectReason ? <span className="block text-xs text-fg-muted">{t('rejectedBecause', { reason: w.rejectReason })}</span> : null}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
        {page > 0 || hasMore ? (
          <Pagination page={page} size={HISTORY_SIZE} total={page * HISTORY_SIZE + history.length + (hasMore ? 1 : 0)} onPageChange={setPage}
            labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'),
              status: () => t('pageRange', { from: page * HISTORY_SIZE + 1, to: page * HISTORY_SIZE + history.length }) }} />
        ) : null}
      </section>

      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        {open ? (
          <AlertDialogContent title={t('cancelTitle')} description={t('cancelBody', { amount: usd(open.grossCents) })}
            confirmLabel={t('cancelRequest')} cancelLabel={tc('cancel')} onConfirm={confirmCancel} onError={onCancelError} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
```

`F/app/tenant/(app)/admin/withdrawals/request-form.tsx`:

```tsx
'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useMemo } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, Field, Input, PasswordInput, RadioGroup, Select, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { formatUsd } from '@/lib/billing/money';
import { usdToCents } from '@/lib/platform-billing/format';
import { useRequestWithdrawal } from '@/lib/withdrawals/hooks';
import { splitWithdrawal } from '@/lib/withdrawals/math';
import type { BankAccountType, WithdrawalMethod, WithdrawalRequestBody, WithdrawalSummary } from '@/lib/withdrawals/types';

const EMAIL_RE = /^[^\s@<>]+@[^\s@<>]+\.[A-Za-z]{2,}$/;
const ERR = {
  amountInvalid: 'errAmount', emailInvalid: 'errEmail', required: 'errRequired', countryInvalid: 'errCountry', accountInvalid: 'errAccount',
  documentInvalid: 'errDocument',
} as const;
const clean = (account: string) => account.replace(/[\s-]/g, '');

/** Mismas reglas que `Destinations` del backend; el mínimo y el saldo vienen del resumen. */
function schemaFor(minCents: number, availableCents: number) {
  return z.object({
    amount: z.string().check(z.trim()),
    method: z.enum(['PAYPAL', 'BANK']),
    paypalEmail: z.string().check(z.trim(), z.maxLength(254)),
    holderName: z.string().check(z.trim(), z.maxLength(120)),
    bankName: z.string().check(z.trim(), z.maxLength(120)),
    country: z.string().check(z.trim(), z.maxLength(2)),
    accountType: z.enum(['CHECKING', 'SAVINGS']),
    accountNumber: z.string().check(z.trim(), z.maxLength(64)),
    documentId: z.string().check(z.trim(), z.maxLength(40)),
  }).check(
    z.refine((v) => usdToCents(v.amount) !== null, { path: ['amount'], error: 'amountInvalid' }),
    z.refine((v) => { const c = usdToCents(v.amount); return c === null || c >= minCents; }, { path: ['amount'], error: 'belowMin' }),
    z.refine((v) => { const c = usdToCents(v.amount); return c === null || c <= availableCents; }, { path: ['amount'], error: 'aboveAvailable' }),
    z.refine((v) => v.method !== 'PAYPAL' || EMAIL_RE.test(v.paypalEmail), { path: ['paypalEmail'], error: 'emailInvalid' }),
    z.refine((v) => v.method !== 'BANK' || v.holderName.length >= 2, { path: ['holderName'], error: 'required' }),
    z.refine((v) => v.method !== 'BANK' || v.bankName.length >= 2, { path: ['bankName'], error: 'required' }),
    z.refine((v) => v.method !== 'BANK' || /^[A-Za-z]{2}$/.test(v.country), { path: ['country'], error: 'countryInvalid' }),
    z.refine((v) => v.method !== 'BANK' || /^[A-Za-z0-9]{4,34}$/.test(clean(v.accountNumber)), { path: ['accountNumber'], error: 'accountInvalid' }),
    z.refine((v) => v.method !== 'BANK' || /^[A-Za-z0-9.-]{3,40}$/.test(v.documentId), { path: ['documentId'], error: 'documentInvalid' }),
  );
}

const DEFAULTS = {
  amount: '', method: 'PAYPAL' as WithdrawalMethod, paypalEmail: '', holderName: '', bankName: '', country: '',
  accountType: 'SAVINGS' as BankAccountType, accountNumber: '', documentId: '',
};

/** Solicitud de retiro: vista previa de comisión y neto con la regla del backend; el número de cuenta va enmascarado y se borra al enviar. */
export function RequestForm({ summary }: { summary: WithdrawalSummary }) {
  const t = useTranslations('admin.withdrawals');
  const te = useTranslations('errors');
  const locale = useLocale();
  const { toast } = useToast();
  const request = useRequestWithdrawal();
  const usd = (cents: number) => formatUsd(cents, locale);
  const schema = useMemo(() => schemaFor(summary.minCents, summary.availableCents), [summary.minCents, summary.availableCents]);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: DEFAULTS, fallbackError: te('network'),
    mutate: async (v) => {
      const body: WithdrawalRequestBody = {
        amountCents: usdToCents(v.amount)!,
        method: v.method,
        destination: v.method === 'PAYPAL' ? { paypalEmail: v.paypalEmail } : {
          holderName: v.holderName, bankName: v.bankName, country: v.country.toUpperCase(), accountType: v.accountType,
          accountNumber: clean(v.accountNumber), documentId: v.documentId,
        },
      };
      await request.mutateAsync(body);
    },
    onSuccess: () => { form.reset(DEFAULTS); toast({ title: t('requested'), tone: 'success' }); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const msg = (m?: string) => {
    if (m === 'belowMin') return t('errBelowMin', { min: usd(summary.minCents) });
    if (m === 'aboveAvailable') return t('errAboveAvailable', { available: usd(summary.availableCents) });
    return m !== undefined && m in ERR ? t(ERR[m as keyof typeof ERR]) : m;
  };
  const method = watch('method');
  const cents = usdToCents(watch('amount') ?? '');
  const preview = cents !== null && cents > 0 ? splitWithdrawal(cents, summary.commissionPct) : null;

  return (
    <Card>
      <CardHeader>
        <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('formTitle')}</h2>
        <CardDescription>{t('formDescription', { min: usd(summary.minCents), pct: summary.commissionPct })}</CardDescription>
      </CardHeader>
      <CardContent>
        <form onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="wd-amount" label={t('amount')} help={t('amountHelp', { available: usd(summary.availableCents) })} error={msg(errors.amount?.message)}>
            <Input id="wd-amount" inputMode="decimal" autoComplete="off" {...register('amount')} />
          </Field>
          <p aria-live="polite" className="min-h-6 text-sm text-fg-default">
            {preview ? t('preview', { net: usd(preview.netCents), pct: summary.commissionPct, hours: summary.processingHours }) : null}
          </p>
          <div className="grid gap-3">
            <span id="wd-method" className="text-sm font-medium text-fg-primary">{t('method')}</span>
            <RadioGroup aria-labelledby="wd-method" orientation="horizontal" value={method} onValueChange={(v) => setValue('method', v as WithdrawalMethod)}
              options={[{ value: 'PAYPAL', label: t('methodPAYPAL') }, { value: 'BANK', label: t('methodBANK') }]} />
          </div>
          {method === 'PAYPAL' ? (
            <Field htmlFor="wd-paypal" label={t('paypalEmail')} error={msg(errors.paypalEmail?.message)}>
              <Input id="wd-paypal" type="email" autoComplete="email" spellCheck={false} {...register('paypalEmail')} />
            </Field>
          ) : (
            <>
              <Field htmlFor="wd-holder" label={t('holderName')} error={msg(errors.holderName?.message)}>
                <Input id="wd-holder" autoComplete="off" {...register('holderName')} />
              </Field>
              <Field htmlFor="wd-bank" label={t('bankName')} error={msg(errors.bankName?.message)}>
                <Input id="wd-bank" autoComplete="off" {...register('bankName')} />
              </Field>
              <Field htmlFor="wd-country" label={t('country')} help={t('countryHelp')} error={msg(errors.country?.message)}>
                <Input id="wd-country" autoComplete="off" maxLength={2} className="uppercase" {...register('country')} />
              </Field>
              <Field htmlFor="wd-type" label={t('accountType')}>
                <Select id="wd-type" value={watch('accountType')} onValueChange={(v) => setValue('accountType', v as BankAccountType)}
                  options={[{ value: 'SAVINGS', label: t('accountSAVINGS') }, { value: 'CHECKING', label: t('accountCHECKING') }]} />
              </Field>
              <Field htmlFor="wd-account" label={t('accountNumber')} help={t('accountHelp')} error={msg(errors.accountNumber?.message)}>
                <PasswordInput id="wd-account" autoComplete="off" spellCheck={false} showLabel={t('showAccount')} hideLabel={t('hideAccount')} {...register('accountNumber')} />
              </Field>
              <Field htmlFor="wd-doc" label={t('documentId')} error={msg(errors.documentId?.message)}>
                <Input id="wd-doc" autoComplete="off" {...register('documentId')} />
              </Field>
            </>
          )}
          <div><Button type="submit" loading={pending}>{t('submit')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
```

`tenant-shell.tsx`: importar `Wallet` de `lucide-react` y, justo después de la línea de `billing:manage` (o de «Ingresos» si B la añadió, R15):

```tsx
  if (can(me, 'withdrawal:manage')) institution.push({ href: '/admin/withdrawals', label: t('withdrawals'), icon: Wallet });
```

- [ ] **Step 4: Textos**

`es.json`: `nav.withdrawals: "Retiros"` y, dentro de `admin`, `"withdrawals"`:

```json
{
  "title": "Retiros",
  "description": "Retira el saldo disponible de tus ventas a PayPal o a una cuenta bancaria.",
  "available": "Saldo disponible",
  "pending": "Pendiente",
  "pendingHelp": "Cobros recientes que aún no se pueden retirar.",
  "processingNotice": "El pago no es instantáneo: se procesa en hasta {hours} h desde que lo solicitas.",
  "openTitle": "Solicitud en curso",
  "openBodyREQUESTED": "La plataforma revisará tu solicitud. Puedes cancelarla mientras no esté aprobada.",
  "openBodyAPPROVED": "La plataforma aprobó tu retiro y lo está pagando. Te avisaremos con la referencia del pago.",
  "cancelRequest": "Cancelar solicitud",
  "cancelTitle": "¿Cancelar la solicitud de retiro?",
  "cancelBody": "{amount} volverán a tu saldo disponible.",
  "cancelled": "Solicitud cancelada. El importe volvió a tu saldo.",
  "errCannotCancel": "La solicitud ya no se puede cancelar: la plataforma la está procesando.",
  "belowMinimum": "Necesitas al menos {min} disponibles para solicitar un retiro.",
  "negativeBalance": "Tu saldo es negativo ({amount}) por reembolsos posteriores a un retiro. Podrás retirar cuando vuelva a ser positivo.",
  "formTitle": "Solicitar un retiro",
  "formDescription": "Mínimo {min}. La plataforma retiene una comisión del {pct} % del importe retirado.",
  "amount": "Importe a retirar (USD)",
  "amountHelp": "Disponible: {available}.",
  "preview": "Recibirás {net} (comisión {pct} %). Se procesa en hasta {hours} h.",
  "method": "Método de cobro",
  "methodPAYPAL": "PayPal",
  "methodBANK": "Transferencia bancaria",
  "paypalEmail": "Correo de PayPal",
  "holderName": "Titular de la cuenta",
  "bankName": "Banco",
  "country": "País",
  "countryHelp": "Código de dos letras, por ejemplo EC.",
  "accountType": "Tipo de cuenta",
  "accountSAVINGS": "Ahorros",
  "accountCHECKING": "Corriente",
  "accountNumber": "Número de cuenta",
  "accountHelp": "Se guarda cifrado. Después solo verás los últimos 4 dígitos.",
  "showAccount": "Mostrar número de cuenta",
  "hideAccount": "Ocultar número de cuenta",
  "documentId": "Documento del titular",
  "submit": "Solicitar retiro",
  "requested": "Solicitud enviada. Te avisaremos cuando se procese.",
  "historyTitle": "Historial",
  "historyEmpty": "Aún no has solicitado retiros.",
  "colRequested": "Fecha",
  "colGross": "Importe",
  "colCommission": "Comisión",
  "colNet": "Recibes",
  "colDestination": "Destino",
  "colStatus": "Estado",
  "netWithFee": "{net} (comisión {pct} %)",
  "statusREQUESTED": "Solicitado",
  "statusAPPROVED": "Aprobado",
  "statusPAID": "Pagado",
  "statusREJECTED": "Rechazado",
  "statusCANCELLED": "Cancelado",
  "paidRef": "Referencia {ref} · {date}",
  "rejectedBecause": "Motivo: {reason}",
  "pageRange": "{from}–{to}",
  "errAmount": "Indica un importe en USD con hasta dos decimales.",
  "errBelowMin": "El retiro mínimo es {min}.",
  "errAboveAvailable": "Supera tu saldo disponible ({available}).",
  "errEmail": "Escribe un correo válido.",
  "errRequired": "Este campo es obligatorio.",
  "errCountry": "Usa el código de dos letras del país.",
  "errAccount": "Entre 4 y 34 letras o números (los espacios y guiones se quitan).",
  "errDocument": "Entre 3 y 40 letras, números, puntos o guiones."
}
```

`en.json`: `nav.withdrawals: "Withdrawals"` y `admin.withdrawals` con las mismas claves:

```json
{
  "title": "Withdrawals",
  "description": "Withdraw the available balance from your sales to PayPal or a bank account.",
  "available": "Available balance",
  "pending": "Pending",
  "pendingHelp": "Recent payments that cannot be withdrawn yet.",
  "processingNotice": "Payouts are not instant: they are processed within {hours} h of your request.",
  "openTitle": "Request in progress",
  "openBodyREQUESTED": "The platform will review your request. You can cancel it until it is approved.",
  "openBodyAPPROVED": "The platform approved your withdrawal and is paying it. We will notify you with the payment reference.",
  "cancelRequest": "Cancel request",
  "cancelTitle": "Cancel the withdrawal request?",
  "cancelBody": "{amount} will go back to your available balance.",
  "cancelled": "Request cancelled. The amount is back in your balance.",
  "errCannotCancel": "The request can no longer be cancelled: the platform is processing it.",
  "belowMinimum": "You need at least {min} available to request a withdrawal.",
  "negativeBalance": "Your balance is negative ({amount}) because of refunds after a withdrawal. You can withdraw again once it is positive.",
  "formTitle": "Request a withdrawal",
  "formDescription": "Minimum {min}. The platform keeps a {pct} % fee on the amount withdrawn.",
  "amount": "Amount to withdraw (USD)",
  "amountHelp": "Available: {available}.",
  "preview": "You will receive {net} ({pct} % fee). Processed within {hours} h.",
  "method": "Payout method",
  "methodPAYPAL": "PayPal",
  "methodBANK": "Bank transfer",
  "paypalEmail": "PayPal email",
  "holderName": "Account holder",
  "bankName": "Bank",
  "country": "Country",
  "countryHelp": "Two-letter code, for example EC.",
  "accountType": "Account type",
  "accountSAVINGS": "Savings",
  "accountCHECKING": "Checking",
  "accountNumber": "Account number",
  "accountHelp": "Stored encrypted. Afterwards you will only see the last 4 digits.",
  "showAccount": "Show account number",
  "hideAccount": "Hide account number",
  "documentId": "Holder ID document",
  "submit": "Request withdrawal",
  "requested": "Request sent. We will let you know when it is processed.",
  "historyTitle": "History",
  "historyEmpty": "You have not requested any withdrawals yet.",
  "colRequested": "Date",
  "colGross": "Amount",
  "colCommission": "Fee",
  "colNet": "You receive",
  "colDestination": "Destination",
  "colStatus": "Status",
  "netWithFee": "{net} ({pct} % fee)",
  "statusREQUESTED": "Requested",
  "statusAPPROVED": "Approved",
  "statusPAID": "Paid",
  "statusREJECTED": "Rejected",
  "statusCANCELLED": "Cancelled",
  "paidRef": "Reference {ref} · {date}",
  "rejectedBecause": "Reason: {reason}",
  "pageRange": "{from}–{to}",
  "errAmount": "Enter an amount in USD with up to two decimals.",
  "errBelowMin": "The minimum withdrawal is {min}.",
  "errAboveAvailable": "It exceeds your available balance ({available}).",
  "errEmail": "Enter a valid email address.",
  "errRequired": "This field is required.",
  "errCountry": "Use the two-letter country code.",
  "errAccount": "Between 4 and 34 letters or digits (spaces and dashes are removed).",
  "errDocument": "Between 3 and 40 letters, digits, dots or dashes."
}
```

- [ ] **Step 5: Ejecutar**

Run: `cd frontend && pnpm test -- 'src/app/tenant/(app)/admin/withdrawals' src/components/app && pnpm typecheck && pnpm lint && pnpm build`
Expected: PASS; `/tenant/admin/withdrawals` ≤ 300 KB en el informe de `check-bundle.mjs`.

- [ ] **Step 6: Commit**

```bash
git add 'frontend/src/app/tenant/(app)/admin/withdrawals' frontend/src/components/app frontend/messages
git commit -m "feat(frontend): «Retiros» de la institución con saldo, vista previa de comisión, aviso de 24 h, solicitud, cancelación e historial

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 12: Frontend: portal «Retiros» (cola, detalle con datos para pagar y acciones, píldora del menú)

**Files:**
- Create: `F/app/platform/console/billing/withdrawals/{page,withdrawals-queue}.tsx`, `F/app/platform/console/billing/withdrawals/withdrawals-queue.test.tsx`
- Create: `F/app/platform/console/billing/withdrawals/[id]/{page,lazy-withdrawal-detail,withdrawal-detail}.tsx`, `F/app/platform/console/billing/withdrawals/[id]/withdrawal-detail.test.tsx`
- Modify: `F/components/app/platform-shell.tsx` (entrada «Retiros» con píldora), `F/components/app/__tests__/platform-shell.test.tsx`
- Modify: `frontend/messages/es.json`, `en.json` (`platformWithdrawals.*`, `nav.billingWithdrawals`)

**Interfaces:**
- Consumes: Tarea 10 (`lib/platform-withdrawals/*`, `WITHDRAWAL_STATUSES`, `WITHDRAWAL_STATUS_TONE`); `BillingPager` (`../billing-pager`); `PAGE_SIZE`, `pageOf`, `qs`; `requireSession`, `serverApi`, `serverApiOrNull`; `useNavigate`.
- Produces: rutas `/console/billing/withdrawals` (`?status=REQUESTED|APPROVED|PAID|REJECTED|CANCELLED|ALL`, por defecto `REQUESTED`; `?page`) y `/console/billing/withdrawals/{id}`; `WithdrawalsQueue({ initialRows, initialCounts, status, page })`; `WithdrawalDetail({ id, initial })`.
- Regla: los enlaces al detalle llevan `prefetch={false}` (abrirlo descifra y audita); el detalle no se vuelve a pedir tras una acción (se actualiza la fila en caché).

- [ ] **Step 1: Pruebas**

`F/app/platform/console/billing/withdrawals/withdrawals-queue.test.tsx`:

```tsx
import { useRouter } from 'next/navigation';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import type { PlatformWithdrawalRow } from '@/lib/platform-withdrawals/types';
import es from '../../../../../../messages/es.json';
import en from '../../../../../../messages/en.json';
import { WithdrawalsQueue } from './withdrawals-queue';

const row = (over: Partial<PlatformWithdrawalRow> = {}): PlatformWithdrawalRow => ({
  id: 'w-1', status: 'REQUESTED', grossCents: 10_000, commissionPct: 10, commissionCents: 1_000, netCents: 9_000, method: 'BANK', destinationHint: '···· 5566',
  requestedAt: '2026-10-14T10:00:00Z', decidedAt: null, paidAt: null, paidReference: null, rejectReason: null,
  tenantId: 't-1', tenantSlug: 'instituto-a', tenantName: 'Instituto A', tenantAvailableCents: 0, ...over,
});
const ROWS = [row(), row({ id: 'w-2', tenantId: 't-2', tenantSlug: 'colegio-b', tenantName: 'Colegio B', tenantAvailableCents: -3_000 })];

describe('WithdrawalsQueue', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) =>
      (String(input).includes('withdrawals/counts') ? Response.json({ requested: 2, approved: 1 }) : Response.json(ROWS)));
  });

  it('shows the counters and the rows without destination data, flagging a negative balance', async () => {
    const { container } = render(<WithdrawalsQueue initialRows={ROWS} initialCounts={{ requested: 2, approved: 1 }} status="REQUESTED" page={0} />);
    expect(screen.getByText('Por revisar')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Instituto A' })).toHaveAttribute('href', '/console/billing/withdrawals/w-1');
    const b = screen.getByRole('row', { name: /Colegio B/ });
    expect(within(b).getByText('Negativo')).toBeInTheDocument();
    expect(screen.queryByText('220133445566')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('the status filter rewrites the URL (REQUESTED is the default and is omitted)', async () => {
    render(<WithdrawalsQueue initialRows={ROWS} initialCounts={{ requested: 2, approved: 1 }} status="REQUESTED" page={0} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Aprobada' }));
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?status=APPROVED');
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Todas' }));
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?status=ALL');
  });
});

describe('platformWithdrawals messages', () => {
  it('keeps es and en in parity', () => {
    const keys = (o: Record<string, unknown>) => Object.keys(o).sort();
    expect(keys(en.platformWithdrawals)).toEqual(keys(es.platformWithdrawals));
  });
});
```

`F/app/platform/console/billing/withdrawals/[id]/withdrawal-detail.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { formatUsd } from '@/lib/billing/money';
import type { PlatformWithdrawalDetail, PlatformWithdrawalRow } from '@/lib/platform-withdrawals/types';
import { WithdrawalDetail } from './withdrawal-detail';

const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
const row = (over: Partial<PlatformWithdrawalRow> = {}): PlatformWithdrawalRow => ({
  id: 'w-1', status: 'REQUESTED', grossCents: 10_000, commissionPct: 10, commissionCents: 1_000, netCents: 9_000, method: 'BANK', destinationHint: '···· 5566',
  requestedAt: '2026-10-14T10:00:00Z', decidedAt: null, paidAt: null, paidReference: null, rejectReason: null,
  tenantId: 't-1', tenantSlug: 'instituto-a', tenantName: 'Instituto A', tenantAvailableCents: 0, ...over,
});
const detail = (over: Partial<PlatformWithdrawalDetail> = {}): PlatformWithdrawalDetail => ({
  withdrawal: row(),
  destination: { method: 'BANK', paypalEmail: null, holderName: 'Instituto Andino', bankName: 'Banco del Pacífico', country: 'EC', accountType: 'SAVINGS',
    accountNumber: '220133445566', documentId: '1790012345001' },
  tenantPendingCents: 0,
  events: [{ action: 'REQUESTED', actorKind: 'TENANT_USER', actorId: 'u-1', at: '2026-10-14T10:00:00Z', detail: null }],
  ...over,
});

interface Call { url: string; method: string; body: unknown }
let calls: Call[];
function mockApi(routes: Record<string, () => Response>) {
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input).replace('/bff/', '');
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    const route = routes[`${method} ${url.split('?')[0]}`];
    return route ? route() : Response.json([]);
  });
}
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });
const detailGets = () => calls.filter((c) => c.method === 'GET' && c.url === 'platform/withdrawals/w-1');

describe('WithdrawalDetail', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows the data to pay with copy buttons and warns that opening it is audited', async () => {
    mockApi({});
    const { container } = render(<WithdrawalDetail id="w-1" initial={detail()} />);
    expect(screen.getByText('220133445566')).toBeInTheDocument();
    expect(screen.getByText('1790012345001')).toBeInTheDocument();
    expect(screen.getByText('Datos sensibles: cada vez que se abre esta página queda registrado en la auditoría.')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Copiar' })).toHaveLength(2);
    expect(screen.getByRole('link', { name: 'Libro mayor de Instituto A' })).toHaveAttribute('href', '/console/billing/ledger/t-1');
    expect(screen.getByText(usd(9_000))).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('approves a requested withdrawal and updates it without asking for the detail again', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/approve': () => Response.json(row({ status: 'APPROVED' })) });
    render(<WithdrawalDetail id="w-1" initial={detail()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Aprobar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Aprobar' }));
    expect(await screen.findByRole('button', { name: 'Marcar pagado' })).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST')).toEqual([{ url: 'platform/withdrawals/w-1/approve', method: 'POST', body: {} }]);
    expect(detailGets()).toHaveLength(0);
  });

  it('marks an approved withdrawal as paid with a required reference', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/paid': () => Response.json(row({ status: 'PAID', paidReference: 'PP-123', paidAt: '2026-10-15T10:00:00Z' })) });
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'APPROVED' }) })} />);
    await userEvent.click(screen.getByRole('button', { name: 'Marcar pagado' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    expect(await within(dialog).findByText('Este campo es obligatorio.')).toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText('Referencia del pago'), 'PP-123');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    await waitFor(() => expect(calls.filter((c) => c.method === 'POST')).toEqual([{ url: 'platform/withdrawals/w-1/paid', method: 'POST', body: { reference: 'PP-123' } }]));
    expect(await screen.findByText(/con la referencia PP-123/)).toBeInTheDocument();
  });

  it('a reference already used elsewhere is explained', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/paid': () => problem(409, 'CONFLICT') });
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'APPROVED' }) })} />);
    await userEvent.click(screen.getByRole('button', { name: 'Marcar pagado' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Referencia del pago'), 'PP-1');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    expect(await screen.findByText('Esa referencia ya se registró en otro retiro.')).toBeInTheDocument();
  });

  it('rejects with a reason', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/reject': () => Response.json(row({ status: 'REJECTED', rejectReason: 'Cuenta no coincide' })) });
    render(<WithdrawalDetail id="w-1" initial={detail()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Rechazar' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Cuenta no coincide');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Rechazar' }));
    await waitFor(() => expect(calls.filter((c) => c.method === 'POST')).toEqual([{ url: 'platform/withdrawals/w-1/reject', method: 'POST', body: { reason: 'Cuenta no coincide' } }]));
    expect(await screen.findByText('Rechazado: Cuenta no coincide')).toBeInTheDocument();
  });

  it('flags a negative balance and shows no actions on a closed withdrawal', () => {
    mockApi({});
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'PAID', paidReference: 'PP-9', paidAt: '2026-10-15T10:00:00Z', tenantAvailableCents: -3_000 }) })} />);
    expect(screen.getByText(/saldo de la institución es negativo/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Aprobar' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Rechazar' })).toBeNull();
  });
});
```

En `platform-shell.test.tsx`: en «has a collapsible Cobros group…», añadir `expect(href('Retiros')).toBe('/console/billing/withdrawals');` (con `fetch` → 204 no hay píldora y el nombre es exacto), y el caso:

```tsx
  it('shows the requested withdrawals as a pill on «Retiros»', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) =>
      (String(input).includes('platform/withdrawals/counts') ? Response.json({ requested: 3, approved: 1 }) : new Response(null, { status: 204 })));
    render(<PlatformShell me={me}><p>Contenido</p></PlatformShell>);
    await userEvent.click(screen.getAllByRole('button', { name: 'Cobros' })[0]!);
    await waitFor(() => expect(screen.getAllByRole('link', { name: /^Retiros/ })[0]).toHaveTextContent('3'));
  });
```

- [ ] **Step 2: Ver que fallan**

Run: `cd frontend && pnpm test -- src/app/platform/console/billing/withdrawals src/components/app/__tests__/platform-shell.test.tsx`
Expected: FAIL.

- [ ] **Step 3: Cola**

`F/app/platform/console/billing/withdrawals/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApi } from '@/lib/auth/server';
import { PAGE_SIZE, pageOf, qs } from '@/lib/platform-billing/query';
import type { PlatformWithdrawalRow, WithdrawalCounts } from '@/lib/platform-withdrawals/types';
import { WITHDRAWAL_STATUSES, type WithdrawalStatus } from '@/lib/withdrawals/types';
import { WithdrawalsQueue, type QueueFilter } from './withdrawals-queue';

/** Sin `?status` la cola muestra las solicitadas (lo que hay que revisar); `?status=ALL`, todas. */
export default async function WithdrawalsQueuePage({ searchParams }: { searchParams: Promise<{ status?: string; page?: string }> }) {
  const t = await getTranslations('platformWithdrawals');
  const sp = await searchParams;
  const filter: QueueFilter = sp.status === 'ALL' ? 'ALL'
    : (WITHDRAWAL_STATUSES as readonly string[]).includes(sp.status ?? '') ? (sp.status as WithdrawalStatus) : 'REQUESTED';
  const page = pageOf(sp.page);
  const next = `/console/billing/withdrawals${qs({ status: filter === 'REQUESTED' ? undefined : filter, page: page || undefined })}`;
  const { data: [rows, counts] } = await requireSession(next, (access) => Promise.all([
    serverApi<PlatformWithdrawalRow[]>(`/api/platform/withdrawals${qs({ status: filter === 'ALL' ? undefined : filter, page, size: PAGE_SIZE })}`, access),
    serverApi<WithdrawalCounts>('/api/platform/withdrawals/counts', access),
  ]));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <WithdrawalsQueue initialRows={rows} initialCounts={counts} status={filter} page={page} />
    </>
  );
}
```

`F/app/platform/console/billing/withdrawals/withdrawals-queue.tsx`:

```tsx
'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { usePathname } from 'next/navigation';
import { Badge, EmptyState, Field, Link, Select, Stat, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { formatUsd } from '@/lib/billing/money';
import { useNavigate } from '@/lib/nav/use-navigate';
import { PAGE_SIZE, qs } from '@/lib/platform-billing/query';
import { useWithdrawalCounts, useWithdrawalQueue } from '@/lib/platform-withdrawals/hooks';
import type { PlatformWithdrawalRow, WithdrawalCounts } from '@/lib/platform-withdrawals/types';
import { WITHDRAWAL_STATUSES, WITHDRAWAL_STATUS_TONE, type WithdrawalStatus } from '@/lib/withdrawals/types';
import { BillingPager } from '../billing-pager';

export type QueueFilter = WithdrawalStatus | 'ALL';

export interface WithdrawalsQueueProps { initialRows: PlatformWithdrawalRow[]; initialCounts: WithdrawalCounts; status: QueueFilter; page: number }

/** Cola del portal (spec C §6). Las abiertas salen de la más antigua a la más nueva; la lista nunca trae el destino. */
export function WithdrawalsQueue({ initialRows, initialCounts, status, page }: WithdrawalsQueueProps) {
  const t = useTranslations('platformWithdrawals');
  const f = useFormatter();
  const locale = useLocale();
  const navigate = useNavigate();
  const pathname = usePathname();
  const { data: rows = initialRows } = useWithdrawalQueue({ status: status === 'ALL' ? undefined : status, page, size: PAGE_SIZE }, initialRows);
  const { data: counts = initialCounts } = useWithdrawalCounts(initialCounts);
  const usd = (cents: number) => formatUsd(cents, locale);
  const go = (next: Partial<{ status: QueueFilter; page: number }>) => {
    const n = { status, page: 0, ...next };
    navigate.replace(`${pathname}${qs({ status: n.status === 'REQUESTED' ? undefined : n.status, page: n.page || undefined })}`);
  };

  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-2 lg:max-w-2xl">
        <Stat label={t('countRequested')} value={f.number(counts.requested)} />
        <Stat label={t('countApproved')} value={f.number(counts.approved)} />
      </div>
      <Field htmlFor="wq-status" label={t('filterStatus')} className="max-w-xs">
        <Select id="wq-status" value={status} onValueChange={(v) => go({ status: v as QueueFilter })}
          options={[...WITHDRAWAL_STATUSES.map((s) => ({ value: s, label: t(`status${s}`) })), { value: 'ALL', label: t('statusALL') }]} />
      </Field>
      {rows.length === 0 ? <EmptyState illustration={status === 'REQUESTED' ? 'empty' : 'search'} title={t('empty')} /> : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{t('colRequested')}</TableHead><TableHead>{t('colTenant')}</TableHead><TableHead>{t('colGross')}</TableHead>
              <TableHead>{t('colNet')}</TableHead><TableHead>{t('colDestination')}</TableHead><TableHead>{t('colStatus')}</TableHead>
              <TableHead>{t('colBalance')}</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {rows.map((w) => (
              <TableRow key={w.id}>
                <TableCell>{f.dateTime(new Date(w.requestedAt), { dateStyle: 'medium', timeStyle: 'short' })}</TableCell>
                <TableCell>
                  {/* Sin prefetch: abrir el detalle descifra el destino y deja una entrada de auditoría */}
                  <Link href={`/console/billing/withdrawals/${w.id}`} prefetch={false}>{w.tenantName ?? w.tenantSlug ?? w.tenantId}</Link>
                  <span className="block font-mono text-xs text-fg-muted">{w.tenantSlug}</span>
                </TableCell>
                <TableCell className="tabular-nums">{usd(w.grossCents)}</TableCell>
                <TableCell className="tabular-nums">{usd(w.netCents)}</TableCell>
                <TableCell className="font-mono text-xs">{t(`method${w.method}`)} · {w.destinationHint}</TableCell>
                <TableCell><Badge tone={WITHDRAWAL_STATUS_TONE[w.status]} dot>{t(`status${w.status}`)}</Badge></TableCell>
                <TableCell className="tabular-nums">
                  {usd(w.tenantAvailableCents)}
                  {w.tenantAvailableCents < 0 ? <Badge tone="danger" size="sm" className="ml-2">{t('negative')}</Badge> : null}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      <BillingPager page={page} count={rows.length} size={PAGE_SIZE} onPageChange={(p) => go({ page: p })} />
    </div>
  );
}
```

- [ ] **Step 4: Detalle**

`F/app/platform/console/billing/withdrawals/[id]/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import type { PlatformWithdrawalDetail } from '@/lib/platform-withdrawals/types';
import { LazyWithdrawalDetail } from './lazy-withdrawal-detail';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Cada carga de esta página descifra el destino y queda en la auditoría (`withdrawal.destination.read`). */
export default async function WithdrawalDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  if (!UUID.test(id)) notFound();
  const t = await getTranslations('platformWithdrawals');
  const { data } = await requireSession(`/console/billing/withdrawals/${id}`,
    (access) => serverApiOrNull<PlatformWithdrawalDetail>(`/api/platform/withdrawals/${id}`, access));
  if (!data) notFound();
  return (
    <>
      <PageHeader title={t('detailTitle')} description={t('detailDescription')} />
      <LazyWithdrawalDetail id={id} initial={data} />
    </>
  );
}
```

`F/app/platform/console/billing/withdrawals/[id]/lazy-withdrawal-detail.tsx`:

```tsx
'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

export const LazyWithdrawalDetail = dynamic(() => import('./withdrawal-detail').then((m) => m.WithdrawalDetail), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="rect" className="h-28" /><Skeleton variant="rect" className="h-56" /><Skeleton variant="rect" className="h-32" />
    </div>
  ),
});
```

`F/app/platform/console/billing/withdrawals/[id]/withdrawal-detail.tsx`:

```tsx
'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, CardContent, CardDescription, CardHeader, CopyField, Dialog, DialogContent, DialogFooter,
  Field, Input, KeyValue, Link, Stat, Textarea, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useApproveWithdrawal, useMarkWithdrawalPaid, useRejectWithdrawal, useWithdrawalDetail } from '@/lib/platform-withdrawals/hooks';
import type { PlatformWithdrawalDetail } from '@/lib/platform-withdrawals/types';
import { WITHDRAWAL_STATUS_TONE } from '@/lib/withdrawals/types';

export interface WithdrawalDetailProps { id: string; initial: PlatformWithdrawalDetail }

type Action = 'approve' | 'reject' | 'paid';

/** Detalle de un retiro (spec C §6): datos para pagar (lectura auditada), saldo de la institución, acciones e historial. */
export function WithdrawalDetail({ id, initial }: WithdrawalDetailProps) {
  const t = useTranslations('platformWithdrawals');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const { data = initial } = useWithdrawalDetail(id, initial);
  const approve = useApproveWithdrawal(id);
  const reject = useRejectWithdrawal(id);
  const paid = useMarkWithdrawalPaid(id);
  const [action, setAction] = useState<Action | null>(null);
  const [text, setText] = useState('');
  const [textError, setTextError] = useState<string | null>(null);
  const w = data.withdrawal;
  const d = data.destination;
  const usd = (cents: number) => formatUsd(cents, locale);
  const when = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' }) : '—');
  const close = () => { setAction(null); setText(''); setTextError(null); };
  const failed = (e: unknown) => {
    const title = !isApiError(e) ? te('generic')
      : e.status === 409 ? (e.code === 'CONFLICT' ? t('errReferenceTaken') : t('errState'))
        : e.message || te('generic');
    toast({ title, tone: 'danger' });
  };
  const submitText = async () => {
    const value = text.trim();
    if (!value) { setTextError(t('errRequired')); return; }
    try {
      if (action === 'reject') {
        await reject.mutateAsync(value);
        toast({ title: t('rejected'), tone: 'success' });
      } else {
        await paid.mutateAsync(value);
        toast({ title: t('paid'), tone: 'success' });
      }
      close();
    } catch (e) {
      failed(e);
    }
  };
  const confirmApprove = async () => {
    await approve.mutateAsync();
    toast({ title: t('approved'), tone: 'success' });
    close();
  };
  const copy = { copyLabel: t('copy'), copiedLabel: t('copied') };

  return (
    <div className="grid gap-7">
      <div className="flex flex-wrap items-center gap-4">
        <Badge tone={WITHDRAWAL_STATUS_TONE[w.status]} dot>{t(`status${w.status}`)}</Badge>
        <span className="text-sm text-fg-muted">{t('requestedOn', { date: when(w.requestedAt) })}</span>
        <Link href={`/console/billing/ledger/${w.tenantId}`}>{t('viewLedger', { tenant: w.tenantName ?? w.tenantSlug ?? '' })}</Link>
      </div>
      <div className="grid gap-6 sm:grid-cols-3">
        <Stat label={t('colGross')} value={usd(w.grossCents)} />
        <Stat label={t('commissionLabel', { pct: w.commissionPct })} value={usd(w.commissionCents)} />
        <Stat label={t('colNet')} value={usd(w.netCents)} tone="accent" />
      </div>
      {w.tenantAvailableCents < 0 ? <Alert tone="warning">{t('negativeBalance', { amount: usd(w.tenantAvailableCents) })}</Alert> : null}

      <Card>
        <CardHeader>
          <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('destinationTitle', { method: t(`method${d.method}`) })}</h2>
          <CardDescription>{t('destinationAudited')}</CardDescription>
        </CardHeader>
        <CardContent className="grid gap-6">
          {d.method === 'PAYPAL' ? (
            <CopyField label={t('paypalEmail')} value={d.paypalEmail ?? ''} {...copy} />
          ) : (
            <>
              <KeyValue columns={2} items={[
                { label: t('holderName'), value: d.holderName ?? '—' },
                { label: t('bankName'), value: d.bankName ?? '—' },
                { label: t('country'), value: d.country ?? '—' },
                { label: t('accountType'), value: d.accountType ? t(`account${d.accountType}`) : '—' },
              ]} />
              <CopyField label={t('accountNumber')} value={d.accountNumber ?? ''} {...copy} />
              <CopyField label={t('documentId')} value={d.documentId ?? ''} {...copy} />
            </>
          )}
        </CardContent>
      </Card>

      {w.status === 'PAID' ? <Alert tone="success">{t('paidWith', { ref: w.paidReference ?? '', date: when(w.paidAt) })}</Alert> : null}
      {w.status === 'REJECTED' ? <Alert tone="info">{t('rejectedWith', { reason: w.rejectReason ?? '' })}</Alert> : null}
      {w.status === 'REQUESTED' || w.status === 'APPROVED' ? (
        <div className="flex flex-wrap gap-4">
          {w.status === 'REQUESTED' ? <Button onClick={() => setAction('approve')}>{t('approve')}</Button> : null}
          {w.status === 'APPROVED' ? <Button onClick={() => setAction('paid')}>{t('markPaid')}</Button> : null}
          <Button variant="secondary" onClick={() => setAction('reject')}>{t('reject')}</Button>
        </div>
      ) : null}

      <section aria-labelledby="wd-events" className="grid gap-4">
        <h2 id="wd-events" className="text-lg font-semibold tracking-tight text-fg-primary">{t('eventsTitle')}</h2>
        <ol className="grid gap-3 text-sm">
          {data.events.map((e) => (
            <li key={`${e.action}-${e.at}`}>
              <span className="font-medium text-fg-primary">{t(`event${e.action}`)}</span>{' '}
              <span className="text-fg-muted">· {t(e.actorKind === 'TENANT_USER' ? 'byTenant' : 'byPlatform')} · {when(e.at)}</span>
              {e.detail ? <span className="block text-fg-default">{e.detail}</span> : null}
            </li>
          ))}
        </ol>
      </section>

      <AlertDialog open={action === 'approve'} onOpenChange={(o) => { if (!o) close(); }}>
        <AlertDialogContent title={t('approveTitle')} description={t('approveBody', { net: usd(w.netCents) })} confirmLabel={t('approve')}
          cancelLabel={tc('cancel')} onConfirm={confirmApprove} onError={(e) => { close(); failed(e); }} />
      </AlertDialog>
      <Dialog open={action === 'reject' || action === 'paid'} onOpenChange={(o) => { if (!o) close(); }}>
        <DialogContent title={action === 'reject' ? t('rejectTitle') : t('paidTitle')}
          description={action === 'reject' ? t('rejectBody', { amount: usd(w.grossCents) }) : t('paidBody', { net: usd(w.netCents) })}>
          <form noValidate onSubmit={(ev) => { ev.preventDefault(); void submitText(); }} className="grid gap-6">
            {action === 'reject' ? (
              <Field htmlFor="wd-reason" label={t('reason')} error={textError ?? undefined}>
                <Textarea id="wd-reason" maxLength={500} value={text} onChange={(ev) => setText(ev.target.value)} />
              </Field>
            ) : (
              <Field htmlFor="wd-reference" label={t('reference')} help={t('referenceHelp')} error={textError ?? undefined}>
                <Input id="wd-reference" maxLength={120} autoComplete="off" value={text} onChange={(ev) => setText(ev.target.value)} />
              </Field>
            )}
            <DialogFooter className="mt-0">
              <Button variant="secondary" onClick={close}>{tc('cancel')}</Button>
              <Button type="submit" loading={reject.isPending || paid.isPending}>{action === 'reject' ? t('reject') : t('markPaid')}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </div>
  );
}
```

`platform-shell.tsx`: importar `Banknote` de `lucide-react` y `useWithdrawalCounts` de `@/lib/platform-withdrawals/hooks`; en `PlatformShellContent`, antes de `nav`:

```tsx
  // Contador del portal (spec C §7, R14): solicitudes por revisar; si la petición falla no hay píldora.
  const { data: counts } = useWithdrawalCounts();
  const pendingWithdrawals = counts?.requested ?? 0;
```

y en el grupo «Cobros», después de «Pagos»:

```tsx
        { href: '/console/billing/withdrawals', label: t('billingWithdrawals'), icon: Banknote, pill: pendingWithdrawals > 0 ? String(pendingWithdrawals) : undefined },
```

- [ ] **Step 5: Textos**

`nav.billingWithdrawals`: `"Retiros"` / `"Withdrawals"`. `platformWithdrawals` (es):

```json
{
  "title": "Retiros",
  "description": "Solicitudes de retiro de las instituciones. Se pagan a mano fuera de la plataforma y se marcan pagadas con su referencia.",
  "countRequested": "Por revisar",
  "countApproved": "Aprobadas sin pagar",
  "filterStatus": "Estado",
  "statusALL": "Todas",
  "statusREQUESTED": "Solicitada",
  "statusAPPROVED": "Aprobada",
  "statusPAID": "Pagada",
  "statusREJECTED": "Rechazada",
  "statusCANCELLED": "Cancelada",
  "empty": "No hay retiros con ese estado.",
  "colRequested": "Solicitada",
  "colTenant": "Institución",
  "colGross": "Importe",
  "colNet": "A pagar",
  "colDestination": "Destino",
  "colStatus": "Estado",
  "colBalance": "Saldo de la institución",
  "negative": "Negativo",
  "methodPAYPAL": "PayPal",
  "methodBANK": "Transferencia",
  "detailTitle": "Retiro",
  "detailDescription": "Revisa los datos, paga fuera de la plataforma y marca el retiro como pagado con la referencia.",
  "requestedOn": "Solicitado el {date}",
  "viewLedger": "Libro mayor de {tenant}",
  "commissionLabel": "Comisión ({pct} %)",
  "negativeBalance": "El saldo de la institución es negativo ({amount}) por reembolsos posteriores. Revísalo antes de aprobar.",
  "destinationTitle": "Datos para pagar · {method}",
  "destinationAudited": "Datos sensibles: cada vez que se abre esta página queda registrado en la auditoría.",
  "paypalEmail": "Correo de PayPal",
  "holderName": "Titular",
  "bankName": "Banco",
  "country": "País",
  "accountType": "Tipo de cuenta",
  "accountSAVINGS": "Ahorros",
  "accountCHECKING": "Corriente",
  "accountNumber": "Número de cuenta",
  "documentId": "Documento del titular",
  "copy": "Copiar",
  "copied": "Copiado",
  "approve": "Aprobar",
  "approveTitle": "¿Aprobar el retiro?",
  "approveBody": "Te comprometes a pagar {net} en hasta 24 horas desde la solicitud.",
  "approved": "Retiro aprobado.",
  "reject": "Rechazar",
  "rejectTitle": "Rechazar el retiro",
  "rejectBody": "{amount} vuelven al saldo de la institución. El motivo se le muestra a la institución.",
  "reason": "Motivo",
  "rejected": "Retiro rechazado. El importe volvió al saldo de la institución.",
  "markPaid": "Marcar pagado",
  "paidTitle": "Marcar como pagado",
  "paidBody": "Registra la referencia del pago de {net} que hiciste en PayPal o en el banco. La institución la verá.",
  "reference": "Referencia del pago",
  "referenceHelp": "Id de la transacción de PayPal o número de la transferencia. No se puede repetir en otro retiro.",
  "paid": "Retiro marcado como pagado.",
  "paidWith": "Pagado el {date} con la referencia {ref}.",
  "rejectedWith": "Rechazado: {reason}",
  "eventsTitle": "Historial",
  "eventREQUESTED": "Solicitado",
  "eventAPPROVED": "Aprobado",
  "eventPAID": "Pagado",
  "eventREJECTED": "Rechazado",
  "eventCANCELLED": "Cancelado",
  "byTenant": "por la institución",
  "byPlatform": "por la plataforma",
  "errRequired": "Este campo es obligatorio.",
  "errState": "El retiro cambió de estado. Recarga la página.",
  "errReferenceTaken": "Esa referencia ya se registró en otro retiro.",
  "ledgerTitle": "Libro mayor · {tenant}",
  "ledgerDescription": "Asientos de solo añadir: ventas, reembolsos, retiros, comisiones y ajustes de la institución.",
  "ledgerAvailable": "Disponible",
  "ledgerPending": "Pendiente",
  "ledgerEmpty": "La institución aún no tiene asientos.",
  "colDate": "Fecha",
  "colKind": "Tipo",
  "colAmount": "Importe",
  "colAvailableFrom": "Disponible desde",
  "colDetail": "Detalle",
  "kindSALE": "Venta",
  "kindREFUND": "Reembolso",
  "kindREVERSAL": "Disputa",
  "kindWITHDRAWAL": "Retiro",
  "kindCOMMISSION": "Comisión",
  "kindADJUSTMENT": "Ajuste",
  "viewWithdrawal": "Ver retiro"
}
```

(en):

```json
{
  "title": "Withdrawals",
  "description": "Withdrawal requests from institutions. They are paid manually outside the platform and marked as paid with their reference.",
  "countRequested": "To review",
  "countApproved": "Approved, not paid",
  "filterStatus": "Status",
  "statusALL": "All",
  "statusREQUESTED": "Requested",
  "statusAPPROVED": "Approved",
  "statusPAID": "Paid",
  "statusREJECTED": "Rejected",
  "statusCANCELLED": "Cancelled",
  "empty": "There are no withdrawals with that status.",
  "colRequested": "Requested",
  "colTenant": "Institution",
  "colGross": "Amount",
  "colNet": "To pay",
  "colDestination": "Destination",
  "colStatus": "Status",
  "colBalance": "Institution balance",
  "negative": "Negative",
  "methodPAYPAL": "PayPal",
  "methodBANK": "Bank transfer",
  "detailTitle": "Withdrawal",
  "detailDescription": "Check the details, pay outside the platform and mark the withdrawal as paid with the reference.",
  "requestedOn": "Requested on {date}",
  "viewLedger": "Ledger of {tenant}",
  "commissionLabel": "Fee ({pct} %)",
  "negativeBalance": "The institution balance is negative ({amount}) because of later refunds. Check it before approving.",
  "destinationTitle": "Payment details · {method}",
  "destinationAudited": "Sensitive data: every time this page is opened it is recorded in the audit log.",
  "paypalEmail": "PayPal email",
  "holderName": "Holder",
  "bankName": "Bank",
  "country": "Country",
  "accountType": "Account type",
  "accountSAVINGS": "Savings",
  "accountCHECKING": "Checking",
  "accountNumber": "Account number",
  "documentId": "Holder ID document",
  "copy": "Copy",
  "copied": "Copied",
  "approve": "Approve",
  "approveTitle": "Approve the withdrawal?",
  "approveBody": "You commit to paying {net} within 24 hours of the request.",
  "approved": "Withdrawal approved.",
  "reject": "Reject",
  "rejectTitle": "Reject the withdrawal",
  "rejectBody": "{amount} goes back to the institution balance. The reason is shown to the institution.",
  "reason": "Reason",
  "rejected": "Withdrawal rejected. The amount is back in the institution balance.",
  "markPaid": "Mark as paid",
  "paidTitle": "Mark as paid",
  "paidBody": "Record the reference of the {net} payment you made in PayPal or at the bank. The institution will see it.",
  "reference": "Payment reference",
  "referenceHelp": "PayPal transaction id or bank transfer number. It cannot be reused on another withdrawal.",
  "paid": "Withdrawal marked as paid.",
  "paidWith": "Paid on {date} with reference {ref}.",
  "rejectedWith": "Rejected: {reason}",
  "eventsTitle": "History",
  "eventREQUESTED": "Requested",
  "eventAPPROVED": "Approved",
  "eventPAID": "Paid",
  "eventREJECTED": "Rejected",
  "eventCANCELLED": "Cancelled",
  "byTenant": "by the institution",
  "byPlatform": "by the platform",
  "errRequired": "This field is required.",
  "errState": "The withdrawal changed status. Reload the page.",
  "errReferenceTaken": "That reference is already recorded on another withdrawal.",
  "ledgerTitle": "Ledger · {tenant}",
  "ledgerDescription": "Append-only entries: sales, refunds, withdrawals, fees and adjustments of the institution.",
  "ledgerAvailable": "Available",
  "ledgerPending": "Pending",
  "ledgerEmpty": "The institution has no entries yet.",
  "colDate": "Date",
  "colKind": "Type",
  "colAmount": "Amount",
  "colAvailableFrom": "Available from",
  "colDetail": "Detail",
  "kindSALE": "Sale",
  "kindREFUND": "Refund",
  "kindREVERSAL": "Dispute",
  "kindWITHDRAWAL": "Withdrawal",
  "kindCOMMISSION": "Fee",
  "kindADJUSTMENT": "Adjustment",
  "viewWithdrawal": "View withdrawal"
}
```

- [ ] **Step 6: Ejecutar**

Run: `cd frontend && pnpm test -- src/app/platform/console/billing/withdrawals src/components/app && pnpm typecheck && pnpm lint && pnpm build`
Expected: PASS; `/platform/console/billing/withdrawals` y `/[id]` ≤ 300 KB.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/app/platform/console/billing/withdrawals frontend/src/components/app frontend/messages
git commit -m "feat(frontend): portal de retiros con cola, contador, detalle con datos para pagar y acciones aprobar, rechazar y marcar pagado

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 13: Frontend: portal «Pagos» unificado y «Libro mayor» por institución

**Files:**
- Modify (reescritura): `F/app/platform/console/billing/payments/page.tsx`, `payments-view.tsx`, `payments-view.test.tsx`
- Create: `F/app/platform/console/billing/ledger/[tenantId]/{page,ledger-view}.tsx`, `F/app/platform/console/billing/ledger/[tenantId]/ledger-view.test.tsx`
- Modify: `frontend/messages/es.json`, `en.json` (`platformBilling`: claves nuevas de tipo y totales; `paymentsPageDescription` actualizado)

**Interfaces:**
- Consumes: `useUnifiedPayments`, `unifiedPaymentsKey`, `useTenantLedger`, `PAYMENT_TYPES` (Tarea 10); `useMarkRefunded` (A, `lib/platform-billing/hooks`); `dateToIso`, `PAGE_SIZE`, `pageOf`, `qs`; `BillingPager`.
- Produces: `/console/billing/payments?type&from&to&tenant&page` (unificado, R13) y `/console/billing/ledger/{tenantId}`; `PaymentsView({ initial: PaymentsPage, type, from, to, tenant, tenantId, tenantUnresolved, page })`; `LedgerView({ tenantId, initial })`.

- [ ] **Step 1: Pruebas**

`payments-view.test.tsx` (reescrito entero; los casos de filtros de A se adaptan al endpoint unificado):

```tsx
import { useRouter } from 'next/navigation';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, fireEvent, screen, userEvent, waitFor, within } from '@/test/render';
import { formatUsd } from '@/lib/billing/money';
import type { PaymentsPage, UnifiedPaymentRow } from '@/lib/platform-withdrawals/types';
import { PaymentsView } from './payments-view';

const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
const T1 = '00000000-0000-4000-8000-0000000000a1';
const T2 = '00000000-0000-4000-8000-0000000000b2';
const mv = (over: Partial<UnifiedPaymentRow>): UnifiedPaymentRow => ({
  type: 'PLATFORM_PLAN', id: 'pay-1', tenantId: T1, tenantSlug: 'instituto-a', at: '2026-10-02T10:00:00Z', amountCents: 2_500, commissionCents: null,
  reference: 'SALE-1', status: 'COMPLETED', ...over,
});
const PAGE: PaymentsPage = {
  rows: [mv({}), mv({ type: 'WITHDRAWAL', id: 'w-1', tenantId: T2, tenantSlug: 'colegio-b', amountCents: -9_000, commissionCents: 1_000, reference: 'PP-123', status: 'PAID' })],
  totals: { platformPlanCents: 2_500, membershipCents: 0, refundCents: 0, withdrawalCents: -9_000, commissionCents: 1_000, cashFlowCents: -6_500 },
};
const EMPTY_PAGE: PaymentsPage = { rows: [], totals: { platformPlanCents: 0, membershipCents: 0, refundCents: 0, withdrawalCents: 0, commissionCents: 0, cashFlowCents: 0 } };

interface Call { url: string; method: string }
let calls: Call[];
const writes = () => calls.filter((c) => c.method !== 'GET');
const baseProps = { initial: PAGE, type: '' as const, from: '', to: '', tenant: '', tenantId: '', tenantUnresolved: false, page: 0 };

describe('PaymentsView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    calls = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET' });
      if (init?.method === 'POST') return new Response(null, { status: 200 });
      return Response.json(PAGE);
    });
  });

  it('lists every movement with its type and the totals; only completed plan payments can be marked refunded', async () => {
    const { container } = render(<PaymentsView {...baseProps} />);
    const a = screen.getByRole('row', { name: /instituto-a/ });
    expect(within(a).getByText('Plan de plataforma')).toBeInTheDocument();
    expect(within(a).getByRole('button', { name: /Marcar reembolsado/ })).toBeInTheDocument();
    const w = screen.getByRole('row', { name: /colegio-b/ });
    expect(within(w).getByText('Retiro')).toBeInTheDocument();
    expect(within(w).getByText(usd(-9_000))).toBeInTheDocument();
    expect(within(w).getByText(usd(1_000))).toBeInTheDocument();
    expect(within(w).queryByRole('button')).toBeNull();
    expect(screen.getByText(usd(-6_500))).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'colegio-b' })).toHaveAttribute('href', `/console/billing/ledger/${T2}`);
    await expectNoA11yViolations(container);
  });

  it('the type filter rewrites the URL', async () => {
    render(<PaymentsView {...baseProps} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Tipo' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Retiro' }));
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?type=WITHDRAWAL');
  });

  it('marking a plan payment refunded confirms first, uses the A endpoint and refreshes the unified list', async () => {
    render(<PaymentsView {...baseProps} />);
    await userEvent.click(within(screen.getByRole('row', { name: /instituto-a/ })).getByRole('button', { name: /Marcar reembolsado/ }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByText('Esto solo marca el pago como reembolsado en la plataforma. El reembolso real se hace en PayPal.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar reembolsado' }));
    await waitFor(() => expect(writes()).toEqual([{ url: '/bff/platform/billing/payments/pay-1/refunded', method: 'POST' }]));
    await waitFor(() => expect(calls.some((c) => c.method === 'GET' && c.url.startsWith('/bff/platform/payments'))).toBe(true));
  });

  it('writes the date range and the institution into the URL', async () => {
    render(<PaymentsView {...baseProps} />);
    fireEvent.change(screen.getByLabelText('Desde'), { target: { value: '2026-10-01' } });
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?from=2026-10-01');
    fireEvent.change(screen.getByLabelText('Hasta'), { target: { value: '2026-10-31' } });
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?to=2026-10-31');
    await userEvent.type(screen.getByLabelText(/Institución/), 'instituto-a');
    await waitFor(() => expect(useRouter().replace).toHaveBeenLastCalledWith('/?tenant=instituto-a'));
  });

  it('asks the unified endpoint with ISO instants (the end date includes its whole day), the type and the resolved tenant id', async () => {
    render(<PaymentsView {...baseProps} type="WITHDRAWAL" from="2026-10-01" to="2026-10-31" tenant="instituto-a" tenantId={T1} />);
    await userEvent.click(within(screen.getByRole('row', { name: /instituto-a/ })).getByRole('button', { name: /Marcar reembolsado/ }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Marcar reembolsado' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'GET')).toBe(true));
    const url = new URL(calls.find((c) => c.method === 'GET')!.url, 'http://x');
    expect(url.pathname).toBe('/bff/platform/payments');
    expect(url.searchParams.get('type')).toBe('WITHDRAWAL');
    expect(url.searchParams.get('from')).toBe('2026-10-01T00:00:00.000Z');
    expect(url.searchParams.get('to')).toBe('2026-11-01T00:00:00.000Z');
    expect(url.searchParams.get('tenantId')).toBe(T1);
  });

  it('shows the empty state and does not call the backend when the institution slug was not found', () => {
    render(<PaymentsView {...baseProps} initial={EMPTY_PAGE} tenant="no-existe" tenantUnresolved />);
    expect(screen.getByText(/No hay ninguna institución activa con el identificador «no-existe»/)).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it('shows the empty state when there are no movements', () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(EMPTY_PAGE));
    render(<PaymentsView {...baseProps} initial={EMPTY_PAGE} />);
    expect(screen.getByText('Aún no hay pagos')).toBeInTheDocument();
  });
});
```

`F/app/platform/console/billing/ledger/[tenantId]/ledger-view.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import type { TenantLedgerView } from '@/lib/platform-withdrawals/types';
import { LedgerView } from './ledger-view';

const LEDGER: TenantLedgerView = {
  tenantId: 't-1', slug: 'instituto-a', name: 'Instituto A', availableCents: -3_000, pendingCents: 500,
  entries: [
    { id: 'e1', kind: 'SALE', amountCents: 2_000, availableAt: '2026-10-21T10:00:00Z', createdAt: '2026-10-14T10:00:00Z', paymentId: 'p1', withdrawalId: null, note: null },
    { id: 'e2', kind: 'WITHDRAWAL', amountCents: -9_000, availableAt: '1970-01-01T00:00:00Z', createdAt: '2026-10-14T11:00:00Z', paymentId: null, withdrawalId: 'w-1', note: 'retiro w-1' },
  ],
};

describe('LedgerView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(LEDGER));
  });

  it('shows the balance, each entry with its kind, future availability only and a link to the withdrawal', async () => {
    const { container } = render(<LedgerView tenantId="t-1" initial={LEDGER} />);
    expect(screen.getByText(/saldo de la institución es negativo/)).toBeInTheDocument();
    const sale = screen.getByRole('row', { name: /Venta/ });
    expect(within(sale).getByText(/21 oct 2026/)).toBeInTheDocument();
    const w = screen.getByRole('row', { name: /Retiro/ });
    expect(within(w).queryByText(/1970/)).toBeNull();
    expect(within(w).getByRole('link', { name: 'Ver retiro' })).toHaveAttribute('href', '/console/billing/withdrawals/w-1');
    await expectNoA11yViolations(container);
  });
});
```

- [ ] **Step 2: Ver que fallan**

Run: `cd frontend && pnpm test -- src/app/platform/console/billing/payments src/app/platform/console/billing/ledger`
Expected: FAIL.

- [ ] **Step 3: «Pagos» unificado**

`F/app/platform/console/billing/payments/page.tsx` (reescrito):

```tsx
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { TenantSubscriptionRow } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { dateToIso } from '@/lib/platform-billing/format';
import { PAGE_SIZE, pageOf, qs } from '@/lib/platform-billing/query';
import { PAYMENT_TYPES, type PaymentType, type PaymentsPage } from '@/lib/platform-withdrawals/types';
import { PaymentsView } from './payments-view';

const DATE = /^\d{4}-\d{2}-\d{2}$/;
const EMPTY: PaymentsPage = { rows: [], totals: { platformPlanCents: 0, membershipCents: 0, refundCents: 0, withdrawalCents: 0, commissionCents: 0, cashFlowCents: 0 } };

export default async function BillingPaymentsPage({ searchParams }: { searchParams: Promise<{ type?: string; from?: string; to?: string; tenant?: string; page?: string }> }) {
  const t = await getTranslations('platformBilling');
  const sp = await searchParams;
  const type: PaymentType | '' = (PAYMENT_TYPES as readonly string[]).includes(sp.type ?? '') ? (sp.type as PaymentType) : '';
  const from = DATE.test(sp.from ?? '') && dateToIso(sp.from!) ? sp.from! : '';
  const to = DATE.test(sp.to ?? '') && dateToIso(sp.to!) ? sp.to! : '';
  const tenant = (sp.tenant ?? '').trim().toLowerCase().slice(0, 100);
  const page = pageOf(sp.page);
  const next = `/console/billing/payments${qs({ type, from, to, tenant, page: page || undefined })}`;

  const { data } = await requireSession(next, async (access) => {
    // El backend filtra por id de institución: el identificador (slug) se resuelve con el buscador de suscripciones y se exige coincidencia exacta.
    let tenantId = '';
    if (tenant) {
      const rows = await serverApi<TenantSubscriptionRow[]>(`/api/platform/billing/subscriptions${qs({ query: tenant, size: 50 })}`, access);
      tenantId = rows.find((r) => r.tenant.slug === tenant)?.tenant.tenantId ?? '';
      if (!tenantId) return { result: EMPTY, tenantId, tenantUnresolved: true };
    }
    const result = await serverApi<PaymentsPage>(`/api/platform/payments${qs({ type, from: dateToIso(from), to: dateToIso(to, true), tenantId, page, size: PAGE_SIZE })}`, access);
    return { result, tenantId, tenantUnresolved: false };
  });
  return (
    <>
      <PageHeader title={t('paymentsPageTitle')} description={t('paymentsPageDescription')} />
      <PaymentsView initial={data.result} type={type} from={from} to={to} tenant={tenant} tenantId={data.tenantId}
        tenantUnresolved={data.tenantUnresolved} page={page} />
    </>
  );
}
```

`F/app/platform/console/billing/payments/payments-view.tsx` (reescrito):

```tsx
'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { usePathname } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import {
  AlertDialog, AlertDialogContent, Badge, Button, EmptyState, Field, Input, Link, Select, Stat, Table, TableBody, TableCell, TableHead, TableHeader,
  TableRow, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useNavigate } from '@/lib/nav/use-navigate';
import { dateToIso } from '@/lib/platform-billing/format';
import { useMarkRefunded } from '@/lib/platform-billing/hooks';
import { PAGE_SIZE, qs } from '@/lib/platform-billing/query';
import { useUnifiedPayments } from '@/lib/platform-withdrawals/hooks';
import { unifiedPaymentsKey } from '@/lib/platform-withdrawals/keys';
import { PAYMENT_TYPES, type PaymentType, type PaymentsPage, type UnifiedPaymentRow } from '@/lib/platform-withdrawals/types';
import { BillingPager } from '../billing-pager';

const SEARCH_DELAY_MS = 350;
const TYPE_TONE: Record<PaymentType, 'success' | 'info' | 'warning' | 'neutral'> = { PLATFORM_PLAN: 'success', MEMBERSHIP: 'info', REFUND: 'warning', WITHDRAWAL: 'neutral' };

export interface PaymentsViewProps {
  initial: PaymentsPage;
  /** Filtros ya validados por la página (tipo, `YYYY-MM-DD`, identificador de institución y su id resuelto). */
  type: PaymentType | ''; from: string; to: string; tenant: string; tenantId: string;
  tenantUnresolved: boolean;
  page: number;
}

/** «Pagos» (spec C §5–§6, R13): cobros de planes y de membresías, reembolsos y retiros pagados, con totales; el reembolso manual de A sigue en las filas de plan. */
export function PaymentsView({ initial, type, from, to, tenant, tenantId, tenantUnresolved, page }: PaymentsViewProps) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const qc = useQueryClient();
  const navigate = useNavigate();
  const pathname = usePathname();
  const [text, setText] = useState(tenant);
  const [target, setTarget] = useState<UnifiedPaymentRow | null>(null);
  const params = { type: type || undefined, from: dateToIso(from), to: dateToIso(to, true), tenantId: tenantId || undefined, page, size: PAGE_SIZE };
  const { data = initial } = useUnifiedPayments(params, initial, !tenantUnresolved);
  const refund = useMarkRefunded();
  const usd = (cents: number) => formatUsd(cents, locale);

  const go = (next: Partial<{ type: string; from: string; to: string; tenant: string; page: number }>) => {
    const n = { type, from, to, tenant, page: 0, ...next };
    navigate.replace(`${pathname}${qs({ type: n.type, from: n.from, to: n.to, tenant: n.tenant, page: n.page || undefined })}`);
  };
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => clearTimeout(timer.current), []);
  const onTenant = (value: string) => {
    setText(value);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => go({ tenant: value.trim().toLowerCase(), page: 0 }), SEARCH_DELAY_MS);
  };

  const confirmRefund = async () => {
    if (!target) return;
    await refund.mutateAsync(target.id);
    await qc.invalidateQueries({ queryKey: unifiedPaymentsKey() });
    toast({ title: t('refunded'), tone: 'success' });
    setTarget(null);
  };
  const onRefundError = (e: unknown) => {
    if (isApiError(e) && e.status === 409) {
      setTarget(null);
      toast({ title: t('errRefundDone'), tone: 'danger' });
      return;
    }
    toast({ title: te('generic'), tone: 'danger' });
  };

  const totals = data.totals;
  const filtered = Boolean(type || from || to || tenant);
  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-2 lg:max-w-4xl lg:grid-cols-4">
        <Field htmlFor="pay-type" label={t('filterType')}>
          <Select id="pay-type" value={type || 'ALL'} onValueChange={(v) => go({ type: v === 'ALL' ? '' : v })}
            options={[{ value: 'ALL', label: t('typeALL') }, ...PAYMENT_TYPES.map((p) => ({ value: p, label: t(`type${p}`) }))]} />
        </Field>
        <Field htmlFor="pay-from" label={t('filterFrom')}>
          <Input id="pay-from" type="date" value={from} max={to || undefined} onChange={(e) => go({ from: e.target.value, page: 0 })} />
        </Field>
        <Field htmlFor="pay-to" label={t('filterTo')}>
          <Input id="pay-to" type="date" value={to} min={from || undefined} onChange={(e) => go({ to: e.target.value, page: 0 })} />
        </Field>
        <Field htmlFor="pay-tenant" label={t('filterTenant')} help={t('filterTenantHelp')}>
          <Input id="pay-tenant" autoComplete="off" autoCapitalize="none" spellCheck={false} className="font-mono" value={text} onChange={(e) => onTenant(e.target.value)} />
        </Field>
      </div>

      <section aria-label={t('totalsTitle')} className="grid gap-6 sm:grid-cols-3">
        <Stat label={t('totalPlans')} value={usd(totals.platformPlanCents)} />
        <Stat label={t('totalMemberships')} value={usd(totals.membershipCents)} />
        <Stat label={t('totalRefunds')} value={usd(totals.refundCents)} />
        <Stat label={t('totalWithdrawals')} value={usd(totals.withdrawalCents)} />
        <Stat label={t('totalCommissions')} value={usd(totals.commissionCents)} tone="success" />
        <Stat label={t('totalCashFlow')} value={usd(totals.cashFlowCents)} tone="accent" />
      </section>

      {tenantUnresolved ? (
        <EmptyState illustration="search" title={t('tenantNotFoundTitle')} description={t('tenantNotFound', { slug: tenant })} />
      ) : data.rows.length === 0 ? (
        <EmptyState illustration={filtered ? 'search' : 'empty'} title={filtered ? t('paymentsEmptyFiltered') : t('paymentsEmpty')} />
      ) : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{t('colDate')}</TableHead><TableHead>{t('colTenant')}</TableHead><TableHead>{t('colType')}</TableHead>
              <TableHead>{t('colAmount')}</TableHead><TableHead>{t('colCommission')}</TableHead><TableHead>{t('colReference')}</TableHead>
              <TableHead><span className="sr-only">{t('colActions')}</span></TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {data.rows.map((p) => (
              <TableRow key={`${p.type}-${p.id}`}>
                <TableCell>{f.dateTime(new Date(p.at), { dateStyle: 'medium' })}</TableCell>
                <TableCell><Link href={`/console/billing/ledger/${p.tenantId}`} className="font-mono text-xs">{p.tenantSlug}</Link></TableCell>
                <TableCell>
                  <Badge tone={TYPE_TONE[p.type]}>{t(`type${p.type}`)}</Badge>
                  {p.status === 'REFUNDED' && p.type !== 'REFUND' ? <span className="block text-xs text-fg-muted">{t('paymentREFUNDED')}</span> : null}
                </TableCell>
                <TableCell className="tabular-nums">{usd(p.amountCents)}</TableCell>
                <TableCell className="tabular-nums">{p.commissionCents === null ? '—' : usd(p.commissionCents)}</TableCell>
                <TableCell className="font-mono text-xs">{p.reference ?? '—'}</TableCell>
                <TableCell className="text-right">
                  {p.type === 'PLATFORM_PLAN' && p.status === 'COMPLETED' ? (
                    <Button variant="secondary" size="sm" onClick={() => setTarget(p)}>{t('markRefunded')}<span className="sr-only"> {p.tenantSlug}</span></Button>
                  ) : null}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {tenantUnresolved ? null : <BillingPager page={page} count={data.rows.length} size={PAGE_SIZE} onPageChange={(p) => go({ page: p })} />}

      <AlertDialog open={target !== null} onOpenChange={(o) => { if (!o) setTarget(null); }}>
        {target ? (
          <AlertDialogContent tone="danger" title={t('refundTitle')}
            description={<><span className="block font-medium text-fg-primary">{t('refundDetail', { tenant: target.tenantSlug, amount: usd(target.amountCents), date: f.dateTime(new Date(target.at), { dateStyle: 'medium' }) })}</span>{t('refundBody')}</>}
            confirmLabel={t('markRefunded')} cancelLabel={tc('cancel')} onConfirm={confirmRefund} onError={onRefundError} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
```

- [ ] **Step 4: «Libro mayor»**

`F/app/platform/console/billing/ledger/[tenantId]/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import type { TenantLedgerView } from '@/lib/platform-withdrawals/types';
import { LedgerView } from './ledger-view';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export default async function TenantLedgerPage({ params }: { params: Promise<{ tenantId: string }> }) {
  const { tenantId } = await params;
  if (!UUID.test(tenantId)) notFound();
  const t = await getTranslations('platformWithdrawals');
  const { data } = await requireSession(`/console/billing/ledger/${tenantId}`,
    (access) => serverApiOrNull<TenantLedgerView>(`/api/platform/ledger/${tenantId}`, access));
  if (!data) notFound();
  return (
    <>
      <PageHeader title={t('ledgerTitle', { tenant: data.name })} description={t('ledgerDescription')} />
      <LedgerView tenantId={tenantId} initial={data} />
    </>
  );
}
```

`F/app/platform/console/billing/ledger/[tenantId]/ledger-view.tsx`:

```tsx
'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { Alert, Badge, EmptyState, Link, Stat, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { formatUsd } from '@/lib/billing/money';
import { useTenantLedger } from '@/lib/platform-withdrawals/hooks';
import type { LedgerKind, TenantLedgerView } from '@/lib/platform-withdrawals/types';

const KIND_TONE: Record<LedgerKind, 'success' | 'warning' | 'danger' | 'neutral' | 'info' | 'accent'> = {
  SALE: 'success', REFUND: 'warning', REVERSAL: 'danger', WITHDRAWAL: 'neutral', COMMISSION: 'info', ADJUSTMENT: 'accent',
};

/** Libro mayor de una institución (spec C §5): saldo y asientos de solo añadir. «Disponible desde» solo se muestra si es posterior al asiento. */
export function LedgerView({ tenantId, initial }: { tenantId: string; initial: TenantLedgerView }) {
  const t = useTranslations('platformWithdrawals');
  const f = useFormatter();
  const locale = useLocale();
  const { data = initial } = useTenantLedger(tenantId, initial);
  const usd = (cents: number) => formatUsd(cents, locale);
  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-2 lg:max-w-2xl">
        <Stat label={t('ledgerAvailable')} value={usd(data.availableCents)} tone={data.availableCents < 0 ? 'default' : 'success'} />
        <Stat label={t('ledgerPending')} value={usd(data.pendingCents)} />
      </div>
      {data.availableCents < 0 ? <Alert tone="warning">{t('negativeBalance', { amount: usd(data.availableCents) })}</Alert> : null}
      {data.entries.length === 0 ? <EmptyState illustration="empty" title={t('ledgerEmpty')} /> : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{t('colDate')}</TableHead><TableHead>{t('colKind')}</TableHead><TableHead>{t('colAmount')}</TableHead>
              <TableHead>{t('colAvailableFrom')}</TableHead><TableHead>{t('colDetail')}</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {data.entries.map((e) => (
              <TableRow key={e.id}>
                <TableCell>{f.dateTime(new Date(e.createdAt), { dateStyle: 'medium', timeStyle: 'short' })}</TableCell>
                <TableCell><Badge tone={KIND_TONE[e.kind]}>{t(`kind${e.kind}`)}</Badge></TableCell>
                <TableCell className="tabular-nums">{usd(e.amountCents)}</TableCell>
                <TableCell>{new Date(e.availableAt) > new Date(e.createdAt) ? f.dateTime(new Date(e.availableAt), { dateStyle: 'medium' }) : '—'}</TableCell>
                <TableCell>
                  {e.withdrawalId
                    ? <Link href={`/console/billing/withdrawals/${e.withdrawalId}`} prefetch={false}>{t('viewWithdrawal')}</Link>
                    : (e.note ?? '—')}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
    </div>
  );
}
```

- [ ] **Step 5: Textos de «Pagos»**

`platformBilling` (es), además de cambiar `paymentsPageDescription` a `"Cobros de planes y de membresías, reembolsos y retiros pagados de todas las instituciones, con totales."`:

```json
"filterType": "Tipo",
"typeALL": "Todos",
"typePLATFORM_PLAN": "Plan de plataforma",
"typeMEMBERSHIP": "Membresía",
"typeREFUND": "Reembolso",
"typeWITHDRAWAL": "Retiro",
"totalsTitle": "Totales del filtro",
"totalPlans": "Planes cobrados",
"totalMemberships": "Membresías cobradas",
"totalRefunds": "Reembolsos",
"totalWithdrawals": "Retiros pagados (neto)",
"totalCommissions": "Comisiones retenidas",
"totalCashFlow": "Caja neta",
"colType": "Tipo",
"colCommission": "Comisión",
"colReference": "Referencia"
```

(en; `paymentsPageDescription`: `"Plan and membership payments, refunds and paid withdrawals of every institution, with totals."`):

```json
"filterType": "Type",
"typeALL": "All",
"typePLATFORM_PLAN": "Platform plan",
"typeMEMBERSHIP": "Membership",
"typeREFUND": "Refund",
"typeWITHDRAWAL": "Withdrawal",
"totalsTitle": "Totals for this filter",
"totalPlans": "Plans collected",
"totalMemberships": "Memberships collected",
"totalRefunds": "Refunds",
"totalWithdrawals": "Paid withdrawals (net)",
"totalCommissions": "Fees kept",
"totalCashFlow": "Net cash",
"colType": "Type",
"colCommission": "Fee",
"colReference": "Reference"
```

- [ ] **Step 6: Ejecutar**

Run: `cd frontend && pnpm test -- src/app/platform/console/billing && pnpm typecheck && pnpm lint && pnpm build`
Expected: PASS; presupuesto OK en `/platform/console/billing/payments` y `/platform/console/billing/ledger/[tenantId]`.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/app/platform/console/billing/payments frontend/src/app/platform/console/billing/ledger frontend/messages
git commit -m "feat(frontend): pagos unificados del portal con totales y libro mayor por institución

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 14: Verificación final, memoria y documentación

**Files:**
- Modify: `docs/superpowers/specs/2026-10-14-cobros-c-retiros-diseno.md` (§10 nuevo «Resoluciones del plan» con R1–R16)
- Create: `memory/decisions/0066-secretbox-cifrado-de-datos-de-otros-modulos.md` (R4 y R7: `SecretBox` y débitos disponibles desde la época)
- Modify: `memory/decisions/0065-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados.md` (`estado: aceptada`, enlace a 0066), `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`, `memory/00-index.md`, `frontend/README.md` (rutas nuevas)

- [ ] **Step 1: Suites completas**

Run (backend): `cd backend && ./mvnw -q verify` → `EXIT=0`, 0 errores (solo los 2 fallos conocidos de `forum.V18MigrationTest` si aparecen). Run (frontend, Node 24): `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → en verde y presupuesto OK. Anotar totales (pruebas backend, archivos/pruebas Vitest, KB de las rutas nuevas).

- [ ] **Step 2: Humo local**

Backend local con una institución en modo comunidad y saldo sembrado (`INSERT INTO ledger_entry … 'ADJUSTMENT'`), `API=http://<slug>.localhost:8080 ./infra/smoke-withdrawals.sh`; en el navegador: solicitar desde `/admin/withdrawals`, aprobar y marcar pagado desde `/console/billing/withdrawals/{id}`, comprobar «Pagos», «Libro mayor» y `/console/audit` (`withdrawal.destination.read`).

- [ ] **Step 3: Spec y memoria (obsidian-markdown, wikilinks y properties `tipo`, `estado`, `fecha`, `tags`)**

- Spec C: añadir `## 10. Resoluciones del plan (2026-10-14)` con R1–R16 de este plan, una línea cada una.
- `0066-secretbox-cifrado-de-datos-de-otros-modulos.md` (`tipo: adr`, `estado: aceptada`, `fecha: 2026-10-14`, `tags: [decision, cobros, retiros, cifrado]`): contexto (la primitiva era interna de `settings`), decisión (`SecretBox` público con AAD prefijado; débitos de retiro con `available_at` en la época), alternativas (copiar `SettingsCipher`, otra clave), consecuencias (rotar `SETTINGS_MASTER_KEY` deja ilegibles los destinos guardados); enlaces a [[0065-retiros-con-comision-aprobacion-manual-y-datos-bancarios-cifrados]] y [[0064-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]].
- `estado-actual.md`: `actualizado: <fecha>` y primera viñeta «**Cobros C (retiros) implementado** (rama, commits, V29; pendiente de revisión, fusión y despliegue §22)» con módulo `withdrawal`, qué entra, totales de verificación, qué NO se probó (pago real fuera de la plataforma, correo real), siguiente paso.
- `aprendizajes.md`, sección «Cobros C»: (1) un débito con `available_at = now()` puede quedar invisible para una transacción que empezó antes (por eso la época); (2) `SettingsCipher` interno → API pública `SecretBox`; (3) con `@PreAuthorize` en la clase, la validación del cuerpo (422) va antes que el permiso (403); (4) cada GET del detalle audita: sin `prefetch` ni refetch; (5) `useMarkRefunded` de A reescribe toda caché bajo `['platform','billing','payments']`: claves nuevas fuera de esa raíz.
- `backlog.md`: «Cobros C: pendientes» — Payouts de PayPal sobre la misma máquina de estados, KYC/verificación de titularidad, impuestos, varios métodos guardados, exportar CSV de «Pagos», revisión legal de custodia de fondos.
- `00-index.md`: enlazar este plan junto a la spec de C.

- [ ] **Step 4: Commit**

```bash
git add docs memory frontend/README.md
git commit -m "docs(memoria): cobros C implementado; resoluciones del plan en la spec, ADR 0066, aprendizajes y pendientes

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## Autorrevisión del plan (hecha al escribirlo)

**Cobertura de la spec:**

| Requisito (spec C) | Tarea |
|---|---|
| §1 éxito (1): $100 → «Recibirás $90,00 (comisión 10 %). Se procesa en hasta 24 h» | 2 (`WithdrawalMathTest` 10000→9000), 3, 11 (vista previa y aviso) |
| §1 (2) el saldo baja al instante | 3 (`requestReservesTheGrossAndFreezesTheCommission`), 2 (`debitsCountAsAvailableImmediately`) |
| §1 (3) ver, aprobar, marcar pagada con referencia; aviso | 4, 5, 7, 12 |
| §1 (4) rechazar devuelve el dinero | 4 (`rejectFromRequestedOrApprovedReturnsTheMoneyOnce`, `concurrentRejectsReturnTheMoneyOnce`) |
| §1 (5) datos bancarios no en claro fuera del portal | 1 (`SecretBox`), 3, 5, 6, 7 |
| §1 (6) dos solicitudes simultáneas no superan el saldo | 3 (`concurrentRequestsNeverExceedTheBalance`) |
| §2 pago manual, comisión parametrizable y congelada | 1 (ajustes), 3, 4 (`commissionChangeAfterRequestDoesNotTouchIt`) |
| §2 reserva con WITHDRAWAL/COMMISSION y devolución con ADJUSTMENT | 2, 3, 4 (R5) |
| §2 mínimo `billing.withdrawal_min_cents` y máximo = saldo | 1, 3 |
| §2 métodos PAYPAL/BANK | 2 (`Destinations`), 11 (formulario) |
| §2 cifrado, últimos 4 dígitos, lectura auditada | 1, 2, 6, 7 |
| §2 capability `withdrawal:manage` solo admin | 1 (`onlyTheAdminRoleHasWithdrawalManage`), 6 (`requiresWithdrawalManage`), 11 (menú) |
| §2 una abierta por institución | 1 (índice), 3 (`onlyOneOpenRequestPerTenant`) |
| §2 saldo negativo tras reembolsos | 4 (`negativeBalanceAfterARefundBlocksTheNextRequest`), 7, 11, 12, 13 |
| §3 máquina de estados, bloqueo, relectura, idempotencia, 409 | 2 (transiciones condicionadas), 4 (`invalidTransitionsAreConflicts`), 7 |
| §3 auditoría de cada transición | 3–4 (`withdrawal_event`), 7 (`platform_audit`) (R10) |
| §4 V29 y FK `ledger_entry_withdrawal_fk` | 1 |
| §4 cálculo en enteros sin desbordamiento | 2 (`WithdrawalMathTest`) |
| §5 API de la institución (summary, POST, historial paginado, cancel, rate limit) | 3, 6 |
| §5 API del portal (lista filtrada, detalle descifrado auditado, approve/reject/paid) | 7 |
| §5 `/api/platform/payments` unificado con totales | 8, 13 |
| §5 `/api/platform/ledger/{tenantId}` | 8, 13 |
| §5 ajustes editables en la pantalla de planes de A | 1 (DTO), 10 (formulario) |
| §6 frontend institución (saldo, vista previa, aviso, historial, enmascarado) | 11 |
| §6 frontend portal «Retiros» y «Pagos» | 12, 13 |
| §6 i18n es/en, ≤ 300 KB, axe | 10–13 (pruebas de paridad, `pnpm build`, `expectNoA11yViolations`) |
| §7 avisos a la institución (recibida, aprobada, pagada con referencia, rechazada con motivo) | 5 |
| §7 superadmin: correo a `billing.contact_email` y contador | 1 (R3), 5, 7 (`/counts`), 12 (píldora) |
| §8 invariantes (saldo bajo bloqueo, solo añadir, sin lectura en claro, cambios de ajuste no retroactivos) | 2, 3, 4, 6, 7 |
| §8 `paid_reference` obligatorio y único | 1 (CHECK + único), 4 (`paidReferenceIsUniqueAcrossWithdrawals`) |
| §8 riesgo legal | 9 (aviso en §22 de deploy), 14 (backlog) |
| §9 supuestos ($20, una abierta, sin KYC, comisión sobre el bruto retirado, pago fuera, USD) | 1, 3, 9, 14 |

**Review Focus → prueba:** 1 → `WithdrawalRequestTest.concurrentRequestsNeverExceedTheBalance`; 2 → `WithdrawalMathTest` + `WithdrawalRequestTest.roundsHalfUpAtOneCent`; 3 → `WithdrawalTransitionsTest.commissionChangeAfterRequestDoesNotTouchIt`; 4 → `paidIsIdempotentWithTheSameReferenceAndConflictsOtherwise`, `paidReferenceIsUniqueAcrossWithdrawals`, `concurrentPaidCallsRecordOnePaidEvent`; 5 → `negativeBalanceAfterARefundBlocksTheNextRequest` + `PlatformWithdrawalControllerTest.listFiltersAndMarksANegativeBalance`; 6 → `bankDestinationIsEncryptedAtRestAndOnlyTheServiceReadsItBack`, `noticesAndMailNeverCarryTheDestination`, `tenantApiOnlyEverShowsTheHintAndNothingIsLogged`, `detailDecryptsAndAuditsEveryReadWithoutTheData`; 7 → `concurrentRejectsReturnTheMoneyOnce`, `cancelReturnsTheMoneyOnceAndIsIdempotent`, `WithdrawalSchemaTest.ledgerEntriesOfAWithdrawalAreUniquePerKindAndMustPointToAWithdrawal`; 8 → `WithdrawalStoreTest.debitsCountAsAvailableImmediately`.

**Búsqueda de marcadores:** no hay «TBD», «TODO», «similar a la tarea N» ni pasos sin código. Las notas «si … ajustar» señalan solo comprobaciones contra código ajeno a C (nombres de B, nombre del FK de V28, tipo de parámetro nulo de `JdbcClient`), cada una con la acción exacta.

**Consistencia de tipos:**
- `WithdrawalStore.Withdrawal` (18 campos, sin el destino cifrado) se usa igual en las Tareas 2–8; `Event` (7) en 2, 3, 7; `Counts(requested, approved)` en 2, 7 y `WithdrawalCounts` en 7, 10, 12.
- `WithdrawalService.Summary` (6) en 3, 6; `Result(withdrawal, changed)` en 3, 4, 5, 7; firmas `request(UUID, UUID, long, WithdrawalMethod, Destinations.Input)`, `cancel(UUID tenantId, UUID userId, UUID id)`, `approve/reject/markPaid(UUID id, UUID actor[, String])` iguales en 3–8.
- `Destinations.Input` (7 campos) es el cuerpo `destination` de `WithdrawalRequest` (Tarea 6) y el `DestinationInput` del frontend (Tarea 10); `Destination` (8) = `DestinationView` (Tarea 10).
- `WithdrawalDtos.WithdrawalView` (13) = `WithdrawalView` del frontend; `PlatformWithdrawalRow` (17) = `WithdrawalView` + `tenantId`, `tenantSlug`, `tenantName`, `tenantAvailableCents`; `PlatformWithdrawalDetail(withdrawal, destination, tenantPendingCents, events)` igual en 7, 10, 12.
- `PlatformPaymentsQueries.PaymentRow` (9) = `UnifiedPaymentRow`; `Totals` (6) = `PaymentTotals`; `LedgerRow` (8) = `LedgerRow`; `PaymentsPage(rows, totals)` y `TenantLedgerView(tenantId, slug, name, availableCents, pendingCents, entries)` iguales en 8, 10, 13.
- `BillingSettingsView(annualDiscountPct, graceDays, salesContactUrl, withdrawalCommissionPct, withdrawalMinCents, contactEmail)` igual en 1 y 10.
- Claves de la caché: `unifiedPaymentsKey` fuera de `['platform','billing','payments']` (Tareas 10, 12, 13); `withdrawalDetailKey` solo se actualiza con `setQueryData` (Tareas 10, 12).
