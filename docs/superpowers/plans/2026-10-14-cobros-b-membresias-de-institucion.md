# Cobros · Subproyecto B — Membresía de la institución, alta pública de miembros y libro mayor · Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Una institución con plan `COMMUNITY` fija el precio (≥ 0) de una membresía mensual de toda la institución y abre la venta; un visitante se inscribe solo desde `/unirse`, aprueba la suscripción en PayPal (o confirma su correo si es gratuita) y entra matriculado como estudiante en todos los cursos visibles; cada cobro, reembolso o disputa queda en un libro mayor de solo añadir por institución, y el administrador ve saldo, ingresos por mes, miembros y pagos.

**Architecture:** Módulo Spring Modulith nuevo `membership` con tres tablas globales sin RLS (V30: `membership_offer`, `member_subscription`, `ledger_entry`) más la ampliación de `billing_payment`. `billing` no conoce `membership`: expone en su raíz `PayPalGateway`, `BillingTerms`, `PayPalStatus`, `MembershipPayments` y la SPI síncrona `PayPalSubscriptionHandler`, que `membership` implementa para recibir los eventos de webhook de suscripciones que no son de plataforma, los reembolsos de pagos de membresía y el barrido del repaso de A (mismo candado de sesión, sin transacción exterior). La matrícula la hace un método `MEMBERSHIP` por curso, sincronizado desde `enrollment` (que depende de `membership`, no al revés) con el evento `MembershipChanged` publicado tras el commit. Frontend: `/unirse` (+ retorno y confirmación), bloque de portada `membership`, «Membresía» e «Ingresos» en administración, «Mi membresía» en el perfil y el ajuste de retención en el portal.

**Tech Stack:** Spring Boot 4 + Spring Modulith 2.1 + JdbcClient + JPA + Flyway (backend); Next.js 16 + React 19 + TanStack Query + react-hook-form + zod/mini + next-intl + Vitest/axe (frontend); PayPal REST v1 Subscriptions (vía `billing`); Testcontainers Postgres 17 + `FakePayPal`.

**Spec:** `docs/superpowers/specs/2026-10-14-cobros-b-membresias-de-institucion-diseno.md` (aprobada, incluidos los supuestos de §9). ADR: `memory/decisions/0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor.md`. Base técnica: spec A con sus enmiendas §17 (`docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md`) y el código real de `billing`.

## Global Constraints

- Migración única **`V30__membership.sql`**. Tablas **globales, sin RLS ni GRANT** (como V27); `tenant_id … REFERENCES tenant(id) ON DELETE CASCADE` (enmienda E1 de A). Las tres tablas con `tenant_id` (`membership_offer`, `member_subscription`, `ledger_entry`) se añaden a la exclusión de `RlsInvariantTest.tenantTables` y a `excluded` de `BackupFlowTest`; ninguna entra en `RlsInvariantTest.EXPECTED`.
- Capability nueva **`membership:manage`** (`Capabilities.MEMBERSHIP_MANAGE`), en `Capabilities.ALL` (rol `admin` vía `DefaultRoles`) y rellenada en V30 para los roles de arquetipo `MANAGER`, como `billing:manage` en V27.
- `COMMUNITY` pasa a `active = true` en V30 (las pruebas de A que asumían lo contrario se ajustan en la Tarea 1).
- Precio de la membresía en **centavos USD, `0..100000`** (`CHECK` en BD y `@Min(0) @Max(100_000)` en la API); título ≤ 80, beneficios ≤ 600. Moneda única **USD**. Importes del libro mayor en **`long`/`bigint`**; nunca aritmética de dinero en `int` que pueda desbordar (sumas, conversiones de `amount.total`: `BigDecimal` → `intValueExact`/`longValueExact` con captura de `ArithmeticException`).
- Ajuste nuevo **`billing.hold_days`** (`SettingKeys.BILLING_HOLD_DAYS`, entero `0..30`, por defecto **7**): un `SALE` cuenta como disponible en `paid_at + hold_days`. Gracia: `billing.grace_days` de A (por defecto 7).
- **Orden de bloqueos:** institución → suscripción por id. Familias: `membership:sub:<id>` (xact, por suscripción de miembro); `membership:plan:<tenantId>` (**de sesión**, conexión propia, para crear el plan de PayPal) → `billing:paypal-product` (xact, de A), nunca al revés; el candado de sesión `billing:reconcile` del repaso de A envuelve el barrido de membresías y se toma antes que todos.
- **El HTTP de PayPal nunca va dentro de una transacción de BD**: se llama fuera, se decide y se escribe en una transacción corta bajo el bloqueo de la fila (que se relee). Única excepción heredada: la creación del producto común de PayPal dentro de `PlanCatalogService.productId` (código de A, sin cambios).
- **Avisos y eventos tras el commit**: `MembershipChanged` se publica en `afterCommit`; los avisos salen fuera de la transacción y su fallo nunca deshace nada.
- **Webhook:** el enrutado es **solo por `paypal_subscription_id`** (`resource.id` o `billing_agreement_id`), nunca por `custom_id`; idempotencia por id de evento (`paypal_event`, de A) y por venta (`billing_payment.paypal_sale_id` UNIQUE) y por asiento (`ledger_entry UNIQUE(payment_id, kind)`). Un fallo de procesamiento propaga y responde 500 (PayPal reintenta).
- **PayPal solo cancela ACTIVE/SUSPENDED** (422 `SUBSCRIPTION_STATUS_INVALID` para el resto; `FakePayPal` ya lo imita): una PENDING sin aprobar se cierra en local sin baja; una baja solo cambia el estado local cuando PayPal la confirma (o PayPal ya no cobra: `PayPalStatus.notCharging()` / 404); una PENDING cerrada en local que alguien aprueba después se da de baja en PayPal («varada»). Nunca un cierre local que deje a PayPal cobrando.
- **Sin `@ApplicationModuleListener` ni `@TransactionalEventListener`**: la tabla `event_publication` de Spring Modulith no existe (ver `MaterialService.onVideoStatusChanged` y `BadgeEventListener`); se usa `@EventListener` + `TransactionSynchronization.afterCommit` + `REQUIRES_NEW` bajo `TenantContext.runAs`.
- Toda escritura que toque tablas con RLS (`app_user`, `enrol_method`, `enrollment`, `role_assignment`, `password_reset_token`) corre bajo `TenantContext.runAs(tenantId, …)`; el `tenant_id` de las tablas globales sale del host o de la fila, **nunca del cuerpo de la petición**.
- Alta pública: límite por IP (`app.rate-limit.membership-join-per-minute`, 5) y por institución (**30 altas por hora**, contadas en BD), error uniforme `MEMBERSHIP_CLOSED` para oferta cerrada o institución sin `COMMUNITY`, 409 `MEMBERSHIP_EXISTS` para correo ya registrado (supuesto 3 de la spec), contraseña con la política de la institución.
- Códigos de error nuevos en `ErrorCode`: `MEMBERSHIP_CLOSED` (409), `MEMBERSHIP_EXISTS` (409), `MEMBERSHIP_NOT_IN_PLAN` (409). Se reutilizan `PAYPAL_NOT_CONFIGURED` (503), `PAYPAL_ERROR` (502), `BILLING_STATE` (409), `RATE_LIMITED` (429), `TOKEN_INVALID` (401), `ENROLMENT_PROTECTED` (409).
- **Pruebas backend:** toda clase de prueba de B extiende `BillingTestSupport` (directamente o vía `MembershipTestSupport`), que provisiona y borra sus instituciones (la cascada arrastra suscripciones, pagos y asientos). **No** añadir `@MockitoBean`, `@TestPropertySource`, `@DirtiesContext` ni configuraciones propias: cada combinación nueva crea otro contexto de Spring y agota las conexiones de Postgres. Los ids de evento de webhook de B son **únicos por prueba** (`"WH-M-" + UUID.randomUUID()`): `paypal_event` es global y A usa ids fijos (`WH-1`…). Run: `cd backend && ./mvnw -q test -Dtest=<Clase>`; al final `./mvnw -q verify` (Docker) o `-Dtest.external-db=jdbc:postgresql://localhost:5433/aulas`.
- **Frontend:** Node **24** para `pnpm` (`node -v` ⇒ `v24.x`; `fnm use 24` o `nvm use 24`). i18n es/en con **paridad exacta** (`src/lib/i18n/messages.test.ts`); presupuesto **≤ 300 KB por ruta** (`pnpm build` → `scripts/check-bundle.mjs`); formularios y tablas pesadas en chunk `dynamic()`; WCAG 2.2 AA con `expectNoA11yViolations`. Run: `cd frontend && pnpm test -- <ruta>`, `pnpm typecheck`, `pnpm lint`, `pnpm build`.
- Commits en español con prefijo (`feat(membership): …`, `feat(billing): …`, `feat(frontend): …`, `test(…)`, `docs: …`), terminados con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **Activación duplicada:** el retorno de PayPal, el webhook `ACTIVATED` y el repaso pueden conciliar a la vez la misma suscripción de miembro: debe quedar una sola activación, una sola cuenta activada, un solo aviso de bienvenida → Tarea 7 (`concurrentReconciliationsActivateOnceAndWelcomeOnce`, bloqueo `membership:sub:` y relectura).
2. **Dinero duplicado o perdido en webhooks repetidos:** el mismo evento, u otro evento con la misma venta, nunca crea un segundo `billing_payment` ni un segundo `SALE`; pago y asiento van en la misma transacción → Tarea 7 (`saleCreatesOneMembershipPaymentAndOneHeldSaleEntryEvenIfRepeated`) y Tarea 3 (`UNIQUE(payment_id, kind)`).
3. **Enrutado por `custom_id`:** un cuerpo firmado con un `resource.id` desconocido y un `custom_id` que apunta a una suscripción real no debe tocarla → Tarea 7 (`webhooksAreRoutedByThePayPalIdNeverByCustomId`).
4. **Cobro huérfano:** una PENDING abandonada se cierra en local sin pedir la baja (PayPal respondería 422) y, si la persona la aprueba después, se cancela en PayPal; una baja del miembro solo se marca si PayPal la confirma → Tarea 7 (`abandonedPendingIsClosedLocally…`, `aLateApprovalOfAClosedPendingIsCancelledAtPayPal`, `memberCancellationKeepsAccess…OnlyAfterPayPalConfirms`).
5. **Vencimiento sin pérdida de progreso:** al vencer, las matrículas `MEMBERSHIP` pasan a `SUSPENDED` (no se borran) y volver a pagar las reactiva; las matrículas `MANUAL` del mismo usuario no se tocan → Tarea 9.
6. **Institución que pierde `COMMUNITY`:** cierra altas nuevas (`MEMBERSHIP_CLOSED`) sin cortar a los miembros existentes → Tarea 8 (`aCommunityThatLosesItsPlanClosesJoinsButKeepsMembers`).
7. **Abuso del alta pública:** límite por institución contado en BD, correo existente 409 sin crear nada, contraseña inválida sin crear cuenta ni suscripción en PayPal → Tarea 8.
8. **Libro mayor:** de solo añadir (trigger), sumas en `bigint` sin desbordar, retención por `hold_days`, saldo negativo posible → Tarea 3.

## Deviations from the spec (Rulings)

La spec manda salvo donde es imposible o contradice el código real; cada desviación queda aquí y en el ADR 0066 (Tarea 17).

- **R1 · Despacho por SPI síncrona, no por evento asíncrono.** §4 pide que `billing` publique `PayPalSubscriptionEvent` y que `membership` lo atienda con `@ApplicationModuleListener`. No existe la tabla `event_publication` (comentarios de `MaterialService` y `BadgeEventListener`), y un oyente asíncrono no podría devolver la nota ni propagar el fallo para que PayPal reintente. Se usa la SPI `billing.PayPalSubscriptionHandler` (raíz de `billing`, implementada por `membership`, inyectada con `ObjectProvider`): `billing` sigue sin depender de `membership`. El «evento» de la spec es el record `PayPalSubscriptionHandler.Event(type, subscriptionId, sale)`.
- **R2 · API de `billing` para B.** `membership` no puede usar `billing.internal` (Spring Modulith; el proyecto no usa `@NamedInterface`). `billing` publica en su raíz `PayPalGateway`, `BillingTerms`, `MembershipPayments` y `PayPalStatus`. El «núcleo común `PayPalStatusMapper`» es el enum `PayPalStatus` (`of`, `notCharging`, `cancellable`); `SubscriptionService` de A solo delega en él su `notCharging` (no se refactoriza más código desplegado de A).
- **R3 · `membership` no depende de `enrollment`.** §4 lo lista como dependencia, pero `MembershipEnrollmentSync` vive en `enrollment` (como dice §4.4) y consulta `Memberships`: sería un ciclo. Queda `enrollment → membership`. El método `MEMBERSHIP` se crea perezosamente (uno por curso, índice único parcial) y está **protegido**: ni se crea, edita o borra a mano, ni se editan o borran sus matrículas (`ENROLMENT_PROTECTED`), igual que las de cohorte para el rol.
- **R4 · Barrido dentro del repaso de A.** El barrido de `member_subscription` corre dentro de `BillingReconciler.run()` (vía `PayPalSubscriptionHandler.sweep()`), con el mismo candado de sesión `billing:reconcile` y sin transacción exterior, como pide §4.3.
- **R5 · Plan de PayPal bajo candado de sesión.** §4.1 dice «bajo bloqueo asesor por institución, igual que A»; A tomaba un candado de transacción y llamaba a PayPal dentro. Para cumplir la regla global (HTTP fuera de transacciones) el candado `membership:plan:<tenantId>` es **de sesión** en una conexión propia (`SessionAdvisoryLock`), y la escritura del id es una sentencia condicionada al precio (`WHERE price_cents = :p`). Exige datasource directo o en modo sesión (ya lo exige el repaso de A).
- **R6 · Cuenta PENDING y enlace de confirmación.** `UserAccounts.create` no permite crear PENDING ni existe borrado: `identity` gana `createPending(NewUser)` y `deleteIfPending(UUID)`. El enlace reutiliza `password_reset_token` a través de la interfaz nueva `auth.AccountConfirmations` (implementada por `PasswordResetService`), con ruta `/unirse/confirmar?token=…` y TTL 24 h.
- **R7 · Catálogo.** No hay evento de visibilidad ni portada de curso. Se añaden `catalog.CourseVisibilityChanged(courseId, visible)` (cambio de `visible` del **curso**; un cambio de visibilidad de **categoría** lo repara el repaso periódico de matrículas, cada ~10 min) y `Courses.visibleCourses()` (curso visible y sin categoría ancestro oculta, sin comprobar permisos). La lista pública de cursos lleva id, nombre y resumen (sin portada). Un curso que se oculta conserva sus matrículas de membresía (la visibilidad ya lo oculta a los estudiantes).
- **R8 · Reanudar un alta abandonada.** El 409 por correo existente (supuesto 3) bloquearía 24 h a quien cerró PayPal sin aprobar. Excepción: si la cuenta sigue PENDING con una suscripción PENDING abierta **y la contraseña coincide**, `join` devuelve el mismo enlace de aprobación (o reenvía el correo si es gratuita). Cualquier otro caso: 409 `MEMBERSHIP_EXISTS`.
- **R9 · Extras de V30.** Columna `member_subscription.expiring_notified_at` (aviso «a punto de vencer» una sola vez, §6), `ON DELETE CASCADE` en los `tenant_id` (E1 de A), trigger que rechaza `UPDATE` en `ledger_entry` (solo añadir, §3), índice único parcial `enrol_method_one_membership`, índices de barrido, y `billing.hold_days` acotado a `0..30`.
- **R10 · Reembolsos parciales.** Un asiento `REFUND` y uno `REVERSAL` por pago (`UNIQUE(payment_id, kind)` de la spec); importe = `resource.amount.total` del reembolso, limitado al del pago (sin él, el pago entero). Un segundo reembolso parcial del mismo pago no genera asiento (queda como nota en `paypal_event`): limitación conocida, a registrar en el backlog.
- **R11 · Pagos de membresía fuera de las vistas de A.** «Plan y pagos» de la institución y el historial de pagos del portal muestran solo `PLATFORM_PLAN`; el reembolso manual del portal rechaza un pago `MEMBERSHIP` (409 `BILLING_STATE`): los reembolsos de membresías solo entran por webhook para que el libro mayor no diverja.
- **R12 · PENDING gratuita.** Una alta gratuita sin confirmar también se cierra a las 24 h (TTL del enlace) y su cuenta PENDING se borra.
- **R13 · `MANUAL` reservado.** El `CHECK` admite `MANUAL`, pero nada lo crea en B.
- **R14 · Gráfico.** No hay biblioteca de gráficos ni esquema «dataviz» en el proyecto: barras SVG en línea con tabla equivalente para lectores de pantalla (`components/app/monthly-bars.tsx`).
- **R15 · Alta con sesión.** Una persona ya con sesión que se une a una membresía de precio 0 queda ACTIVE al instante (su correo ya está verificado por el alta del administrador); con precio > 0 sigue el flujo de PayPal y el retorno común `/unirse/retorno`.
- **R16 · Avisos.** Al miembro: `membership.welcome`, `membership.payment-failed`, `membership.expiring`, `membership.expired`, `membership.cancelled`; a los administradores: `membership.member-joined`, `membership.member-left` (al perder el acceso), `membership.refund`.

## Estructura de archivos

Backend (`B` = `backend/src/main/java/cloud/aulasvirtuales/lms`, `T` = `backend/src/test/java/cloud/aulasvirtuales/lms`):

| Archivo | Responsabilidad |
|---|---|
| `backend/src/main/resources/db/migration/V30__membership.sql` | tablas, ampliaciones, capability, `COMMUNITY` activo |
| `B/billing/{PayPalGateway,BillingTerms,PayPalStatus,MembershipPayments,PayPalSubscriptionHandler}.java` | API de `billing` para B (R1, R2) |
| `B/billing/internal/{PayPalGatewayImpl,MembershipPaymentsImpl}.java` | implementaciones |
| `B/membership/package-info.java`, `B/membership/{MemberSource,Memberships,MembershipChanged,Ledger,LedgerBalance}.java` | módulo «Membresías» y su API |
| `B/membership/internal/{MembershipJdbc,MembershipOfferStore,MemberSubscriptionStore,LedgerStore,LedgerService}.java` | stores y libro mayor |
| `B/membership/internal/{SessionAdvisoryLock,MembershipOfferService}.java` | oferta y plan de PayPal |
| `B/membership/internal/{MembershipNotificationTypes,MembershipNotifier}.java` | avisos |
| `B/membership/internal/{MemberSubscriptionService,MembershipPayPalHandler}.java` | ciclo de vida, webhook, barrido |
| `B/membership/internal/MembershipJoinService.java` | alta pública y con sesión, retorno, confirmación |
| `B/membership/internal/web/{MembershipDtos,PublicMembershipController,TenantMembershipController}.java` | HTTP |
| `B/enrollment/internal/MembershipEnrollmentSync.java` | matrícula por membresía |
| `B/catalog/CourseVisibilityChanged.java` | evento nuevo |
| `B/auth/AccountConfirmations.java` | enlace de confirmación |
| `T/support/RecordingPayPalHandler.java` | doble de la SPI para las pruebas de `billing` |
| `T/membership/internal/MembershipTestSupport.java` + `*Test.java` | pruebas |

Frontend (`F` = `frontend/src`):

| Archivo | Responsabilidad |
|---|---|
| `F/lib/membership/{types,api,keys,hooks,money,server}.ts` | contrato y cliente |
| `F/app/tenant/unirse/{page,join-form,signed-in-join}.tsx`, `F/app/tenant/unirse/retorno/{page,return-view}.tsx`, `F/app/tenant/unirse/confirmar/{page,confirm-view}.tsx` | alta pública |
| `F/components/site/blocks/membership.tsx` (+ editor) | bloque de portada |
| `F/app/tenant/(app)/admin/membership/*`, `F/app/tenant/(app)/admin/income/*`, `F/components/app/monthly-bars.tsx` | administración |
| `F/app/tenant/(app)/profile/membership/*` | «Mi membresía» |

---

### Task 1: Migración V30, capability, códigos de error, ajuste de retención y método `MEMBERSHIP`

**Files:**
- Create: `backend/src/main/resources/db/migration/V30__membership.sql`
- Modify: `B/access/Capabilities.java` (constante y `ALL`)
- Modify: `B/shared/error/ErrorCode.java`
- Modify: `B/settings/SettingKeys.java`, `B/settings/internal/SettingRegistry.java`
- Modify: `B/enrollment/internal/domain/EnrolMethod.java` (`Type.MEMBERSHIP`)
- Modify: `backend/src/main/resources/messages.properties`, `messages_en.properties` (claves `error.membership.*`)
- Modify: `T/RlsInvariantTest.java:46` (exclusión), `T/backup/internal/BackupFlowTest.java:549` (excluidas)
- Modify: `T/billing/BillingSchemaTest.java:82-90`, `T/billing/internal/PlanCatalogTest.java:54`, `T/billing/internal/SubscriptionFlowTest.java:26-31,159-166` (`COMMUNITY` activo)
- Test: `T/membership/MembershipSchemaTest.java`

**Interfaces:**
- Produces: tablas de la spec §3 con los extras de R9; `Capabilities.MEMBERSHIP_MANAGE = "membership:manage"`; `ErrorCode.MEMBERSHIP_CLOSED|MEMBERSHIP_EXISTS|MEMBERSHIP_NOT_IN_PLAN`; `SettingKeys.BILLING_HOLD_DAYS = "billing.hold_days"` (en `SettingKeys.BILLING`); `EnrolMethod.Type.MEMBERSHIP`.

- [ ] **Step 1: Escribir la prueba de esquema**

`T/membership/MembershipSchemaTest.java`:

```java
package cloud.aulasvirtuales.lms.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** V30: tablas globales sin RLS, restricciones de dinero, método MEMBERSHIP único por curso, capability y Comunidad activo. */
class MembershipSchemaTest extends BillingTestSupport {

    private UUID memberRow(UUID user, String status) {
        UUID id = UUID.randomUUID();
        superuser("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source) VALUES ('%s', '%s', '%s', 1500, '%s', 'PAYPAL')"
                .formatted(id, t.tenantId(), user, status));
        return id;
    }

    @Test
    void theThreeTablesAreGlobalWithoutRls() {
        assertThat(superuserCount("""
                SELECT count(*) FROM pg_class WHERE relname IN ('membership_offer','member_subscription','ledger_entry') AND NOT relrowsecurity""")).isEqualTo(3);
    }

    @Test
    void onlyOneOpenSubscriptionPerUserAndInstitution() {
        memberRow(t.adminUserId(), "CANCELLED");
        memberRow(t.adminUserId(), "PENDING");
        assertThatThrownBy(() -> memberRow(t.adminUserId(), "ACTIVE")).hasStackTraceContaining("member_sub_one_open");
        assertThatThrownBy(() -> superuser("INSERT INTO membership_offer (tenant_id, price_cents) VALUES ('" + t.tenantId() + "', 100001)"))
                .hasStackTraceContaining("price_cents");
    }

    @Test
    void billingPaymentAcceptsMembershipPaymentsOnly() {
        UUID sub = memberRow(t.adminUserId(), "ACTIVE");
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, 'SALE-S-%s', 'COMPLETED', now())"
                .formatted(UUID.randomUUID(), t.tenantId(), sub, UUID.randomUUID()));
        assertThatThrownBy(() -> superuser("INSERT INTO billing_payment (id, tenant_id, kind, amount_cents, status, paid_at) VALUES ('%s', '%s', 'OTHER', 1, 'COMPLETED', now())"
                .formatted(UUID.randomUUID(), t.tenantId()))).hasStackTraceContaining("billing_payment_kind_check");
    }

    @Test
    void theLedgerIsAppendOnlyAndHasOneEntryPerPaymentAndKind() {
        UUID sub = memberRow(t.adminUserId(), "ACTIVE");
        UUID pay = UUID.randomUUID();
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, 'SALE-L-%s', 'COMPLETED', now())"
                .formatted(pay, t.tenantId(), sub, pay));
        String sale = "INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id) VALUES ('%s', '" + t.tenantId() + "', 'SALE', 1500, now(), '" + pay + "')";
        superuser(sale.formatted(UUID.randomUUID()));
        assertThatThrownBy(() -> superuser(sale.formatted(UUID.randomUUID()))).hasStackTraceContaining("ledger_entry_payment_id_kind_key");
        String adjustment = "INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, note) VALUES ('%s', '" + t.tenantId() + "', 'ADJUSTMENT', -10, now(), 'corrección')";
        superuser(adjustment.formatted(UUID.randomUUID()), adjustment.formatted(UUID.randomUUID()));   // sin pago: varios ajustes
        assertThatThrownBy(() -> superuser("UPDATE ledger_entry SET amount_cents = 0 WHERE tenant_id = '" + t.tenantId() + "'")).hasStackTraceContaining("solo añadir");
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(3);
    }

    @Test
    void enrolMethodAcceptsOneMembershipMethodPerCourse() {
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"V30-1\",\"fullName\":\"Curso V30\"}"), "$.id");
        String insert = "INSERT INTO enrol_method (id, tenant_id, course_id, type, role_code) VALUES ('%s', '" + t.tenantId() + "', '" + course + "', 'MEMBERSHIP', 'student')";
        superuser(insert.formatted(UUID.randomUUID()));
        assertThatThrownBy(() -> superuser(insert.formatted(UUID.randomUUID()))).hasStackTraceContaining("enrol_method_one_membership");
    }

    @Test
    void communityIsActiveAndAdminsCanManageTheMembership() {
        assertThat(superuserCount("SELECT count(*) FROM billing_plan WHERE code = 'COMMUNITY' AND active")).isEqualTo(1);
        assertThat(superuserCount("""
                SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id
                 WHERE r.tenant_id = '%s' AND r.code = 'admin' AND rc.capability_code = 'membership:manage'""".formatted(t.tenantId()))).isEqualTo(1);
    }

    @Test
    void holdDaysSettingIsValidated() {
        settings.validate(SettingKeys.BILLING_HOLD_DAYS, "7");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_HOLD_DAYS, "31")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_HOLD_DAYS, "-1")).isInstanceOf(DomainException.class);
    }
}
```

> `fixtures.provision` usa `TenantProvisioning`, que concede al rol `admin` todas las capabilities de `Capabilities.ALL`: la comprobación de `membership:manage` cubre a la vez `ALL` y `DefaultRoles`. El relleno de V30 para instituciones previas se comprueba en el despliegue (§21.1).

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MembershipSchemaTest`
Expected: FAIL de compilación (`SettingKeys.BILLING_HOLD_DAYS` no existe).

- [ ] **Step 3: Escribir la migración**

`backend/src/main/resources/db/migration/V30__membership.sql`:

```sql
-- Cobros, subproyecto B: membresía de la institución, alta pública y libro mayor.
-- Spec docs/superpowers/specs/2026-10-14-cobros-b-membresias-de-institucion-diseno.md §3; desviaciones R9 del plan
-- docs/superpowers/plans/2026-10-14-cobros-b-membresias-de-institucion.md.
-- Tablas GLOBALES sin RLS ni GRANT (default privileges), como V27: registros de dinero que lista el portal y que no entran en el
-- respaldo de la institución. tenant_id con cascada (enmienda E1 de A): las pruebas borran sus instituciones.

CREATE TABLE membership_offer (
  tenant_id         uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  enabled           boolean NOT NULL DEFAULT false,
  price_cents       int NOT NULL DEFAULT 0 CHECK (price_cents BETWEEN 0 AND 100000),
  title             text CHECK (title IS NULL OR length(title) <= 80),
  benefits          text CHECK (benefits IS NULL OR length(benefits) <= 600),
  paypal_plan_id    text,                 -- plan de PayPal del precio actual (NULL con precio 0 o aún sin crear)
  paypal_plan_price int,                  -- precio con el que se creó ese plan
  updated_at        timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE member_subscription (
  id                     uuid PRIMARY KEY,
  tenant_id              uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id                uuid NOT NULL,                       -- app_user de la institución (sin FK: tabla con RLS)
  price_cents            int NOT NULL CHECK (price_cents >= 0),   -- precio al contratar: se respeta aunque cambie la oferta
  status                 text NOT NULL CHECK (status IN ('PENDING','ACTIVE','PAST_DUE','CANCELLED','EXPIRED')),
  source                 text NOT NULL CHECK (source IN ('PAYPAL','FREE','MANUAL')),
  paypal_subscription_id text UNIQUE,
  paypal_plan_id         text,
  current_period_start   timestamptz,
  current_period_end     timestamptz,
  cancel_at_period_end   boolean NOT NULL DEFAULT false,
  expiring_notified_at   timestamptz,                         -- aviso «a punto de vencer» ya enviado (R9)
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX member_sub_one_open ON member_subscription (tenant_id, user_id) WHERE status IN ('PENDING','ACTIVE','PAST_DUE');
CREATE INDEX member_sub_open_idx ON member_subscription (status, updated_at) WHERE status IN ('PENDING','ACTIVE','PAST_DUE');
CREATE INDEX member_sub_tenant_idx ON member_subscription (tenant_id, created_at DESC);

ALTER TABLE billing_payment DROP CONSTRAINT billing_payment_kind_check;
ALTER TABLE billing_payment ADD CONSTRAINT billing_payment_kind_check CHECK (kind IN ('PLATFORM_PLAN','MEMBERSHIP'));
ALTER TABLE billing_payment ADD COLUMN member_subscription_id uuid REFERENCES member_subscription(id);
CREATE INDEX billing_payment_member_idx ON billing_payment (tenant_id, paid_at DESC) WHERE kind = 'MEMBERSHIP';

CREATE TABLE ledger_entry (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  kind           text NOT NULL CHECK (kind IN ('SALE','REFUND','REVERSAL','WITHDRAWAL','COMMISSION','ADJUSTMENT')),
  amount_cents   bigint NOT NULL,            -- con signo: SALE +, REFUND/REVERSAL/WITHDRAWAL/COMMISSION −
  available_at   timestamptz NOT NULL,       -- desde cuándo cuenta como disponible
  payment_id     uuid REFERENCES billing_payment(id),
  withdrawal_id  uuid,                       -- lo rellena C al insertar sus asientos
  note           text,
  created_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (payment_id, kind)                  -- un asiento por pago y tipo: idempotencia ante webhooks repetidos
);
CREATE INDEX ledger_entry_tenant ON ledger_entry (tenant_id, created_at DESC);

-- Solo añadir: una corrección es un asiento ADJUSTMENT, nunca un UPDATE. El DELETE queda para la cascada de tenant (pruebas).
CREATE FUNCTION ledger_entry_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'ledger_entry es de solo añadir: registre un asiento ADJUSTMENT';
END
$$;
CREATE TRIGGER ledger_entry_no_update BEFORE UPDATE ON ledger_entry FOR EACH ROW EXECUTE FUNCTION ledger_entry_append_only();

-- ---------------------------------------------------------------- matrícula por membresía (un método por curso)
ALTER TABLE enrol_method DROP CONSTRAINT enrol_method_type_check;
ALTER TABLE enrol_method ADD CONSTRAINT enrol_method_type_check CHECK (type IN ('MANUAL','SELF','COHORT','MEMBERSHIP'));
CREATE UNIQUE INDEX enrol_method_one_membership ON enrol_method (course_id) WHERE type = 'MEMBERSHIP';

-- ---------------------------------------------------------------- el plan Comunidad se puede contratar (spec B §2)
UPDATE billing_plan SET active = true, updated_at = now() WHERE code = 'COMMUNITY';

-- ---------------------------------------------------------------- capability membership:manage (solo el rol admin)
INSERT INTO capability(code, component, risk) VALUES ('membership:manage', 'membership', 2);

-- Mismo bloque que V27: las migraciones corren con el dueño (SUPERUSER en producción), por eso cada consulta filtra por tenant_id.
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
    FOR r IN SELECT id FROM role WHERE tenant_id = t.id AND archetype = 'MANAGER' LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r.id, 'membership:manage', sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
```

> `enrol_method_type_check` y `billing_payment_kind_check` son los nombres que Postgres dio a los `CHECK` en línea de V9 y V27 (`<tabla>_<columna>_check`); `ledger_entry_payment_id_kind_key` es el del `UNIQUE (payment_id, kind)`. Si `\d enrol_method` mostrara otro nombre, usar ese.

- [ ] **Step 4: Capability, error, ajuste y tipo de método**

`Capabilities.java`: junto a `BILLING_MANAGE` añadir `public static final String MEMBERSHIP_MANAGE = "membership:manage";` y `MEMBERSHIP_MANAGE` al final de la lista `ALL` (después de `BILLING_MANAGE`). `DefaultRoles` no cambia: `admin` recibe `Capabilities.ALL`.

`ErrorCode.java`, antes de `INTERNAL_ERROR`:

```java
    MEMBERSHIP_CLOSED(HttpStatus.CONFLICT, "error.membership.closed"),
    MEMBERSHIP_EXISTS(HttpStatus.CONFLICT, "error.membership.exists"),
    MEMBERSHIP_NOT_IN_PLAN(HttpStatus.CONFLICT, "error.membership.not-in-plan"),
```

`messages.properties` (junto a `error.billing.*`):

```properties
error.membership.closed=Las inscripciones de esta institución no están abiertas.
error.membership.exists=Ya tiene una cuenta en esta institución: inicie sesión.
error.membership.not-in-plan=Para vender membresías la institución necesita el plan Comunidad.
```

`messages_en.properties`:

```properties
error.membership.closed=This institution is not accepting new members.
error.membership.exists=You already have an account at this institution: sign in.
error.membership.not-in-plan=Selling memberships requires the Community plan.
```

`SettingKeys.java`: tras `BILLING_PAYOUT_FEE_PCT` añadir `public static final String BILLING_HOLD_DAYS = "billing.hold_days";` y sustituir la lista por
`public static final List<String> BILLING = List.of(BILLING_ANNUAL_DISCOUNT_PCT, BILLING_GRACE_DAYS, BILLING_SALES_CONTACT_URL, BILLING_PAYOUT_FEE_PCT, BILLING_HOLD_DAYS);`

`SettingRegistry.java`, en `DEFINITIONS` tras `BILLING_PAYOUT_FEE_PCT` (cerrar la lista en la nueva línea):

```java
            def(SettingKeys.BILLING_PAYOUT_FEE_PCT, false, range(0, 50)),
            def(SettingKeys.BILLING_HOLD_DAYS, false, range(0, 30)));
```

`EnrolMethod.java`: `public enum Type { MANUAL, SELF, COHORT, MEMBERSHIP }` y el Javadoc de la clase: «manual, autoservicio con clave opcional, sincronizado con una cohorte o con la membresía de la institución».

- [ ] **Step 5: Invariantes y pruebas de A que asumían `COMMUNITY` inactivo**

`RlsInvariantTest.java:46`: la exclusión pasa a
`AND c.table_name NOT IN ('tenant_domain', 'ai_call', 'tenant_subscription', 'billing_payment', 'billing_coupon_redemption', 'membership_offer', 'member_subscription', 'ledger_entry')  -- ai_call y cobros: tablas globales que lista el portal`.

`BackupFlowTest.java`, dentro de `excluded`, tras la línea de cobros de A:

```java
                "membership_offer", "member_subscription", "ledger_entry", // cobros B: dinero global, nunca se restaura (spec cobros B §3)
```

`BillingSchemaTest.java`: el método `seedsFivePlansWithFixedIdsAndOnlyFourActive` pasa a llamarse `seedsFivePlansWithFixedIdsAllActiveSinceV30` y su segunda aserción a `...isEqualTo(5);`.

`PlanCatalogTest.java:54`: `.doesNotContain("\"code\":\"COMMUNITY\"");` → `.contains("\"code\":\"COMMUNITY\"");`.

`SubscriptionFlowTest.java`: en `restoreCatalog` (líneas 26-31) el Javadoc pasa a «(Comunidad activo desde V30, sin ids de PayPal)» y la primera sentencia a `"UPDATE billing_plan SET active = true WHERE code = 'COMMUNITY'"`. En `checkoutValidatesPlanPeriodAndConfiguration` las cinco primeras líneas pasan a:

```java
        platformPatch("/api/platform/billing/plans/" + plans.byCode("COMMUNITY").orElseThrow().id(), "{\"active\":false}");
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"COMMUNITY\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(422);   // inactivo
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"FREE\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(422);
        platformPatch("/api/platform/billing/plans/" + plans.byCode("COMMUNITY").orElseThrow().id(), "{\"active\":true}");
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"COMMUNITY\",\"period\":\"ANNUAL\"}").getResponse().getStatus()).isEqualTo(422);   // solo mensual
```

(se borra la línea que lo volvía a desactivar).

- [ ] **Step 6: Ejecutar la prueba nueva, las de invariantes y las de cobros**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipSchemaTest,RlsInvariantTest,BackupFlowTest,ModularityTest,cloud/aulasvirtuales/lms/billing/**/*Test'`
Expected: PASS (las de A en verde con `COMMUNITY` activo).

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/resources/db/migration/V30__membership.sql backend/src/main/java/cloud/aulasvirtuales/lms/access/Capabilities.java backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/java/cloud/aulasvirtuales/lms/settings backend/src/main/java/cloud/aulasvirtuales/lms/enrollment/internal/domain/EnrolMethod.java backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/test/java/cloud/aulasvirtuales/lms/membership/MembershipSchemaTest.java backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(membership): migración V30 con oferta, suscripciones de miembros y libro mayor; capability membership:manage; Comunidad activo; billing.hold_days

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 2: `billing` para B: pasarela PayPal, términos, SPI de suscripciones ajenas, pagos de membresía y retención en el portal

**Files:**
- Create: `B/billing/PayPalGateway.java`, `B/billing/BillingTerms.java`, `B/billing/PayPalStatus.java`, `B/billing/MembershipPayments.java`, `B/billing/PayPalSubscriptionHandler.java`
- Create: `B/billing/internal/PayPalGatewayImpl.java`, `B/billing/internal/MembershipPaymentsImpl.java`
- Modify: `B/billing/internal/PayPalWebhookService.java` (archivo completo abajo), `B/billing/internal/BillingReconciler.java` (barrido de los manejadores), `B/billing/internal/PaymentStore.java`, `B/billing/internal/PlatformBillingQueries.java:69-77`, `B/billing/internal/BillingSettings.java`, `B/billing/internal/PlanCatalogService.java:87` (`productId` visible en el paquete), `B/billing/internal/SubscriptionService.java:556-558` (`notCharging`), `B/billing/internal/web/PlatformBillingController.java:89-99,179-184`, `B/billing/internal/web/BillingDtos.java:563-574`
- Create (test): `T/support/RecordingPayPalHandler.java`; Modify (test): `T/support/FakePayPal.java` (`planPrice`)
- Test: `T/billing/internal/MembershipBillingApiTest.java`

**Interfaces:**
- Produces (raíz de `billing`):

```java
public interface PayPalGateway {
    record RemoteSubscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId) { }
    boolean configured();
    String createMonthlyPlan(String name, int priceCents);
    RemoteSubscription createSubscription(String planId, String customId, String returnUrl, String cancelUrl);
    RemoteSubscription getSubscription(String id);
    void cancelSubscription(String id, String reason);
}
public interface BillingTerms { int graceDays(); int holdDays(); }
public enum PayPalStatus { APPROVAL_PENDING, APPROVED, ACTIVE, SUSPENDED, CANCELLED, EXPIRED, UNKNOWN; static PayPalStatus of(String); boolean notCharging(); boolean cancellable(); }
public interface MembershipPayments {
    record MembershipPayment(UUID id, UUID memberSubscriptionId, int amountCents, String status, Instant paidAt, Instant refundedAt) { }
    Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt);
    List<MembershipPayment> page(UUID tenantId, int page, int size);
    long count(UUID tenantId);
}
public interface PayPalSubscriptionHandler {
    record Sale(String saleId, int amountCents, Instant paidAt) { }
    record Event(String type, String subscriptionId, Sale sale) { }
    record Reversal(UUID paymentId, UUID tenantId, String kind, long amountCents) { }
    record Result(boolean handled, String note) { NOT_MINE; static Result handled(String note); }
    Result onEvent(Event event);
    void onPaymentReversed(Reversal reversal);
    void sweep();
}
```

- Produces (interno): `PaymentStore.insertMembershipIfAbsent(UUID id, UUID tenantId, UUID memberSubscriptionId, int amountCents, String saleId, Instant paidAt): boolean`, `membershipPage(UUID, int, int)`, `membershipCount(UUID)`; `ofTenant` y el historial del portal solo con `kind = 'PLATFORM_PLAN'` (R11); `BillingSettings implements BillingTerms` con `holdDays()`; `BillingSettingsView/Update` con `holdDays`.
- Consumes: `PayPalClient.createPlan/createSubscription/getSubscription/cancelSubscription`, `PayPalConfigProvider.current()`, `PlanCatalogService.productId(PayPalConfig)`.

- [ ] **Step 1: Dobles de prueba**

`T/support/RecordingPayPalHandler.java` (componente escaneado como `RecordingEmailSender`: no crea otro contexto):

```java
package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Manejador de suscripciones ajenas para las pruebas de billing: solo reclama los ids de PayPal «armados» (el resto, NOT_MINE, así
 * no interfiere con el manejador real de membresías) y registra eventos, reversiones y barridos. Llamar a {@link #reset()} en cada prueba.
 */
@Component
public class RecordingPayPalHandler implements PayPalSubscriptionHandler {
    private final Set<String> armed = ConcurrentHashMap.newKeySet();
    private final List<Event> events = new CopyOnWriteArrayList<>();
    private final List<Reversal> reversals = new CopyOnWriteArrayList<>();
    private final AtomicInteger sweeps = new AtomicInteger();

    public void reset() { armed.clear(); events.clear(); reversals.clear(); sweeps.set(0); }
    public void arm(String paypalSubscriptionId) { armed.add(paypalSubscriptionId); }
    public List<Event> events() { return List.copyOf(events); }
    public List<Reversal> reversals() { return List.copyOf(reversals); }
    public int sweeps() { return sweeps.get(); }

    @Override
    public Result onEvent(Event event) {
        if (event.subscriptionId() == null || !armed.contains(event.subscriptionId())) return Result.NOT_MINE;
        events.add(event);
        return Result.handled("recorded");
    }

    @Override
    public void onPaymentReversed(Reversal reversal) { reversals.add(reversal); }

    @Override
    public void sweep() { sweeps.incrementAndGet(); }
}
```

`T/support/FakePayPal.java`, junto a `planCount()`:

```java
    /** Precio («15.00») con el que se creó el plan de facturación, o vacío si no existe. */
    public Optional<String> planPrice(String planId) {
        return Optional.ofNullable(plans.get(planId))
                .map(n -> n.path("billing_cycles").path(0).path("pricing_scheme").path("fixed_price").path("value").asString(null));
    }
```

- [ ] **Step 2: Escribir la prueba**

`T/billing/internal/MembershipBillingApiTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.RecordingPayPalHandler;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class MembershipBillingApiTest extends BillingTestSupport {

    @Autowired PayPalGateway gateway;
    @Autowired BillingTerms terms;
    @Autowired PaymentStore payments;
    @Autowired PayPalEventStore eventStore;
    @Autowired BillingReconciler reconciler;
    @Autowired RecordingPayPalHandler recording;

    @BeforeEach
    void resetRecording() { recording.reset(); }

    @AfterEach
    void restore() {
        settings.clear(rootId, SettingKeys.BILLING_HOLD_DAYS);
        recording.reset();
    }

    private MvcTestResult webhook(String eventId, String type, String resourceJson) {
        return mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(FakePayPal.get().webhookEvent(eventId, type, resourceJson))
                .header("PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID()).header("PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z")
                .header("PAYPAL-TRANSMISSION-SIG", "ok").header("PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert").header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .exchange();
    }

    private static String eventId() { return "WH-B-" + UUID.randomUUID(); }

    @Test
    void gatewayCreatesMonthlyPlansAndSubscriptionsAndCancelsOnlyWhatPayPalAllows() {
        assertThat(gateway.configured()).isTrue();
        String plan = gateway.createMonthlyPlan("Aulas Virtuales · Membresía de prueba", 1550);
        assertThat(FakePayPal.get().planPrice(plan)).contains("15.50");
        PayPalGateway.RemoteSubscription s = gateway.createSubscription(plan, "custom-1", "https://x.test/unirse/retorno?sub=1", "https://x.test/unirse");
        assertThat(s.status()).isEqualTo("APPROVAL_PENDING");
        assertThat(s.approveUrl()).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        assertThat(FakePayPal.get().subscription(s.id()).orElseThrow().customId()).isEqualTo("custom-1");
        assertThatThrownBy(() -> gateway.cancelSubscription(s.id(), "prueba"))   // como PayPal: una APPROVAL_PENDING no se cancela (422)
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.PAYPAL_ERROR));
        FakePayPal.get().activate(s.id());
        assertThat(PayPalStatus.of(gateway.getSubscription(s.id()).status())).isEqualTo(PayPalStatus.ACTIVE);
        gateway.cancelSubscription(s.id(), "prueba");
        assertThat(PayPalStatus.of(gateway.getSubscription(s.id()).status()).notCharging()).isTrue();
        assertThat(PayPalStatus.of("ALGO_NUEVO")).isEqualTo(PayPalStatus.UNKNOWN);
        assertThat(PayPalStatus.SUSPENDED.cancellable()).isTrue();
        assertThat(PayPalStatus.APPROVAL_PENDING.cancellable()).isFalse();
    }

    @Test
    void eventsOfUnknownPlatformSubscriptionsAreOfferedToTheHandlersByPayPalId() {
        recording.arm("I-member-1");
        String claimed = eventId();
        assertThat(webhook(claimed, "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-member-1\",\"custom_id\":\"" + UUID.randomUUID() + "\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(recording.events()).extracting(PayPalSubscriptionHandler.Event::type).containsExactly("BILLING.SUBSCRIPTION.ACTIVATED");
        assertThat(eventStore.errorOf(claimed)).contains("recorded");
        String nobody = eventId();
        assertThat(webhook(nobody, "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-nobody\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(nobody)).contains(PayPalWebhookService.UNKNOWN_SUBSCRIPTION);
        assertThat(recording.events()).hasSize(1);
    }

    @Test
    void salesOfForeignSubscriptionsReachTheHandlerParsedAndBillingDoesNotRecordThem() {
        recording.arm("I-member-2");
        webhook(eventId(), "PAYMENT.SALE.COMPLETED",
                "{\"id\":\"SALE-M-1\",\"billing_agreement_id\":\"I-member-2\",\"amount\":{\"total\":\"12.34\",\"currency\":\"USD\"},\"create_time\":\"2026-10-14T10:00:00Z\"}");
        PayPalSubscriptionHandler.Event e = recording.events().get(0);
        assertThat(e.subscriptionId()).isEqualTo("I-member-2");
        assertThat(e.sale()).isEqualTo(new PayPalSubscriptionHandler.Sale("SALE-M-1", 1234, Instant.parse("2026-10-14T10:00:00Z")));
        assertThat(payments.bySaleId("SALE-M-1")).isEmpty();
        webhook(eventId(), "PAYMENT.SALE.COMPLETED", "{\"id\":\"SALE-M-2\",\"billing_agreement_id\":\"I-member-2\",\"amount\":{\"total\":\"99999999999.00\"}}");
        assertThat(recording.events().get(1).sale()).isNull();   // importe que no cabe en centavos int: venta inválida, el manejador decide
    }

    @Test
    void aRefundOfAMembershipPaymentMarksItRefundedOnceInsideTheHandlersTransaction() {
        UUID member = UUID.randomUUID();
        UUID pay = UUID.randomUUID();
        String sale = "SALE-MR-" + pay;
        superuser("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source) VALUES ('%s', '%s', '%s', 1500, 'ACTIVE', 'PAYPAL')"
                        .formatted(member, t.tenantId(), t.adminUserId()),
                "INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', 1500, '%s', 'COMPLETED', now())"
                        .formatted(pay, t.tenantId(), member, sale));
        assertThat(platformPost("/api/platform/billing/payments/" + pay + "/refunded", "{}").getResponse().getStatus()).isEqualTo(409);   // R11
        assertThat(webhook(eventId(), "PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-1\",\"sale_id\":\"" + sale + "\",\"amount\":{\"total\":\"5.00\"}}").getResponse().getStatus()).isEqualTo(200);
        assertThat(payments.byId(pay).orElseThrow().status()).isEqualTo("REFUNDED");
        assertThat(recording.reversals()).containsExactly(new PayPalSubscriptionHandler.Reversal(pay, t.tenantId(), "REFUND", 500));
        assertThat(TenantApi.body(api.get(admin, "/api/tenant/billing"))).doesNotContain(pay.toString());
        assertThat(TenantApi.body(platformGet("/api/platform/billing/payments?tenantId=" + t.tenantId()))).doesNotContain(pay.toString());
    }

    @Test
    void theScheduledSweepAlsoRunsTheHandlersSweep() {
        int before = recording.sweeps();
        reconciler.tick();
        assertThat(recording.sweeps()).isEqualTo(before + 1);
    }

    @Test
    void holdDaysDefaultToSevenAndAreEditableFromThePortal() {
        assertThat(terms.holdDays()).isEqualTo(7);
        assertThat(terms.graceDays()).isEqualTo(7);
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/billing/settings"), "$.holdDays")).isEqualTo(7);
        assertThat(TenantApi.<Integer>json(platformPut("/api/platform/billing/settings", "{\"holdDays\":3}"), "$.holdDays")).isEqualTo(3);
        assertThat(terms.holdDays()).isEqualTo(3);
        assertThat(platformPut("/api/platform/billing/settings", "{\"holdDays\":31}").getResponse().getStatus()).isEqualTo(422);
    }
}
```

- [ ] **Step 3: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MembershipBillingApiTest`
Expected: FAIL de compilación (`PayPalGateway`, `BillingTerms`, `PayPalSubscriptionHandler` no existen).

- [ ] **Step 4: API pública de `billing`**

`B/billing/PayPalGateway.java`:

```java
package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;

/**
 * PayPal (Subscriptions v1) para otros módulos (membresías, cobros B): delega en el cliente y la configuración de billing. Toda
 * llamada es HTTP y nunca debe hacerse dentro de una transacción de base de datos. Sin credenciales lanza
 * {@code DomainException(PAYPAL_NOT_CONFIGURED)}; si PayPal falla, {@code DomainException(PAYPAL_ERROR)} con la propiedad
 * {@code status} (HTTP de PayPal; 404 = PayPal no conoce la suscripción).
 */
public interface PayPalGateway {

    record RemoteSubscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId) { }

    boolean configured();

    /** Plan mensual en el producto común de la plataforma (lo crea si falta). Precio en centavos USD (> 0); nombre ≤ 127 caracteres. */
    String createMonthlyPlan(String name, int priceCents);

    RemoteSubscription createSubscription(String planId, String customId, String returnUrl, String cancelUrl);

    RemoteSubscription getSubscription(String id);

    /** PayPal solo admite cancelar ACTIVE o SUSPENDED: con cualquier otro estado responde 422 y aquí se lanza PAYPAL_ERROR. */
    void cancelSubscription(String id, String reason);
}
```

`B/billing/BillingTerms.java`:

```java
package cloud.aulasvirtuales.lms.billing;

/** Términos de cobro configurables en el portal que otros módulos necesitan (spec A §4.1, spec B §2). */
public interface BillingTerms {
    /** Días que se conserva el derecho tras un pago fallido ({@code billing.grace_days}, 7 por defecto). */
    int graceDays();
    /** Días que un cobro tarda en contar como disponible para retirar ({@code billing.hold_days}, 7 por defecto). */
    int holdDays();
}
```

`B/billing/PayPalStatus.java`:

```java
package cloud.aulasvirtuales.lms.billing;

/** Estado de una suscripción en PayPal y las dos reglas que comparten planes de plataforma y membresías (spec B §4.3, R2). */
public enum PayPalStatus {
    APPROVAL_PENDING, APPROVED, ACTIVE, SUSPENDED, CANCELLED, EXPIRED, UNKNOWN;

    public static PayPalStatus of(String remote) {
        if (remote == null || remote.isBlank()) return UNKNOWN;
        try {
            return valueOf(remote);
        } catch (IllegalArgumentException e) {
            return UNKNOWN;
        }
    }

    /** No cobra ni puede cobrar sin una nueva aprobación. APPROVED (transitorio) cuenta como viva. */
    public boolean notCharging() { return this == CANCELLED || this == EXPIRED || this == APPROVAL_PENDING; }

    /** Solo estas admiten la baja en PayPal; cancelar cualquier otra responde 422 SUBSCRIPTION_STATUS_INVALID. */
    public boolean cancellable() { return this == ACTIVE || this == SUSPENDED; }
}
```

`B/billing/MembershipPayments.java`:

```java
package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Cobros de membresías en {@code billing_payment} (kind MEMBERSHIP), para el módulo de membresías (spec B §3, §4.5). */
public interface MembershipPayments {

    record MembershipPayment(UUID id, UUID memberSubscriptionId, int amountCents, String status, Instant paidAt, Instant refundedAt) { }

    /**
     * Inserta el cobro si su venta de PayPal es nueva y devuelve su id; vacío si la venta ya estaba registrada. Se une a la
     * transacción del llamador: así el asiento del libro mayor entra en la misma transacción (spec B §4.5).
     */
    Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt);

    /** Cobros de membresía de la institución, el más reciente primero. */
    List<MembershipPayment> page(UUID tenantId, int page, int size);

    long count(UUID tenantId);
}
```

`B/billing/PayPalSubscriptionHandler.java`:

```java
package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;
import java.util.UUID;

/**
 * SPI para las suscripciones de PayPal que no son planes de plataforma (membresías, cobros B, R1). La implementa otro módulo;
 * billing la consulta sin depender de él. Todo corre en la hebra del webhook o del repaso, sin transacción abierta salvo
 * {@link #onPaymentReversed}; una excepción hace que el webhook responda 500 y PayPal reintente.
 */
public interface PayPalSubscriptionHandler {

    /** Venta ya validada: id, importe en centavos (cabe en int) e instante del cobro. */
    record Sale(String saleId, int amountCents, Instant paidAt) { }

    /**
     * Evento de una suscripción que billing no conoce. {@code subscriptionId} es el id de PayPal verificado ({@code resource.id} o
     * {@code billing_agreement_id}), nunca {@code custom_id}. {@code sale} solo en PAYMENT.SALE.COMPLETED y nula si la venta no
     * traía id o un importe válido.
     */
    record Event(String type, String subscriptionId, Sale sale) { }

    /** Reembolso ({@code REFUND}) o reversión ({@code REVERSAL}) de un pago de membresía; importe positivo en centavos. */
    record Reversal(UUID paymentId, UUID tenantId, String kind, long amountCents) { }

    /** {@code handled=false}: la suscripción no es de este manejador. {@code note} se guarda junto al evento (null = sin nota). */
    record Result(boolean handled, String note) {
        public static final Result NOT_MINE = new Result(false, null);
        public static Result handled(String note) { return new Result(true, note); }
    }

    Result onEvent(Event event);

    /** Se llama dentro de la transacción en la que billing marca el pago REFUNDED; debe ser idempotente (PayPal reenvía). */
    void onPaymentReversed(Reversal reversal);

    /** Barrido del repaso programado de billing, bajo su candado de sesión y sin transacción exterior. */
    void sweep();
}
```

- [ ] **Step 5: Implementaciones internas**

`B/billing/internal/PayPalGatewayImpl.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.springframework.stereotype.Component;

/** {@link PayPalGateway} sobre el cliente de A. El producto de PayPal es el común de la plataforma ({@link PlanCatalogService#productId}). */
@Component
class PayPalGatewayImpl implements PayPalGateway {

    private static final int MAX_PLAN_NAME = 127;
    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final PlanCatalogService catalog;

    PayPalGatewayImpl(PayPalClient paypal, PayPalConfigProvider config, PlanCatalogService catalog) {
        this.paypal = paypal;
        this.config = config;
        this.catalog = catalog;
    }

    @Override
    public boolean configured() { return config.current().configured(); }

    @Override
    public String createMonthlyPlan(String name, int priceCents) {
        if (priceCents <= 0) throw new IllegalArgumentException("priceCents debe ser > 0");
        PayPalConfig c = requireConfigured();
        String safe = name.length() > MAX_PLAN_NAME ? name.substring(0, MAX_PLAN_NAME) : name;
        return paypal.createPlan(c, catalog.productId(c), safe, priceCents, "MONTH");
    }

    @Override
    public RemoteSubscription createSubscription(String planId, String customId, String returnUrl, String cancelUrl) {
        return view(paypal.createSubscription(requireConfigured(), planId, customId, null, returnUrl, cancelUrl));
    }

    @Override
    public RemoteSubscription getSubscription(String id) { return view(paypal.getSubscription(requireConfigured(), id)); }

    @Override
    public void cancelSubscription(String id, String reason) { paypal.cancelSubscription(requireConfigured(), id, reason); }

    private PayPalConfig requireConfigured() {
        PayPalConfig c = config.current();
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);
        return c;
    }

    private static RemoteSubscription view(PayPalClient.Subscription s) {
        return new RemoteSubscription(s.id(), s.status(), s.approveUrl(), s.startTime(), s.nextBillingTime(), s.planId());
    }
}
```

`B/billing/internal/MembershipPaymentsImpl.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class MembershipPaymentsImpl implements MembershipPayments {

    private final PaymentStore payments;

    MembershipPaymentsImpl(PaymentStore payments) { this.payments = payments; }

    @Override
    public Optional<UUID> recordSale(UUID tenantId, UUID memberSubscriptionId, int amountCents, String paypalSaleId, Instant paidAt) {
        UUID id = UUID.randomUUID();
        return payments.insertMembershipIfAbsent(id, tenantId, memberSubscriptionId, amountCents, paypalSaleId, paidAt) ? Optional.of(id) : Optional.empty();
    }

    @Override
    public List<MembershipPayment> page(UUID tenantId, int page, int size) { return payments.membershipPage(tenantId, page, size); }

    @Override
    public long count(UUID tenantId) { return payments.membershipCount(tenantId); }
}
```

`PaymentStore.java`: en `ofTenant` la consulta pasa a `"SELECT " + COLS + " FROM billing_payment WHERE tenant_id = :t AND kind = 'PLATFORM_PLAN' ORDER BY paid_at DESC LIMIT :l"` y se añaden (con el import `cloud.aulasvirtuales.lms.billing.MembershipPayments`):

```java
    /** Cobro de membresía (cobros B). {@code true} si se insertó ahora; un mismo paypal_sale_id nunca entra dos veces. Se une a la transacción del llamador. */
    @Transactional
    public boolean insertMembershipIfAbsent(UUID id, UUID tenantId, UUID memberSubscriptionId, int amountCents, String saleId, Instant paidAt) {
        return jdbc.sql("""
                INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at)
                VALUES (:id, :tenant, :msub, 'MEMBERSHIP', :amount, :sale, 'COMPLETED', :paid) ON CONFLICT (paypal_sale_id) DO NOTHING""")
                .param("id", id).param("tenant", tenantId).param("msub", memberSubscriptionId).param("amount", amountCents).param("sale", saleId)
                .param("paid", SubscriptionStore.odt(paidAt)).update() == 1;
    }

    @Transactional(readOnly = true)
    public List<MembershipPayments.MembershipPayment> membershipPage(UUID tenantId, int page, int size) {
        return jdbc.sql("""
                SELECT id, member_subscription_id, amount_cents, status, paid_at, refunded_at FROM billing_payment
                 WHERE tenant_id = :t AND kind = 'MEMBERSHIP' ORDER BY paid_at DESC, id OFFSET :off LIMIT :size""")
                .param("t", tenantId).param("off", (long) Math.max(0, page) * size).param("size", size)
                .query((rs, n) -> new MembershipPayments.MembershipPayment(rs.getObject("id", UUID.class), rs.getObject("member_subscription_id", UUID.class),
                        rs.getInt("amount_cents"), rs.getString("status"), SubscriptionStore.ts(rs, "paid_at"), SubscriptionStore.ts(rs, "refunded_at"))).list();
    }

    @Transactional(readOnly = true)
    public long membershipCount(UUID tenantId) {
        return jdbc.sql("SELECT count(*) FROM billing_payment WHERE tenant_id = :t AND kind = 'MEMBERSHIP'").param("t", tenantId).query(Long.class).single();
    }
```

`PlatformBillingQueries.payments`: añadir `AND b.kind = 'PLATFORM_PLAN'` tras la condición de `tenant_id` (R11).

`PlanCatalogService.java:87`: `private String productId(PayPalConfig c)` → `String productId(PayPalConfig c)` (visible en el paquete; el Javadoc no cambia).

`SubscriptionService.java:556-558`: el cuerpo de `notCharging` pasa a `return cloud.aulasvirtuales.lms.billing.PayPalStatus.of(remoteStatus).notCharging();` (misma regla, un solo sitio).

`BillingSettings.java`: `public class BillingSettings implements cloud.aulasvirtuales.lms.billing.BillingTerms`, `@Override` en `graceDays()` y nuevo `@Override public int holdDays() { return intOr(SettingKeys.BILLING_HOLD_DAYS, 7); }`.

`BillingDtos.java`: `BillingSettingsView(int annualDiscountPct, int graceDays, String salesContactUrl, int payoutFeePct, int holdDays)` y en `BillingSettingsUpdate` el componente final `@Min(0) @Max(30) Integer holdDays` con `if (holdDays != null) m.put(SettingKeys.BILLING_HOLD_DAYS, holdDays.toString());` en `toValues()`.

`PlatformBillingController.java`: `getSettings()` devuelve `new BillingSettingsView(settings.annualDiscountPct(), settings.graceDays(), settings.salesContactUrl().orElse(null), settings.payoutFeePct(), settings.holdDays())`; en `refunded(...)`, tras obtener `p`: `if ("MEMBERSHIP".equals(p.kind())) throw new DomainException(ErrorCode.BILLING_STATE);   // R11: los reembolsos de membresías entran por webhook`.

- [ ] **Step 6: Webhook con despacho a los manejadores**

`B/billing/internal/PayPalWebhookService.java` completo:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Webhook de PayPal (spec A §7): verifica, deduplica por id y despacha. Devuelve el código HTTP a responder. No es transaccional: el
 * procesamiento es leer, llamar a PayPal ({@code reconcile}) y escribir en transacciones cortas, y nunca sostiene una conexión
 * mientras espera a PayPal. Nunca registra el cuerpo ni las cabeceras. Las suscripciones que no son planes de plataforma se ofrecen,
 * siempre por su id de PayPal, a los {@link PayPalSubscriptionHandler} (membresías, spec B R1).
 */
@Service
public class PayPalWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookService.class);
    /** Tope del cuerpo en bytes (spec §7); el controlador lee a lo sumo uno más para saber si se pasó. */
    public static final int MAX_BODY = 64 * 1024;
    static final String UNKNOWN_SUBSCRIPTION = "unknown subscription";

    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final PayPalEventStore events;
    private final SubscriptionStore subs;
    private final SubscriptionService subscriptions;
    private final PaymentStore payments;
    private final BillingNotifier notifier;
    private final ObjectMapper mapper;
    private final ObjectProvider<PayPalSubscriptionHandler> handlers;
    private final TransactionTemplate tx;

    PayPalWebhookService(PayPalClient paypal, PayPalConfigProvider config, PayPalEventStore events, SubscriptionStore subs, SubscriptionService subscriptions,
                         PaymentStore payments, BillingNotifier notifier, ObjectMapper mapper, ObjectProvider<PayPalSubscriptionHandler> handlers,
                         PlatformTransactionManager txManager) {
        this.paypal = paypal;
        this.config = config;
        this.events = events;
        this.subs = subs;
        this.subscriptions = subscriptions;
        this.payments = payments;
        this.notifier = notifier;
        this.mapper = mapper;
        this.handlers = handlers;
        this.tx = new TransactionTemplate(txManager);
    }

    /** @param rawBody el cuerpo tal cual llegó, o {@code null} si superó {@link #MAX_BODY} */
    public int handle(Map<String, String> headers, byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0 || rawBody.length > MAX_BODY) return 401;
        PayPalConfig c = config.current();
        if (!paypal.verifyWebhookSignature(c, headers, rawBody)) return 401;
        JsonNode n;
        try {
            n = mapper.readTree(rawBody);
        } catch (JacksonException e) {
            return 401;
        }
        if (n == null || !n.isObject()) return 401;
        String id = n.path("id").asString("");
        String type = n.path("event_type").asString("");
        if (id.isBlank() || type.isBlank()) return 401;
        JsonNode resource = n.path("resource");
        String resourceId = resource.path("id").asString(null);
        try {
            if (!events.insertIfAbsent(id, type, resourceId) && events.isProcessed(id)) return 200;   // duplicado ya procesado
            events.markDone(id, process(type, resource));
            return 200;
        } catch (RuntimeException e) {
            log.warn("Webhook PayPal {} ({}) falló: {}", id, type, e.getClass().getSimpleName());
            try {
                events.markProcessed(id, e.getClass().getSimpleName());   // processed_at sigue NULL: PayPal reintenta y se reprocesa
            } catch (RuntimeException ignored) {
                // sin base de datos tampoco hay dónde anotarlo: el 500 basta para que PayPal reintente
            }
            return 500;
        }
    }

    /** @return nota para guardar junto al evento ya procesado ({@code null} = sin nota) */
    private String process(String type, JsonNode resource) {
        return switch (type) {
            case "BILLING.SUBSCRIPTION.ACTIVATED", "BILLING.SUBSCRIPTION.UPDATED", "BILLING.SUBSCRIPTION.RE-ACTIVATED",
                 "BILLING.SUBSCRIPTION.CANCELLED", "BILLING.SUBSCRIPTION.EXPIRED" -> {
                String paypalId = resource.path("id").asString(null);
                yield withSub(paypalId, s -> { subscriptions.reconcile(s); return null; }, new PayPalSubscriptionHandler.Event(type, paypalId, null));
            }
            case "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "BILLING.SUBSCRIPTION.SUSPENDED" -> {
                String paypalId = resource.path("id").asString(null);
                yield withSub(paypalId, s -> { subscriptions.markPastDue(s); return null; }, new PayPalSubscriptionHandler.Event(type, paypalId, null));
            }
            case "PAYMENT.SALE.COMPLETED" -> {
                String paypalId = resource.path("billing_agreement_id").asString(null);
                PayPalSubscriptionHandler.Sale sale = parseSale(resource);
                yield withSub(paypalId, s -> saleCompleted(s, sale), new PayPalSubscriptionHandler.Event(type, paypalId, sale));
            }
            case "PAYMENT.SALE.REFUNDED", "PAYMENT.SALE.REVERSED" -> saleReversed(type, resource);
            default -> null;   // otros tipos: se guardan y se marcan procesados sin acción
        };
    }

    /** Suscripción de plataforma por su id de PayPal; si no lo es, la primera SPI que la reclame; si nadie, «unknown subscription». */
    private String withSub(String paypalId, Function<Sub, String> action, PayPalSubscriptionHandler.Event forward) {
        if (paypalId == null || paypalId.isBlank()) return UNKNOWN_SUBSCRIPTION;
        Optional<Sub> s = subs.byPayPalId(paypalId);
        if (s.isPresent()) return action.apply(s.get());
        for (PayPalSubscriptionHandler h : handlers.orderedStream().toList()) {
            PayPalSubscriptionHandler.Result r = h.onEvent(forward);
            if (r.handled()) return r.note();
        }
        return UNKNOWN_SUBSCRIPTION;
    }

    /** Venta con id e importe válidos (centavos que caben en int), o {@code null}. Sin fecha válida, ahora. */
    static PayPalSubscriptionHandler.Sale parseSale(JsonNode resource) {
        String saleId = resource.path("id").asString("");
        int cents;
        try {
            BigDecimal total = new BigDecimal(resource.path("amount").path("total").asString(""));
            if (total.signum() < 0) return null;
            cents = total.movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
        if (saleId.isBlank()) return null;
        Instant paidAt;
        try {
            paidAt = Instant.parse(resource.path("create_time").asString(""));
        } catch (DateTimeParseException e) {
            paidAt = Instant.now();
        }
        return new PayPalSubscriptionHandler.Sale(saleId, cents, paidAt);
    }

    /**
     * Registra el pago (el sale id es único: un reintento no lo duplica), concilia (extiende el periodo; un PAST_DUE vuelve a ACTIVE) y
     * avisa solo la primera vez. Si PayPal no responde en la conciliación, el pago y el aviso ya están y se relanza el fallo: PayPal
     * reintenta y la conciliación se completa.
     */
    private String saleCompleted(Sub s, PayPalSubscriptionHandler.Sale sale) {
        if (sale == null) {
            log.warn("Venta de PayPal sin id o con importe no válido para la suscripción {}", s.id());
            subscriptions.reconcile(s);
            return "invalid sale";
        }
        boolean inserted = payments.insertIfAbsent(new PaymentStore.Payment(UUID.randomUUID(), s.tenantId(), s.id(), "PLATFORM_PLAN", sale.amountCents(),
                sale.saleId(), "COMPLETED", sale.paidAt(), null));
        RuntimeException failure = null;
        try {
            subscriptions.reconcile(s);
        } catch (RuntimeException e) {
            failure = e;
        }
        if (inserted) notifier.paymentReceived(s, sale.amountCents());
        if (failure != null) throw failure;
        return null;
    }

    /**
     * Reembolso o reversión: el pago pasa a REFUNDED; el derecho no se toca (decisión humana). Un pago de membresía además se ofrece a
     * los manejadores dentro de la MISMA transacción (asiento negativo del libro mayor, R10): o entran los dos o ninguno, y un
     * reintento de PayPal vuelve a ofrecerlo (los manejadores son idempotentes).
     */
    private String saleReversed(String type, JsonNode resource) {
        String saleId = resource.path("sale_id").asString(resource.path("id").asString(null));
        if (saleId == null || saleId.isBlank()) return "unknown payment";
        Optional<PaymentStore.Payment> found = payments.bySaleId(saleId);
        if (found.isEmpty()) return "unknown payment";
        PaymentStore.Payment p = found.get();
        if (!"MEMBERSHIP".equals(p.kind())) {
            payments.markRefunded(p.id());
            return null;
        }
        String kind = type.endsWith("REVERSED") ? "REVERSAL" : "REFUND";
        long amount = refundedCents(resource, p.amountCents());
        tx.executeWithoutResult(st -> {
            payments.markRefunded(p.id());
            handlers.orderedStream().forEach(h -> h.onPaymentReversed(new PayPalSubscriptionHandler.Reversal(p.id(), p.tenantId(), kind, amount)));
        });
        return null;
    }

    /** Importe reembolsado ({@code amount.total} del reembolso) limitado al del pago; si falta o no es válido, el pago entero. */
    static long refundedCents(JsonNode resource, int paymentCents) {
        try {
            long cents = new BigDecimal(resource.path("amount").path("total").asString("")).abs().movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
            return cents > 0 && cents <= paymentCents ? cents : paymentCents;
        } catch (NumberFormatException | ArithmeticException e) {
            return paymentCents;
        }
    }
}
```

`BillingReconciler.java`: añadir el campo `private final ObjectProvider<PayPalSubscriptionHandler> handlers;` (imports `org.springframework.beans.factory.ObjectProvider`, `cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler`), el parámetro final del constructor `ObjectProvider<PayPalSubscriptionHandler> handlers` (asignado), y al final de `run()`:

```java
        // Membresías y demás suscripciones ajenas (cobros B, R4): bajo el mismo candado de sesión y sin transacción exterior.
        for (PayPalSubscriptionHandler h : handlers.orderedStream().toList()) {
            try {
                h.sweep();
            } catch (RuntimeException e) {
                log.warn("Repaso de cobros: barrido de {} fallido ({})", h.getClass().getSimpleName(), e.getClass().getSimpleName());
            }
        }
```

- [ ] **Step 7: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipBillingApiTest,PayPalWebhookTest,BillingReconcilerTest,SubscriptionFlowTest,PlatformBillingControllerTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/test/java/cloud/aulasvirtuales/lms/support/RecordingPayPalHandler.java backend/src/test/java/cloud/aulasvirtuales/lms/support/FakePayPal.java backend/src/test/java/cloud/aulasvirtuales/lms/billing/internal/MembershipBillingApiTest.java
git commit -m "feat(billing): pasarela PayPal y términos para otros módulos, SPI de suscripciones ajenas en webhook y repaso, pagos de membresía y retención

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Módulo `membership`: API pública, stores y libro mayor

**Files:**
- Create: `B/membership/package-info.java`, `B/membership/MemberSource.java`, `B/membership/Memberships.java`, `B/membership/MembershipChanged.java`, `B/membership/Ledger.java`, `B/membership/LedgerBalance.java`
- Create: `B/membership/internal/MembershipJdbc.java`, `B/membership/internal/MembershipOfferStore.java`, `B/membership/internal/MemberSubscriptionStore.java`, `B/membership/internal/LedgerStore.java`, `B/membership/internal/LedgerService.java`
- Modify (test): `T/billing/internal/BillingTestSupport.java` (`grantCommunity`, `revokePlans`)
- Create (test): `T/membership/internal/MembershipTestSupport.java`
- Test: `T/membership/internal/MembershipStoresTest.java`, `T/membership/internal/LedgerServiceTest.java`

**Interfaces:**
- Consumes: `billing.SubscriptionStatus` (mismos estados que la spec), `billing.BillingTerms.holdDays()`.
- Produces (raíz de `membership`):
  - `enum MemberSource { PAYPAL, FREE, MANUAL }`
  - `interface Memberships { boolean isActiveMember(UUID tenantId, UUID userId); List<UUID> activeMemberIds(UUID tenantId); }` (implementación en la Tarea 7)
  - `record MembershipChanged(UUID tenantId, UUID userId)` (se publica SIEMPRE tras el commit)
  - `interface Ledger { LedgerBalance balance(UUID tenantId); }`, `record LedgerBalance(long availableCents, long pendingCents)`
- Produces (interno):
  - `MembershipOfferStore.Offer(UUID tenantId, boolean enabled, int priceCents, String title, String benefits, String paypalPlanId, Integer paypalPlanPrice, Instant updatedAt)` con `Offer.empty(UUID)`; métodos `find(UUID)`, `get(UUID)`, `upsert(UUID, boolean, int, String, String)`, `setPayPalPlan(UUID, int, String): boolean`.
  - `MemberSubscriptionStore.MemberSub(UUID id, UUID tenantId, UUID userId, int priceCents, SubscriptionStatus status, MemberSource source, String paypalSubscriptionId, String paypalPlanId, Instant currentPeriodStart, Instant currentPeriodEnd, boolean cancelAtPeriodEnd, Instant expiringNotifiedAt, Instant createdAt, Instant updatedAt)` con `pending(UUID tenantId, UUID userId, int priceCents, MemberSource)`, `with(SubscriptionStatus, Instant start, Instant end, boolean cancel)`, `withExpiringNotified(Instant)`; métodos `insert`, `update`, `attachPayPal(UUID, String, String)`, `byId`, `byPayPalId`, `openOf(UUID tenantId, UUID userId)`, `latestOf(UUID, UUID)`, `activeOrPastDue(UUID)`, `openForSweep(int)`, `createdLastHour(UUID)`, `page(UUID, SubscriptionStatus, int, int)`, `count(UUID, SubscriptionStatus)`, `mrrCents(UUID)`, `lock(UUID)`.
  - `LedgerStore.Entry(UUID id, UUID tenantId, String kind, long amountCents, Instant availableAt, UUID paymentId, UUID withdrawalId, String note, Instant createdAt)`, `LedgerStore.MonthTotal(String month, long grossCents, long refundsCents)`; métodos `insertIfAbsent(Entry): boolean`, `balance(UUID): LedgerBalance`, `monthly(UUID, Instant since)`, `ofPayment(UUID)`.
  - `LedgerService implements Ledger`: `recordSale(UUID tenantId, UUID paymentId, long amountCents, Instant paidAt): boolean`, `recordReversal(UUID tenantId, UUID paymentId, String kind, long amountCents): boolean`, `recordAdjustment(UUID tenantId, long amountCents, String note): UUID`, `lastMonths(UUID tenantId, int months): List<LedgerStore.MonthTotal>`; constantes `SALE`, `REFUND`, `REVERSAL`, `ADJUSTMENT`.

- [ ] **Step 1: Apoyo de pruebas**

`T/billing/internal/BillingTestSupport.java`: añadir los imports `cloud.aulasvirtuales.lms.billing.SubscriptionPeriod`, `cloud.aulasvirtuales.lms.billing.SubscriptionSource`, `cloud.aulasvirtuales.lms.billing.SubscriptionStatus`, `java.time.Duration`, `java.time.Instant` y los métodos:

```java
    /** Plan Comunidad vigente (MANUAL, 30 días) para la institución: habilita la venta de membresías (cobros B). */
    protected void grantCommunity(UUID tenantId) {
        Instant now = Instant.now();
        subs.insert(new SubscriptionStore.Sub(UUID.randomUUID(), tenantId, plans.byCode("COMMUNITY").orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                SubscriptionSource.MANUAL, SubscriptionStatus.ACTIVE, null, now.minus(Duration.ofDays(1)), now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(30)),
                false, null, null, null, "prueba cobros B", null, now, now));
        entitlementService.invalidate(tenantId);
    }

    /** Vence al instante las suscripciones abiertas de la institución: vuelve al plan FREE (sin venta). */
    protected void revokePlans(UUID tenantId) {
        superuser("UPDATE tenant_subscription SET status = 'EXPIRED' WHERE tenant_id = '" + tenantId + "' AND status IN ('PENDING','ACTIVE','PAST_DUE')");
        entitlementService.invalidate(tenantId);
    }
```

`T/membership/internal/MembershipTestSupport.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Base de las pruebas de membresías: hereda de {@link BillingTestSupport} (mismo contexto de Spring, institución {@code t} con su admin,
 * PayPal apuntando a FakePayPal, limpieza en cascada). Sin anotaciones propias a propósito: otra configuración crearía otro contexto.
 */
public abstract class MembershipTestSupport extends BillingTestSupport {

    @Autowired protected MemberSubscriptionStore memberSubs;
    @Autowired protected MembershipOfferStore offers;
    @Autowired protected RecordingEmailSender mails;

    @BeforeEach
    void setUpMembership() { mails.clear(); }

    /** La institución de la prueba pasa a modo comunidad. */
    protected void community() { grantCommunity(t.tenantId()); }

    /** Fila de suscripción de miembro insertada directamente (sin PayPal ni eventos). */
    protected UUID memberRow(UUID userId, SubscriptionStatus status, MemberSource source, int priceCents) {
        Instant now = Instant.now();
        MemberSub s = new MemberSub(UUID.randomUUID(), t.tenantId(), userId, priceCents, status, source, null, null,
                status == SubscriptionStatus.PENDING ? null : now, status == SubscriptionStatus.PENDING || source == MemberSource.FREE ? null : now.plusSeconds(30L * 86_400),
                false, null, now, now);
        memberSubs.insert(s);
        return s.id();
    }

    /** Cobro de membresía en billing_payment (los asientos del libro mayor lo referencian). */
    protected UUID payment(UUID memberSubscriptionId, int amountCents) {
        UUID id = UUID.randomUUID();
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', %d, 'SALE-T-%s', 'COMPLETED', now())"
                .formatted(id, t.tenantId(), memberSubscriptionId, amountCents, id));
        return id;
    }

    /** Avisos de la institución de prueba de un tipo (la tabla tiene RLS: se cuentan con el superusuario). */
    protected long notices(String type) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + type + "'");
    }
}
```

- [ ] **Step 2: Escribir las pruebas**

`T/membership/internal/MembershipStoresTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class MembershipStoresTest extends MembershipTestSupport {

    @Test
    void memberSubscriptionsRoundTripAndAUserHasAtMostOneOpen() {
        MemberSub p = MemberSub.pending(t.tenantId(), t.adminUserId(), 1500, MemberSource.PAYPAL);
        memberSubs.insert(p);
        memberSubs.attachPayPal(p.id(), "I-store-1", "P-store-1");
        MemberSub read = memberSubs.byPayPalId("I-store-1").orElseThrow();
        assertThat(read.id()).isEqualTo(p.id());
        assertThat(read.paypalPlanId()).isEqualTo("P-store-1");
        assertThat(memberSubs.openOf(t.tenantId(), t.adminUserId())).map(MemberSub::id).contains(p.id());
        assertThatThrownBy(() -> memberSubs.insert(MemberSub.pending(t.tenantId(), t.adminUserId(), 1500, MemberSource.FREE)))
                .isInstanceOf(DataIntegrityViolationException.class);
        Instant end = Instant.now().plusSeconds(3600);
        memberSubs.update(read.with(SubscriptionStatus.CANCELLED, null, end, true));
        assertThat(memberSubs.openOf(t.tenantId(), t.adminUserId())).isEmpty();
        assertThat(memberSubs.latestOf(t.tenantId(), t.adminUserId())).map(MemberSub::status).contains(SubscriptionStatus.CANCELLED);
        assertThat(memberSubs.createdLastHour(t.tenantId())).isEqualTo(1);
    }

    @Test
    void theOfferKeepsItsPayPalPlanOnlyWhileThePriceDoesNotChange() {
        assertThat(offers.get(t.tenantId()).enabled()).isFalse();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", "Todos los cursos");
        assertThat(offers.setPayPalPlan(t.tenantId(), 1500, "P-1")).isTrue();
        assertThat(offers.setPayPalPlan(t.tenantId(), 2000, "P-2")).isFalse();   // condicionado al precio vigente
        offers.upsert(t.tenantId(), false, 1500, "Comunidad", "Todos los cursos");
        assertThat(offers.get(t.tenantId()).paypalPlanId()).isEqualTo("P-1");
        offers.upsert(t.tenantId(), true, 2500, "Comunidad", null);
        MembershipOfferStore.Offer o = offers.get(t.tenantId());
        assertThat(o.paypalPlanId()).isNull();
        assertThat(o.paypalPlanPrice()).isNull();
        assertThat(o.benefits()).isNull();
    }

    @Test
    void mrrCountsOnlyRenewingPaidMembers() {
        String other = api.createUser(admin, "mrr1");
        memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID flagged = memberRow(UUID.fromString(other), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 900);
        MemberSub f = memberSubs.byId(flagged).orElseThrow();
        memberSubs.update(f.with(f.status(), f.currentPeriodStart(), f.currentPeriodEnd(), true));
        assertThat(memberSubs.mrrCents(t.tenantId())).isEqualTo(1500);
        assertThat(memberSubs.count(t.tenantId(), null)).isEqualTo(2);
        assertThat(memberSubs.page(t.tenantId(), SubscriptionStatus.ACTIVE, 0, 10)).hasSize(2);
        assertThat(memberSubs.activeOrPastDue(t.tenantId())).hasSize(2);
    }
}
```

`T/membership/internal/LedgerServiceTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class LedgerServiceTest extends MembershipTestSupport {

    @Autowired LedgerService ledger;

    @AfterEach
    void clearHold() { settings.clear(rootId, SettingKeys.BILLING_HOLD_DAYS); }

    @Test
    void aSaleIsRecordedOncePerPaymentAndHeldForTheHoldDays() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID recent = payment(sub, 1500);
        assertThat(ledger.recordSale(t.tenantId(), recent, 1500, Instant.now().minus(Duration.ofDays(2)))).isTrue();
        assertThat(ledger.recordSale(t.tenantId(), recent, 1500, Instant.now().minus(Duration.ofDays(2)))).isFalse();
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 1500));
        UUID old = payment(sub, 2000);
        ledger.recordSale(t.tenantId(), old, 2000, Instant.now().minus(Duration.ofDays(8)));
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(2000, 1500));
    }

    @Test
    void refundsAreNegativeAvailableAtOnceAndMayLeaveTheBalanceNegative() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID pay = payment(sub, 1500);
        ledger.recordSale(t.tenantId(), pay, 1500, Instant.now());
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 1500)).isTrue();
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 1500)).isFalse();   // webhook repetido
        assertThat(ledger.recordReversal(t.tenantId(), pay, LedgerService.REVERSAL, 1500)).isTrue();   // disputa además del reembolso
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(-3000, 1500));
        assertThatThrownBy(() -> ledger.recordReversal(t.tenantId(), pay, LedgerService.SALE, 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theHoldComesFromTheSetting() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_HOLD_DAYS, "0"));
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        ledger.recordSale(t.tenantId(), payment(sub, 1500), 1500, Instant.now().minusSeconds(1));
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(1500, 0));
    }

    @Test
    void amountsAreLongAndTheLedgerIsAppendOnly() {
        ledger.recordAdjustment(t.tenantId(), 2_000_000_000L, "saldo inicial de prueba");
        ledger.recordAdjustment(t.tenantId(), 2_000_000_000L, "saldo inicial de prueba");
        assertThat(ledger.balance(t.tenantId()).availableCents()).isEqualTo(4_000_000_000L);
        assertThatThrownBy(() -> superuser("UPDATE ledger_entry SET amount_cents = 0 WHERE tenant_id = '" + t.tenantId() + "'")).hasStackTraceContaining("solo añadir");
    }

    @Test
    void lastMonthsReturnsTheRequestedMonthsInOrderWithZeros() {
        UUID sub = memberRow(t.adminUserId(), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500);
        UUID pay = payment(sub, 1500);
        ledger.recordSale(t.tenantId(), pay, 1500, Instant.now());
        ledger.recordReversal(t.tenantId(), pay, LedgerService.REFUND, 500);
        List<LedgerStore.MonthTotal> months = ledger.lastMonths(t.tenantId(), 12);
        assertThat(months).hasSize(12);
        assertThat(months.get(11)).isEqualTo(new LedgerStore.MonthTotal(YearMonth.now(ZoneOffset.UTC).toString(), 1500, 500));
        assertThat(months.get(0).grossCents()).isZero();
        assertThat(months.get(0).month()).isEqualTo(YearMonth.now(ZoneOffset.UTC).minusMonths(11).toString());
    }
}
```

- [ ] **Step 3: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipStoresTest,LedgerServiceTest'`
Expected: FAIL de compilación (paquete `membership` inexistente).

- [ ] **Step 4: API del módulo**

`B/membership/package-info.java`:

```java
/** Membresías de la institución: oferta, alta pública, suscripciones de miembros y libro mayor de ingresos (spec cobros B). */
@org.springframework.modulith.ApplicationModule(displayName = "Membresías")
package cloud.aulasvirtuales.lms.membership;
```

`B/membership/MemberSource.java`:

```java
package cloud.aulasvirtuales.lms.membership;

/** Origen de una membresía: suscripción de PayPal, membresía gratuita (precio 0) o concesión manual (reservada, R13). */
public enum MemberSource { PAYPAL, FREE, MANUAL }
```

`B/membership/Memberships.java`:

```java
package cloud.aulasvirtuales.lms.membership;

import java.util.List;
import java.util.UUID;

/** Quién es miembro vigente de una institución (spec B §4). Vigencia con tope duro por fechas aunque el repaso se retrase. */
public interface Memberships {
    boolean isActiveMember(UUID tenantId, UUID userId);
    /** Miembros vigentes de la institución (sin repetidos). */
    List<UUID> activeMemberIds(UUID tenantId);
}
```

`B/membership/MembershipChanged.java`:

```java
package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/**
 * La membresía de {@code userId} en {@code tenantId} empezó o terminó. Se publica SIEMPRE después del commit (los oyentes leen
 * en una transacción nueva lo ya confirmado) y fuera de cualquier contexto de institución.
 */
public record MembershipChanged(UUID tenantId, UUID userId) { }
```

`B/membership/Ledger.java`:

```java
package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/** Libro mayor de la institución para otros módulos (retiros, cobros C). */
public interface Ledger {
    /** Disponible = asientos con {@code available_at <= now()}; pendiente = el resto. Puede ser negativo. */
    LedgerBalance balance(UUID tenantId);
}
```

`B/membership/LedgerBalance.java`:

```java
package cloud.aulasvirtuales.lms.membership;

/** Saldo del libro mayor en centavos USD. */
public record LedgerBalance(long availableCents, long pendingCents) { }
```

- [ ] **Step 5: Stores**

`B/membership/internal/MembershipJdbc.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/** Conversión de instantes para JdbcClient (como {@code SubscriptionStore.ts/odt} de billing, que es interno a su módulo). */
final class MembershipJdbc {
    private MembershipJdbc() { }

    static Instant ts(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static OffsetDateTime odt(Instant i) { return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC); }
}
```

`B/membership/internal/MembershipOfferStore.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Oferta de membresía de cada institución ({@code membership_offer}, tabla global). */
@Component
public class MembershipOfferStore {

    public record Offer(UUID tenantId, boolean enabled, int priceCents, String title, String benefits, String paypalPlanId, Integer paypalPlanPrice,
                        Instant updatedAt) {
        public static Offer empty(UUID tenantId) { return new Offer(tenantId, false, 0, null, null, null, null, null); }
    }

    private final JdbcClient jdbc;

    MembershipOfferStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Offer map(ResultSet rs, int n) throws SQLException {
        return new Offer(rs.getObject("tenant_id", UUID.class), rs.getBoolean("enabled"), rs.getInt("price_cents"), rs.getString("title"),
                rs.getString("benefits"), rs.getString("paypal_plan_id"), rs.getObject("paypal_plan_price", Integer.class), MembershipJdbc.ts(rs, "updated_at"));
    }

    @Transactional(readOnly = true)
    public Optional<Offer> find(UUID tenantId) {
        return jdbc.sql("SELECT tenant_id, enabled, price_cents, title, benefits, paypal_plan_id, paypal_plan_price, updated_at FROM membership_offer WHERE tenant_id = :t")
                .param("t", tenantId).query(MembershipOfferStore::map).optional();
    }

    /** Sin fila: oferta cerrada de precio 0. */
    public Offer get(UUID tenantId) { return find(tenantId).orElse(Offer.empty(tenantId)); }

    /** Crea o edita la oferta. Cambiar el precio anula el plan de PayPal (el siguiente alta crea otro; los miembros conservan el suyo). */
    @Transactional
    public void upsert(UUID tenantId, boolean enabled, int priceCents, String title, String benefits) {
        jdbc.sql("""
                INSERT INTO membership_offer (tenant_id, enabled, price_cents, title, benefits) VALUES (:t, :enabled, :price, :title, :benefits)
                ON CONFLICT (tenant_id) DO UPDATE SET enabled = EXCLUDED.enabled, price_cents = EXCLUDED.price_cents, title = EXCLUDED.title,
                    benefits = EXCLUDED.benefits,
                    paypal_plan_id = CASE WHEN membership_offer.price_cents = EXCLUDED.price_cents THEN membership_offer.paypal_plan_id END,
                    paypal_plan_price = CASE WHEN membership_offer.price_cents = EXCLUDED.price_cents THEN membership_offer.paypal_plan_price END,
                    updated_at = now()""")
                .param("t", tenantId).param("enabled", enabled).param("price", priceCents).param("title", title).param("benefits", benefits).update();
    }

    /** Guarda el plan de PayPal solo si el precio sigue siendo {@code priceCents} (R5); {@code false} si cambió mientras se creaba. */
    @Transactional
    public boolean setPayPalPlan(UUID tenantId, int priceCents, String paypalPlanId) {
        return jdbc.sql("UPDATE membership_offer SET paypal_plan_id = :p, paypal_plan_price = :price, updated_at = now() WHERE tenant_id = :t AND price_cents = :price")
                .param("p", paypalPlanId).param("price", priceCents).param("t", tenantId).update() == 1;
    }
}
```

`B/membership/internal/MemberSubscriptionStore.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Suscripciones de miembros ({@code member_subscription}, tabla global). */
@Component
public class MemberSubscriptionStore {

    public record MemberSub(UUID id, UUID tenantId, UUID userId, int priceCents, SubscriptionStatus status, MemberSource source,
                            String paypalSubscriptionId, String paypalPlanId, Instant currentPeriodStart, Instant currentPeriodEnd,
                            boolean cancelAtPeriodEnd, Instant expiringNotifiedAt, Instant createdAt, Instant updatedAt) {
        public static MemberSub pending(UUID tenantId, UUID userId, int priceCents, MemberSource source) {
            Instant now = Instant.now();
            return new MemberSub(UUID.randomUUID(), tenantId, userId, priceCents, SubscriptionStatus.PENDING, source, null, null, null, null, false, null, now, now);
        }
        public MemberSub with(SubscriptionStatus status, Instant start, Instant end, boolean cancel) {
            return new MemberSub(id, tenantId, userId, priceCents, status, source, paypalSubscriptionId, paypalPlanId, start, end, cancel,
                    expiringNotifiedAt, createdAt, Instant.now());
        }
        public MemberSub withExpiringNotified(Instant at) {
            return new MemberSub(id, tenantId, userId, priceCents, status, source, paypalSubscriptionId, paypalPlanId, currentPeriodStart,
                    currentPeriodEnd, cancelAtPeriodEnd, at, createdAt, Instant.now());
        }
    }

    private static final String COLS = """
            id, tenant_id, user_id, price_cents, status, source, paypal_subscription_id, paypal_plan_id, current_period_start, current_period_end,
            cancel_at_period_end, expiring_notified_at, created_at, updated_at""";
    private final JdbcClient jdbc;

    MemberSubscriptionStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static MemberSub map(ResultSet rs, int n) throws SQLException {
        return new MemberSub(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getInt("price_cents"), SubscriptionStatus.valueOf(rs.getString("status")), MemberSource.valueOf(rs.getString("source")),
                rs.getString("paypal_subscription_id"), rs.getString("paypal_plan_id"), MembershipJdbc.ts(rs, "current_period_start"),
                MembershipJdbc.ts(rs, "current_period_end"), rs.getBoolean("cancel_at_period_end"), MembershipJdbc.ts(rs, "expiring_notified_at"),
                MembershipJdbc.ts(rs, "created_at"), MembershipJdbc.ts(rs, "updated_at"));
    }

    /** {@code DataIntegrityViolationException} si el usuario ya tiene una suscripción abierta en la institución (member_sub_one_open). */
    @Transactional
    public void insert(MemberSub s) {
        jdbc.sql("""
                INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, paypal_subscription_id, paypal_plan_id,
                    current_period_start, current_period_end, cancel_at_period_end, created_at, updated_at)
                VALUES (:id, :tenant, :user, :price, :status, :source, :pp, :plan, :start, :end, :cancel, :created, :updated)""")
                .param("id", s.id()).param("tenant", s.tenantId()).param("user", s.userId()).param("price", s.priceCents())
                .param("status", s.status().name()).param("source", s.source().name()).param("pp", s.paypalSubscriptionId()).param("plan", s.paypalPlanId())
                .param("start", MembershipJdbc.odt(s.currentPeriodStart())).param("end", MembershipJdbc.odt(s.currentPeriodEnd()))
                .param("cancel", s.cancelAtPeriodEnd()).param("created", MembershipJdbc.odt(s.createdAt())).param("updated", MembershipJdbc.odt(s.updatedAt()))
                .update();
    }

    @Transactional
    public void update(MemberSub s) {
        jdbc.sql("""
                UPDATE member_subscription SET status = :status, current_period_start = :start, current_period_end = :end,
                       cancel_at_period_end = :cancel, expiring_notified_at = :notified, updated_at = now()
                 WHERE id = :id""")
                .param("id", s.id()).param("status", s.status().name()).param("start", MembershipJdbc.odt(s.currentPeriodStart()))
                .param("end", MembershipJdbc.odt(s.currentPeriodEnd())).param("cancel", s.cancelAtPeriodEnd())
                .param("notified", MembershipJdbc.odt(s.expiringNotifiedAt())).update();
    }

    @Transactional
    public void attachPayPal(UUID id, String paypalSubscriptionId, String paypalPlanId) {
        jdbc.sql("UPDATE member_subscription SET paypal_subscription_id = :pp, paypal_plan_id = :plan, updated_at = now() WHERE id = :id")
                .param("pp", paypalSubscriptionId).param("plan", paypalPlanId).param("id", id).update();
    }

    @Transactional(readOnly = true)
    public Optional<MemberSub> byId(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE id = :id").param("id", id).query(MemberSubscriptionStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<MemberSub> byPayPalId(String paypalId) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE paypal_subscription_id = :p").param("p", paypalId).query(MemberSubscriptionStore::map).optional();
    }

    /** La abierta (PENDING, ACTIVE o PAST_DUE) del usuario en la institución: como mucho una (member_sub_one_open). */
    @Transactional(readOnly = true)
    public Optional<MemberSub> openOf(UUID tenantId, UUID userId) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE tenant_id = :t AND user_id = :u AND status IN ('PENDING','ACTIVE','PAST_DUE')")
                .param("t", tenantId).param("u", userId).query(MemberSubscriptionStore::map).optional();
    }

    /** La más reciente del usuario, abierta o no («Mi membresía» muestra también una vencida). */
    @Transactional(readOnly = true)
    public Optional<MemberSub> latestOf(UUID tenantId, UUID userId) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE tenant_id = :t AND user_id = :u ORDER BY created_at DESC, id LIMIT 1")
                .param("t", tenantId).param("u", userId).query(MemberSubscriptionStore::map).optional();
    }

    @Transactional(readOnly = true)
    public List<MemberSub> activeOrPastDue(UUID tenantId) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE tenant_id = :t AND status IN ('ACTIVE','PAST_DUE') ORDER BY user_id")
                .param("t", tenantId).query(MemberSubscriptionStore::map).list();
    }

    /**
     * Candidatas del barrido (todas las instituciones): las PENDING, las de PayPal abiertas y las marcadas para terminar; primero las
     * marcadas (bajas por confirmar) y después las menos recién tocadas.
     */
    @Transactional(readOnly = true)
    public List<MemberSub> openForSweep(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE status IN ('PENDING','ACTIVE','PAST_DUE')"
                        + " AND (source = 'PAYPAL' OR status = 'PENDING' OR cancel_at_period_end) ORDER BY cancel_at_period_end DESC, updated_at ASC LIMIT :l")
                .param("l", limit).query(MemberSubscriptionStore::map).list();
    }

    /** Altas de la institución en la última hora (límite por institución, cuenta en BD: vale entre réplicas). */
    @Transactional(readOnly = true)
    public int createdLastHour(UUID tenantId) {
        return jdbc.sql("SELECT count(*) FROM member_subscription WHERE tenant_id = :t AND created_at > now() - interval '1 hour'")
                .param("t", tenantId).query(Integer.class).single();
    }

    @Transactional(readOnly = true)
    public List<MemberSub> page(UUID tenantId, SubscriptionStatus status, int page, int size) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE tenant_id = :t AND (CAST(:s AS text) IS NULL OR status = CAST(:s AS text))"
                        + " ORDER BY created_at DESC, id OFFSET :off LIMIT :size")
                .param("t", tenantId).param("s", status == null ? null : status.name(), Types.VARCHAR)
                .param("off", (long) Math.max(0, page) * size).param("size", size).query(MemberSubscriptionStore::map).list();
    }

    @Transactional(readOnly = true)
    public long count(UUID tenantId, SubscriptionStatus status) {
        return jdbc.sql("SELECT count(*) FROM member_subscription WHERE tenant_id = :t AND (CAST(:s AS text) IS NULL OR status = CAST(:s AS text))")
                .param("t", tenantId).param("s", status == null ? null : status.name(), Types.VARCHAR).query(Long.class).single();
    }

    /** Ingreso mensual recurrente: precio de las suscripciones de PayPal vigentes que se renovarán (no marcadas para terminar). */
    @Transactional(readOnly = true)
    public long mrrCents(UUID tenantId) {
        return jdbc.sql("""
                SELECT coalesce(sum(price_cents), 0) FROM member_subscription
                 WHERE tenant_id = :t AND source = 'PAYPAL' AND status IN ('ACTIVE','PAST_DUE') AND NOT cancel_at_period_end""")
                .param("t", tenantId).query(Long.class).single();
    }

    /** Serializa las escrituras sobre una suscripción de miembro (retorno, webhook, repaso, baja) hasta el fin de la transacción. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(UUID id) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('membership:sub:' || :id, 0))").param("id", id.toString()).query().singleRow();
    }
}
```

`B/membership/internal/LedgerStore.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Libro mayor ({@code ledger_entry}, tabla global de solo añadir: no hay UPDATE ni DELETE aquí). */
@Component
public class LedgerStore {

    public record Entry(UUID id, UUID tenantId, String kind, long amountCents, Instant availableAt, UUID paymentId, UUID withdrawalId, String note,
                        Instant createdAt) { }
    public record MonthTotal(String month, long grossCents, long refundsCents) { }

    private final JdbcClient jdbc;

    LedgerStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Entry map(ResultSet rs, int n) throws SQLException {
        return new Entry(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("kind"), rs.getLong("amount_cents"),
                MembershipJdbc.ts(rs, "available_at"), rs.getObject("payment_id", UUID.class), rs.getObject("withdrawal_id", UUID.class),
                rs.getString("note"), MembershipJdbc.ts(rs, "created_at"));
    }

    /** {@code true} si se insertó; un asiento con pago es único por (pago, tipo). Se une a la transacción del llamador. */
    @Transactional
    public boolean insertIfAbsent(Entry e) {
        return jdbc.sql("""
                INSERT INTO ledger_entry (id, tenant_id, kind, amount_cents, available_at, payment_id, withdrawal_id, note)
                VALUES (:id, :t, :kind, :amount, :available, :payment, :withdrawal, :note) ON CONFLICT (payment_id, kind) DO NOTHING""")
                .param("id", e.id()).param("t", e.tenantId()).param("kind", e.kind()).param("amount", e.amountCents())
                .param("available", MembershipJdbc.odt(e.availableAt())).param("payment", e.paymentId()).param("withdrawal", e.withdrawalId())
                .param("note", e.note()).update() == 1;
    }

    @Transactional(readOnly = true)
    public LedgerBalance balance(UUID tenantId) {
        return jdbc.sql("""
                SELECT coalesce(sum(amount_cents) FILTER (WHERE available_at <= now()), 0) AS available,
                       coalesce(sum(amount_cents) FILTER (WHERE available_at > now()), 0) AS pending
                  FROM ledger_entry WHERE tenant_id = :t""")
                .param("t", tenantId).query((rs, n) -> new LedgerBalance(rs.getLong("available"), rs.getLong("pending"))).single();
    }

    /** Ventas brutas y devoluciones (en positivo) por mes UTC desde {@code since}, solo los meses con asientos. */
    @Transactional(readOnly = true)
    public List<MonthTotal> monthly(UUID tenantId, Instant since) {
        return jdbc.sql("""
                SELECT to_char(created_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month,
                       coalesce(sum(amount_cents) FILTER (WHERE kind = 'SALE'), 0) AS gross,
                       coalesce(-sum(amount_cents) FILTER (WHERE kind IN ('REFUND','REVERSAL')), 0) AS refunds
                  FROM ledger_entry WHERE tenant_id = :t AND created_at >= :since GROUP BY 1 ORDER BY 1""")
                .param("t", tenantId).param("since", MembershipJdbc.odt(since))
                .query((rs, n) -> new MonthTotal(rs.getString("month"), rs.getLong("gross"), rs.getLong("refunds"))).list();
    }

    @Transactional(readOnly = true)
    public List<Entry> ofPayment(UUID paymentId) {
        return jdbc.sql("SELECT id, tenant_id, kind, amount_cents, available_at, payment_id, withdrawal_id, note, created_at FROM ledger_entry WHERE payment_id = :p ORDER BY created_at")
                .param("p", paymentId).query(LedgerStore::map).list();
    }
}
```

`B/membership/internal/LedgerService.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.membership.Ledger;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Libro mayor de la institución (spec B §4.5): de solo añadir, un asiento por (pago, tipo). Una venta entra por el importe BRUTO y
 * cuenta como disponible tras {@code billing.hold_days}; reembolsos y disputas restan al instante. La comisión se resta al retirar (C).
 */
@Service
public class LedgerService implements Ledger {

    public static final String SALE = "SALE";
    public static final String REFUND = "REFUND";
    public static final String REVERSAL = "REVERSAL";
    public static final String ADJUSTMENT = "ADJUSTMENT";

    private final LedgerStore store;
    private final BillingTerms terms;

    LedgerService(LedgerStore store, BillingTerms terms) {
        this.store = store;
        this.terms = terms;
    }

    /** Asiento de venta (idempotente por pago). Va en la misma transacción que la inserción del pago. */
    @Transactional
    public boolean recordSale(UUID tenantId, UUID paymentId, long amountCents, Instant paidAt) {
        if (amountCents < 0) throw new IllegalArgumentException("amountCents");
        Instant base = paidAt == null ? Instant.now() : paidAt;
        return store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, SALE, amountCents, base.plus(Duration.ofDays(terms.holdDays())),
                paymentId, null, null, null));
    }

    /** Reembolso o disputa: asiento negativo disponible ya (el saldo puede quedar negativo). Idempotente por (pago, tipo). */
    @Transactional
    public boolean recordReversal(UUID tenantId, UUID paymentId, String kind, long amountCents) {
        if (!REFUND.equals(kind) && !REVERSAL.equals(kind)) throw new IllegalArgumentException("kind");
        if (amountCents <= 0) throw new IllegalArgumentException("amountCents");
        return store.insertIfAbsent(new LedgerStore.Entry(UUID.randomUUID(), tenantId, kind, -amountCents, Instant.now(), paymentId, null, null, null));
    }

    /** Corrección auditada (con nota obligatoria): la única forma de enmendar el libro mayor. */
    @Transactional
    public UUID recordAdjustment(UUID tenantId, long amountCents, String note) {
        if (note == null || note.isBlank()) throw new IllegalArgumentException("note");
        LedgerStore.Entry e = new LedgerStore.Entry(UUID.randomUUID(), tenantId, ADJUSTMENT, amountCents, Instant.now(), null, null, note.trim(), null);
        store.insertIfAbsent(e);
        return e.id();
    }

    @Override
    public LedgerBalance balance(UUID tenantId) { return store.balance(tenantId); }

    /** Los últimos {@code months} meses UTC (el actual el último), con ceros donde no hubo asientos. */
    public List<LedgerStore.MonthTotal> lastMonths(UUID tenantId, int months) {
        YearMonth first = YearMonth.now(ZoneOffset.UTC).minusMonths(months - 1L);
        Map<String, LedgerStore.MonthTotal> found = new HashMap<>();
        store.monthly(tenantId, first.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant()).forEach(m -> found.put(m.month(), m));
        List<LedgerStore.MonthTotal> out = new ArrayList<>(months);
        for (int i = 0; i < months; i++) {
            String key = first.plusMonths(i).toString();
            out.add(found.getOrDefault(key, new LedgerStore.MonthTotal(key, 0, 0)));
        }
        return out;
    }
}
```

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipStoresTest,LedgerServiceTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/membership backend/src/test/java/cloud/aulasvirtuales/lms/membership backend/src/test/java/cloud/aulasvirtuales/lms/billing/internal/BillingTestSupport.java
git commit -m "feat(membership): módulo de membresías con su API, stores y libro mayor de solo añadir con retención

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Requisitos en `identity`, `auth` y `catalog`: cuenta PENDING, enlace de confirmación y cursos visibles

**Files:**
- Modify: `B/identity/UserAccounts.java`, `B/identity/internal/UserAccountService.java:47-63`
- Create: `B/auth/AccountConfirmations.java`; Modify: `B/auth/internal/PasswordResetService.java`
- Modify: `backend/src/main/resources/messages.properties`, `messages_en.properties` (claves `mail.membership-confirm.*`)
- Create: `B/catalog/CourseVisibilityChanged.java`; Modify: `B/catalog/Courses.java`, `B/catalog/internal/CatalogService.java:139-172`, `B/catalog/internal/repo/CourseRepository.java`
- Modify (test): `T/membership/internal/MembershipTestSupport.java` (`course`)
- Test: `T/membership/internal/MembershipPrerequisitesTest.java`

**Interfaces:**
- Produces:
  - `UserAccounts.createPending(NewUser newUser): UserAccount` (misma validación, unicidad y tope que `create`; estado PENDING, no puede iniciar sesión) y `UserAccounts.deleteIfPending(UUID id): boolean` (bloquea la fila; solo borra si sigue PENDING).
  - `auth.AccountConfirmations { void sendConfirmation(UUID userId, Duration ttl); UUID consumeConfirmation(String rawToken); }` — enlace `https://<host>/unirse/confirmar?token=…` sobre `password_reset_token`; `consumeConfirmation` lanza 401 `TOKEN_INVALID`.
  - `catalog.CourseVisibilityChanged(UUID courseId, boolean visible)` publicado en la misma transacción de `updateCourse` solo si cambia `visible`.
  - `Courses.visibleCourses(): List<CourseView>` — cursos visibles sin categoría ancestro oculta, por nombre, sin comprobar permisos (institución del contexto).

- [ ] **Step 1: Apoyo y prueba**

`MembershipTestSupport.java`: añadir el import `cloud.aulasvirtuales.lms.support.TenantApi` y

```java
    /** Curso de la institución de prueba (lo crea el admin por la API); devuelve su id. */
    protected String course(String shortName, boolean visible) {
        return TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\",\"visible\":%s}".formatted(shortName, shortName, visible)), "$.id");
    }
```

`T/membership/internal/MembershipPrerequisitesTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.auth.AccountConfirmations;
import cloud.aulasvirtuales.lms.catalog.CourseVisibilityChanged;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

@RecordApplicationEvents
class MembershipPrerequisitesTest extends MembershipTestSupport {

    @Autowired UserAccounts accounts;
    @Autowired AccountConfirmations confirmations;
    @Autowired Courses courses;
    @Autowired ApplicationEvents events;
    @Autowired TransactionTemplate tx;

    private UserAccount pending(String username) {
        return TenantContext.runAs(t.tenantId(), () -> accounts.createPending(new NewUser(username, username + "@x.test", "Socio " + username, "ClaveSocio123", "es")));
    }

    private int login(String login, String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getStatus();
    }

    @Test
    void pendingAccountsCannotSignInAndOnlyPendingOnesCanBeDeleted() {
        UserAccount u = pending("socia1");
        assertThat(u.status()).isEqualTo(UserAccount.UserStatusView.PENDING);
        assertThat(login("socia1@x.test", "ClaveSocio123")).isEqualTo(403);
        assertThatThrownBy(() -> pending("socia1")).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.CONFLICT));
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.deleteIfPending(t.adminUserId()))).isFalse();
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.deleteIfPending(u.id()))).isTrue();
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.findById(u.id()))).isEmpty();
    }

    @Test
    void theConfirmationLinkGoesOnlyToPendingAccountsAndWorksOnce() {
        UserAccount u = pending("socia2");
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> confirmations.sendConfirmation(u.id(), Duration.ofHours(24))));
        assertThat(mails.sent()).hasSize(1);
        Matcher m = Pattern.compile("https://" + Pattern.quote(t.host()) + "/unirse/confirmar\\?token=([A-Za-z0-9_-]+)").matcher(mails.sent().get(0).body());
        assertThat(m.find()).isTrue();
        String token = m.group(1);
        assertThat(TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> confirmations.consumeConfirmation(token)))).isEqualTo(u.id());
        assertThatThrownBy(() -> TenantContext.runAs(t.tenantId(), () -> tx.execute(s -> confirmations.consumeConfirmation(token))))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(s -> confirmations.sendConfirmation(t.adminUserId(), Duration.ofHours(24))));
        assertThat(mails.sent()).hasSize(1);   // una cuenta ACTIVE no recibe nada
    }

    @Test
    void visibleCoursesExcludeHiddenOnesAndVisibilityChangesArePublishedOnce() {
        String visible = course("PRE-A", true);
        String hidden = course("PRE-B", false);
        String category = TenantApi.json(api.post(admin, "/api/tenant/categories", "{\"name\":\"Oculta\",\"visible\":false}"), "$.id");
        String inHiddenCategory = TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"PRE-C\",\"fullName\":\"Curso PRE-C\",\"categoryId\":\"" + category + "\"}"), "$.id");
        List<String> ids = TenantContext.runAs(t.tenantId(), () -> courses.visibleCourses()).stream().map(c -> c.id().toString()).toList();
        assertThat(ids).contains(visible).doesNotContain(hidden, inHiddenCategory);
        api.patch(admin, "/api/tenant/courses/" + hidden, "{\"visible\":true}");
        api.patch(admin, "/api/tenant/courses/" + hidden, "{\"fullName\":\"Otro nombre\"}");   // sin cambio de visibilidad: sin evento
        assertThat(events.stream(CourseVisibilityChanged.class).filter(e -> e.courseId().equals(UUID.fromString(hidden))))
                .singleElement().extracting(CourseVisibilityChanged::visible).isEqualTo(true);
    }
}
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MembershipPrerequisitesTest`
Expected: FAIL de compilación (`createPending`, `AccountConfirmations`, `visibleCourses`, `CourseVisibilityChanged` no existen).

- [ ] **Step 3: `identity`**

`UserAccounts.java`, tras `create`:

```java
    /**
     * Alta pública (membresía, cobros B): como {@link #create} (validación, unicidad, tope del plan) pero la cuenta nace PENDING y no
     * puede iniciar sesión hasta que se active (primera aprobación de PayPal o confirmación del correo).
     */
    UserAccount createPending(NewUser newUser);
    /** Borra la cuenta solo si sigue PENDING (alta abandonada). Bloquea la fila; {@code true} si la borró. */
    boolean deleteIfPending(UUID id);
```

`UserAccountService.java`: el cuerpo actual de `create(NewUser n)` pasa a un método privado `create(NewUser n, UserStatus status)` que, justo después de `u.setPasswordHash(...)`, hace `u.setStatus(status);`; y

```java
    @Override
    public UserAccount create(NewUser n) { return create(n, UserStatus.ACTIVE); }

    @Override
    public UserAccount createPending(NewUser n) { return create(n, UserStatus.PENDING); }

    @Override
    public boolean deleteIfPending(UUID id) {
        return users.findForUpdate(id).filter(u -> u.getStatus() == UserStatus.PENDING).map(u -> {
            users.delete(u);
            users.flush();   // las filas que cuelgan de app_user caen por ON DELETE CASCADE / SET NULL
            return true;
        }).orElse(false);
    }
```

- [ ] **Step 4: `auth`**

`B/auth/AccountConfirmations.java`:

```java
package cloud.aulasvirtuales.lms.auth;

import java.time.Duration;
import java.util.UUID;

/** Enlace de un solo uso para confirmar el correo de una cuenta PENDING del alta pública (membresías gratuitas, spec cobros B §2). */
public interface AccountConfirmations {
    /**
     * Envía tras el commit, a la cuenta PENDING {@code userId} de la institución del contexto, el correo «confirme su correo» con un
     * enlace a {@code /unirse/confirmar?token=…} válido {@code ttl}. Invalida los enlaces anteriores. Otra cuenta no recibe nada.
     */
    void sendConfirmation(UUID userId, Duration ttl);
    /** Consume el enlace dentro de la transacción del llamador y devuelve la cuenta. 401 {@code TOKEN_INVALID} si no existe, caducó o ya se usó. */
    UUID consumeConfirmation(String rawToken);
}
```

`PasswordResetService.java`: `public class PasswordResetService implements cloud.aulasvirtuales.lms.auth.AccountConfirmations`; `issueLink` gana un último parámetro `String path` y su `return` pasa a `"https://" + t.primaryHostname() + path + "?token=" + raw;` (las dos llamadas existentes pasan `props.resetPath()`); y se añaden:

```java
    static final String CONFIRM_PATH = "/unirse/confirmar";

    @Override
    @Transactional
    public void sendConfirmation(UUID userId, Duration ttl) {
        accounts.findById(userId).filter(u -> u.status() == UserAccount.UserStatusView.PENDING).ifPresent(user -> {
            TenantInfo t = tenants.require();
            String link = issueLink(user.id(), ttl, t, CONFIRM_PATH);
            Locale locale = Locale.forLanguageTag(user.locale() == null ? "es" : user.locale());
            sendAfterCommit(layout(locale, t)
                    .preheader(messages.get(locale, "mail.membership-confirm.preheader"))
                    .heading(messages.get(locale, "mail.membership-confirm.heading", t.name()))
                    .text(messages.get(locale, "mail.membership-confirm.body", user.displayName(), t.name()))
                    .action(messages.get(locale, "mail.membership-confirm.action"), link, messages.get(locale, "mail.layout.fallback"))
                    .note(messages.get(locale, "mail.membership-confirm.note", ttl.toHours()))
                    .build(user.email(), messages.get(locale, "mail.membership-confirm.subject", t.name())), "confirmación de membresía", user.id());
        });
    }

    @Override
    @Transactional
    public UUID consumeConfirmation(String rawToken) {
        Instant now = Instant.now();
        PasswordResetToken token = tokens.findByTokenHash(TokenService.hash(rawToken)).orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        if (tokens.consume(token.getId(), now) != 1) throw new DomainException(ErrorCode.TOKEN_INVALID);
        return token.getUserId();
    }
```

`messages.properties` (junto a `mail.password-reset.*`):

```properties
mail.membership-confirm.subject=Confirme su correo en {0}
mail.membership-confirm.preheader=Un paso más para activar su membresía.
mail.membership-confirm.heading=Active su membresía en {0}
mail.membership-confirm.body=Hola {0},\n\nRecibimos su inscripción en {1}. Pulse el botón para confirmar su correo y activar su cuenta.
mail.membership-confirm.action=Confirmar mi correo
mail.membership-confirm.note=El enlace es válido durante {0} horas. Si no se inscribió, ignore este mensaje: la cuenta se borrará sola.
```

`messages_en.properties`:

```properties
mail.membership-confirm.subject=Confirm your email at {0}
mail.membership-confirm.preheader=One more step to activate your membership.
mail.membership-confirm.heading=Activate your membership at {0}
mail.membership-confirm.body=Hello {0},\n\nWe received your sign-up at {1}. Press the button to confirm your email and activate your account.
mail.membership-confirm.action=Confirm my email
mail.membership-confirm.note=The link is valid for {0} hours. If you did not sign up, ignore this message: the account will be deleted automatically.
```

- [ ] **Step 5: `catalog`**

`B/catalog/CourseVisibilityChanged.java`:

```java
package cloud.aulasvirtuales.lms.catalog;

import java.util.UUID;

/** Se publica (en la misma transacción) cuando cambia el {@code visible} de un curso; la matrícula por membresía sincroniza tras el commit. */
public record CourseVisibilityChanged(UUID courseId, boolean visible) { }
```

`Courses.java`:

```java
    /** Cursos que ve un visitante: visibles y sin categoría ancestro oculta, por nombre. No comprueba permisos (institución del contexto). */
    List<CourseView> visibleCourses();
```

`CourseRepository.java`: `List<Course> findByVisibleTrueOrderByFullNameAsc();`

`CatalogService.java`: el import `cloud.aulasvirtuales.lms.catalog.CourseVisibilityChanged`; en `updateCourse` añadir `boolean wasVisible = c.isVisible();` justo después de `Course c = course(id);` y sustituir el bloque final `try { return courses.saveAndFlush(c); } catch …` por:

```java
        Course saved;
        try {
            saved = courses.saveAndFlush(c);
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        if (saved.isVisible() != wasVisible) events.publishEvent(new CourseVisibilityChanged(id, saved.isVisible()));
        return saved;
```

y en «API para otros módulos»:

```java
    @Override
    @Transactional(readOnly = true)
    public List<CourseView> visibleCourses() {
        Set<UUID> hidden = hiddenCategoryIds(categories.findAllByOrderBySortOrderAscNameAsc());
        return courses.findByVisibleTrueOrderByFullNameAsc().stream()
                .filter(c -> c.getCategoryId() == null || !hidden.contains(c.getCategoryId())).map(CatalogService::view).toList();
    }
```

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipPrerequisitesTest,UserAccountServiceTest,PasswordResetFlowTest,CatalogFlowTest,MessageBundlesTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/identity backend/src/main/java/cloud/aulasvirtuales/lms/auth backend/src/main/java/cloud/aulasvirtuales/lms/catalog backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/test/java/cloud/aulasvirtuales/lms/membership/internal
git commit -m "feat(identity,auth,catalog): cuentas PENDING del alta pública, enlace de confirmación y cursos visibles con evento de visibilidad

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Oferta de membresía, plan de PayPal perezoso por (institución, precio) y API de administración de la oferta

**Files:**
- Create: `B/membership/internal/SessionAdvisoryLock.java`, `B/membership/internal/MembershipOfferService.java`
- Create: `B/membership/internal/web/MembershipDtos.java`, `B/membership/internal/web/TenantMembershipController.java`
- Test: `T/membership/internal/MembershipOfferTest.java`

**Interfaces:**
- Consumes: `MembershipOfferStore`, `billing.Entitlements.current(UUID).sellingEnabled()`, `billing.PayPalGateway.configured()/createMonthlyPlan`, `tenancy.TenantLookup.byId`.
- Produces:
  - `SessionAdvisoryLock.withLock(String key, Supplier<T> body): T` (candado de sesión `pg_advisory_lock(hashtextextended(key, 0))` en conexión propia, sin transacción).
  - `MembershipOfferService.OfferView(boolean enabled, int priceCents, String title, String benefits, boolean sellingEnabled, boolean paypalConfigured)`; `MembershipOfferService.PayPalPlan(String id, int priceCents)`; métodos `view(UUID)`, `update(UUID tenantId, boolean enabled, int priceCents, String title, String benefits): OfferView`, `open(UUID): boolean`, `requireOpen(UUID): MembershipOfferStore.Offer` (409 `MEMBERSHIP_CLOSED`), `ensurePayPalPlan(UUID): PayPalPlan`.
  - `GET /api/tenant/membership/offer` y `PUT /api/tenant/membership/offer` (`membership:manage`) con `MembershipDtos.OfferUpdate(@NotNull Boolean enabled, @NotNull @Min(0) @Max(100_000) Integer priceCents, @Size(max = 80) String title, @Size(max = 600) String benefits)`; respuesta `OfferView`.

- [ ] **Step 1: Escribir la prueba**

`T/membership/internal/MembershipOfferTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class MembershipOfferTest extends MembershipTestSupport {

    @Autowired MembershipOfferService offerService;

    private MvcTestResult put(String json) { return api.put(admin, "/api/tenant/membership/offer", json); }

    private static String offer(boolean enabled, int price) {
        return "{\"enabled\":%s,\"priceCents\":%d,\"title\":\"Comunidad\",\"benefits\":\"Todos los cursos\\nForo\"}".formatted(enabled, price);
    }

    @Test
    void enablingNeedsTheCommunityPlanButSavingADisabledOfferDoesNot() {
        MvcTestResult refused = put(offer(true, 1500));
        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(refused, "$.code")).isEqualTo("MEMBERSHIP_NOT_IN_PLAN");
        assertThat(put(offer(false, 1500)).getResponse().getStatus()).isEqualTo(200);
        community();
        MvcTestResult ok = put(offer(true, 1500));
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        MvcTestResult read = api.get(admin, "/api/tenant/membership/offer");
        assertThat(TenantApi.<Boolean>json(read, "$.enabled")).isTrue();
        assertThat(TenantApi.<Boolean>json(read, "$.sellingEnabled")).isTrue();
        assertThat(TenantApi.<Integer>json(read, "$.priceCents")).isEqualTo(1500);
        assertThat(TenantApi.<String>json(read, "$.benefits")).isEqualTo("Todos los cursos\nForo");
        assertThat(offerService.open(t.tenantId())).isTrue();
    }

    @Test
    void priceAndTextsAreValidated() {
        community();
        assertThat(put(offer(true, 100_001)).getResponse().getStatus()).isEqualTo(422);
        assertThat(put(offer(true, -1)).getResponse().getStatus()).isEqualTo(422);
        assertThat(put("{\"enabled\":true,\"priceCents\":1500,\"title\":\"" + "x".repeat(81) + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(put("{\"enabled\":true,\"priceCents\":1500,\"benefits\":\"" + "x".repeat(601) + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(put("{\"priceCents\":1500}").getResponse().getStatus()).isEqualTo(422);
        assertThat(put(offer(true, 100_000)).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aPaidOfferNeedsPayPalButAFreeOneDoesNot() {
        community();
        settings.clear(rootId, SettingKeys.PAYPAL_CLIENT_SECRET);
        assertThat(put(offer(true, 1500)).getResponse().getStatus()).isEqualTo(503);
        assertThat(put(offer(true, 0)).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void thePayPalPlanIsCreatedLazilyOncePerPriceAndAPriceChangeCreatesANewOne() {
        community();
        put(offer(true, 1500));
        assertThat(FakePayPal.get().planCount()).isZero();   // perezoso: nada en PayPal hasta la primera alta
        MembershipOfferService.PayPalPlan first = offerService.ensurePayPalPlan(t.tenantId());
        assertThat(offerService.ensurePayPalPlan(t.tenantId())).isEqualTo(first);
        assertThat(first.priceCents()).isEqualTo(1500);
        assertThat(FakePayPal.get().planPrice(first.id())).contains("15.00");
        assertThat(FakePayPal.get().planCount()).isEqualTo(1);
        put(offer(true, 2500));
        assertThat(offers.get(t.tenantId()).paypalPlanId()).isNull();
        MembershipOfferService.PayPalPlan second = offerService.ensurePayPalPlan(t.tenantId());
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(FakePayPal.get().planPrice(second.id())).contains("25.00");
    }

    @Test
    void concurrentJoinsCreateASinglePayPalPlan() throws Exception {
        community();
        put(offer(true, 1500));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MembershipOfferService.PayPalPlan>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) results.add(pool.submit(() -> { go.await(); return offerService.ensurePayPalPlan(t.tenantId()); }));
            go.countDown();
            String id = results.get(0).get(30, TimeUnit.SECONDS).id();
            for (Future<MembershipOfferService.PayPalPlan> f : results) assertThat(f.get(30, TimeUnit.SECONDS).id()).isEqualTo(id);
        } finally {
            pool.shutdownNow();
        }
        assertThat(FakePayPal.get().planCount()).isEqualTo(1);
    }

    @Test
    void onlyMembershipManagersReachTheOffer() {
        community();
        api.createUser(admin, "alumno1");
        String student = api.login("alumno1", "ClaveUser123");
        assertThat(api.get(student, "/api/tenant/membership/offer").getResponse().getStatus()).isEqualTo(403);
        assertThat(api.put(student, "/api/tenant/membership/offer", offer(false, 0)).getResponse().getStatus()).isEqualTo(403);
    }
}
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MembershipOfferTest`
Expected: FAIL de compilación (`MembershipOfferService` no existe).

- [ ] **Step 3: Candado de sesión**

`B/membership/internal/SessionAdvisoryLock.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Candado consultivo DE SESIÓN en una conexión propia, para serializar entre réplicas un trabajo que llama a PayPal sin abrir una
 * transacción (R5). El cuerpo corre fuera de toda transacción y puede abrir las suyas (otra conexión). Se suelta antes de devolver
 * la conexión al pool; si no se puede garantizar, la conexión se descarta. Exige datasource directo o en modo sesión.
 */
@Component
class SessionAdvisoryLock {

    private static final Logger log = LoggerFactory.getLogger(SessionAdvisoryLock.class);
    private final DataSource dataSource;

    SessionAdvisoryLock(DataSource dataSource) { this.dataSource = dataSource; }

    <T> T withLock(String key, Supplier<T> body) {
        Connection c;
        try {
            c = dataSource.getConnection();
        } catch (SQLException e) {
            throw new IllegalStateException("Sin conexión para el candado " + key, e);
        }
        boolean locked = false;
        try {
            try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_lock(hashtextextended(?, 0))")) {
                ps.setString(1, key);
                ps.execute();
            }
            locked = true;
            return body.get();
        } catch (SQLException e) {
            throw new IllegalStateException("Candado " + key + " no disponible", e);
        } finally {
            release(c, key, locked);
        }
    }

    private static void release(Connection c, String key, boolean locked) {
        boolean clean = true;
        if (locked) {
            try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_unlock(hashtextextended(?, 0))")) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    clean = rs.next() && rs.getBoolean(1);
                }
            } catch (SQLException e) {
                clean = false;
            }
        }
        try {
            if (clean) c.close();
            else {
                log.warn("El candado de sesión no se liberó limpiamente; se descarta la conexión");
                c.abort(Runnable::run);
            }
        } catch (SQLException e) {
            log.warn("No se pudo cerrar la conexión del candado ({})", e.getClass().getSimpleName());
        }
    }
}
```

- [ ] **Step 4: Servicio de la oferta**

`B/membership/internal/MembershipOfferService.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Oferta de membresía (spec B §4.1). Abrir la venta exige el plan Comunidad vigente ({@code Entitlement.sellingEnabled}); un precio
 * > 0 exige PayPal configurado. El plan de PayPal se crea perezosamente con la primera alta y solo para el precio vigente; cambiar
 * el precio lo anula y solo afecta a miembros nuevos (cada suscripción guarda su plan y su precio).
 */
@Service
public class MembershipOfferService {

    public static final int MAX_PRICE_CENTS = 100_000;

    public record OfferView(boolean enabled, int priceCents, String title, String benefits, boolean sellingEnabled, boolean paypalConfigured) { }
    public record PayPalPlan(String id, int priceCents) { }

    private final MembershipOfferStore offers;
    private final Entitlements entitlements;
    private final PayPalGateway paypal;
    private final TenantLookup tenants;
    private final SessionAdvisoryLock lock;

    MembershipOfferService(MembershipOfferStore offers, Entitlements entitlements, PayPalGateway paypal, TenantLookup tenants, SessionAdvisoryLock lock) {
        this.offers = offers;
        this.entitlements = entitlements;
        this.paypal = paypal;
        this.tenants = tenants;
        this.lock = lock;
    }

    public OfferView view(UUID tenantId) {
        MembershipOfferStore.Offer o = offers.get(tenantId);
        return new OfferView(o.enabled(), o.priceCents(), o.title(), o.benefits(), entitlements.current(tenantId).sellingEnabled(), paypal.configured());
    }

    public OfferView update(UUID tenantId, boolean enabled, int priceCents, String title, String benefits) {
        if (priceCents < 0 || priceCents > MAX_PRICE_CENTS) throw new DomainException(ErrorCode.VALIDATION, "priceCents");
        if (enabled && !entitlements.current(tenantId).sellingEnabled()) throw new DomainException(ErrorCode.MEMBERSHIP_NOT_IN_PLAN);
        if (enabled && priceCents > 0 && !paypal.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);
        offers.upsert(tenantId, enabled, priceCents, blankToNull(title), blankToNull(benefits));
        return view(tenantId);
    }

    /** Venta abierta: oferta activada y plan Comunidad vigente. Si la institución pierde Comunidad, se cierra sin tocar a los miembros. */
    public boolean open(UUID tenantId) { return offers.get(tenantId).enabled() && entitlements.current(tenantId).sellingEnabled(); }

    /** La oferta abierta, o 409 {@code MEMBERSHIP_CLOSED} (mensaje uniforme para el alta pública). */
    public MembershipOfferStore.Offer requireOpen(UUID tenantId) {
        MembershipOfferStore.Offer o = offers.get(tenantId);
        if (!o.enabled() || !entitlements.current(tenantId).sellingEnabled()) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
        return o;
    }

    /**
     * Plan de PayPal del precio vigente (> 0); lo crea si falta. Bajo el candado de sesión {@code membership:plan:<institución>}
     * (dos altas simultáneas no crean dos planes) y sin transacción abierta mientras se llama a PayPal (R5). Si el precio cambia
     * mientras se crea, el plan recién creado queda sin suscripciones (no cobra) y se reintenta una vez con el precio nuevo.
     */
    public PayPalPlan ensurePayPalPlan(UUID tenantId) {
        return lock.withLock("membership:plan:" + tenantId, () -> {
            for (int attempt = 0; attempt < 2; attempt++) {
                MembershipOfferStore.Offer o = offers.get(tenantId);
                if (o.priceCents() <= 0) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
                if (o.paypalPlanId() != null && Integer.valueOf(o.priceCents()).equals(o.paypalPlanPrice())) return new PayPalPlan(o.paypalPlanId(), o.priceCents());
                String id = paypal.createMonthlyPlan(planName(tenantId, o.priceCents()), o.priceCents());
                if (offers.setPayPalPlan(tenantId, o.priceCents(), id)) return new PayPalPlan(id, o.priceCents());
            }
            throw new DomainException(ErrorCode.BILLING_STATE);
        });
    }

    private String planName(UUID tenantId, int priceCents) {
        String name = tenants.byId(tenantId).map(TenantInfo::name).orElse(tenantId.toString());
        return "Aulas Virtuales · Membresía · " + name + " · " + String.format(Locale.ROOT, "USD %d.%02d", priceCents / 100, priceCents % 100);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
```

- [ ] **Step 5: HTTP de la oferta**

`B/membership/internal/web/MembershipDtos.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Contrato HTTP de membresías (spec B §4). Las tareas siguientes añaden aquí sus records. */
public final class MembershipDtos {
    private MembershipDtos() { }

    public record OfferUpdate(@NotNull Boolean enabled, @NotNull @Min(0) @Max(100_000) Integer priceCents, @Size(max = 80) String title,
                              @Size(max = 600) String benefits) { }
}
```

`B/membership/internal/web/TenantMembershipController.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService.OfferView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.OfferUpdate;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Membresía de la institución: oferta e ingresos ({@code membership:manage}) y «Mi membresía» (cualquier usuario con sesión). */
@RestController
@RequestMapping("/api/tenant/membership")
public class TenantMembershipController {

    private final MembershipOfferService offers;

    public TenantMembershipController(MembershipOfferService offers) { this.offers = offers; }

    @GetMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView offer() { return offers.view(TenantContext.require()); }

    @PutMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView updateOffer(@Valid @RequestBody OfferUpdate body) {
        return offers.update(TenantContext.require(), body.enabled(), body.priceCents(), body.title(), body.benefits());
    }
}
```

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipOfferTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/membership backend/src/test/java/cloud/aulasvirtuales/lms/membership/internal/MembershipOfferTest.java
git commit -m "feat(membership): oferta de la institución con plan Comunidad, plan de PayPal perezoso bajo candado de sesión y API de administración

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Avisos de membresía (tipos, textos y `MembershipNotifier`)

**Files:**
- Create: `B/membership/internal/MembershipNotificationTypes.java`, `B/membership/internal/MembershipNotifier.java`
- Modify: `backend/src/main/resources/messages.properties`, `messages_en.properties` (claves `notification.membership.*`)
- Test: `T/membership/internal/MembershipNotifierTest.java` (+ `NotificationMessagesCompletenessTest` existente)

**Interfaces:**
- Consumes: `notification.Notifications.publish(NotificationRequest)`, `access.Permissions.usersWithRole("admin")`, `tenancy.TenantLookup.byId`, `identity.UserAccounts.findById`, `billing.BillingTerms.graceDays()`.
- Produces: tipos (R16) `membership.welcome|payment-failed|expiring|expired|cancelled` (al miembro, obligatorios) y `membership.member-joined|member-left` (a los admin, no obligatorios) y `membership.refund` (a los admin, obligatorio). `MembershipNotifier` con `welcome(MemberSub)`, `paymentFailed(MemberSub)`, `expiring(MemberSub)`, `expired(MemberSub)`, `cancelled(MemberSub)`, `memberJoined(MemberSub)`, `memberLeft(MemberSub)`, `refund(UUID tenantId, long amountCents)`. Parámetros posicionales: `{0}` institución, `{1}` fecha (yyyy-MM-dd UTC), `{2}` importe («USD 15.00»), `{3}` nombre del miembro. Enlaces: miembro `/profile/membership`, administración `/admin/income`. Nunca lanza.

- [ ] **Step 1: Escribir la prueba**

`T/membership/internal/MembershipNotifierTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MembershipNotifierTest extends MembershipTestSupport {

    @Autowired MembershipNotifier notifier;

    private long noticesTo(String userId, String type) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '%s' AND user_id = '%s' AND type = '%s'".formatted(t.tenantId(), userId, type));
    }

    @Test
    void memberNoticesGoToTheMemberAndInstitutionNoticesToTheAdmins() {
        String member = api.createUser(admin, "socio1");
        MemberSub s = memberSubs.byId(memberRow(UUID.fromString(member), SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 1500)).orElseThrow();
        notifier.welcome(s);
        notifier.paymentFailed(s);
        notifier.expiring(s);
        notifier.cancelled(s);
        notifier.expired(s);
        notifier.memberJoined(s);
        notifier.memberLeft(s);
        notifier.refund(t.tenantId(), 1500);
        for (String type : new String[] {"membership.welcome", "membership.payment-failed", "membership.expiring", "membership.cancelled", "membership.expired"}) {
            assertThat(noticesTo(member, type)).as(type).isEqualTo(1);
            assertThat(noticesTo(t.adminUserId().toString(), type)).as(type).isZero();
        }
        for (String type : new String[] {"membership.member-joined", "membership.member-left", "membership.refund"}) {
            assertThat(noticesTo(t.adminUserId().toString(), type)).as(type).isEqualTo(1);
        }
    }

    @Test
    void aNoticeThatCannotBeSentNeverThrows() {
        MemberSub ghost = MemberSub.pending(UUID.randomUUID(), UUID.randomUUID(), 0, MemberSource.FREE);
        assertThatCode(() -> notifier.welcome(ghost)).doesNotThrowAnyException();
        assertThatCode(() -> notifier.refund(UUID.randomUUID(), 1)).doesNotThrowAnyException();
    }
}
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MembershipNotifierTest`
Expected: FAIL de compilación (`MembershipNotifier` no existe).

- [ ] **Step 3: Tipos y notificador**

`B/membership/internal/MembershipNotificationTypes.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Avisos de membresías (spec B §6, R16): al miembro, obligatorios; a los administradores, altas y bajas silenciables y reembolsos obligatorios. */
@Component
class MembershipNotificationTypes implements NotificationTypes {

    static final String WELCOME = "membership.welcome";
    static final String PAYMENT_FAILED = "membership.payment-failed";
    static final String EXPIRING = "membership.expiring";
    static final String EXPIRED = "membership.expired";
    static final String CANCELLED = "membership.cancelled";
    static final String MEMBER_JOINED = "membership.member-joined";
    static final String MEMBER_LEFT = "membership.member-left";
    static final String REFUND = "membership.refund";

    @Override
    public List<NotificationType> types() {
        return List.of(
                new NotificationType(WELCOME, NotificationMode.ALL, true),
                new NotificationType(PAYMENT_FAILED, NotificationMode.ALL, true),
                new NotificationType(EXPIRING, NotificationMode.ALL, true),
                new NotificationType(EXPIRED, NotificationMode.ALL, true),
                new NotificationType(CANCELLED, NotificationMode.ALL, true),
                new NotificationType(MEMBER_JOINED, NotificationMode.ALL, false),
                new NotificationType(MEMBER_LEFT, NotificationMode.ALL, false),
                new NotificationType(REFUND, NotificationMode.ALL, true));
    }
}
```

`B/membership/internal/MembershipNotifier.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Avisos de membresías (aviso persistido + correo derivado, ADR-0037). Se llama siempre fuera de la transacción de escritura (tras el
 * commit). Parámetros: {0} institución, {1} fecha, {2} importe, {3} miembro. Un aviso nunca rompe un cobro: los fallos se registran.
 */
@Component
public class MembershipNotifier {

    private static final Logger log = LoggerFactory.getLogger(MembershipNotifier.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    static final String MEMBER_LINK = "/profile/membership";
    static final String ADMIN_LINK = "/admin/income";

    private final Notifications notifications;
    private final Permissions permissions;
    private final TenantLookup tenants;
    private final UserAccounts accounts;
    private final BillingTerms terms;

    MembershipNotifier(Notifications notifications, Permissions permissions, TenantLookup tenants, UserAccounts accounts, BillingTerms terms) {
        this.notifications = notifications;
        this.permissions = permissions;
        this.tenants = tenants;
        this.accounts = accounts;
        this.terms = terms;
    }

    public void welcome(MemberSub s) { toMember(s, MembershipNotificationTypes.WELCOME, day(s.currentPeriodEnd())); }
    /** Fecha: hasta cuándo conserva el acceso (fin del periodo más la gracia). */
    public void paymentFailed(MemberSub s) {
        toMember(s, MembershipNotificationTypes.PAYMENT_FAILED, day(s.currentPeriodEnd() == null ? null : s.currentPeriodEnd().plus(Duration.ofDays(terms.graceDays()))));
    }
    public void expiring(MemberSub s) { toMember(s, MembershipNotificationTypes.EXPIRING, day(s.currentPeriodEnd())); }
    public void expired(MemberSub s) { toMember(s, MembershipNotificationTypes.EXPIRED, day(Instant.now())); }
    public void cancelled(MemberSub s) { toMember(s, MembershipNotificationTypes.CANCELLED, day(s.currentPeriodEnd())); }
    public void memberJoined(MemberSub s) { toAdmins(s.tenantId(), MembershipNotificationTypes.MEMBER_JOINED, day(Instant.now()), "", memberName(s)); }
    public void memberLeft(MemberSub s) { toAdmins(s.tenantId(), MembershipNotificationTypes.MEMBER_LEFT, day(Instant.now()), "", memberName(s)); }
    public void refund(UUID tenantId, long amountCents) { toAdmins(tenantId, MembershipNotificationTypes.REFUND, day(Instant.now()), money(amountCents), ""); }

    private void toMember(MemberSub s, String type, String date) {
        send(s.tenantId(), type, () -> List.of(s.userId()), date, "", "", MEMBER_LINK);
    }

    private void toAdmins(UUID tenantId, String type, String date, String amount, String member) {
        send(tenantId, type, () -> permissions.usersWithRole("admin"), date, amount, member, ADMIN_LINK);
    }

    private void send(UUID tenantId, String type, java.util.function.Supplier<Collection<UUID>> recipients, String date, String amount, String member, String link) {
        try {
            TenantContext.runAs(tenantId, () -> {
                Collection<UUID> to = recipients.get();
                if (to.isEmpty()) return;
                String institution = tenants.byId(tenantId).map(TenantInfo::name).orElse("—");
                notifications.publish(new NotificationRequest(type, to, null, null,
                        List.of(NotificationRequest.clampParam(institution), date, amount, NotificationRequest.clampParam(member)), link));
            });
        } catch (RuntimeException e) {
            log.warn("Aviso de membresía {} no enviado para la institución {} ({})", type, tenantId, e.getClass().getSimpleName());
        }
    }

    private String memberName(MemberSub s) {
        try {
            return TenantContext.runAs(s.tenantId(), () -> accounts.findById(s.userId()).map(UserAccount::displayName).orElse("—"));
        } catch (RuntimeException e) {
            return "—";
        }
    }

    private static String day(Instant i) { return i == null ? "—" : DAY.format(i); }

    static String money(long cents) { return String.format(Locale.ROOT, "USD %d.%02d", cents / 100, Math.abs(cents % 100)); }
}
```

- [ ] **Step 4: Textos**

`messages.properties` (junto a `notification.billing.*`):

```properties
notification.membership.welcome.title=Bienvenido a {0}
notification.membership.welcome.body=Su membresía está activa: ya tiene acceso a todos los cursos de {0}.
notification.membership.welcome.email.subject=Su membresía en {0} está activa
notification.membership.welcome.email.body=Su membresía en {0} está activa y ya tiene acceso a todos sus cursos. Puede ver el estado de su membresía en «Mi membresía».
notification.membership.welcome.pref.label=Membresía activada
notification.membership.welcome.pref.description=Confirmación de que su membresía está activa.
notification.membership.payment-failed.title=No pudimos cobrar su membresía en {0}
notification.membership.payment-failed.body=PayPal no pudo cobrar la renovación. Revise su método de pago en PayPal; conserva el acceso hasta el {1}.
notification.membership.payment-failed.email.subject=No pudimos cobrar su membresía en {0}
notification.membership.payment-failed.email.body=PayPal no pudo cobrar la renovación de su membresía en {0}. Revise su método de pago en PayPal. Conserva el acceso hasta el {1}; después su matrícula quedará suspendida (su progreso se conserva).
notification.membership.payment-failed.pref.label=Pagos fallidos de la membresía
notification.membership.payment-failed.pref.description=Aviso cuando la renovación de su membresía no se puede cobrar.
notification.membership.expiring.title=Su membresía en {0} termina el {1}
notification.membership.expiring.body=Canceló la renovación: conserva el acceso hasta el {1}.
notification.membership.expiring.email.subject=Su membresía en {0} termina el {1}
notification.membership.expiring.email.body=Su membresía en {0} no se renovará: conserva el acceso hasta el {1}. Puede volver a unirse cuando quiera desde la página de la institución.
notification.membership.expiring.pref.label=Membresía por terminar
notification.membership.expiring.pref.description=Aviso unos días antes de que termine una membresía cancelada.
notification.membership.expired.title=Su membresía en {0} terminó
notification.membership.expired.body=Ya no tiene acceso a los cursos. Su progreso se conserva: puede volver a unirse cuando quiera.
notification.membership.expired.email.subject=Su membresía en {0} terminó
notification.membership.expired.email.body=Su membresía en {0} terminó el {1} y su matrícula quedó suspendida. Su progreso se conserva: puede volver a unirse cuando quiera desde la página de la institución.
notification.membership.expired.pref.label=Membresía terminada
notification.membership.expired.pref.description=Aviso cuando termina su membresía.
notification.membership.cancelled.title=Renovación cancelada en {0}
notification.membership.cancelled.body=No se le volverá a cobrar. Conserva el acceso hasta el {1}.
notification.membership.cancelled.email.subject=Renovación cancelada en {0}
notification.membership.cancelled.email.body=Canceló la renovación de su membresía en {0}: no se le volverá a cobrar y conserva el acceso hasta el {1}.
notification.membership.cancelled.pref.label=Renovación cancelada
notification.membership.cancelled.pref.description=Confirmación de que su membresía no se renovará.
notification.membership.member-joined.title=Nuevo miembro: {3}
notification.membership.member-joined.body={3} se unió a la membresía de {0}.
notification.membership.member-joined.email.subject=Nuevo miembro en {0}: {3}
notification.membership.member-joined.email.body={3} se unió a la membresía de {0} el {1}. Puede ver los miembros y los ingresos en «Ingresos».
notification.membership.member-joined.pref.label=Nuevos miembros
notification.membership.member-joined.pref.description=Aviso cada vez que alguien se une a la membresía de la institución.
notification.membership.member-left.title=Baja de miembro: {3}
notification.membership.member-left.body={3} dejó de tener acceso a la membresía de {0}.
notification.membership.member-left.email.subject=Baja de miembro en {0}: {3}
notification.membership.member-left.email.body={3} dejó de tener acceso a la membresía de {0} el {1}.
notification.membership.member-left.pref.label=Bajas de miembros
notification.membership.member-left.pref.description=Aviso cuando un miembro pierde el acceso.
notification.membership.refund.title=Reembolso de {2}
notification.membership.refund.body=Se registró un reembolso o una disputa de {2} en el libro mayor de {0}.
notification.membership.refund.email.subject=Reembolso de {2} en {0}
notification.membership.refund.email.body=El {1} se registró un reembolso o una disputa de {2} en el libro mayor de {0}. El saldo disponible ya lo descuenta; la membresía del miembro no se canceló.
notification.membership.refund.pref.label=Reembolsos de membresías
notification.membership.refund.pref.description=Aviso de cada reembolso o disputa de un pago de membresía.
```

`messages_en.properties`:

```properties
notification.membership.welcome.title=Welcome to {0}
notification.membership.welcome.body=Your membership is active: you now have access to every course at {0}.
notification.membership.welcome.email.subject=Your membership at {0} is active
notification.membership.welcome.email.body=Your membership at {0} is active and you now have access to all its courses. You can check your membership in "My membership".
notification.membership.welcome.pref.label=Membership activated
notification.membership.welcome.pref.description=Confirmation that your membership is active.
notification.membership.payment-failed.title=We could not charge your membership at {0}
notification.membership.payment-failed.body=PayPal could not charge the renewal. Check your payment method in PayPal; you keep access until {1}.
notification.membership.payment-failed.email.subject=We could not charge your membership at {0}
notification.membership.payment-failed.email.body=PayPal could not charge the renewal of your membership at {0}. Check your payment method in PayPal. You keep access until {1}; after that your enrolments will be suspended (your progress is kept).
notification.membership.payment-failed.pref.label=Failed membership payments
notification.membership.payment-failed.pref.description=Notice when your membership renewal cannot be charged.
notification.membership.expiring.title=Your membership at {0} ends on {1}
notification.membership.expiring.body=You cancelled the renewal: you keep access until {1}.
notification.membership.expiring.email.subject=Your membership at {0} ends on {1}
notification.membership.expiring.email.body=Your membership at {0} will not renew: you keep access until {1}. You can join again anytime from the institution's page.
notification.membership.expiring.pref.label=Membership ending
notification.membership.expiring.pref.description=Notice a few days before a cancelled membership ends.
notification.membership.expired.title=Your membership at {0} has ended
notification.membership.expired.body=You no longer have access to the courses. Your progress is kept: you can join again anytime.
notification.membership.expired.email.subject=Your membership at {0} has ended
notification.membership.expired.email.body=Your membership at {0} ended on {1} and your enrolments were suspended. Your progress is kept: you can join again anytime from the institution's page.
notification.membership.expired.pref.label=Membership ended
notification.membership.expired.pref.description=Notice when your membership ends.
notification.membership.cancelled.title=Renewal cancelled at {0}
notification.membership.cancelled.body=You will not be charged again. You keep access until {1}.
notification.membership.cancelled.email.subject=Renewal cancelled at {0}
notification.membership.cancelled.email.body=You cancelled the renewal of your membership at {0}: you will not be charged again and you keep access until {1}.
notification.membership.cancelled.pref.label=Renewal cancelled
notification.membership.cancelled.pref.description=Confirmation that your membership will not renew.
notification.membership.member-joined.title=New member: {3}
notification.membership.member-joined.body={3} joined the membership of {0}.
notification.membership.member-joined.email.subject=New member at {0}: {3}
notification.membership.member-joined.email.body={3} joined the membership of {0} on {1}. You can see members and income in "Income".
notification.membership.member-joined.pref.label=New members
notification.membership.member-joined.pref.description=Notice every time someone joins the institution's membership.
notification.membership.member-left.title=Member left: {3}
notification.membership.member-left.body={3} no longer has access to the membership of {0}.
notification.membership.member-left.email.subject=Member left {0}: {3}
notification.membership.member-left.email.body={3} lost access to the membership of {0} on {1}.
notification.membership.member-left.pref.label=Members leaving
notification.membership.member-left.pref.description=Notice when a member loses access.
notification.membership.refund.title=Refund of {2}
notification.membership.refund.body=A refund or dispute of {2} was recorded in the ledger of {0}.
notification.membership.refund.email.subject=Refund of {2} at {0}
notification.membership.refund.email.body=On {1} a refund or dispute of {2} was recorded in the ledger of {0}. The available balance already reflects it; the member's membership was not cancelled.
notification.membership.refund.pref.label=Membership refunds
notification.membership.refund.pref.description=Notice of every refund or dispute of a membership payment.
```

- [ ] **Step 5: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipNotifierTest,NotificationMessagesCompletenessTest,MessageBundlesTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/membership/internal/MembershipNotificationTypes.java backend/src/main/java/cloud/aulasvirtuales/lms/membership/internal/MembershipNotifier.java backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/test/java/cloud/aulasvirtuales/lms/membership/internal/MembershipNotifierTest.java
git commit -m "feat(membership): avisos al miembro y a los administradores con sus textos es/en

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 7: Ciclo de vida de la suscripción del miembro, webhook de membresías, libro mayor de cobros y barrido

**Files:**
- Create: `B/membership/internal/MemberSubscriptionService.java`, `B/membership/internal/MembershipPayPalHandler.java`
- Modify (test): `T/membership/internal/MembershipTestSupport.java` (`webhook`, `pendingPaid`, `activeMember`)
- Test: `T/membership/internal/MemberLifecycleTest.java`

**Interfaces:**
- Consumes: `PayPalGateway`, `PayPalStatus`, `BillingTerms`, `MembershipPayments.recordSale`, `LedgerService.recordSale/recordReversal`, `MemberSubscriptionStore`, `UserAccounts.findById/update/deleteIfPending`, `MembershipNotifier`, `ApplicationEventPublisher`, `PlatformTransactionManager`.
- Produces:
  - `MemberSubscriptionService implements Memberships` con: `attachPayPal(MemberSub pending, String planId, String hostname): PayPalGateway.RemoteSubscription` (crea la suscripción en PayPal con `custom_id = id`, `return_url = https://<host>/unirse/retorno?sub=<id>`, `cancel_url = https://<host>/unirse?cancelado=1`; si PayPal falla, cierra la PENDING y borra la cuenta PENDING); `reconcile(MemberSub): MemberSub`; `markPastDue(MemberSub): MemberSub`; `recordSale(MemberSub, PayPalSubscriptionHandler.Sale): String`; `recordReversal(PayPalSubscriptionHandler.Reversal)`; `cancelByMember(UUID tenantId, UUID userId): MemberSub`; `grantFree(UUID tenantId, UUID userId): MemberSub`; `confirmFree(UUID tenantId, Supplier<UUID> consumeToken): MemberSub`; `expireIfDue(MemberSub, Duration)`; `abandonPending(MemberSub)`; `markExpiring(MemberSub)`; `sweep()`; estáticos `isDue(MemberSub, Instant, Duration)` e `inForce(MemberSub, Instant, Duration)`.
  - `MembershipPayPalHandler implements billing.PayPalSubscriptionHandler`.
  - Publica `MembershipChanged(tenantId, userId)` tras el commit al activarse (primera vez), al volver de PAST_DUE a ACTIVE, al vencer, y al activarse una gratuita.

- [ ] **Step 1: Apoyo de pruebas**

`MembershipTestSupport.java`: añadir los imports `cloud.aulasvirtuales.lms.identity.NewUser`, `cloud.aulasvirtuales.lms.identity.UserAccount`, `cloud.aulasvirtuales.lms.identity.UserAccounts`, `cloud.aulasvirtuales.lms.shared.tenant.TenantContext`, `cloud.aulasvirtuales.lms.support.FakePayPal`, `org.springframework.http.MediaType`, `org.springframework.test.web.servlet.assertj.MvcTestResult`, los campos

```java
    @Autowired protected UserAccounts userAccounts;
    @Autowired protected MembershipOfferService offerService;
    @Autowired protected MemberSubscriptionService lifecycle;
```

y los métodos:

```java
    /** Webhook firmado (FakePayPal acepta la firma "ok") con un id de evento único: paypal_event es global. */
    protected MvcTestResult webhook(String type, String resourceJson) { return webhook("WH-M-" + UUID.randomUUID(), type, resourceJson); }

    protected MvcTestResult webhook(String eventId, String type, String resourceJson) {
        return mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(FakePayPal.get().webhookEvent(eventId, type, resourceJson))
                .header("PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID()).header("PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z")
                .header("PAYPAL-TRANSMISSION-SIG", "ok").header("PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert").header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .exchange();
    }

    /** Socio PENDING con su suscripción de PayPal creada (APPROVAL_PENDING), como la deja el alta pública. La oferta debe estar abierta con precio > 0. */
    protected MemberSub pendingPaid(String username) {
        UserAccount u = TenantContext.runAs(t.tenantId(), () -> userAccounts.createPending(new NewUser(username, username + "@x.test", "Socio " + username, "ClaveSocio123", "es")));
        MembershipOfferService.PayPalPlan plan = offerService.ensurePayPalPlan(t.tenantId());
        MemberSub pending = MemberSub.pending(t.tenantId(), u.id(), plan.priceCents(), MemberSource.PAYPAL);
        memberSubs.insert(pending);
        lifecycle.attachPayPal(pending, plan.id(), t.host());
        return memberSubs.byId(pending.id()).orElseThrow();
    }

    /** Socio con la suscripción aprobada en PayPal y conciliada (ACTIVE). */
    protected MemberSub activeMember(String username) {
        MemberSub s = pendingPaid(username);
        FakePayPal.get().activate(s.paypalSubscriptionId());
        return lifecycle.reconcile(s);
    }
```

- [ ] **Step 2: Escribir la prueba**

`T/membership/internal/MemberLifecycleTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingReconciler;
import cloud.aulasvirtuales.lms.billing.internal.PayPalEventStore;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.membership.LedgerBalance;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** El repaso recorre todas las instituciones: las aserciones filtran siempre por la institución o la suscripción de la prueba. */
class MemberLifecycleTest extends MembershipTestSupport {

    @Autowired BillingReconciler reconciler;
    @Autowired LedgerService ledger;
    @Autowired Memberships memberships;
    @Autowired PayPalEventStore eventStore;

    @BeforeEach
    void openPaidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
    }

    private int login(String login, String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getStatus();
    }

    private MemberSub reload(MemberSub s) { return memberSubs.byId(s.id()).orElseThrow(); }

    private String sale(MemberSub s, String saleId, String total) {
        return "{\"id\":\"%s\",\"billing_agreement_id\":\"%s\",\"amount\":{\"total\":\"%s\",\"currency\":\"USD\"},\"create_time\":\"%s\"}"
                .formatted(saleId, s.paypalSubscriptionId(), total, Instant.now());
    }

    @Test
    void approvalActivatesTheMembershipAndThePendingAccount() {
        MemberSub s = pendingPaid("socio1");
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().customId()).isEqualTo(s.id().toString());
        assertThat(login("socio1@x.test", "ClaveSocio123")).isEqualTo(403);
        assertThat(lifecycle.reconcile(s).status()).isEqualTo(SubscriptionStatus.PENDING);   // retorno antes de aprobar: sigue PENDING
        FakePayPal.get().activate(s.paypalSubscriptionId());
        assertThat(webhook("BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}").getResponse().getStatus()).isEqualTo(200);
        lifecycle.reconcile(s);   // el retorno llega después: idempotente
        MemberSub active = reload(s);
        assertThat(active.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(active.currentPeriodEnd()).isAfter(Instant.now().plus(Duration.ofDays(29)));
        assertThat(login("socio1@x.test", "ClaveSocio123")).isEqualTo(200);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(memberships.activeMemberIds(t.tenantId())).containsExactly(s.userId());
        assertThat(notices("membership.welcome")).isEqualTo(1);
        assertThat(notices("membership.member-joined")).isEqualTo(1);
    }

    @Test
    void concurrentReconciliationsActivateOnceAndWelcomeOnce() throws Exception {
        MemberSub s = pendingPaid("socio2");
        FakePayPal.get().activate(s.paypalSubscriptionId());
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MemberSub>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) results.add(pool.submit(() -> { go.await(); return lifecycle.reconcile(s); }));
            go.countDown();
            for (Future<MemberSub> f : results) assertThat(f.get(30, TimeUnit.SECONDS).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        } finally {
            pool.shutdownNow();
        }
        assertThat(notices("membership.welcome")).isEqualTo(1);
    }

    @Test
    void saleCreatesOneMembershipPaymentAndOneHeldSaleEntryEvenIfRepeated() {
        MemberSub s = activeMember("socio3");
        String body = sale(s, "SALE-M-" + UUID.randomUUID(), "15.00");
        String eventId = "WH-M-" + UUID.randomUUID();
        assertThat(webhook(eventId, "PAYMENT.SALE.COMPLETED", body).getResponse().getStatus()).isEqualTo(200);
        assertThat(webhook(eventId, "PAYMENT.SALE.COMPLETED", body).getResponse().getStatus()).isEqualTo(200);   // mismo evento: no se reprocesa
        assertThat(webhook("PAYMENT.SALE.COMPLETED", body).getResponse().getStatus()).isEqualTo(200);            // otro evento, misma venta
        assertThat(superuserCount("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + s.id() + "' AND kind = 'MEMBERSHIP' AND amount_cents = 1500")).isEqualTo(1);
        assertThat(superuserCount("SELECT count(*) FROM ledger_entry WHERE tenant_id = '" + t.tenantId()
                + "' AND kind = 'SALE' AND amount_cents = 1500 AND available_at > now() + interval '6 days'")).isEqualTo(1);
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(0, 1500));
    }

    @Test
    void aRefundAddsANegativeEntryAndKeepsTheMembership() {
        MemberSub s = activeMember("socio4");
        String saleId = "SALE-M-" + UUID.randomUUID();
        webhook("PAYMENT.SALE.COMPLETED", sale(s, saleId, "15.00"));
        String refund = "{\"id\":\"REF-" + UUID.randomUUID() + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"15.00\"}}";
        assertThat(webhook("PAYMENT.SALE.REFUNDED", refund).getResponse().getStatus()).isEqualTo(200);
        assertThat(webhook("PAYMENT.SALE.REFUNDED", refund).getResponse().getStatus()).isEqualTo(200);   // reenvío con otro id de evento
        assertThat(ledger.balance(t.tenantId())).isEqualTo(new LedgerBalance(-1500, 1500));
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);   // la membresía no se cancela sola
        assertThat(notices("membership.refund")).isEqualTo(1);
    }

    @Test
    void aFailedPaymentGivesGraceAndTheSweepExpiresItAfterwards() {
        MemberSub s = activeMember("socio5");
        FakePayPal.get().suspend(s.paypalSubscriptionId());
        webhook("BILLING.SUBSCRIPTION.PAYMENT.FAILED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();   // dentro de la gracia
        assertThat(notices("membership.payment-failed")).isEqualTo(1);
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '8 days' WHERE id = '" + s.id() + "'");
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isFalse();   // tope duro aunque el repaso no haya pasado
        reconciler.tick();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");   // baja confirmada antes de vencer
        assertThat(notices("membership.expired")).isEqualTo(1);
        assertThat(notices("membership.member-left")).isEqualTo(1);
    }

    @Test
    void memberCancellationKeepsAccessUntilThePeriodEndAndIsOnlyMarkedAfterPayPalConfirms() {
        MemberSub s = activeMember("socio6");
        FakePayPal.get().failCancellation(true);
        assertThatThrownBy(() -> lifecycle.cancelByMember(t.tenantId(), s.userId())).isInstanceOf(DomainException.class);
        assertThat(reload(s).cancelAtPeriodEnd()).isFalse();
        FakePayPal.get().failCancellation(false);
        lifecycle.cancelByMember(t.tenantId(), s.userId());
        MemberSub c = reload(s);
        assertThat(c.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(c.cancelAtPeriodEnd()).isTrue();
        assertThat(memberships.isActiveMember(t.tenantId(), s.userId())).isTrue();
        assertThat(notices("membership.cancelled")).isEqualTo(1);
        superuser("UPDATE member_subscription SET current_period_end = now() + interval '2 days' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        assertThat(notices("membership.expiring")).isEqualTo(1);
        superuser("UPDATE member_subscription SET current_period_end = now() - interval '1 minute' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(notices("membership.expiring")).isEqualTo(1);   // una sola vez
    }

    @Test
    void cancellingAtPayPalFlagsTheEndOfThePeriod() {
        MemberSub s = activeMember("socio7");
        FakePayPal.get().cancel(s.paypalSubscriptionId());
        webhook("BILLING.SUBSCRIPTION.CANCELLED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(reload(s).cancelAtPeriodEnd()).isTrue();
        assertThat(notices("membership.cancelled")).isEqualTo(1);
    }

    @Test
    void anAbandonedPendingIsClosedLocallyWithoutCancellingAtPayPalAndItsAccountIsDeleted() {
        MemberSub s = pendingPaid("socio8");
        superuser("UPDATE member_subscription SET created_at = now() - interval '25 hours' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions/" + s.paypalSubscriptionId() + "/cancel")).isZero();
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + s.userId() + "'")).isZero();
    }

    @Test
    void aLateApprovalOfAClosedPendingIsCancelledAtPayPal() {
        MemberSub s = pendingPaid("socio9");
        superuser("UPDATE member_subscription SET created_at = now() - interval '25 hours' WHERE id = '" + s.id() + "'");
        reconciler.tick();
        FakePayPal.get().activate(s.paypalSubscriptionId());   // la persona aprueba tarde
        assertThat(webhook("BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + s.paypalSubscriptionId() + "\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.CANCELLED);
    }

    @Test
    void webhooksAreRoutedByThePayPalIdNeverByCustomId() {
        MemberSub s = pendingPaid("socio10");
        FakePayPal.get().activate(s.paypalSubscriptionId());
        String eventId = "WH-M-" + UUID.randomUUID();
        assertThat(webhook(eventId, "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-forged-" + UUID.randomUUID() + "\",\"custom_id\":\"" + s.id() + "\"}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf(eventId)).contains("unknown subscription");
        assertThat(reload(s).status()).isEqualTo(SubscriptionStatus.PENDING);
    }

    @Test
    void aPayPalFailureCreatingTheSubscriptionLeavesNothingBehind() {
        FakePayPal.get().respondWith("<html>proxy</html>");   // toda llamada a PayPal responde 200 con un cuerpo que no es JSON
        UserAccount u = TenantContext.runAs(t.tenantId(),
                () -> userAccounts.createPending(new NewUser("socio11", "socio11@x.test", "Socio 11", "ClaveSocio123", "es")));
        MemberSub pending = MemberSub.pending(t.tenantId(), u.id(), 1500, MemberSource.PAYPAL);
        memberSubs.insert(pending);
        assertThatThrownBy(() -> lifecycle.attachPayPal(pending, "P-fixed", t.host())).isInstanceOf(DomainException.class);
        assertThat(reload(pending).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE id = '" + u.id() + "'")).isZero();
    }
}
```

- [ ] **Step 3: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MemberLifecycleTest`
Expected: FAIL de compilación (`MemberSubscriptionService` no existe).

- [ ] **Step 4: Servicio del ciclo de vida**

`B/membership/internal/MemberSubscriptionService.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.BillingTerms;
import cloud.aulasvirtuales.lms.billing.MembershipPayments;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.MembershipChanged;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ciclo de vida de la suscripción del miembro (spec B §4.3), con las reglas de A: PayPal se lee o se llama SIEMPRE fuera de la
 * transacción; cada escritura relee la fila bajo su bloqueo ({@code membership:sub:<id>}) dentro de una transacción corta abierta
 * bajo la institución de la fila (toca {@code app_user} con RLS); los avisos y {@link MembershipChanged} salen tras el commit. Una
 * PENDING sin aprobar se cierra en local sin pedir la baja (PayPal solo cancela ACTIVE/SUSPENDED) y una baja solo cambia el estado
 * local si PayPal la confirma o ya no cobra.
 */
@Service
public class MemberSubscriptionService implements Memberships {

    private static final Logger log = LoggerFactory.getLogger(MemberSubscriptionService.class);
    static final Duration PENDING_MAX_AGE = Duration.ofHours(24);
    static final Duration EXPIRING_LEAD = Duration.ofDays(3);
    static final int MAX_PER_TICK = 200;

    /** Resultado de una escritura: la fila resultante y el aviso (si procede) que se emite después del commit. */
    private record Outcome(MemberSub sub, Runnable notice) { }

    private final MemberSubscriptionStore subs;
    private final PayPalGateway paypal;
    private final BillingTerms terms;
    private final MembershipPayments payments;
    private final LedgerService ledger;
    private final UserAccounts accounts;
    private final MembershipNotifier notifier;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;

    MemberSubscriptionService(MemberSubscriptionStore subs, PayPalGateway paypal, BillingTerms terms, MembershipPayments payments, LedgerService ledger,
                              UserAccounts accounts, MembershipNotifier notifier, ApplicationEventPublisher events, PlatformTransactionManager txManager) {
        this.subs = subs; this.paypal = paypal; this.terms = terms; this.payments = payments; this.ledger = ledger;
        this.accounts = accounts; this.notifier = notifier; this.events = events;
        this.tx = new TransactionTemplate(txManager);
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ Memberships

    @Override
    public boolean isActiveMember(UUID tenantId, UUID userId) {
        return subs.openOf(tenantId, userId).filter(s -> inForce(s, Instant.now(), grace())).isPresent();
    }

    @Override
    public List<UUID> activeMemberIds(UUID tenantId) {
        Instant now = Instant.now();
        Duration grace = grace();
        return subs.activeOrPastDue(tenantId).stream().filter(s -> inForce(s, now, grace)).map(MemberSub::userId).distinct().toList();
    }

    /**
     * Vigencia con tope duro aunque el repaso se retrase (aprendizaje de A): FREE/MANUAL ACTIVE sin fin o hasta su fin; PAYPAL ACTIVE
     * hasta el fin más la gracia (sin marca) o hasta el fin (marcada para terminar); PAST_DUE hasta el fin más la gracia.
     */
    static boolean inForce(MemberSub s, Instant now, Duration grace) {
        Instant end = s.currentPeriodEnd();
        return switch (s.status()) {
            case ACTIVE -> {
                if (end == null) yield true;
                boolean renewable = s.source() == MemberSource.PAYPAL && !s.cancelAtPeriodEnd();
                yield !now.isAfter(renewable ? end.plus(grace) : end);
            }
            case PAST_DUE -> end != null && !now.isAfter(end.plus(grace));
            case PENDING, CANCELLED, EXPIRED -> false;
        };
    }

    // ------------------------------------------------------------------ alta

    /**
     * Crea en PayPal la suscripción de una fila PENDING ya confirmada en BD ({@code custom_id} = id de la fila, solo informativo: el
     * enrutado es por el id de PayPal). Si PayPal falla, la fila se cierra y la cuenta PENDING (si lo es) se borra antes de relanzar.
     * Si la escritura del id fallara después, la suscripción queda APPROVAL_PENDING sin enlace entregado: no puede cobrar.
     */
    public PayPalGateway.RemoteSubscription attachPayPal(MemberSub pending, String planId, String hostname) {
        String base = "https://" + hostname + "/unirse";
        PayPalGateway.RemoteSubscription created;
        try {
            created = paypal.createSubscription(planId, pending.id().toString(), base + "/retorno?sub=" + pending.id(), base + "?cancelado=1");
        } catch (RuntimeException e) {
            emit(write(pending.tenantId(), () -> {
                MemberSub fresh = locked(pending);
                return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
            }));
            throw e;
        }
        write(pending.tenantId(), () -> {
            subs.lock(pending.id());
            subs.attachPayPal(pending.id(), created.id(), planId);
            return null;
        });
        return created;
    }

    /** Persona con sesión que se une a una membresía de precio 0: ACTIVE al instante (R15). 409 BILLING_STATE si ya tiene una abierta. */
    public MemberSub grantFree(UUID tenantId, UUID userId) {
        return emit(write(tenantId, () -> {
            Instant now = Instant.now();
            MemberSub s = new MemberSub(UUID.randomUUID(), tenantId, userId, 0, SubscriptionStatus.ACTIVE, MemberSource.FREE, null, null, now, null, false,
                    null, now, now);
            try {
                subs.insert(s);
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                throw new DomainException(ErrorCode.BILLING_STATE);
            }
            changed(s);
            return new Outcome(s, () -> { notifier.welcome(s); notifier.memberJoined(s); });
        }));
    }

    /**
     * Confirmación del correo de un alta gratuita: consume el enlace, activa la cuenta PENDING y la suscripción PENDING FREE en una sola
     * transacción. Sin suscripción PENDING FREE abierta: 401 TOKEN_INVALID (y el consumo se deshace).
     */
    public MemberSub confirmFree(UUID tenantId, Supplier<UUID> consumeToken) {
        return emit(write(tenantId, () -> {
            UUID userId = consumeToken.get();
            MemberSub s = subs.openOf(tenantId, userId).filter(x -> x.status() == SubscriptionStatus.PENDING && x.source() == MemberSource.FREE)
                    .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
            MemberSub fresh = locked(s);
            if (fresh.status() != SubscriptionStatus.PENDING) throw new DomainException(ErrorCode.TOKEN_INVALID);
            MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, Instant.now(), null, false);
            subs.update(u);
            activateAccount(u.userId());
            changed(u);
            return new Outcome(u, () -> { notifier.welcome(u); notifier.memberJoined(u); });
        }));
    }

    // ------------------------------------------------------------------ conciliación

    /** Lee PayPal (fuera de toda transacción) y aplica su estado. Idempotente. Una fila terminal también se lee: si PayPal cobra, se da de baja allí. */
    public MemberSub reconcile(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (cur.source() != MemberSource.PAYPAL || cur.paypalSubscriptionId() == null) return cur;
        return apply(cur, paypal.getSubscription(cur.paypalSubscriptionId()));
    }

    MemberSub apply(MemberSub s, PayPalGateway.RemoteSubscription remote) {
        PayPalStatus status = PayPalStatus.of(remote.status());
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (!cur.status().open()) {
            if (status.cancellable()) retireStranded(cur);
            return cur;
        }
        Outcome o = switch (status) {
            case ACTIVE -> activate(cur, remote);
            case SUSPENDED -> write(cur.tenantId(), () -> pastDue(cur));
            case CANCELLED, EXPIRED -> write(cur.tenantId(), () -> remoteEnded(cur));
            default -> new Outcome(cur, null);   // APPROVAL_PENDING, APPROVED y desconocidos: sigue como está
        };
        return emit(o);
    }

    /** Terminal aquí pero PayPal cobra (p. ej. una PENDING cerrada que se aprobó tarde): se da de baja allí (mejor esfuerzo, registrado). */
    private void retireStranded(MemberSub cur) {
        log.warn("La membresía {} no está vigente aquí pero PayPal la tiene activa: se cancela en PayPal", cur.id());
        tryCancel(cur, "Membresía no vigente");
    }

    private Outcome activate(MemberSub s, PayPalGateway.RemoteSubscription remote) {
        if (s.cancelAtPeriodEnd()) tryCancel(s, "Baja pedida por el miembro");   // marcada para terminar pero PayPal sigue cobrando: reintenta la baja
        return write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open()) return new Outcome(fresh, null);
            Instant now = Instant.now();
            Instant start = remote.startTime() != null ? remote.startTime() : fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now;
            Instant end = remote.nextBillingTime() != null ? remote.nextBillingTime() : plusMonth(start);
            boolean first = fresh.status() == SubscriptionStatus.PENDING;
            boolean recovered = fresh.status() == SubscriptionStatus.PAST_DUE;
            MemberSub u = fresh.with(SubscriptionStatus.ACTIVE, start, end, fresh.cancelAtPeriodEnd());
            subs.update(u);
            if (first) activateAccount(u.userId());
            if (first || recovered) changed(u);
            return new Outcome(u, first ? () -> { notifier.welcome(u); notifier.memberJoined(u); } : null);
        });
    }

    public MemberSub markPastDue(MemberSub s) { return emit(write(s.tenantId(), () -> pastDue(s))); }

    private Outcome pastDue(MemberSub s) {
        MemberSub fresh = locked(s);
        if (fresh.status() != SubscriptionStatus.ACTIVE) return new Outcome(fresh, null);
        MemberSub u = fresh.with(SubscriptionStatus.PAST_DUE, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        return new Outcome(u, () -> notifier.paymentFailed(u));
    }

    /** PayPal canceló o venció: con periodo pagado por delante conserva el acceso hasta su fin (marcada); si no, vence. Dentro de una transacción. */
    private Outcome remoteEnded(MemberSub s) {
        MemberSub fresh = locked(s);
        if (!fresh.status().open()) return new Outcome(fresh, null);
        if (fresh.status() == SubscriptionStatus.PENDING) return closeNow(fresh);
        if (fresh.currentPeriodEnd() != null && fresh.currentPeriodEnd().isAfter(Instant.now())) {
            if (fresh.cancelAtPeriodEnd()) return new Outcome(fresh, null);
            MemberSub u = fresh.with(fresh.status(), fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
            subs.update(u);
            return new Outcome(u, () -> notifier.cancelled(u));
        }
        return expireNow(fresh);
    }

    /** Vence la fila (ya bajo su bloqueo): pierde el acceso y las matrículas se suspenden tras el commit. */
    private Outcome expireNow(MemberSub fresh) {
        MemberSub u = fresh.with(SubscriptionStatus.EXPIRED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u);
        return new Outcome(u, () -> { notifier.expired(u); notifier.memberLeft(u); });
    }

    /** Cierra (CANCELLED) una PENDING que no cobra y borra su cuenta si sigue PENDING (nunca llegó a ser miembro). Bajo el bloqueo de la fila. */
    private Outcome closeNow(MemberSub fresh) {
        MemberSub u = fresh.with(SubscriptionStatus.CANCELLED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), false);
        subs.update(u);
        accounts.deleteIfPending(fresh.userId());
        return new Outcome(u, null);
    }

    // ------------------------------------------------------------------ cobros y reembolsos (spec B §4.5)

    /**
     * Pago de membresía y su asiento SALE en UNA transacción (la venta y el asiento son únicos: un reintento no duplica nada); después
     * concilia (extiende el periodo; un PAST_DUE vuelve a ACTIVE). Si PayPal no responde al conciliar, se relanza: PayPal reintenta.
     */
    public String recordSale(MemberSub s, PayPalSubscriptionHandler.Sale sale) {
        if (sale == null) {
            log.warn("Venta de PayPal sin id o con importe no válido para la membresía {}", s.id());
            reconcile(s);
            return "invalid sale";
        }
        write(s.tenantId(), () -> {
            payments.recordSale(s.tenantId(), s.id(), sale.amountCents(), sale.saleId(), sale.paidAt())
                    .ifPresent(paymentId -> ledger.recordSale(s.tenantId(), paymentId, sale.amountCents(), sale.paidAt()));
            return null;
        });
        reconcile(s);
        return null;
    }

    /**
     * Dentro de la transacción de billing que marca el pago REFUNDED: asiento negativo idempotente. El aviso sale tras ese commit y en una
     * transacción NUEVA bajo la institución: en {@code afterCommit} los recursos de la transacción terminada siguen ligados y una REQUIRED
     * se uniría a ella (sus escrituras se perderían).
     */
    public void recordReversal(PayPalSubscriptionHandler.Reversal r) {
        if (!ledger.recordReversal(r.tenantId(), r.paymentId(), r.kind(), r.amountCents())) return;
        afterCommit(() -> {
            try {
                TenantContext.runAs(r.tenantId(), () -> newTx.executeWithoutResult(st -> notifier.refund(r.tenantId(), r.amountCents())));
            } catch (RuntimeException e) {
                log.warn("Aviso de reembolso no enviado para la institución {} ({})", r.tenantId(), e.getClass().getSimpleName());
            }
        });
    }

    // ------------------------------------------------------------------ baja del miembro

    /**
     * «Cancelar al fin del periodo»: PayPal primero; solo con la baja confirmada (o PayPal ya sin cobrar) se marca en local. Una
     * gratuita (o sin periodo por delante) vence al instante.
     */
    public MemberSub cancelByMember(UUID tenantId, UUID userId) {
        MemberSub s = subs.openOf(tenantId, userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (s.status() == SubscriptionStatus.PENDING || s.cancelAtPeriodEnd()) throw new DomainException(ErrorCode.BILLING_STATE);
        cancelStrict(s, "Baja pedida por el miembro");
        return emit(write(tenantId, () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open() || fresh.cancelAtPeriodEnd()) return new Outcome(fresh, null);
            if (fresh.source() != MemberSource.PAYPAL || fresh.currentPeriodEnd() == null || !fresh.currentPeriodEnd().isAfter(Instant.now())) return expireNow(fresh);
            MemberSub u = fresh.with(fresh.status(), fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
            subs.update(u);
            return new Outcome(u, () -> notifier.cancelled(u));
        }));
    }

    // ------------------------------------------------------------------ repaso (bajo el candado de sesión de billing, sin transacción exterior)

    public void sweep() {
        Instant now = Instant.now();
        Duration grace = grace();
        for (MemberSub s : subs.openForSweep(MAX_PER_TICK)) {
            try {
                sweepOne(s, now, grace);
            } catch (RuntimeException e) {
                log.warn("Repaso de membresías: suscripción {} no procesada ({})", s.id(), e.getClass().getSimpleName());
            }
        }
    }

    private void sweepOne(MemberSub s, Instant now, Duration grace) {
        if (s.status() == SubscriptionStatus.PENDING) {
            if (s.createdAt().isBefore(now.minus(PENDING_MAX_AGE))) abandonPending(s);
            else if (s.paypalSubscriptionId() != null) reconcile(s);
            return;
        }
        if (isDue(s, now, grace)) {
            expireIfDue(s, grace);
            return;
        }
        if (s.source() != MemberSource.PAYPAL) return;
        if (s.cancelAtPeriodEnd() && s.expiringNotifiedAt() == null && s.currentPeriodEnd() != null && !s.currentPeriodEnd().isAfter(now.plus(EXPIRING_LEAD))) {
            markExpiring(s);
        }
        reconcile(s);   // incluye las marcadas: reintenta su baja si PayPal sigue cobrando
    }

    /** ¿Le toca vencer? FREE/MANUAL solo si están marcadas y pasó el fin; PAYPAL marcada al pasar el fin, sin marca o PAST_DUE al pasar fin + gracia. */
    static boolean isDue(MemberSub s, Instant now, Duration grace) {
        if (s.currentPeriodEnd() == null || (s.status() != SubscriptionStatus.ACTIVE && s.status() != SubscriptionStatus.PAST_DUE)) return false;
        if (s.source() != MemberSource.PAYPAL) return s.cancelAtPeriodEnd() && s.currentPeriodEnd().isBefore(now);
        if (s.status() == SubscriptionStatus.ACTIVE && s.cancelAtPeriodEnd()) return s.currentPeriodEnd().isBefore(now);
        return s.currentPeriodEnd().plus(grace).isBefore(now);
    }

    /**
     * Vence si le toca, sin tocar el estado local hasta confirmar en PayPal: sin marca se lee PayPal primero (ACTIVE ⇒ se aplica, estaba
     * renovada; SUSPENDED/CANCELLED/EXPIRED o desconocida ⇒ baja confirmada); con marca, baja confirmada. Sin confirmación, sigue abierta
     * y marcada para que el repaso reintente.
     */
    public MemberSub expireIfDue(MemberSub s, Duration grace) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (!isDue(cur, Instant.now(), grace)) return cur;
        if (cur.source() == MemberSource.PAYPAL && cur.paypalSubscriptionId() != null) {
            if (!cur.cancelAtPeriodEnd()) {
                PayPalGateway.RemoteSubscription remote = null;
                try {
                    remote = paypal.getSubscription(cur.paypalSubscriptionId());
                } catch (DomainException e) {
                    if (!notFound(e)) throw e;
                }
                if (remote != null) {
                    PayPalStatus st = PayPalStatus.of(remote.status());
                    if (st == PayPalStatus.ACTIVE) return apply(cur, remote);
                    if (st != PayPalStatus.SUSPENDED && st != PayPalStatus.CANCELLED && st != PayPalStatus.EXPIRED) return cur;
                }
            }
            if (!tryCancel(cur, "Membresía vencida")) return keepOpenFlagged(cur);
        }
        return emit(write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            return isDue(fresh, Instant.now(), grace) ? expireNow(fresh) : new Outcome(fresh, null);
        }));
    }

    private MemberSub keepOpenFlagged(MemberSub cur) {
        return write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            if (!fresh.status().open() || fresh.cancelAtPeriodEnd()) return fresh;
            MemberSub u = fresh.with(fresh.status(), fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
            subs.update(u);
            return u;
        });
    }

    /** PENDING de más de 24 h: si PayPal ya la aprobó o cerró, se concilia; si sigue APPROVAL_PENDING o no existe, se cierra aquí sin baja (R12). */
    public MemberSub abandonPending(MemberSub s) {
        MemberSub cur = subs.byId(s.id()).orElse(s);
        if (cur.status() != SubscriptionStatus.PENDING) return cur;
        if (cur.source() == MemberSource.PAYPAL && cur.paypalSubscriptionId() != null) {
            PayPalGateway.RemoteSubscription remote = null;
            try {
                remote = paypal.getSubscription(cur.paypalSubscriptionId());
            } catch (DomainException e) {
                if (!notFound(e)) throw e;   // si no se puede leer, no se cierra a ciegas
            }
            if (remote != null && PayPalStatus.of(remote.status()) != PayPalStatus.APPROVAL_PENDING) return apply(cur, remote);
        }
        return emit(write(cur.tenantId(), () -> {
            MemberSub fresh = locked(cur);
            return fresh.status() == SubscriptionStatus.PENDING ? closeNow(fresh) : new Outcome(fresh, null);
        }));
    }

    /** Aviso único «termina el …» de una marcada para terminar; marca y avisa bajo el bloqueo para que dos nodos no lo dupliquen. */
    public MemberSub markExpiring(MemberSub s) {
        return emit(write(s.tenantId(), () -> {
            MemberSub fresh = locked(s);
            if (!fresh.status().open() || fresh.expiringNotifiedAt() != null) return new Outcome(fresh, null);
            MemberSub u = fresh.withExpiringNotified(Instant.now());
            subs.update(u);
            return new Outcome(u, () -> notifier.expiring(u));
        }));
    }

    // ------------------------------------------------------------------ utilidades

    /** Transacción corta bajo la institución de la fila (app_user y matrícula tienen RLS; las tablas de cobros son globales). */
    private <T> T write(UUID tenantId, Supplier<T> body) {
        return TenantContext.runAs(tenantId, () -> tx.execute(st -> body.get()));
    }

    private MemberSub locked(MemberSub s) {
        subs.lock(s.id());
        return subs.byId(s.id()).orElse(s);
    }

    /** PENDING → ACTIVE de la cuenta del alta pública (sin plaza: PENDING ya cuenta). Una cuenta suspendida por el admin no se toca. */
    private void activateAccount(UUID userId) {
        accounts.findById(userId).filter(u -> u.status() == UserAccount.UserStatusView.PENDING)
                .ifPresent(u -> accounts.update(userId, null, null, null, UserAccount.UserStatusView.ACTIVE));
    }

    /** Baja en PayPal que propaga el fallo; no es error que ya no cobre (CANCELLED, EXPIRED, APPROVAL_PENDING o desconocida). */
    private void cancelStrict(MemberSub s, String reason) {
        if (s.source() != MemberSource.PAYPAL || s.paypalSubscriptionId() == null) return;
        try {
            paypal.cancelSubscription(s.paypalSubscriptionId(), reason);
        } catch (DomainException e) {
            PayPalStatus remote;
            try {
                remote = PayPalStatus.of(paypal.getSubscription(s.paypalSubscriptionId()).status());
            } catch (DomainException again) {
                if (notFound(again)) return;
                throw e;
            }
            if (!remote.notCharging()) throw e;
        }
    }

    private boolean tryCancel(MemberSub s, String reason) {
        try {
            cancelStrict(s, reason);
            return true;
        } catch (DomainException e) {
            log.warn("No se pudo cancelar en PayPal la membresía {}", s.id());
            return false;
        }
    }

    private static boolean notFound(DomainException e) { return Integer.valueOf(404).equals(e.properties().get("status")); }

    private static Instant plusMonth(Instant start) { return start.atOffset(ZoneOffset.UTC).plus(Period.ofMonths(1)).toInstant(); }

    private Duration grace() { return Duration.ofDays(terms.graceDays()); }

    private MemberSub emit(Outcome o) {
        if (o.notice() != null) {
            try {
                o.notice().run();
            } catch (RuntimeException e) {
                log.warn("No se pudo emitir el aviso de la membresía {} ({})", o.sub().id(), e.getClass().getSimpleName());
            }
        }
        return o.sub();
    }

    /** {@link MembershipChanged} tras el commit (los oyentes leen lo confirmado en una transacción nueva); sin transacción, ya. */
    private void changed(MemberSub s) {
        MembershipChanged event = new MembershipChanged(s.tenantId(), s.userId());
        afterCommit(() -> events.publishEvent(event));
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }
}
```

> Regla de transacciones de este servicio: los avisos que salen de `emit(...)` corren **después** de que `write(...)` haya terminado
> (fuera de toda transacción); lo único que se registra en `afterCommit` es `MembershipChanged` (sus oyentes abren `REQUIRES_NEW`) y el
> aviso de reembolso, que se envuelve explícitamente en `REQUIRES_NEW` bajo la institución.

- [ ] **Step 5: Manejador del webhook**

`B/membership/internal/MembershipPayPalHandler.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.PayPalSubscriptionHandler;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Recibe de billing (R1) los eventos de las suscripciones de miembros, siempre por su id de PayPal, y el barrido del repaso (R4). */
@Component
class MembershipPayPalHandler implements PayPalSubscriptionHandler {

    private final MemberSubscriptionStore subs;
    private final MemberSubscriptionService service;

    MembershipPayPalHandler(MemberSubscriptionStore subs, MemberSubscriptionService service) {
        this.subs = subs;
        this.service = service;
    }

    @Override
    public Result onEvent(Event event) {
        Optional<MemberSub> s = event.subscriptionId() == null ? Optional.empty() : subs.byPayPalId(event.subscriptionId());
        if (s.isEmpty()) return Result.NOT_MINE;
        return switch (event.type()) {
            case "PAYMENT.SALE.COMPLETED" -> Result.handled(service.recordSale(s.get(), event.sale()));
            case "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "BILLING.SUBSCRIPTION.SUSPENDED" -> {
                service.markPastDue(s.get());
                yield Result.handled(null);
            }
            default -> {   // ACTIVATED, UPDATED, RE-ACTIVATED, CANCELLED, EXPIRED
                service.reconcile(s.get());
                yield Result.handled(null);
            }
        };
    }

    @Override
    public void onPaymentReversed(Reversal reversal) { service.recordReversal(reversal); }

    @Override
    public void sweep() { service.sweep(); }
}
```

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MemberLifecycleTest,MembershipBillingApiTest,PayPalWebhookTest,BillingReconcilerTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/membership backend/src/test/java/cloud/aulasvirtuales/lms/membership
git commit -m "feat(membership): ciclo de vida del miembro con PayPal, cobros y reembolsos en el libro mayor, barrido en el repaso de cobros

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 8: Alta pública (`/api/public/membership`), retorno, confirmación, alta con sesión, «Mi membresía» y límites de abuso

**Files:**
- Create: `B/membership/internal/MembershipJoinService.java`, `B/membership/internal/web/PublicMembershipController.java`
- Modify: `B/membership/internal/web/MembershipDtos.java`, `B/membership/internal/web/TenantMembershipController.java`
- Modify: `B/auth/internal/security/RateLimitProperties.java`, `B/auth/internal/security/RateLimitFilter.java:54-71`, `backend/src/main/resources/application.yml:152-163`, `backend/src/test/resources/application-test.yml:17-25`
- Modify (test): `T/auth/internal/security/RateLimitFilterTest.java:18,165` (+ prueba nueva)
- Test: `T/membership/internal/MembershipJoinTest.java`

**Interfaces:**
- Consumes: `MembershipOfferService.requireOpen/open/ensurePayPalPlan`, `MembershipOfferStore.get`, `MemberSubscriptionService.attachPayPal/reconcile/grantFree/confirmFree/cancelByMember`, `MemberSubscriptionStore`, `UserAccounts.findByLogin/createPending/verifyPassword`, `AccountConfirmations`, `PayPalGateway.getSubscription`, `Courses.visibleCourses()`, `TenantLookup.byId(...).primaryHostname()`.
- Produces:
  - `MembershipJoinService.PublicView(boolean enabled, int priceCents, String title, String benefits, List<PublicCourse> courses)`, `PublicCourse(UUID id, String fullName, String summary)`, `JoinResult(UUID subscriptionId, String approvalUrl, boolean confirmationSent)`; métodos `publicView(UUID, boolean withCourses)`, `joinNew(UUID tenantId, String displayName, String email, String password, String locale)`, `joinSignedIn(UUID tenantId, UUID userId)`, `afterReturn(UUID tenantId, UUID subscriptionId): SubscriptionStatus`, `confirm(UUID tenantId, String token): SubscriptionStatus`, `mine(UUID tenantId, UUID userId): Optional<MemberSub>`.
  - HTTP: `GET /api/public/membership` → `PublicView` (caché 30 s); `POST /api/public/membership/join` `{displayName, email, password, locale}` → `{subscriptionId, approvalUrl, confirmationSent}`; `POST /api/public/membership/return` `{subscriptionId}` → `{status, accountReady}`; `POST /api/public/membership/confirm` `{token}` → `{status, accountReady}`; `GET /api/tenant/membership/me` → `{offer, subscription}`; `POST /api/tenant/membership/join` → `JoinResponse`; `POST /api/tenant/membership/me/cancel` → `{offer, subscription}`.
  - `RateLimitProperties.membershipJoinPerMinute` (5) y `membershipPublicPerMinute` (30); límite por institución `JOINS_PER_TENANT_PER_HOUR = 30` (429 `RATE_LIMITED`, `retryAfterSeconds`).

- [ ] **Step 1: Escribir la prueba**

`T/membership/internal/MembershipJoinTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class MembershipJoinTest extends MembershipTestSupport {

    @Autowired Memberships memberships;

    private MvcTestResult publicGet(String host, String uri) { return mvc.get().uri(uri).header("Host", host).exchange(); }

    private MvcTestResult publicPost(String host, String uri, String json) {
        return mvc.post().uri(uri).header("Host", host).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private MvcTestResult join(String name, String email, String password) {
        return publicPost(t.host(), "/api/public/membership/join",
                "{\"displayName\":\"%s\",\"email\":\"%s\",\"password\":\"%s\",\"locale\":\"es\"}".formatted(name, email, password));
    }

    private MvcTestResult afterReturn(String subscriptionId) {
        return publicPost(t.host(), "/api/public/membership/return", "{\"subscriptionId\":\"" + subscriptionId + "\"}");
    }

    private int login(String login, String password) {
        return publicPost(t.host(), "/api/auth/login", "{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).getResponse().getStatus();
    }

    private String confirmationToken() {
        Pattern p = Pattern.compile("https://" + Pattern.quote(t.host()) + "/unirse/confirmar\\?token=([A-Za-z0-9_-]+)");
        for (var mail : mails.sent()) {
            Matcher m = p.matcher(mail.body());
            if (m.find()) return m.group(1);
        }
        throw new AssertionError("sin correo de confirmación");
    }

    private void paidOffer() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", "Todos los cursos");
    }

    private void freeOffer() {
        community();
        offers.upsert(t.tenantId(), true, 0, "Comunidad abierta", null);
    }

    @Test
    void thePublicOfferListsVisibleCoursesOnlyWhileTheSaleIsOpen() {
        course("JOIN-A", true);
        course("JOIN-B", false);
        MvcTestResult closed = publicGet(t.host(), "/api/public/membership");
        assertThat(TenantApi.<Boolean>json(closed, "$.enabled")).isFalse();
        assertThat(TenantApi.<List<?>>json(closed, "$.courses")).isEmpty();
        paidOffer();
        MvcTestResult open = publicGet(t.host(), "/api/public/membership");
        assertThat(TenantApi.<Boolean>json(open, "$.enabled")).isTrue();
        assertThat(TenantApi.<Integer>json(open, "$.priceCents")).isEqualTo(1500);
        assertThat(TenantApi.<List<String>>json(open, "$.courses[*].fullName")).containsExactly("Curso JOIN-A");
        assertThat(publicGet(PLATFORM_HOST, "/api/public/membership").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void aPaidJoinCreatesAPendingAccountAndAPayPalSubscriptionThatActivatesOnReturn() {
        paidOffer();
        MvcTestResult r = join("Ana Pérez", "ana@x.test", "ClaveSocia123");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.approvalUrl")).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        String id = TenantApi.json(r, "$.subscriptionId");
        MemberSub s = memberSubs.byId(UUID.fromString(id)).orElseThrow();
        assertThat(s.status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(s.priceCents()).isEqualTo(1500);
        assertThat(FakePayPal.get().subscription(s.paypalSubscriptionId()).orElseThrow().customId()).isEqualTo(id);
        assertThat(FakePayPal.get().planPrice(s.paypalPlanId())).contains("15.00");
        assertThat(login("ana@x.test", "ClaveSocia123")).isEqualTo(403);
        assertThat(TenantApi.<String>json(afterReturn(id), "$.status")).isEqualTo("PENDING");
        FakePayPal.get().activate(s.paypalSubscriptionId());
        MvcTestResult back = afterReturn(id);
        assertThat(TenantApi.<String>json(back, "$.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<Boolean>json(back, "$.accountReady")).isTrue();
        String token = api.login("ana@x.test", "ClaveSocia123");
        assertThat(TenantApi.<String>json(api.get(token, "/api/tenant/membership/me"), "$.subscription.status")).isEqualTo("ACTIVE");
    }

    @Test
    void aFreeJoinSendsAConfirmationAndTheLinkActivatesTheAccountOnce() {
        freeOffer();
        MvcTestResult r = join("Luis Gómez", "luis@x.test", "ClaveSocio123");
        assertThat(TenantApi.<Boolean>json(r, "$.confirmationSent")).isTrue();
        assertThat(TenantApi.<Object>json(r, "$.approvalUrl")).isNull();
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions")).isZero();
        assertThat(login("luis@x.test", "ClaveSocio123")).isEqualTo(403);
        String token = confirmationToken();
        MvcTestResult ok = publicPost(t.host(), "/api/public/membership/confirm", "{\"token\":\"" + token + "\"}");
        assertThat(TenantApi.<String>json(ok, "$.status")).isEqualTo("ACTIVE");
        assertThat(login("luis@x.test", "ClaveSocio123")).isEqualTo(200);
        assertThat(publicPost(t.host(), "/api/public/membership/confirm", "{\"token\":\"" + token + "\"}").getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void anExistingEmailIs409ButAPendingJoinWithTheSamePasswordResumes() {
        paidOffer();
        MvcTestResult first = join("Ana", "ana2@x.test", "ClaveSocia123");
        MvcTestResult again = join("Ana", "ana2@x.test", "ClaveSocia123");
        assertThat(TenantApi.<String>json(again, "$.subscriptionId")).isEqualTo(TenantApi.<String>json(first, "$.subscriptionId"));
        assertThat(TenantApi.<String>json(again, "$.approvalUrl")).isEqualTo(TenantApi.<String>json(first, "$.approvalUrl"));
        MvcTestResult otherPassword = join("Ana", "ana2@x.test", "OtraClave1234");
        assertThat(otherPassword.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(otherPassword, "$.code")).isEqualTo("MEMBERSHIP_EXISTS");
        assertThat(TenantApi.<String>json(join("Admin", t.adminEmail(), t.adminPassword()), "$.code")).isEqualTo("MEMBERSHIP_EXISTS");
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(1);
    }

    @Test
    void aCommunityThatLosesItsPlanClosesJoinsButKeepsMembers() {
        MvcTestResult closed = join("Eva", "eva@x.test", "ClaveSocia123");
        assertThat(closed.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(closed, "$.code")).isEqualTo("MEMBERSHIP_CLOSED");
        freeOffer();
        join("Eva", "eva@x.test", "ClaveSocia123");
        publicPost(t.host(), "/api/public/membership/confirm", "{\"token\":\"" + confirmationToken() + "\"}");
        UUID eva = memberSubs.page(t.tenantId(), SubscriptionStatus.ACTIVE, 0, 10).get(0).userId();
        revokePlans(t.tenantId());
        assertThat(TenantApi.<String>json(join("Raúl", "raul@x.test", "ClaveSocio123"), "$.code")).isEqualTo("MEMBERSHIP_CLOSED");
        assertThat(TenantApi.<Boolean>json(publicGet(t.host(), "/api/public/membership"), "$.enabled")).isFalse();
        assertThat(memberships.isActiveMember(t.tenantId(), eva)).isTrue();
    }

    @Test
    void theInstitutionLimitIsCountedInTheDatabase() {
        freeOffer();
        for (int i = 0; i < MembershipJoinService.JOINS_PER_TENANT_PER_HOUR; i++) {
            superuser("INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source) VALUES ('%s', '%s', '%s', 0, 'CANCELLED', 'FREE')"
                    .formatted(UUID.randomUUID(), t.tenantId(), UUID.randomUUID()));
        }
        MvcTestResult r = join("Zoe", "zoe@x.test", "ClaveSocia123");
        assertThat(r.getResponse().getStatus()).isEqualTo(429);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE email = 'zoe@x.test'")).isZero();
    }

    @Test
    void anInvalidPasswordOrNameCreatesNothing() {
        paidOffer();
        assertThat(join("Pía", "pia@x.test", "corta").getResponse().getStatus()).isEqualTo(422);
        assertThat(join("", "pia@x.test", "ClaveSocia123").getResponse().getStatus()).isEqualTo(422);
        assertThat(superuserCount("SELECT count(*) FROM app_user WHERE email = 'pia@x.test'")).isZero();
        assertThat(superuserCount("SELECT count(*) FROM member_subscription WHERE tenant_id = '" + t.tenantId() + "'")).isZero();
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions")).isZero();
    }

    @Test
    void aSignedInUserJoinsReturnsAndCancelsAtThePeriodEnd() {
        paidOffer();
        api.createUser(admin, "alumno1");
        String token = api.login("alumno1", "ClaveUser123");
        MvcTestResult r = api.post(token, "/api/tenant/membership/join", "{}");
        String id = TenantApi.json(r, "$.subscriptionId");
        assertThat(TenantApi.<String>json(api.post(token, "/api/tenant/membership/join", "{}"), "$.approvalUrl")).isEqualTo(TenantApi.<String>json(r, "$.approvalUrl"));
        FakePayPal.get().activate(memberSubs.byId(UUID.fromString(id)).orElseThrow().paypalSubscriptionId());
        assertThat(TenantApi.<String>json(afterReturn(id), "$.status")).isEqualTo("ACTIVE");
        MvcTestResult cancelled = api.post(token, "/api/tenant/membership/me/cancel", "{}");
        assertThat(TenantApi.<Boolean>json(cancelled, "$.subscription.cancelAtPeriodEnd")).isTrue();
        assertThat(api.post(token, "/api/tenant/membership/join", "{}").getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void aSignedInUserJoiningAFreeMembershipIsActiveAtOnce() {
        freeOffer();
        api.createUser(admin, "alumno2");
        String token = api.login("alumno2", "ClaveUser123");
        MvcTestResult r = api.post(token, "/api/tenant/membership/join", "{}");
        assertThat(TenantApi.<Object>json(r, "$.approvalUrl")).isNull();
        MvcTestResult me = api.get(token, "/api/tenant/membership/me");
        assertThat(TenantApi.<String>json(me, "$.subscription.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<String>json(me, "$.subscription.source")).isEqualTo("FREE");
    }

    @Test
    void aReturnForAnotherInstitutionsSubscriptionIs404() {
        paidOffer();
        String id = TenantApi.json(join("Ana", "ana3@x.test", "ClaveSocia123"), "$.subscriptionId");
        TestFixtures.ProvisionedTenant other = provision("otra");
        assertThat(publicPost(other.host(), "/api/public/membership/return", "{\"subscriptionId\":\"" + id + "\"}").getResponse().getStatus()).isEqualTo(404);
    }
}
```

`T/auth/internal/security/RateLimitFilterTest.java`: los dos `new RateLimitProperties(1, 1, 1, 1, 30, 300, 10)` / `(1, 1, 1, 1, 30, 2, 10)` pasan a `(1, 1, 1, 1, 30, 300, 10, 1, 1)` y `(1, 1, 1, 1, 30, 2, 10, 5, 30)`, y se añade:

```java
    @Test
    void publicMembershipEndpointsAreRateLimitedPerIp() throws Exception {
        assertThat(post("/api/public/membership/join", "/api/public/membership/join")).isEqualTo(200);
        assertThat(post("/api/public/membership/join", "/api/public/membership/join")).isEqualTo(429);
        assertThat(post("/api/public/membership/confirm", "/api/public/membership/confirm")).isEqualTo(200);
        assertThat(post("/api/public/membership/confirm", "/api/public/membership/confirm")).isEqualTo(429);
        assertThat(post("/api/public/membership/return", "/api/public/membership/return")).isEqualTo(200);
        assertThat(post("/api/public/membership/return", "/api/public/membership/return")).isEqualTo(429);
        assertThat(post("/api/tenant/membership/join", "/api/tenant/membership/join")).isEqualTo(200);   // usa el cupo del checkout (10)
        assertThat(post("/api/tenant/membership/join", "/api/tenant/membership/join")).isEqualTo(200);
    }
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipJoinTest,RateLimitFilterTest'`
Expected: FAIL de compilación (`MembershipJoinService` y el constructor de 9 argumentos no existen).

- [ ] **Step 3: Servicio de alta**

`B/membership/internal/MembershipJoinService.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.auth.AccountConfirmations;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Alta de miembros (spec B §4.2): pública (crea la cuenta PENDING) o con sesión. Solo con la venta abierta (oferta activada y plan
 * Comunidad vigente); límite de 30 altas por institución y hora contado en BD, además del de IP del filtro. Con precio > 0 el plan de
 * PayPal se obtiene ANTES de crear nada (si PayPal falla no queda cuenta); con precio 0 se envía el enlace de confirmación (24 h).
 */
@Service
public class MembershipJoinService {

    static final int JOINS_PER_TENANT_PER_HOUR = 30;
    static final Duration CONFIRM_TTL = Duration.ofHours(24);
    static final int MAX_PUBLIC_COURSES = 50;

    public record PublicCourse(UUID id, String fullName, String summary) { }
    public record PublicView(boolean enabled, int priceCents, String title, String benefits, List<PublicCourse> courses) { }
    public record JoinResult(UUID subscriptionId, String approvalUrl, boolean confirmationSent) { }

    private final MembershipOfferService offers;
    private final MembershipOfferStore offerStore;
    private final MemberSubscriptionStore subs;
    private final MemberSubscriptionService lifecycle;
    private final UserAccounts accounts;
    private final AccountConfirmations confirmations;
    private final PayPalGateway paypal;
    private final Courses courses;
    private final TenantLookup tenants;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();

    MembershipJoinService(MembershipOfferService offers, MembershipOfferStore offerStore, MemberSubscriptionStore subs, MemberSubscriptionService lifecycle,
                          UserAccounts accounts, AccountConfirmations confirmations, PayPalGateway paypal, Courses courses, TenantLookup tenants,
                          PlatformTransactionManager txManager) {
        this.offers = offers; this.offerStore = offerStore; this.subs = subs; this.lifecycle = lifecycle; this.accounts = accounts;
        this.confirmations = confirmations; this.paypal = paypal; this.courses = courses; this.tenants = tenants;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Lo que ve el visitante: con la venta cerrada solo {@code enabled=false} (sin cursos). Institución del contexto. */
    public PublicView publicView(UUID tenantId, boolean withCourses) {
        MembershipOfferStore.Offer o = offerStore.get(tenantId);
        boolean open = offers.open(tenantId);
        List<PublicCourse> list = open && withCourses
                ? courses.visibleCourses().stream().limit(MAX_PUBLIC_COURSES).map(c -> new PublicCourse(c.id(), c.fullName(), c.summary())).toList()
                : List.of();
        return new PublicView(open, o.priceCents(), o.title(), o.benefits(), list);
    }

    public JoinResult joinNew(UUID tenantId, String displayName, String email, String password, String locale) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        throttle(tenantId);
        String mail = email.trim();
        Optional<UserAccount> existing = TenantContext.runAs(tenantId, () -> accounts.findByLogin(mail));
        if (existing.isPresent()) return resume(tenantId, existing.get(), password);
        boolean free = offer.priceCents() == 0;
        MembershipOfferService.PayPalPlan plan = free ? null : offers.ensurePayPalPlan(tenantId);
        int price = free ? 0 : plan.priceCents();
        NewUser newUser = new NewUser(username(mail), mail, displayName.trim(), password, locale == null ? "es" : locale);
        MemberSub pending;
        try {
            pending = TenantContext.runAs(tenantId, () -> tx.execute(st -> {
                UserAccount u = accounts.createPending(newUser);
                MemberSub s = MemberSub.pending(tenantId, u.id(), price, free ? MemberSource.FREE : MemberSource.PAYPAL);
                subs.insert(s);
                if (free) confirmations.sendConfirmation(u.id(), CONFIRM_TTL);
                return s;
            }));
        } catch (DomainException e) {
            if (e.code() == ErrorCode.CONFLICT) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);   // carrera con otra alta del mismo correo
            throw e;
        }
        if (free) return new JoinResult(pending.id(), null, true);
        PayPalGateway.RemoteSubscription created = lifecycle.attachPayPal(pending, plan.id(), hostname(tenantId));
        return new JoinResult(pending.id(), created.approveUrl(), false);
    }

    /**
     * Correo ya registrado (R8): solo una cuenta PENDING con su alta PENDING abierta y la MISMA contraseña retoma el alta (mismo enlace
     * de PayPal o reenvío del correo); todo lo demás es 409 MEMBERSHIP_EXISTS.
     */
    private JoinResult resume(UUID tenantId, UserAccount u, String password) {
        Optional<MemberSub> open = subs.openOf(tenantId, u.id()).filter(s -> s.status() == SubscriptionStatus.PENDING);
        boolean resumable = u.status() == UserAccount.UserStatusView.PENDING && open.isPresent()
                && TenantContext.runAs(tenantId, () -> accounts.verifyPassword(u.id(), password));
        if (!resumable) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        MemberSub s = open.get();
        if (s.source() == MemberSource.FREE) {
            TenantContext.runAs(tenantId, () -> tx.executeWithoutResult(st -> confirmations.sendConfirmation(u.id(), CONFIRM_TTL)));
            return new JoinResult(s.id(), null, true);
        }
        String approval = pendingApproval(s);
        if (approval == null) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        return new JoinResult(s.id(), approval, false);
    }

    /** Alta de una persona con sesión (sin crear cuenta). Con una PENDING de PayPal sin aprobar devuelve su enlace; con otra abierta, 409. */
    public JoinResult joinSignedIn(UUID tenantId, UUID userId) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        Optional<MemberSub> open = subs.openOf(tenantId, userId);
        if (open.isPresent()) {
            String approval = open.get().status() == SubscriptionStatus.PENDING ? pendingApproval(open.get()) : null;
            if (approval == null) throw new DomainException(ErrorCode.BILLING_STATE);
            return new JoinResult(open.get().id(), approval, false);
        }
        throttle(tenantId);
        if (offer.priceCents() == 0) return new JoinResult(lifecycle.grantFree(tenantId, userId).id(), null, false);
        MembershipOfferService.PayPalPlan plan = offers.ensurePayPalPlan(tenantId);
        MemberSub pending = MemberSub.pending(tenantId, userId, plan.priceCents(), MemberSource.PAYPAL);
        try {
            subs.insert(pending);
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.BILLING_STATE);   // otra pestaña la creó a la vez
        }
        PayPalGateway.RemoteSubscription created = lifecycle.attachPayPal(pending, plan.id(), hostname(tenantId));
        return new JoinResult(pending.id(), created.approveUrl(), false);
    }

    /** Retorno de PayPal: concilia la suscripción de ESTA institución (404 si es de otra) y devuelve su estado. Idempotente. */
    public SubscriptionStatus afterReturn(UUID tenantId, UUID subscriptionId) {
        MemberSub s = subs.byId(subscriptionId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return lifecycle.reconcile(s).status();
    }

    public SubscriptionStatus confirm(UUID tenantId, String token) {
        return lifecycle.confirmFree(tenantId, () -> confirmations.consumeConfirmation(token)).status();
    }

    public Optional<MemberSub> mine(UUID tenantId, UUID userId) { return subs.latestOf(tenantId, userId); }

    /** Enlace de aprobación de una PENDING de PayPal que sigue sin aprobar, o {@code null}. */
    private String pendingApproval(MemberSub s) {
        if (s.source() != MemberSource.PAYPAL || s.paypalSubscriptionId() == null) return null;
        PayPalGateway.RemoteSubscription r = paypal.getSubscription(s.paypalSubscriptionId());
        return PayPalStatus.of(r.status()) == PayPalStatus.APPROVAL_PENDING ? r.approveUrl() : null;
    }

    private void throttle(UUID tenantId) {
        if (subs.createdLastHour(tenantId) >= JOINS_PER_TENANT_PER_HOUR) {
            throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", 3600);
        }
    }

    private String hostname(UUID tenantId) { return tenants.byId(tenantId).orElseThrow().primaryHostname(); }

    /** Usuario derivado del correo ({@code [a-z0-9._-]}, 3–40) más un sufijo aleatorio: nunca choca en la práctica y no revela nada. */
    String username(String email) {
        int at = email.indexOf('@');
        String local = (at > 0 ? email.substring(0, at) : email).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "");
        if (local.length() < 3) local = "socio";
        if (local.length() > 40) local = local.substring(0, 40);
        byte[] b = new byte[3];
        random.nextBytes(b);
        return local + "-" + HexFormat.of().formatHex(b);
    }
}
```

- [ ] **Step 4: HTTP**

`MembershipDtos.java`: añadir los imports `cloud.aulasvirtuales.lms.billing.SubscriptionStatus`, `cloud.aulasvirtuales.lms.membership.MemberSource`, `cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub`, `cloud.aulasvirtuales.lms.membership.internal.MembershipJoinService`, `jakarta.validation.constraints.Email`, `jakarta.validation.constraints.NotBlank`, `jakarta.validation.constraints.Pattern`, `java.time.Instant`, `java.util.UUID`, y los records:

```java
    public record JoinRequest(@NotBlank @Size(max = 120) String displayName, @NotBlank @Email @Size(max = 254) String email,
                              @NotBlank @Size(max = 128) String password, @Pattern(regexp = "es|en") String locale) { }
    public record JoinResponse(UUID subscriptionId, String approvalUrl, boolean confirmationSent) {
        public static JoinResponse of(MembershipJoinService.JoinResult r) { return new JoinResponse(r.subscriptionId(), r.approvalUrl(), r.confirmationSent()); }
    }
    public record ReturnRequest(@NotNull UUID subscriptionId) { }
    public record ConfirmRequest(@NotBlank @Size(max = 200) String token) { }
    /** {@code accountReady}: la persona ya puede iniciar sesión con acceso (ACTIVE o PAST_DUE en gracia). */
    public record ReturnResponse(SubscriptionStatus status, boolean accountReady) {
        public static ReturnResponse of(SubscriptionStatus s) { return new ReturnResponse(s, s == SubscriptionStatus.ACTIVE || s == SubscriptionStatus.PAST_DUE); }
    }
    public record MemberView(UUID id, SubscriptionStatus status, MemberSource source, int priceCents, Instant currentPeriodEnd, boolean cancelAtPeriodEnd) {
        public static MemberView of(MemberSub s) {
            return new MemberView(s.id(), s.status(), s.source(), s.priceCents(), s.currentPeriodEnd(), s.cancelAtPeriodEnd());
        }
    }
    public record MyMembership(MembershipJoinService.PublicView offer, MemberView subscription) { }
```

`B/membership/internal/web/PublicMembershipController.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.membership.internal.MembershipJoinService;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.ConfirmRequest;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.JoinRequest;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.JoinResponse;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.ReturnRequest;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.ReturnResponse;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Alta pública de miembros (spec B §4.2), resuelta por el host de la institución (nunca por el cuerpo). Límites por IP en
 * {@code RateLimitFilter} y por institución en el servicio. En un host de plataforma: 404.
 */
@RestController
@RequestMapping("/api/public/membership")
public class PublicMembershipController {

    private final MembershipJoinService join;

    public PublicMembershipController(MembershipJoinService join) { this.join = join; }

    @GetMapping
    public ResponseEntity<MembershipJoinService.PublicView> offer() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(30, TimeUnit.SECONDS).cachePublic()).body(join.publicView(tenant(), true));
    }

    @PostMapping("/join")
    public JoinResponse join(@Valid @RequestBody JoinRequest body) {
        return JoinResponse.of(join.joinNew(tenant(), body.displayName(), body.email(), body.password(), body.locale()));
    }

    @PostMapping("/return")
    public ReturnResponse afterReturn(@Valid @RequestBody ReturnRequest body) { return ReturnResponse.of(join.afterReturn(tenant(), body.subscriptionId())); }

    @PostMapping("/confirm")
    public ReturnResponse confirm(@Valid @RequestBody ConfirmRequest body) { return ReturnResponse.of(join.confirm(tenant(), body.token())); }

    private static UUID tenant() {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        return TenantContext.require();
    }
}
```

`TenantMembershipController.java` completo (sustituye al de la Tarea 5):

```java
package cloud.aulasvirtuales.lms.membership.internal.web;

import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipJoinService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService;
import cloud.aulasvirtuales.lms.membership.internal.MembershipOfferService.OfferView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.JoinResponse;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MemberView;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.MyMembership;
import cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.OfferUpdate;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Membresía de la institución: oferta e ingresos ({@code membership:manage}) y «Mi membresía» (cualquier usuario con sesión). */
@RestController
@RequestMapping("/api/tenant/membership")
public class TenantMembershipController {

    private final MembershipOfferService offers;
    private final MembershipJoinService join;
    private final MemberSubscriptionService lifecycle;

    public TenantMembershipController(MembershipOfferService offers, MembershipJoinService join, MemberSubscriptionService lifecycle) {
        this.offers = offers;
        this.join = join;
        this.lifecycle = lifecycle;
    }

    @GetMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView offer() { return offers.view(TenantContext.require()); }

    @PutMapping("/offer")
    @PreAuthorize("@perm.has('membership:manage')")
    public OfferView updateOffer(@Valid @RequestBody OfferUpdate body) {
        return offers.update(TenantContext.require(), body.enabled(), body.priceCents(), body.title(), body.benefits());
    }

    @GetMapping("/me")
    public MyMembership me() {
        UUID tenantId = TenantContext.require();
        UUID userId = userId();
        return new MyMembership(join.publicView(tenantId, false), join.mine(tenantId, userId).map(MemberView::of).orElse(null));
    }

    @PostMapping("/join")
    public JoinResponse joinSignedIn() { return JoinResponse.of(join.joinSignedIn(TenantContext.require(), userId())); }

    @PostMapping("/me/cancel")
    public MyMembership cancel() {
        lifecycle.cancelByMember(TenantContext.require(), userId());
        return me();
    }

    private static UUID userId() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
```

- [ ] **Step 5: Límites por IP**

`RateLimitProperties.java`: el record gana dos componentes finales y su Javadoc dos líneas:

```java
 * {@code membershipJoinPerMinute}: POST {@code /api/public/membership/join} por IP y minuto (crea una cuenta y una suscripción de PayPal).
 * {@code membershipPublicPerMinute}: POST {@code /api/public/membership/return} y {@code /confirm} por IP y minuto.
 */
@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(int loginPerMinute, int refreshPerMinute, int registrationsPerMinute, int passwordResetPerMinute,
                                int videoUploadsPerMinute, @DefaultValue("300") int publicSitePerMinute, @DefaultValue("10") int checkoutPerMinute,
                                @DefaultValue("5") int membershipJoinPerMinute, @DefaultValue("30") int membershipPublicPerMinute) { }
```

`RateLimitFilter.java`, en `Map.ofEntries(...)` tras la entrada del checkout:

```java
                // Alta pública de miembros: crea una cuenta y una suscripción de PayPal por llamada (cobros B)
                Map.entry("/api/public/membership/join", props.membershipJoinPerMinute()),
                Map.entry("/api/public/membership/return", props.membershipPublicPerMinute()),
                Map.entry("/api/public/membership/confirm", props.membershipPublicPerMinute()),
                // Alta con sesión: crea una suscripción de PayPal, como el checkout
                Map.entry("/api/tenant/membership/join", props.checkoutPerMinute()),
```

`application.yml`, bajo `app.rate-limit` tras `checkout-per-minute: 10`:

```yaml
    # POST /api/public/membership/join por IP y minuto: cada uno crea una cuenta y una suscripción de PayPal
    membership-join-per-minute: 5
    # POST /api/public/membership/return y /confirm por IP y minuto
    membership-public-per-minute: 30
```

`application-test.yml`, bajo `app.rate-limit`: `membership-join-per-minute: 1000` y `membership-public-per-minute: 1000`.

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipJoinTest,MemberLifecycleTest,MembershipOfferTest,RateLimitFilterTest,MaintenanceFilterTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/membership backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security backend/src/main/resources/application.yml backend/src/test/resources/application-test.yml backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilterTest.java backend/src/test/java/cloud/aulasvirtuales/lms/membership/internal/MembershipJoinTest.java
git commit -m "feat(membership): alta pública con cuenta PENDING, retorno de PayPal, confirmación por correo, alta con sesión, Mi membresía y límites de abuso

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 9: Matrícula por membresía (método `MEMBERSHIP`, sincronización y reparación)

**Files:**
- Create: `B/enrollment/internal/MembershipEnrollmentSync.java`
- Modify: `B/enrollment/internal/EnrollmentService.java` (`syncRoles` visible en el paquete; protecciones), `B/enrollment/internal/EnrollmentJobs.java`, `B/enrollment/internal/repo/EnrolMethodRepository.java`
- Test: `T/membership/internal/MembershipEnrollmentTest.java`

**Interfaces:**
- Consumes: `membership.Memberships.isActiveMember/activeMemberIds`, `membership.MembershipChanged`, `catalog.CourseCreated`, `catalog.CourseVisibilityChanged`, `catalog.Courses.find/require/visibleCourses`, `EnrollmentService.syncRoles(Enrollment, EnrolMethod, long, boolean)`.
- Produces: `MembershipEnrollmentSync` con oyentes `onMembershipChanged`, `onCourseCreated`, `onCourseVisibilityChanged` (todos ejecutan tras el commit, en `REQUIRES_NEW` bajo la institución) y `repair(UUID tenantId): int` (llamado por `EnrollmentJobs.reconcile(true)`, cada ~10 min por institución); `EnrolMethodRepository.findByType(EnrolMethod.Type)`. Reglas: un método `MEMBERSHIP` por curso (rol `student`, nombre «Membresía», orden 20), creado con `INSERT … ON CONFLICT DO NOTHING`; miembro vigente ⇒ matrícula ACTIVE en todo curso visible; deja de serlo ⇒ sus matrículas `MEMBERSHIP` pasan a `SUSPENDED` (nunca se borran); `ENROLMENT_PROTECTED` para editar/borrar esas matrículas o el método, `VALIDATION` para crearlo a mano.
- **Dependencia de módulos:** `enrollment → membership` (R3). `membership` no importa nada de `enrollment`.

- [ ] **Step 1: Escribir la prueba**

`T/membership/internal/MembershipEnrollmentTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.enrollment.internal.EnrollmentJobs;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MembershipEnrollmentTest extends MembershipTestSupport {

    @Autowired EnrollmentJobs jobs;

    @BeforeEach
    void freeOffer() {
        community();
        offers.upsert(t.tenantId(), true, 0, "Comunidad", null);
    }

    private String member(String username) {
        api.createUser(admin, username);
        return api.login(username, "ClaveUser123");
    }

    private UUID idOf(String token) { return UUID.fromString(TenantApi.json(api.get(token, "/api/auth/me"), "$.id")); }

    private List<String> myCourses(String token) { return TenantApi.json(api.get(token, "/api/tenant/me/courses"), "$[*].course.id"); }

    private long membershipEnrollments(UUID userId, String status) {
        return superuserCount("""
                SELECT count(*) FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
                 WHERE m.type = 'MEMBERSHIP' AND e.user_id = '%s' AND e.status = '%s'""".formatted(userId, status));
    }

    @Test
    void anActiveMemberIsEnrolledAsStudentInEveryVisibleCourseIncludingNewAndNewlyVisibleOnes() {
        String a = course("MEM-A", true);
        String hidden = course("MEM-B", false);
        String token = member("socio1");
        assertThat(api.post(token, "/api/tenant/membership/join", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(myCourses(token)).containsExactly(a);
        String later = course("MEM-C", true);
        assertThat(myCourses(token)).containsExactlyInAnyOrder(a, later);
        api.patch(admin, "/api/tenant/courses/" + hidden, "{\"visible\":true}");
        assertThat(myCourses(token)).containsExactlyInAnyOrder(a, later, hidden);
        String participants = TenantApi.body(api.get(admin, "/api/tenant/courses/" + a + "/participants"));
        assertThat(participants).contains("\"methodType\":\"MEMBERSHIP\"").contains("\"roleCode\":\"student\"");
    }

    @Test
    void endingTheMembershipSuspendsTheEnrollmentsKeepingThemAndRejoiningRestoresThem() {
        String a = course("MEM-D", true);
        String token = member("socio2");
        api.post(token, "/api/tenant/membership/join", "{}");
        UUID userId = idOf(token);
        lifecycle.cancelByMember(t.tenantId(), userId);   // gratuita: vence al instante
        assertThat(myCourses(token)).isEmpty();
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
        assertThat(api.post(token, "/api/tenant/membership/join", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(myCourses(token)).containsExactly(a);
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);   // la misma matrícula, reactivada
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isZero();
    }

    @Test
    void membershipEnrollmentsAndTheMethodAreProtectedFromManualChanges() {
        String a = course("MEM-E", true);
        String token = member("socio3");
        api.post(token, "/api/tenant/membership/join", "{}");
        List<String> ids = TenantApi.json(api.get(admin, "/api/tenant/courses/" + a + "/participants"), "$.content[?(@.methodType == 'MEMBERSHIP')].enrollmentId");
        String enrollment = ids.get(0);
        assertThat(api.patch(admin, "/api/tenant/courses/" + a + "/enrollments/" + enrollment, "{\"suspended\":true}").getResponse().getStatus()).isEqualTo(409);
        assertThat(api.delete(admin, "/api/tenant/courses/" + a + "/enrollments/" + enrollment).getResponse().getStatus()).isEqualTo(409);
        List<String> methods = TenantApi.json(api.get(admin, "/api/tenant/courses/" + a + "/enrol-methods"), "$[?(@.type == 'MEMBERSHIP')].id");
        assertThat(api.delete(admin, "/api/tenant/courses/" + a + "/enrol-methods/" + methods.get(0)).getResponse().getStatus()).isEqualTo(409);
        assertThat(api.patch(admin, "/api/tenant/courses/" + a + "/enrol-methods/" + methods.get(0), "{\"enabled\":false}").getResponse().getStatus()).isEqualTo(409);
        assertThat(api.post(admin, "/api/tenant/courses/" + a + "/enrol-methods", "{\"type\":\"MEMBERSHIP\"}").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void theRepairEnrolsMembersWhoseEventWasLostAndSuspendsFormerMembers() {
        String a = course("MEM-F", true);
        String token = member("socio4");
        UUID userId = idOf(token);
        UUID row = memberRow(userId, SubscriptionStatus.ACTIVE, MemberSource.FREE, 0);   // sin evento
        assertThat(myCourses(token)).isEmpty();
        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(true));
        assertThat(myCourses(token)).containsExactly(a);
        superuser("UPDATE member_subscription SET status = 'EXPIRED' WHERE id = '" + row + "'");   // tampoco hay evento
        TenantContext.runAs(t.tenantId(), () -> jobs.reconcile(true));
        assertThat(myCourses(token)).isEmpty();
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
    }

    @Test
    void aManualEnrollmentOfTheSameUserIsUntouched() {
        String a = course("MEM-G", true);
        String token = member("socio5");
        UUID userId = idOf(token);
        assertThat(api.post(admin, "/api/tenant/courses/" + a + "/enrollments", "{\"userIds\":[\"" + userId + "\"]}").getResponse().getStatus()).isEqualTo(201);
        api.post(token, "/api/tenant/membership/join", "{}");
        lifecycle.cancelByMember(t.tenantId(), userId);
        assertThat(myCourses(token)).containsExactly(a);   // la matrícula manual sigue dando acceso
    }
}
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MembershipEnrollmentTest`
Expected: FAIL (las altas no matriculan: `myCourses` vacío; las protecciones responden 200/204).

- [ ] **Step 3: Repositorio y protecciones**

`EnrolMethodRepository.java`: `List<EnrolMethod> findByType(EnrolMethod.Type type);`

`EnrollmentService.java`:
- `private void syncRoles(Enrollment e, EnrolMethod m, long courseNodeId, boolean roleChanged)` → `void syncRoles(...)` (visible en el paquete; cuerpo igual).
- `createMethod`: tras `if (spec.type() == null) throw new DomainException(ErrorCode.VALIDATION);` añadir `if (spec.type() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.VALIDATION);   // lo crea solo la sincronización de membresías`.
- `updateMethod` y `deleteMethod`: tras obtener `m` (`methods.findByIdAndCourseId(...)`), `if (m.getType() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.ENROLMENT_PROTECTED);`.
- `updateEnrollment`: tras `EnrolMethod m = methods.findById(e.getMethodId()).orElseThrow();`, `if (m.getType() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.ENROLMENT_PROTECTED);`.
- `unenrol`: la condición pasa a `if (m.getType() == EnrolMethod.Type.COHORT || m.getType() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.ENROLMENT_PROTECTED);`.

- [ ] **Step 4: Sincronización**

`B/enrollment/internal/MembershipEnrollmentSync.java`:

```java
package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.catalog.CourseCreated;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.CourseVisibilityChanged;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.EnrolMethod;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Enrollment;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.EnrolMethodRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.EnrollmentRepository;
import cloud.aulasvirtuales.lms.membership.MembershipChanged;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Matrícula por membresía (spec B §4.4, patrón de cohorte): un método MEMBERSHIP por curso; todo miembro vigente queda matriculado
 * como estudiante en cada curso visible y, al dejar de serlo, sus matrículas MEMBERSHIP se SUSPENDEN (el progreso se conserva). No toca
 * matrículas MANUAL/SELF/COHORT. Corre siempre tras el commit que lo provoca, en una transacción NUEVA bajo la institución (sin la tabla
 * {@code event_publication} no se usan oyentes transaccionales); un fallo se registra y lo repara {@link #repair} en el repaso periódico.
 */
@Component
public class MembershipEnrollmentSync {

    private static final Logger log = LoggerFactory.getLogger(MembershipEnrollmentSync.class);
    static final String METHOD_NAME = "Membresía";

    private final EnrolMethodRepository methods;
    private final EnrollmentRepository enrollments;
    private final EnrollmentService enrollment;
    private final Courses courses;
    private final Memberships memberships;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate newTx;

    MembershipEnrollmentSync(EnrolMethodRepository methods, EnrollmentRepository enrollments, EnrollmentService enrollment, Courses courses,
                             Memberships memberships, JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.methods = methods;
        this.enrollments = enrollments;
        this.enrollment = enrollment;
        this.courses = courses;
        this.memberships = memberships;
        this.jdbc = jdbc;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Lo publica membresías ya tras su commit y sin institución en el contexto: se fija la del evento. */
    @EventListener
    public void onMembershipChanged(MembershipChanged e) {
        run(e.tenantId(), () -> syncMember(e.tenantId(), e.userId()));
    }

    @EventListener
    public void onCourseCreated(CourseCreated e) { afterCommit(e.courseId()); }

    @EventListener
    public void onCourseVisibilityChanged(CourseVisibilityChanged e) {
        if (e.visible()) afterCommit(e.courseId());   // un curso que se oculta conserva sus matrículas (R7)
    }

    /** Red de seguridad (eventos perdidos, cambios de visibilidad de categorías): lo llama {@link EnrollmentJobs} dentro de su transacción. */
    public int repair(UUID tenantId) {
        Set<UUID> active = new HashSet<>(memberships.activeMemberIds(tenantId));
        int changed = 0;
        if (!active.isEmpty()) {
            List<UUID> sorted = active.stream().sorted().toList();
            for (CourseView c : courses.visibleCourses()) {
                EnrolMethod m = method(c);
                for (UUID userId : sorted) if (ensureEnrolled(m, c, userId)) changed++;
            }
        }
        for (EnrolMethod m : methods.findByType(EnrolMethod.Type.MEMBERSHIP)) {
            for (Enrollment en : enrollments.findByMethodId(m.getId())) {
                if (!active.contains(en.getUserId()) && suspend(m, en)) changed++;
            }
        }
        if (changed > 0) log.info("Matrículas por membresía reparadas: {}", changed);
        return changed;
    }

    void syncMember(UUID tenantId, UUID userId) {
        if (memberships.isActiveMember(tenantId, userId)) {
            for (CourseView c : courses.visibleCourses()) ensureEnrolled(method(c), c, userId);
        } else {
            for (EnrolMethod m : methods.findByType(EnrolMethod.Type.MEMBERSHIP)) {
                enrollments.findByMethodIdAndUserId(m.getId(), userId).ifPresent(en -> suspend(m, en));
            }
        }
    }

    void syncCourse(UUID tenantId, UUID courseId) {
        Optional<CourseView> course = courses.visibleCourses().stream().filter(c -> c.id().equals(courseId)).findFirst();
        if (course.isEmpty()) return;
        List<UUID> members = memberships.activeMemberIds(tenantId).stream().sorted().toList();
        if (members.isEmpty()) return;
        EnrolMethod m = method(course.get());
        for (UUID userId : members) ensureEnrolled(m, course.get(), userId);
    }

    /** El método MEMBERSHIP del curso; lo crea sin carreras (índice único parcial + ON CONFLICT DO NOTHING) y lo relee. */
    private EnrolMethod method(CourseView c) {
        List<EnrolMethod> found = methods.findByCourseIdAndType(c.id(), EnrolMethod.Type.MEMBERSHIP);
        if (!found.isEmpty()) return found.get(0);
        jdbc.update("""
                INSERT INTO enrol_method (id, tenant_id, course_id, type, name, status, role_code, sort_order)
                VALUES (?, current_setting('app.tenant_id')::uuid, ?, 'MEMBERSHIP', ?, 'ENABLED', ?, 20)
                ON CONFLICT (course_id) WHERE type = 'MEMBERSHIP' DO NOTHING""",
                UUID.randomUUID(), c.id(), METHOD_NAME, EnrollmentService.DEFAULT_ROLE);
        return methods.findByCourseIdAndType(c.id(), EnrolMethod.Type.MEMBERSHIP).get(0);
    }

    /** Matricula o reactiva; {@code true} si cambió algo. */
    private boolean ensureEnrolled(EnrolMethod m, CourseView c, UUID userId) {
        Optional<Enrollment> existing = enrollments.findByMethodIdAndUserId(m.getId(), userId);
        if (existing.isPresent()) {
            Enrollment en = existing.get();
            if (en.getStatus() == Enrollment.Status.ACTIVE) return false;
            en.setStatus(Enrollment.Status.ACTIVE);
            enrollments.saveAndFlush(en);
            enrollment.syncRoles(en, m, c.nodeId(), false);
            return true;
        }
        Enrollment en = new Enrollment(m.getId(), c.id(), userId, m.getRoleCode(), null);
        enrollments.saveAndFlush(en);
        enrollment.syncRoles(en, m, c.nodeId(), false);
        return true;
    }

    private boolean suspend(EnrolMethod m, Enrollment en) {
        if (en.getStatus() == Enrollment.Status.SUSPENDED) return false;
        en.setStatus(Enrollment.Status.SUSPENDED);
        enrollments.saveAndFlush(en);
        enrollment.syncRoles(en, m, courses.require(en.getCourseId()).nodeId(), false);
        return true;
    }

    /** El curso se guardó en la transacción del llamador: la sincronización corre tras su commit (la fila ya es visible) en una nueva. */
    private void afterCommit(UUID courseId) {
        Optional<UUID> tenant = TenantContext.current().filter(id -> !TenantContext.PLATFORM.equals(id));
        if (tenant.isEmpty()) return;
        Runnable task = () -> run(tenant.get(), () -> syncCourse(tenant.get(), courseId));
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            task.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { task.run(); }
        });
    }

    /** REQUIRES_NEW bajo la institución: en afterCommit los recursos de la transacción terminada siguen ligados. Nunca propaga. */
    private void run(UUID tenantId, Runnable work) {
        try {
            TenantContext.runAs(tenantId, () -> newTx.executeWithoutResult(st -> work.run()));
        } catch (RuntimeException e) {
            log.warn("Matrícula por membresía no sincronizada en la institución {} ({})", tenantId, e.getClass().getSimpleName());
        }
    }
}
```

`EnrollmentJobs.java`: inyectar `MembershipEnrollmentSync membershipSync` en el constructor (asignado a un campo) y en `reconcile`:

```java
        if (syncCohorts) {
            enrollment.syncAllCohortMethods();
            membershipSync.repair(cloud.aulasvirtuales.lms.shared.tenant.TenantContext.require());
        }
```

> `EnrollmentService.DEFAULT_ROLE` ya es `static final String` del paquete (`"student"`). `Enrollment(..., createdBy = null)`: es una matrícula del sistema, como las de cohorte creadas sin actor.

- [ ] **Step 5: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipEnrollmentTest,EnrollmentFlowTest,ModularityTest'`
Expected: PASS (y `ModularityTest` confirma que no hay ciclo `enrollment ↔ membership`).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/enrollment backend/src/test/java/cloud/aulasvirtuales/lms/membership/internal/MembershipEnrollmentTest.java
git commit -m "feat(enrollment): matrícula por membresía en todos los cursos visibles, suspensión al vencer y reparación periódica

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 10: Panel de ingresos para el administrador (saldo, meses, miembros y pagos)

**Files:**
- Modify: `B/membership/internal/web/MembershipDtos.java`, `B/membership/internal/web/TenantMembershipController.java`
- Test: `T/membership/internal/MembershipIncomeTest.java`

**Interfaces:**
- Consumes: `LedgerService.balance/lastMonths`, `Memberships.activeMemberIds`, `MemberSubscriptionStore.page/count/mrrCents/byId`, `MembershipPayments.page/count`, `UserAccounts.findAllById`, `BillingTerms.holdDays()`.
- Produces (todas `membership:manage`):
  - `GET /api/tenant/membership/income` → `IncomeView(long availableCents, long pendingCents, List<MonthView> months, int activeMembers, long mrrCents, int holdDays)` con `MonthView(String month, long grossCents, long refundsCents)` (12 meses, el actual el último).
  - `GET /api/tenant/membership/members?status&page&size` → `PageResponse<MemberRow>` con `MemberRow(UUID subscriptionId, UUID userId, String displayName, String email, SubscriptionStatus status, MemberSource source, int priceCents, Instant currentPeriodEnd, boolean cancelAtPeriodEnd, Instant createdAt)`.
  - `GET /api/tenant/membership/payments?page&size` → `PageResponse<PaymentRow>` con `PaymentRow(UUID id, String memberName, int amountCents, String status, Instant paidAt, Instant refundedAt)`.

- [ ] **Step 1: Escribir la prueba**

`T/membership/internal/MembershipIncomeTest.java`:

```java
package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class MembershipIncomeTest extends MembershipTestSupport {

    @Test
    void theAdminSeesBalanceMonthsMembersAndPayments() {
        community();
        offers.upsert(t.tenantId(), true, 1500, "Comunidad", null);
        MemberSub s = activeMember("socio1");
        String saleId = "SALE-I-" + UUID.randomUUID();
        webhook("PAYMENT.SALE.COMPLETED", "{\"id\":\"%s\",\"billing_agreement_id\":\"%s\",\"amount\":{\"total\":\"15.00\"},\"create_time\":\"%s\"}"
                .formatted(saleId, s.paypalSubscriptionId(), Instant.now()));
        webhook("PAYMENT.SALE.REFUNDED", "{\"id\":\"REF-" + UUID.randomUUID() + "\",\"sale_id\":\"" + saleId + "\",\"amount\":{\"total\":\"5.00\"}}");

        MvcTestResult income = api.get(admin, "/api/tenant/membership/income");
        assertThat(income.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(income, "$.availableCents")).isEqualTo(-500);
        assertThat(TenantApi.<Integer>json(income, "$.pendingCents")).isEqualTo(1500);
        assertThat(TenantApi.<Integer>json(income, "$.activeMembers")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(income, "$.mrrCents")).isEqualTo(1500);
        assertThat(TenantApi.<Integer>json(income, "$.holdDays")).isEqualTo(7);
        assertThat(TenantApi.<List<?>>json(income, "$.months")).hasSize(12);
        assertThat(TenantApi.<String>json(income, "$.months[11].month")).isEqualTo(YearMonth.now(ZoneOffset.UTC).toString());
        assertThat(TenantApi.<Integer>json(income, "$.months[11].grossCents")).isEqualTo(1500);
        assertThat(TenantApi.<Integer>json(income, "$.months[11].refundsCents")).isEqualTo(500);

        MvcTestResult members = api.get(admin, "/api/tenant/membership/members?page=0&size=20");
        assertThat(TenantApi.<Integer>json(members, "$.totalElements")).isEqualTo(1);
        assertThat(TenantApi.<String>json(members, "$.content[0].displayName")).isEqualTo("Socio socio1");
        assertThat(TenantApi.<String>json(members, "$.content[0].status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/membership/members?status=EXPIRED"), "$.totalElements")).isZero();

        MvcTestResult payments = api.get(admin, "/api/tenant/membership/payments");
        assertThat(TenantApi.<Integer>json(payments, "$.totalElements")).isEqualTo(1);
        assertThat(TenantApi.<Integer>json(payments, "$.content[0].amountCents")).isEqualTo(1500);
        assertThat(TenantApi.<String>json(payments, "$.content[0].status")).isEqualTo("REFUNDED");
        assertThat(TenantApi.<String>json(payments, "$.content[0].memberName")).isEqualTo("Socio socio1");
    }

    @Test
    void anInstitutionWithoutSalesSeesZerosAndOthersCannotLook() {
        MvcTestResult income = api.get(admin, "/api/tenant/membership/income");
        assertThat(TenantApi.<Integer>json(income, "$.availableCents")).isZero();
        assertThat(TenantApi.<Integer>json(income, "$.activeMembers")).isZero();
        api.createUser(admin, "alumno1");
        String student = api.login("alumno1", "ClaveUser123");
        assertThat(api.get(student, "/api/tenant/membership/income").getResponse().getStatus()).isEqualTo(403);
        assertThat(api.get(student, "/api/tenant/membership/members").getResponse().getStatus()).isEqualTo(403);
        assertThat(api.get(student, "/api/tenant/membership/payments").getResponse().getStatus()).isEqualTo(403);
    }
}
```

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=MembershipIncomeTest`
Expected: FAIL (404: las rutas no existen).

- [ ] **Step 3: DTOs y endpoints**

`MembershipDtos.java`, nuevos records (imports `java.util.List`, `cloud.aulasvirtuales.lms.billing.SubscriptionStatus` ya presente, `cloud.aulasvirtuales.lms.membership.MemberSource` ya presente):

```java
    public record MonthView(String month, long grossCents, long refundsCents) { }
    public record IncomeView(long availableCents, long pendingCents, List<MonthView> months, int activeMembers, long mrrCents, int holdDays) { }
    public record MemberRow(UUID subscriptionId, UUID userId, String displayName, String email, SubscriptionStatus status, MemberSource source,
                            int priceCents, Instant currentPeriodEnd, boolean cancelAtPeriodEnd, Instant createdAt) { }
    public record PaymentRow(UUID id, String memberName, int amountCents, String status, Instant paidAt, Instant refundedAt) { }
```

`TenantMembershipController.java`: el constructor gana `LedgerService ledger, MemberSubscriptionStore subs, MembershipPayments payments, UserAccounts accounts, BillingTerms terms, Memberships memberships` (campos homónimos; imports `cloud.aulasvirtuales.lms.billing.BillingTerms`, `cloud.aulasvirtuales.lms.billing.MembershipPayments`, `cloud.aulasvirtuales.lms.billing.SubscriptionStatus`, `cloud.aulasvirtuales.lms.identity.UserAccount`, `cloud.aulasvirtuales.lms.identity.UserAccounts`, `cloud.aulasvirtuales.lms.membership.LedgerBalance`, `cloud.aulasvirtuales.lms.membership.Memberships`, `cloud.aulasvirtuales.lms.membership.internal.LedgerService`, `cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore`, `cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub`, `cloud.aulasvirtuales.lms.membership.internal.web.MembershipDtos.*` usados, `cloud.aulasvirtuales.lms.shared.web.PageResponse`, `java.util.HashMap`, `java.util.List`, `java.util.Map`, `java.util.function.Function`, `java.util.stream.Collectors`, `org.springframework.web.bind.annotation.RequestParam`) y los endpoints:

```java
    @GetMapping("/income")
    @PreAuthorize("@perm.has('membership:manage')")
    public IncomeView income() {
        UUID tenantId = TenantContext.require();
        LedgerBalance b = ledger.balance(tenantId);
        List<MonthView> months = ledger.lastMonths(tenantId, 12).stream().map(m -> new MonthView(m.month(), m.grossCents(), m.refundsCents())).toList();
        return new IncomeView(b.availableCents(), b.pendingCents(), months, memberships.activeMemberIds(tenantId).size(), subs.mrrCents(tenantId), terms.holdDays());
    }

    @GetMapping("/members")
    @PreAuthorize("@perm.has('membership:manage')")
    public PageResponse<MemberRow> members(@RequestParam(required = false) SubscriptionStatus status, @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        UUID tenantId = TenantContext.require();
        int s = Math.max(1, Math.min(size, 100));
        int p = Math.max(0, page);
        List<MemberSub> rows = subs.page(tenantId, status, p, s);
        Map<UUID, UserAccount> users = accounts.findAllById(rows.stream().map(MemberSub::userId).distinct().toList()).stream()
                .collect(Collectors.toMap(UserAccount::id, Function.identity()));
        List<MemberRow> content = rows.stream().map(r -> {
            UserAccount u = users.get(r.userId());
            return new MemberRow(r.id(), r.userId(), u == null ? null : u.displayName(), u == null ? null : u.email(), r.status(), r.source(), r.priceCents(),
                    r.currentPeriodEnd(), r.cancelAtPeriodEnd(), r.createdAt());
        }).toList();
        return new PageResponse<>(content, subs.count(tenantId, status), p, s);
    }

    @GetMapping("/payments")
    @PreAuthorize("@perm.has('membership:manage')")
    public PageResponse<PaymentRow> payments(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        UUID tenantId = TenantContext.require();
        int s = Math.max(1, Math.min(size, 100));
        int p = Math.max(0, page);
        List<MembershipPayments.MembershipPayment> rows = payments.page(tenantId, p, s);
        Map<UUID, UUID> userBySub = new HashMap<>();
        for (MembershipPayments.MembershipPayment r : rows) {
            if (r.memberSubscriptionId() != null) userBySub.computeIfAbsent(r.memberSubscriptionId(), id -> subs.byId(id).map(MemberSub::userId).orElse(null));
        }
        Map<UUID, String> names = accounts.findAllById(userBySub.values().stream().filter(java.util.Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(UserAccount::id, UserAccount::displayName));
        List<PaymentRow> content = rows.stream().map(r -> {
            UUID userId = r.memberSubscriptionId() == null ? null : userBySub.get(r.memberSubscriptionId());
            return new PaymentRow(r.id(), userId == null ? null : names.get(userId), r.amountCents(), r.status(), r.paidAt(), r.refundedAt());
        }).toList();
        return new PageResponse<>(content, payments.count(tenantId), p, s);
    }
```

> El `HashMap.computeIfAbsent` con valor nulo no guarda la entrada: `userBySub.get(...)` devuelve `null` y la fila sale sin nombre (miembro borrado), que es lo correcto.

- [ ] **Step 4: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='MembershipIncomeTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/membership/internal/web backend/src/test/java/cloud/aulasvirtuales/lms/membership/internal/MembershipIncomeTest.java
git commit -m "feat(membership): panel de ingresos con saldo disponible y retenido, meses, miembros y pagos

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 11: Frontend: contrato y cliente de membresías; método `MEMBERSHIP` en la matrícula

**Files:**
- Create: `F/lib/membership/types.ts`, `F/lib/membership/api.ts`, `F/lib/membership/keys.ts`, `F/lib/membership/hooks.ts`, `F/lib/membership/money.ts`, `F/lib/membership/server.ts`
- Modify: `F/lib/api/types.ts:64` (`MethodType`), `F/app/tenant/(app)/courses/[id]/participants-panel.tsx:102`, `F/app/tenant/(app)/courses/[id]/edit-enrollment-dialog.tsx:17`, `F/app/tenant/(app)/courses/[id]/methods-panel.tsx:72-74`, `frontend/messages/{es,en}.json` (`enrol.methodMEMBERSHIP`)
- Test: `F/lib/membership/money.test.ts`, `F/lib/membership/api.test.ts`, `F/lib/membership/hooks.test.tsx`

**Interfaces:**
- Produces (`types.ts`, espejo de `MembershipDtos`/`MembershipJoinService`/`MembershipOfferService`):

```ts
export type MemberStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';
export type MemberSource = 'PAYPAL' | 'FREE' | 'MANUAL';
export interface PublicCourse { id: string; fullName: string; summary: string | null }
export interface PublicMembership { enabled: boolean; priceCents: number; title: string | null; benefits: string | null; courses: PublicCourse[] }
export interface JoinBody { displayName: string; email: string; password: string; locale: string }
export interface JoinResponse { subscriptionId: string; approvalUrl: string | null; confirmationSent: boolean }
export interface ReturnResponse { status: MemberStatus; accountReady: boolean }
export interface MemberView { id: string; status: MemberStatus; source: MemberSource; priceCents: number; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean }
export interface MyMembership { offer: PublicMembership; subscription: MemberView | null }
export interface OfferView { enabled: boolean; priceCents: number; title: string | null; benefits: string | null; sellingEnabled: boolean; paypalConfigured: boolean }
export interface OfferUpdate { enabled: boolean; priceCents: number; title: string | null; benefits: string | null }
export interface MonthIncome { month: string; grossCents: number; refundsCents: number }
export interface IncomeView { availableCents: number; pendingCents: number; months: MonthIncome[]; activeMembers: number; mrrCents: number; holdDays: number }
export interface MemberRow { subscriptionId: string; userId: string; displayName: string | null; email: string | null; status: MemberStatus; source: MemberSource; priceCents: number; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean; createdAt: string }
export interface MembershipPaymentRow { id: string; memberName: string | null; amountCents: number; status: 'COMPLETED' | 'REFUNDED'; paidAt: string; refundedAt: string | null }
```

- `api.ts`: `membershipApi.{join, afterReturn, confirm, me, joinSignedIn, cancel, offer, updateOffer, income, members, payments}`; las tres llamadas públicas usan `apiFetch(..., { retry: false, redirectOn401: false })` (un 401 `TOKEN_INVALID` de `confirm` no debe disparar el refresco ni llevar a `/login`).
- `keys.ts`: `membershipKey = ['membership']`, `myMembershipKey`, `offerKey`, `incomeKey`, `membersKey(params)`, `membershipPaymentsKey(params)`.
- `hooks.ts`: `useMyMembership(initial?)`, `useJoinSignedIn()`, `useCancelMembership()`, `useOffer(initial?)`, `useUpdateOffer()`, `useIncome(initial?)`, `useMembers(params)`, `useMembershipPayments(params)`.
- `money.ts`: `parseUsdToCents(input: string): number | null` (acepta `15`, `15.5`, `15,50`; 0–1000 USD; `null` si no es válido) y `centsToInput(cents: number): string` (`1500` → `"15.00"`).
- `server.ts`: `getPublicMembership(host: string): Promise<PublicMembership | null>` (caché 30 s, etiqueta `membership:<host>`; `null` si el backend falla).

- [ ] **Step 1: Pruebas**

`F/lib/membership/money.test.ts`:

```ts
import { centsToInput, parseUsdToCents } from './money';

describe('membership money', () => {
  it('parses dollars with dot or comma into cents', () => {
    expect(parseUsdToCents('15')).toBe(1500);
    expect(parseUsdToCents('15.5')).toBe(1550);
    expect(parseUsdToCents('15,05')).toBe(1505);
    expect(parseUsdToCents(' 0 ')).toBe(0);
    expect(parseUsdToCents('1000')).toBe(100000);
  });
  it('rejects anything else', () => {
    for (const bad of ['', 'abc', '-1', '1000.01', '15.555', '1e3']) expect(parseUsdToCents(bad), bad).toBeNull();
  });
  it('formats cents for the input', () => {
    expect(centsToInput(1500)).toBe('15.00');
    expect(centsToInput(5)).toBe('0.05');
  });
});
```

`F/lib/membership/api.test.ts`:

```ts
import { membershipApi } from './api';

describe('membershipApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('posts the public join through the BFF', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/a', confirmationSent: false }));
    const r = await membershipApi.join({ displayName: 'Ana', email: 'ana@x.test', password: 'ClaveSocia123', locale: 'es' });
    expect(r.approvalUrl).toBe('https://paypal.test/a');
    expect(spy.mock.calls[0]![0]).toBe('/bff/public/membership/join');
  });

  it('a rejected confirmation token is an error, not a trip to /login', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 401, code: 'TOKEN_INVALID', detail: 'x' }),
      { status: 401, headers: { 'content-type': 'application/problem+json' } }));
    await expect(membershipApi.confirm('bad')).rejects.toMatchObject({ code: 'TOKEN_INVALID' });
    expect(spy).toHaveBeenCalledTimes(1);   // sin refresco
  });

  it('builds the members query', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ content: [], totalElements: 0, page: 1, size: 20 }));
    await membershipApi.members({ page: 1, size: 20, status: 'ACTIVE' });
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/members?page=1&size=20&status=ACTIVE');
  });
});
```

`F/lib/membership/hooks.test.tsx`:

```tsx
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { myMembershipKey } from './keys';
import { useCancelMembership, useMyMembership } from './hooks';
import type { MyMembership } from './types';

const mine: MyMembership = {
  offer: { enabled: true, priceCents: 1500, title: 'Comunidad', benefits: null, courses: [] },
  subscription: { id: 's1', status: 'ACTIVE', source: 'PAYPAL', priceCents: 1500, currentPeriodEnd: '2026-11-14T00:00:00Z', cancelAtPeriodEnd: false },
};

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}

describe('membership hooks', () => {
  afterEach(() => vi.restoreAllMocks());

  it('loads my membership', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(mine));
    const { wrapper } = setup();
    const { result } = renderHook(() => useMyMembership(), { wrapper });
    await waitFor(() => expect(result.current.data?.subscription?.status).toBe('ACTIVE'));
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/me');
  });

  it('cancel posts and refreshes my membership', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(mine));
    const { qc, wrapper } = setup();
    const invalidate = vi.spyOn(qc, 'invalidateQueries');
    const { result } = renderHook(() => useCancelMembership(), { wrapper });
    await result.current.mutateAsync();
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/me/cancel');
    expect(invalidate.mock.calls.map((c) => c[0]?.queryKey)).toContainEqual([...myMembershipKey]);
  });
});
```

- [ ] **Step 2: Ver que fallan**

Run: `cd frontend && pnpm test -- src/lib/membership`
Expected: FAIL (módulos inexistentes).

- [ ] **Step 3: Implementar**

`F/lib/membership/types.ts`: el bloque de tipos de **Interfaces** con este encabezado:

```ts
/** Espejo de los DTO de membresías del backend (`membership`): `MembershipDtos`, `MembershipJoinService.PublicView` y `MembershipOfferService.OfferView`. Instantes ISO-8601. */
```

`F/lib/membership/money.ts`:

```ts
const USD = /^(\d{1,4})(?:[.,](\d{1,2}))?$/;
/** Tope de la membresía: 100000 centavos (spec B §3). */
export const MAX_PRICE_CENTS = 100_000;

/** «15», «15.5» o «15,50» → centavos; `null` si no es un importe válido entre 0 y 1000 USD. Sin coma flotante. */
export function parseUsdToCents(input: string): number | null {
  const m = USD.exec(input.trim());
  if (!m) return null;
  const cents = Number(m[1]) * 100 + Number((m[2] ?? '0').padEnd(2, '0'));
  return cents <= MAX_PRICE_CENTS ? cents : null;
}

/** Centavos → texto del campo de precio («15.00»). */
export function centsToInput(cents: number): string {
  return `${Math.trunc(cents / 100)}.${String(cents % 100).padStart(2, '0')}`;
}
```

`F/lib/membership/api.ts`:

```ts
import { api, apiFetch } from '@/lib/api/client';
import type { PageResponse } from '@/lib/api/types';
import type { IncomeView, JoinBody, JoinResponse, MemberRow, MemberStatus, MembershipPaymentRow, MyMembership, OfferUpdate, OfferView, ReturnResponse } from './types';

/** Las llamadas públicas no tienen sesión: un 401 (enlace no válido) es un error de la pantalla, no una sesión caducada. */
const anonymous = { retry: false, redirectOn401: false } as const;

export interface PageParams { page: number; size: number }
export interface MembersParams extends PageParams { status?: MemberStatus | null }

export const membershipApi = {
  join: (body: JoinBody) => apiFetch<JoinResponse>('public/membership/join', { method: 'POST', body, ...anonymous }),
  afterReturn: (subscriptionId: string) => apiFetch<ReturnResponse>('public/membership/return', { method: 'POST', body: { subscriptionId }, ...anonymous }),
  confirm: (token: string) => apiFetch<ReturnResponse>('public/membership/confirm', { method: 'POST', body: { token }, ...anonymous }),
  me: () => api.get<MyMembership>('tenant/membership/me'),
  joinSignedIn: () => api.post<JoinResponse>('tenant/membership/join', {}),
  cancel: () => api.post<MyMembership>('tenant/membership/me/cancel', {}),
  offer: () => api.get<OfferView>('tenant/membership/offer'),
  updateOffer: (body: OfferUpdate) => api.put<OfferView>('tenant/membership/offer', body),
  income: () => api.get<IncomeView>('tenant/membership/income'),
  members: ({ page, size, status }: MembersParams) =>
    api.get<PageResponse<MemberRow>>(`tenant/membership/members?page=${page}&size=${size}${status ? `&status=${status}` : ''}`),
  payments: ({ page, size }: PageParams) => api.get<PageResponse<MembershipPaymentRow>>(`tenant/membership/payments?page=${page}&size=${size}`),
};
```

`F/lib/membership/keys.ts`:

```ts
import type { MembersParams, PageParams } from './api';

/** Raíz de las claves de membresía. */
export const membershipKey = ['membership'] as const;
export const myMembershipKey = [...membershipKey, 'me'] as const;
export const offerKey = [...membershipKey, 'offer'] as const;
export const incomeKey = [...membershipKey, 'income'] as const;
export const membersKey = (p: MembersParams) => [...membershipKey, 'members', p.page, p.size, p.status ?? null] as const;
export const membershipPaymentsKey = (p: PageParams) => [...membershipKey, 'payments', p.page, p.size] as const;
```

`F/lib/membership/hooks.ts`:

```ts
'use client';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { membershipApi, type MembersParams, type PageParams } from './api';
import { incomeKey, membersKey, membershipKey, membershipPaymentsKey, myMembershipKey, offerKey } from './keys';
import type { IncomeView, MyMembership, OfferUpdate, OfferView } from './types';

export function useMyMembership(initialData?: MyMembership) {
  return useQuery<MyMembership>({ queryKey: myMembershipKey, queryFn: membershipApi.me, initialData, staleTime: 10_000 });
}
export function useJoinSignedIn() { return useApiMutation(() => membershipApi.joinSignedIn(), [myMembershipKey]); }
export function useCancelMembership() { return useApiMutation(() => membershipApi.cancel(), [myMembershipKey]); }

export function useOffer(initialData?: OfferView) {
  return useQuery<OfferView>({ queryKey: offerKey, queryFn: membershipApi.offer, initialData, staleTime: 10_000 });
}
export function useUpdateOffer() { return useApiMutation((body: OfferUpdate) => membershipApi.updateOffer(body), [offerKey]); }

export function useIncome(initialData?: IncomeView) {
  return useQuery<IncomeView>({ queryKey: incomeKey, queryFn: membershipApi.income, initialData, staleTime: 30_000 });
}
export function useMembers(params: MembersParams) {
  return useQuery({ queryKey: membersKey(params), queryFn: () => membershipApi.members(params), placeholderData: keepPreviousData });
}
export function useMembershipPayments(params: PageParams) {
  return useQuery({ queryKey: membershipPaymentsKey(params), queryFn: () => membershipApi.payments(params), placeholderData: keepPreviousData });
}

export { membershipKey };
```

`F/lib/membership/server.ts`:

```ts
import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';
import type { PublicMembership } from './types';

/** Oferta pública del host (o `null` si el backend no responde): la portada y `/unirse` siguen funcionando sin ella. Caché 30 s. */
export async function getPublicMembership(host: string): Promise<PublicMembership | null> {
  try {
    const res = await fetchBackend('/api/public/membership', { host, next: { revalidate: 30, tags: [`membership:${host}`] } });
    if (!res.ok) return null;
    return (await res.json()) as PublicMembership;
  } catch (err) {
    console.error('[membership] public offer unavailable for host', host, err);
    return null;
  }
}
```

- [ ] **Step 4: Método `MEMBERSHIP` en la matrícula**

`F/lib/api/types.ts:64`: `export type MethodType = 'MANUAL' | 'SELF' | 'COHORT' | 'MEMBERSHIP';`

`participants-panel.tsx:102`: `{p.methodType !== 'COHORT' ? (` → `{p.methodType !== 'COHORT' && p.methodType !== 'MEMBERSHIP' ? (`.

`edit-enrollment-dialog.tsx:17`: `const protectedByMethod = p.methodType === 'COHORT' || p.methodType === 'MEMBERSHIP';`.

`methods-panel.tsx`, líneas 72-74: el `Switch` gana `disabled={m.type === 'MEMBERSHIP'}`; la condición del botón de editar pasa a `{m.type !== 'MANUAL' && m.type !== 'MEMBERSHIP' ? <IconButton …editar… /> : null}` y el de quitar se envuelve en `{m.type !== 'MEMBERSHIP' ? <IconButton …quitar… /> : null}` (el backend responde 409 `ENROLMENT_PROTECTED`; la interfaz no los ofrece).

`messages/es.json`, en `enrol`, junto a `"methodCOHORT"`: `"methodMEMBERSHIP": "Membresía",`; `messages/en.json`: `"methodMEMBERSHIP": "Membership",`.

- [ ] **Step 5: Ejecutar**

Run: `cd frontend && pnpm test -- src/lib/membership "src/app/tenant/(app)/courses/[id]" src/lib/i18n && pnpm typecheck`
Expected: PASS; `tsc` limpio.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/lib/membership frontend/src/lib/api/types.ts "frontend/src/app/tenant/(app)/courses/[id]" frontend/messages
git commit -m "feat(frontend): contrato y cliente de membresías; matrícula por membresía protegida en la interfaz

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 12: Frontend: alta pública `/unirse`, retorno de PayPal y confirmación del correo

**Files:**
- Create: `F/app/tenant/unirse/page.tsx`, `F/app/tenant/unirse/join-form.tsx`, `F/app/tenant/unirse/signed-in-join.tsx`, `F/app/tenant/unirse/join-form.test.tsx`, `F/app/tenant/unirse/signed-in-join.test.tsx`
- Create: `F/app/tenant/unirse/retorno/page.tsx`, `F/app/tenant/unirse/retorno/return-view.tsx`, `F/app/tenant/unirse/retorno/return-view.test.tsx`
- Create: `F/app/tenant/unirse/confirmar/page.tsx`, `F/app/tenant/unirse/confirmar/confirm-view.tsx`, `F/app/tenant/unirse/confirmar/confirm-view.test.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (bloque de primer nivel `membership` con `join`, `return`, `confirm`, `status`, `source`)

**Interfaces:**
- Consumes: `membershipApi.join/afterReturn/confirm`, `useJoinSignedIn`, `getPublicMembership(host)`, `getMe()`, `getTenant/getTheme`, `AuthLayout`, `formatUsd`, `useApiForm`.
- Produces: `JoinForm({ free, navigate? })`, `SignedInJoin({ name, free, navigate? })`, `ReturnView({ subscriptionId, pollMs?, pollMaxMs? })`, `ConfirmView({ token })`. Rutas públicas (el proxy solo protege `/admin`, `/profile`, `/design`): `/unirse`, `/unirse/retorno?sub=<id>` (la `return_url` de PayPal), `/unirse/confirmar?token=…` (el enlace del correo), `/unirse?cancelado=1` (la `cancel_url`).

- [ ] **Step 1: Textos**

`frontend/messages/es.json`, nueva clave de primer nivel tras `"billing"`:

```json
  "membership": {
    "join": {
      "title": "Únete a {name}",
      "free": "Gratis",
      "perMonth": "{price} al mes",
      "benefits": "Qué incluye",
      "courses": "{count, plural, one {# curso incluido} other {# cursos incluidos}}",
      "closed": "Las inscripciones no están abiertas en este momento.",
      "paypalCancelled": "Cancelaste el pago en PayPal. Puedes intentarlo de nuevo cuando quieras.",
      "haveAccount": "¿Ya tienes cuenta? Inicia sesión",
      "goHome": "Volver al inicio",
      "name": "Nombre completo",
      "email": "Correo electrónico",
      "password": "Contraseña",
      "passwordHelp": "Al menos 8 caracteres. Tu institución puede pedir más requisitos.",
      "submitPaid": "Continuar a PayPal",
      "submitFree": "Crear mi cuenta",
      "paypalNote": "Aprobarás el pago mensual en PayPal y volverás aquí. Puedes cancelar cuando quieras.",
      "checkEmailTitle": "Revisa tu correo",
      "checkEmail": "Te enviamos un enlace para confirmar tu correo y activar tu cuenta. Vence en 24 horas.",
      "exists": "Ya tienes una cuenta en esta institución.",
      "signIn": "Iniciar sesión",
      "tooMany": "Demasiados intentos. Espera un poco e inténtalo de nuevo.",
      "paypalError": "PayPal no respondió. Inténtalo de nuevo en unos minutos.",
      "signedInAs": "Estás conectado como {name}.",
      "alreadyMember": "Ya tienes una membresía en esta institución.",
      "seeMine": "Ver mi membresía",
      "errors": { "required": "Este campo es obligatorio", "tooLong": "Es demasiado largo", "emailInvalid": "Introduce un correo válido", "passwordShort": "Usa al menos 8 caracteres" }
    },
    "return": {
      "title": "Activando tu membresía",
      "checking": "Comprobando el pago con PayPal…",
      "readyTitle": "¡Listo!",
      "ready": "Tu membresía está activa. Inicia sesión para entrar a tus cursos.",
      "signIn": "Iniciar sesión",
      "pending": "PayPal aún no confirma el pago. Suele tardar unos segundos.",
      "failed": "La suscripción no se completó en PayPal.",
      "again": "Intentarlo de nuevo",
      "error": "No pudimos comprobar el pago."
    },
    "confirm": {
      "title": "Confirmar tu correo",
      "confirming": "Confirmando tu correo…",
      "readyTitle": "Cuenta activada",
      "ready": "Tu correo quedó confirmado y tu membresía está activa.",
      "signIn": "Iniciar sesión",
      "invalid": "El enlace no es válido o ya caducó. Vuelve a inscribirte para recibir uno nuevo.",
      "again": "Volver a inscribirme",
      "error": "No pudimos confirmar tu correo. Inténtalo de nuevo."
    },
    "status": { "PENDING": "Pendiente", "ACTIVE": "Activa", "PAST_DUE": "Pago pendiente", "CANCELLED": "Cancelada", "EXPIRED": "Vencida" },
    "source": { "PAYPAL": "PayPal", "FREE": "Gratuita", "MANUAL": "Asignada" }
  },
```

`frontend/messages/en.json`, mismas claves:

```json
  "membership": {
    "join": {
      "title": "Join {name}",
      "free": "Free",
      "perMonth": "{price} per month",
      "benefits": "What's included",
      "courses": "{count, plural, one {# course included} other {# courses included}}",
      "closed": "Sign-ups are not open right now.",
      "paypalCancelled": "You cancelled the payment in PayPal. You can try again whenever you want.",
      "haveAccount": "Already have an account? Sign in",
      "goHome": "Back to home",
      "name": "Full name",
      "email": "Email",
      "password": "Password",
      "passwordHelp": "At least 8 characters. Your institution may require more.",
      "submitPaid": "Continue to PayPal",
      "submitFree": "Create my account",
      "paypalNote": "You will approve the monthly payment in PayPal and come back here. You can cancel anytime.",
      "checkEmailTitle": "Check your email",
      "checkEmail": "We sent you a link to confirm your email and activate your account. It expires in 24 hours.",
      "exists": "You already have an account at this institution.",
      "signIn": "Sign in",
      "tooMany": "Too many attempts. Wait a little and try again.",
      "paypalError": "PayPal did not respond. Try again in a few minutes.",
      "signedInAs": "You are signed in as {name}.",
      "alreadyMember": "You already have a membership at this institution.",
      "seeMine": "See my membership",
      "errors": { "required": "This field is required", "tooLong": "It is too long", "emailInvalid": "Enter a valid email", "passwordShort": "Use at least 8 characters" }
    },
    "return": {
      "title": "Activating your membership",
      "checking": "Checking the payment with PayPal…",
      "readyTitle": "All set!",
      "ready": "Your membership is active. Sign in to reach your courses.",
      "signIn": "Sign in",
      "pending": "PayPal has not confirmed the payment yet. It usually takes a few seconds.",
      "failed": "The subscription was not completed in PayPal.",
      "again": "Try again",
      "error": "We could not check the payment."
    },
    "confirm": {
      "title": "Confirm your email",
      "confirming": "Confirming your email…",
      "readyTitle": "Account activated",
      "ready": "Your email is confirmed and your membership is active.",
      "signIn": "Sign in",
      "invalid": "The link is not valid or has expired. Sign up again to get a new one.",
      "again": "Sign up again",
      "error": "We could not confirm your email. Try again."
    },
    "status": { "PENDING": "Pending", "ACTIVE": "Active", "PAST_DUE": "Payment due", "CANCELLED": "Cancelled", "EXPIRED": "Expired" },
    "source": { "PAYPAL": "PayPal", "FREE": "Free", "MANUAL": "Assigned" }
  },
```

- [ ] **Step 2: Pruebas**

`F/app/tenant/unirse/join-form.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { JoinForm } from './join-form';

const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });

async function fill() {
  await userEvent.type(screen.getByLabelText(/Nombre completo/), 'Ana Pérez');
  await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'ana@x.test');
  await userEvent.type(screen.getByLabelText(/^Contraseña/), 'ClaveSocia123');
}

describe('JoinForm', () => {
  afterEach(() => vi.restoreAllMocks());

  it('a paid membership sends the visitor to the PayPal approval page', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/approve/1', confirmationSent: false }));
    const navigate = vi.fn();
    render(<JoinForm free={false} navigate={navigate} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/1'));
    const [url, init] = spy.mock.calls[0]!;
    expect(url).toBe('/bff/public/membership/join');
    expect(JSON.parse(String(init?.body))).toEqual({ displayName: 'Ana Pérez', email: 'ana@x.test', password: 'ClaveSocia123', locale: 'es' });
  });

  it('a free membership asks to check the email', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: true }));
    render(<JoinForm free />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Revisa tu correo');
  });

  it('an existing account offers to sign in', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(409, 'MEMBERSHIP_EXISTS'));
    render(<JoinForm free={false} navigate={vi.fn()} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Ya tienes una cuenta en esta institución.');
    expect(screen.getByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
  });

  it('validates locally without calling the backend', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<JoinForm free />);
    await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'no-es-correo');
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    expect(await screen.findByText('Introduce un correo válido')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it('has no axe violations', async () => {
    const { container } = render(<main><JoinForm free={false} /></main>);
    await expectNoA11yViolations(container);
  });
});
```

`F/app/tenant/unirse/signed-in-join.test.tsx`:

```tsx
import { useRouter } from 'next/navigation';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { SignedInJoin } from './signed-in-join';

describe('SignedInJoin', () => {
  afterEach(() => vi.restoreAllMocks());

  it('goes to PayPal for a paid membership', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/approve/2', confirmationSent: false }));
    const navigate = vi.fn();
    render(<SignedInJoin name="Ana" free={false} navigate={navigate} />);
    expect(screen.getByText('Estás conectado como Ana.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/2'));
  });

  it('a free membership is active at once and opens my membership', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false }));
    render(<SignedInJoin name="Ana" free />);
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    await vi.waitFor(() => expect(useRouter().push).toHaveBeenCalledWith('/profile/membership'));
  });
});
```

`F/app/tenant/unirse/retorno/return-view.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { ReturnView } from './return-view';

const reply = (status: string, accountReady: boolean) => Response.json({ status, accountReady });

describe('ReturnView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('polls while PayPal has not confirmed and then offers to sign in', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(reply('PENDING', false)).mockResolvedValue(reply('ACTIVE', true));
    const { container } = render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={50} />);
    expect(await screen.findByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
    expect(spy.mock.calls[0]![0]).toBe('/bff/public/membership/return');
    expect(spy.mock.calls.length).toBeGreaterThanOrEqual(2);
    await expectNoA11yViolations(container);
  });

  it('stops after the wait and lets the person check again', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => reply('PENDING', false));
    render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
    expect(await screen.findByText('PayPal aún no confirma el pago. Suele tardar unos segundos.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('a cancelled subscription invites to try again', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply('CANCELLED', false));
    render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
    expect(await screen.findByRole('alert')).toHaveTextContent('La suscripción no se completó en PayPal.');
    expect(screen.getByRole('link', { name: 'Intentarlo de nuevo' })).toHaveAttribute('href', '/unirse');
  });

  it('without an id there is nothing to check', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<ReturnView subscriptionId={null} />);
    expect(await screen.findByRole('alert')).toHaveTextContent('No pudimos comprobar el pago.');
    expect(spy).not.toHaveBeenCalled();
  });
});
```

`F/app/tenant/unirse/confirmar/confirm-view.test.tsx`:

```tsx
import { renderWithProviders as render, screen } from '@/test/render';
import { ConfirmView } from './confirm-view';

describe('ConfirmView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('confirms once and offers to sign in', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 'ACTIVE', accountReady: true }));
    render(<ConfirmView token="tok" />);
    expect(await screen.findByRole('status')).toHaveTextContent('Cuenta activada');
    expect(screen.getByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
    expect(spy).toHaveBeenCalledTimes(1);
    expect(JSON.parse(String(spy.mock.calls[0]![1]?.body))).toEqual({ token: 'tok' });
  });

  it('an invalid link says so', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 401, code: 'TOKEN_INVALID', detail: 'x' }),
      { status: 401, headers: { 'content-type': 'application/problem+json' } }));
    render(<ConfirmView token="bad" />);
    expect(await screen.findByRole('alert')).toHaveTextContent('El enlace no es válido o ya caducó.');
  });

  it('without a token it is invalid at once', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<ConfirmView token={null} />);
    expect(await screen.findByRole('alert')).toHaveTextContent('El enlace no es válido o ya caducó.');
    expect(spy).not.toHaveBeenCalled();
  });
});
```

- [ ] **Step 3: Ver que fallan**

Run: `cd frontend && pnpm test -- src/app/tenant/unirse`
Expected: FAIL (componentes inexistentes).

- [ ] **Step 4: Implementar**

`F/app/tenant/unirse/join-form.tsx`:

```tsx
'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Field, Input, PasswordInput } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import { membershipApi } from '@/lib/membership/api';

const schema = z.object({
  displayName: z.string().check(z.trim(), z.minLength(1, 'required'), z.maxLength(120, 'tooLong')),
  email: z.email('emailInvalid'),
  password: z.string().check(z.minLength(8, 'passwordShort'), z.maxLength(128, 'tooLong')),
});
const LOCAL_ERRORS = new Set(['required', 'tooLong', 'emailInvalid', 'passwordShort']);

/** Navegación completa a PayPal (otro origen). Inyectable en las pruebas. */
const toPayPal = (url: string) => { window.location.assign(url); };

/** Alta pública: crea la cuenta (PENDING) y lleva a PayPal, o pide confirmar el correo si la membresía es gratuita. */
export function JoinForm({ free, navigate = toPayPal }: { free: boolean; navigate?: (url: string) => void }) {
  const t = useTranslations('membership.join');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const locale = useLocale();
  const [sent, setSent] = useState(false);
  const [exists, setExists] = useState(false);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { displayName: '', email: '', password: '' }, fallbackError: te('network'),
    mutate: async (v) => {
      setExists(false);
      try {
        const r = await membershipApi.join({ ...v, locale: locale === 'en' ? 'en' : 'es' });
        if (r.approvalUrl) navigate(r.approvalUrl);
        else setSent(true);
      } catch (e) {
        if (isApiError(e)) {
          if (e.code === 'MEMBERSHIP_EXISTS') { setExists(true); throw new ApiError(e.status, e.code, t('exists')); }
          if (e.code === 'MEMBERSHIP_CLOSED') throw new ApiError(e.status, e.code, t('closed'));
          if (e.code === 'RATE_LIMITED') throw new ApiError(e.status, e.code, t('tooMany'));
          if (e.code === 'PAYPAL_ERROR' || e.code === 'PAYPAL_NOT_CONFIGURED') throw new ApiError(e.status, e.code, t('paypalError'));
        }
        throw e;
      }
    },
  });
  if (sent) return <Alert tone="success" title={t('checkEmailTitle')}>{t('checkEmail')}</Alert>;
  const { register, formState: { errors } } = form;
  const msg = (m?: string) => (m && LOCAL_ERRORS.has(m) ? t(`errors.${m}`) : m);
  return (
    <form onSubmit={onSubmit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger" action={exists ? <Link href="/login">{t('signIn')}</Link> : undefined}>{formError}</Alert> : null}
      <Field htmlFor="join-name" label={t('name')} error={msg(errors.displayName?.message)} required requiredLabel={tc('required')}>
        <Input id="join-name" autoComplete="name" {...register('displayName')} />
      </Field>
      <Field htmlFor="join-email" label={t('email')} error={msg(errors.email?.message)} required requiredLabel={tc('required')}>
        <Input id="join-email" type="email" autoComplete="email" {...register('email')} />
      </Field>
      <Field htmlFor="join-password" label={t('password')} help={t('passwordHelp')} error={msg(errors.password?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="join-password" autoComplete="new-password" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('password')} />
      </Field>
      <Button type="submit" size="lg" loading={pending} className="w-full">{free ? t('submitFree') : t('submitPaid')}</Button>
      {free ? null : <p className="text-xs text-fg-muted">{t('paypalNote')}</p>}
    </form>
  );
}
```

`F/app/tenant/unirse/signed-in-join.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { Alert, Button } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { isApiError } from '@/lib/api/problem';
import { useJoinSignedIn } from '@/lib/membership/hooks';

const toPayPal = (url: string) => { window.location.assign(url); };

/** Alta de una persona que ya tiene sesión: sin formulario; gratuita queda activa al instante (R15). */
export function SignedInJoin({ name, free, navigate = toPayPal }: { name: string; free: boolean; navigate?: (url: string) => void }) {
  const t = useTranslations('membership.join');
  const te = useTranslations('errors');
  const router = useRouter();
  const join = useJoinSignedIn();
  const [error, setError] = useState<string | null>(null);
  const go = async () => {
    setError(null);
    try {
      const r = await join.mutateAsync();
      if (r.approvalUrl) navigate(r.approvalUrl);
      else router.push('/profile/membership');
    } catch (e) {
      setError(isApiError(e) && e.code === 'BILLING_STATE' ? t('alreadyMember') : isApiError(e) && e.code === 'MEMBERSHIP_CLOSED' ? t('closed') : te('generic'));
    }
  };
  return (
    <div className="grid gap-6">
      <p className="text-sm text-fg-default">{t('signedInAs', { name })}</p>
      {error ? <Alert tone="danger" action={<Link href="/profile/membership">{t('seeMine')}</Link>}>{error}</Alert> : null}
      <Button size="lg" loading={join.isPending} onClick={go} className="w-full">{free ? t('submitFree') : t('submitPaid')}</Button>
    </div>
  );
}
```

`F/app/tenant/unirse/page.tsx`:

```tsx
import { getLocale, getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { Alert } from '@/components/ui/alert';
import { Link } from '@/components/ui/link';
import { getMe } from '@/lib/auth/server';
import { formatUsd } from '@/lib/billing/money';
import { getPublicMembership } from '@/lib/membership/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { JoinForm } from './join-form';
import { SignedInJoin } from './signed-in-join';

/** Alta pública en la membresía de la institución (spec B §5). `?cancelado=1` es la `cancel_url` de PayPal. */
export default async function JoinPage({ searchParams }: { searchParams: Promise<{ cancelado?: string }> }) {
  const sp = await searchParams;
  const t = await getTranslations('membership.join');
  const locale = await getLocale();
  const { host } = await tenantRequest();
  const [tenant, theme, offer, me] = await Promise.all([getTenant(host), getTheme(host), getPublicMembership(host), getMe().catch(() => null)]);
  if (!tenant) notFound();
  const open = offer?.enabled === true;
  const free = offer?.priceCents === 0;
  const price = !offer ? undefined : free ? t('free') : t('perMonth', { price: formatUsd(offer.priceCents, locale) });
  const benefits = (offer?.benefits ?? '').split('\n').map((l) => l.trim()).filter(Boolean);
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} width="xl" title={offer?.title || t('title', { name: tenant.name })}
      subtitle={open ? price : undefined} footer={me ? <Link href="/">{t('goHome')}</Link> : <Link href="/login">{t('haveAccount')}</Link>}>
      {!open || !offer ? <Alert tone="info">{t('closed')}</Alert> : (
        <div className="grid gap-8">
          {sp.cancelado ? <Alert tone="info">{t('paypalCancelled')}</Alert> : null}
          {benefits.length > 0 ? (
            <section aria-labelledby="join-benefits" className="grid gap-3">
              <h2 id="join-benefits" className="text-sm font-semibold text-fg-primary">{t('benefits')}</h2>
              <ul className="list-disc space-y-1 ps-6 text-sm text-fg-default">{benefits.map((b, i) => <li key={`${i}-${b}`}>{b}</li>)}</ul>
            </section>
          ) : null}
          {offer.courses.length > 0 ? (
            <section aria-labelledby="join-courses" className="grid gap-3">
              <h2 id="join-courses" className="text-sm font-semibold text-fg-primary">{t('courses', { count: offer.courses.length })}</h2>
              <ul className="grid gap-1 text-sm text-fg-default">{offer.courses.map((c) => <li key={c.id}>{c.fullName}</li>)}</ul>
            </section>
          ) : null}
          {me ? <SignedInJoin name={me.displayName} free={free} /> : <JoinForm free={free} />}
        </div>
      )}
    </AuthLayout>
  );
}
```

`F/app/tenant/unirse/retorno/return-view.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Spinner } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { membershipApi } from '@/lib/membership/api';

type State = 'checking' | 'ready' | 'pending' | 'failed' | 'error';
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

/** Vuelta de PayPal: concilia (POST /return) y sondea hasta 30 s mientras PayPal no confirma (spec B §5). */
export function ReturnView({ subscriptionId, pollMs = 2000, pollMaxMs = 30_000 }: { subscriptionId: string | null; pollMs?: number; pollMaxMs?: number }) {
  const t = useTranslations('membership.return');
  const tc = useTranslations('common');
  const [state, setState] = useState<State>(subscriptionId ? 'checking' : 'error');
  const mounted = useRef(true);
  const started = useRef(false);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);

  const check = useCallback(async () => {
    if (!subscriptionId) return;
    setState('checking');
    try {
      let r = await membershipApi.afterReturn(subscriptionId);
      for (let waited = 0; r.status === 'PENDING' && waited < pollMaxMs && mounted.current; waited += pollMs) {
        await sleep(pollMs);
        r = await membershipApi.afterReturn(subscriptionId);
      }
      if (!mounted.current) return;
      setState(r.accountReady ? 'ready' : r.status === 'PENDING' ? 'pending' : 'failed');
    } catch {
      if (mounted.current) setState('error');
    }
  }, [subscriptionId, pollMs, pollMaxMs]);

  useEffect(() => {
    if (started.current) return;   // una sola vez al montar (sobrevive al doble efecto de StrictMode)
    started.current = true;
    void check();
  }, [check]);

  if (state === 'checking') return <p role="status" aria-live="polite" className="flex items-center gap-4 text-sm text-fg-muted"><Spinner />{t('checking')}</p>;
  if (state === 'ready') return (
    <div className="grid gap-6">
      <Alert tone="success" title={t('readyTitle')}>{t('ready')}</Alert>
      <Link href="/login" variant="button" size="lg">{t('signIn')}</Link>
    </div>
  );
  if (state === 'pending') return (
    <div className="grid gap-6">
      <Alert tone="info">{t('pending')}</Alert>
      <Button variant="secondary" onClick={() => void check()}>{tc('retry')}</Button>
    </div>
  );
  if (state === 'failed') return (
    <div className="grid gap-6">
      <Alert tone="danger">{t('failed')}</Alert>
      <Link href="/unirse">{t('again')}</Link>
    </div>
  );
  return (
    <div className="grid gap-6">
      <Alert tone="danger">{t('error')}</Alert>
      {subscriptionId ? <Button variant="secondary" onClick={() => void check()}>{tc('retry')}</Button> : <Link href="/unirse">{t('again')}</Link>}
    </div>
  );
}
```

`F/app/tenant/unirse/retorno/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { ReturnView } from './return-view';

/** `return_url` de PayPal: `/unirse/retorno?sub=<id>` (PayPal añade sus propios parámetros, que se ignoran). */
export default async function JoinReturnPage({ searchParams }: { searchParams: Promise<{ sub?: string | string[] }> }) {
  const sp = await searchParams;
  const sub = Array.isArray(sp.sub) ? sp.sub[0] : sp.sub;
  const t = await getTranslations('membership.return');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  if (!tenant) notFound();
  const valid = sub && /^[0-9a-f-]{36}$/i.test(sub) ? sub : null;
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('title')}>
      <ReturnView subscriptionId={valid} />
    </AuthLayout>
  );
}
```

`F/app/tenant/unirse/confirmar/confirm-view.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Alert, Spinner } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { isApiError } from '@/lib/api/problem';
import { membershipApi } from '@/lib/membership/api';

type State = 'confirming' | 'ready' | 'invalid' | 'error';

/** Enlace del correo de una membresía gratuita: confirma una sola vez al montar. */
export function ConfirmView({ token }: { token: string | null }) {
  const t = useTranslations('membership.confirm');
  const [state, setState] = useState<State>(token ? 'confirming' : 'invalid');
  const started = useRef(false);
  useEffect(() => {
    if (!token || started.current) return;
    started.current = true;
    membershipApi.confirm(token)
      .then((r) => setState(r.accountReady ? 'ready' : 'error'))
      .catch((e: unknown) => setState(isApiError(e) && e.code === 'TOKEN_INVALID' ? 'invalid' : 'error'));
  }, [token]);
  if (state === 'confirming') return <p role="status" aria-live="polite" className="flex items-center gap-4 text-sm text-fg-muted"><Spinner />{t('confirming')}</p>;
  if (state === 'ready') return (
    <div className="grid gap-6">
      <Alert tone="success" title={t('readyTitle')}>{t('ready')}</Alert>
      <Link href="/login" variant="button" size="lg">{t('signIn')}</Link>
    </div>
  );
  return (
    <div className="grid gap-6">
      <Alert tone="danger">{state === 'invalid' ? t('invalid') : t('error')}</Alert>
      <Link href="/unirse">{t('again')}</Link>
    </div>
  );
}
```

`F/app/tenant/unirse/confirmar/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { ConfirmView } from './confirm-view';

export default async function JoinConfirmPage({ searchParams }: { searchParams: Promise<{ token?: string | string[] }> }) {
  const sp = await searchParams;
  const token = Array.isArray(sp.token) ? sp.token[0] : sp.token;
  const t = await getTranslations('membership.confirm');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  if (!tenant) notFound();
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('title')}>
      <ConfirmView token={token && token.length <= 200 ? token : null} />
    </AuthLayout>
  );
}
```

> `Spinner` sin `label` no tiene rol (el `role="status"` lo lleva el párrafo con el texto visible).

- [ ] **Step 5: Ejecutar**

Run: `cd frontend && pnpm test -- src/app/tenant/unirse src/lib/i18n && pnpm typecheck && pnpm lint`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/app/tenant/unirse frontend/messages
git commit -m "feat(frontend): alta pública en la membresía, retorno de PayPal con sondeo y confirmación del correo

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 13: Bloque de portada `membership` y enlace «Crear cuenta» en la tarjeta de acceso

**Files:**
- Modify (backend): `B/site/internal/content/SiteBlockTypes.java`; `T/site/internal/content/SiteContentValidatorTest.java:175-179` (+ prueba)
- Modify: `F/lib/site/types.ts`, `F/lib/site/schema.ts:90`
- Create: `F/components/site/blocks/membership.tsx`, `F/components/site/blocks/membership.test.tsx`
- Modify: `F/components/site/site-renderer.tsx`, `F/components/site/blocks/login-card.tsx`, `F/components/site/blocks/data-blocks.test.tsx:153-159`, `F/components/site/public-home.tsx`
- Create: `F/app/tenant/(app)/admin/site/properties/membership.tsx`
- Modify: `F/app/tenant/(app)/admin/site/block-meta.ts`, `F/app/tenant/(app)/admin/site/editor-state.ts` (`newBlock`), `F/app/tenant/(app)/admin/site/properties/block-panel.tsx`, `F/app/tenant/(app)/admin/site/properties/localized-fields.ts`, `F/app/tenant/(app)/admin/site/site-editor.test.tsx:66`, `F/app/tenant/(app)/admin/site/editor-state.test.ts:16`
- Modify: `frontend/messages/{es,en}.json` (`site.membership`, `site.loginCard.join`, `admin.site.blocks.membership`)

**Interfaces:**
- Consumes: `PublicMembership` (Tarea 11), `getPublicMembership(host)`, `formatUsd`.
- Produces: tipo de bloque `membership` con `props: { title?: LocalizedText }` en backend (`SiteBlockTypes`) y frontend (`MembershipBlock`); `SiteRendererProps.membership?: PublicMembership | null` (`undefined` = editor/vista de ejemplo; `null` = venta cerrada o sin datos ⇒ el bloque no se pinta; sesión iniciada ⇒ no se pinta); `MembershipBlock({ block, ctx, membership })`; `LoginCard` con `registrationOpen` ⇒ enlace «Crear cuenta» a `/unirse`. La portada pública calcula `registrationOpen = membership?.enabled === true`.

- [ ] **Step 1: Backend: tipo de bloque**

`SiteBlockTypes.java`, tras la línea de `loginCard`:

```java
        // Membresía de la institución (cobros B): el precio y los beneficios salen de la oferta pública; aquí solo un título opcional.
        m.put("membership", obj(opt("title", LOC)));
```

`SiteContentValidatorTest.java`: en `unknownBlockTypeIsRejected` añadir `"membership"` a la lista de `containsExactlyInAnyOrder`, y la prueba:

```java
    @Test
    void membershipBlockTakesOnlyAnOptionalTitle() {
        accepts(block("membership", "{}"));
        accepts(block("membership", "{\"title\":{\"es\":\"Únete\",\"en\":\"Join\"}}"));
        rejects(block("membership", "{\"priceCents\":1500}"), "blocks[0].props.priceCents");
    }
```

Run: `cd backend && ./mvnw -q test -Dtest=SiteContentValidatorTest` → Expected: PASS.

- [ ] **Step 2: Textos**

`frontend/messages/es.json`: en `site` (junto a `loginCard`) añadir `"membership": { "title": "Únete a nuestra comunidad", "free": "Gratis", "perMonth": "{price} al mes", "join": "Unirme", "benefits": "Qué incluye", "previewPrice": "Precio de tu membresía", "previewBenefits": "Los beneficios que escribas en «Membresía» aparecen aquí." }`; en `site.loginCard` añadir `"join": "Crear cuenta"`; en `admin.site.blocks` añadir `"membership": { "name": "Membresía", "description": "Precio, beneficios y botón para unirse; solo se ve con la venta abierta." }`.

`frontend/messages/en.json`: `site.membership` = `{ "title": "Join our community", "free": "Free", "perMonth": "{price} per month", "join": "Join", "benefits": "What's included", "previewPrice": "Your membership price", "previewBenefits": "The benefits you write in \"Membership\" show up here." }`; `site.loginCard.join` = `"Create account"`; `admin.site.blocks.membership` = `{ "name": "Membership", "description": "Price, benefits and a join button; only shown while sign-ups are open." }`.

- [ ] **Step 3: Pruebas del bloque**

`F/components/site/blocks/membership.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import type { PublicMembership } from '@/lib/membership/types';
import type { MembershipBlock as MembershipBlockType } from '@/lib/site/types';
import { MembershipBlock } from './membership';

const ctx = { locale: 'es', defaultLocale: 'es', assets: {} };
const block = (title?: Record<string, string>): MembershipBlockType => ({ id: 'm', type: 'membership', props: title ? { title } : {} });
const offer = (over: Partial<PublicMembership> = {}): PublicMembership => ({ enabled: true, priceCents: 1500, title: 'Comunidad Pro', benefits: 'Todos los cursos\nForo', courses: [], ...over });

describe('MembershipBlock', () => {
  it('shows the price, the benefits and the join button', async () => {
    const { container } = render(<main><MembershipBlock block={block()} ctx={ctx} membership={offer()} /></main>);
    expect(screen.getByRole('heading', { level: 2, name: 'Comunidad Pro' })).toBeInTheDocument();
    expect(screen.getByText(/15,00/)).toBeInTheDocument();
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Todos los cursos', 'Foro']);
    expect(screen.getByRole('link', { name: 'Unirme' })).toHaveAttribute('href', '/unirse');
    await expectNoA11yViolations(container);
  });

  it('the block title wins over the offer title and a free membership says so', () => {
    render(<MembershipBlock block={block({ es: 'Entra gratis' })} ctx={ctx} membership={offer({ priceCents: 0, benefits: null })} />);
    expect(screen.getByRole('heading', { name: 'Entra gratis' })).toBeInTheDocument();
    expect(screen.getByText('Gratis')).toBeInTheDocument();
    expect(screen.queryByRole('list')).toBeNull();
  });

  it('without data (editor preview) shows placeholders', () => {
    render(<MembershipBlock block={block()} ctx={ctx} membership={undefined} />);
    expect(screen.getByRole('heading', { name: 'Únete a nuestra comunidad' })).toBeInTheDocument();
    expect(screen.getByText('Precio de tu membresía')).toBeInTheDocument();
  });
});
```

`F/components/site/blocks/data-blocks.test.tsx`: la prueba `offers only sign-in: the tenant has no register route` (líneas 153-159) se sustituye por:

```tsx
  it('offers «Crear cuenta» only while registration is open', () => {
    const { unmount } = renderWithProviders(<LoginCard block={login()} ctx={ctx()} signedIn={false} registrationOpen />);
    expect(screen.getByRole('link', { name: 'Crear cuenta' })).toHaveAttribute('href', '/unirse');
    expect(screen.getAllByRole('link')).toHaveLength(2);
    unmount();
    renderWithProviders(<LoginCard block={login()} ctx={ctx()} signedIn={false} registrationOpen={false} />);
    expect(screen.getAllByRole('link')).toHaveLength(1);
  });
```

`site-editor.test.tsx:66`: `expect(names).toHaveLength(17);`. `editor-state.test.ts:16`: añadir `'membership'` a `ALL_TYPES` (tras `'loginCard'`).

Run: `cd frontend && pnpm test -- src/components/site "src/app/tenant/(app)/admin/site"` → Expected: FAIL (tipo `membership` inexistente).

- [ ] **Step 4: Tipo, esquema, bloque y renderizador**

`F/lib/site/types.ts`, tras `LoginCardBlock`:

```ts
/** Membresía de la institución: precio y beneficios salen de la oferta pública (`/api/public/membership`); aquí solo el título. */
export type MembershipBlock = BlockBase & { type: 'membership'; props: { title?: LocalizedText } };
```

y en la unión `SiteBlock` añadir `| MembershipBlock` (tras `LoginCardBlock`).

`F/lib/site/schema.ts:90`: tras `block('loginCard', { title: loc.optional() }),` añadir `block('membership', { title: loc.optional() }),`.

`F/components/site/blocks/membership.tsx`:

```tsx
import { useTranslations } from 'next-intl';
import { Link } from '@/components/ui/link';
import { formatUsd } from '@/lib/billing/money';
import type { PublicMembership } from '@/lib/membership/types';
import type { MembershipBlock as MembershipBlockType } from '@/lib/site/types';
import { Section, text, type BlockContext } from './shared';

/**
 * Tarjeta de la membresía: título (del bloque, de la oferta o el genérico), precio mensual o «Gratis», beneficios (uno por línea) y el
 * botón a /unirse. `membership` indefinido = editor: textos de ejemplo. El renderizador no lo monta con la venta cerrada ni con sesión.
 */
export function MembershipBlock({ block, ctx, membership }: { block: MembershipBlockType; ctx: BlockContext; membership: PublicMembership | undefined }) {
  const t = useTranslations('site.membership');
  const title = (block.props.title ? text(ctx, block.props.title) : '') || membership?.title || t('title');
  const price = !membership ? t('previewPrice') : membership.priceCents === 0 ? t('free') : t('perMonth', { price: formatUsd(membership.priceCents, ctx.locale) });
  const benefits = (membership ? membership.benefits ?? '' : t('previewBenefits')).split('\n').map((l) => l.trim()).filter(Boolean);
  return (
    <Section>
      <div className="mx-auto flex max-w-[40rem] flex-col items-center gap-6 rounded-xl bg-bg-surface px-8 py-10 text-center ring-1 ring-inset ring-border-subtle">
        <h2 className="text-2xl font-semibold tracking-tight text-fg-primary">{title}</h2>
        <p className="ds-numeral text-3xl font-semibold text-fg-primary">{price}</p>
        {benefits.length > 0 ? (
          <ul aria-label={t('benefits')} className="grid gap-2 text-sm text-fg-default">
            {benefits.map((b, i) => <li key={`${i}-${b}`}>{b}</li>)}
          </ul>
        ) : null}
        <Link href="/unirse" variant="button" buttonVariant="primary" size="lg">{t('join')}</Link>
      </div>
    </Section>
  );
}
```

`F/components/site/site-renderer.tsx`:
- import `import type { PublicMembership } from '@/lib/membership/types';` e `import { MembershipBlock } from './blocks/membership';`
- en `SiteRendererProps`, tras `registrationOpen: boolean;`:

```ts
  /** Oferta pública de membresía: `undefined` en el editor (vista de ejemplo); `null` si la venta está cerrada o no se pudo leer (el bloque no se pinta). */
  membership?: PublicMembership | null;
```

- `RenderArgs.env` pasa a `Pick<SiteRendererProps, 'courses' | 'signedIn' | 'registrationOpen' | 'membership'>`;
- en `BLOCK_RENDERERS`, tras `loginCard`:

```tsx
  membership: ({ block, ctx, env }) => env.signedIn || env.membership === null || env.membership?.enabled === false
    ? null : <MembershipBlock block={block} ctx={ctx} membership={env.membership} />,
```

- en `SiteRenderer`, añadir `membership` a la desestructuración de props y `const env = { courses, signedIn, registrationOpen, membership };`.

`F/components/site/blocks/login-card.tsx` completo:

```tsx
import { useTranslations } from 'next-intl';
import { Link } from '@/components/ui/link';
import type { LoginCardBlock } from '@/lib/site/types';
import { Section, text, type BlockContext } from './shared';

// Ingreso y, con la venta de membresías abierta (`registrationOpen`), el alta pública en /unirse (cobros B).
export function LoginCard({ block, ctx, signedIn, registrationOpen }: { block: LoginCardBlock; ctx: BlockContext; signedIn: boolean; registrationOpen: boolean }) {
  const t = useTranslations('site.loginCard');
  if (signedIn) return null;
  const title = block.props.title ? text(ctx, block.props.title) : '';
  return (
    <Section>
      <div className="flex flex-col items-start gap-6 rounded-xl bg-bg-surface px-8 py-9 ring-1 ring-inset ring-border-subtle @md:flex-row @md:items-center @md:justify-between @md:px-10">
        <h2 className="text-2xl font-semibold tracking-tight text-fg-primary">{title || t('title')}</h2>
        <div className="flex flex-wrap items-center gap-4">
          {registrationOpen ? <Link href="/unirse" variant="button" buttonVariant="secondary" size="lg">{t('join')}</Link> : null}
          <Link href="/login" variant="button" buttonVariant="primary" size="lg">{t('signIn')}</Link>
        </div>
      </div>
    </Section>
  );
}
```

`F/components/site/public-home.tsx`: import `import { getPublicMembership } from '@/lib/membership/server';`; añadir `getPublicMembership(host)` al final del `Promise.all` (`const [theme, home, locale, td, tc, tn, membership] = …`) y en `<SiteRenderer … />` sustituir `registrationOpen={false}` por `registrationOpen={membership?.enabled === true} membership={membership}`.

- [ ] **Step 5: Editor de la portada**

`block-meta.ts`: `BLOCK_TYPES` gana `'membership'` tras `'loginCard'`; importar `UserPlus` de `lucide-react` y añadir `membership: UserPlus` a `BLOCK_ICONS`; en `blockSnippet`, `case 'loginCard': case 'membership': raw = pick(block.props.title); break;`.

`editor-state.ts`, en `newBlock`, tras `case 'loginCard':`:

```ts
    case 'membership':
      return { id, type, props: {} };
```

`F/app/tenant/(app)/admin/site/properties/membership.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import type { MembershipBlock } from '@/lib/site/types';
import { LocalizedTextField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

/** Solo el título: el precio y los beneficios se editan en «Membresía» (administración). */
export function MembershipForm({ block, change }: FormProps<MembershipBlock>) {
  const t = useTranslations('admin.site.properties');
  const ed = useLocalizedEdit();
  const { title } = block.props;
  return (
    <LocalizedTextField label={t('labels.title')} value={title} path="title"
      onChange={(l, v, c) => change({ title: ed.optional(title, l, v) }, c)} />
  );
}
```

`block-panel.tsx`: `import { MembershipForm } from './membership';`, `case 'membership': return <MembershipForm block={block} change={change} />;` en `BlockForm` y `'membership'` en `HAS_FORM`.

`localized-fields.ts`: `case 'loginCard': case 'membership': out.push(block.props.title); break;`.

- [ ] **Step 6: Ejecutar**

Run: `cd frontend && pnpm test -- src/components/site "src/app/tenant/(app)/admin/site" src/lib/site src/lib/i18n && pnpm typecheck && pnpm check:fixtures`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/site/internal/content/SiteBlockTypes.java backend/src/test/java/cloud/aulasvirtuales/lms/site/internal/content/SiteContentValidatorTest.java frontend/src/lib/site frontend/src/components/site "frontend/src/app/tenant/(app)/admin/site" frontend/messages
git commit -m "feat(site): bloque de portada de membresía y enlace Crear cuenta con la venta abierta

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 14: Frontend: «Membresía» (oferta) e «Ingresos» (saldo, meses, miembros y pagos) en administración

**Files:**
- Create: `F/components/app/monthly-bars.tsx`, `F/components/app/monthly-bars.test.tsx`
- Create: `F/app/tenant/(app)/admin/membership/{page,lazy-offer-form,offer-form,offer-form.test}.tsx`
- Create: `F/app/tenant/(app)/admin/income/{page,lazy-income-view,income-view,income-view.test}.tsx`
- Modify: `F/components/app/tenant-shell.tsx:2,55` (entradas «Membresía» e «Ingresos»), `frontend/messages/{es,en}.json` (`admin.membership`, `admin.income`, `nav.membership`, `nav.income`)

**Interfaces:**
- Consumes: `useOffer`, `useUpdateOffer`, `useIncome`, `useMembers`, `useMembershipPayments`, `parseUsdToCents`, `centsToInput`, `formatUsd`, `requireCapability`, `serverApi`, componentes `Alert`, `Button`, `Card*`, `Field`, `Input`, `Textarea`, `Switch`, `Select`, `Stat`, `Badge`, `Table*`, `TableEmpty`, `Pagination`, `useToast`.
- Produces: `MonthlyBars({ label, data, format, columns })` (barras SVG + tabla equivalente `sr-only`, R14); `OfferForm({ initial, publicUrl })`; `IncomeView({ initial, locale })`; rutas `/admin/membership` e `/admin/income` (`membership:manage`).

- [ ] **Step 1: Textos**

`frontend/messages/es.json`: en `nav` añadir `"membership": "Membresía", "income": "Ingresos"`; en `admin` añadir:

```json
    "membership": {
      "title": "Membresía",
      "description": "Lo que pagan tus miembros para entrar a todos los cursos visibles de la institución.",
      "needsCommunityTitle": "Necesitas el plan Comunidad",
      "needsCommunity": "Para abrir la venta de membresías la institución debe tener el plan Comunidad vigente. Tus miembros actuales conservan su acceso.",
      "seePlans": "Ver planes",
      "paypalNotConfigured": "Los cobros con PayPal aún no están configurados en la plataforma: solo puedes abrir una membresía gratuita.",
      "notInPlan": "Para vender membresías la institución necesita el plan Comunidad.",
      "openTitle": "La venta está abierta",
      "openBody": "Comparte esta dirección para que se inscriban: {url}",
      "enabled": "Venta abierta",
      "price": "Precio mensual (USD)",
      "priceHelp": "0 = membresía gratuita (se confirma por correo). Los miembros actuales conservan el precio con el que se unieron.",
      "priceInvalid": "Escribe un importe entre 0 y 1000, con hasta dos decimales.",
      "titleLabel": "Título",
      "titleHelp": "Opcional. Se muestra en la página de inscripción y en el bloque de la portada.",
      "benefits": "Beneficios",
      "benefitsHelp": "Uno por línea. Opcional.",
      "tooLong": "Es demasiado largo",
      "saved": "Membresía guardada"
    },
    "income": {
      "title": "Ingresos",
      "description": "Lo que cobró la membresía de tu institución. Los cobros pasan a disponibles tras la retención.",
      "available": "Disponible",
      "pending": "Retenido",
      "holdDays": "Disponible {days, plural, one {# día} other {# días}} después de cada cobro",
      "activeMembers": "Miembros activos",
      "mrr": "Ingreso mensual recurrente",
      "monthsTitle": "Ingresos netos por mes",
      "monthsDescription": "Cobros menos reembolsos y disputas de los últimos 12 meses.",
      "colMonth": "Mes",
      "colNet": "Neto",
      "membersTitle": "Miembros",
      "filterStatus": "Estado",
      "allStatuses": "Todos",
      "colMember": "Miembro",
      "colEmail": "Correo",
      "colStatus": "Estado",
      "colSource": "Origen",
      "colPrice": "Precio",
      "colUntil": "Hasta",
      "colSince": "Desde",
      "cancelling": "No se renovará",
      "noMembers": "Aún no hay miembros.",
      "paymentsTitle": "Pagos",
      "colDate": "Fecha",
      "colAmount": "Importe",
      "paymentCOMPLETED": "Cobrado",
      "paymentREFUNDED": "Reembolsado",
      "noPayments": "Aún no hay pagos.",
      "unknownMember": "Miembro eliminado"
    },
```

`frontend/messages/en.json`: `nav.membership` = `"Membership"`, `nav.income` = `"Income"`; y en `admin`:

```json
    "membership": {
      "title": "Membership",
      "description": "What your members pay to access every visible course of the institution.",
      "needsCommunityTitle": "You need the Community plan",
      "needsCommunity": "To open membership sales the institution needs an active Community plan. Your current members keep their access.",
      "seePlans": "See plans",
      "paypalNotConfigured": "PayPal payments are not configured on the platform yet: you can only open a free membership.",
      "notInPlan": "Selling memberships requires the Community plan.",
      "openTitle": "Sign-ups are open",
      "openBody": "Share this address so people can join: {url}",
      "enabled": "Sign-ups open",
      "price": "Monthly price (USD)",
      "priceHelp": "0 = free membership (confirmed by email). Current members keep the price they joined with.",
      "priceInvalid": "Enter an amount between 0 and 1000, with up to two decimals.",
      "titleLabel": "Title",
      "titleHelp": "Optional. Shown on the sign-up page and in the home page block.",
      "benefits": "Benefits",
      "benefitsHelp": "One per line. Optional.",
      "tooLong": "It is too long",
      "saved": "Membership saved"
    },
    "income": {
      "title": "Income",
      "description": "What your institution's membership has collected. Payments become available after the hold.",
      "available": "Available",
      "pending": "On hold",
      "holdDays": "Available {days, plural, one {# day} other {# days}} after each payment",
      "activeMembers": "Active members",
      "mrr": "Monthly recurring revenue",
      "monthsTitle": "Net income per month",
      "monthsDescription": "Payments minus refunds and disputes over the last 12 months.",
      "colMonth": "Month",
      "colNet": "Net",
      "membersTitle": "Members",
      "filterStatus": "Status",
      "allStatuses": "All",
      "colMember": "Member",
      "colEmail": "Email",
      "colStatus": "Status",
      "colSource": "Source",
      "colPrice": "Price",
      "colUntil": "Until",
      "colSince": "Since",
      "cancelling": "Will not renew",
      "noMembers": "No members yet.",
      "paymentsTitle": "Payments",
      "colDate": "Date",
      "colAmount": "Amount",
      "paymentCOMPLETED": "Paid",
      "paymentREFUNDED": "Refunded",
      "noPayments": "No payments yet.",
      "unknownMember": "Deleted member"
    },
```

- [ ] **Step 2: Pruebas**

`F/components/app/monthly-bars.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { MonthlyBars } from './monthly-bars';

const data = [{ key: '2026-09', label: 'sept', value: 1000 }, { key: '2026-10', label: 'oct', value: 2500 }, { key: '2026-11', label: 'nov', value: -300 }];

describe('MonthlyBars', () => {
  it('draws one bar per month and an equivalent table for screen readers', async () => {
    const { container } = render(<MonthlyBars label="Ingresos" data={data} format={(v) => `$${v / 100}`} columns={{ month: 'Mes', value: 'Neto' }} />);
    expect(screen.getByRole('img', { name: 'Ingresos' })).toBeInTheDocument();
    expect(container.querySelectorAll('rect[data-bar]')).toHaveLength(3);
    expect(screen.getByRole('table', { name: 'Ingresos' })).toBeInTheDocument();
    expect(screen.getByRole('cell', { name: '$25' })).toBeInTheDocument();
    expect(screen.getByRole('cell', { name: '$-3' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});
```

`F/app/tenant/(app)/admin/membership/offer-form.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { OfferView } from '@/lib/membership/types';
import { OfferForm } from './offer-form';

const base: OfferView = { enabled: false, priceCents: 1500, title: 'Comunidad', benefits: 'Todo', sellingEnabled: true, paypalConfigured: true };
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('OfferForm', () => {
  afterEach(() => vi.restoreAllMocks());

  it('without the Community plan points to the plans', () => {
    render(<OfferForm initial={{ ...base, sellingEnabled: false }} publicUrl="https://demo.test/unirse" />);
    expect(screen.getByText('Necesitas el plan Comunidad')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ver planes' })).toHaveAttribute('href', '/admin/billing');
  });

  it('saves the price in cents and opens the sale', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) =>
      Response.json(init?.method === 'PUT' ? { ...base, enabled: true, priceCents: 1990 } : base));
    render(<OfferForm initial={base} publicUrl="https://demo.test/unirse" />);
    await userEvent.click(screen.getByRole('switch', { name: 'Venta abierta' }));
    const price = screen.getByLabelText(/Precio mensual/);
    await userEvent.clear(price);
    await userEvent.type(price, '19,90');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Membresía guardada')).toBeInTheDocument();
    const put = spy.mock.calls.find(([, init]) => init?.method === 'PUT')!;
    expect(put[0]).toBe('/bff/tenant/membership/offer');
    expect(JSON.parse(String(put[1]?.body))).toEqual({ enabled: true, priceCents: 1990, title: 'Comunidad', benefits: 'Todo' });
  });

  it('rejects an invalid price locally and explains a missing plan from the backend', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) => (init?.method === 'PUT' ? problem(409, 'MEMBERSHIP_NOT_IN_PLAN') : Response.json(base)));
    render(<OfferForm initial={base} publicUrl="https://demo.test/unirse" />);
    const price = screen.getByLabelText(/Precio mensual/);
    await userEvent.clear(price);
    await userEvent.type(price, '15.555');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Escribe un importe entre 0 y 1000, con hasta dos decimales.')).toBeInTheDocument();
    expect(spy.mock.calls.some(([, init]) => init?.method === 'PUT')).toBe(false);
    await userEvent.clear(price);
    await userEvent.type(price, '15');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Para vender membresías la institución necesita el plan Comunidad.');
  });

  it('has no axe violations', async () => {
    const { container } = render(<main><OfferForm initial={{ ...base, enabled: true }} publicUrl="https://demo.test/unirse" /></main>);
    await expectNoA11yViolations(container);
  });
});
```

`F/app/tenant/(app)/admin/income/income-view.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import type { IncomeView as Income, MemberRow, MembershipPaymentRow } from '@/lib/membership/types';
import { IncomeView } from './income-view';

const months = Array.from({ length: 12 }, (_, i) => ({ month: `2026-${String(i + 1).padStart(2, '0')}`, grossCents: i === 11 ? 3000 : 0, refundsCents: i === 11 ? 500 : 0 }));
const income: Income = { availableCents: 1200, pendingCents: 3000, months, activeMembers: 2, mrrCents: 3000, holdDays: 7 };
const member: MemberRow = { subscriptionId: 's1', userId: 'u1', displayName: 'Ana Pérez', email: 'ana@x.test', status: 'ACTIVE', source: 'PAYPAL', priceCents: 1500,
  currentPeriodEnd: '2026-11-14T00:00:00Z', cancelAtPeriodEnd: true, createdAt: '2026-10-14T00:00:00Z' };
const payment: MembershipPaymentRow = { id: 'p1', memberName: null, amountCents: 1500, status: 'REFUNDED', paidAt: '2026-10-14T00:00:00Z', refundedAt: '2026-10-15T00:00:00Z' };

function mockApi() {
  const urls: string[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    urls.push(url);
    if (url.includes('/members')) return Response.json({ content: [member], totalElements: 1, page: 0, size: 20 });
    if (url.includes('/payments')) return Response.json({ content: [payment], totalElements: 1, page: 0, size: 20 });
    return Response.json(income);
  });
  return urls;
}

describe('IncomeView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('shows balance, members and payments', async () => {
    mockApi();
    const { container } = render(<IncomeView initial={income} locale="es" />);
    expect(screen.getByText('Disponible')).toBeInTheDocument();
    expect(screen.getByText(/12,00/)).toBeInTheDocument();
    expect(screen.getByText('Disponible 7 días después de cada cobro')).toBeInTheDocument();
    const members = await screen.findByRole('table', { name: 'Miembros' });
    expect(within(members).getByText('Ana Pérez')).toBeInTheDocument();
    expect(within(members).getByText('No se renovará')).toBeInTheDocument();
    const payments = await screen.findByRole('table', { name: 'Pagos' });
    expect(within(payments).getByText('Reembolsado')).toBeInTheDocument();
    expect(within(payments).getByText('Miembro eliminado')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('filters members by status', async () => {
    const urls = mockApi();
    render(<IncomeView initial={income} locale="es" />);
    await screen.findByRole('table', { name: 'Miembros' });
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Vencida' }));
    await vi.waitFor(() => expect(urls.some((u) => u.includes('/members?page=0&size=20&status=EXPIRED'))).toBe(true));
  });
});
```

> Mismo patrón que `F/app/tenant/(app)/admin/users/[id]/user-detail.test.tsx:30-31` (`combobox` con el nombre de la etiqueta del `Field`, luego `option`).

- [ ] **Step 3: Ver que fallan**

Run: `cd frontend && pnpm test -- src/components/app/monthly-bars "src/app/tenant/(app)/admin/membership" "src/app/tenant/(app)/admin/income"`
Expected: FAIL (componentes inexistentes).

- [ ] **Step 4: Implementar**

`F/components/app/monthly-bars.tsx`:

```tsx
export interface MonthlyBarsDatum { key: string; label: string; value: number }

const BAR = 24;
const GAP = 10;
const H = 120;

/**
 * Barras mensuales en SVG con los tokens del tema (R14: no hay biblioteca de gráficos en el proyecto). Los valores negativos se pintan
 * como barra vacía; la tabla `sr-only` lleva los importes exactos para lectores de pantalla.
 */
export function MonthlyBars({ label, data, format, columns }: { label: string; data: MonthlyBarsDatum[]; format: (v: number) => string; columns: { month: string; value: string } }) {
  const max = Math.max(1, ...data.map((d) => d.value));
  const width = data.length * (BAR + GAP);
  return (
    <figure className="grid gap-4">
      <svg role="img" aria-label={label} viewBox={`0 0 ${width} ${H + 18}`} className="h-44 w-full">
        <line x1={0} x2={width} y1={H} y2={H} className="stroke-border-subtle" strokeWidth={1} />
        {data.map((d, i) => {
          const h = Math.round((Math.max(0, d.value) / max) * (H - 4));
          return (
            <rect key={d.key} data-bar x={i * (BAR + GAP) + GAP / 2} y={H - h} width={BAR} height={h} rx={3} className="fill-accent">
              <title>{`${d.label}: ${format(d.value)}`}</title>
            </rect>
          );
        })}
        {data.map((d, i) => (
          <text key={`label-${d.key}`} x={i * (BAR + GAP) + GAP / 2 + BAR / 2} y={H + 13} textAnchor="middle" className="fill-fg-muted text-[8px]" aria-hidden>{d.label}</text>
        ))}
      </svg>
      <table className="sr-only">
        <caption>{label}</caption>
        <thead><tr><th scope="col">{columns.month}</th><th scope="col">{columns.value}</th></tr></thead>
        <tbody>{data.map((d) => <tr key={d.key}><td>{d.label}</td><td>{format(d.value)}</td></tr>)}</tbody>
      </table>
    </figure>
  );
}
```

`F/app/tenant/(app)/admin/membership/offer-form.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import * as z from 'zod/mini';
import { Alert, Button, Card, Field, Input, Switch, Textarea, useToast } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import { useOffer, useUpdateOffer } from '@/lib/membership/hooks';
import { centsToInput, parseUsdToCents } from '@/lib/membership/money';
import type { OfferView } from '@/lib/membership/types';

const schema = z.object({
  enabled: z.boolean(),
  price: z.string().check(z.trim()),
  title: z.string().check(z.trim(), z.maxLength(80, 'tooLong')),
  benefits: z.string().check(z.maxLength(600, 'tooLong')),
}).check(z.refine((v) => parseUsdToCents(v.price) !== null, { path: ['price'], error: 'priceInvalid' }));

const defaults = (o: OfferView) => ({ enabled: o.enabled, price: centsToInput(o.priceCents), title: o.title ?? '', benefits: o.benefits ?? '' });

/** Oferta de la membresía (spec B §4.1, §5). Abrir la venta exige el plan Comunidad; un precio > 0 exige PayPal configurado. */
export function OfferForm({ initial, publicUrl }: { initial: OfferView; publicUrl: string }) {
  const t = useTranslations('admin.membership');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { data = initial } = useOffer(initial);
  const save = useUpdateOffer();
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: defaults(initial), fallbackError: te('network'),
    mutate: async (v) => {
      try {
        const saved = await save.mutateAsync({ enabled: v.enabled, priceCents: parseUsdToCents(v.price) ?? 0, title: v.title || null, benefits: v.benefits.trim() || null });
        form.reset(defaults(saved));
      } catch (e) {
        if (isApiError(e) && e.code === 'MEMBERSHIP_NOT_IN_PLAN') throw new ApiError(e.status, e.code, t('notInPlan'));
        if (isApiError(e) && e.code === 'PAYPAL_NOT_CONFIGURED') throw new ApiError(e.status, e.code, t('paypalNotConfigured'));
        throw e;
      }
    },
    onSuccess: () => toast({ title: t('saved'), tone: 'success' }),
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const msg = (m?: string) => (m === 'tooLong' ? t('tooLong') : m === 'priceInvalid' ? t('priceInvalid') : m);
  return (
    <div className="grid gap-7">
      {!data.sellingEnabled ? (
        <Alert tone="warning" title={t('needsCommunityTitle')} action={<Link href="/admin/billing">{t('seePlans')}</Link>}>{t('needsCommunity')}</Alert>
      ) : null}
      {data.sellingEnabled && !data.paypalConfigured ? <Alert tone="info">{t('paypalNotConfigured')}</Alert> : null}
      {data.enabled && data.sellingEnabled ? <Alert tone="success" title={t('openTitle')}>{t('openBody', { url: publicUrl })}</Alert> : null}
      <Card>
        <form onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Switch id="offer-enabled" checked={watch('enabled')} onCheckedChange={(v) => setValue('enabled', v, { shouldDirty: true })} label={t('enabled')} />
          <Field htmlFor="offer-price" label={t('price')} help={t('priceHelp')} error={msg(errors.price?.message)}>
            <Input id="offer-price" inputMode="decimal" autoComplete="off" {...register('price')} />
          </Field>
          <Field htmlFor="offer-title" label={t('titleLabel')} help={t('titleHelp')} error={msg(errors.title?.message)}>
            <Input id="offer-title" maxLength={80} {...register('title')} />
          </Field>
          <Field htmlFor="offer-benefits" label={t('benefits')} help={t('benefitsHelp')} error={msg(errors.benefits?.message)}>
            <Textarea id="offer-benefits" rows={5} maxLength={600} {...register('benefits')} />
          </Field>
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </Card>
    </div>
  );
}
```

`F/app/tenant/(app)/admin/membership/lazy-offer-form.tsx`:

```tsx
'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** El formulario arrastra react-hook-form y zod: chunk aparte para que la ruta quede bajo el presupuesto. */
export const LazyOfferForm = dynamic(() => import('./offer-form').then((m) => m.OfferForm), {
  loading: () => <div aria-hidden className="grid gap-7"><Skeleton variant="rect" className="h-24" /><Skeleton variant="rect" className="h-80" /></div>,
});
```

`F/app/tenant/(app)/admin/membership/page.tsx`:

```tsx
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import type { OfferView } from '@/lib/membership/types';
import { tenantRequest } from '@/lib/tenant/request';
import { LazyOfferForm } from './lazy-offer-form';

export default async function MembershipAdminPage() {
  const t = await getTranslations('admin.membership');
  const { data } = await requireCapability('/admin/membership', 'membership:manage', (access) => serverApi<OfferView>('/api/tenant/membership/offer', access));
  const { host } = await tenantRequest();
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyOfferForm initial={data} publicUrl={`https://${host}/unirse`} />
    </>
  );
}
```

`F/app/tenant/(app)/admin/income/income-view.tsx`:

```tsx
'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { MonthlyBars } from '@/components/app/monthly-bars';
import { Badge, Card, CardDescription, CardHeader, CardTitle, Field, Pagination, Select, Stat, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import { formatUsd } from '@/lib/billing/money';
import { useIncome, useMembers, useMembershipPayments } from '@/lib/membership/hooks';
import type { IncomeView as Income, MemberStatus } from '@/lib/membership/types';

const STATUSES: MemberStatus[] = ['ACTIVE', 'PAST_DUE', 'PENDING', 'CANCELLED', 'EXPIRED'];
const TONE: Record<MemberStatus, 'success' | 'warning' | 'neutral'> = { ACTIVE: 'success', PAST_DUE: 'warning', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral' };
const SIZE = 20;

/** Panel de ingresos (spec B §4.5, §5): saldo disponible y retenido, meses, miembros y pagos. */
export function IncomeView({ initial, locale }: { initial: Income; locale: string }) {
  const t = useTranslations('admin.income');
  const tm = useTranslations('membership');
  const tc = useTranslations('common');
  const format = useFormatter();
  const { data = initial } = useIncome(initial);
  const [status, setStatus] = useState<MemberStatus | 'ALL'>('ALL');
  const [memberPage, setMemberPage] = useState(0);
  const [paymentPage, setPaymentPage] = useState(0);
  const members = useMembers({ page: memberPage, size: SIZE, status: status === 'ALL' ? null : status });
  const payments = useMembershipPayments({ page: paymentPage, size: SIZE });
  const money = (cents: number) => formatUsd(cents, locale);
  const date = (iso: string | null) => (iso ? format.dateTime(new Date(iso), { dateStyle: 'medium' }) : '—');
  const monthLabel = (key: string) => format.dateTime(new Date(`${key}-01T00:00:00Z`), { month: 'short', timeZone: 'UTC' });
  const pager = { previous: tc('previous'), next: tc('next'), status: (from: number, to: number, total: number) => tc('paginationStatus', { from, to, total }) };
  return (
    <div className="grid gap-8">
      <div className="grid gap-6 sm:grid-cols-2 xl:grid-cols-4">
        <Stat label={t('available')} value={money(data.availableCents)} />
        <Stat label={t('pending')} value={money(data.pendingCents)} delta={t('holdDays', { days: data.holdDays })} />
        <Stat label={t('activeMembers')} value={data.activeMembers} />
        <Stat label={t('mrr')} value={money(data.mrrCents)} />
      </div>
      <Card>
        <CardHeader><CardTitle>{t('monthsTitle')}</CardTitle><CardDescription>{t('monthsDescription')}</CardDescription></CardHeader>
        <MonthlyBars label={t('monthsTitle')} format={money} columns={{ month: t('colMonth'), value: t('colNet') }}
          data={data.months.map((m) => ({ key: m.month, label: monthLabel(m.month), value: m.grossCents - m.refundsCents }))} />
      </Card>
      <Card>
        <CardHeader><CardTitle id="income-members">{t('membersTitle')}</CardTitle></CardHeader>
        <Field htmlFor="income-status" label={t('filterStatus')} className="mb-6 max-w-xs">
          <Select id="income-status" value={status} onValueChange={(v) => { setStatus(v as MemberStatus | 'ALL'); setMemberPage(0); }}
            options={[{ value: 'ALL', label: t('allStatuses') }, ...STATUSES.map((s) => ({ value: s, label: tm(`status.${s}`) }))]} />
        </Field>
        <Table aria-labelledby="income-members">
          <TableHeader><TableRow>
            <TableHead>{t('colMember')}</TableHead><TableHead>{t('colEmail')}</TableHead><TableHead>{t('colStatus')}</TableHead>
            <TableHead>{t('colSource')}</TableHead><TableHead>{t('colPrice')}</TableHead><TableHead>{t('colUntil')}</TableHead><TableHead>{t('colSince')}</TableHead>
          </TableRow></TableHeader>
          <TableBody>
            {(members.data?.content ?? []).length === 0 ? <TableEmpty colSpan={7}>{t('noMembers')}</TableEmpty> : members.data!.content.map((m) => (
              <TableRow key={m.subscriptionId}>
                <TableCell>{m.displayName ?? t('unknownMember')}</TableCell>
                <TableCell>{m.email ?? '—'}</TableCell>
                <TableCell><Badge tone={TONE[m.status]}>{tm(`status.${m.status}`)}</Badge></TableCell>
                <TableCell>{tm(`source.${m.source}`)}</TableCell>
                <TableCell>{m.priceCents === 0 ? tm('join.free') : money(m.priceCents)}</TableCell>
                <TableCell>{date(m.currentPeriodEnd)}{m.cancelAtPeriodEnd ? <span className="block text-xs text-fg-muted">{t('cancelling')}</span> : null}</TableCell>
                <TableCell>{date(m.createdAt)}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
        {members.data && members.data.totalElements > SIZE ? <Pagination page={memberPage} size={SIZE} total={members.data.totalElements} onPageChange={setMemberPage} labels={pager} /> : null}
      </Card>
      <Card>
        <CardHeader><CardTitle id="income-payments">{t('paymentsTitle')}</CardTitle></CardHeader>
        <Table aria-labelledby="income-payments">
          <TableHeader><TableRow>
            <TableHead>{t('colDate')}</TableHead><TableHead>{t('colMember')}</TableHead><TableHead>{t('colAmount')}</TableHead><TableHead>{t('colStatus')}</TableHead>
          </TableRow></TableHeader>
          <TableBody>
            {(payments.data?.content ?? []).length === 0 ? <TableEmpty colSpan={4}>{t('noPayments')}</TableEmpty> : payments.data!.content.map((p) => (
              <TableRow key={p.id}>
                <TableCell>{date(p.paidAt)}</TableCell>
                <TableCell>{p.memberName ?? t('unknownMember')}</TableCell>
                <TableCell>{money(p.amountCents)}</TableCell>
                <TableCell><Badge tone={p.status === 'COMPLETED' ? 'success' : 'neutral'}>{t(`payment${p.status}`)}</Badge></TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
        {payments.data && payments.data.totalElements > SIZE ? <Pagination page={paymentPage} size={SIZE} total={payments.data.totalElements} onPageChange={setPaymentPage} labels={pager} /> : null}
      </Card>
    </div>
  );
}
```

`F/app/tenant/(app)/admin/income/lazy-income-view.tsx`:

```tsx
'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

export const LazyIncomeView = dynamic(() => import('./income-view').then((m) => m.IncomeView), {
  loading: () => <div aria-hidden className="grid gap-8"><Skeleton variant="rect" className="h-28" /><Skeleton variant="rect" className="h-56" /><Skeleton variant="rect" className="h-64" /></div>,
});
```

`F/app/tenant/(app)/admin/income/page.tsx`:

```tsx
import { getLocale, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import type { IncomeView } from '@/lib/membership/types';
import { LazyIncomeView } from './lazy-income-view';

export default async function IncomePage() {
  const t = await getTranslations('admin.income');
  const locale = await getLocale();
  const { data } = await requireCapability('/admin/income', 'membership:manage', (access) => serverApi<IncomeView>('/api/tenant/membership/income', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyIncomeView initial={data} locale={locale} />
    </>
  );
}
```

`F/components/app/tenant-shell.tsx`: añadir `UserPlus, Wallet` al import de `lucide-react` y, tras la línea de `billing:manage`:

```tsx
  if (can(me, 'membership:manage')) institution.push({ href: '/admin/membership', label: t('membership'), icon: UserPlus }, { href: '/admin/income', label: t('income'), icon: Wallet });
```

> `Table` reenvía sus props (incluido `aria-labelledby`) al `<table>` interno: las pruebas encuentran las tablas por su nombre.

- [ ] **Step 5: Ejecutar**

Run: `cd frontend && pnpm test -- src/components/app "src/app/tenant/(app)/admin/membership" "src/app/tenant/(app)/admin/income" src/lib/i18n && pnpm typecheck && pnpm lint`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/app/monthly-bars.tsx frontend/src/components/app/monthly-bars.test.tsx frontend/src/components/app/tenant-shell.tsx "frontend/src/app/tenant/(app)/admin/membership" "frontend/src/app/tenant/(app)/admin/income" frontend/messages
git commit -m "feat(frontend): administración de la membresía y panel de ingresos con barras mensuales accesibles

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 15: Frontend: «Mi membresía» del miembro

**Files:**
- Create: `F/app/tenant/(app)/profile/membership/{page,my-membership,my-membership.test}.tsx`
- Modify: `F/app/tenant/(app)/profile/page.tsx` (enlace), `frontend/messages/{es,en}.json` (`membership.me`, `profile.membershipLink`)

**Interfaces:**
- Consumes: `useMyMembership`, `useCancelMembership`, `formatUsd`, `requireSession`, `serverApi`, `AlertDialog`/`AlertDialogContent`, `Badge`, `KeyValue`, `Card`.
- Produces: `MyMembershipView({ initial, locale })`; ruta `/profile/membership` (cualquier usuario con sesión; protegida por el proxy como `/profile`).

- [ ] **Step 1: Textos**

`frontend/messages/es.json`: en `profile` añadir `"membershipLink": "Mi membresía"`; en `membership` añadir:

```json
    "me": {
      "title": "Mi membresía",
      "description": "El estado de tu membresía en la institución y su renovación.",
      "status": "Estado",
      "price": "Precio",
      "perMonth": "{price} al mes",
      "free": "Gratuita",
      "nextCharge": "Próximo cobro",
      "endsOn": "Termina el",
      "none": "No tienes una membresía activa.",
      "joinCta": "Unirme",
      "notOffered": "Esta institución no ofrece membresías por ahora.",
      "pending": "Tu alta está esperando la confirmación de PayPal. Si cerraste PayPal sin aprobar, vuelve a la página de inscripción para retomarla.",
      "resume": "Retomar mi alta",
      "pastDue": "PayPal no pudo cobrar la renovación. Revisa tu método de pago en PayPal: conservas el acceso unos días.",
      "cancelling": "No se renovará: conservas el acceso hasta la fecha de fin.",
      "cancel": "Cancelar la renovación",
      "cancelFree": "Darme de baja",
      "cancelTitle": "¿Cancelar la renovación?",
      "cancelBody": "No se te volverá a cobrar. Conservas el acceso hasta el {date}; después tus cursos quedarán suspendidos y tu progreso se conservará.",
      "cancelFreeBody": "Perderás el acceso a los cursos ahora mismo. Tu progreso se conserva y puedes volver a unirte cuando quieras.",
      "cancelConfirm": "Sí, cancelar",
      "cancelled": "Renovación cancelada"
    },
```

`frontend/messages/en.json`: `profile.membershipLink` = `"My membership"` y en `membership`:

```json
    "me": {
      "title": "My membership",
      "description": "The status of your membership at the institution and its renewal.",
      "status": "Status",
      "price": "Price",
      "perMonth": "{price} per month",
      "free": "Free",
      "nextCharge": "Next charge",
      "endsOn": "Ends on",
      "none": "You do not have an active membership.",
      "joinCta": "Join",
      "notOffered": "This institution does not offer memberships right now.",
      "pending": "Your sign-up is waiting for PayPal's confirmation. If you closed PayPal without approving, go back to the sign-up page to resume it.",
      "resume": "Resume my sign-up",
      "pastDue": "PayPal could not charge the renewal. Check your payment method in PayPal: you keep access for a few days.",
      "cancelling": "It will not renew: you keep access until the end date.",
      "cancel": "Cancel renewal",
      "cancelFree": "Leave",
      "cancelTitle": "Cancel the renewal?",
      "cancelBody": "You will not be charged again. You keep access until {date}; after that your courses will be suspended and your progress kept.",
      "cancelFreeBody": "You will lose access to the courses right away. Your progress is kept and you can join again anytime.",
      "cancelConfirm": "Yes, cancel",
      "cancelled": "Renewal cancelled"
    },
```

- [ ] **Step 2: Prueba**

`F/app/tenant/(app)/profile/membership/my-membership.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { MemberView, MyMembership } from '@/lib/membership/types';
import { MyMembershipView } from './my-membership';

const offer = { enabled: true, priceCents: 1500, title: 'Comunidad', benefits: null, courses: [] };
const sub = (over: Partial<MemberView> = {}): MemberView => ({ id: 's1', status: 'ACTIVE', source: 'PAYPAL', priceCents: 1500, currentPeriodEnd: '2026-11-14T00:00:00Z', cancelAtPeriodEnd: false, ...over });
const mine = (subscription: MemberView | null, enabled = true): MyMembership => ({ offer: { ...offer, enabled }, subscription });

describe('MyMembershipView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('shows an active paid membership and cancels its renewal', async () => {
    let cancelled = false;   // el backend recuerda la baja: la relectura tras invalidar ya la trae
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => {
      if (String(url).endsWith('/me/cancel')) cancelled = true;
      return Response.json(mine(sub({ cancelAtPeriodEnd: cancelled })));
    });
    const { container } = render(<MyMembershipView initial={mine(sub())} locale="es" />);
    expect(screen.getByText('Activa')).toBeInTheDocument();
    expect(screen.getByText(/15,00/)).toBeInTheDocument();
    expect(screen.getByText('Próximo cobro')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar la renovación' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Sí, cancelar' }));
    expect(await screen.findByText('No se renovará: conservas el acceso hasta la fecha de fin.')).toBeInTheDocument();
    expect(spy.mock.calls.some(([u, init]) => String(u) === '/bff/tenant/membership/me/cancel' && init?.method === 'POST')).toBe(true);
  });

  it('without a membership invites to join when the sale is open', () => {
    render(<MyMembershipView initial={mine(null)} locale="es" />);
    expect(screen.getByText('No tienes una membresía activa.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Unirme' })).toHaveAttribute('href', '/unirse');
  });

  it('an expired membership with the sale closed just says so', () => {
    render(<MyMembershipView initial={mine(sub({ status: 'EXPIRED' }), false)} locale="es" />);
    expect(screen.getByText('Esta institución no ofrece membresías por ahora.')).toBeInTheDocument();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('a pending sign-up offers to resume it and a past-due one warns', () => {
    const { unmount } = render(<MyMembershipView initial={mine(sub({ status: 'PENDING', currentPeriodEnd: null }))} locale="es" />);
    expect(screen.getByRole('link', { name: 'Retomar mi alta' })).toHaveAttribute('href', '/unirse');
    unmount();
    render(<MyMembershipView initial={mine(sub({ status: 'PAST_DUE' }))} locale="es" />);
    expect(screen.getByText(/PayPal no pudo cobrar la renovación/)).toBeInTheDocument();
  });
});
```

- [ ] **Step 3: Ver que falla**

Run: `cd frontend && pnpm test -- "src/app/tenant/(app)/profile/membership"`
Expected: FAIL (componente inexistente).

- [ ] **Step 4: Implementar**

`F/app/tenant/(app)/profile/membership/my-membership.tsx`:

```tsx
'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, KeyValue, useToast } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { formatUsd } from '@/lib/billing/money';
import { useCancelMembership, useMyMembership } from '@/lib/membership/hooks';
import type { MemberStatus, MyMembership } from '@/lib/membership/types';

const TONE: Record<MemberStatus, 'success' | 'warning' | 'neutral'> = { ACTIVE: 'success', PAST_DUE: 'warning', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral' };

/** «Mi membresía» (spec B §5): estado, precio, próximo cobro o fin, y cancelar al fin del periodo. */
export function MyMembershipView({ initial, locale }: { initial: MyMembership; locale: string }) {
  const t = useTranslations('membership.me');
  const tm = useTranslations('membership');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const format = useFormatter();
  const { toast } = useToast();
  const { data = initial } = useMyMembership(initial);
  const cancel = useCancelMembership();
  const [confirming, setConfirming] = useState(false);
  const s = data.subscription;
  const open = s !== null && (s.status === 'ACTIVE' || s.status === 'PAST_DUE' || s.status === 'PENDING');

  if (!open) {
    return data.offer.enabled
      ? <Card><div className="flex flex-wrap items-center justify-between gap-6"><p className="text-sm text-fg-default">{t('none')}</p><Link href="/unirse" variant="button">{t('joinCta')}</Link></div></Card>
      : <Alert tone="info">{t('notOffered')}</Alert>;
  }

  const date = (iso: string | null) => (iso ? format.dateTime(new Date(iso), { dateStyle: 'long' }) : '—');
  const free = s.source !== 'PAYPAL';
  const price = s.priceCents === 0 ? t('free') : t('perMonth', { price: formatUsd(s.priceCents, locale) });
  const items = [
    { label: t('status'), value: <Badge tone={TONE[s.status]}>{tm(`status.${s.status}`)}</Badge> },
    { label: t('price'), value: price },
    ...(s.currentPeriodEnd ? [{ label: s.cancelAtPeriodEnd ? t('endsOn') : t('nextCharge'), value: date(s.currentPeriodEnd) }] : []),
  ];
  const confirm = async () => {
    await cancel.mutateAsync();
    setConfirming(false);
    toast({ title: t('cancelled'), tone: 'success' });
  };
  return (
    <div className="grid gap-7">
      {s.status === 'PENDING' ? <Alert tone="info" action={<Link href="/unirse">{t('resume')}</Link>}>{t('pending')}</Alert> : null}
      {s.status === 'PAST_DUE' ? <Alert tone="warning">{t('pastDue')}</Alert> : null}
      {s.cancelAtPeriodEnd ? <Alert tone="info">{t('cancelling')}</Alert> : null}
      <Card>
        <KeyValue columns={2} items={items} />
        {s.status !== 'PENDING' && !s.cancelAtPeriodEnd ? (
          <div className="mt-8"><Button variant="secondary" onClick={() => setConfirming(true)}>{free ? t('cancelFree') : t('cancel')}</Button></div>
        ) : null}
      </Card>
      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        {confirming ? (
          <AlertDialogContent tone="danger" title={t('cancelTitle')} description={free ? t('cancelFreeBody') : t('cancelBody', { date: date(s.currentPeriodEnd) })}
            confirmLabel={t('cancelConfirm')} cancelLabel={tc('cancel')} onConfirm={confirm} onError={() => toast({ title: te('generic'), tone: 'danger' })} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
```

`F/app/tenant/(app)/profile/membership/page.tsx`:

```tsx
import { getLocale, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApi } from '@/lib/auth/server';
import type { MyMembership } from '@/lib/membership/types';
import { MyMembershipView } from './my-membership';

export default async function MyMembershipPage() {
  const t = await getTranslations('membership.me');
  const locale = await getLocale();
  const { data } = await requireSession('/profile/membership', (access) => serverApi<MyMembership>('/api/tenant/membership/me', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <MyMembershipView initial={data} locale={locale} />
    </>
  );
}
```

`F/app/tenant/(app)/profile/page.tsx`: tras `<Link href="/profile/notifications">{tn('preferencesLink')}</Link>` añadir `<Link href="/profile/membership">{t('membershipLink')}</Link>`.

> `KeyValue` admite `value: ReactNode` (`components/ui/key-value.tsx:4`), así que el `Badge` va dentro.

- [ ] **Step 5: Ejecutar**

Run: `cd frontend && pnpm test -- "src/app/tenant/(app)/profile" src/lib/i18n && pnpm typecheck`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add "frontend/src/app/tenant/(app)/profile" frontend/messages
git commit -m "feat(frontend): Mi membresía con estado, próximo cobro y cancelación al fin del periodo

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 16: Portal: días de retención en los ajustes de cobros

**Files:**
- Modify: `F/lib/api/types.ts:195` (`BillingSettingsView.holdDays`), `F/app/platform/console/billing/plans/plans-view.tsx:232-305`, `F/app/platform/console/billing/plans/plans-view.test.tsx:17` (fixture), `frontend/messages/{es,en}.json` (`platformBilling.holdDays`, `platformBilling.holdDaysHelp`)

**Interfaces:**
- Consumes: `GET/PUT /api/platform/billing/settings` con `holdDays` (Tarea 2).
- Produces: campo «Días de retención» (0–30) en `SettingsCard`; solo viaja si cambió.

- [ ] **Step 1: Prueba**

En `plans-view.test.tsx` la fixture pasa a `const settings: BillingSettingsView = { annualDiscountPct: 15, graceDays: 7, salesContactUrl: 'https://ventas.example.com', payoutFeePct: 5, holdDays: 7 };` y se añade, junto a `sends only the changed settings fields`:

```tsx
  it('sends only the changed hold days', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const hold = screen.getByLabelText(/Días de retención/);
    expect(hold).toHaveValue(7);
    await userEvent.clear(hold);
    await userEvent.type(hold, '3');
    await userEvent.click(within(hold.closest('form')!).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/settings', method: 'PUT', body: { holdDays: 3 } });
  });
```

Run: `cd frontend && pnpm test -- src/app/platform/console/billing/plans` → Expected: FAIL (sin campo).

- [ ] **Step 2: Implementar**

`F/lib/api/types.ts:195`: `export interface BillingSettingsView { annualDiscountPct: number; graceDays: number; salesContactUrl: string | null; payoutFeePct: number; holdDays: number }`.

`plans-view.tsx`:
- `settingsSchema`: añadir `holdDays: z.string().check(z.trim()),` y en `.check(...)` `z.refine((v) => { const n = parseInteger(v.holdDays); return n !== null && n <= 30; }, { path: ['holdDays'], error: 'daysInvalid' }),`;
- `settingsDefaults`: añadir `holdDays: String(s.holdDays),`;
- en `mutate`: `const hold = parseInteger(v.holdDays) ?? settings.holdDays;` y `if (hold !== settings.holdDays) body.holdDays = hold;`;
- en el formulario, tras el campo de gracia:

```tsx
          <Field htmlFor="bs-hold" label={t('holdDays')} help={t('holdDaysHelp')} error={msg(errors.holdDays?.message)}>
            <Input id="bs-hold" type="number" inputMode="numeric" min={0} max={30} step={1} {...register('holdDays')} />
          </Field>
```

`messages/es.json`, en `platformBilling` junto a `graceDaysHelp`: `"holdDays": "Días de retención", "holdDaysHelp": "Días que tarda un cobro de membresía en quedar disponible para retirar (reembolsos y disputas). De 0 a 30."`; `en.json`: `"holdDays": "Hold days", "holdDaysHelp": "Days before a membership payment becomes available to withdraw (refunds and disputes). From 0 to 30."`.

- [ ] **Step 3: Ejecutar**

Run: `cd frontend && pnpm test -- src/app/platform/console/billing src/lib/i18n && pnpm typecheck`
Expected: PASS.

- [ ] **Step 4: Commit**

```bash
git add frontend/src/lib/api/types.ts frontend/src/app/platform/console/billing/plans frontend/messages
git commit -m "feat(frontend): días de retención de los cobros de membresía en los ajustes del portal

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

### Task 17: Humo por el BFF, despliegue §21, variables, guías, memoria y verificación final

**Files:**
- Create: `infra/smoke-membership.sh`
- Modify: `infra/smoke-billing.sh` (público y tenant por el BFF; resuelve la entrada del backlog), `infra/docker-compose.api.yml:51`, `infra/docker-compose.prod.yml:69`, `infra/.env.example:52`
- Modify: `docs/deploy.md` (§20.6 humo y nuevo `## 21`), `backend/README.md` (párrafo «Membresías»), `frontend/README.md` (rutas y `lib/membership`)
- Create: `memory/decisions/0066-membresias-spi-de-paypal-matricula-desde-enrollment-y-candado-de-sesion.md`
- Modify: `memory/decisions/0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor.md` (`estado: aceptada` y enlace al plan), `memory/decisions/README.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/tasks/backlog.md`, `memory/00-index.md`

- [ ] **Step 1: Humo de membresías (por el BFF de una institución)**

`infra/smoke-membership.sh` (`chmod +x`):

```bash
#!/usr/bin/env bash
# Comprobaciones de membresías (cobros B). Las rutas de institución se prueban por el BFF del host de la institución (el host api.
# no resuelve institución); el webhook, contra la API pública. Uso:
#   TENANT=https://<slug>.aulasvirtuales.cloud [API=https://api.aulasvirtuales.cloud] ./infra/smoke-membership.sh
set -euo pipefail
TENANT="${TENANT:?TENANT es obligatoria (https://<slug>.<dominio>)}"
API="${API:-}"
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }
need_code() { [[ -n "$2" && "$2" != 000 ]] || fail "$1: sin respuesta (error de red o de TLS)"; }
# Origin del propio host: el BFF exige mismo origen en las mutaciones (lib/security/csrf.ts)
post() { curl -s --max-time 20 -o /dev/null -w '%{http_code}' -X POST -H "Origin: $TENANT" -H 'Content-Type: application/json' -d "$2" "$TENANT$1" || true; }

body=$(curl -s --max-time 20 "$TENANT/bff/public/membership" || true)
[[ "$body" == *'"enabled"'* && "$body" == *'"priceCents"'* ]] || fail "public/membership no responde: $body"
if [[ "$body" == *'"enabled":true'* ]]; then ok "public/membership responde (venta abierta)"; else ok "public/membership responde (venta cerrada)"; fi

code=$(post /bff/public/membership/join '{}'); need_code "join vacío" "$code"
[[ "$code" == 422 ]] || fail "join con cuerpo vacío: HTTP $code (esperado 422)"
ok "join valida el cuerpo (422)"

code=$(post /bff/public/membership/confirm '{"token":"smoke-no-valido"}'); need_code "confirm" "$code"
[[ "$code" == 401 ]] || fail "confirm con token falso: HTTP $code (esperado 401)"
ok "confirm rechaza un token falso (401)"

for path in /bff/tenant/membership/offer /bff/tenant/membership/income /bff/tenant/membership/me; do
  code=$(curl -s --max-time 20 -o /dev/null -w '%{http_code}' "$TENANT$path" || true); need_code "$path" "$code"
  [[ "$code" == 401 ]] || fail "$path sin sesión: HTTP $code (esperado 401)"
done
ok "las rutas de institución exigen sesión (401)"

code=$(curl -s --max-time 20 -o /dev/null -w '%{http_code}' "$TENANT/unirse" || true); need_code "/unirse" "$code"
[[ "$code" == 200 ]] || fail "/unirse: HTTP $code"
ok "/unirse responde 200"

if [[ -n "$API" ]]; then
  code=$(curl -s --max-time 20 -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{"id":"WH-smoke-b","event_type":"X"}' "$API/api/webhooks/paypal" || true)
  need_code "webhook" "$code"
  [[ "$code" == 401 ]] || fail "webhook sin firma: HTTP $code (esperado 401)"
  ok "webhook sin firma responde 401"
fi
```

`infra/smoke-billing.sh`: añadir `TENANT="${TENANT:?TENANT es obligatoria (https://<slug>.<dominio>)}"` tras `API=…`; el comentario de uso pasa a `TENANT=https://<slug>.aulasvirtuales.cloud API=https://api.aulasvirtuales.cloud [ADMIN_API=…] [PLATFORM_TOKEN=…] ./infra/smoke-billing.sh`; y cambian solo las dos comprobaciones de institución: `curl -s "$API/api/public/plans"` → `curl -s "$TENANT/bff/public/plans"`, y `"$API/api/tenant/billing"` → `"$TENANT/bff/tenant/billing"` con la condición `[[ "$code" == 401 ]]` (por el BFF ya no hay 404 de host). El webhook y las comprobaciones de portal siguen contra `$API`/`$ADMIN_API`.

- [ ] **Step 2: Variables**

En `infra/docker-compose.api.yml` (servicio `app`, tras `APP_RATE_LIMIT_CHECKOUT_PER_MINUTE`) y en `infra/docker-compose.prod.yml` (mismo sitio):

```yaml
      # Alta pública de membresías (docs/deploy.md §24.2): por IP y minuto
      APP_RATE_LIMIT_MEMBERSHIP_JOIN_PER_MINUTE: ${APP_RATE_LIMIT_MEMBERSHIP_JOIN_PER_MINUTE:-5}
      APP_RATE_LIMIT_MEMBERSHIP_PUBLIC_PER_MINUTE: ${APP_RATE_LIMIT_MEMBERSHIP_PUBLIC_PER_MINUTE:-30}
```

En `infra/.env.example`, tras `APP_RATE_LIMIT_CHECKOUT_PER_MINUTE=10`:

```bash
# Membresías (cobros B): POST /api/public/membership/join, y /return y /confirm, por IP y minuto
APP_RATE_LIMIT_MEMBERSHIP_JOIN_PER_MINUTE=5
APP_RATE_LIMIT_MEMBERSHIP_PUBLIC_PER_MINUTE=30
```

- [ ] **Step 3: Despliegue**

`docs/deploy.md` §20.6: el comando de humo pasa a `TENANT=https://<slug>.aulasvirtuales.cloud API=https://api.aulasvirtuales.cloud ./infra/smoke-billing.sh` y se añade la frase «`public/plans` y `tenant/billing` se prueban por el BFF de una institución (el host `api.` no resuelve institución)».

Nuevo `## 21. Cobros: membresía de la institución, alta pública y libro mayor (módulo membership, V30)`, con estas secciones en este orden (mismo nivel de detalle que §20):

1. **Qué hace, spec y plan** (enlaces a la spec B y a este plan; rama `feat/cobros-b-membresias`). Migración aditiva `V30__membership.sql`: tres tablas **globales sin RLS a propósito** (`membership_offer`, `member_subscription`, `ledger_entry`), `billing_payment.kind` admite `MEMBERSHIP` y gana `member_subscription_id`, trigger de solo añadir en `ledger_entry`, `enrol_method` admite `MEMBERSHIP` (índice único por curso), `COMMUNITY` pasa a activo y capability `membership:manage` para los `admin`.
2. **21.1 Respaldo y prueba de V30 sobre una copia**, con las consultas:

   ```sql
   SELECT relname, relrowsecurity FROM pg_class WHERE relname IN ('membership_offer','member_subscription','ledger_entry');   -- las tres en false
   SELECT code, active FROM billing_plan WHERE code = 'COMMUNITY';                                                             -- active = true
   SELECT count(DISTINCT t.id) AS instituciones, count(DISTINCT rc.tenant_id) AS con_membership_manage
     FROM tenant t LEFT JOIN role_capability rc ON rc.tenant_id = t.id AND rc.capability_code = 'membership:manage';
   SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname IN ('enrol_method_type_check','billing_payment_kind_check');
   SELECT tgname FROM pg_trigger WHERE tgname = 'ledger_entry_no_update';
   ```
3. **21.2 Variables**: tabla con `APP_RATE_LIMIT_MEMBERSHIP_JOIN_PER_MINUTE` (5) y `APP_RATE_LIMIT_MEMBERSHIP_PUBLIC_PER_MINUTE` (30); límites que **no** se configuran: 30 altas por institución y hora (contadas en BD); una PENDING sin aprobar o sin confirmar se cierra a las 24 h y su cuenta PENDING desaparece. Ajuste del portal nuevo: `billing.hold_days` (0–30, 7) en `/console/billing/plans`.
4. **21.3 Reconstruir y desplegar**: `app` ×2 y `platform-app` (Flyway aplica V30), Workers público y admin. El barrido de membresías corre dentro del repaso de cobros (mismo candado de sesión: datasource directo, ver §20.3); el candado de sesión `membership:plan:<institución>` al crear el plan de PayPal tiene la misma exigencia.
5. **21.4 Prueba con sandbox**: en una institución de pruebas, dar el plan Comunidad (checkout de A o suscripción manual del portal); en `/admin/membership` fijar precio y abrir la venta; desde una ventana privada, `/unirse` con una cuenta *buyer* del sandbox; comprobar el retorno («¡Listo!»), el inicio de sesión, la matrícula en los cursos visibles, el pago en «Ingresos» (retenido 7 días) y que en `/console/billing/payments` NO aparece (R11). Probar también precio 0 con el correo de confirmación.
6. **21.5 Vigilancia la primera semana**: `paypal_event` con `error IS NOT NULL` (la nota `unknown subscription` sobre una suscripción de miembro indica un fallo de enrutado), `member_subscription` PENDING de más de 24 h (no debería haber), y `SELECT tenant_id, sum(amount_cents) FROM ledger_entry GROUP BY 1` frente a los pagos `MEMBERSHIP` de `billing_payment`.
7. **21.6 Comprobación**: `TENANT=https://<slug>.aulasvirtuales.cloud API=https://api.aulasvirtuales.cloud ./infra/smoke-membership.sh`.
8. **21.7 Reversión** (solo si no hay pagos de membresía reales): parar `app` y `platform-app` y, con el rol dueño y en una transacción, deshacer V30 en orden inverso: libro mayor (tabla y función del trigger), matrículas `MEMBERSHIP` (primero sus asignaciones de rol con origen `enrol`, luego las matrículas y los métodos, después el índice `enrol_method_one_membership` y el `CHECK` original de `enrol_method`), pagos `MEMBERSHIP` y la columna `member_subscription_id` con el `CHECK` original de `billing_payment`, las tablas `member_subscription` y `membership_offer`, `COMMUNITY` a inactivo, la capability `membership:manage` (y sus filas de `role_capability`) y la fila 28 de `flyway_schema_history`. Escribir las sentencias SQL exactas, en ese orden, en el documento (como §20.7).
9. **21.8 Límites conocidos**: reembolsos parciales múltiples (R10), visibilidad de categorías reparada por el repaso periódico (R7), cuentas anónimas PENDING durante 24 h, `MANUAL` reservado (R13).

`backend/README.md`, tras «Cobros (módulo billing)»: párrafo «Membresías (módulo `membership`)» con el modelo (oferta, `member_subscription`, libro mayor), la SPI `billing.PayPalSubscriptionHandler` (webhook, reembolsos y barrido), la matrícula `MEMBERSHIP` desde `enrollment`, `MembershipTestSupport` (hereda de `BillingTestSupport`: mismo contexto; ids de evento únicos) y el humo `../infra/smoke-membership.sh`.

`frontend/README.md`, en «Cobros», filas nuevas de la tabla de rutas: `/unirse`, `/unirse/retorno`, `/unirse/confirmar` (públicas), `/admin/membership` y `/admin/income` (`membership:manage`), `/profile/membership` (cualquier usuario con sesión); y una viñeta `src/lib/membership/` (api, hooks, keys, types, money, server).

- [ ] **Step 4: Suites completas**

Run (backend): `cd backend && ./mvnw -q verify` (o `./mvnw -q test -Dtest.external-db=jdbc:postgresql://localhost:5433/aulas` sobre una BD fresca) → `EXIT=0`; anotar el total y cualquier fallo preexistente (en A: `forum.V18MigrationTest`, dependiente del orden).
Run (frontend, Node 24): `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → verde y presupuesto OK; anotar los KB de `/unirse`, `/unirse/retorno`, `/unirse/confirmar`, `/admin/membership`, `/admin/income` y `/profile/membership` (todas ≤ 300 KB).

- [ ] **Step 5: Memoria (obsidian-markdown: wikilinks y properties `tipo`, `estado`, `fecha`, `tags`)**

- `memory/decisions/0066-membresias-spi-de-paypal-matricula-desde-enrollment-y-candado-de-sesion.md` (frontmatter `tipo: adr`, `estado: aceptada`, `fecha: <fecha de cierre>`, `tags: [decision, cobros, membresia, paypal, modulith]`): contexto (sin `event_publication`, `membership` no ve `billing.internal`, ciclo `enrollment ↔ membership`, HTTP fuera de transacciones), decisión (R1, R2, R3, R4, R5), alternativas descartadas (`@ApplicationModuleListener` con la tabla de publicaciones, `@NamedInterface` sobre `billing.internal.paypal`, `membership → enrollment`, candado de transacción con HTTP dentro), consecuencias; enlaces a [[0061-paypal-subscriptions-y-webhook]], [[0063-ciclo-de-vida-paypal-un-solo-plan-vivo-y-bajas-confirmadas]], [[0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor]].
- `0064-…`: `estado: aceptada` y una línea «Plan: `docs/superpowers/plans/2026-10-14-cobros-b-membresias-de-institucion.md`; desviaciones en [[0066-membresias-spi-de-paypal-matricula-desde-enrollment-y-candado-de-sesion]]».
- `memory/decisions/README.md`: actualizar la línea de 0064 (aceptada) y añadir la de 0066.
- `estado-actual.md` (campo `actualizado`): primera viñeta «**Cobros B implementado** (fecha, rama, commits, V30; pendiente de revisión final, fusión y despliegue §21)» con qué entra, totales de verificación, qué NO se probó (PayPal real), siguiente paso (revisión, §21 con sandbox, luego plan de C).
- `aprendizajes.md`: sección «Cobros B» con (1) sin `event_publication` no hay oyentes transaccionales: SPI síncrona para lo que necesita respuesta y `afterCommit` + `REQUIRES_NEW` para lo demás; (2) en `afterCommit` una transacción `REQUIRED` se une a la ya terminada: los avisos y oyentes que escriben deben abrir `REQUIRES_NEW` bajo la institución; (3) candado de sesión para serializar entre réplicas un trabajo con HTTP sin transacción; (4) `paypal_event` es global: ids de evento únicos en las pruebas; (5) lo que se haya visto en la ejecución real.
- `backlog.md`: «Cobros B: pendientes y diferidos» — reembolsos parciales múltiples (R10), evento de visibilidad de categoría (R7), niveles de membresía y anual (supuestos 2 y 6), cupones/prueba gratuita (supuesto 5), alta manual `MANUAL` (R13), aviso al miembro de cada cobro, C (retiros). Marcar como hecha la entrada de `infra/smoke-billing.sh` por el BFF.
- `00-index.md`: añadir el plan B junto a la spec B en la línea de Cobros.

- [ ] **Step 6: Commit**

```bash
git add infra docs/deploy.md backend/README.md frontend/README.md memory
git commit -m "docs(membership): despliegue §21, humo por el BFF, variables de límites, guías y memoria de cobros B

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>"
```

---

## Autorrevisión del plan (hecha al escribirlo)

**Cobertura de la spec:**

| Requisito de la spec B | Tarea |
|---|---|
| §1 éxito 1: el admin fija precio ≥ 0 y abre la venta | 5 (API), 14 (pantalla) |
| §1 éxito 2: `/unirse` → cuenta → PayPal → retorno → sesión con acceso a los cursos visibles | 8, 7, 9, 12 |
| §1 éxito 3: cobro mensual, gracia y suspensión sin perder progreso | 7 (PAST_DUE, barrido), 9 (SUSPENDED) |
| §1 éxito 4: cobrado, reembolsado o disputado en el libro mayor | 2 (despacho y reembolso), 3 (libro mayor), 7 (SALE en la misma transacción) |
| §1 éxito 5: saldo, ingresos por mes, miembros y pagos | 10, 14 |
| §1 éxito 6: sin `COMMUNITY` no se abre la venta | 5 (`MEMBERSHIP_NOT_IN_PLAN`), 8 (`MEMBERSHIP_CLOSED`) |
| §2 membresía mensual de toda la institución; una sola (supuestos 2 y 6) | 1 (`membership_offer` con PK por institución), 5 |
| §2 precio ≥ 0; 0 = gratuita con correo confirmado | 1 (CHECK), 4 (`AccountConfirmations`), 5, 8 (`confirm`) |
| §2 PayPal Subscriptions; plan por (institución, precio) perezoso; `custom_id = id`; enrutado por `paypal_subscription_id` | 2, 5, 7 |
| §2 asiento SALE por el bruto; comisión al retirar | 3, 7 |
| §2 método de matrícula `MEMBERSHIP` (patrón cohorte), sincronía al crear o hacer visible, suspensión al vencer | 1, 9; R3, R7 |
| §2 alta pública solo con venta abierta, límites por tasa e institución | 8 |
| §2 cuenta PENDING hasta la aprobación (precio > 0) o la confirmación (precio 0) | 4, 7, 8 |
| §2 `sellingEnabled`; los miembros existentes siguen al vencer la institución | 5, 8 (`aCommunityThatLosesItsPlanClosesJoinsButKeepsMembers`) |
| §2 reembolsos y disputas: asiento negativo, sin cancelar la membresía, saldo negativo posible | 2, 3, 7 |
| §2 retención `billing.hold_days` (7) | 1, 2, 3, 16 |
| §2 `COMMUNITY` activo y contratable con el checkout de A | 1 |
| §3 V30: tablas, índice único de abierta, ampliación de `billing_payment`, `ledger_entry` con `UNIQUE(payment_id, kind)`, CHECK de `enrol_method`, capability | 1; R9 |
| §3 libro mayor de solo añadir, saldo disponible y pendiente | 1 (trigger), 3 |
| §4 módulo `membership`, `billing` sin depender de él, API `Memberships`, `Ledger.balance`, `MembershipChanged` | 2, 3, 7; R1, R2 |
| §4.1 oferta GET/PUT con `membership:manage`; el cambio de precio solo afecta a los nuevos | 5 |
| §4.2 `GET /api/public/membership`, `join`, `return`, `confirm`, alta con sesión | 8 |
| §4.3 ciclo de vida (ACTIVE, PAST_DUE con gracia, EXPIRED, cancelación al fin del periodo), repaso sin transacción exterior con el candado de A, PENDING de 24 h cerrada junto con su cuenta | 7; R4, R12 |
| §4.4 `MembershipEnrollmentSync` idempotente, ordenado por id, reparado en el repaso, sin tocar MANUAL/SELF/COHORT | 9 |
| §4.5 `recordSale` en la misma transacción que el pago; income, payments y members paginados | 7, 10 |
| §5 público: `/unirse`, `/unirse/retorno` (30 s), bloque `membership`, `loginCard` con «Crear cuenta» (`registrationOpen`) | 12, 13 |
| §5 administrador: «Membresía» con aviso sin `COMMUNITY`, «Ingresos» con gráfico | 14; R14 |
| §5 miembro: «Mi membresía» | 15 |
| §5 i18n es/en con paridad; ≤ 300 KB por ruta | 11–16 (`messages.test.ts`), 17 (build) |
| §6 avisos al miembro y a los administradores | 6, 7; R16 |
| §7 seguridad: límites, mensaje uniforme, política de contraseña, sin `custom_id`, solo añadir, `tenant_id` del host o de la fila, HTTP fuera de transacciones, avisos tras el commit, orden de bloqueo | 2, 5, 7, 8 |
| §8 pruebas (flujo feliz, gracia, vencimiento, cursos nuevos o visibles, reembolso, idempotencia, sin COMMUNITY, precio 0, límites, RLS y modularidad, axe e i18n) | 1–16 |
| §9 supuestos 1–6 | 1/3 (retención 7), 1/5 (una sola), 8 (409 + R8), 1/5 (precio conservado), — (sin prueba ni cupones), 5 (solo mensual) |
| Despliegue y humo por el BFF (entrada del backlog) | 17 |

**Review Focus → pruebas:** 1 → `MemberLifecycleTest.concurrentReconciliationsActivateOnceAndWelcomeOnce`; 2 → `MemberLifecycleTest.saleCreatesOneMembershipPaymentAndOneHeldSaleEntryEvenIfRepeated` y `LedgerServiceTest.aSaleIsRecordedOncePerPaymentAndHeldForTheHoldDays`; 3 → `MemberLifecycleTest.webhooksAreRoutedByThePayPalIdNeverByCustomId`; 4 → `MemberLifecycleTest.anAbandonedPendingIsClosedLocallyWithoutCancellingAtPayPalAndItsAccountIsDeleted`, `aLateApprovalOfAClosedPendingIsCancelledAtPayPal`, `memberCancellationKeepsAccessUntilThePeriodEndAndIsOnlyMarkedAfterPayPalConfirms`, `aPayPalFailureCreatingTheSubscriptionLeavesNothingBehind`; 5 → `MembershipEnrollmentTest.endingTheMembershipSuspendsTheEnrollmentsKeepingThemAndRejoiningRestoresThem` y `aManualEnrollmentOfTheSameUserIsUntouched`; 6 → `MembershipJoinTest.aCommunityThatLosesItsPlanClosesJoinsButKeepsMembers`; 7 → `MembershipJoinTest.theInstitutionLimitIsCountedInTheDatabase`, `anExistingEmailIs409ButAPendingJoinWithTheSamePasswordResumes`, `anInvalidPasswordOrNameCreatesNothing`, `RateLimitFilterTest.publicMembershipEndpointsAreRateLimitedPerIp`; 8 → `LedgerServiceTest.amountsAreLongAndTheLedgerIsAppendOnly`, `refundsAreNegativeAvailableAtOnceAndMayLeaveTheBalanceNegative`, `MembershipSchemaTest.theLedgerIsAppendOnlyAndHasOneEntryPerPaymentAndKind`.

**Búsqueda de marcadores:** sin «TBD», «TODO», «similar a la Tarea N» ni pasos sin código. Las notas «>» señalan verificaciones contra el código existente (nombres de restricciones que genera Postgres, patrón de pruebas de `Select`, firmas ya comprobadas) o reglas de transacción, no trabajo sin especificar. La Tarea 17 fija el contenido de `docs/deploy.md` §24 por secciones con sus consultas; la prosa y las sentencias exactas de la reversión se redactan siguiendo §20.7.

**Consistencia de tipos:** `MemberSubscriptionStore.MemberSub` (14 campos) se usa igual en las Tareas 3, 6, 7, 8, 9 (vía `Memberships`) y 10; `MembershipOfferStore.Offer` (8) en 3, 5 y 8; `LedgerStore.Entry` (9) y `MonthTotal` (3) en 3 y 10; `PayPalSubscriptionHandler.Event/Sale/Reversal/Result` en 2 y 7; `PayPalGateway.RemoteSubscription` (6 campos, los de `PayPalClient.Subscription`) en 2, 7 y 8; `MembershipOfferService.OfferView` (6) y `PayPalPlan` (2) en 5, 7 (pruebas) y 8, con su espejo TS `OfferView` en 11 y 14; `MembershipJoinService.PublicView/PublicCourse/JoinResult` en 8 con los espejos `PublicMembership/PublicCourse/JoinResponse` en 11–13 y 15; `MembershipDtos.MemberView/MyMembership/ReturnResponse/IncomeView/MonthView/MemberRow/PaymentRow` en 8 y 10 con los espejos `MemberView/MyMembership/ReturnResponse/IncomeView/MonthIncome/MemberRow/MembershipPaymentRow` en 11; `RateLimitProperties` (9 componentes) en 8 y en `RateLimitFilterTest`; `BillingSettingsView` (5) en 2 y 16. Las firmas de `UserAccounts.createPending/deleteIfPending`, `AccountConfirmations.sendConfirmation/consumeConfirmation` y `Courses.visibleCourses` son idénticas en 4, 7, 8 y 9. Los nombres de capability (`membership:manage`), ajuste (`billing.hold_days`), errores (`MEMBERSHIP_CLOSED|EXISTS|NOT_IN_PLAN`) y tipos de aviso (`membership.*`) coinciden entre backend, mensajes y frontend.
