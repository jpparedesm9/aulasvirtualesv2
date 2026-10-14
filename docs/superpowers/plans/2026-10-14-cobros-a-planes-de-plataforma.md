# Cobros · Subproyecto A — Planes de plataforma, PayPal, tope de usuarios, IA y cupones · Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Las instituciones contratan un plan (gratis ≤5 usuarios, Básico, Estándar, Pro o Comunidad) pagado por PayPal con renovación automática; el plan limita cuántos usuarios se crean y enciende la IA; el superadmin configura PayPal, planes, descuento anual, gracia y cupones desde el portal.

**Architecture:** Nuevo módulo Spring Modulith `billing` con tablas globales sin RLS (V27), un cliente PayPal propio (`java.net.http.HttpClient`), un webhook verificado e idempotente en la app pública, conciliación al volver del checkout y en un repaso cada 6 h, y un derecho derivado (`Entitlements`) que consultan `identity` (vía la SPI `UserSlotGuard`), `auth` (`/me`) y `forum` (puerta de IA). Frontend: `/admin/billing` en la institución, cinco pantallas en el portal y precios reales en la landing.

**Tech Stack:** Spring Boot 4 + Spring Modulith 2.1 + JdbcClient + Flyway (backend); Next.js 16 + React 19 + TanStack Query + react-hook-form + zod/mini + next-intl + Vitest/axe (frontend); PayPal REST v1 (`/v1/billing/*`, `/v1/notifications/*`); Testcontainers Postgres 17 + `FakePayPal` (HttpServer local).

**Spec:** `docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md` (leer §1–§17; las enmiendas E1–E3 de §17 mandan sobre §3/§4/§5).

## Global Constraints

- Migración única `V27__billing_plans.sql`; tablas **globales, sin RLS ni GRANT**; `tenant_id … REFERENCES tenant(id) ON DELETE CASCADE` (E1). Ninguna tabla nueva entra en `RlsInvariantTest.EXPECTED`; todas las que llevan `tenant_id` se añaden a `excluded` de `BackupFlowTest` y a la exclusión de `RlsInvariantTest.tenantTables`.
- `billing` depende solo de `settings`, `tenancy`, `access`, `notification`, `identity` (solo `UserSlotGuard`), `shared`. `ModularityTest` debe seguir en verde en cada tarea.
- Dinero siempre en **centavos enteros**, moneda fija `USD`; precio anual = `Math.round(monthly * 12 * (100 - d) / 100.0)` con `d = billing.annual_discount_pct`.
- Semilla de planes con ids fijos: `FREE 00000000-0000-0000-0000-00000000b001` (5, 0), `BASIC …b002` (20, 2000), `STANDARD …b003` (50, 5000), `PRO …b004` (100, 10000), `COMMUNITY …b005` (NULL, 2000, `annual_allowed=false`, `active=false`).
- Ajustes nuevos (`SettingKeys`): `paypal.mode` (`sandbox|live`), `paypal.client_id`, `paypal.client_secret` (secreto), `paypal.webhook_id`, `paypal.product_id`, `billing.annual_discount_pct` (0–90, por defecto 15), `billing.grace_days` (0–30, 7), `billing.sales_contact_url`, `billing.payout_fee_pct` (0–50, 10).
- Propiedades: `app.billing.paypal.api-base-url` (vacío ⇒ por modo), `app.billing.public-api-base-url` (`PUBLIC_API_BASE_URL`, por defecto `https://api.${APP_BASE_DOMAIN}`), `app.billing.reconcile-delay` (`PT6H`), `app.billing.reconcile-initial-delay` (`PT5M`).
- Códigos de error nuevos en `ErrorCode`: `PLAN_LIMIT_REACHED` (409), `AI_NOT_IN_PLAN` (403), `PAYPAL_NOT_CONFIGURED` (503), `PAYPAL_ERROR` (502), `COUPON_INVALID` (422), `COUPON_NOT_APPLICABLE` (409), `BILLING_STATE` (409).
- Webhook: cuerpo ≤ 64 KB, 401 vacío ante firma inválida/ausente o PayPal sin configurar, **nunca** se registra cuerpo, cabeceras, tokens ni secretos. La institución se resuelve por `paypal_subscription_id`, jamás por `custom_id`.
- Frontend: i18n es/en en `frontend/messages/{es,en}.json`; presupuesto ≤ 300 KB por ruta (`pnpm build` lo comprueba); formularios en chunk `dynamic()`; WCAG 2.2 AA con `expectNoA11yViolations`.
- Commits en español con prefijo (`feat(billing): …`, `test(billing): …`, `docs: …`), terminados con `Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>`.
- Backend: `cd backend && ./mvnw -q test -Dtest=<Clase>` por tarea; `./mvnw -q verify` al final (Docker) o `-Dtest.external-db=jdbc:postgresql://localhost:5433/aulas`. Frontend: `pnpm test -- <ruta>`, `pnpm typecheck`, `pnpm lint`, `pnpm build`.

## Review Focus

1. **Dos altas simultáneas con un hueco libre** deben dejar exactamente `max_users` usuarios, nunca `max_users + 1` → prueba de concurrencia en la Tarea 3 (bloqueo asesor por institución).
2. **Webhook repetido por PayPal** (mismo `id`) tras un 500 nuestro debe reprocesarse una sola vez y nunca duplicar un pago → Tarea 7 (`processed_at` NULL se reintenta; `paypal_sale_id` único).
3. **Checkout durante un cupón o plan vigente** no debe cobrar dos veces: `start_time` = fin del periodo actual, y la subida aplica al instante sin cancelar el cupón antes de tiempo → Tarea 6.
4. **Cambio de precio por el superadmin** no debe reutilizar un plan de PayPal con el precio viejo → Tarea 5 (los ids de PayPal se anulan al cambiar precio o descuento).
5. **Institución que vence con más usuarios que el tope gratuito** debe seguir entrando sin perder a nadie y solo bloquear altas nuevas → Tarea 8 (`EXPIRED` ⇒ `FREE`, el conteo no borra ni suspende).

## Estructura de archivos

Backend (`B` = `backend/src/main/java/cloud/aulasvirtuales/lms`, `T` = `backend/src/test/java/cloud/aulasvirtuales/lms`):

| Archivo | Responsabilidad |
|---|---|
| `backend/src/main/resources/db/migration/V27__billing_plans.sql` | tablas, semilla, capability `billing:manage` |
| `B/billing/package-info.java` | módulo «Cobros» |
| `B/billing/{PlanKind,SubscriptionStatus,SubscriptionPeriod,SubscriptionSource}.java` | enums públicos |
| `B/billing/{Entitlement,Entitlements,SubscriptionChanged}.java` | API pública |
| `B/billing/internal/BillingPlanStore.java` | `billing_plan` (JdbcClient) |
| `B/billing/internal/SubscriptionStore.java` | `tenant_subscription` + conteo de usuarios |
| `B/billing/internal/PaymentStore.java` | `billing_payment` |
| `B/billing/internal/CouponStore.java` | `billing_coupon`, `billing_coupon_redemption` |
| `B/billing/internal/PayPalEventStore.java` | `paypal_event` |
| `B/billing/internal/BillingSettings.java` | lectura tipada de los ajustes `billing.*` |
| `B/billing/internal/EntitlementService.java` | implementa `Entitlements` (caché 30 s) |
| `B/billing/internal/UserSlotGuardImpl.java` | implementa `identity.UserSlotGuard` |
| `B/billing/internal/paypal/{PayPalProperties,PayPalConfig,PayPalConfigProvider,PayPalClient}.java` | cliente PayPal |
| `B/billing/internal/PlanCatalogService.java` | precios, planes PayPal perezosos, CRUD de planes |
| `B/billing/internal/SubscriptionService.java` | checkout, retorno, conciliación, cancelación, manual |
| `B/billing/internal/PayPalWebhookService.java` | verificación, idempotencia, despacho de eventos |
| `B/billing/internal/BillingNotifier.java` + `BillingNotificationTypes.java` | avisos |
| `B/billing/internal/BillingReconciler.java` | `@Scheduled` cada 6 h |
| `B/billing/internal/CouponService.java` | canje y administración |
| `B/billing/internal/web/{PublicPlansController,TenantBillingController,PayPalWebhookController,PlatformPayPalController,PlatformBillingController,BillingDtos}.java` | HTTP |
| `B/identity/UserSlotGuard.java` | SPI (E2) |
| `T/support/FakePayPal.java` | PayPal simulado |
| `T/billing/internal/BillingTestSupport.java` + `*Test.java` | pruebas |

Frontend (`F` = `frontend/src`):

| Archivo | Responsabilidad |
|---|---|
| `F/lib/billing/{types,api,keys,hooks}.ts` | contrato y cliente |
| `F/app/tenant/(app)/admin/billing/{page,billing-view,plan-grid,lazy-billing-view}.tsx` | «Plan y pagos» |
| `F/components/app/ai-plan-notice.tsx` | aviso de IA |
| `F/components/landing/pricing-section.tsx` + `F/lib/landing/plans.ts` | precios de la landing |
| `F/app/platform/console/settings/paypal/{page,paypal-form,lazy-paypal-form}.tsx` | PayPal |
| `F/app/platform/console/billing/{plans,subscriptions,subscriptions/[id],payments,coupons}/page.tsx` (+ vistas) | portal |

---

### Task 1: Migración V27, capability, códigos de error y ajustes

**Files:**
- Create: `backend/src/main/resources/db/migration/V27__billing_plans.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/access/Capabilities.java` (constante y `ALL`)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingKeys.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/SettingRegistry.java`
- Modify: `backend/src/main/resources/messages.properties`, `messages_en.properties` (claves `error.billing.*`)
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java:534-549` (excluidas) y `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java:46` (exclusión de `tenantTables`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/billing/BillingSchemaTest.java`

**Interfaces:**
- Produces: tablas de la spec §4 (con `ON DELETE CASCADE`), ids de semilla fijos, `Capabilities.BILLING_MANAGE = "billing:manage"`, `SettingKeys.PAYPAL_MODE|PAYPAL_CLIENT_ID|PAYPAL_CLIENT_SECRET|PAYPAL_WEBHOOK_ID|PAYPAL_PRODUCT_ID|BILLING_ANNUAL_DISCOUNT_PCT|BILLING_GRACE_DAYS|BILLING_SALES_CONTACT_URL|BILLING_PAYOUT_FEE_PCT` y listas `SettingKeys.PAYPAL`, `SettingKeys.BILLING`; `ErrorCode.PLAN_LIMIT_REACHED|AI_NOT_IN_PLAN|PAYPAL_NOT_CONFIGURED|PAYPAL_ERROR|COUPON_INVALID|COUPON_NOT_APPLICABLE|BILLING_STATE`.

- [ ] **Step 1: Escribir la prueba de esquema**

`backend/src/test/java/cloud/aulasvirtuales/lms/billing/BillingSchemaTest.java`:

```java
package cloud.aulasvirtuales.lms.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class BillingSchemaTest extends AbstractIntegrationTest {

    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;

    @Test
    void seedsFivePlansWithFixedIdsAndOnlyFourActive() {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        List<String> codes = jdbc.sql("SELECT code FROM billing_plan ORDER BY sort_order").query(String.class).list();
        assertThat(codes).containsExactly("FREE", "BASIC", "STANDARD", "PRO", "COMMUNITY");
        assertThat(jdbc.sql("SELECT count(*) FROM billing_plan WHERE active").query(Integer.class).single()).isEqualTo(4);
        assertThat(jdbc.sql("SELECT id FROM billing_plan WHERE code = 'FREE'").query(UUID.class).single())
                .isEqualTo(UUID.fromString("00000000-0000-0000-0000-00000000b001"));
        assertThat(jdbc.sql("SELECT monthly_price_cents FROM billing_plan WHERE code = 'COMMUNITY'").query(Integer.class).single()).isEqualTo(2000);
    }

    @Test
    void newTenantAdminHasBillingManageCapability() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("bsch");
        Integer n = JdbcClient.create(dataSource).sql("""
                SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id
                WHERE r.tenant_id = :t AND r.code = 'admin' AND rc.capability_code = 'billing:manage'""")
                .param("t", t.tenantId()).query(Integer.class).single();
        assertThat(n).isEqualTo(1);
    }

    @Test
    void billingSettingsValidateRanges() {
        UUID root = BunnyTestSettings.rootId(dataSource);
        settings.update(root, Map.of(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "20", SettingKeys.PAYPAL_MODE, "sandbox"));
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "20");
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "95")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate(SettingKeys.PAYPAL_MODE, "test")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate(SettingKeys.BILLING_SALES_CONTACT_URL, "http://x")).isInstanceOf(DomainException.class);
        settings.validate(SettingKeys.BILLING_SALES_CONTACT_URL, "mailto:ventas@aulasvirtuales.cloud");
        settings.clear(root, SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT);
        settings.clear(root, SettingKeys.PAYPAL_MODE);
    }
}
```

> El conteo de la capability lee `role_capability` con el rol de la app: si RLS lo deja en 0, envolver la consulta en `TenantContext.runAs(t.tenantId(), () -> …)`.

- [ ] **Step 2: Ejecutar y ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=BillingSchemaTest`
Expected: FAIL de compilación (`SettingKeys.BILLING_*` no existe).

- [ ] **Step 3: Escribir la migración**

`backend/src/main/resources/db/migration/V27__billing_plans.sql`:

```sql
-- Cobros, subproyecto A (spec docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md §4 y §17 E1).
-- Tablas GLOBALES (sin RLS): las lista el portal entre instituciones y son registros de dinero que no entran en el respaldo.
-- Sin GRANT: default privileges (como V9+). tenant_id con cascada como el resto del esquema (E1).

CREATE TABLE billing_plan (
  id                     uuid PRIMARY KEY,
  code                   text NOT NULL UNIQUE CHECK (code ~ '^[A-Z][A-Z0-9_]{1,31}$'),
  name                   text NOT NULL CHECK (length(name) BETWEEN 1 AND 80),
  kind                   text NOT NULL CHECK (kind IN ('FREE','TIERED','COMMUNITY')),
  max_users              int CHECK (max_users IS NULL OR max_users >= 1),
  monthly_price_cents    int NOT NULL CHECK (monthly_price_cents >= 0),
  annual_allowed         boolean NOT NULL DEFAULT true,
  active                 boolean NOT NULL DEFAULT true,
  sort_order             int NOT NULL DEFAULT 100,
  description            text CHECK (description IS NULL OR length(description) <= 500),
  paypal_plan_monthly_id text,
  paypal_plan_annual_id  text,
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CHECK (kind <> 'FREE' OR monthly_price_cents = 0),
  CHECK (kind <> 'COMMUNITY' OR max_users IS NULL)
);
CREATE UNIQUE INDEX billing_plan_single_free_idx ON billing_plan ((1)) WHERE kind = 'FREE';

INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, annual_allowed, active, sort_order, description) VALUES
  ('00000000-0000-0000-0000-00000000b001', 'FREE',      'Gratis',    'FREE',      5,    0,     true,  true,  10, 'Hasta 5 usuarios. Sin inteligencia artificial.'),
  ('00000000-0000-0000-0000-00000000b002', 'BASIC',     'Básico',    'TIERED',    20,   2000,  true,  true,  20, 'De 6 a 20 usuarios. Incluye IA.'),
  ('00000000-0000-0000-0000-00000000b003', 'STANDARD',  'Estándar',  'TIERED',    50,   5000,  true,  true,  30, 'De 21 a 50 usuarios. Incluye IA.'),
  ('00000000-0000-0000-0000-00000000b004', 'PRO',       'Pro',       'TIERED',    100,  10000, true,  true,  40, 'De 51 a 100 usuarios. Incluye IA.'),
  ('00000000-0000-0000-0000-00000000b005', 'COMMUNITY', 'Comunidad', 'COMMUNITY', NULL, 2000,  false, false, 50, 'Usuarios ilimitados. Tus miembros se inscriben solos desde la página pública.');

CREATE TABLE billing_coupon (
  id              uuid PRIMARY KEY,
  code            text NOT NULL UNIQUE CHECK (code ~ '^[A-Z0-9]{8,24}$'),
  plan_id         uuid NOT NULL REFERENCES billing_plan(id),
  period          text NOT NULL CHECK (period IN ('MONTHLY','ANNUAL')),
  discount_pct    int CHECK (discount_pct IS NULL OR discount_pct BETWEEN 1 AND 99),
  max_redemptions int NOT NULL DEFAULT 1 CHECK (max_redemptions >= 1),
  redeemed_count  int NOT NULL DEFAULT 0 CHECK (redeemed_count <= max_redemptions),
  expires_at      timestamptz,
  active          boolean NOT NULL DEFAULT true,
  note            text CHECK (note IS NULL OR length(note) <= 500),
  created_by      uuid NOT NULL REFERENCES platform_user(id),
  created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE tenant_subscription (
  id                     uuid PRIMARY KEY,
  tenant_id              uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  plan_id                uuid NOT NULL REFERENCES billing_plan(id),
  period                 text NOT NULL CHECK (period IN ('MONTHLY','ANNUAL')),
  source                 text NOT NULL CHECK (source IN ('PAYPAL','COUPON','MANUAL')),
  status                 text NOT NULL CHECK (status IN ('PENDING','ACTIVE','PAST_DUE','CANCELLED','EXPIRED')),
  paypal_subscription_id text UNIQUE,
  effective_from         timestamptz NOT NULL,
  current_period_start   timestamptz,
  current_period_end     timestamptz,
  cancel_at_period_end   boolean NOT NULL DEFAULT false,
  coupon_id              uuid REFERENCES billing_coupon(id),
  replaces_id            uuid REFERENCES tenant_subscription(id),
  expiring_notified_at   timestamptz,
  note                   text CHECK (note IS NULL OR length(note) <= 500),
  created_by             uuid,
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CHECK (source <> 'PAYPAL' OR paypal_subscription_id IS NOT NULL),
  CHECK (source <> 'COUPON' OR coupon_id IS NOT NULL)
);
CREATE INDEX tenant_subscription_tenant_idx ON tenant_subscription (tenant_id, status);
CREATE INDEX tenant_subscription_open_idx ON tenant_subscription (status, updated_at) WHERE status IN ('PENDING','ACTIVE','PAST_DUE');

CREATE TABLE billing_coupon_redemption (
  id              uuid PRIMARY KEY,
  coupon_id       uuid NOT NULL REFERENCES billing_coupon(id),
  tenant_id       uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  subscription_id uuid NOT NULL REFERENCES tenant_subscription(id) ON DELETE CASCADE,
  redeemed_by     uuid NOT NULL,
  redeemed_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (coupon_id, tenant_id)
);

CREATE TABLE billing_payment (
  id              uuid PRIMARY KEY,
  tenant_id       uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  subscription_id uuid REFERENCES tenant_subscription(id) ON DELETE SET NULL,
  kind            text NOT NULL CHECK (kind IN ('PLATFORM_PLAN')),
  amount_cents    int NOT NULL CHECK (amount_cents >= 0),
  currency        text NOT NULL DEFAULT 'USD' CHECK (currency = 'USD'),
  paypal_sale_id  text UNIQUE,
  status          text NOT NULL CHECK (status IN ('COMPLETED','REFUNDED')),
  paid_at         timestamptz NOT NULL,
  refunded_at     timestamptz,
  created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX billing_payment_tenant_idx ON billing_payment (tenant_id, paid_at DESC);
CREATE INDEX billing_payment_paid_idx ON billing_payment (paid_at DESC);

CREATE TABLE paypal_event (
  id            text PRIMARY KEY,
  event_type    text NOT NULL,
  resource_id   text,
  received_at   timestamptz NOT NULL DEFAULT now(),
  processed_at  timestamptz,
  error         text
);

-- ---------------------------------------------------------------- capability billing:manage (solo el rol admin)
INSERT INTO capability(code, component, risk) VALUES ('billing:manage', 'billing', 2);

-- Mismo bloque que V18: las migraciones corren con el dueño (SUPERUSER en producción), por eso cada consulta filtra por tenant_id.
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
      VALUES (gen_random_uuid(), t.id, r.id, 'billing:manage', sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
```

- [ ] **Step 4: Capability, códigos de error y ajustes**

En `Capabilities.java` añadir, junto a `BACKUP_MANAGE`, `public static final String BILLING_MANAGE = "billing:manage";` y `BILLING_MANAGE` al final de la lista `ALL`. (`DefaultRoles` no cambia: `admin` recibe `Capabilities.ALL` y ningún otro rol la tiene.)

En `ErrorCode.java`, antes de `INTERNAL_ERROR`:

```java
    PLAN_LIMIT_REACHED(HttpStatus.CONFLICT, "error.billing.plan-limit"),
    AI_NOT_IN_PLAN(HttpStatus.FORBIDDEN, "error.billing.ai-not-in-plan"),
    PAYPAL_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "error.billing.paypal-not-configured"),
    PAYPAL_ERROR(HttpStatus.BAD_GATEWAY, "error.billing.paypal"),
    COUPON_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.billing.coupon-invalid"),
    COUPON_NOT_APPLICABLE(HttpStatus.CONFLICT, "error.billing.coupon-not-applicable"),
    BILLING_STATE(HttpStatus.CONFLICT, "error.billing.state"),
```

`messages.properties` (traducir igual en `messages_en.properties`):

```properties
error.billing.plan-limit=El plan actual admite {0} usuarios y ya hay {1}. Cambie de plan para añadir más.
error.billing.ai-not-in-plan=La inteligencia artificial se activa con un plan de pago.
error.billing.paypal-not-configured=Los cobros aún no están configurados en la plataforma.
error.billing.paypal=PayPal no respondió correctamente. Inténtelo de nuevo en unos minutos.
error.billing.coupon-invalid=El cupón no es válido.
error.billing.coupon-not-applicable=El cupón no se puede canjear mientras haya un plan de pago vigente.
error.billing.state=La suscripción no admite esa operación en su estado actual.
```

`SettingKeys.java`, al final de la clase:

```java
    // ---- cobros (spec cobros A §4.1)
    public static final String PAYPAL_MODE = "paypal.mode";
    public static final String PAYPAL_CLIENT_ID = "paypal.client_id";
    public static final String PAYPAL_CLIENT_SECRET = "paypal.client_secret";
    public static final String PAYPAL_WEBHOOK_ID = "paypal.webhook_id";
    public static final String PAYPAL_PRODUCT_ID = "paypal.product_id";
    public static final List<String> PAYPAL = List.of(PAYPAL_MODE, PAYPAL_CLIENT_ID, PAYPAL_CLIENT_SECRET, PAYPAL_WEBHOOK_ID, PAYPAL_PRODUCT_ID);

    public static final String BILLING_ANNUAL_DISCOUNT_PCT = "billing.annual_discount_pct";
    public static final String BILLING_GRACE_DAYS = "billing.grace_days";
    public static final String BILLING_SALES_CONTACT_URL = "billing.sales_contact_url";
    public static final String BILLING_PAYOUT_FEE_PCT = "billing.payout_fee_pct";
    public static final List<String> BILLING = List.of(BILLING_ANNUAL_DISCOUNT_PCT, BILLING_GRACE_DAYS, BILLING_SALES_CONTACT_URL, BILLING_PAYOUT_FEE_PCT);
```

`SettingRegistry.java`: patrones nuevos `PAYPAL_CREDENTIAL = Pattern.compile("^[A-Za-z0-9_-]{20,128}$")`, `PAYPAL_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$")`, `WEBHOOK_ID = Pattern.compile("^[A-Z0-9]{10,32}$")`, y en `DEFINITIONS`:

```java
            def(SettingKeys.PAYPAL_MODE, false, v -> v.equals("sandbox") || v.equals("live") ? null : "modo no válido (sandbox o live)"),
            def(SettingKeys.PAYPAL_CLIENT_ID, false, v -> PAYPAL_CREDENTIAL.matcher(v).matches() ? null : "client id no válido"),
            def(SettingKeys.PAYPAL_CLIENT_SECRET, true, v -> PAYPAL_CREDENTIAL.matcher(v).matches() ? null : "client secret no válido"),
            def(SettingKeys.PAYPAL_WEBHOOK_ID, false, v -> WEBHOOK_ID.matcher(v).matches() ? null : "id de webhook no válido"),
            def(SettingKeys.PAYPAL_PRODUCT_ID, false, v -> PAYPAL_ID.matcher(v).matches() ? null : "id de producto no válido"),
            def(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, false, range(0, 90)),
            def(SettingKeys.BILLING_GRACE_DAYS, false, range(0, 30)),
            def(SettingKeys.BILLING_SALES_CONTACT_URL, false, SettingRegistry::contactUrl),
            def(SettingKeys.BILLING_PAYOUT_FEE_PCT, false, range(0, 50)),
```

más el validador:

```java
    /** https:// o mailto: (botón «Contactar ventas» de la landing). */
    private static String contactUrl(String v) {
        if (v.startsWith("mailto:")) return EMAIL.matcher(v.substring(7)).matches() ? null : "dirección de correo no válida";
        try {
            java.net.URI u = java.net.URI.create(v);
            return "https".equals(u.getScheme()) && u.getHost() != null ? null : "debe ser https:// o mailto:";
        } catch (IllegalArgumentException e) {
            return "URL no válida";
        }
    }
```

`BackupFlowTest.java`, dentro de `excluded`, antes de la línea de `notification`:

```java
                "tenant_subscription", "billing_payment", "billing_coupon_redemption", // cobros: registros de dinero globales, nunca se restauran (spec cobros A §2)
```

`RlsInvariantTest.java:46`: la exclusión pasa a `AND c.table_name NOT IN ('tenant_domain', 'ai_call', 'tenant_subscription', 'billing_payment', 'billing_coupon_redemption')  -- ai_call y cobros: tablas globales que lista el portal`.

- [ ] **Step 5: Ejecutar la prueba y las de invariantes**

Run: `cd backend && ./mvnw -q test -Dtest='BillingSchemaTest,RlsInvariantTest,BackupFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/resources/db/migration/V27__billing_plans.sql backend/src/main/java/cloud/aulasvirtuales/lms/access/Capabilities.java backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/java/cloud/aulasvirtuales/lms/settings backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/test/java/cloud/aulasvirtuales/lms/billing/BillingSchemaTest.java backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java backend/src/test/java/cloud/aulasvirtuales/lms/backup/internal/BackupFlowTest.java
git commit -m "feat(billing): migración V27 con planes, suscripciones, pagos, cupones y eventos de PayPal; capability billing:manage; ajustes de PayPal y cobros

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 2: Módulo `billing`: API pública, stores y derecho (`Entitlements`)

**Files:**
- Create: `B/billing/package-info.java`, `B/billing/PlanKind.java`, `B/billing/SubscriptionStatus.java`, `B/billing/SubscriptionPeriod.java`, `B/billing/SubscriptionSource.java`, `B/billing/Entitlement.java`, `B/billing/Entitlements.java`, `B/billing/SubscriptionChanged.java`
- Create: `B/billing/internal/BillingPlanStore.java`, `B/billing/internal/SubscriptionStore.java`, `B/billing/internal/BillingSettings.java`, `B/billing/internal/EntitlementService.java`
- Test: `T/billing/internal/EntitlementServiceTest.java`

**Interfaces:**
- Produces:
  - `record Entitlement(String planCode, PlanKind kind, Integer maxUsers, int usedUsers, boolean aiEnabled, boolean sellingEnabled, SubscriptionStatus status, Instant periodEnd, boolean cancelAtPeriodEnd)` con `unlimited()` y `hasFreeSlot()`.
  - `interface Entitlements { Entitlement current(UUID tenantId); Entitlement current(); void requireAi(); }`
  - `record SubscriptionChanged(UUID tenantId)` (evento Spring; quien cambia una suscripción lo publica).
  - `BillingPlanStore.Plan(UUID id, String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, boolean annualAllowed, boolean active, int sortOrder, String description, String paypalPlanMonthlyId, String paypalPlanAnnualId)`; métodos `all()`, `byCode(String)`, `byId(UUID)`, `free()`, `insert(Plan)`, `update(Plan, boolean priceChanged)`, `setPayPalPlanId(UUID, boolean annual, String)`, `clearAnnualPayPalIds()`, `lock(UUID)`.
  - `SubscriptionStore.Sub(UUID id, UUID tenantId, UUID planId, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status, String paypalSubscriptionId, Instant effectiveFrom, Instant currentPeriodStart, Instant currentPeriodEnd, boolean cancelAtPeriodEnd, UUID couponId, UUID replacesId, Instant expiringNotifiedAt, String note, UUID createdBy, Instant createdAt, Instant updatedAt)` con `with(status, start, end, cancel)`, `withEffectiveFrom(Instant)`, `withExpiringNotified(Instant)`; métodos `insert(Sub)`, `update(Sub)`, `byId`, `byPayPalId`, `openOf(tenantId)`, `currentOf(tenantId, now)`, `scheduledOf(tenantId, now)`, `openPayPal(limit)`, `openNonPayPal()`, `countActiveUsers(tenantId)`, `lockUsers(tenantId)`.
  - `BillingSettings`: `annualDiscountPct()`, `graceDays()`, `payoutFeePct()`, `salesContactUrl()`, `annualPriceCents(int monthly)`.
  - `EntitlementService.invalidate(UUID)` (paquete) además de la escucha de `SubscriptionChanged`.

- [ ] **Step 1: Prueba del derecho**

`T/billing/internal/EntitlementServiceTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

class EntitlementServiceTest extends AbstractIntegrationTest {

    @Autowired TestFixtures fixtures;
    @Autowired Entitlements entitlements;
    @Autowired SubscriptionStore subs;
    @Autowired BillingPlanStore plans;
    @Autowired ApplicationEventPublisher events;

    static SubscriptionStore.Sub sub(BillingPlanStore plans, UUID tenant, String plan, SubscriptionStatus status, Instant from, Instant end, boolean cancel) {
        return new SubscriptionStore.Sub(UUID.randomUUID(), tenant, plans.byCode(plan).orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                SubscriptionSource.MANUAL, status, null, from, from, end, cancel, null, null, null, null, null, Instant.now(), Instant.now());
    }

    @Test
    void tenantWithoutSubscriptionIsFreeWithFivePlacesAndNoAi() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("FREE");
        assertThat(e.kind()).isEqualTo(PlanKind.FREE);
        assertThat(e.maxUsers()).isEqualTo(5);
        assertThat(e.usedUsers()).isEqualTo(1);          // el admin
        assertThat(e.aiEnabled()).isFalse();
        assertThat(e.sellingEnabled()).isFalse();
        assertThat(e.status()).isNull();
    }

    @Test
    void activeManualSubscriptionGrantsThePlanAndAi() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "STANDARD", SubscriptionStatus.ACTIVE, now.minusSeconds(60), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("STANDARD");
        assertThat(e.maxUsers()).isEqualTo(50);
        assertThat(e.aiEnabled()).isTrue();
        assertThat(e.periodEnd()).isAfter(now);
    }

    @Test
    void scheduledSubscriptionDoesNotApplyYetAndCommunityIsUnlimited() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "BASIC", SubscriptionStatus.ACTIVE, now.minusSeconds(60), now.plus(Duration.ofDays(10)), true));
        subs.insert(sub(plans, t.tenantId(), "COMMUNITY", SubscriptionStatus.ACTIVE, now.plus(Duration.ofDays(10)), now.plus(Duration.ofDays(40)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        Entitlement e = entitlements.current(t.tenantId());
        assertThat(e.planCode()).isEqualTo("BASIC");
        assertThat(e.cancelAtPeriodEnd()).isTrue();

        subs.insert(sub(plans, t.tenantId(), "COMMUNITY", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        e = entitlements.current(t.tenantId());
        assertThat(e.kind()).isEqualTo(PlanKind.COMMUNITY);
        assertThat(e.maxUsers()).isNull();
        assertThat(e.sellingEnabled()).isTrue();
    }

    @Test
    void pastDueKeepsTheRightWithinGraceAndExpiredDoesNotCount() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "PRO", SubscriptionStatus.PAST_DUE, now.minusSeconds(60), now.minus(Duration.ofDays(2)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("PRO");   // gracia de 7 días por defecto

        subs.insert(sub(plans, t.tenantId(), "BASIC", SubscriptionStatus.EXPIRED, now.minusSeconds(30), now.minus(Duration.ofDays(1)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("PRO");   // la EXPIRED no cuenta
    }

    @Test
    void pastDueBeyondGraceFallsToFree() {
        TestFixtures.ProvisionedTenant t = fixtures.provision("ent");
        Instant now = Instant.now();
        subs.insert(sub(plans, t.tenantId(), "PRO", SubscriptionStatus.PAST_DUE, now.minusSeconds(60), now.minus(Duration.ofDays(9)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        assertThat(entitlements.current(t.tenantId()).planCode()).isEqualTo("FREE");
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=EntitlementServiceTest`
Expected: FAIL de compilación (paquete `billing` inexistente).

- [ ] **Step 3: API pública**

`B/billing/package-info.java`:

```java
/** Cobros: planes de plataforma, suscripciones PayPal, tope de usuarios, puerta de IA y cupones (spec cobros A). */
@org.springframework.modulith.ApplicationModule(displayName = "Cobros")
package cloud.aulasvirtuales.lms.billing;
```

Enums (un archivo cada uno, `public enum`): `PlanKind { FREE, TIERED, COMMUNITY }`; `SubscriptionPeriod { MONTHLY, ANNUAL }`; `SubscriptionSource { PAYPAL, COUPON, MANUAL }`; y

```java
public enum SubscriptionStatus {
    PENDING, ACTIVE, PAST_DUE, CANCELLED, EXPIRED;
    public boolean open() { return this == PENDING || this == ACTIVE || this == PAST_DUE; }
}
```

`B/billing/Entitlement.java`:

```java
package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;

/** Lo que el plan vigente concede a una institución. Sin suscripción vigente es el plan FREE: {@code status} y {@code periodEnd} nulos. */
public record Entitlement(String planCode, PlanKind kind, Integer maxUsers, int usedUsers, boolean aiEnabled, boolean sellingEnabled,
                          SubscriptionStatus status, Instant periodEnd, boolean cancelAtPeriodEnd) {
    public boolean unlimited() { return maxUsers == null; }
    public boolean hasFreeSlot() { return maxUsers == null || usedUsers < maxUsers; }
}
```

`B/billing/Entitlements.java`:

```java
package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/** Puerta única del derecho de una institución. Caché de 30 s por institución, invalidada por {@link SubscriptionChanged}. */
public interface Entitlements {
    Entitlement current(UUID tenantId);
    /** La institución del contexto ({@code TenantContext.require()}). */
    Entitlement current();
    /** 403 {@code AI_NOT_IN_PLAN} si el plan vigente no incluye IA. */
    void requireAi();
}
```

`B/billing/SubscriptionChanged.java`:

```java
package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/** La suscripción de la institución cambió (alta, activación, vencimiento, cancelación, cupón): invalida el derecho cacheado. */
public record SubscriptionChanged(UUID tenantId) { }
```

- [ ] **Step 4: Ajustes y stores**

`B/billing/internal/BillingSettings.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Ajustes `billing.*` del portal con sus valores por defecto (spec §4.1). */
@Component
public class BillingSettings {
    private final PlatformSettings settings;

    BillingSettings(PlatformSettings settings) { this.settings = settings; }

    private Map<String, String> v() { return settings.snapshot().values(); }
    private int intOr(String key, int dflt) {
        String s = v().get(key);
        return s == null ? dflt : Integer.parseInt(s);
    }

    public int annualDiscountPct() { return intOr(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, 15); }
    public int graceDays() { return intOr(SettingKeys.BILLING_GRACE_DAYS, 7); }
    public int payoutFeePct() { return intOr(SettingKeys.BILLING_PAYOUT_FEE_PCT, 10); }
    public Optional<String> salesContactUrl() { return Optional.ofNullable(v().get(SettingKeys.BILLING_SALES_CONTACT_URL)); }

    /** Precio anual: 12 meses con el descuento, redondeado a centavos (spec §5). */
    public int annualPriceCents(int monthlyPriceCents) {
        return (int) Math.round(monthlyPriceCents * 12 * (100 - annualDiscountPct()) / 100.0);
    }
}
```

`B/billing/internal/BillingPlanStore.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PlanKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Catálogo de planes ({@code billing_plan}, tabla global). */
@Component
public class BillingPlanStore {

    public record Plan(UUID id, String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, boolean annualAllowed,
                       boolean active, int sortOrder, String description, String paypalPlanMonthlyId, String paypalPlanAnnualId) { }

    private static final String COLS = "id, code, name, kind, max_users, monthly_price_cents, annual_allowed, active, sort_order, description, paypal_plan_monthly_id, paypal_plan_annual_id";
    private final JdbcClient jdbc;

    BillingPlanStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Plan map(ResultSet rs, int n) throws SQLException {
        return new Plan(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"), PlanKind.valueOf(rs.getString("kind")),
                rs.getObject("max_users", Integer.class), rs.getInt("monthly_price_cents"), rs.getBoolean("annual_allowed"), rs.getBoolean("active"),
                rs.getInt("sort_order"), rs.getString("description"), rs.getString("paypal_plan_monthly_id"), rs.getString("paypal_plan_annual_id"));
    }

    @Transactional(readOnly = true)
    public List<Plan> all() { return jdbc.sql("SELECT " + COLS + " FROM billing_plan ORDER BY sort_order, code").query(BillingPlanStore::map).list(); }

    @Transactional(readOnly = true)
    public Optional<Plan> byCode(String code) { return jdbc.sql("SELECT " + COLS + " FROM billing_plan WHERE code = :c").param("c", code).query(BillingPlanStore::map).optional(); }

    @Transactional(readOnly = true)
    public Optional<Plan> byId(UUID id) { return jdbc.sql("SELECT " + COLS + " FROM billing_plan WHERE id = :id").param("id", id).query(BillingPlanStore::map).optional(); }

    @Transactional(readOnly = true)
    public Plan free() { return jdbc.sql("SELECT " + COLS + " FROM billing_plan WHERE kind = 'FREE'").query(BillingPlanStore::map).single(); }

    @Transactional
    public void insert(Plan p) {
        jdbc.sql("""
                INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, annual_allowed, active, sort_order, description)
                VALUES (:id, :code, :name, :kind, :max, :price, :annual, :active, :sort, :desc)""")
                .param("id", p.id()).param("code", p.code()).param("name", p.name()).param("kind", p.kind().name()).param("max", p.maxUsers())
                .param("price", p.monthlyPriceCents()).param("annual", p.annualAllowed()).param("active", p.active()).param("sort", p.sortOrder())
                .param("desc", p.description()).update();
    }

    /** Edita nombre, tope, precio, anual, activo, orden y descripción. Con {@code priceChanged} anula los ids de PayPal (spec §5). */
    @Transactional
    public void update(Plan p, boolean priceChanged) {
        jdbc.sql("""
                UPDATE billing_plan SET name = :name, max_users = :max, monthly_price_cents = :price, annual_allowed = :annual, active = :active,
                       sort_order = :sort, description = :desc, updated_at = now(),
                       paypal_plan_monthly_id = CASE WHEN :reset THEN NULL ELSE paypal_plan_monthly_id END,
                       paypal_plan_annual_id  = CASE WHEN :reset THEN NULL ELSE paypal_plan_annual_id END
                 WHERE id = :id""")
                .param("id", p.id()).param("name", p.name()).param("max", p.maxUsers()).param("price", p.monthlyPriceCents()).param("annual", p.annualAllowed())
                .param("active", p.active()).param("sort", p.sortOrder()).param("desc", p.description()).param("reset", priceChanged).update();
    }

    @Transactional
    public void setPayPalPlanId(UUID planId, boolean annual, String paypalPlanId) {
        String col = annual ? "paypal_plan_annual_id" : "paypal_plan_monthly_id";
        jdbc.sql("UPDATE billing_plan SET " + col + " = :p, updated_at = now() WHERE id = :id").param("p", paypalPlanId).param("id", planId).update();
    }

    /** Cambió el descuento anual: ningún plan anual de PayPal sigue valiendo. */
    @Transactional
    public void clearAnnualPayPalIds() { jdbc.sql("UPDATE billing_plan SET paypal_plan_annual_id = NULL, updated_at = now()").update(); }

    /** Serializa la creación perezosa del plan en PayPal entre réplicas (spec §5). Exige transacción. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lock(UUID planId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('billing:plan:' || :id, 0))").param("id", planId.toString()).query().singleRow();
    }
}
```

`B/billing/internal/SubscriptionStore.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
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

/** Suscripciones ({@code tenant_subscription}, tabla global) y el conteo de usuarios de una institución. */
@Component
public class SubscriptionStore {

    public record Sub(UUID id, UUID tenantId, UUID planId, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status,
                      String paypalSubscriptionId, Instant effectiveFrom, Instant currentPeriodStart, Instant currentPeriodEnd,
                      boolean cancelAtPeriodEnd, UUID couponId, UUID replacesId, Instant expiringNotifiedAt, String note, UUID createdBy,
                      Instant createdAt, Instant updatedAt) {
        public Sub with(SubscriptionStatus status, Instant start, Instant end, boolean cancel) {
            return new Sub(id, tenantId, planId, period, source, status, paypalSubscriptionId, effectiveFrom, start, end, cancel, couponId,
                    replacesId, expiringNotifiedAt, note, createdBy, createdAt, Instant.now());
        }
        public Sub withEffectiveFrom(Instant from) {
            return new Sub(id, tenantId, planId, period, source, status, paypalSubscriptionId, from, currentPeriodStart, currentPeriodEnd,
                    cancelAtPeriodEnd, couponId, replacesId, expiringNotifiedAt, note, createdBy, createdAt, Instant.now());
        }
        public Sub withExpiringNotified(Instant at) {
            return new Sub(id, tenantId, planId, period, source, status, paypalSubscriptionId, effectiveFrom, currentPeriodStart, currentPeriodEnd,
                    cancelAtPeriodEnd, couponId, replacesId, at, note, createdBy, createdAt, Instant.now());
        }
    }

    private static final String COLS = """
            id, tenant_id, plan_id, period, source, status, paypal_subscription_id, effective_from, current_period_start, current_period_end,
            cancel_at_period_end, coupon_id, replaces_id, expiring_notified_at, note, created_by, created_at, updated_at""";
    private final JdbcClient jdbc;

    SubscriptionStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Instant ts(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
    static OffsetDateTime odt(Instant i) { return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC); }

    static Sub map(ResultSet rs, int n) throws SQLException {
        return new Sub(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("plan_id", UUID.class),
                SubscriptionPeriod.valueOf(rs.getString("period")), SubscriptionSource.valueOf(rs.getString("source")),
                SubscriptionStatus.valueOf(rs.getString("status")), rs.getString("paypal_subscription_id"), ts(rs, "effective_from"),
                ts(rs, "current_period_start"), ts(rs, "current_period_end"), rs.getBoolean("cancel_at_period_end"),
                rs.getObject("coupon_id", UUID.class), rs.getObject("replaces_id", UUID.class), ts(rs, "expiring_notified_at"),
                rs.getString("note"), rs.getObject("created_by", UUID.class), ts(rs, "created_at"), ts(rs, "updated_at"));
    }

    @Transactional
    public UUID insert(Sub s) {
        jdbc.sql("""
                INSERT INTO tenant_subscription (id, tenant_id, plan_id, period, source, status, paypal_subscription_id, effective_from,
                    current_period_start, current_period_end, cancel_at_period_end, coupon_id, replaces_id, note, created_by)
                VALUES (:id, :tenant, :plan, :period, :source, :status, :pp, :from, :start, :end, :cancel, :coupon, :replaces, :note, :by)""")
                .param("id", s.id()).param("tenant", s.tenantId()).param("plan", s.planId()).param("period", s.period().name())
                .param("source", s.source().name()).param("status", s.status().name()).param("pp", s.paypalSubscriptionId())
                .param("from", odt(s.effectiveFrom())).param("start", odt(s.currentPeriodStart())).param("end", odt(s.currentPeriodEnd()))
                .param("cancel", s.cancelAtPeriodEnd()).param("coupon", s.couponId()).param("replaces", s.replacesId()).param("note", s.note())
                .param("by", s.createdBy()).update();
        return s.id();
    }

    @Transactional
    public void update(Sub s) {
        jdbc.sql("""
                UPDATE tenant_subscription SET status = :status, effective_from = :from, current_period_start = :start, current_period_end = :end,
                       cancel_at_period_end = :cancel, expiring_notified_at = :notified, updated_at = now()
                 WHERE id = :id""")
                .param("id", s.id()).param("status", s.status().name()).param("from", odt(s.effectiveFrom())).param("start", odt(s.currentPeriodStart()))
                .param("end", odt(s.currentPeriodEnd())).param("cancel", s.cancelAtPeriodEnd()).param("notified", odt(s.expiringNotifiedAt())).update();
    }

    @Transactional(readOnly = true)
    public Optional<Sub> byId(UUID id) { return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE id = :id").param("id", id).query(SubscriptionStore::map).optional(); }

    @Transactional(readOnly = true)
    public Optional<Sub> byPayPalId(String paypalId) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE paypal_subscription_id = :p").param("p", paypalId).query(SubscriptionStore::map).optional();
    }

    /** No terminales (PENDING, ACTIVE, PAST_DUE) de la institución, las más recientes primero. */
    @Transactional(readOnly = true)
    public List<Sub> openOf(UUID tenantId) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE tenant_id = :t AND status IN ('PENDING','ACTIVE','PAST_DUE') ORDER BY effective_from DESC")
                .param("t", tenantId).query(SubscriptionStore::map).list();
    }

    /** La que rige ahora: ACTIVE o PAST_DUE con effective_from <= now, la de effective_from mayor. */
    @Transactional(readOnly = true)
    public Optional<Sub> currentOf(UUID tenantId, Instant now) {
        return jdbc.sql(("SELECT " + COLS + " FROM tenant_subscription WHERE tenant_id = :t AND status IN ('ACTIVE','PAST_DUE') AND effective_from <= :now"
                + " ORDER BY effective_from DESC LIMIT 1"))
                .param("t", tenantId).param("now", odt(now)).query(SubscriptionStore::map).optional();
    }

    /** La programada para después (cambio de plan a fin de periodo): ACTIVE o PENDING con effective_from > now. */
    @Transactional(readOnly = true)
    public Optional<Sub> scheduledOf(UUID tenantId, Instant now) {
        return jdbc.sql(("SELECT " + COLS + " FROM tenant_subscription WHERE tenant_id = :t AND status IN ('PENDING','ACTIVE') AND effective_from > :now"
                + " ORDER BY effective_from ASC LIMIT 1"))
                .param("t", tenantId).param("now", odt(now)).query(SubscriptionStore::map).optional();
    }

    /** Abiertas de PayPal, las menos recién tocadas primero (repaso, Tarea 8). */
    @Transactional(readOnly = true)
    public List<Sub> openPayPal(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE source = 'PAYPAL' AND status IN ('PENDING','ACTIVE','PAST_DUE') ORDER BY updated_at ASC LIMIT :l")
                .param("l", limit).query(SubscriptionStore::map).list();
    }

    /** Cupón y manual vigentes: vencen por fecha, sin PayPal (repaso, Tarea 8). */
    @Transactional(readOnly = true)
    public List<Sub> openNonPayPal() {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE source <> 'PAYPAL' AND status IN ('ACTIVE','PAST_DUE') ORDER BY current_period_end ASC")
                .query(SubscriptionStore::map).list();
    }

    /** Usuarios que cuentan para el tope: ACTIVE o PENDING (spec §8). Tabla con RLS: la conexión debe llevar la institución. */
    @Transactional(readOnly = true)
    public int countActiveUsers(UUID tenantId) {
        return jdbc.sql("SELECT count(*) FROM app_user WHERE tenant_id = :t AND status IN ('ACTIVE','PENDING')").param("t", tenantId).query(Integer.class).single();
    }

    /** Serializa las altas de usuarios de una institución hasta el fin de la transacción (Review Focus 1). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockUsers(UUID tenantId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('billing:users:' || :t, 0))").param("t", tenantId.toString()).query().singleRow();
    }
}
```

- [ ] **Step 5: Servicio del derecho**

`B/billing/internal/EntitlementService.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Derecho derivado de la suscripción vigente (spec §3). PAST_DUE conserva el derecho durante la gracia; vencida, cancelada o sin
 * fila ⇒ plan FREE. El conteo de usuarios corre bajo la institución ({@code runAs}) porque {@code app_user} tiene RLS.
 */
@Service
class EntitlementService implements Entitlements {

    private final SubscriptionStore subs;
    private final BillingPlanStore plans;
    private final BillingSettings settings;
    private final Cache<UUID, Entitlement> cache = Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(30)).maximumSize(10_000).build();

    EntitlementService(SubscriptionStore subs, BillingPlanStore plans, BillingSettings settings) {
        this.subs = subs;
        this.plans = plans;
        this.settings = settings;
    }

    @Override
    public Entitlement current(UUID tenantId) { return cache.get(tenantId, this::compute); }

    @Override
    public Entitlement current() { return current(TenantContext.require()); }

    @Override
    public void requireAi() {
        if (!current().aiEnabled()) throw new DomainException(ErrorCode.AI_NOT_IN_PLAN);
    }

    @EventListener
    void onChanged(SubscriptionChanged e) { cache.invalidate(e.tenantId()); }

    void invalidate(UUID tenantId) { cache.invalidate(tenantId); }

    @Transactional(readOnly = true)
    Entitlement compute(UUID tenantId) {
        Instant now = Instant.now();
        int used = TenantContext.runAs(tenantId, () -> subs.countActiveUsers(tenantId));
        Optional<SubscriptionStore.Sub> current = subs.currentOf(tenantId, now).filter(s -> inForce(s, now));
        if (current.isEmpty()) {
            BillingPlanStore.Plan free = plans.free();
            return new Entitlement(free.code(), PlanKind.FREE, free.maxUsers(), used, false, false, null, null, false);
        }
        SubscriptionStore.Sub s = current.get();
        BillingPlanStore.Plan p = plans.byId(s.planId()).orElseThrow();
        return new Entitlement(p.code(), p.kind(), p.maxUsers(), used, true, p.kind() == PlanKind.COMMUNITY, s.status(), s.currentPeriodEnd(), s.cancelAtPeriodEnd());
    }

    /**
     * ACTIVE: hasta el fin del periodo, salvo que PayPal la renueve (sin cancelar) y el aviso venga con retraso: entonces sigue
     * valiendo y el repaso la concilia. PAST_DUE: hasta el fin del periodo más la gracia.
     */
    private boolean inForce(SubscriptionStore.Sub s, Instant now) {
        if (s.currentPeriodEnd() == null) return s.status() == SubscriptionStatus.ACTIVE;
        if (s.status() == SubscriptionStatus.PAST_DUE) return !now.isAfter(s.currentPeriodEnd().plus(Duration.ofDays(settings.graceDays())));
        return !now.isAfter(s.currentPeriodEnd()) || !s.cancelAtPeriodEnd();
    }
}
```

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='EntitlementServiceTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(billing): módulo de cobros con planes, suscripciones y derecho derivado (Entitlements)

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 3: Tope de usuarios (`UserSlotGuard`)

**Files:**
- Create: `B/identity/UserSlotGuard.java`
- Modify: `B/identity/internal/UserAccountService.java` (constructor, `create`, `update`)
- Create: `B/billing/internal/UserSlotGuardImpl.java`
- Test: `T/billing/internal/UserSlotGuardTest.java`

**Interfaces:**
- Produces: `public interface UserSlotGuard { void requireSlot(); }` en `identity` (E2). `UserAccountService` lo inyecta como `ObjectProvider<UserSlotGuard>` y lo llama en `create` y al reactivar en `update`.
- Consumes: `EntitlementService.current(UUID)`, `SubscriptionStore.lockUsers/countActiveUsers`.

- [ ] **Step 1: Prueba**

`T/billing/internal/UserSlotGuardTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class UserSlotGuardTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired SubscriptionStore subs;
    @Autowired BillingPlanStore plans;
    @Autowired ApplicationEventPublisher events;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void setUp() {
        t = fixtures.provision("slot");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    private MvcTestResult create(String name) {
        return api.post(admin, "/api/tenant/users", "{\"username\":\"%s\",\"email\":\"%s@slot.test\",\"displayName\":\"%s\",\"password\":\"ClaveUser123\"}".formatted(name, name, name));
    }

    @Test
    void sixthUserOnFreePlanIsRejectedWithDetails() {
        for (int i = 1; i <= 4; i++) assertThat(create("u" + i).getResponse().getStatus()).isEqualTo(201);   // admin + 4 = 5
        MvcTestResult r = create("u5");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(r)).contains("PLAN_LIMIT_REACHED").contains("\"maxUsers\":5").contains("\"used\":5");
    }

    @Test
    void reactivatingASuspendedUserAlsoNeedsASlot() {
        for (int i = 1; i <= 4; i++) create("u" + i);
        String id = TenantApi.json(api.get(admin, "/api/tenant/users?query=u4"), "$.items[0].id");
        assertThat(api.patch(admin, "/api/tenant/users/" + id, "{\"status\":\"SUSPENDED\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(create("u5").getResponse().getStatus()).isEqualTo(201);
        assertThat(api.patch(admin, "/api/tenant/users/" + id, "{\"status\":\"ACTIVE\"}").getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void communityPlanHasNoLimit() {
        Instant now = Instant.now();
        subs.insert(EntitlementServiceTest.sub(plans, t.tenantId(), "COMMUNITY", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        events.publishEvent(new SubscriptionChanged(t.tenantId()));
        for (int i = 1; i <= 7; i++) assertThat(create("c" + i).getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void concurrentCreatesNeverExceedTheLimit() throws Exception {
        for (int i = 1; i <= 3; i++) create("u" + i);   // 4 de 5: queda un hueco
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger created = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String name = "race" + i;
                fs.add(pool.submit(() -> { go.await(); if (create(name).getResponse().getStatus() == 201) created.incrementAndGet(); return null; }));
            }
            go.countDown();
            for (Future<?> f : fs) f.get();
        }
        assertThat(created.get()).isEqualTo(1);
    }
}
```

> `PATCH /api/tenant/users/{id}` con `status`: comprobar en `TenantUserController` el nombre real del campo del DTO de actualización; si difiere, ajustar la prueba (no el controlador).

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=UserSlotGuardTest`
Expected: FAIL (`sixthUser…` recibe 201).

- [ ] **Step 3: SPI en `identity`**

`B/identity/UserSlotGuard.java`:

```java
package cloud.aulasvirtuales.lms.identity;

/**
 * Puerta previa a dar de alta (o reactivar) una cuenta en la institución del contexto. La implementa el módulo de cobros (tope de
 * usuarios del plan); sin implementación no hay tope. Debe llamarse dentro de la transacción del alta.
 */
public interface UserSlotGuard {
    /** Lanza {@code DomainException(PLAN_LIMIT_REACHED)} si no cabe un usuario más. */
    void requireSlot();
}
```

`UserAccountService.java`: campo `private final ObjectProvider<UserSlotGuard> slotGuard;` (imports `org.springframework.beans.factory.ObjectProvider`, `cloud.aulasvirtuales.lms.identity.UserSlotGuard`), parámetro nuevo del constructor, y en `create` justo después de `policy.validate(...)`:

```java
        slotGuard.ifAvailable(UserSlotGuard::requireSlot);   // tope del plan (spec cobros A §8); toma el bloqueo por institución
```

En `update(...)`, antes de `u.setStatus(...)`:

```java
        if (status == UserAccount.UserStatusView.ACTIVE && u.getStatus() == UserStatus.SUSPENDED) slotGuard.ifAvailable(UserSlotGuard::requireSlot);
```

- [ ] **Step 4: Implementación en `billing`**

`B/billing/internal/UserSlotGuardImpl.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Tope de usuarios del plan: bloqueo asesor por institución + conteo fresco (el derecho cacheado solo aporta maxUsers). */
@Component
class UserSlotGuardImpl implements UserSlotGuard {

    private final EntitlementService entitlements;
    private final SubscriptionStore subs;

    UserSlotGuardImpl(EntitlementService entitlements, SubscriptionStore subs) {
        this.entitlements = entitlements;
        this.subs = subs;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireSlot() {
        UUID tenantId = TenantContext.require();
        Entitlement e = entitlements.current(tenantId);
        if (e.unlimited()) return;
        subs.lockUsers(tenantId);
        int used = subs.countActiveUsers(tenantId);
        if (used >= e.maxUsers()) {
            throw new DomainException(ErrorCode.PLAN_LIMIT_REACHED, e.maxUsers(), used)
                    .withProperty("maxUsers", e.maxUsers()).withProperty("used", used).withProperty("planCode", e.planCode());
        }
    }
}
```

- [ ] **Step 5: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='UserSlotGuardTest,ModularityTest,EntitlementServiceTest'`
Expected: PASS. Si `ModularityTest` acusa un ciclo `identity → billing`, la inyección está fuera de la SPI.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/identity backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(billing): tope de usuarios por plan mediante la SPI UserSlotGuard de identity

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 4: Cliente PayPal, `FakePayPal` y pantalla «PayPal» del portal

**Files:**
- Create: `B/billing/internal/paypal/BillingProperties.java`, `PayPalConfig.java`, `PayPalConfigProvider.java`, `PayPalClient.java`
- Create: `B/billing/internal/web/PlatformPayPalController.java`, `B/billing/internal/web/BillingDtos.java` (parte PayPal)
- Modify: `backend/src/main/resources/application.yml` (bloque `app.billing`), `B/auth/internal/security/RateLimitFilter.java:52-62` (`/api/platform/settings/paypal/test` → 10)
- Modify: `T/AbstractIntegrationTest.java:48-51` (propiedad al fake), `backend/src/test/resources/application-test.yml`
- Create: `T/support/FakePayPal.java`, `T/support/PayPalTestSettings.java`, `T/billing/internal/BillingTestSupport.java`
- Test: `T/billing/internal/PayPalClientTest.java`, `T/billing/internal/web/PlatformPayPalControllerTest.java`

**Interfaces:**
- Produces:
  - `record BillingProperties(String publicApiBaseUrl, PayPal paypal, Duration reconcileDelay, Duration reconcileInitialDelay)` con `record PayPal(String apiBaseUrl, Duration timeout)`; `String webhookUrl()` = `publicApiBaseUrl` sin `/` final + `/api/webhooks/paypal`.
  - `record PayPalConfig(String mode, String clientId, String clientSecret, String webhookId, String productId)` con `boolean configured()` (id y secreto), `boolean webhookConfigured()`.
  - `PayPalConfigProvider.current()` / `fresh()`; `String apiBaseUrl()` (propiedad si no está vacía; si no `https://api-m.sandbox.paypal.com` o `https://api-m.paypal.com` según `mode`).
  - `PayPalClient`: `record Subscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId)`; `record Webhook(String id, String url)`; métodos `String token(PayPalConfig)`, `String createProduct(PayPalConfig, String name)`, `String createPlan(PayPalConfig, String productId, String name, int priceCents, String interval /* MONTH|YEAR */)`, `Subscription createSubscription(PayPalConfig, String planId, String customId, Instant startTime /* null = ahora */, String returnUrl, String cancelUrl)`, `Subscription getSubscription(PayPalConfig, String id)`, `void cancelSubscription(PayPalConfig, String id, String reason)`, `boolean verifyWebhookSignature(PayPalConfig, Map<String,String> headers, byte[] rawBody)`, `String createWebhook(PayPalConfig, String url, List<String> eventTypes)`, `List<Webhook> listWebhooks(PayPalConfig)`. Fallos HTTP/red ⇒ `DomainException(PAYPAL_ERROR)`.
  - `FakePayPal.get()`: `baseUrl()`, `reset()`, `CLIENT_ID = "test-paypal-client-id-000000"`, `CLIENT_SECRET = "test-paypal-client-secret-0000"`, `WEBHOOK_ID = "WHTEST00001"`, `activate(String subId)`, `suspend(String subId)`, `cancel(String subId)`, `Optional<FakeSub> subscription(String id)`, `long count(String method, String pathPrefix)`, `String webhookEvent(String eventId, String type, String resourceJson)` (cuerpo JSON de un evento), `int planCount()`.
  - `PayPalTestSettings.configure(PlatformSettings, UUID actor)` / `clear(...)`: guarda modo sandbox, client id, secreto y webhook id del fake.
  - `BillingTestSupport` (abstracta): `t`, `api`, `admin`, `root` (token de plataforma), `platformGet/Post/Put/Patch/Delete(uri, json)` contra host `aulasvirtuales.cloud`, `@BeforeEach` que provisiona, configura PayPal con el fake y lo resetea, `@AfterEach` que limpia los ajustes.

- [ ] **Step 1: `FakePayPal`**

`T/support/FakePayPal.java` (mismo esqueleto que `FakeBunny`: `HttpServer` en 127.0.0.1:0, ejecutor de hilos virtuales, singleton por JVM):

```java
package cloud.aulasvirtuales.lms.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PayPal REST simulado (oauth, productos, planes, suscripciones, verificación de webhooks y registro de webhooks). El estado es
 * global a la JVM: llamar a {@link #reset()} en cada {@code @BeforeEach}. La firma de webhook es válida salvo que
 * {@code transmission_sig} sea "invalid". Las suscripciones nacen APPROVAL_PENDING; {@link #activate} simula la aprobación.
 */
public final class FakePayPal {
    public static final String CLIENT_ID = "test-paypal-client-id-000000";
    public static final String CLIENT_SECRET = "test-paypal-client-secret-0000";
    public static final String WEBHOOK_ID = "WHTEST00001";

    public record FakeSub(String id, String planId, String customId, String status, Instant startTime, Instant nextBillingTime) {
        FakeSub with(String status, Instant next) { return new FakeSub(id, planId, customId, status, startTime, next); }
    }
    public record Request(String method, String path) { }

    private static final FakePayPal INSTANCE = new FakePayPal();
    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, FakeSub> subs = new ConcurrentHashMap<>();
    private final Map<String, JsonNode> plans = new ConcurrentHashMap<>();
    private final Map<String, String> webhooks = new ConcurrentHashMap<>();   // id -> url
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger seq = new AtomicInteger();

    private FakePayPal() {
        try { server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); } catch (IOException e) { throw new IllegalStateException(e); }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakePayPal get() { return INSTANCE; }
    public String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    public void reset() { subs.clear(); plans.clear(); webhooks.clear(); requests.clear(); seq.set(0); }
    public Optional<FakeSub> subscription(String id) { return Optional.ofNullable(subs.get(id)); }
    public int planCount() { return plans.size(); }
    public long count(String method, String pathPrefix) { return requests.stream().filter(r -> r.method().equals(method) && r.path().startsWith(pathPrefix)).count(); }

    /** La persona aprobó en PayPal: ACTIVE y próximo cobro un mes después del inicio (o del momento, si el inicio ya pasó). */
    public void activate(String id) {
        subs.computeIfPresent(id, (k, s) -> s.with("ACTIVE", (s.startTime().isAfter(Instant.now()) ? s.startTime() : Instant.now()).plus(30, ChronoUnit.DAYS)));
    }
    public void suspend(String id) { subs.computeIfPresent(id, (k, s) -> s.with("SUSPENDED", s.nextBillingTime())); }
    public void cancel(String id) { subs.computeIfPresent(id, (k, s) -> s.with("CANCELLED", s.nextBillingTime())); }

    /** Cuerpo de un evento de webhook como lo manda PayPal. */
    public String webhookEvent(String eventId, String type, String resourceJson) {
        return "{\"id\":\"" + eventId + "\",\"event_type\":\"" + type + "\",\"create_time\":\"" + Instant.now() + "\",\"resource\":" + resourceJson + "}";
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        requests.add(new Request(method, path));
        byte[] body = ex.getRequestBody().readAllBytes();
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (path.equals("/v1/oauth2/token")) {
            String expected = "Basic " + java.util.Base64.getEncoder().encodeToString((CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
            if (!expected.equals(auth)) { reply(ex, 401, "{\"error\":\"invalid_client\"}"); return; }
            reply(ex, 200, "{\"access_token\":\"fake-token\",\"token_type\":\"Bearer\",\"expires_in\":32400}");
            return;
        }
        if (!"Bearer fake-token".equals(auth)) { reply(ex, 401, "{\"name\":\"UNAUTHORIZED\"}"); return; }
        JsonNode n = body.length == 0 ? json.createObjectNode() : json.readTree(body);
        switch (method + " " + path) {
            case "POST /v1/catalogs/products" -> reply(ex, 201, "{\"id\":\"PROD-" + seq.incrementAndGet() + "\"}");
            case "POST /v1/billing/plans" -> { String id = "P-" + seq.incrementAndGet(); plans.put(id, n); reply(ex, 201, "{\"id\":\"" + id + "\",\"status\":\"ACTIVE\"}"); }
            case "POST /v1/billing/subscriptions" -> {
                String id = "I-" + seq.incrementAndGet();
                Instant start = n.has("start_time") ? Instant.parse(n.get("start_time").asString()) : Instant.now();
                subs.put(id, new FakeSub(id, n.path("plan_id").asString(), n.path("custom_id").asString(), "APPROVAL_PENDING", start, null));
                reply(ex, 201, "{\"id\":\"" + id + "\",\"status\":\"APPROVAL_PENDING\",\"links\":[{\"rel\":\"approve\",\"href\":\"" + baseUrl() + "/approve/" + id + "\"}]}");
            }
            case "POST /v1/notifications/verify-webhook-signature" ->
                    reply(ex, 200, "{\"verification_status\":\"" + ("invalid".equals(n.path("transmission_sig").asString()) ? "FAILURE" : "SUCCESS") + "\"}");
            case "POST /v1/notifications/webhooks" -> { webhooks.put(WEBHOOK_ID, n.path("url").asString()); reply(ex, 201, "{\"id\":\"" + WEBHOOK_ID + "\"}"); }
            case "GET /v1/notifications/webhooks" -> {
                StringBuilder sb = new StringBuilder("{\"webhooks\":[");
                webhooks.forEach((id, url) -> sb.append("{\"id\":\"").append(id).append("\",\"url\":\"").append(url).append("\"},"));
                if (!webhooks.isEmpty()) sb.setLength(sb.length() - 1);
                reply(ex, 200, sb.append("]}").toString());
            }
            default -> {
                if (method.equals("GET") && path.startsWith("/v1/billing/subscriptions/")) {
                    FakeSub s = subs.get(path.substring("/v1/billing/subscriptions/".length()));
                    if (s == null) { reply(ex, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}"); return; }
                    reply(ex, 200, "{\"id\":\"" + s.id() + "\",\"status\":\"" + s.status() + "\",\"plan_id\":\"" + s.planId() + "\",\"start_time\":\"" + s.startTime() + "\""
                            + (s.nextBillingTime() == null ? "" : ",\"billing_info\":{\"next_billing_time\":\"" + s.nextBillingTime() + "\"}") + "}");
                } else if (method.equals("POST") && path.matches("/v1/billing/subscriptions/[^/]+/cancel")) {
                    String id = path.split("/")[4];
                    if (subs.containsKey(id)) { cancel(id); reply(ex, 204, ""); } else reply(ex, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
                } else reply(ex, 404, "{\"name\":\"NOT_FOUND\"}");
            }
        }
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        ex.close();
    }
}
```

`T/support/PayPalTestSettings.java` (igual que `BunnyTestSettings`): `configure` guarda `PAYPAL_MODE=sandbox`, `PAYPAL_CLIENT_ID`, `PAYPAL_CLIENT_SECRET`, `PAYPAL_WEBHOOK_ID` con las constantes del fake; `clear` borra `SettingKeys.PAYPAL`.

`AbstractIntegrationTest.containerProps`: `r.add("app.billing.paypal.api-base-url", () -> FakePayPal.get().baseUrl());   // nunca PayPal real`.

`application-test.yml`, bajo `app:`: `billing: { public-api-base-url: https://api.aulasvirtuales.cloud }`.

`T/billing/internal/BillingTestSupport.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.PayPalTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Institución con admin, PayPal apuntando a {@link FakePayPal} y un token de plataforma (root) para el portal. */
abstract class BillingTestSupport extends AbstractIntegrationTest {

    static final String PLATFORM_HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired SubscriptionStore subs;
    @Autowired BillingPlanStore plans;
    @Autowired EntitlementService entitlementService;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    TenantApi platform;
    String admin;
    String root;
    UUID rootId;

    @BeforeEach
    void setUpBilling() {
        FakePayPal.get().reset();
        rootId = BunnyTestSettings.rootId(dataSource);
        PayPalTestSettings.configure(settings, rootId);
        t = fixtures.provision("bill");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        platform = new TenantApi(mvc, PLATFORM_HOST);
        root = platform.login("root@aulasvirtuales.cloud", "RootPassw0rd!");
    }

    @AfterEach
    void tearDownBilling() { PayPalTestSettings.clear(settings, rootId); }

    MvcTestResult platformGet(String uri) { return platform.get(root, uri); }
    MvcTestResult platformPost(String uri, String json) { return platform.post(root, uri, json); }
    MvcTestResult platformPut(String uri, String json) { return platform.put(root, uri, json); }
    MvcTestResult platformPatch(String uri, String json) { return platform.patch(root, uri, json); }
    MvcTestResult platformDelete(String uri) { return platform.delete(root, uri); }
}
```

- [ ] **Step 2: Pruebas del cliente y del portal**

`T/billing/internal/PayPalClientTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PayPalClientTest extends BillingTestSupport {

    @Autowired PayPalClient client;
    @Autowired PayPalConfigProvider config;

    @Test
    void createsProductPlanAndSubscriptionAndReadsItBack() {
        PayPalConfig c = config.fresh();
        assertThat(c.configured()).isTrue();
        String product = client.createProduct(c, "Aulas Virtuales");
        String plan = client.createPlan(c, product, "Básico mensual", 2000, "MONTH");
        PayPalClient.Subscription s = client.createSubscription(c, plan, t.tenantId().toString(), null, "https://x.test/r", "https://x.test/c");
        assertThat(s.status()).isEqualTo("APPROVAL_PENDING");
        assertThat(s.approveUrl()).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        FakePayPal.get().activate(s.id());
        PayPalClient.Subscription again = client.getSubscription(c, s.id());
        assertThat(again.status()).isEqualTo("ACTIVE");
        assertThat(again.nextBillingTime()).isAfter(Instant.now());
        client.cancelSubscription(c, s.id(), "test");
        assertThat(client.getSubscription(c, s.id()).status()).isEqualTo("CANCELLED");
        assertThat(FakePayPal.get().count("POST", "/v1/oauth2/token")).isEqualTo(1);   // token cacheado
    }

    @Test
    void verifiesWebhookSignaturesThroughPayPal() {
        PayPalConfig c = config.fresh();
        Map<String, String> headers = Map.of("PAYPAL-TRANSMISSION-ID", "t1", "PAYPAL-TRANSMISSION-TIME", "2026-10-14T00:00:00Z",
                "PAYPAL-TRANSMISSION-SIG", "ok", "PAYPAL-CERT-URL", "https://api.paypal.com/cert", "PAYPAL-AUTH-ALGO", "SHA256withRSA");
        byte[] body = "{\"id\":\"WH-1\",\"event_type\":\"X\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(client.verifyWebhookSignature(c, headers, body)).isTrue();
        Map<String, String> bad = new java.util.HashMap<>(headers);
        bad.put("PAYPAL-TRANSMISSION-SIG", "invalid");
        assertThat(client.verifyWebhookSignature(c, bad, body)).isFalse();
    }

    @Test
    void wrongCredentialsBecomePayPalError() {
        PayPalConfig c = new PayPalConfig("sandbox", "wrong-client-id-00000000000", "wrong-secret-000000000000000", null, null);
        assertThatThrownBy(() -> client.token(c)).isInstanceOf(DomainException.class).hasMessageContaining("PAYPAL_ERROR");
    }

    @Test
    void registersAndListsWebhooks() {
        PayPalConfig c = config.fresh();
        String id = client.createWebhook(c, "https://api.aulasvirtuales.cloud/api/webhooks/paypal", List.of("PAYMENT.SALE.COMPLETED"));
        assertThat(id).isEqualTo(FakePayPal.WEBHOOK_ID);
        assertThat(client.listWebhooks(c)).extracting(PayPalClient.Webhook::url).containsExactly("https://api.aulasvirtuales.cloud/api/webhooks/paypal");
    }
}
```

`T/billing/internal/web/PlatformPayPalControllerTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformPayPalControllerTest extends BillingTestSupport {

    @Test
    void viewMasksTheSecretAndShowsTheWebhookUrl() {
        MvcTestResult r = platformGet("/api/platform/settings/paypal");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String body = TenantApi.body(r);
        assertThat(body).contains("\"configured\":true").contains("\"webhookUrl\":\"https://api.aulasvirtuales.cloud/api/webhooks/paypal\"")
                .doesNotContain(FakePayPal.CLIENT_SECRET).contains("\"last4\":\"0000\"");
    }

    @Test
    void putKeepsTheSecretWhenBlankAndTestObtainsAToken() {
        assertThat(platformPut("/api/platform/settings/paypal", "{\"mode\":\"sandbox\",\"clientId\":\"" + FakePayPal.CLIENT_ID + "\",\"clientSecret\":\"\",\"webhookId\":\"" + FakePayPal.WEBHOOK_ID + "\"}")
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAYPAL_CLIENT_SECRET, FakePayPal.CLIENT_SECRET);
        MvcTestResult test = platformPost("/api/platform/settings/paypal/test", "{}");
        assertThat(TenantApi.body(test)).contains("\"ok\":true");
        assertThat(platformPut("/api/platform/settings/paypal", "{\"mode\":\"test\"}").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void registerWebhookStoresTheIdAndIsIdempotent() {
        settings.clear(rootId, SettingKeys.PAYPAL_WEBHOOK_ID);
        assertThat(TenantApi.body(platformPost("/api/platform/settings/paypal/webhook", "{}"))).contains(FakePayPal.WEBHOOK_ID);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAYPAL_WEBHOOK_ID, FakePayPal.WEBHOOK_ID);
        platformPost("/api/platform/settings/paypal/webhook", "{}");
        assertThat(FakePayPal.get().count("POST", "/v1/notifications/webhooks")).isEqualTo(1);   // la segunda vez reutiliza el existente
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("paypal.webhook.register");
    }

    @Test
    void platformEndpointsNeedAPlatformToken() {
        assertThat(api.get(admin, "/api/platform/settings/paypal").getResponse().getStatus()).isIn(401, 403);
    }
}
```

- [ ] **Step 3: Ver que fallan**

Run: `cd backend && ./mvnw -q test -Dtest='PayPalClientTest,PlatformPayPalControllerTest'`
Expected: FAIL de compilación.

- [ ] **Step 4: Propiedades y configuración**

`application.yml`, dentro de `app:` (después de `platform:`):

```yaml
  billing:
    # Base pública de la API para la URL del webhook de PayPal (api.<dominio>); en pruebas apunta al fake.
    public-api-base-url: ${PUBLIC_API_BASE_URL:https://api.${APP_BASE_DOMAIN:aulasvirtuales.cloud}}
    reconcile-delay: PT6H
    reconcile-initial-delay: PT5M
    paypal:
      # Vacío = según paypal.mode (sandbox: api-m.sandbox.paypal.com; live: api-m.paypal.com). Las credenciales son ajustes del portal.
      api-base-url: ${BILLING_PAYPAL_API_BASE_URL:}
      timeout: 15s
```

`B/billing/internal/paypal/BillingProperties.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.paypal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Extremos y cadencias de cobros. Las credenciales NO están aquí: son ajustes de plataforma cifrados (PayPalConfigProvider). */
@ConfigurationProperties("app.billing")
public record BillingProperties(@DefaultValue("https://api.aulasvirtuales.cloud") String publicApiBaseUrl,
                                @DefaultValue PayPal paypal,
                                @DefaultValue("PT6H") Duration reconcileDelay,
                                @DefaultValue("PT5M") Duration reconcileInitialDelay) {
    public record PayPal(@DefaultValue("") String apiBaseUrl, @DefaultValue("15s") Duration timeout) { }

    public String webhookUrl() { return publicApiBaseUrl.replaceAll("/+$", "") + "/api/webhooks/paypal"; }
}
```

`B/billing/internal/paypal/PayPalConfig.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.paypal;

/** Credenciales y modo guardados en el portal. */
public record PayPalConfig(String mode, String clientId, String clientSecret, String webhookId, String productId) {
    public boolean configured() { return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank(); }
    public boolean webhookConfigured() { return webhookId != null && !webhookId.isBlank(); }
    public boolean live() { return "live".equals(mode); }
}
```

`B/billing/internal/paypal/PayPalConfigProvider.java` (mismo patrón que `MailConfigProvider`):

```java
package cloud.aulasvirtuales.lms.billing.internal.paypal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Component
public class PayPalConfigProvider {
    private static final Logger log = LoggerFactory.getLogger(PayPalConfigProvider.class);
    private final PlatformSettings settings;
    private final BillingProperties props;

    public PayPalConfigProvider(PlatformSettings settings, BillingProperties props) { this.settings = settings; this.props = props; }

    public PayPalConfig current() { return read(false); }
    /** Sin caché: para decidir una escritura o probar con lo recién guardado. */
    public PayPalConfig fresh() { return read(true); }

    public String apiBaseUrl(PayPalConfig c) {
        if (!props.paypal().apiBaseUrl().isBlank()) return props.paypal().apiBaseUrl().replaceAll("/+$", "");
        return c.live() ? "https://api-m.paypal.com" : "https://api-m.sandbox.paypal.com";
    }

    private PayPalConfig read(boolean fresh) {
        Map<String, String> v;
        try {
            v = (fresh ? settings.fresh() : settings.snapshot()).values();
        } catch (DataAccessException e) {
            log.warn("No se pudieron leer los ajustes de PayPal ({}); cobros sin configurar", e.getClass().getSimpleName());
            v = Map.of();
        }
        return new PayPalConfig(v.getOrDefault(SettingKeys.PAYPAL_MODE, "sandbox"), v.get(SettingKeys.PAYPAL_CLIENT_ID), v.get(SettingKeys.PAYPAL_CLIENT_SECRET),
                v.get(SettingKeys.PAYPAL_WEBHOOK_ID), v.get(SettingKeys.PAYPAL_PRODUCT_ID));
    }
}
```

- [ ] **Step 5: Cliente**

`B/billing/internal/paypal/PayPalClient.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.paypal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * PayPal REST (Subscriptions v1, Notifications v1) con {@link HttpClient}, como los demás proveedores. Token OAuth cacheado hasta
 * 60 s antes de caducar y ligado a las credenciales (cambiarlas lo invalida). Nunca se registran credenciales, tokens ni cuerpos.
 */
@Component
public class PayPalClient {

    private static final Logger log = LoggerFactory.getLogger(PayPalClient.class);
    public static final List<String> WEBHOOK_EVENTS = List.of("BILLING.SUBSCRIPTION.ACTIVATED", "BILLING.SUBSCRIPTION.UPDATED",
            "BILLING.SUBSCRIPTION.RE-ACTIVATED", "BILLING.SUBSCRIPTION.CANCELLED", "BILLING.SUBSCRIPTION.SUSPENDED", "BILLING.SUBSCRIPTION.EXPIRED",
            "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "PAYMENT.SALE.COMPLETED", "PAYMENT.SALE.REFUNDED", "PAYMENT.SALE.REVERSED");

    public record Subscription(String id, String status, String approveUrl, Instant startTime, Instant nextBillingTime, String planId) { }
    public record Webhook(String id, String url) { }
    private record Token(String value, Instant expiresAt, int credentialsHash) { }

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper mapper;
    private final PayPalConfigProvider config;
    private final BillingProperties props;
    private final AtomicReference<Token> token = new AtomicReference<>();

    public PayPalClient(ObjectMapper mapper, PayPalConfigProvider config, BillingProperties props) {
        this.mapper = mapper;
        this.config = config;
        this.props = props;
    }

    public String token(PayPalConfig c) {
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);
        int hash = Objects.hash(c.clientId(), c.clientSecret(), c.mode());
        Token t = token.get();
        if (t != null && t.credentialsHash() == hash && Instant.now().isBefore(t.expiresAt())) return t.value();
        String basic = Base64.getEncoder().encodeToString((c.clientId() + ":" + c.clientSecret()).getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder(URI.create(config.apiBaseUrl(c) + "/v1/oauth2/token")).timeout(props.paypal().timeout())
                .header("Authorization", "Basic " + basic).header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials")).build();
        JsonNode n = send(req, "token");
        long ttl = Math.max(60, n.path("expires_in").asLong(300) - 60);
        Token fresh = new Token(n.path("access_token").asString(), Instant.now().plusSeconds(ttl), hash);
        token.set(fresh);
        return fresh.value();
    }

    public String createProduct(PayPalConfig c, String name) {
        ObjectNode body = mapper.createObjectNode().put("name", name).put("type", "SERVICE").put("category", "EDUCATIONAL_AND_TEXTBOOKS");
        return call(c, "POST", "/v1/catalogs/products", body, "createProduct").path("id").asString();
    }

    /** interval: MONTH o YEAR. Precio en centavos USD. Reintento de cobro: PayPal suspende tras 2 fallos. */
    public String createPlan(PayPalConfig c, String productId, String name, int priceCents, String interval) {
        String price = String.format(java.util.Locale.ROOT, "%d.%02d", priceCents / 100, priceCents % 100);
        ObjectNode body = mapper.createObjectNode().put("product_id", productId).put("name", name).put("status", "ACTIVE");
        ObjectNode cycle = body.putArray("billing_cycles").addObject();
        cycle.putObject("frequency").put("interval_unit", interval).put("interval_count", 1);
        cycle.put("tenure_type", "REGULAR").put("sequence", 1).put("total_cycles", 0);
        cycle.putObject("pricing_scheme").putObject("fixed_price").put("value", price).put("currency_code", "USD");
        body.putObject("payment_preferences").put("auto_bill_outstanding", true).put("setup_fee_failure_action", "CONTINUE").put("payment_failure_threshold", 2);
        return call(c, "POST", "/v1/billing/plans", body, "createPlan").path("id").asString();
    }

    public Subscription createSubscription(PayPalConfig c, String planId, String customId, Instant startTime, String returnUrl, String cancelUrl) {
        ObjectNode body = mapper.createObjectNode().put("plan_id", planId).put("custom_id", customId);
        if (startTime != null && startTime.isAfter(Instant.now().plusSeconds(60))) body.put("start_time", startTime.toString());
        body.putObject("application_context").put("brand_name", "Aulas Virtuales").put("user_action", "SUBSCRIBE_NOW")
                .put("return_url", returnUrl).put("cancel_url", cancelUrl);
        return subscription(call(c, "POST", "/v1/billing/subscriptions", body, "createSubscription"));
    }

    public Subscription getSubscription(PayPalConfig c, String id) {
        return subscription(call(c, "GET", "/v1/billing/subscriptions/" + id, null, "getSubscription"));
    }

    public void cancelSubscription(PayPalConfig c, String id, String reason) {
        call(c, "POST", "/v1/billing/subscriptions/" + id + "/cancel", mapper.createObjectNode().put("reason", reason), "cancelSubscription");
    }

    /** Verificación por la API de PayPal con el cuerpo tal cual llegó (bytes, sin reserializar). Cualquier fallo ⇒ false. */
    public boolean verifyWebhookSignature(PayPalConfig c, Map<String, String> headers, byte[] rawBody) {
        if (!c.configured() || !c.webhookConfigured()) return false;
        String[] required = {"PAYPAL-AUTH-ALGO", "PAYPAL-CERT-URL", "PAYPAL-TRANSMISSION-ID", "PAYPAL-TRANSMISSION-SIG", "PAYPAL-TRANSMISSION-TIME"};
        for (String h : required) if (headers.get(h) == null || headers.get(h).isBlank()) return false;
        String json = "{\"auth_algo\":" + q(headers.get("PAYPAL-AUTH-ALGO")) + ",\"cert_url\":" + q(headers.get("PAYPAL-CERT-URL"))
                + ",\"transmission_id\":" + q(headers.get("PAYPAL-TRANSMISSION-ID")) + ",\"transmission_sig\":" + q(headers.get("PAYPAL-TRANSMISSION-SIG"))
                + ",\"transmission_time\":" + q(headers.get("PAYPAL-TRANSMISSION-TIME")) + ",\"webhook_id\":" + q(c.webhookId())
                + ",\"webhook_event\":" + new String(rawBody, StandardCharsets.UTF_8) + "}";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(config.apiBaseUrl(c) + "/v1/notifications/verify-webhook-signature")).timeout(props.paypal().timeout())
                    .header("Authorization", "Bearer " + token(c)).header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
            return "SUCCESS".equals(send(req, "verifyWebhookSignature").path("verification_status").asString());
        } catch (DomainException e) {
            return false;
        }
    }

    public String createWebhook(PayPalConfig c, String url, List<String> eventTypes) {
        ObjectNode body = mapper.createObjectNode().put("url", url);
        var types = body.putArray("event_types");
        eventTypes.forEach(t -> types.addObject().put("name", t));
        return call(c, "POST", "/v1/notifications/webhooks", body, "createWebhook").path("id").asString();
    }

    public List<Webhook> listWebhooks(PayPalConfig c) {
        List<Webhook> out = new ArrayList<>();
        for (JsonNode w : call(c, "GET", "/v1/notifications/webhooks", null, "listWebhooks").path("webhooks")) out.add(new Webhook(w.path("id").asString(), w.path("url").asString()));
        return out;
    }

    private Subscription subscription(JsonNode n) {
        String approve = null;
        for (JsonNode l : n.path("links")) if ("approve".equals(l.path("rel").asString())) approve = l.path("href").asString();
        return new Subscription(n.path("id").asString(), n.path("status").asString(), approve, instant(n.path("start_time")),
                instant(n.path("billing_info").path("next_billing_time")), n.path("plan_id").asString(null));
    }

    private static Instant instant(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) return null;
        try { return Instant.parse(n.asString()); } catch (java.time.format.DateTimeParseException e) { return null; }
    }

    private JsonNode call(PayPalConfig c, String method, String path, JsonNode body, String op) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(config.apiBaseUrl(c) + path)).timeout(props.paypal().timeout())
                .header("Authorization", "Bearer " + token(c)).header("Accept", "application/json");
        if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
        else b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8));
        return send(b.build(), op);
    }

    private JsonNode send(HttpRequest req, String op) {
        HttpResponse<byte[]> r;
        try {
            r = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            log.warn("PayPal {}: sin respuesta ({})", op, e.getClass().getSimpleName());
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DomainException(ErrorCode.PAYPAL_ERROR);
        }
        if (r.statusCode() / 100 != 2) {
            log.warn("PayPal {}: HTTP {}", op, r.statusCode());   // sin cuerpo: puede llevar datos del comprador
            throw new DomainException(ErrorCode.PAYPAL_ERROR).withProperty("op", op).withProperty("status", r.statusCode());
        }
        if (r.body().length == 0) return mapper.createObjectNode();
        return mapper.readTree(r.body());
    }

    private static String q(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                default -> { if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch)); else sb.append(ch); }
            }
        }
        return sb.append('"').toString();
    }
}
```

> `DomainException` lleva el código en el mensaje (`hasMessageContaining("PAYPAL_ERROR")` en la prueba): comprobar `DomainException.getMessage()`; si solo expone `code()`, cambiar la aserción a `.extracting("code").isEqualTo(ErrorCode.PAYPAL_ERROR)`.

- [ ] **Step 6: Controlador del portal**

`B/billing/internal/web/BillingDtos.java` (parte PayPal; las demás partes se añaden en tareas posteriores):

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class BillingDtos {
    private BillingDtos() { }

    public record PayPalView(List<SettingView> fields, String mode, boolean configured, boolean webhookConfigured, String webhookUrl) { }

    /** PUT parcial: no secreto en blanco = borrar; secreto en blanco u omitido = conservar; null = sin cambio. */
    public record PayPalUpdate(@Size(max = 16) String mode, @Size(max = 128) String clientId, @Size(max = 128) String clientSecret,
                               @Size(max = 32) String webhookId, @Size(max = 64) String productId) {
        public Map<String, String> toValues() {
            Map<String, String> m = new HashMap<>();
            if (mode != null) m.put(SettingKeys.PAYPAL_MODE, mode.trim());
            if (clientId != null) m.put(SettingKeys.PAYPAL_CLIENT_ID, clientId.trim());
            if (clientSecret != null && !clientSecret.isBlank()) m.put(SettingKeys.PAYPAL_CLIENT_SECRET, clientSecret.trim());
            if (webhookId != null) m.put(SettingKeys.PAYPAL_WEBHOOK_ID, webhookId.trim());
            if (productId != null) m.put(SettingKeys.PAYPAL_PRODUCT_ID, productId.trim());
            return m;
        }
    }

    public record PayPalTestRequest(PayPalUpdate settings) { }
    public record PayPalTestResult(boolean ok, String message, long elapsedMs) { }
    public record WebhookRegistration(String webhookId, String url, boolean created) { }
}
```

`B/billing/internal/web/PlatformPayPalController.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.paypal.BillingProperties;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PayPalTestRequest;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PayPalTestResult;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PayPalUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PayPalView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.WebhookRegistration;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Pantalla «PayPal» del portal: mismo patrón que /settings/mail (secreto en blanco = conservar; test no persiste). */
@RestController
@RequestMapping("/api/platform/settings/paypal")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformPayPalController {

    private final PlatformSettings settings;
    private final PayPalConfigProvider config;
    private final PayPalClient client;
    private final BillingProperties props;

    public PlatformPayPalController(PlatformSettings settings, PayPalConfigProvider config, PayPalClient client, BillingProperties props) {
        this.settings = settings;
        this.config = config;
        this.client = client;
        this.props = props;
    }

    @GetMapping
    public PayPalView get() {
        PayPalConfig c = config.current();
        return new PayPalView(settings.view(SettingKeys.PAYPAL), c.mode(), c.configured(), c.webhookConfigured(), props.webhookUrl());
    }

    @PutMapping
    public PayPalView update(@Valid @RequestBody PayPalUpdate body) {
        Map<String, String> values = body.toValues();
        values.forEach(settings::validate);
        settings.update(actor(), values);
        return get();
    }

    @PostMapping("/test")
    public PayPalTestResult test(@Valid @RequestBody(required = false) PayPalTestRequest body) {
        PayPalConfig c = config.fresh();
        if (body != null && body.settings() != null) {
            Map<String, String> v = body.settings().toValues();
            v.forEach(settings::validate);
            c = new PayPalConfig(v.getOrDefault(SettingKeys.PAYPAL_MODE, c.mode()), v.getOrDefault(SettingKeys.PAYPAL_CLIENT_ID, c.clientId()),
                    v.getOrDefault(SettingKeys.PAYPAL_CLIENT_SECRET, c.clientSecret()), v.getOrDefault(SettingKeys.PAYPAL_WEBHOOK_ID, c.webhookId()), c.productId());
        }
        long t0 = System.nanoTime();
        PayPalTestResult r;
        try {
            client.token(c);
            r = new PayPalTestResult(true, "Credenciales válidas (" + c.mode() + ")", (System.nanoTime() - t0) / 1_000_000);
        } catch (DomainException e) {
            r = new PayPalTestResult(false, "PayPal rechazó las credenciales o no respondió (" + e.code().slug() + ")", (System.nanoTime() - t0) / 1_000_000);
        }
        settings.recordAudit(actor(), "paypal.test", null, "mode=" + c.mode() + " ok=" + r.ok() + " ms=" + r.elapsedMs());
        return r;
    }

    /** Crea el webhook en PayPal con la URL pública de la API (o reutiliza el que ya apunta ahí) y guarda su id. */
    @PostMapping("/webhook")
    public WebhookRegistration registerWebhook() {
        PayPalConfig c = config.fresh();
        String url = props.webhookUrl();
        String existing = client.listWebhooks(c).stream().filter(w -> url.equals(w.url())).map(PayPalClient.Webhook::id).findFirst().orElse(null);
        boolean created = existing == null;
        String id = created ? client.createWebhook(c, url, PayPalClient.WEBHOOK_EVENTS) : existing;
        settings.update(actor(), Map.of(SettingKeys.PAYPAL_WEBHOOK_ID, id));
        settings.recordAudit(actor(), "paypal.webhook.register", SettingKeys.PAYPAL_WEBHOOK_ID, "created=" + created + " url=" + url);
        return new WebhookRegistration(id, url, created);
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
```

`RateLimitFilter.java`: añadir `"/api/platform/settings/paypal/test", 10,` al mapa `limits`.

- [ ] **Step 7: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='PayPalClientTest,PlatformPayPalControllerTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java backend/src/main/resources/application.yml backend/src/test
git commit -m "feat(billing): cliente PayPal con token cacheado, verificación de webhook y pantalla PayPal del portal; FakePayPal para pruebas

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 5: Catálogo de planes: precios, planes PayPal perezosos, endpoint público y CRUD del portal

**Files:**
- Create: `B/billing/internal/PlanCatalogService.java`
- Create: `B/billing/internal/web/PublicPlansController.java`, `B/billing/internal/web/PlatformBillingController.java` (parte planes y ajustes)
- Modify: `B/billing/internal/web/BillingDtos.java` (DTOs de planes y ajustes)
- Test: `T/billing/internal/PlanCatalogTest.java`

**Interfaces:**
- Produces:
  - `PlanCatalogService`: `record PriceView(String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, int annualPriceCents, boolean annualAllowed, boolean active, String description)`; `List<PriceView> publicPlans()` (solo activos), `List<PriceView> allPlans()`, `Optional<BillingPlanStore.Plan> activeByCode(String)`, `int priceCents(Plan, SubscriptionPeriod)`, `String paypalPlanId(PayPalConfig, Plan, SubscriptionPeriod)` (crea producto/plan en PayPal si faltan, bajo `BillingPlanStore.lock`), `Plan create(PlanCreate)`, `Plan update(UUID, PlanUpdate)`, `void updateSettings(Map<String,String>)`.
  - `BillingDtos.PlanCreate(code, name, kind, maxUsers, monthlyPriceCents, annualAllowed, active, sortOrder, description)`, `PlanUpdate(name, maxUsers, monthlyPriceCents, annualAllowed, active, sortOrder, description)` (todos opcionales salvo validación), `PublicPlans(List<PriceView> plans, int annualDiscountPct, String salesContactUrl)`, `BillingSettingsView(annualDiscountPct, graceDays, salesContactUrl, payoutFeePct)`, `BillingSettingsUpdate(Integer annualDiscountPct, Integer graceDays, String salesContactUrl, Integer payoutFeePct)`.
  - HTTP: `GET /api/public/plans`; `GET/PUT /api/platform/billing/settings`; `GET/POST /api/platform/billing/plans`, `PATCH /api/platform/billing/plans/{id}`.

- [ ] **Step 1: Prueba**

`T/billing/internal/PlanCatalogTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlanCatalogTest extends BillingTestSupport {

    @Autowired PlanCatalogService catalog;
    @Autowired PayPalConfigProvider config;

    @Test
    void publicPlansExposeMonthlyAndAnnualPricesWithDefaultDiscount() {
        MvcTestResult r = mvc.get().uri("/api/public/plans").header("Host", PLATFORM_HOST).exchange();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String body = TenantApi.body(r);
        assertThat(body).contains("\"annualDiscountPct\":15").contains("\"code\":\"BASIC\"").contains("\"annualPriceCents\":20400")   // 2000*12*0.85
                .doesNotContain("\"code\":\"COMMUNITY\"");
        assertThat(mvc.get().uri("/api/public/plans").header("Host", t.host()).exchange().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void changingTheDiscountOrThePriceInvalidatesPayPalPlans() {
        var basic = plans.byCode("BASIC").orElseThrow();
        String monthly = catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.MONTHLY);
        String annual = catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.ANNUAL);
        assertThat(catalog.paypalPlanId(config.fresh(), basic, SubscriptionPeriod.MONTHLY)).isEqualTo(monthly);   // reutiliza
        assertThat(FakePayPal.get().planCount()).isEqualTo(2);
        assertThat(settings.fresh().values()).containsKey(SettingKeys.PAYPAL_PRODUCT_ID);

        assertThat(platformPut("/api/platform/billing/settings", "{\"annualDiscountPct\":20}").getResponse().getStatus()).isEqualTo(200);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.ANNUAL)).isNotEqualTo(annual);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.MONTHLY)).isEqualTo(monthly);

        assertThat(platformPatch("/api/platform/billing/plans/" + basic.id(), "{\"monthlyPriceCents\":2500}").getResponse().getStatus()).isEqualTo(200);
        assertThat(catalog.paypalPlanId(config.fresh(), plans.byCode("BASIC").orElseThrow(), SubscriptionPeriod.MONTHLY)).isNotEqualTo(monthly);
        settings.update(rootId, Map.of(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, "15"));
        platformPatch("/api/platform/billing/plans/" + basic.id(), "{\"monthlyPriceCents\":2000}");
    }

    @Test
    void portalCreatesAndEditsPlansButNeverDeactivatesFree() {
        MvcTestResult c = platformPost("/api/platform/billing/plans", "{\"code\":\"ENTERPRISE\",\"name\":\"Enterprise 500\",\"kind\":\"TIERED\",\"maxUsers\":500,\"monthlyPriceCents\":40000,\"annualAllowed\":true,\"active\":false,\"sortOrder\":45}");
        assertThat(c.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.body(platformGet("/api/platform/billing/plans"))).contains("ENTERPRISE");
        assertThat(TenantApi.body(mvc.get().uri("/api/public/plans").header("Host", PLATFORM_HOST).exchange())).doesNotContain("ENTERPRISE");
        var free = plans.free();
        assertThat(platformPatch("/api/platform/billing/plans/" + free.id(), "{\"active\":false}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost("/api/platform/billing/plans", "{\"code\":\"bad code\",\"name\":\"x\",\"kind\":\"TIERED\",\"maxUsers\":1,\"monthlyPriceCents\":1}").getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("billing.plan.create");
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PlanCatalogTest`
Expected: FAIL de compilación.

- [ ] **Step 3: Servicio**

`B/billing/internal/PlanCatalogService.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanCreate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanUpdate;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Precios (anual derivado), creación perezosa de producto y planes en PayPal, y administración de planes (spec §5, §11). */
@Service
public class PlanCatalogService {

    public record PriceView(String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, int annualPriceCents,
                            boolean annualAllowed, boolean active, String description) { }

    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,31}$");
    /** El ajuste `paypal.product_id` lo escribe la app pública en nombre de nadie: actor nulo no es válido; se usa el primer platform_user si hace falta. */
    private final BillingPlanStore plans;
    private final BillingSettings settings;
    private final PlatformSettings platformSettings;
    private final PayPalClient paypal;

    PlanCatalogService(BillingPlanStore plans, BillingSettings settings, PlatformSettings platformSettings, PayPalClient paypal) {
        this.plans = plans;
        this.settings = settings;
        this.platformSettings = platformSettings;
        this.paypal = paypal;
    }

    public PriceView view(Plan p) {
        return new PriceView(p.code(), p.name(), p.kind(), p.maxUsers(), p.monthlyPriceCents(), settings.annualPriceCents(p.monthlyPriceCents()),
                p.annualAllowed(), p.active(), p.description());
    }

    public List<PriceView> publicPlans() { return plans.all().stream().filter(Plan::active).map(this::view).toList(); }
    public List<PriceView> allPlans() { return plans.all().stream().map(this::view).toList(); }
    public Optional<Plan> activeByCode(String code) { return plans.byCode(code).filter(Plan::active); }

    public int priceCents(Plan p, SubscriptionPeriod period) {
        return period == SubscriptionPeriod.ANNUAL ? settings.annualPriceCents(p.monthlyPriceCents()) : p.monthlyPriceCents();
    }

    /** Id del plan en PayPal para (plan, periodo); lo crea si falta, con bloqueo por plan para que dos réplicas no creen dos. */
    @Transactional
    public String paypalPlanId(PayPalConfig c, Plan plan, SubscriptionPeriod period) {
        plans.lock(plan.id());
        Plan fresh = plans.byId(plan.id()).orElseThrow();
        String existing = period == SubscriptionPeriod.ANNUAL ? fresh.paypalPlanAnnualId() : fresh.paypalPlanMonthlyId();
        if (existing != null) return existing;
        String productId = c.productId();
        if (productId == null || productId.isBlank()) {
            productId = paypal.createProduct(c, "Aulas Virtuales");
            platformSettings.update(actorForSystemWrites(), Map.of(SettingKeys.PAYPAL_PRODUCT_ID, productId));
        }
        String name = "Aulas Virtuales · " + fresh.name() + (period == SubscriptionPeriod.ANNUAL ? " (anual)" : " (mensual)");
        String id = paypal.createPlan(c, productId, name, priceCents(fresh, period), period == SubscriptionPeriod.ANNUAL ? "YEAR" : "MONTH");
        plans.setPayPalPlanId(fresh.id(), period == SubscriptionPeriod.ANNUAL, id);
        return id;
    }

    /** `platform_setting.updated_by` referencia platform_user: la app pública escribe como el primer administrador de plataforma. */
    private UUID actorForSystemWrites() {
        return platformSettings.recentAudit(1).stream().map(a -> a.actor()).findFirst().orElseGet(() -> firstPlatformUser());
    }

    private UUID firstPlatformUser() {
        throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);   // sin ningún superadmin no hay quien haya configurado PayPal
    }

    @Transactional
    public Plan create(PlanCreate in) {
        if (in.code() == null || !CODE.matcher(in.code()).matches()) throw new DomainException(ErrorCode.VALIDATION, "code");
        if (in.kind() == PlanKind.FREE) throw new DomainException(ErrorCode.VALIDATION, "kind: ya existe el plan gratuito");
        if (in.kind() == PlanKind.COMMUNITY && in.maxUsers() != null) throw new DomainException(ErrorCode.VALIDATION, "maxUsers: Comunidad no tiene tope");
        if (in.kind() == PlanKind.TIERED && (in.maxUsers() == null || in.maxUsers() < 1)) throw new DomainException(ErrorCode.VALIDATION, "maxUsers");
        if (plans.byCode(in.code()).isPresent()) throw new DomainException(ErrorCode.CONFLICT);
        Plan p = new Plan(UUID.randomUUID(), in.code(), in.name().trim(), in.kind(), in.maxUsers(), in.monthlyPriceCents(),
                in.annualAllowed() == null || in.annualAllowed(), in.active() != null && in.active(), in.sortOrder() == null ? 100 : in.sortOrder(),
                in.description(), null, null);
        plans.insert(p);
        return p;
    }

    @Transactional
    public Plan update(UUID id, PlanUpdate in) {
        Plan p = plans.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (p.kind() == PlanKind.FREE && Boolean.FALSE.equals(in.active())) throw new DomainException(ErrorCode.VALIDATION, "active: el plan gratuito no se desactiva");
        if (p.kind() == PlanKind.FREE && in.monthlyPriceCents() != null && in.monthlyPriceCents() != 0) throw new DomainException(ErrorCode.VALIDATION, "monthlyPriceCents: el plan gratuito vale 0");
        Integer maxUsers = in.maxUsers() != null ? in.maxUsers() : p.maxUsers();
        if (p.kind() == PlanKind.COMMUNITY) maxUsers = null;
        if (p.kind() != PlanKind.COMMUNITY && (maxUsers == null || maxUsers < 1)) throw new DomainException(ErrorCode.VALIDATION, "maxUsers");
        int price = in.monthlyPriceCents() != null ? in.monthlyPriceCents() : p.monthlyPriceCents();
        Plan updated = new Plan(p.id(), p.code(), in.name() != null ? in.name().trim() : p.name(), p.kind(), maxUsers, price,
                in.annualAllowed() != null ? in.annualAllowed() : p.annualAllowed(), in.active() != null ? in.active() : p.active(),
                in.sortOrder() != null ? in.sortOrder() : p.sortOrder(), in.description() != null ? in.description() : p.description(),
                p.paypalPlanMonthlyId(), p.paypalPlanAnnualId());
        plans.update(updated, price != p.monthlyPriceCents());
        return plans.byId(id).orElseThrow();
    }

    /** Ajustes `billing.*`; cambiar el descuento anual invalida los planes anuales de PayPal (spec §5). */
    @Transactional
    public void updateSettings(UUID actor, Map<String, String> values) {
        values.forEach(platformSettings::validate);
        boolean discountChanged = values.containsKey(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT)
                && !values.get(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT).equals(String.valueOf(settings.annualDiscountPct()));
        platformSettings.update(actor, values);
        if (discountChanged) plans.clearAnnualPayPalIds();
    }
}
```

> `actorForSystemWrites`: `PlatformSettings.update` exige un `platform_user` como actor (FK `updated_by`). En la app pública no hay principal de plataforma; se usa el actor de la última entrada de auditoría (quien configuró PayPal). Si `AuditEntry` no expone `actor()` como UUID (en `settings.AuditEntry` es `actor`), adaptar el getter. Alternativa más limpia si existe: `PlatformAccounts.anyAdminId()`; usarla si `platform` ya la ofrece.

- [ ] **Step 4: DTOs y controladores**

Añadir a `BillingDtos`:

```java
    public record PlanCreate(@NotBlank @Size(max = 32) String code, @NotBlank @Size(max = 80) String name, @NotNull PlanKind kind,
                             @Min(1) Integer maxUsers, @NotNull @Min(0) @Max(100_000_000) Integer monthlyPriceCents, Boolean annualAllowed,
                             Boolean active, @Min(0) Integer sortOrder, @Size(max = 500) String description) { }
    public record PlanUpdate(@Size(max = 80) String name, @Min(1) Integer maxUsers, @Min(0) @Max(100_000_000) Integer monthlyPriceCents,
                             Boolean annualAllowed, Boolean active, @Min(0) Integer sortOrder, @Size(max = 500) String description) { }
    public record PlanView(UUID id, String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, int annualPriceCents,
                           boolean annualAllowed, boolean active, int sortOrder, String description, boolean paypalMonthlyReady, boolean paypalAnnualReady) { }
    public record PublicPlans(List<PlanCatalogService.PriceView> plans, int annualDiscountPct, String salesContactUrl) { }
    public record BillingSettingsView(int annualDiscountPct, int graceDays, String salesContactUrl, int payoutFeePct) { }
    public record BillingSettingsUpdate(@Min(0) @Max(90) Integer annualDiscountPct, @Min(0) @Max(30) Integer graceDays,
                                        @Size(max = 300) String salesContactUrl, @Min(0) @Max(50) Integer payoutFeePct) {
        public Map<String, String> toValues() {
            Map<String, String> m = new HashMap<>();
            if (annualDiscountPct != null) m.put(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, annualDiscountPct.toString());
            if (graceDays != null) m.put(SettingKeys.BILLING_GRACE_DAYS, graceDays.toString());
            if (salesContactUrl != null) m.put(SettingKeys.BILLING_SALES_CONTACT_URL, salesContactUrl.trim());
            if (payoutFeePct != null) m.put(SettingKeys.BILLING_PAYOUT_FEE_PCT, payoutFeePct.toString());
            return m;
        }
    }
```

(imports: `jakarta.validation.constraints.*`, `java.util.UUID`, `cloud.aulasvirtuales.lms.billing.PlanKind`, `cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService`).

`B/billing/internal/web/PublicPlansController.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.BillingSettings;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PublicPlans;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Planes activos con precios para la landing y la pantalla de la institución. Válido en cualquier host (la landing es el apex). */
@RestController
public class PublicPlansController {
    private final PlanCatalogService catalog;
    private final BillingSettings settings;

    public PublicPlansController(PlanCatalogService catalog, BillingSettings settings) { this.catalog = catalog; this.settings = settings; }

    @GetMapping("/api/public/plans")
    public ResponseEntity<PublicPlans> plans() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic())
                .body(new PublicPlans(catalog.publicPlans(), settings.annualDiscountPct(), settings.salesContactUrl().orElse(null)));
    }
}
```

`B/billing/internal/web/PlatformBillingController.java` (se amplía en las Tareas 9 y 10):

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore;
import cloud.aulasvirtuales.lms.billing.internal.BillingSettings;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.BillingSettingsUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.BillingSettingsView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanCreate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PlanView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Portal: planes, ajustes de cobros (y, en tareas posteriores, suscripciones, pagos y cupones). Toda mutación audita. */
@RestController
@RequestMapping("/api/platform/billing")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformBillingController {

    private final PlanCatalogService catalog;
    private final BillingPlanStore plans;
    private final BillingSettings settings;
    private final PlatformSettings platformSettings;

    public PlatformBillingController(PlanCatalogService catalog, BillingPlanStore plans, BillingSettings settings, PlatformSettings platformSettings) {
        this.catalog = catalog;
        this.plans = plans;
        this.settings = settings;
        this.platformSettings = platformSettings;
    }

    @GetMapping("/settings")
    public BillingSettingsView getSettings() {
        return new BillingSettingsView(settings.annualDiscountPct(), settings.graceDays(), settings.salesContactUrl().orElse(null), settings.payoutFeePct());
    }

    @PutMapping("/settings")
    public BillingSettingsView updateSettings(@Valid @RequestBody BillingSettingsUpdate body) {
        catalog.updateSettings(actor(), body.toValues());
        platformSettings.recordAudit(actor(), "billing.settings.update", null, String.join(",", body.toValues().keySet()));
        return getSettings();
    }

    @GetMapping("/plans")
    public List<PlanView> listPlans() { return plans.all().stream().map(this::view).toList(); }

    @PostMapping("/plans")
    @ResponseStatus(HttpStatus.CREATED)
    public PlanView createPlan(@Valid @RequestBody PlanCreate body) {
        BillingPlanStore.Plan p = catalog.create(body);
        platformSettings.recordAudit(actor(), "billing.plan.create", p.code(), "max=" + p.maxUsers() + " price=" + p.monthlyPriceCents());
        return view(p);
    }

    @PatchMapping("/plans/{id}")
    public PlanView updatePlan(@PathVariable UUID id, @Valid @RequestBody PlanUpdate body) {
        BillingPlanStore.Plan p = catalog.update(id, body);
        platformSettings.recordAudit(actor(), "billing.plan.update", p.code(), "max=" + p.maxUsers() + " price=" + p.monthlyPriceCents() + " active=" + p.active());
        return view(p);
    }

    private PlanView view(BillingPlanStore.Plan p) {
        PlanCatalogService.PriceView v = catalog.view(p);
        return new PlanView(p.id(), p.code(), p.name(), p.kind(), p.maxUsers(), p.monthlyPriceCents(), v.annualPriceCents(), p.annualAllowed(), p.active(),
                p.sortOrder(), p.description(), p.paypalPlanMonthlyId() != null, p.paypalPlanAnnualId() != null);
    }

    static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
```

- [ ] **Step 5: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='PlanCatalogTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(billing): catálogo de planes con precio anual, planes PayPal perezosos, endpoint público y administración en el portal

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 6: Ciclo de vida de la suscripción: checkout, retorno, conciliación, cancelación y API de la institución

**Files:**
- Create: `B/billing/internal/SubscriptionService.java`, `B/billing/internal/PaymentStore.java`
- Create: `B/billing/internal/web/TenantBillingController.java`
- Modify: `B/billing/internal/web/BillingDtos.java` (DTOs de la institución)
- Modify: `B/auth/internal/security/RateLimitFilter.java` (`/api/tenant/billing/checkout` → 10)
- Test: `T/billing/internal/SubscriptionFlowTest.java`

**Interfaces:**
- Produces:
  - `SubscriptionService`: `record Checkout(UUID subscriptionId, String approveUrl)`; `Checkout checkout(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period)`; `SubscriptionStore.Sub afterReturn(UUID tenantId, UUID subscriptionId)`; `SubscriptionStore.Sub reconcile(SubscriptionStore.Sub)`; `void cancel(UUID tenantId)`; `SubscriptionStore.Sub grantManual(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period, Instant periodEnd, String note)`; `void revokeManual(UUID tenantId)`; `record Overview(Entitlement entitlement, Sub current, Sub scheduled, List<PaymentStore.Payment> payments, boolean paypalConfigured)`; `Overview overview(UUID tenantId)`; `void expire(Sub)` y `void markPastDue(Sub)` (las usan el webhook y el repaso).
  - `PaymentStore`: `record Payment(UUID id, UUID tenantId, UUID subscriptionId, String kind, int amountCents, String paypalSaleId, String status, Instant paidAt, Instant refundedAt)`; `boolean insertIfAbsent(Payment)` (`ON CONFLICT (paypal_sale_id) DO NOTHING`), `List<Payment> ofTenant(UUID, int limit)`, `List<Payment> page(Instant from, Instant to, UUID tenantId, int page, int size)`, `boolean markRefunded(UUID id)`, `Optional<Payment> bySaleId(String)`.
  - HTTP (`@perm.has('billing:manage')`): `GET /api/tenant/billing`, `POST /api/tenant/billing/checkout {planCode, period}`, `POST /api/tenant/billing/return {subscriptionId}`, `POST /api/tenant/billing/cancel`.
  - `BillingDtos.SubscriptionView(id, planCode, planName, period, source, status, effectiveFrom, currentPeriodStart, currentPeriodEnd, cancelAtPeriodEnd)`, `BillingOverview(Entitlement entitlement, SubscriptionView current, SubscriptionView scheduled, List<PlanCatalogService.PriceView> plans, int annualDiscountPct, String salesContactUrl, List<PaymentView> payments, boolean paypalConfigured)`, `PaymentView(id, amountCents, status, paidAt, planCode)`, `CheckoutRequest(planCode, period)`, `CheckoutResponse(subscriptionId, approveUrl)`, `ReturnRequest(subscriptionId)`.

- [ ] **Step 1: Prueba de flujo**

`T/billing/internal/SubscriptionFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class SubscriptionFlowTest extends BillingTestSupport {

    private String checkout(String plan, String period) {
        MvcTestResult r = api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"" + plan + "\",\"period\":\"" + period + "\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.approveUrl")).startsWith(FakePayPal.get().baseUrl() + "/approve/");
        return TenantApi.json(r, "$.subscriptionId");
    }

    private String paypalIdOf(String subscriptionId) { return subs.byId(java.util.UUID.fromString(subscriptionId)).orElseThrow().paypalSubscriptionId(); }

    private void approveAndReturn(String subscriptionId) {
        FakePayPal.get().activate(paypalIdOf(subscriptionId));
        assertThat(api.post(admin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + subscriptionId + "\"}").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void freeTenantSubscribesToBasicAndBecomesActiveOnReturn() {
        String id = checkout("BASIC", "MONTHLY");
        assertThat(subs.byId(java.util.UUID.fromString(id)).orElseThrow().status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
        approveAndReturn(id);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<Boolean>json(o, "$.entitlement.aiEnabled")).isTrue();
        assertThat(TenantApi.<String>json(o, "$.current.status")).isEqualTo("ACTIVE");
        assertThat(TenantApi.<String>json(o, "$.current.currentPeriodEnd")).isNotNull();
        assertThat(TenantApi.<String>json(api.get(admin, "/api/auth/me"), "$.entitlement.planCode")).isEqualTo("BASIC");
    }

    @Test
    void upgradeAppliesImmediatelyAndStartsBillingAtPeriodEndOfTheOldOne() {
        String basic = checkout("BASIC", "MONTHLY");
        approveAndReturn(basic);
        Instant basicEnd = subs.byId(java.util.UUID.fromString(basic)).orElseThrow().currentPeriodEnd();
        String pro = checkout("PRO", "MONTHLY");
        FakePayPal.FakeSub created = FakePayPal.get().subscription(paypalIdOf(pro)).orElseThrow();
        assertThat(created.startTime()).isCloseTo(basicEnd, org.assertj.core.api.Assertions.within(2, java.time.temporal.ChronoUnit.SECONDS));
        approveAndReturn(pro);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");
        assertThat(subs.byId(java.util.UUID.fromString(basic)).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(FakePayPal.get().subscription(paypalIdOf(basic)).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void downgradeAppliesAtPeriodEndAndShowsAsScheduled() {
        String pro = checkout("PRO", "MONTHLY");
        approveAndReturn(pro);
        String basic = checkout("BASIC", "ANNUAL");
        approveAndReturn(basic);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("PRO");
        assertThat(TenantApi.<Boolean>json(o, "$.current.cancelAtPeriodEnd")).isTrue();
        assertThat(TenantApi.<String>json(o, "$.scheduled.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<String>json(o, "$.scheduled.period")).isEqualTo("ANNUAL");
    }

    @Test
    void cancelKeepsTheRightUntilPeriodEnd() {
        String basic = checkout("BASIC", "MONTHLY");
        approveAndReturn(basic);
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("BASIC");
        assertThat(TenantApi.<Boolean>json(o, "$.entitlement.cancelAtPeriodEnd")).isTrue();
        assertThat(api.post(admin, "/api/tenant/billing/cancel", "{}").getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void checkoutValidatesPlanPeriodAndConfiguration() {
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"COMMUNITY\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(422);   // inactivo
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"FREE\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(422);
        platformPatch("/api/platform/billing/plans/" + plans.byCode("COMMUNITY").orElseThrow().id(), "{\"active\":true}");
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"COMMUNITY\",\"period\":\"ANNUAL\"}").getResponse().getStatus()).isEqualTo(422);   // solo mensual
        platformPatch("/api/platform/billing/plans/" + plans.byCode("COMMUNITY").orElseThrow().id(), "{\"active\":false}");
        String first = checkout("BASIC", "MONTHLY");
        assertThat(checkout("BASIC", "MONTHLY")).isEqualTo(first);   // PENDING reciente del mismo plan: se reutiliza
        settings.clear(rootId, cloud.aulasvirtuales.lms.settings.SettingKeys.PAYPAL_CLIENT_SECRET);
        assertThat(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\"}").getResponse().getStatus()).isEqualTo(503);
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/tenant/billing"), "$.paypalConfigured")).isFalse();
    }

    @Test
    void returnRejectsSubscriptionsOfOtherTenantsAndStudentsCannotSeeBilling() {
        String id = checkout("BASIC", "MONTHLY");
        var other = fixtures.provision("bill2");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + id + "\"}").getResponse().getStatus()).isEqualTo(404);
        String student = api.createUser(admin, "alumna");
        String studentToken = api.login("alumna", "ClaveUser123");
        assertThat(api.get(studentToken, "/api/tenant/billing").getResponse().getStatus()).isEqualTo(403);
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=SubscriptionFlowTest`
Expected: FAIL de compilación.

- [ ] **Step 3: `PaymentStore`**

`B/billing/internal/PaymentStore.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Pagos recibidos ({@code billing_payment}, tabla global). */
@Component
public class PaymentStore {

    public record Payment(UUID id, UUID tenantId, UUID subscriptionId, String kind, int amountCents, String paypalSaleId, String status, Instant paidAt, Instant refundedAt) { }

    private static final String COLS = "id, tenant_id, subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at, refunded_at";
    private final JdbcClient jdbc;

    PaymentStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Payment map(ResultSet rs, int n) throws SQLException {
        return new Payment(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("subscription_id", UUID.class), rs.getString("kind"),
                rs.getInt("amount_cents"), rs.getString("paypal_sale_id"), rs.getString("status"), SubscriptionStore.ts(rs, "paid_at"), SubscriptionStore.ts(rs, "refunded_at"));
    }

    /** {@code true} si se insertó ahora; un mismo paypal_sale_id nunca entra dos veces (Review Focus 2). */
    @Transactional
    public boolean insertIfAbsent(Payment p) {
        return jdbc.sql("""
                INSERT INTO billing_payment (id, tenant_id, subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at)
                VALUES (:id, :tenant, :sub, :kind, :amount, :sale, :status, :paid) ON CONFLICT (paypal_sale_id) DO NOTHING""")
                .param("id", p.id()).param("tenant", p.tenantId()).param("sub", p.subscriptionId()).param("kind", p.kind()).param("amount", p.amountCents())
                .param("sale", p.paypalSaleId()).param("status", p.status()).param("paid", SubscriptionStore.odt(p.paidAt())).update() == 1;
    }

    @Transactional(readOnly = true)
    public List<Payment> ofTenant(UUID tenantId, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_payment WHERE tenant_id = :t ORDER BY paid_at DESC LIMIT :l").param("t", tenantId).param("l", limit).query(PaymentStore::map).list();
    }

    @Transactional(readOnly = true)
    public List<Payment> page(Instant from, Instant to, UUID tenantId, int page, int size) {
        return jdbc.sql("""
                SELECT %s FROM billing_payment WHERE (:from::timestamptz IS NULL OR paid_at >= :from) AND (:to::timestamptz IS NULL OR paid_at < :to)
                   AND (:t::uuid IS NULL OR tenant_id = :t) ORDER BY paid_at DESC OFFSET :off LIMIT :size""".formatted(COLS))
                .param("from", SubscriptionStore.odt(from)).param("to", SubscriptionStore.odt(to)).param("t", tenantId).param("off", page * size).param("size", size)
                .query(PaymentStore::map).list();
    }

    @Transactional(readOnly = true)
    public Optional<Payment> bySaleId(String saleId) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_payment WHERE paypal_sale_id = :s").param("s", saleId).query(PaymentStore::map).optional();
    }

    @Transactional
    public boolean markRefunded(UUID id) {
        return jdbc.sql("UPDATE billing_payment SET status = 'REFUNDED', refunded_at = now() WHERE id = :id AND status = 'COMPLETED'").param("id", id).update() == 1;
    }
}
```

- [ ] **Step 4: `SubscriptionService`**

`B/billing/internal/SubscriptionService.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionChanged;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Ciclo de vida de la suscripción (spec §6). Las llamadas a PayPal se hacen fuera de la transacción de escritura cuando es posible. */
@Service
public class SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);
    static final Duration PENDING_REUSE = Duration.ofHours(1);

    public record Checkout(UUID subscriptionId, String approveUrl) { }
    public record Overview(Entitlement entitlement, Sub current, Sub scheduled, List<PaymentStore.Payment> payments, boolean paypalConfigured) { }

    private final SubscriptionStore subs;
    private final BillingPlanStore plans;
    private final PlanCatalogService catalog;
    private final PaymentStore payments;
    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final EntitlementService entitlements;
    private final BillingNotifier notifier;
    private final TenantLookup tenants;
    private final ApplicationEventPublisher events;

    SubscriptionService(SubscriptionStore subs, BillingPlanStore plans, PlanCatalogService catalog, PaymentStore payments, PayPalClient paypal,
                        PayPalConfigProvider config, EntitlementService entitlements, BillingNotifier notifier, TenantLookup tenants, ApplicationEventPublisher events) {
        this.subs = subs; this.plans = plans; this.catalog = catalog; this.payments = payments; this.paypal = paypal; this.config = config;
        this.entitlements = entitlements; this.notifier = notifier; this.tenants = tenants; this.events = events;
    }

    public Overview overview(UUID tenantId) {
        Instant now = Instant.now();
        return new Overview(entitlements.current(tenantId), subs.currentOf(tenantId, now).orElse(null), subs.scheduledOf(tenantId, now).orElse(null),
                payments.ofTenant(tenantId, 50), config.current().configured());
    }

    // ------------------------------------------------------------------ checkout y retorno (spec §6.1, §6.2)

    public Checkout checkout(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period) {
        Plan plan = catalog.activeByCode(planCode).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE || plan.monthlyPriceCents() == 0) throw new DomainException(ErrorCode.VALIDATION, "planCode: use cancelar para pasar al plan gratuito");
        if (period == SubscriptionPeriod.ANNUAL && !plan.annualAllowed()) throw new DomainException(ErrorCode.VALIDATION, "period: este plan solo es mensual");
        PayPalConfig c = config.current();
        if (!c.configured()) throw new DomainException(ErrorCode.PAYPAL_NOT_CONFIGURED);

        Instant now = Instant.now();
        Optional<Sub> reusable = subs.openOf(tenantId).stream().filter(s -> s.status() == SubscriptionStatus.PENDING && s.planId().equals(plan.id())
                && s.period() == period && s.createdAt().isAfter(now.minus(PENDING_REUSE))).findFirst();
        if (reusable.isPresent()) {
            PayPalClient.Subscription again = paypal.getSubscription(c, reusable.get().paypalSubscriptionId());
            if (again.approveUrl() != null) return new Checkout(reusable.get().id(), again.approveUrl());
        }
        Optional<Sub> current = subs.currentOf(tenantId, now);
        Instant startTime = current.map(Sub::currentPeriodEnd).filter(e -> e != null && e.isAfter(now)).orElse(null);
        String hostname = tenants.byId(tenantId).orElseThrow().primaryHostname();
        String base = "https://" + hostname + "/admin/billing";
        String paypalPlanId = catalog.paypalPlanId(c, plan, period);
        PayPalClient.Subscription created = paypal.createSubscription(c, paypalPlanId, tenantId.toString(), startTime, base + "?paypal=return", base + "?paypal=cancel");
        Sub pending = new Sub(UUID.randomUUID(), tenantId, plan.id(), period, SubscriptionSource.PAYPAL, SubscriptionStatus.PENDING, created.id(),
                startTime != null ? startTime : now, null, null, false, null, current.map(Sub::id).orElse(null), null, null, actor, now, now);
        subs.insert(pending);
        return new Checkout(pending.id(), created.approveUrl());
    }

    public Sub afterReturn(UUID tenantId, UUID subscriptionId) {
        Sub s = subs.byId(subscriptionId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return reconcile(s);
    }

    // ------------------------------------------------------------------ conciliación (spec §6.3)

    /** Lee PayPal y aplica el estado. Idempotente: llamarla dos veces no cambia nada la segunda. */
    public Sub reconcile(Sub s) {
        if (s.source() != SubscriptionSource.PAYPAL || !s.status().open()) return s;
        PayPalClient.Subscription remote = paypal.getSubscription(config.current(), s.paypalSubscriptionId());
        return apply(s, remote);
    }

    @Transactional
    Sub apply(Sub s, PayPalClient.Subscription remote) {
        Sub fresh = subs.byId(s.id()).orElse(s);
        Instant now = Instant.now();
        switch (remote.status()) {
            case "ACTIVE" -> {
                Instant start = remote.startTime() != null ? remote.startTime() : (fresh.currentPeriodStart() != null ? fresh.currentPeriodStart() : now);
                Instant end = remote.nextBillingTime() != null ? remote.nextBillingTime() : plus(start, fresh.period());
                boolean firstActivation = fresh.status() == SubscriptionStatus.PENDING;
                Sub updated = fresh.with(SubscriptionStatus.ACTIVE, start, end, false);
                if (firstActivation) updated = activateFirstTime(updated, now);
                subs.update(updated);
                changed(updated.tenantId());
                if (firstActivation) notifier.activated(updated);
                return updated;
            }
            case "SUSPENDED" -> { return markPastDue(fresh); }
            case "CANCELLED", "EXPIRED" -> {
                if (fresh.status() == SubscriptionStatus.PENDING) { Sub u = fresh.with(SubscriptionStatus.CANCELLED, null, null, false); subs.update(u); return u; }
                if (fresh.currentPeriodEnd() != null && fresh.currentPeriodEnd().isAfter(now)) {
                    if (fresh.cancelAtPeriodEnd()) return fresh;
                    Sub u = fresh.with(fresh.status() == SubscriptionStatus.PAST_DUE ? SubscriptionStatus.PAST_DUE : SubscriptionStatus.ACTIVE, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), true);
                    subs.update(u); changed(u.tenantId()); return u;
                }
                return expire(fresh);
            }
            default -> { return fresh; }   // APPROVAL_PENDING: sigue PENDING
        }
    }

    /** Primera activación: fija effective_from (subida = ahora; bajada o cambio de periodo = fin del periodo de la sustituida) y retira la sustituida. */
    private Sub activateFirstTime(Sub s, Instant now) {
        Optional<Sub> replaced = Optional.ofNullable(s.replacesId()).flatMap(subs::byId).filter(r -> r.status().open());
        if (replaced.isEmpty()) return s.withEffectiveFrom(now);
        Sub old = replaced.get();
        boolean upgrade = isUpgrade(plans.byId(old.planId()).orElseThrow(), plans.byId(s.planId()).orElseThrow());
        Instant from = upgrade || old.currentPeriodEnd() == null || !old.currentPeriodEnd().isAfter(now) ? now : old.currentPeriodEnd();
        if (old.source() == SubscriptionSource.PAYPAL) {
            try { paypal.cancelSubscription(config.current(), old.paypalSubscriptionId(), "Cambio de plan"); }
            catch (DomainException e) { log.warn("No se pudo cancelar en PayPal la suscripción sustituida {}", old.id()); }
        }
        Sub retired = from.equals(now) ? old.with(SubscriptionStatus.CANCELLED, old.currentPeriodStart(), old.currentPeriodEnd(), true)
                : old.with(old.status(), old.currentPeriodStart(), old.currentPeriodEnd(), true);
        subs.update(retired);
        return s.withEffectiveFrom(from);
    }

    static boolean isUpgrade(Plan from, Plan to) {
        if (to.kind() == PlanKind.COMMUNITY) return from.kind() != PlanKind.COMMUNITY;
        if (from.kind() == PlanKind.COMMUNITY) return false;
        return to.maxUsers() == null || (from.maxUsers() != null && to.maxUsers() > from.maxUsers());
    }

    static Instant plus(Instant start, SubscriptionPeriod period) {
        return start.atOffset(ZoneOffset.UTC).plus(period == SubscriptionPeriod.ANNUAL ? java.time.Period.ofYears(1) : java.time.Period.ofMonths(1)).toInstant();
    }

    @Transactional
    public Sub markPastDue(Sub s) {
        Sub fresh = subs.byId(s.id()).orElse(s);
        if (fresh.status() != SubscriptionStatus.ACTIVE) return fresh;
        Sub u = fresh.with(SubscriptionStatus.PAST_DUE, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u.tenantId());
        notifier.paymentFailed(u);
        return u;
    }

    @Transactional
    public Sub expire(Sub s) {
        Sub fresh = subs.byId(s.id()).orElse(s);
        if (!fresh.status().open()) return fresh;
        Sub u = fresh.with(SubscriptionStatus.EXPIRED, fresh.currentPeriodStart(), fresh.currentPeriodEnd(), fresh.cancelAtPeriodEnd());
        subs.update(u);
        changed(u.tenantId());
        if (fresh.status() != SubscriptionStatus.PENDING) notifier.expired(u);
        return u;
    }

    // ------------------------------------------------------------------ cancelar (spec §6.4) y manual (spec §6.6)

    public void cancel(UUID tenantId) {
        Instant now = Instant.now();
        Optional<Sub> scheduled = subs.scheduledOf(tenantId, now);
        Optional<Sub> current = subs.currentOf(tenantId, now);
        if (scheduled.isEmpty() && (current.isEmpty() || current.get().cancelAtPeriodEnd())) throw new DomainException(ErrorCode.BILLING_STATE);
        scheduled.ifPresent(s -> retire(s, true));
        current.filter(s -> !s.cancelAtPeriodEnd()).ifPresent(s -> { retire(s, false); notifier.cancelled(s); });
    }

    private void retire(Sub s, boolean immediately) {
        if (s.source() == SubscriptionSource.PAYPAL) paypal.cancelSubscription(config.current(), s.paypalSubscriptionId(), "Cancelación del administrador");
        Sub u = immediately ? s.with(SubscriptionStatus.CANCELLED, s.currentPeriodStart(), s.currentPeriodEnd(), true)
                : s.with(s.status(), s.currentPeriodStart(), s.currentPeriodEnd(), true);
        subs.update(u);
        changed(u.tenantId());
    }

    @Transactional
    public Sub grantManual(UUID tenantId, UUID actor, String planCode, SubscriptionPeriod period, Instant periodEnd, String note) {
        Plan plan = plans.byCode(planCode).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE) throw new DomainException(ErrorCode.VALIDATION, "planCode");
        if (periodEnd == null || !periodEnd.isAfter(Instant.now())) throw new DomainException(ErrorCode.VALIDATION, "periodEnd");
        Instant now = Instant.now();
        for (Sub open : subs.openOf(tenantId)) retire(open, true);
        Sub s = new Sub(UUID.randomUUID(), tenantId, plan.id(), period, SubscriptionSource.MANUAL, SubscriptionStatus.ACTIVE, null, now, now, periodEnd, false,
                null, null, null, note, actor, now, now);
        subs.insert(s);
        changed(tenantId);
        notifier.activated(s);
        return s;
    }

    @Transactional
    public void revokeManual(UUID tenantId) {
        List<Sub> open = subs.openOf(tenantId).stream().filter(s -> s.source() == SubscriptionSource.MANUAL).toList();
        if (open.isEmpty()) throw new DomainException(ErrorCode.BILLING_STATE);
        open.forEach(this::expire);
    }

    /** Invalida la caché ya y, si hay transacción, también tras el commit (otras réplicas la refrescan por TTL). */
    void changed(UUID tenantId) {
        entitlements.invalidate(tenantId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { events.publishEvent(new SubscriptionChanged(tenantId)); }
            });
        } else events.publishEvent(new SubscriptionChanged(tenantId));
    }
}
```

> `BillingNotifier` se implementa en la Tarea 7; para compilar esta tarea, crearlo ya con los métodos `activated(Sub)`, `paymentFailed(Sub)`, `expired(Sub)`, `cancelled(Sub)`, `paymentReceived(Sub, int amountCents)`, `expiring(Sub)` **vacíos** (solo `log.debug`) y rellenarlos en la Tarea 7.

- [ ] **Step 5: DTOs y controlador de la institución**

Añadir a `BillingDtos`:

```java
    public record SubscriptionView(UUID id, String planCode, String planName, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status,
                                   Instant effectiveFrom, Instant currentPeriodStart, Instant currentPeriodEnd, boolean cancelAtPeriodEnd) { }
    public record PaymentView(UUID id, int amountCents, String status, Instant paidAt, String planCode) { }
    public record BillingOverview(Entitlement entitlement, SubscriptionView current, SubscriptionView scheduled, List<PlanCatalogService.PriceView> plans,
                                  int annualDiscountPct, String salesContactUrl, List<PaymentView> payments, boolean paypalConfigured) { }
    public record CheckoutRequest(@NotBlank @Size(max = 32) String planCode, @NotNull SubscriptionPeriod period) { }
    public record CheckoutResponse(UUID subscriptionId, String approveUrl) { }
    public record ReturnRequest(@NotNull UUID subscriptionId) { }
```

`B/billing/internal/web/TenantBillingController.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore;
import cloud.aulasvirtuales.lms.billing.internal.BillingSettings;
import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.billing.internal.PlanCatalogService;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionService;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.*;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** «Plan y pagos» de la institución (spec §11). */
@RestController
@RequestMapping("/api/tenant/billing")
@PreAuthorize("@perm.has('billing:manage')")
public class TenantBillingController {

    private final SubscriptionService service;
    private final PlanCatalogService catalog;
    private final BillingPlanStore plans;
    private final SubscriptionStore subs;
    private final BillingSettings settings;

    public TenantBillingController(SubscriptionService service, PlanCatalogService catalog, BillingPlanStore plans, SubscriptionStore subs, BillingSettings settings) {
        this.service = service; this.catalog = catalog; this.plans = plans; this.subs = subs; this.settings = settings;
    }

    @GetMapping
    public BillingOverview overview() {
        UUID tenantId = TenantContext.require();
        SubscriptionService.Overview o = service.overview(tenantId);
        Map<UUID, BillingPlanStore.Plan> byId = new java.util.HashMap<>();
        plans.all().forEach(p -> byId.put(p.id(), p));
        List<PaymentView> pays = o.payments().stream()
                .map(p -> new PaymentView(p.id(), p.amountCents(), p.status(), p.paidAt(), planCodeOf(p.subscriptionId(), byId))).toList();
        return new BillingOverview(o.entitlement(), view(o.current(), byId), view(o.scheduled(), byId), catalog.publicPlans(), settings.annualDiscountPct(),
                settings.salesContactUrl().orElse(null), pays, o.paypalConfigured());
    }

    private String planCodeOf(UUID subscriptionId, Map<UUID, BillingPlanStore.Plan> byId) {
        if (subscriptionId == null) return null;
        return subs.byId(subscriptionId).map(Sub::planId).map(byId::get).map(BillingPlanStore.Plan::code).orElse(null);
    }

    @PostMapping("/checkout")
    public CheckoutResponse checkout(@Valid @RequestBody CheckoutRequest body) {
        SubscriptionService.Checkout c = service.checkout(TenantContext.require(), AuthenticatedPrincipal.current().userId(), body.planCode().trim().toUpperCase(), body.period());
        return new CheckoutResponse(c.subscriptionId(), c.approveUrl());
    }

    @PostMapping("/return")
    public BillingOverview afterReturn(@Valid @RequestBody ReturnRequest body) {
        service.afterReturn(TenantContext.require(), body.subscriptionId());
        return overview();
    }

    @PostMapping("/cancel")
    public BillingOverview cancel() {
        service.cancel(TenantContext.require());
        return overview();
    }

    static SubscriptionView view(Sub s, Map<UUID, BillingPlanStore.Plan> plans) {
        if (s == null) return null;
        BillingPlanStore.Plan p = plans.get(s.planId());
        return new SubscriptionView(s.id(), p == null ? null : p.code(), p == null ? null : p.name(), s.period(), s.source(), s.status(), s.effectiveFrom(),
                s.currentPeriodStart(), s.currentPeriodEnd(), s.cancelAtPeriodEnd());
    }
}
```

`RateLimitFilter.limits`: añadir `"/api/tenant/billing/checkout", 10,` (por IP y minuto; el BFF comparte IP pero 10 checkouts por minuto sobran).

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='SubscriptionFlowTest,ModularityTest'`
Expected: PASS (la prueba `freeTenantSubscribes…` lee `$.entitlement.planCode` de `/api/auth/me`: eso se implementa en la Tarea 11; hasta entonces **comentar esa única aserción** y volver a activarla allí).

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/security/RateLimitFilter.java backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(billing): checkout, retorno, conciliación, cambio y cancelación de la suscripción; API «Plan y pagos» de la institución

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 7: Webhook de PayPal, pagos y avisos

**Files:**
- Create: `B/billing/internal/PayPalEventStore.java`, `B/billing/internal/PayPalWebhookService.java`, `B/billing/internal/BillingNotifier.java` (rellenar), `B/billing/internal/BillingNotificationTypes.java`
- Create: `B/billing/internal/web/PayPalWebhookController.java`
- Modify: `B/auth/internal/SecurityConfig.java:37,64` (webhook `permitAll` y sin Bearer), `B/auth/internal/security/RateLimitFilter.java` (`/api/webhooks/paypal` → 60)
- Modify: `backend/src/main/resources/messages.properties`, `messages_en.properties` (`notification.billing.*`)
- Test: `T/billing/internal/web/PayPalWebhookTest.java`

**Interfaces:**
- Produces:
  - `PayPalEventStore`: `boolean insertIfAbsent(String id, String type, String resourceId)` (true = nuevo), `boolean isProcessed(String id)`, `void markProcessed(String id, String error)`, `Optional<String> errorOf(String id)`.
  - `PayPalWebhookService.handle(Map<String,String> headers, byte[] rawBody)` → `int` (200/401/500) con la lógica de la spec §7.
  - `BillingNotifier`: `activated(Sub)`, `paymentReceived(Sub, int amountCents)`, `paymentFailed(Sub)`, `expiring(Sub)`, `expired(Sub)`, `cancelled(Sub)`; tipos `billing.subscription-activated`, `billing.payment-received`, `billing.payment-failed`, `billing.subscription-expiring`, `billing.subscription-expired`, `billing.subscription-cancelled` (modo por defecto `IN_APP_AND_EMAIL`, obligatorios).
  - HTTP: `POST /api/webhooks/paypal`.

- [ ] **Step 1: Prueba**

`T/billing/internal/web/PayPalWebhookTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.billing.internal.PayPalEventStore;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PayPalWebhookTest extends BillingTestSupport {

    @Autowired PaymentStore payments;
    @Autowired PayPalEventStore eventStore;
    @Autowired JdbcTemplate jdbc;

    private MvcTestResult post(String body, String sig) {
        return mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID()).header("PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z")
                .header("PAYPAL-TRANSMISSION-SIG", sig).header("PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert").header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .exchange();
    }

    private String pendingCheckout() {
        MvcTestResult r = api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\"}");
        return subs.byId(UUID.fromString(TenantApi.json(r, "$.subscriptionId"))).orElseThrow().paypalSubscriptionId();
    }

    @Test
    void activatedEventActivatesAndSaleCompletedRecordsOnePaymentEvenIfRepeated() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        assertThat(post(FakePayPal.get().webhookEvent("WH-1", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);

        String sale = FakePayPal.get().webhookEvent("WH-2", "PAYMENT.SALE.COMPLETED",
                "{\"id\":\"SALE-1\",\"billing_agreement_id\":\"" + pp + "\",\"amount\":{\"total\":\"20.00\",\"currency\":\"USD\"},\"create_time\":\"2026-10-14T10:00:00Z\"}");
        assertThat(post(sale, "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(post(sale, "ok").getResponse().getStatus()).isEqualTo(200);   // duplicado: 200 sin reprocesar
        assertThat(payments.ofTenant(t.tenantId(), 10)).hasSize(1);
        assertThat(payments.ofTenant(t.tenantId(), 10).get(0).amountCents()).isEqualTo(2000);
        assertThat(TenantApi.body(api.get(admin, "/api/tenant/billing"))).contains("\"amountCents\":2000");
        Integer notices = jdbc.queryForObject("SELECT count(*) FROM notification WHERE tenant_id = ? AND type IN ('billing.subscription-activated','billing.payment-received')", Integer.class, t.tenantId());
        assertThat(notices).isEqualTo(2);
    }

    @Test
    void invalidSignatureOrMissingHeadersGive401WithoutStoringAnything() {
        String body = FakePayPal.get().webhookEvent("WH-3", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-none\"}");
        assertThat(post(body, "invalid").getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(body).exchange().getResponse().getStatus()).isEqualTo(401);
        assertThat(eventStore.isProcessed("WH-3")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM paypal_event WHERE id = 'WH-3'", Integer.class)).isZero();
    }

    @Test
    void paymentFailedMarksPastDueAndKeepsTheRightThenCancelledAtPeriodEnd() {
        String pp = pendingCheckout();
        FakePayPal.get().activate(pp);
        post(FakePayPal.get().webhookEvent("WH-4", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"" + pp + "\"}"), "ok");
        FakePayPal.get().suspend(pp);
        assertThat(post(FakePayPal.get().webhookEvent("WH-5", "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "{\"id\":\"" + pp + "\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(subs.byPayPalId(pp).orElseThrow().status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("BASIC");
        FakePayPal.get().cancel(pp);
        post(FakePayPal.get().webhookEvent("WH-6", "BILLING.SUBSCRIPTION.CANCELLED", "{\"id\":\"" + pp + "\"}"), "ok");
        assertThat(subs.byPayPalId(pp).orElseThrow().cancelAtPeriodEnd()).isTrue();
    }

    @Test
    void unknownSubscriptionAndUnknownTypesAre200AndOversizedBodyIs401() {
        assertThat(post(FakePayPal.get().webhookEvent("WH-7", "BILLING.SUBSCRIPTION.ACTIVATED", "{\"id\":\"I-unknown\"}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.errorOf("WH-7")).contains("unknown subscription");
        assertThat(post(FakePayPal.get().webhookEvent("WH-8", "CHECKOUT.ORDER.APPROVED", "{}"), "ok").getResponse().getStatus()).isEqualTo(200);
        assertThat(eventStore.isProcessed("WH-8")).isTrue();
        assertThat(post("{\"id\":\"WH-9\",\"pad\":\"" + "x".repeat(70_000) + "\"}", "ok").getResponse().getStatus()).isEqualTo(401);
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PayPalWebhookTest`
Expected: FAIL (404 en `/api/webhooks/paypal`).

- [ ] **Step 3: Store de eventos y avisos**

`B/billing/internal/PayPalEventStore.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Idempotencia del webhook ({@code paypal_event}). Nunca guarda el cuerpo. */
@Component
public class PayPalEventStore {
    private final JdbcClient jdbc;

    PayPalEventStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Transacción propia y corta: la fila existe aunque el procesamiento falle después. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean insertIfAbsent(String id, String type, String resourceId) {
        return jdbc.sql("INSERT INTO paypal_event (id, event_type, resource_id) VALUES (:id, :type, :res) ON CONFLICT (id) DO NOTHING")
                .param("id", id).param("type", type).param("res", resourceId).update() == 1;
    }

    @Transactional(readOnly = true)
    public boolean isProcessed(String id) {
        return jdbc.sql("SELECT processed_at IS NOT NULL FROM paypal_event WHERE id = :id").param("id", id).query(Boolean.class).optional().orElse(false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markProcessed(String id, String error) {
        jdbc.sql("UPDATE paypal_event SET processed_at = CASE WHEN :err IS NULL THEN now() ELSE processed_at END, error = :err WHERE id = :id")
                .param("id", id).param("err", error).update();
    }

    /** Marca procesado CON error (eventos que no requieren reintento, p. ej. suscripción desconocida). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markProcessedWithNote(String id, String note) {
        jdbc.sql("UPDATE paypal_event SET processed_at = now(), error = :note WHERE id = :id").param("id", id).param("note", note).update();
    }

    @Transactional(readOnly = true)
    public Optional<String> errorOf(String id) {
        return jdbc.sql("SELECT error FROM paypal_event WHERE id = :id").param("id", id).query(String.class).optional();
    }
}
```

`B/billing/internal/BillingNotificationTypes.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.NotificationTypes;
import java.util.List;
import org.springframework.stereotype.Component;

/** Avisos de cobros a los administradores: campana y correo, obligatorios (una renovación fallida no se silencia). */
@Component
class BillingNotificationTypes implements NotificationTypes {
    static final String ACTIVATED = "billing.subscription-activated";
    static final String PAYMENT_RECEIVED = "billing.payment-received";
    static final String PAYMENT_FAILED = "billing.payment-failed";
    static final String EXPIRING = "billing.subscription-expiring";
    static final String EXPIRED = "billing.subscription-expired";
    static final String CANCELLED = "billing.subscription-cancelled";

    @Override
    public List<NotificationType> types() {
        return List.of(ACTIVATED, PAYMENT_RECEIVED, PAYMENT_FAILED, EXPIRING, EXPIRED, CANCELLED).stream()
                .map(c -> new NotificationType(c, NotificationMode.IN_APP_AND_EMAIL, true)).toList();
    }
}
```

> Comprobar el nombre real del modo en `NotificationMode` (`IN_APP_AND_EMAIL` o similar: `grep -n "enum" -A4 B/notification/NotificationMode.java`).

`B/billing/internal/BillingNotifier.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Avisa a los administradores de la institución (rol admin). Parámetros: {0} plan, {1} fecha, {2} importe. Enlace: /admin/billing. */
@Component
public class BillingNotifier {
    private static final Logger log = LoggerFactory.getLogger(BillingNotifier.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private final Notifications notifications;
    private final Permissions permissions;
    private final BillingPlanStore plans;

    BillingNotifier(Notifications notifications, Permissions permissions, BillingPlanStore plans) {
        this.notifications = notifications; this.permissions = permissions; this.plans = plans;
    }

    public void activated(Sub s) { send(s, BillingNotificationTypes.ACTIVATED, planName(s), day(s.currentPeriodEnd()), ""); }
    public void paymentReceived(Sub s, int amountCents) { send(s, BillingNotificationTypes.PAYMENT_RECEIVED, planName(s), day(Instant.now()), money(amountCents)); }
    public void paymentFailed(Sub s) { send(s, BillingNotificationTypes.PAYMENT_FAILED, planName(s), day(s.currentPeriodEnd()), ""); }
    public void expiring(Sub s) { send(s, BillingNotificationTypes.EXPIRING, planName(s), day(s.currentPeriodEnd()), ""); }
    public void expired(Sub s) { send(s, BillingNotificationTypes.EXPIRED, planName(s), day(Instant.now()), ""); }
    public void cancelled(Sub s) { send(s, BillingNotificationTypes.CANCELLED, planName(s), day(s.currentPeriodEnd()), ""); }

    private void send(Sub s, String type, String plan, String date, String amount) {
        try {
            TenantContext.runAs(s.tenantId(), () -> {
                List<UUID> admins = permissions.usersWithRole("admin");
                if (admins.isEmpty()) return;
                notifications.publish(new NotificationRequest(type, admins, null, null, List.of(plan, date, amount), "/admin/billing"));
            });
        } catch (RuntimeException e) {
            log.warn("Aviso de cobros {} no enviado para {}: {}", type, s.tenantId(), e.getClass().getSimpleName());   // un aviso nunca rompe un cobro
        }
    }

    private String planName(Sub s) { return plans.byId(s.planId()).map(BillingPlanStore.Plan::name).orElse("—"); }
    private static String day(Instant i) { return i == null ? "—" : DAY.format(i); }
    private static String money(int cents) { return String.format(Locale.ROOT, "USD %d.%02d", cents / 100, cents % 100); }
}
```

Claves en `messages.properties` (y traducción en `messages_en.properties`), mismo esquema que `notification.gamification.badge-earned.*`:

```properties
notification.billing.subscription-activated.title=Plan {0} activado
notification.billing.subscription-activated.body=Su institución ya está en el plan {0}. Próxima renovación: {1}.
notification.billing.subscription-activated.email.subject=Plan {0} activado
notification.billing.subscription-activated.email.body=Su institución ya está en el plan {0}. La inteligencia artificial y el nuevo tope de usuarios están activos.\n\nPróxima renovación: {1}.
notification.billing.subscription-activated.pref.label=Plan y pagos
notification.billing.subscription-activated.pref.description=Cambios en el plan de la institución.
notification.billing.payment-received.title=Pago recibido: {2}
notification.billing.payment-received.body=Recibimos el pago de {2} del plan {0} el {1}.
notification.billing.payment-received.email.subject=Pago recibido: {2}
notification.billing.payment-received.email.body=Recibimos el pago de {2} del plan {0} el {1}. Gracias.
notification.billing.payment-received.pref.label=Pagos recibidos
notification.billing.payment-received.pref.description=Confirmación de cada cobro del plan.
notification.billing.payment-failed.title=No pudimos cobrar el plan {0}
notification.billing.payment-failed.body=PayPal no pudo cobrar la renovación. Revise su método de pago en PayPal; mantendrá el plan hasta el {1} más el periodo de gracia.
notification.billing.payment-failed.email.subject=No pudimos cobrar el plan {0}
notification.billing.payment-failed.email.body=PayPal no pudo cobrar la renovación del plan {0}. Revise su método de pago en PayPal. Mantendrá el plan hasta el {1} más el periodo de gracia; después la institución pasará al plan gratuito.
notification.billing.payment-failed.pref.label=Pagos fallidos
notification.billing.payment-failed.pref.description=Aviso cuando una renovación no se puede cobrar.
notification.billing.subscription-expiring.title=Su plan {0} termina el {1}
notification.billing.subscription-expiring.body=El periodo del plan {0} termina el {1}. Contrate un plan para no perder la IA ni el tope de usuarios.
notification.billing.subscription-expiring.email.subject=Su plan {0} termina el {1}
notification.billing.subscription-expiring.email.body=El periodo del plan {0} termina el {1}. Contrate un plan de pago desde «Plan y pagos» para conservar la inteligencia artificial y el tope de usuarios.
notification.billing.subscription-expiring.pref.label=Plan por vencer
notification.billing.subscription-expiring.pref.description=Aviso una semana antes de que termine un plan regalado o manual.
notification.billing.subscription-expired.title=Su institución pasó al plan gratuito
notification.billing.subscription-expired.body=El plan {0} venció el {1}. Nadie pierde acceso: solo se limita el alta de usuarios y se apaga la IA.
notification.billing.subscription-expired.email.subject=Su institución pasó al plan gratuito
notification.billing.subscription-expired.email.body=El plan {0} venció el {1}. Nadie pierde acceso: solo se limita el alta de nuevos usuarios y se apaga la inteligencia artificial. Puede volver a contratar un plan cuando quiera.
notification.billing.subscription-expired.pref.label=Plan vencido
notification.billing.subscription-expired.pref.description=Aviso cuando la institución vuelve al plan gratuito.
notification.billing.subscription-cancelled.title=Plan {0} cancelado
notification.billing.subscription-cancelled.body=El plan {0} seguirá activo hasta el {1}; después la institución pasará al plan gratuito.
notification.billing.subscription-cancelled.email.subject=Plan {0} cancelado
notification.billing.subscription-cancelled.email.body=El plan {0} seguirá activo hasta el {1}; después la institución pasará al plan gratuito. Si fue un error, vuelva a contratarlo desde «Plan y pagos».
notification.billing.subscription-cancelled.pref.label=Plan cancelado
notification.billing.subscription-cancelled.pref.description=Confirmación de la cancelación del plan.
```

- [ ] **Step 4: Servicio del webhook y controlador**

`B/billing/internal/PayPalWebhookService.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Webhook de PayPal (spec §7): verifica, deduplica por id y despacha. Devuelve el código HTTP a responder. */
@Service
public class PayPalWebhookService {
    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookService.class);
    static final int MAX_BODY = 64 * 1024;

    private final PayPalClient paypal;
    private final PayPalConfigProvider config;
    private final PayPalEventStore events;
    private final SubscriptionStore subs;
    private final SubscriptionService subscriptions;
    private final PaymentStore payments;
    private final BillingNotifier notifier;
    private final ObjectMapper mapper;

    PayPalWebhookService(PayPalClient paypal, PayPalConfigProvider config, PayPalEventStore events, SubscriptionStore subs, SubscriptionService subscriptions,
                         PaymentStore payments, BillingNotifier notifier, ObjectMapper mapper) {
        this.paypal = paypal; this.config = config; this.events = events; this.subs = subs; this.subscriptions = subscriptions;
        this.payments = payments; this.notifier = notifier; this.mapper = mapper;
    }

    public int handle(Map<String, String> headers, byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0 || rawBody.length > MAX_BODY) return 401;
        PayPalConfig c = config.current();
        if (!paypal.verifyWebhookSignature(c, headers, rawBody)) return 401;
        JsonNode n;
        try { n = mapper.readTree(rawBody); } catch (JacksonException e) { return 401; }
        String id = n.path("id").asString("");
        String type = n.path("event_type").asString("");
        if (id.isBlank() || type.isBlank()) return 401;
        JsonNode resource = n.path("resource");
        String resourceId = resource.path("id").asString(null);
        if (!events.insertIfAbsent(id, type, resourceId) && events.isProcessed(id)) return 200;   // duplicado ya procesado
        try {
            process(type, resource, id);
            events.markProcessed(id, null);
            return 200;
        } catch (RuntimeException e) {
            log.warn("Webhook PayPal {} ({}) falló: {}", id, type, e.getClass().getSimpleName());
            events.markProcessed(id, e.getClass().getSimpleName());   // processed_at sigue NULL: PayPal reintenta y se reprocesa
            return 500;
        }
    }

    private void process(String type, JsonNode resource, String eventId) {
        switch (type) {
            case "BILLING.SUBSCRIPTION.ACTIVATED", "BILLING.SUBSCRIPTION.UPDATED", "BILLING.SUBSCRIPTION.RE-ACTIVATED",
                 "BILLING.SUBSCRIPTION.CANCELLED", "BILLING.SUBSCRIPTION.EXPIRED" ->
                    sub(resource.path("id").asString(null), eventId).ifPresent(subscriptions::reconcile);
            case "BILLING.SUBSCRIPTION.PAYMENT.FAILED", "BILLING.SUBSCRIPTION.SUSPENDED" ->
                    sub(resource.path("id").asString(null), eventId).ifPresent(subscriptions::markPastDue);
            case "PAYMENT.SALE.COMPLETED" -> sub(resource.path("billing_agreement_id").asString(null), eventId).ifPresent(s -> {
                int cents = new BigDecimal(resource.path("amount").path("total").asString("0")).movePointRight(2).intValueExact();
                Instant paidAt = Optional.ofNullable(resource.path("create_time").asString(null)).map(Instant::parse).orElse(Instant.now());
                boolean inserted = payments.insertIfAbsent(new PaymentStore.Payment(UUID.randomUUID(), s.tenantId(), s.id(), "PLATFORM_PLAN", cents,
                        resource.path("id").asString(), "COMPLETED", paidAt, null));
                subscriptions.reconcile(s);
                if (inserted) notifier.paymentReceived(s, cents);
            });
            case "PAYMENT.SALE.REFUNDED", "PAYMENT.SALE.REVERSED" -> {
                String saleId = resource.path("sale_id").asString(resource.path("id").asString(null));
                if (saleId != null) payments.bySaleId(saleId).ifPresent(p -> payments.markRefunded(p.id()));
            }
            default -> { }   // otros tipos: se guardan y se marcan procesados sin acción
        }
    }

    private Optional<Sub> sub(String paypalId, String eventId) {
        Optional<Sub> s = paypalId == null ? Optional.empty() : subs.byPayPalId(paypalId);
        if (s.isEmpty()) events.markProcessedWithNote(eventId, "unknown subscription");
        return s;
    }
}
```

`B/billing/internal/web/PayPalWebhookController.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.PayPalWebhookService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Solo lee el cuerpo acotado y las cabeceras de PayPal; toda la lógica (y los 401) vive en el servicio. Nunca registra nada del cuerpo. */
@RestController
public class PayPalWebhookController {
    private static final String[] HEADERS = {"PAYPAL-AUTH-ALGO", "PAYPAL-CERT-URL", "PAYPAL-TRANSMISSION-ID", "PAYPAL-TRANSMISSION-SIG", "PAYPAL-TRANSMISSION-TIME"};
    private final PayPalWebhookService service;

    public PayPalWebhookController(PayPalWebhookService service) { this.service = service; }

    @PostMapping("/api/webhooks/paypal")
    public ResponseEntity<Void> receive(HttpServletRequest request) throws IOException {
        byte[] body = readBounded(request);
        Map<String, String> headers = new HashMap<>();
        for (String h : HEADERS) headers.put(h, request.getHeader(h));
        return ResponseEntity.status(service.handle(headers, body)).build();
    }

    private static byte[] readBounded(HttpServletRequest request) throws IOException {
        try (InputStream in = request.getInputStream()) {
            byte[] b = in.readNBytes(PayPalWebhookService.MAX_BODY + 1);
            return b.length > PayPalWebhookService.MAX_BODY ? null : b;
        }
    }
}
```

`SecurityConfig.java`: junto a la regla de Bunny añadir `a.requestMatchers(HttpMethod.POST, "/api/webhooks/paypal").permitAll();` y en `bearerTokenResolver` otro `paths.matcher(HttpMethod.POST, "/api/webhooks/paypal")`. `RateLimitFilter.limits`: `"/api/webhooks/paypal", 60`.

- [ ] **Step 5: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='PayPalWebhookTest,SubscriptionFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/main/java/cloud/aulasvirtuales/lms/auth backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(billing): webhook de PayPal verificado e idempotente, registro de pagos y avisos de cobros a los administradores

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 8: Repaso programado (`BillingReconciler`)

**Files:**
- Create: `B/billing/internal/BillingReconciler.java`
- Test: `T/billing/internal/BillingReconcilerTest.java`

**Interfaces:**
- Produces: `BillingReconciler.tick()` (público para la prueba; `@Scheduled(fixedDelayString="${app.billing.reconcile-delay:PT6H}", initialDelayString="${app.billing.reconcile-initial-delay:PT5M}")`), bloqueo asesor global `billing:reconcile` con `pg_try_advisory_xact_lock`.

- [ ] **Step 1: Prueba**

`T/billing/internal/BillingReconcilerTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class BillingReconcilerTest extends BillingTestSupport {

    @Autowired BillingReconciler reconciler;
    @Autowired JdbcTemplate jdbc;

    private SubscriptionStore.Sub manual(String plan, SubscriptionStatus status, Instant end) {
        Instant now = Instant.now();
        SubscriptionStore.Sub s = new SubscriptionStore.Sub(UUID.randomUUID(), t.tenantId(), plans.byCode(plan).orElseThrow().id(), SubscriptionPeriod.MONTHLY,
                SubscriptionSource.MANUAL, status, null, now.minus(Duration.ofDays(40)), now.minus(Duration.ofDays(40)), end, false, null, null, null, null, null, now, now);
        subs.insert(s);
        entitlementService.invalidate(t.tenantId());
        return s;
    }

    @Test
    void expiredManualFallsToFreeKeepingUsersAndNotifies() {
        for (int i = 1; i <= 7; i++) api.createUser(admin, "u" + i);   // 8 usuarios con el tope de 5 solo es posible porque aún no hay tope... crear primero el plan
        manual("STANDARD", SubscriptionStatus.ACTIVE, Instant.now().minusSeconds(5));
        reconciler.tick();
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.usedUsers")).isEqualTo(8);
        assertThat(api.post(admin, "/api/tenant/users", "{\"username\":\"u9\",\"email\":\"u9@x.test\",\"displayName\":\"u9\",\"password\":\"ClaveUser123\"}").getResponse().getStatus()).isEqualTo(409);
        assertThat(api.login("u3", "ClaveUser123")).isNotBlank();   // nadie pierde acceso (Review Focus 5)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification WHERE tenant_id = ? AND type = 'billing.subscription-expired'", Integer.class, t.tenantId())).isEqualTo(1);
    }

    @Test
    void expiringSoonIsNotifiedOnceAndPastDueBeyondGraceExpires() {
        manual("PRO", SubscriptionStatus.ACTIVE, Instant.now().plus(Duration.ofDays(5)));
        reconciler.tick();
        reconciler.tick();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification WHERE tenant_id = ? AND type = 'billing.subscription-expiring'", Integer.class, t.tenantId())).isEqualTo(1);
        var pastDue = manual("PRO", SubscriptionStatus.PAST_DUE, Instant.now().minus(Duration.ofDays(8)));
        reconciler.tick();
        assertThat(subs.byId(pastDue.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    @Test
    void stalePendingIsCancelledAndOpenPayPalSubscriptionsAreReconciled() {
        String id = TenantApi.json(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\"}"), "$.subscriptionId");
        jdbc.update("UPDATE tenant_subscription SET created_at = now() - interval '2 days' WHERE id = ?::uuid", id);
        reconciler.tick();
        assertThat(subs.byId(UUID.fromString(id)).orElseThrow().status()).isEqualTo(SubscriptionStatus.CANCELLED);

        String id2 = TenantApi.json(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\"}"), "$.subscriptionId");
        FakePayPal.get().activate(subs.byId(UUID.fromString(id2)).orElseThrow().paypalSubscriptionId());   // aprobó pero el webhook no llegó
        reconciler.tick();
        assertThat(subs.byId(UUID.fromString(id2)).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }
}
```

> En la primera prueba, crear los 7 usuarios **después** de insertar el plan STANDARD (tope 50): reordenar las dos primeras líneas. El comentario de la prueba lo recuerda.

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=BillingReconcilerTest`
Expected: FAIL de compilación.

- [ ] **Step 3: Implementar**

`B/billing/internal/BillingReconciler.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Repaso de suscripciones (spec §6.5): vence, avisa, limpia pendientes y concilia con PayPal. Un solo nodo a la vez (bloqueo asesor). */
@Component
public class BillingReconciler {
    private static final Logger log = LoggerFactory.getLogger(BillingReconciler.class);
    static final int MAX_PAYPAL_PER_TICK = 200;

    private final SubscriptionStore subs;
    private final SubscriptionService service;
    private final BillingSettings settings;
    private final BillingNotifier notifier;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    BillingReconciler(SubscriptionStore subs, SubscriptionService service, BillingSettings settings, BillingNotifier notifier, JdbcTemplate jdbc, PlatformTransactionManager txm) {
        this.subs = subs; this.service = service; this.settings = settings; this.notifier = notifier; this.jdbc = jdbc; this.tx = new TransactionTemplate(txm);
    }

    @Scheduled(fixedDelayString = "${app.billing.reconcile-delay:PT6H}", initialDelayString = "${app.billing.reconcile-initial-delay:PT5M}")
    public void tick() {
        Boolean locked = tx.execute(st -> jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended('billing:reconcile', 0))", Boolean.class) && run());
        if (!Boolean.TRUE.equals(locked)) log.debug("Repaso de cobros: otro nodo lo está ejecutando");
    }

    /** Dentro del bloqueo. Las llamadas a PayPal ocurren dentro de la transacción del bloqueo; son pocas (≤200) y el tick es cada 6 h. */
    private boolean run() {
        Instant now = Instant.now();
        Duration grace = Duration.ofDays(settings.graceDays());
        for (Sub s : subs.openNonPayPal()) {
            if (s.currentPeriodEnd() == null) continue;
            if (s.currentPeriodEnd().isBefore(now)) { service.expire(s); continue; }
            if (s.expiringNotifiedAt() == null && !s.currentPeriodEnd().isAfter(now.plus(Duration.ofDays(7)))) {
                subs.update(s.withExpiringNotified(now));
                notifier.expiring(s);
            }
        }
        for (Sub s : subs.openPayPal(MAX_PAYPAL_PER_TICK)) {
            try {
                if (s.status() == SubscriptionStatus.PENDING && s.createdAt().isBefore(now.minus(Duration.ofHours(24)))) {
                    subs.update(s.with(SubscriptionStatus.CANCELLED, null, null, false));
                    continue;
                }
                if (s.status() == SubscriptionStatus.PAST_DUE && s.currentPeriodEnd() != null && s.currentPeriodEnd().plus(grace).isBefore(now)) { service.expire(s); continue; }
                if (s.status() == SubscriptionStatus.ACTIVE && s.cancelAtPeriodEnd() && s.currentPeriodEnd() != null && s.currentPeriodEnd().isBefore(now)) { service.expire(s); continue; }
                service.reconcile(s);
            } catch (RuntimeException e) {
                log.warn("Repaso de cobros: suscripción {} no conciliada ({})", s.id(), e.getClass().getSimpleName());
            }
        }
        return true;
    }
}
```

- [ ] **Step 4: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='BillingReconcilerTest,ModularityTest'`
Expected: PASS. (`app.scheduling.enabled=false` en tests: `tick()` se llama a mano.)

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(billing): repaso programado que vence, avisa, limpia pendientes y concilia con PayPal

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 9: Cupones

**Files:**
- Create: `B/billing/internal/CouponStore.java`, `B/billing/internal/CouponService.java`
- Modify: `B/billing/internal/web/PlatformBillingController.java` (cupones), `B/billing/internal/web/TenantBillingController.java` (`POST /coupon`), `B/billing/internal/web/BillingDtos.java`, `B/billing/internal/SubscriptionService.java` (`notifyActivated`)
- Test: `T/billing/internal/CouponFlowTest.java`

**Interfaces:**
- Produces:
  - `CouponStore`: `record Coupon(UUID id, String code, UUID planId, SubscriptionPeriod period, int maxRedemptions, int redeemedCount, Instant expiresAt, boolean active, String note, UUID createdBy, Instant createdAt)`; `insert(Coupon)`, `update(UUID id, Boolean active, Instant expiresAt, boolean clearExpiry, Integer maxRedemptions, String note)`, `Optional<Coupon> byCode(String)`, `Optional<Coupon> byId(UUID)`, `List<Coupon> all()`, `boolean consume(UUID id)`, `boolean insertRedemption(UUID couponId, UUID tenantId, UUID subscriptionId, UUID userId)`, `boolean redeemedBy(UUID couponId, UUID tenantId)`.
  - `CouponService`: `Coupon create(UUID actor, CouponCreate)`, `Coupon update(UUID id, CouponUpdate)`, `Sub redeem(UUID tenantId, UUID userId, String code)`, `String generateCode()`.
  - `SubscriptionService.notifyActivated(Sub)` (paquete).
  - HTTP: `GET/POST /api/platform/billing/coupons`, `PATCH /api/platform/billing/coupons/{id}`; `POST /api/tenant/billing/coupon {code}` (5 intentos por institución cada 10 min, luego `RATE_LIMITED`).
  - `BillingDtos.CouponCreate(code?, planCode, period, maxRedemptions, expiresAt?, note?)`, `CouponUpdate(active?, expiresAt?, clearExpiry?, maxRedemptions?, note?)`, `CouponView(id, code, planCode, period, maxRedemptions, redeemedCount, expiresAt, active, note, createdAt)`, `CouponRedeemRequest(code)`.

- [ ] **Step 1: Prueba**

`T/billing/internal/CouponFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class CouponFlowTest extends BillingTestSupport {

    private String createCoupon(String json) {
        MvcTestResult r = platformPost("/api/platform/billing/coupons", json);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        return TenantApi.json(r, "$.code");
    }

    private MvcTestResult redeem(String code) { return api.post(admin, "/api/tenant/billing/coupon", "{\"code\":\"" + code + "\"}"); }

    @Test
    void generatedCouponActivatesAnAnnualPlanWithoutPayPalAndCannotBeRedeemedTwice() {
        String code = createCoupon("{\"planCode\":\"STANDARD\",\"period\":\"ANNUAL\",\"maxRedemptions\":2,\"note\":\"feria\"}");
        assertThat(code).matches("^[A-Z0-9]{12}$").doesNotContainPattern("[0O1I]");
        assertThat(redeem(code).getResponse().getStatus()).isEqualTo(200);
        MvcTestResult o = api.get(admin, "/api/tenant/billing");
        assertThat(TenantApi.<String>json(o, "$.entitlement.planCode")).isEqualTo("STANDARD");
        assertThat(TenantApi.<String>json(o, "$.current.source")).isEqualTo("COUPON");
        assertThat(TenantApi.<String>json(o, "$.current.period")).isEqualTo("ANNUAL");
        assertThat(FakePayPal.get().count("POST", "/v1/billing/subscriptions")).isZero();
        assertThat(redeem(code).getResponse().getStatus()).isEqualTo(422);   // misma institución, segunda vez: COUPON_INVALID
        assertThat(TenantApi.body(platformGet("/api/platform/billing/coupons"))).contains("\"redeemedCount\":1");
    }

    @Test
    void invalidExpiredExhaustedAndInactiveAllGiveTheSameError() {
        assertThat(TenantApi.body(redeem("NOPE12345678"))).contains("COUPON_INVALID");
        String expired = createCoupon("{\"code\":\"EXPIRED00001\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1,\"expiresAt\":\"2020-01-01T00:00:00Z\"}");
        assertThat(TenantApi.body(redeem(expired))).contains("COUPON_INVALID");
        String one = createCoupon("{\"code\":\"ONLYONE00001\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        var other = fixtures.provision("cpn2");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/billing/coupon", "{\"code\":\"ONLYONE00001\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(redeem(one))).contains("COUPON_INVALID");   // agotado
        MvcTestResult created = platformPost("/api/platform/billing/coupons", "{\"code\":\"INACTIVE0001\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":5}");
        String id = TenantApi.json(created, "$.id");
        platformPatch("/api/platform/billing/coupons/" + id, "{\"active\":false}");
        assertThat(TenantApi.body(redeem("INACTIVE0001"))).contains("COUPON_INVALID");
        assertThat(platformPost("/api/platform/billing/coupons", "{\"code\":\"bad\",\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost("/api/platform/billing/coupons", "{\"planCode\":\"COMMUNITY\",\"period\":\"ANNUAL\",\"maxRedemptions\":1}").getResponse().getStatus()).isEqualTo(422);   // Comunidad solo mensual
    }

    @Test
    void couponIsNotApplicableOverAPaidSubscriptionAndPayingDuringACouponStartsAtItsEnd() {
        String code = createCoupon("{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        redeem(code);
        var couponSub = subs.currentOf(t.tenantId(), Instant.now()).orElseThrow();
        String id = TenantApi.json(api.post(admin, "/api/tenant/billing/checkout", "{\"planCode\":\"BASIC\",\"period\":\"MONTHLY\"}"), "$.subscriptionId");
        String pp = subs.byId(UUID.fromString(id)).orElseThrow().paypalSubscriptionId();
        assertThat(FakePayPal.get().subscription(pp).orElseThrow().startTime()).isCloseTo(couponSub.currentPeriodEnd(), within(2, ChronoUnit.SECONDS));
        FakePayPal.get().activate(pp);
        api.post(admin, "/api/tenant/billing/return", "{\"subscriptionId\":\"" + id + "\"}");
        assertThat(subs.byId(couponSub.id()).orElseThrow().status()).isEqualTo(SubscriptionStatus.ACTIVE);   // el regalo no se pierde: sigue vigente
        assertThat(subs.byId(couponSub.id()).orElseThrow().cancelAtPeriodEnd()).isTrue();
        String second = createCoupon("{\"planCode\":\"PRO\",\"period\":\"MONTHLY\",\"maxRedemptions\":1}");
        assertThat(redeem(second).getResponse().getStatus()).isEqualTo(409);   // COUPON_NOT_APPLICABLE: hay pagada programada
    }

    @Test
    void redeemAttemptsAreThrottledPerTenant() {
        for (int i = 0; i < 5; i++) redeem("NOPE0000000" + i);
        assertThat(redeem("NOPE00000009").getResponse().getStatus()).isEqualTo(429);
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=CouponFlowTest`
Expected: FAIL de compilación.

- [ ] **Step 3: Store**

`B/billing/internal/CouponStore.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class CouponStore {

    public record Coupon(UUID id, String code, UUID planId, SubscriptionPeriod period, int maxRedemptions, int redeemedCount, Instant expiresAt,
                         boolean active, String note, UUID createdBy, Instant createdAt) { }

    private static final String COLS = "id, code, plan_id, period, max_redemptions, redeemed_count, expires_at, active, note, created_by, created_at";
    private final JdbcClient jdbc;

    CouponStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Coupon map(ResultSet rs, int n) throws SQLException {
        return new Coupon(rs.getObject("id", UUID.class), rs.getString("code"), rs.getObject("plan_id", UUID.class), SubscriptionPeriod.valueOf(rs.getString("period")),
                rs.getInt("max_redemptions"), rs.getInt("redeemed_count"), SubscriptionStore.ts(rs, "expires_at"), rs.getBoolean("active"), rs.getString("note"),
                rs.getObject("created_by", UUID.class), SubscriptionStore.ts(rs, "created_at"));
    }

    @Transactional
    public void insert(Coupon c) {
        jdbc.sql("INSERT INTO billing_coupon (id, code, plan_id, period, max_redemptions, expires_at, active, note, created_by) VALUES (:id, :code, :plan, :period, :max, :exp, :active, :note, :by)")
                .param("id", c.id()).param("code", c.code()).param("plan", c.planId()).param("period", c.period().name()).param("max", c.maxRedemptions())
                .param("exp", SubscriptionStore.odt(c.expiresAt())).param("active", c.active()).param("note", c.note()).param("by", c.createdBy()).update();
    }

    @Transactional
    public void update(UUID id, Boolean active, Instant expiresAt, boolean clearExpiry, Integer maxRedemptions, String note) {
        jdbc.sql("""
                UPDATE billing_coupon SET active = coalesce(:active, active),
                       expires_at = CASE WHEN :clear THEN NULL ELSE coalesce(:exp, expires_at) END,
                       max_redemptions = coalesce(:max, max_redemptions), note = coalesce(:note, note) WHERE id = :id""")
                .param("id", id).param("active", active).param("clear", clearExpiry).param("exp", SubscriptionStore.odt(expiresAt)).param("max", maxRedemptions).param("note", note).update();
    }

    @Transactional(readOnly = true)
    public Optional<Coupon> byCode(String code) { return jdbc.sql("SELECT " + COLS + " FROM billing_coupon WHERE code = :c").param("c", code).query(CouponStore::map).optional(); }

    @Transactional(readOnly = true)
    public Optional<Coupon> byId(UUID id) { return jdbc.sql("SELECT " + COLS + " FROM billing_coupon WHERE id = :id").param("id", id).query(CouponStore::map).optional(); }

    @Transactional(readOnly = true)
    public List<Coupon> all() { return jdbc.sql("SELECT " + COLS + " FROM billing_coupon ORDER BY created_at DESC").query(CouponStore::map).list(); }

    /** Consume un canje de forma atómica; false si está agotado, inactivo o caducado. */
    @Transactional
    public boolean consume(UUID id) {
        return jdbc.sql("UPDATE billing_coupon SET redeemed_count = redeemed_count + 1 WHERE id = :id AND active AND redeemed_count < max_redemptions AND (expires_at IS NULL OR expires_at > now())")
                .param("id", id).update() == 1;
    }

    @Transactional
    public boolean insertRedemption(UUID couponId, UUID tenantId, UUID subscriptionId, UUID userId) {
        return jdbc.sql("INSERT INTO billing_coupon_redemption (id, coupon_id, tenant_id, subscription_id, redeemed_by) VALUES (:id, :c, :t, :s, :u) ON CONFLICT (coupon_id, tenant_id) DO NOTHING")
                .param("id", UUID.randomUUID()).param("c", couponId).param("t", tenantId).param("s", subscriptionId).param("u", userId).update() == 1;
    }

    @Transactional(readOnly = true)
    public boolean redeemedBy(UUID couponId, UUID tenantId) {
        return jdbc.sql("SELECT count(*) FROM billing_coupon_redemption WHERE coupon_id = :c AND tenant_id = :t").param("c", couponId).param("t", tenantId).query(Integer.class).single() > 0;
    }
}
```

- [ ] **Step 4: Servicio**

`B/billing/internal/CouponService.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore.Plan;
import cloud.aulasvirtuales.lms.billing.internal.CouponStore.Coupon;
import cloud.aulasvirtuales.lms.billing.internal.SubscriptionStore.Sub;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponCreate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.CouponUpdate;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Cupones del superadmin (spec §9): regalan un periodo de un plan; canje con límite de intentos y un solo mensaje de error. */
@Service
public class CouponService {
    private static final Pattern CODE = Pattern.compile("^[A-Z0-9]{8,24}$");
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";   // sin 0/O/1/I
    static final int MAX_ATTEMPTS = 5;
    private final SecureRandom random = new SecureRandom();
    private final Cache<UUID, AtomicInteger> attempts = Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(10)).maximumSize(100_000).build();

    private final CouponStore coupons;
    private final BillingPlanStore plans;
    private final SubscriptionStore subs;
    private final SubscriptionService subscriptions;

    CouponService(CouponStore coupons, BillingPlanStore plans, SubscriptionStore subs, SubscriptionService subscriptions) {
        this.coupons = coupons; this.plans = plans; this.subs = subs; this.subscriptions = subscriptions;
    }

    public String generateCode() {
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    @Transactional
    public Coupon create(UUID actor, CouponCreate in) {
        Plan plan = plans.byCode(in.planCode().trim().toUpperCase()).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "planCode"));
        if (plan.kind() == PlanKind.FREE) throw new DomainException(ErrorCode.VALIDATION, "planCode");
        if (in.period() == SubscriptionPeriod.ANNUAL && !plan.annualAllowed()) throw new DomainException(ErrorCode.VALIDATION, "period: este plan solo es mensual");
        String code = in.code() == null || in.code().isBlank() ? generateCode() : in.code().trim().toUpperCase();
        if (!CODE.matcher(code).matches()) throw new DomainException(ErrorCode.VALIDATION, "code");
        if (coupons.byCode(code).isPresent()) throw new DomainException(ErrorCode.CONFLICT);
        Coupon c = new Coupon(UUID.randomUUID(), code, plan.id(), in.period(), in.maxRedemptions(), 0, in.expiresAt(), true, in.note(), actor, Instant.now());
        coupons.insert(c);
        return c;
    }

    @Transactional
    public Coupon update(UUID id, CouponUpdate in) {
        Coupon c = coupons.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (in.maxRedemptions() != null && in.maxRedemptions() < c.redeemedCount()) throw new DomainException(ErrorCode.VALIDATION, "maxRedemptions");
        coupons.update(id, in.active(), in.expiresAt(), Boolean.TRUE.equals(in.clearExpiry()), in.maxRedemptions(), in.note());
        return coupons.byId(id).orElseThrow();
    }

    /** Un solo error (COUPON_INVALID) para todo lo que no sea «hay pagada vigente» (COUPON_NOT_APPLICABLE). */
    @Transactional
    public Sub redeem(UUID tenantId, UUID userId, String rawCode) {
        if (attempts.get(tenantId, k -> new AtomicInteger()).incrementAndGet() > MAX_ATTEMPTS) throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", 600);
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase();
        Coupon c = coupons.byCode(code).orElseThrow(() -> new DomainException(ErrorCode.COUPON_INVALID));
        if (coupons.redeemedBy(c.id(), tenantId)) throw new DomainException(ErrorCode.COUPON_INVALID);
        boolean paidOpen = subs.openOf(tenantId).stream().anyMatch(s -> s.source() != SubscriptionSource.COUPON);
        if (paidOpen) throw new DomainException(ErrorCode.COUPON_NOT_APPLICABLE);
        if (!coupons.consume(c.id())) throw new DomainException(ErrorCode.COUPON_INVALID);
        Instant now = Instant.now();
        for (Sub open : subs.openOf(tenantId)) subs.update(open.with(SubscriptionStatus.CANCELLED, open.currentPeriodStart(), open.currentPeriodEnd(), true));   // cupón anterior: lo sustituye
        Sub s = new Sub(UUID.randomUUID(), tenantId, c.planId(), c.period(), SubscriptionSource.COUPON, SubscriptionStatus.ACTIVE, null, now, now,
                SubscriptionService.plus(now, c.period()), false, c.id(), null, null, null, userId, now, now);
        subs.insert(s);
        coupons.insertRedemption(c.id(), tenantId, s.id(), userId);
        subscriptions.changed(tenantId);
        subscriptions.notifyActivated(s);
        return s;
    }
}
```

Añadir en `SubscriptionService`: `void notifyActivated(Sub s) { notifier.activated(s); }`.

- [ ] **Step 5: DTOs y endpoints**

En `BillingDtos`:

```java
    public record CouponCreate(@Size(max = 24) String code, @NotBlank String planCode, @NotNull SubscriptionPeriod period, @NotNull @Min(1) @Max(100000) Integer maxRedemptions,
                               Instant expiresAt, @Size(max = 500) String note) { }
    public record CouponUpdate(Boolean active, Instant expiresAt, Boolean clearExpiry, @Min(1) Integer maxRedemptions, @Size(max = 500) String note) { }
    public record CouponView(UUID id, String code, String planCode, SubscriptionPeriod period, int maxRedemptions, int redeemedCount, Instant expiresAt, boolean active, String note, Instant createdAt) { }
    public record CouponRedeemRequest(@NotBlank @Size(max = 24) String code) { }
```

`PlatformBillingController` (inyectar `CouponService couponService`, `CouponStore coupons`):

```java
    @GetMapping("/coupons")
    public List<CouponView> coupons() { return coupons.all().stream().map(this::couponView).toList(); }

    @PostMapping("/coupons")
    @ResponseStatus(HttpStatus.CREATED)
    public CouponView createCoupon(@Valid @RequestBody CouponCreate body) {
        CouponStore.Coupon c = couponService.create(actor(), body);
        platformSettings.recordAudit(actor(), "billing.coupon.create", c.code(), "plan=" + body.planCode() + " period=" + c.period() + " max=" + c.maxRedemptions());
        return couponView(c);
    }

    @PatchMapping("/coupons/{id}")
    public CouponView updateCoupon(@PathVariable UUID id, @Valid @RequestBody CouponUpdate body) {
        CouponStore.Coupon c = couponService.update(id, body);
        platformSettings.recordAudit(actor(), "billing.coupon.update", c.code(), "active=" + c.active() + " max=" + c.maxRedemptions());
        return couponView(c);
    }

    private CouponView couponView(CouponStore.Coupon c) {
        String planCode = plans.byId(c.planId()).map(BillingPlanStore.Plan::code).orElse(null);
        return new CouponView(c.id(), c.code(), planCode, c.period(), c.maxRedemptions(), c.redeemedCount(), c.expiresAt(), c.active(), c.note(), c.createdAt());
    }
```

`TenantBillingController` (inyectar `CouponService couponService`):

```java
    @PostMapping("/coupon")
    public BillingOverview redeem(@Valid @RequestBody CouponRedeemRequest body) {
        couponService.redeem(TenantContext.require(), AuthenticatedPrincipal.current().userId(), body.code());
        return overview();
    }
```

- [ ] **Step 6: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='CouponFlowTest,SubscriptionFlowTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(billing): cupones del superadmin que regalan un periodo de un plan, con canje limitado por institución

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 10: Portal: suscripciones por institución, suscripción manual, pagos y reembolso manual

**Files:**
- Modify: `B/billing/internal/web/PlatformBillingController.java`, `B/billing/internal/web/BillingDtos.java`, `B/billing/internal/SubscriptionStore.java` (`historyOf`)
- Create: `B/billing/internal/PlatformBillingQueries.java`
- Test: `T/billing/internal/web/PlatformBillingControllerTest.java`

**Interfaces:**
- Produces:
  - `PlatformBillingQueries`: `record TenantRow(UUID tenantId, String slug, String name, String planCode, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status, Instant currentPeriodEnd, boolean cancelAtPeriodEnd, Integer maxUsers)`; `List<TenantRow> subscriptions(String status, String query, int page, int size)`; `record PaymentRow(UUID id, UUID tenantId, String tenantSlug, String planCode, int amountCents, String status, Instant paidAt, Instant refundedAt)`; `List<PaymentRow> payments(Instant from, Instant to, UUID tenantId, int page, int size)`.
  - `SubscriptionStore.historyOf(UUID tenantId, int limit)`.
  - HTTP: `GET /api/platform/billing/subscriptions?status&query&page&size`; `GET /api/platform/billing/tenants/{id}`; `POST /api/platform/billing/tenants/{id}/subscription {planCode, period, periodEnd, note}`; `DELETE /api/platform/billing/tenants/{id}/subscription` (200 con el detalle); `GET /api/platform/billing/payments?from&to&tenantId&page&size`; `POST /api/platform/billing/payments/{id}/refunded`.
  - `BillingDtos.ManualSubscription(planCode, period, periodEnd, note)`, `TenantSubscriptionRow(TenantRow tenant, int usedUsers)`, `TenantBillingDetail(tenant, current, scheduled, history, payments)`.

- [ ] **Step 1: Prueba**

`T/billing/internal/web/PlatformBillingControllerTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.billing.internal.PaymentStore;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformBillingControllerTest extends BillingTestSupport {

    @Autowired PaymentStore payments;

    @Test
    void listsTenantsWithTheirPlanAndFiltersByQueryAndStatus() {
        MvcTestResult r = platformGet("/api/platform/billing/subscriptions?query=" + t.slug());
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(r)).contains("\"slug\":\"" + t.slug() + "\"").contains("\"planCode\":\"FREE\"").contains("\"usedUsers\":1");
        assertThat(TenantApi.body(platformGet("/api/platform/billing/subscriptions?status=ACTIVE&query=" + t.slug()))).doesNotContain(t.slug());
    }

    @Test
    void manualSubscriptionGrantsAPlanAndRevokeExpiresIt() {
        String end = Instant.now().plusSeconds(86_400L * 90).toString();
        MvcTestResult r = platformPost("/api/platform/billing/tenants/" + t.tenantId() + "/subscription",
                "{\"planCode\":\"PRO\",\"period\":\"ANNUAL\",\"periodEnd\":\"" + end + "\",\"note\":\"factura 2026-017\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("PRO");
        MvcTestResult detail = platformGet("/api/platform/billing/tenants/" + t.tenantId());
        assertThat(TenantApi.<String>json(detail, "$.current.source")).isEqualTo("MANUAL");
        assertThat(TenantApi.body(detail)).contains("factura 2026-017");
        assertThat(platformDelete("/api/platform/billing/tenants/" + t.tenantId() + "/subscription").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/billing"), "$.entitlement.planCode")).isEqualTo("FREE");
        assertThat(platformDelete("/api/platform/billing/tenants/" + t.tenantId() + "/subscription").getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("billing.subscription.manual").contains("billing.subscription.revoke");
        assertThat(platformPost("/api/platform/billing/tenants/" + UUID.randomUUID() + "/subscription", "{\"planCode\":\"PRO\",\"period\":\"MONTHLY\",\"periodEnd\":\"" + end + "\"}").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void paymentsHistoryFiltersAndRefundIsManualAndIdempotent() {
        UUID pay = UUID.randomUUID();
        payments.insertIfAbsent(new PaymentStore.Payment(pay, t.tenantId(), null, "PLATFORM_PLAN", 5000, "SALE-X1", "COMPLETED", Instant.now(), null));
        MvcTestResult r = platformGet("/api/platform/billing/payments?tenantId=" + t.tenantId());
        assertThat(TenantApi.body(r)).contains("\"amountCents\":5000").contains(t.slug());
        assertThat(TenantApi.body(platformGet("/api/platform/billing/payments?from=2030-01-01T00:00:00Z"))).doesNotContain("\"amountCents\":5000");
        assertThat(platformPost("/api/platform/billing/payments/" + pay + "/refunded", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(platformPost("/api/platform/billing/payments/" + pay + "/refunded", "{}").getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(platformGet("/api/platform/billing/payments?tenantId=" + t.tenantId()))).contains("\"status\":\"REFUNDED\"");
    }
}
```

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=PlatformBillingControllerTest`
Expected: FAIL (404/compilación).

- [ ] **Step 3: Consultas**

`B/billing/internal/PlatformBillingQueries.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Listados del portal entre instituciones (tablas globales). El conteo de usuarios sale de {@code Entitlements} (RLS). */
@Component
public class PlatformBillingQueries {

    public record TenantRow(UUID tenantId, String slug, String name, String planCode, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status,
                            Instant currentPeriodEnd, boolean cancelAtPeriodEnd, Integer maxUsers) { }
    public record PaymentRow(UUID id, UUID tenantId, String tenantSlug, String planCode, int amountCents, String status, Instant paidAt, Instant refundedAt) { }

    private final JdbcClient jdbc;

    PlatformBillingQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Suscripción vigente por institución (la de effective_from mayor entre ACTIVE/PAST_DUE ya efectivas) o FREE. {@code status=FREE} filtra sin suscripción. */
    @Transactional(readOnly = true)
    public List<TenantRow> subscriptions(String status, String query, int page, int size) {
        return jdbc.sql("""
                WITH cur AS (
                  SELECT DISTINCT ON (s.tenant_id) s.* FROM tenant_subscription s
                   WHERE s.status IN ('ACTIVE','PAST_DUE') AND s.effective_from <= now()
                   ORDER BY s.tenant_id, s.effective_from DESC)
                SELECT t.id, t.slug, t.name, coalesce(p.code, 'FREE') AS plan_code, cur.period, cur.source, cur.status, cur.current_period_end,
                       coalesce(cur.cancel_at_period_end, false) AS cancel, coalesce(p.max_users, (SELECT max_users FROM billing_plan WHERE kind = 'FREE')) AS max_users
                  FROM tenant t LEFT JOIN cur ON cur.tenant_id = t.id LEFT JOIN billing_plan p ON p.id = cur.plan_id
                 WHERE t.status = 'ACTIVE' AND t.id <> '00000000-0000-0000-0000-000000000000'
                   AND (:status::text IS NULL OR (:status = 'FREE' AND cur.id IS NULL) OR cur.status = :status)
                   AND (:q::text IS NULL OR t.slug ILIKE '%' || :q || '%' OR t.name ILIKE '%' || :q || '%')
                 ORDER BY t.name OFFSET :off LIMIT :size""")
                .param("status", status).param("q", query).param("off", page * size).param("size", size)
                .query((rs, n) -> new TenantRow(rs.getObject("id", UUID.class), rs.getString("slug"), rs.getString("name"), rs.getString("plan_code"),
                        rs.getString("period") == null ? null : SubscriptionPeriod.valueOf(rs.getString("period")),
                        rs.getString("source") == null ? null : SubscriptionSource.valueOf(rs.getString("source")),
                        rs.getString("status") == null ? null : SubscriptionStatus.valueOf(rs.getString("status")),
                        SubscriptionStore.ts(rs, "current_period_end"), rs.getBoolean("cancel"), rs.getObject("max_users", Integer.class))).list();
    }

    @Transactional(readOnly = true)
    public List<PaymentRow> payments(Instant from, Instant to, UUID tenantId, int page, int size) {
        return jdbc.sql("""
                SELECT b.id, b.tenant_id, t.slug, p.code AS plan_code, b.amount_cents, b.status, b.paid_at, b.refunded_at
                  FROM billing_payment b JOIN tenant t ON t.id = b.tenant_id
                  LEFT JOIN tenant_subscription s ON s.id = b.subscription_id LEFT JOIN billing_plan p ON p.id = s.plan_id
                 WHERE (:from::timestamptz IS NULL OR b.paid_at >= :from) AND (:to::timestamptz IS NULL OR b.paid_at < :to) AND (:t::uuid IS NULL OR b.tenant_id = :t)
                 ORDER BY b.paid_at DESC OFFSET :off LIMIT :size""")
                .param("from", SubscriptionStore.odt(from)).param("to", SubscriptionStore.odt(to)).param("t", tenantId).param("off", page * size).param("size", size)
                .query((rs, n) -> new PaymentRow(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("slug"), rs.getString("plan_code"),
                        rs.getInt("amount_cents"), rs.getString("status"), SubscriptionStore.ts(rs, "paid_at"), SubscriptionStore.ts(rs, "refunded_at"))).list();
    }
}
```

> Parámetros nulos con `::text`/`::uuid`/`::timestamptz` necesitan tipo explícito en JDBC; si `JdbcClient` lanza «could not determine data type», usar `.param("q", query, java.sql.Types.VARCHAR)` (y `Types.OTHER` para uuid, `Types.TIMESTAMP_WITH_TIMEZONE` para fechas).

`SubscriptionStore`: `public List<Sub> historyOf(UUID tenantId, int limit)` con `SELECT … WHERE tenant_id = :t ORDER BY created_at DESC LIMIT :l`.

- [ ] **Step 4: Endpoints**

En `BillingDtos`:

```java
    public record ManualSubscription(@NotBlank String planCode, @NotNull SubscriptionPeriod period, @NotNull Instant periodEnd, @Size(max = 500) String note) { }
    public record TenantSubscriptionRow(PlatformBillingQueries.TenantRow tenant, int usedUsers) { }
    public record TenantBillingDetail(TenantSubscriptionRow tenant, SubscriptionView current, SubscriptionView scheduled, List<SubscriptionView> history,
                                      List<PlatformBillingQueries.PaymentRow> payments) { }
```

`PlatformBillingController` (inyectar `PlatformBillingQueries queries`, `SubscriptionService subscriptions`, `SubscriptionStore subs`, `PaymentStore payments`, `TenantLookup tenants`, `Entitlements entitlements`):

```java
    @GetMapping("/subscriptions")
    public List<TenantSubscriptionRow> subscriptions(@RequestParam(required = false) String status, @RequestParam(required = false) String query,
                                                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return queries.subscriptions(blankToNull(status), blankToNull(query), Math.max(0, page), Math.min(Math.max(1, size), 200)).stream()
                .map(r -> new TenantSubscriptionRow(r, entitlements.current(r.tenantId()).usedUsers())).toList();
    }

    @GetMapping("/tenants/{id}")
    public TenantBillingDetail tenant(@PathVariable UUID id) {
        var info = tenants.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        TenantSubscriptionRow row = queries.subscriptions(null, info.slug(), 0, 200).stream().filter(r -> r.tenantId().equals(id)).findFirst()
                .map(r -> new TenantSubscriptionRow(r, entitlements.current(id).usedUsers())).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Map<UUID, BillingPlanStore.Plan> byId = new java.util.HashMap<>();
        plans.all().forEach(p -> byId.put(p.id(), p));
        Instant now = Instant.now();
        List<SubscriptionView> history = subs.historyOf(id, 50).stream().map(s -> TenantBillingController.view(s, byId)).toList();
        return new TenantBillingDetail(row, TenantBillingController.view(subs.currentOf(id, now).orElse(null), byId),
                TenantBillingController.view(subs.scheduledOf(id, now).orElse(null), byId), history, queries.payments(null, null, id, 0, 50));
    }

    @PostMapping("/tenants/{id}/subscription")
    public TenantBillingDetail grant(@PathVariable UUID id, @Valid @RequestBody ManualSubscription body) {
        tenants.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        subscriptions.grantManual(id, actor(), body.planCode().trim().toUpperCase(), body.period(), body.periodEnd(), body.note());
        platformSettings.recordAudit(actor(), "billing.subscription.manual", body.planCode(), "tenant=" + id + " period=" + body.period() + " until=" + body.periodEnd());
        return tenant(id);
    }

    @DeleteMapping("/tenants/{id}/subscription")
    public TenantBillingDetail revoke(@PathVariable UUID id) {
        tenants.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        subscriptions.revokeManual(id);
        platformSettings.recordAudit(actor(), "billing.subscription.revoke", null, "tenant=" + id);
        return tenant(id);
    }

    @GetMapping("/payments")
    public List<PlatformBillingQueries.PaymentRow> payments(@RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
                                                            @RequestParam(required = false) UUID tenantId, @RequestParam(defaultValue = "0") int page,
                                                            @RequestParam(defaultValue = "50") int size) {
        return queries.payments(from, to, tenantId, Math.max(0, page), Math.min(Math.max(1, size), 200));
    }

    @PostMapping("/payments/{id}/refunded")
    public void refunded(@PathVariable UUID id) {
        if (!payments.markRefunded(id)) throw new DomainException(ErrorCode.BILLING_STATE);
        platformSettings.recordAudit(actor(), "billing.payment.refunded", null, "payment=" + id);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
```

(`TenantLookup.byId` devuelve `Optional<TenantInfo>` con `slug()`; `@RequestParam Instant` se convierte desde ISO-8601; si no, añadir `@DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)`.)

- [ ] **Step 5: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='PlatformBillingControllerTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/billing backend/src/test/java/cloud/aulasvirtuales/lms/billing
git commit -m "feat(billing): portal con suscripciones por institución, suscripción manual, historial de pagos y reembolso manual

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 11: Puerta de IA y derecho en `/me`

**Files:**
- Modify: `B/forum/internal/SemanticSearchService.java` (estado `NOT_IN_PLAN`), `B/forum/internal/SemanticIndexScheduler.java:33-40` (omitir sin IA)
- Modify: `B/auth/internal/web/AuthDtos.java:13-14`, `B/auth/internal/web/AuthController.java:80-88`
- Test: `T/billing/internal/AiGateTest.java`; reactivar la aserción de `/me` en `SubscriptionFlowTest`

**Interfaces:**
- Produces: `SemanticSearchService.NOT_IN_PLAN = "NOT_IN_PLAN"`; `MeResponse` gana el campo final `Entitlement entitlement` (nulo para plataforma).
- Consumes: `Entitlements.current()`, `Entitlements.current(UUID)`.

- [ ] **Step 1: Prueba**

`T/billing/internal/AiGateTest.java`:

```java
package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class AiGateTest extends BillingTestSupport {

    @Test
    void semanticSearchReportsNotInPlanOnFreeAndMeExposesTheEntitlement() {
        String courseId = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"AI1\",\"fullName\":\"IA 1\"}"), "$.id");
        MvcTestResult r = api.get(admin, "/api/tenant/courses/" + courseId + "/forum/search/semantic?q=hola");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(r, "$.status")).isEqualTo("NOT_IN_PLAN");
        MvcTestResult me = api.get(admin, "/api/auth/me");
        assertThat(TenantApi.<String>json(me, "$.entitlement.planCode")).isEqualTo("FREE");
        assertThat(TenantApi.<Boolean>json(me, "$.entitlement.aiEnabled")).isFalse();
        assertThat(TenantApi.<Integer>json(me, "$.entitlement.maxUsers")).isEqualTo(5);

        Instant now = Instant.now();
        subs.insert(EntitlementServiceTest.sub(plans, t.tenantId(), "BASIC", SubscriptionStatus.ACTIVE, now.minusSeconds(1), now.plus(Duration.ofDays(30)), false));
        entitlementService.invalidate(t.tenantId());
        assertThat(TenantApi.<String>json(api.get(admin, "/api/tenant/courses/" + courseId + "/forum/search/semantic?q=hola"), "$.status")).isNotEqualTo("NOT_IN_PLAN");
        assertThat(TenantApi.<Boolean>json(api.get(admin, "/api/auth/me"), "$.entitlement.aiEnabled")).isTrue();
        assertThat(TenantApi.body(platform.get(root, "/api/auth/me"))).contains("\"entitlement\":null");
    }
}
```

> La ruta real de la búsqueda semántica del muro está en `ForumSemanticSearchController` (`grep -n "@GetMapping" B/forum/internal/web/ForumSemanticSearchController.java`); ajustar la URL de la prueba si difiere.

- [ ] **Step 2: Ver que falla**

Run: `cd backend && ./mvnw -q test -Dtest=AiGateTest`
Expected: FAIL (`status` es `UNAVAILABLE`; `/me` sin `entitlement`).

- [ ] **Step 3: Implementar**

`SemanticSearchService`: constante `public static final String NOT_IN_PLAN = "NOT_IN_PLAN";` (javadoc «El plan de la institución no incluye IA (spec cobros A §8)»); inyectar `Entitlements entitlements`; en `search(...)`, tras obtener `auth` y antes de `embed(...)`:

```java
        if (!entitlements.current().aiEnabled()) return new SemanticPage(List.of(), NOT_IN_PLAN);
```

`SemanticIndexScheduler.tick()`: inyectar `Entitlements entitlements` y, dentro del bucle, antes de `runAs`: `if (!entitlements.current(tenantId).aiEnabled()) continue;   // sin plan de pago no se gasta IA (spec cobros A §8)`.

`AuthDtos.MeResponse`: último campo `Entitlement entitlement` (import `cloud.aulasvirtuales.lms.billing.Entitlement`). `AuthController.me()`: inyectar `Entitlements entitlements`; plataforma ⇒ `null`; usuario ⇒ `entitlements.current()`. Actualizar todos los `new AuthDtos.MeResponse(...)` (`grep -rn "MeResponse(" backend/src`).

- [ ] **Step 4: Ejecutar**

Run: `cd backend && ./mvnw -q test -Dtest='AiGateTest,SubscriptionFlowTest,ModularityTest,*Semantic*,*AuthController*'`
Expected: PASS (`forum → billing` y `auth → billing` son dependencias permitidas).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/forum backend/src/main/java/cloud/aulasvirtuales/lms/auth backend/src/test
git commit -m "feat(billing): la IA exige plan de pago (búsqueda semántica NOT_IN_PLAN, indexado omitido) y /me expone el derecho

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 12: Humo, despliegue y suite completa del backend

**Files:**
- Create: `infra/smoke-billing.sh`
- Modify: `docs/deploy.md` (nuevo §20), `infra/docker-compose.api.yml` (`PUBLIC_API_BASE_URL` en `app` y `platform-app`; `grep -n "MEDIA_BUNNY_WEBHOOK_BASE_URL" infra/*` muestra dónde se declaran las variables), `backend/README.md`

- [ ] **Step 1: Humo**

`infra/smoke-billing.sh`:

```bash
#!/usr/bin/env bash
# Comprobaciones del módulo de cobros. Uso: API=https://api.aulasvirtuales.cloud [ADMIN_API=https://admin-api.aulasvirtuales.cloud] [PLATFORM_TOKEN=...] ./infra/smoke-billing.sh
set -euo pipefail
API="${API:?API es obligatoria}"
ok() { echo "OK    $*"; }
fail() { echo "FALLO $*"; exit 1; }

body=$(curl -s "$API/api/public/plans" || true)
[[ "$body" == *'"code":"FREE"'* && "$body" == *'"code":"BASIC"'* && "$body" == *'"annualDiscountPct"'* ]] || fail "public/plans no devuelve los planes: $body"
ok "public/plans devuelve FREE y BASIC con descuento anual"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{"id":"WH-smoke","event_type":"X"}' "$API/api/webhooks/paypal" || true)
[[ "$code" == 401 ]] || fail "webhook sin firma: HTTP $code (esperado 401)"
ok "webhook sin firma responde 401"

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/tenant/billing" || true)
[[ "$code" == 401 || "$code" == 404 ]] || fail "tenant/billing sin sesión: HTTP $code"
ok "tenant/billing exige sesión (HTTP $code)"

code=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/platform/billing/plans" || true)
case "$code" in 401|404) ok "billing/plans cerrado en la app pública (HTTP $code)" ;; *) fail "billing/plans en la app pública: HTTP $code" ;; esac

if [[ -n "${ADMIN_API:-}" && -n "${PLATFORM_TOKEN:-}" ]]; then
  body=$(curl -s -H "Authorization: Bearer $PLATFORM_TOKEN" "$ADMIN_API/api/platform/settings/paypal" || true)
  [[ "$body" == *'"webhookUrl"'* ]] || fail "settings/paypal no responde: $body"
  ok "settings/paypal responde"
fi
```

`chmod +x infra/smoke-billing.sh`.

- [ ] **Step 2: Despliegue**

`docs/deploy.md`, nuevo `## 20. Cobros: planes de plataforma y PayPal (módulo billing, V27)` con estas secciones, en este orden:

1. **Respaldo y prueba de V27 sobre una copia**: `billing_plan` con 5 filas (4 activas), `billing:manage` en todos los `admin`, las seis tablas **sin RLS a propósito**.
2. **Variables**: `PUBLIC_API_BASE_URL=https://api.aulasvirtuales.cloud` en `app` y `platform-app` (añadir al compose junto a `MEDIA_BUNNY_WEBHOOK_BASE_URL`).
3. **Reconstruir** `app` ×2 y `platform-app`; Workers público y admin.
4. **Portal**: pegar credenciales **sandbox** en `/console/settings/paypal`, «Probar», «Registrar webhook»; en una institución de pruebas hacer un checkout con una cuenta *buyer* del sandbox; comprobar `ACTIVE` en `/console/billing/subscriptions` y el pago en `/console/billing/payments`; cambiar a `live`, pegar las credenciales reales y volver a «Registrar webhook» (los ids difieren por entorno).
5. **Vigilancia**: consultar `paypal_event` con `error IS NOT NULL` y `platform_audit` la primera semana.
6. **Humo**: `API=https://api.aulasvirtuales.cloud ./infra/smoke-billing.sh`.
7. **Reversión** (solo si nada se ha cobrado): eliminar las seis tablas de cobros, la capability `billing:manage` (y sus filas en `role_capability`) y la fila de la versión 27 en `flyway_schema_history`; luego desplegar el backend anterior. Escribir las sentencias exactas en el documento.

`backend/README.md`: párrafo «Cobros» con el fake (`FakePayPal`, `app.billing.paypal.api-base-url`) y las variables.

- [ ] **Step 3: Suite completa**

Run: `cd backend && ./mvnw -q verify` (Docker) o `./mvnw -q test -Dtest.external-db=jdbc:postgresql://localhost:5433/aulas` sobre una BD fresca.
Expected: `EXIT=0`, 0 fallos, 0 errores. Anotar el total de pruebas para `estado-actual`.

- [ ] **Step 4: Commit**

```bash
git add infra/smoke-billing.sh docs/deploy.md infra backend/README.md
git commit -m "docs(billing): humo, despliegue §20 y variables de entorno de cobros

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 13: Frontend: contrato, cliente y derecho en `MeResponse`

**Files:**
- Create: `F/lib/billing/types.ts`, `F/lib/billing/api.ts`, `F/lib/billing/keys.ts`, `F/lib/billing/hooks.ts`, `F/lib/billing/money.ts`
- Modify: `F/lib/tenant/types.ts:27-35` (`MeResponse.entitlement`), `F/lib/api/types.ts` (tipos del portal: `PayPalSettings`, `BillingPlanView`, `BillingSettingsView`, `CouponView`, `TenantSubscriptionRow`, `TenantBillingDetail`, `PaymentRow`)
- Test: `F/lib/billing/money.test.ts`, `F/lib/billing/hooks.test.tsx`

**Interfaces:**
- Produces (`types.ts`):

```ts
export type PlanKind = 'FREE' | 'TIERED' | 'COMMUNITY';
export type SubscriptionPeriod = 'MONTHLY' | 'ANNUAL';
export type SubscriptionSource = 'PAYPAL' | 'COUPON' | 'MANUAL';
export type SubscriptionStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';
export interface Entitlement { planCode: string; kind: PlanKind; maxUsers: number | null; usedUsers: number; aiEnabled: boolean; sellingEnabled: boolean; status: SubscriptionStatus | null; periodEnd: string | null; cancelAtPeriodEnd: boolean }
export interface PriceView { code: string; name: string; kind: PlanKind; maxUsers: number | null; monthlyPriceCents: number; annualPriceCents: number; annualAllowed: boolean; active: boolean; description: string | null }
export interface SubscriptionView { id: string; planCode: string | null; planName: string | null; period: SubscriptionPeriod; source: SubscriptionSource; status: SubscriptionStatus; effectiveFrom: string; currentPeriodStart: string | null; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean }
export interface PaymentView { id: string; amountCents: number; status: 'COMPLETED' | 'REFUNDED'; paidAt: string; planCode: string | null }
export interface BillingOverview { entitlement: Entitlement; current: SubscriptionView | null; scheduled: SubscriptionView | null; plans: PriceView[]; annualDiscountPct: number; salesContactUrl: string | null; payments: PaymentView[]; paypalConfigured: boolean }
export interface PublicPlans { plans: PriceView[]; annualDiscountPct: number; salesContactUrl: string | null }
```

- `api.ts`: `billingApi.overview()`, `checkout(planCode, period)` → `{subscriptionId, approveUrl}`, `afterReturn(subscriptionId)`, `cancel()`, `redeem(code)` (todas contra `tenant/billing/...`).
- `keys.ts`: `billingKey = ['billing']`, `billingOverviewKey = [...billingKey, 'overview']`.
- `hooks.ts`: `useBillingOverview(initial?)`, `useCheckout()`, `useAfterReturn()`, `useCancelPlan()`, `useRedeemCoupon()` (mutaciones invalidan `billingOverviewKey` y `['me']`).
- `money.ts`: `formatUsd(cents, locale)` → `"US$ 20,00"`/`"US$20.00"` con `Intl.NumberFormat(locale, {style:'currency', currency:'USD'})`; `monthlyEquivalent(annualCents)` = `Math.round(annualCents / 12)`.
- `MeResponse.entitlement: Entitlement | null`.

- [ ] **Step 1: Pruebas**

`F/lib/billing/money.test.ts`:

```ts
import { formatUsd, monthlyEquivalent } from './money';

describe('money', () => {
  it('formats cents as USD in the given locale', () => {
    expect(formatUsd(2000, 'en')).toBe('$20.00');
    expect(formatUsd(20400, 'es').replace(/ /g, ' ')).toMatch(/204,00/);
    expect(formatUsd(0, 'en')).toBe('$0.00');
  });
  it('computes the monthly equivalent of an annual price', () => {
    expect(monthlyEquivalent(20400)).toBe(1700);
  });
});
```

`F/lib/billing/hooks.test.tsx`:

```tsx
import { renderHook, waitFor } from '@/test/render';
import { useBillingOverview } from './hooks';
import type { BillingOverview } from './types';

const overview: BillingOverview = {
  entitlement: { planCode: 'FREE', kind: 'FREE', maxUsers: 5, usedUsers: 2, aiEnabled: false, sellingEnabled: false, status: null, periodEnd: null, cancelAtPeriodEnd: false },
  current: null, scheduled: null, plans: [], annualDiscountPct: 15, salesContactUrl: null, payments: [], paypalConfigured: false,
};

describe('useBillingOverview', () => {
  it('loads the overview through the BFF', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(overview));
    const { result } = renderHook(() => useBillingOverview());
    await waitFor(() => expect(result.current.data?.entitlement.planCode).toBe('FREE'));
    expect(vi.mocked(fetch).mock.calls[0]?.[0]).toContain('/bff/tenant/billing');
  });
});
```

(Si `@/test/render` no exporta `renderHook`, usar el de `@testing-library/react` envuelto con `renderWithProviders`' `wrapper`; ver cómo lo hace `F/lib/gamification/hooks.test.tsx` si existe.)

- [ ] **Step 2: Ver que fallan**

Run: `cd frontend && pnpm test -- src/lib/billing`
Expected: FAIL (módulos inexistentes).

- [ ] **Step 3: Implementar**

`F/lib/billing/money.ts`:

```ts
/** Centavos → moneda USD en el idioma de la persona (sin decimales perdidos: siempre dos). */
export function formatUsd(cents: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'currency', currency: 'USD', minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(cents / 100);
}

/** Lo que cuesta al mes un plan anual (para mostrar «equivale a X/mes»). */
export function monthlyEquivalent(annualCents: number): number { return Math.round(annualCents / 12); }
```

`F/lib/billing/api.ts`:

```ts
import { api } from '@/lib/api/client';
import type { BillingOverview, SubscriptionPeriod } from './types';

export interface CheckoutResponse { subscriptionId: string; approveUrl: string }

export const billingApi = {
  overview: () => api.get<BillingOverview>('tenant/billing'),
  checkout: (planCode: string, period: SubscriptionPeriod) => api.post<CheckoutResponse>('tenant/billing/checkout', { planCode, period }),
  afterReturn: (subscriptionId: string) => api.post<BillingOverview>('tenant/billing/return', { subscriptionId }),
  cancel: () => api.post<BillingOverview>('tenant/billing/cancel', {}),
  redeem: (code: string) => api.post<BillingOverview>('tenant/billing/coupon', { code }),
};
```

`F/lib/billing/keys.ts`:

```ts
export const billingKey = ['billing'] as const;
export const billingOverviewKey = [...billingKey, 'overview'] as const;
```

`F/lib/billing/hooks.ts`:

```ts
'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { billingApi } from './api';
import { billingOverviewKey } from './keys';
import type { BillingOverview, SubscriptionPeriod } from './types';

export { billingOverviewKey };

export function useBillingOverview(initialData?: BillingOverview) {
  return useQuery<BillingOverview>({ queryKey: billingOverviewKey, queryFn: billingApi.overview, initialData, staleTime: 10_000 });
}
const invalidate = [billingOverviewKey, ['me'] as const];
export function useCheckout() { return useApiMutation((v: { planCode: string; period: SubscriptionPeriod }) => billingApi.checkout(v.planCode, v.period), invalidate); }
export function useAfterReturn() { return useApiMutation((subscriptionId: string) => billingApi.afterReturn(subscriptionId), invalidate); }
export function useCancelPlan() { return useApiMutation(() => billingApi.cancel(), invalidate); }
export function useRedeemCoupon() { return useApiMutation((code: string) => billingApi.redeem(code), invalidate); }
```

`F/lib/tenant/types.ts`: `import type { Entitlement } from '@/lib/billing/types';` y en `MeResponse` el campo `entitlement: Entitlement | null;` (actualizar los objetos `me` de las pruebas que construyen `MeResponse` a mano: `grep -rln "capabilities: \[" frontend/src | xargs grep -L entitlement` y añadir `entitlement: null`).

`F/lib/api/types.ts` (portal), al final:

```ts
// ---- cobros (backend: billing)
export interface PayPalSettings { fields: SettingView[]; mode: 'sandbox' | 'live'; configured: boolean; webhookConfigured: boolean; webhookUrl: string }
export interface PayPalTestResult { ok: boolean; message: string; elapsedMs: number }
export interface WebhookRegistration { webhookId: string; url: string; created: boolean }
export interface BillingPlanView { id: string; code: string; name: string; kind: 'FREE' | 'TIERED' | 'COMMUNITY'; maxUsers: number | null; monthlyPriceCents: number; annualPriceCents: number; annualAllowed: boolean; active: boolean; sortOrder: number; description: string | null; paypalMonthlyReady: boolean; paypalAnnualReady: boolean }
export interface BillingSettingsView { annualDiscountPct: number; graceDays: number; salesContactUrl: string | null; payoutFeePct: number }
export interface CouponView { id: string; code: string; planCode: string | null; period: 'MONTHLY' | 'ANNUAL'; maxRedemptions: number; redeemedCount: number; expiresAt: string | null; active: boolean; note: string | null; createdAt: string }
export interface TenantSubscriptionRow { tenant: { tenantId: string; slug: string; name: string; planCode: string; period: 'MONTHLY' | 'ANNUAL' | null; source: 'PAYPAL' | 'COUPON' | 'MANUAL' | null; status: 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED' | null; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean; maxUsers: number | null }; usedUsers: number }
export interface PaymentRow { id: string; tenantId: string; tenantSlug: string; planCode: string | null; amountCents: number; status: 'COMPLETED' | 'REFUNDED'; paidAt: string; refundedAt: string | null }
export interface TenantBillingDetail { tenant: TenantSubscriptionRow; current: import('@/lib/billing/types').SubscriptionView | null; scheduled: import('@/lib/billing/types').SubscriptionView | null; history: import('@/lib/billing/types').SubscriptionView[]; payments: PaymentRow[] }
```

- [ ] **Step 4: Ejecutar**

Run: `cd frontend && pnpm test -- src/lib/billing src/lib/auth && pnpm typecheck`
Expected: PASS; `tsc` limpio (todos los `MeResponse` literales con `entitlement`).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib
git commit -m "feat(frontend): contrato y cliente de cobros; MeResponse expone el derecho del plan

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 14: Frontend: «Plan y pagos» (`/admin/billing`)

**Files:**
- Create: `F/app/tenant/(app)/admin/billing/page.tsx`, `lazy-billing-view.tsx`, `billing-view.tsx`, `plan-grid.tsx`, `billing-view.test.tsx`, `plan-grid.test.tsx`
- Modify: `F/components/app/tenant-shell.tsx:53-57` (entrada «Plan y pagos»), `F/proxy.ts` (nada: `/admin` ya es protegido), `frontend/messages/es.json` y `en.json` (bloque `admin.billing` y `nav.billing`)

**Interfaces:**
- Consumes: `useBillingOverview`, `useCheckout`, `useAfterReturn`, `useCancelPlan`, `useRedeemCoupon`, `formatUsd`, `monthlyEquivalent`, `QuotaBar`, `Card*`, `Badge`, `Button`, `Alert`, `AlertDialog`, `Table*`, `Input`, `Field`, `useToast`.
- Produces: `BillingView({ initial, locale })`, `PlanGrid({ plans, annualDiscountPct, currentCode, currentPeriod, period, onPeriod, onChoose, busyCode, paypalConfigured, salesContactUrl })`.

- [ ] **Step 1: Textos**

`frontend/messages/es.json`, dentro de `"admin"` (línea 371), nuevo bloque:

```json
    "billing": {
      "title": "Plan y pagos", "description": "El plan de tu institución, el uso de usuarios y el historial de cobros.",
      "currentPlan": "Plan actual", "free": "Gratis", "usersLabel": "Usuarios", "usersOf": "{used} de {max}", "usersUnlimited": "{used} (sin límite)", "usersNearLimit": "Cerca del tope",
      "renewsOn": "Se renueva el {date}", "endsOn": "Termina el {date}", "periodMonthly": "Mensual", "periodAnnual": "Anual",
      "statusACTIVE": "Activo", "statusPAST_DUE": "Pago pendiente", "statusPENDING": "Esperando a PayPal", "statusCANCELLED": "Cancelado", "statusEXPIRED": "Vencido",
      "sourceCOUPON": "Cupón", "sourceMANUAL": "Asignado por la plataforma", "sourcePAYPAL": "PayPal",
      "aiOn": "Inteligencia artificial activa", "aiOff": "La plataforma incluye inteligencia artificial. Se activa con un plan de pago.",
      "scheduled": "Cambio programado", "scheduledBody": "Pasarás al plan {plan} ({period}) el {date}.",
      "pastDueBody": "PayPal no pudo cobrar la renovación. Revisa tu método de pago en PayPal; mantendrás el plan unos días de gracia.",
      "plansTitle": "Planes", "monthly": "Mensual", "annual": "Anual", "annualDiscount": "−{pct} %", "perMonth": "/mes", "perYear": "/año", "equivalent": "equivale a {price}/mes",
      "upTo": "Hasta {n} usuarios", "unlimitedUsers": "Usuarios ilimitados", "includesAi": "Incluye IA", "noAi": "Sin IA",
      "choose": "Elegir", "current": "Tu plan", "chooseConfirmTitle": "Cambiar a {plan}", "upgradeBody": "El nuevo plan se activa ahora mismo. PayPal empezará a cobrarlo cuando termine el periodo que ya pagaste.",
      "downgradeBody": "Conservas tu plan actual hasta el {date}; ese día pasas a {plan}.", "firstBody": "Te llevamos a PayPal para aprobar el pago. Vuelves aquí al terminar.",
      "goToPaypal": "Continuar a PayPal", "paypalNotConfigured": "Los cobros aún no están configurados en la plataforma.",
      "salesTitle": "¿Más de 100 usuarios?", "salesBody": "Te preparamos un plan a medida.", "salesCta": "Contactar ventas",
      "couponTitle": "¿Tienes un cupón?", "couponPlaceholder": "Código", "couponApply": "Canjear", "couponApplied": "Cupón canjeado", "couponInvalid": "El cupón no es válido.",
      "couponNotApplicable": "No se puede canjear mientras tengas un plan de pago vigente.", "couponTooMany": "Demasiados intentos. Espera unos minutos.",
      "paymentsTitle": "Pagos", "paymentsEmpty": "Aún no hay pagos.", "paymentDate": "Fecha", "paymentPlan": "Plan", "paymentAmount": "Importe", "paymentStatus": "Estado", "paymentCOMPLETED": "Cobrado", "paymentREFUNDED": "Reembolsado",
      "cancel": "Cancelar plan", "cancelTitle": "¿Cancelar el plan?", "cancelBody": "Mantendrás el plan hasta el {date}. Después pasarás al plan gratuito: nadie pierde acceso, pero se limita el alta de usuarios y se apaga la IA.",
      "cancelConfirm": "Sí, cancelar", "cancelled": "Plan cancelado",
      "activating": "Activando tu plan…", "activated": "Plan activado", "returnCancelled": "No se completó el pago en PayPal. Puedes intentarlo de nuevo.",
      "returnPending": "PayPal aún no confirmó el pago. Vuelve a cargar esta página en unos segundos."
    },
```

En `"nav"`: `"billing": "Plan y pagos"`. Traducir ambos bloques en `en.json`.

- [ ] **Step 2: Pruebas**

`F/app/tenant/(app)/admin/billing/plan-grid.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { PriceView } from '@/lib/billing/types';
import { PlanGrid } from './plan-grid';

const plans: PriceView[] = [
  { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null },
  { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: null },
  { code: 'COMMUNITY', name: 'Comunidad', kind: 'COMMUNITY', maxUsers: null, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: false, active: true, description: null },
];

describe('PlanGrid', () => {
  it('shows monthly prices, marks the current plan and switches to annual with the discount', async () => {
    const onChoose = vi.fn();
    const onPeriod = vi.fn();
    const { container } = render(<PlanGrid plans={plans} annualDiscountPct={15} currentCode="FREE" currentPeriod={null} period="MONTHLY" onPeriod={onPeriod} onChoose={onChoose} busyCode={null} paypalConfigured salesContactUrl="mailto:ventas@x.test" />);
    expect(screen.getByText('$20.00')).toBeInTheDocument();
    expect(screen.getByText('Tu plan')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('radio', { name: /Anual/ }));
    expect(onPeriod).toHaveBeenCalledWith('ANNUAL');
    await userEvent.click(screen.getAllByRole('button', { name: 'Elegir' })[0]!);
    expect(onChoose).toHaveBeenCalledWith('BASIC');
    expect(screen.getByRole('link', { name: 'Contactar ventas' })).toHaveAttribute('href', 'mailto:ventas@x.test');
    await expectNoA11yViolations(container);
  });

  it('hides annual for monthly-only plans and disables buttons without PayPal', () => {
    render(<PlanGrid plans={plans} annualDiscountPct={15} currentCode="FREE" currentPeriod={null} period="ANNUAL" onPeriod={vi.fn()} onChoose={vi.fn()} busyCode={null} paypalConfigured={false} salesContactUrl={null} />);
    expect(screen.getByText('$204.00')).toBeInTheDocument();
    expect(screen.getByText(/solo es mensual|Solo mensual/)).toBeInTheDocument();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeDisabled();
  });
});
```

`billing-view.test.tsx`: tres pruebas con `fetch` simulado: (1) muestra «Usuarios 2 de 5», el aviso de IA apagada y la barra; (2) con `?paypal=return&subscription_id=I-1` (pasar `returnSubscriptionId` como prop desde la página) llama a `POST /bff/tenant/billing/return` y muestra «Plan activado» cuando la respuesta trae `current.status === 'ACTIVE'`; (3) el cupón inválido muestra «El cupón no es válido.» tras un 422 `COUPON_INVALID`. Usar `Response.json(body, {status})` en los mocks y `expectNoA11yViolations`.

- [ ] **Step 3: Ver que fallan**

Run: `cd frontend && pnpm test -- src/app/tenant/\\(app\\)/admin/billing`
Expected: FAIL (módulos inexistentes).

- [ ] **Step 4: Implementar**

`page.tsx`:

```tsx
import { getLocale, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { BillingOverview } from '@/lib/billing/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { LazyBillingView } from './lazy-billing-view';

export default async function BillingPage({ searchParams }: { searchParams: Promise<{ paypal?: string; subscription_id?: string }> }) {
  const sp = await searchParams;
  const t = await getTranslations('admin.billing');
  const locale = await getLocale();
  const { data } = await requireCapability('/admin/billing', 'billing:manage', (access) => serverApi<BillingOverview>('/api/tenant/billing', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyBillingView initial={data} locale={locale} paypalReturn={sp.paypal === 'return' ? 'return' : sp.paypal === 'cancel' ? 'cancel' : null} />
    </>
  );
}
```

> PayPal vuelve a `return_url` añadiendo `subscription_id` y `ba_token`; la vista usa `initial.current?.id ?? initial.scheduled?.id` cuando aún está `PENDING` (es la fila creada en el checkout) para llamar a `afterReturn`; si no hay ninguna pendiente, muestra `returnPending`.

`lazy-billing-view.tsx` (mismo patrón que `lazy-mail-form.tsx`, `dynamic(() => import('./billing-view').then(m => m.BillingView))` con un `Skeleton` de tres filas).

`plan-grid.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useLocale } from 'next-intl';
import { Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, RadioGroup, RadioGroupItem } from '@/components/ui';
import { formatUsd, monthlyEquivalent } from '@/lib/billing/money';
import type { PriceView, SubscriptionPeriod } from '@/lib/billing/types';

export interface PlanGridProps {
  plans: PriceView[]; annualDiscountPct: number; currentCode: string; currentPeriod: SubscriptionPeriod | null; period: SubscriptionPeriod;
  onPeriod: (p: SubscriptionPeriod) => void; onChoose: (code: string) => void; busyCode: string | null; paypalConfigured: boolean; salesContactUrl: string | null;
}

/** Cuadrícula de planes con conmutador mensual/anual. El plan gratuito nunca tiene botón (se llega cancelando). */
export function PlanGrid({ plans, annualDiscountPct, currentCode, currentPeriod, period, onPeriod, onChoose, busyCode, paypalConfigured, salesContactUrl }: PlanGridProps) {
  const t = useTranslations('admin.billing');
  const locale = useLocale();
  return (
    <section className="grid gap-6" aria-labelledby="plans-title">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h2 id="plans-title" className="text-lg font-semibold text-fg-primary">{t('plansTitle')}</h2>
        <RadioGroup value={period} onValueChange={(v) => onPeriod(v as SubscriptionPeriod)} className="flex gap-4" aria-label={t('plansTitle')}>
          <RadioGroupItem value="MONTHLY" label={t('monthly')} />
          <RadioGroupItem value="ANNUAL" label={`${t('annual')} ${t('annualDiscount', { pct: annualDiscountPct })}`} />
        </RadioGroup>
      </div>
      {!paypalConfigured ? <p className="text-sm text-fg-muted">{t('paypalNotConfigured')}</p> : null}
      <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
        {plans.map((p) => {
          const annual = period === 'ANNUAL';
          const monthlyOnly = annual && !p.annualAllowed;
          const cents = annual && p.annualAllowed ? p.annualPriceCents : p.monthlyPriceCents;
          const isCurrent = p.code === currentCode && (p.kind === 'FREE' || currentPeriod === null || currentPeriod === period || monthlyOnly);
          return (
            <Card key={p.code} data-current={isCurrent || undefined}>
              <CardHeader>
                <CardTitle className="flex items-center justify-between gap-3">{p.name}{isCurrent ? <Badge tone="accent">{t('current')}</Badge> : null}</CardTitle>
                <CardDescription>{p.maxUsers === null ? t('unlimitedUsers') : t('upTo', { n: p.maxUsers })} · {p.kind === 'FREE' ? t('noAi') : t('includesAi')}</CardDescription>
              </CardHeader>
              <CardContent className="grid gap-3">
                <p className="ds-numeral text-2xl text-fg-primary">{formatUsd(cents, locale)}<span className="text-sm text-fg-muted">{annual && p.annualAllowed ? t('perYear') : t('perMonth')}</span></p>
                {annual && p.annualAllowed && p.monthlyPriceCents > 0 ? <p className="text-xs text-fg-muted">{t('equivalent', { price: formatUsd(monthlyEquivalent(p.annualPriceCents), locale) })}</p> : null}
                {monthlyOnly ? <p className="text-xs text-fg-muted">{t('periodMonthly')} · {t('monthly').toLowerCase()} {/* solo mensual */}</p> : null}
                {p.description ? <p className="text-sm text-fg-muted">{p.description}</p> : null}
                {p.kind !== 'FREE' && !isCurrent ? (
                  <Button variant="primary" disabled={!paypalConfigured || monthlyOnly || busyCode !== null} loading={busyCode === p.code} onClick={() => onChoose(p.code)}>{t('choose')}</Button>
                ) : null}
              </CardContent>
            </Card>
          );
        })}
        {salesContactUrl ? (
          <Card>
            <CardHeader><CardTitle>{t('salesTitle')}</CardTitle><CardDescription>{t('salesBody')}</CardDescription></CardHeader>
            <CardContent><a className="inline-flex h-control items-center rounded-lg bg-fill-strong px-6 text-sm font-medium text-fg-on-strong" href={salesContactUrl}>{t('salesCta')}</a></CardContent>
          </Card>
        ) : null}
      </div>
    </section>
  );
}
```

> El texto «Solo mensual» para `monthlyOnly` sale de una clave nueva `monthlyOnly: "Solo mensual"` (añadirla a `admin.billing` en es/en y usar `t('monthlyOnly')` en vez de la expresión improvisada de arriba). `RadioGroupItem` y `Button loading`: comprobar los nombres reales en `components/ui/radio-group.tsx` y `button.tsx` (`grep -n "export" …`); si `Button` no tiene `loading`, usar `disabled` + `Spinner`.

`billing-view.tsx` (cliente): estado `period` (por defecto el del plan actual o `MONTHLY`), `useBillingOverview(initial)`, tarjetas:

1. **Plan actual**: nombre (`current?.planName ?? t('free')`), `Badge` de estado (`statusX`), `sourceX` si no es PayPal, «se renueva/termina el» con `Intl.DateTimeFormat(locale, {dateStyle:'medium'})`, `QuotaBar` con `value=entitlement.usedUsers`, `max=entitlement.maxUsers ?? Math.max(entitlement.usedUsers, 1)`, `valueText` = `usersOf`/`usersUnlimited`, `statusText=t('usersNearLimit')`, `hideStatus={entitlement.maxUsers === null}`; línea de IA (`aiOn`/`aiOff`); `Alert tone="warning"` con `pastDueBody` si `status === 'PAST_DUE'`; `Alert tone="info"` con `scheduledBody` si hay `scheduled`; botón «Cancelar plan» (`AlertDialog`) si `current && !current.cancelAtPeriodEnd`.
2. **Retorno de PayPal**: `useEffect` al montar con `paypalReturn === 'return'`: si `initial.scheduled?.status === 'PENDING' || initial.current?.status === 'PENDING'` llama a `afterReturn(id)`; mientras, `Alert tone="info"` «Activando tu plan…»; al terminar, `toast(activated)` si quedó `ACTIVE`, si no `Alert` con `returnPending`; `paypalReturn === 'cancel'` ⇒ `Alert tone="warning"` `returnCancelled`. Luego `router.replace('/admin/billing')` para limpiar la URL.
3. **PlanGrid** con `onChoose` que abre un `AlertDialog` de confirmación (`upgradeBody` si el nuevo plan tiene más usuarios o es Comunidad, `downgradeBody` con la fecha si no, `firstBody` si el actual es gratis) y al confirmar llama a `checkout` y hace `window.location.assign(approveUrl)`.
4. **Cupón**: `Field` + `Input` + `Button`; errores por código: `COUPON_INVALID` ⇒ `couponInvalid`, `COUPON_NOT_APPLICABLE` ⇒ `couponNotApplicable`, `RATE_LIMITED` ⇒ `couponTooMany`; éxito ⇒ `toast(couponApplied)`.
5. **Pagos**: `Table` con fecha, plan, importe (`formatUsd`), estado; `EmptyState` si vacío.

`tenant-shell.tsx`: tras la entrada de `settings`: `if (can(me, 'billing:manage')) institution.push({ href: '/admin/billing', label: t('billing'), icon: CreditCard });` (importar `CreditCard` de `lucide-react`).

- [ ] **Step 5: Ejecutar**

Run: `cd frontend && pnpm test -- src/app/tenant/\\(app\\)/admin/billing src/components/app && pnpm typecheck && pnpm lint`
Expected: PASS, limpio.

- [ ] **Step 6: Commit**

```bash
git add frontend/src frontend/messages
git commit -m "feat(frontend): pantalla «Plan y pagos» con planes, checkout PayPal, cupón, cancelación e historial

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 15: Frontend: tope en «Usuarios» y aviso de IA

**Files:**
- Create: `F/components/app/ai-plan-notice.tsx`, `F/components/app/ai-plan-notice.test.tsx`, `F/components/app/users-quota-banner.tsx`
- Modify: `F/app/tenant/(app)/admin/users/page.tsx`, `F/app/tenant/(app)/admin/users/users-table.tsx` (banner arriba), `F/app/tenant/(app)/admin/users/create-user-dialog.tsx:40-50` (error `PLAN_LIMIT_REACHED`), `F/app/tenant/(app)/courses/[id]/community/search/search-view.tsx:63-66`
- Modify: `frontend/messages/es.json`, `en.json` (`admin.users.planLimit`, `admin.users.quota*`, `community.search.notInPlan`)

**Interfaces:**
- Produces: `AiPlanNotice({ canManage: boolean })` (texto + enlace a `/admin/billing` si `canManage`); `UsersQuotaBanner({ entitlement })` (barra + `Alert` al ≥ 80 %, con enlace si `maxUsers` no es nulo).
- Consumes: `MeResponse.entitlement` (del `requireCapability` de la página), `useMe()` en el aviso de IA.

- [ ] **Step 1: Pruebas**

`F/components/app/ai-plan-notice.test.tsx`:

```tsx
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { AiPlanNotice } from './ai-plan-notice';

describe('AiPlanNotice', () => {
  it('links to billing for managers and shows plain text otherwise', async () => {
    const { container, rerender } = render(<AiPlanNotice canManage />);
    expect(screen.getByText(/incluye inteligencia artificial/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ver planes' })).toHaveAttribute('href', '/admin/billing');
    await expectNoA11yViolations(container);
    rerender(<AiPlanNotice canManage={false} />);
    expect(screen.queryByRole('link')).toBeNull();
  });
});
```

Añadir a `users-table.test.tsx` un caso: con `entitlement = {usedUsers: 4, maxUsers: 5, …}` aparece «Usuarios 4 de 5» y el aviso «Cerca del tope»; con `maxUsers: null` no hay barra de advertencia. Añadir a `create-user-dialog.test.tsx`: un 409 `{"code":"PLAN_LIMIT_REACHED","maxUsers":5,"used":5}` muestra el mensaje `planLimit` con el enlace a `/admin/billing`.

- [ ] **Step 2: Ver que fallan**

Run: `cd frontend && pnpm test -- src/components/app/ai-plan-notice src/app/tenant/\\(app\\)/admin/users`
Expected: FAIL.

- [ ] **Step 3: Implementar**

`ai-plan-notice.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { Sparkles } from 'lucide-react';
import { Alert } from '@/components/ui';
import { Link } from '@/components/ui/link';

/** El plan gratuito no incluye IA: la superficie que la usa muestra este aviso en lugar de la función (spec cobros A §12). */
export function AiPlanNotice({ canManage }: { canManage: boolean }) {
  const t = useTranslations('billing');
  return (
    <Alert tone="info" action={canManage ? <Link href="/admin/billing">{t('seePlans')}</Link> : undefined}>
      <span className="inline-flex items-center gap-3"><Sparkles aria-hidden className="size-icon-sm" />{t('aiNotInPlan')}</span>
    </Alert>
  );
}
```

Textos nuevos (es): bloque raíz `"billing": { "aiNotInPlan": "Esta plataforma incluye inteligencia artificial. Se activa con un plan de pago.", "seePlans": "Ver planes" }`; en `admin.users`: `"quotaLabel": "Usuarios"`, `"quotaOf": "{used} de {max}"`, `"quotaUnlimited": "{used} (sin límite)"`, `"quotaNear": "Cerca del tope"`, `"quotaFull": "Has llegado al tope de usuarios de tu plan.", "planLimit": "Tu plan admite {max} usuarios y ya hay {used}.", "seePlans": "Ver planes"`; en `community.search`: `"notInPlan": "La búsqueda por significado usa IA, que se activa con un plan de pago."`. Traducir en `en.json`.

`users-quota-banner.tsx`: recibe `entitlement: Entitlement`; `QuotaBar` con `hideStatus` si ilimitado; si `maxUsers !== null && usedUsers >= maxUsers` ⇒ `Alert tone="warning"` con `quotaFull` y enlace `seePlans`. `users/page.tsx`: pasar `me.entitlement` a `UsersTable` como prop `entitlement` y renderizar `<UsersQuotaBanner>` encima de la tabla cuando no sea nulo.

`create-user-dialog.tsx`, junto al manejo de `CONFLICT`:

```tsx
        if (isApiError(e) && e.code === 'PLAN_LIMIT_REACHED') {
          const p = e.problem as { maxUsers?: number; used?: number } | undefined;
          throw new ApiError(e.status, e.code, t('planLimit', { max: p?.maxUsers ?? 0, used: p?.used ?? 0 }));
        }
```

y bajo el `formError` del diálogo, si `error?.code === 'PLAN_LIMIT_REACHED'`, un `Link href="/admin/billing"` con `seePlans` (comprobar cómo expone `useApiForm` el error; si solo expone `formError: string`, guardar el código en un `useState` dentro del `catch`).

`search-view.tsx:64-66`: `if (status === 'NOT_IN_PLAN') return <AiPlanNotice canManage={canManage} />;` antes del `Alert` existente, con `canManage` = `me?.capabilities.includes('billing:manage') ?? false` desde `useMe()` (ya se usa `useMe` en otras vistas de la comunidad; si no, pasarlo como prop desde la página).

- [ ] **Step 4: Ejecutar**

Run: `cd frontend && pnpm test -- src/components/app src/app/tenant/\\(app\\)/admin/users src/app/tenant/\\(app\\)/courses && pnpm typecheck && pnpm lint`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src frontend/messages
git commit -m "feat(frontend): barra y tope de usuarios del plan en «Usuarios» y aviso de IA sin plan de pago

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 16: Landing del apex: sección «Precios» con planes reales

**Files:**
- Create: `F/lib/landing/plans.ts`, `F/lib/landing/plans.test.ts`, `F/components/landing/pricing-section.tsx`, `F/components/landing/pricing-section.test.tsx`
- Modify: `F/lib/landing/server.ts` (`getPublicPlans`), `F/app/platform/page.tsx` (pasar `plans`), `F/components/landing/landing-page.tsx:39-45,215-230,254` (sección y FAQ), `frontend/messages/es.json:2305-2334` y `en.json` (`landing.price*`, `a5`, `a6`)

**Interfaces:**
- Produces: `parsePublicPlans(raw: unknown): PublicPlans | null` (zod, tolerante: planes defectuosos se descartan); `getPublicPlans(host): Promise<PublicPlans | null>` (caché 5 min, `revalidate: 300`, `tags: ['plans']`, nunca lanza; 404 ⇒ null; en `next dev` sin backend usa `SAMPLE_PLANS`); `PricingSection({ plans, locale })`.

- [ ] **Step 1: Pruebas**

`F/lib/landing/plans.test.ts`:

```ts
import { parsePublicPlans } from './plans';

describe('parsePublicPlans', () => {
  it('keeps valid plans, drops broken ones and reads the discount', () => {
    const r = parsePublicPlans({ annualDiscountPct: 15, salesContactUrl: 'mailto:v@x.test', plans: [
      { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null },
      { code: 'BAD', name: '', kind: 'TIERED', maxUsers: -1, monthlyPriceCents: 'x' },
    ] });
    expect(r?.plans.map((p) => p.code)).toEqual(['FREE']);
    expect(r?.annualDiscountPct).toBe(15);
    expect(r?.salesContactUrl).toBe('mailto:v@x.test');
  });
  it('returns null for a malformed payload', () => { expect(parsePublicPlans({ nope: true })).toBeNull(); });
});
```

`F/components/landing/pricing-section.test.tsx`: renderiza con dos planes, comprueba «$20.00», «/mes», el texto de usuarios, el conmutador anual (`$204.00`) y `expectNoA11yViolations`; con `plans=null` no renderiza nada (`container.firstChild === null`).

- [ ] **Step 2: Ver que fallan**

Run: `cd frontend && pnpm test -- src/lib/landing/plans src/components/landing/pricing`
Expected: FAIL.

- [ ] **Step 3: Implementar**

`F/lib/landing/plans.ts`:

```ts
import { z } from 'zod';
import type { PriceView, PublicPlans } from '@/lib/billing/types';

const planSchema = z.object({
  code: z.string().regex(/^[A-Z][A-Z0-9_]{1,31}$/), name: z.string().min(1).max(80), kind: z.enum(['FREE', 'TIERED', 'COMMUNITY']),
  maxUsers: z.number().int().min(1).nullable(), monthlyPriceCents: z.number().int().min(0), annualPriceCents: z.number().int().min(0),
  annualAllowed: z.boolean(), active: z.boolean(), description: z.string().max(500).nullish(),
});
const responseSchema = z.object({ plans: z.array(z.unknown()), annualDiscountPct: z.number().int().min(0).max(90), salesContactUrl: z.string().nullish() });

/** Valida `GET /api/public/plans`; los planes defectuosos se descartan en lugar de romper la portada. Nunca lanza. */
export function parsePublicPlans(raw: unknown): PublicPlans | null {
  const top = responseSchema.safeParse(raw);
  if (!top.success) return null;
  const plans: PriceView[] = [];
  for (const c of top.data.plans) {
    const p = planSchema.safeParse(c);
    if (p.success) plans.push({ ...p.data, description: p.data.description ?? null });
  }
  const url = top.data.salesContactUrl ?? null;
  return { plans, annualDiscountPct: top.data.annualDiscountPct, salesContactUrl: url && /^(https:\/\/|mailto:)/.test(url) ? url : null };
}

export const SAMPLE_PLANS: PublicPlans = {
  annualDiscountPct: 15, salesContactUrl: null,
  plans: [
    { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: 'Hasta 5 usuarios. Sin IA.' },
    { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: 'De 6 a 20 usuarios. Incluye IA.' },
    { code: 'STANDARD', name: 'Estándar', kind: 'TIERED', maxUsers: 50, monthlyPriceCents: 5000, annualPriceCents: 51000, annualAllowed: true, active: true, description: 'De 21 a 50 usuarios.' },
    { code: 'PRO', name: 'Pro', kind: 'TIERED', maxUsers: 100, monthlyPriceCents: 10000, annualPriceCents: 102000, annualAllowed: true, active: true, description: 'De 51 a 100 usuarios.' },
  ],
};
```

`F/lib/landing/server.ts`, nueva función con el mismo patrón que `getPublicDirectory`:

```ts
/** Planes para la sección de precios. Caché 5 min. 404 o fallo ⇒ null (la sección se oculta); en `next dev` sin backend, datos de muestra. */
export async function getPublicPlans(host: string): Promise<PublicPlans | null> {
  try {
    const res = await fetchBackend('/api/public/plans', { host, next: { revalidate: 300, tags: ['plans'] } });
    if (res.ok) return parsePublicPlans(await res.json());
  } catch { /* sin planes */ }
  return process.env.NODE_ENV === 'development' ? SAMPLE_PLANS : null;
}
```

`pricing-section.tsx` (cliente, por el conmutador): `'use client'`; props `{ plans: PublicPlans | null; locale: string }`; si `plans` es nulo o sin planes devuelve `null`; `useState<'MONTHLY'|'ANNUAL'>('MONTHLY')`; mismos estilos que las tarjetas de la landing (`rounded-xl bg-bg-surface p-8 shadow-sm ring-1 ring-inset ring-border-subtle`); por plan: nombre, precio (`formatUsd`, `/mes` o `/año` con el equivalente mensual en anual), usuarios («Hasta N usuarios» / «Usuarios ilimitados»), «Incluye IA» salvo gratuito, descripción; CTA «Crear mi institución» que enlaza a `#crear` (el hero); tarjeta final «¿Más de 100 usuarios?» con `salesContactUrl` si existe. Textos en `landing.pricing*` (es/en): `pricingTitle: "Precios claros"`, `pricingText: "Empieza gratis con hasta 5 usuarios. Cuando crezcas, elige el plan por número de usuarios; el anual tiene {pct} % de descuento."`, `monthly`, `annual`, `perMonth`, `perYear`, `equivalent`, `upTo`, `unlimited`, `includesAi`, `noAi`, `cta: "Crear mi institución"`, `salesTitle`, `salesBody`, `salesCta`.

`landing-page.tsx`: `interface Props` gana `plans: PublicPlans | null` y `locale: string`; el enlace de navegación «Precios» se muestra si `plans?.plans.length || CONTACT_EMAIL`; la sección `#precios` existente se sustituye por `<PricingSection plans={plans} locale={locale} />` seguida, si `mailto` y no hay planes, por el bloque de contacto actual (se conserva como respaldo); FAQ: `a5` pasa a «Cursos, catálogo, matrícula, comunidad, tareas e IA en los planes de pago. Las clases en vivo y los certificados aún no.» y `a6` a «Gratis hasta 5 usuarios; después, planes por número de usuarios desde 20 USD al mes. Consulta la sección Precios.» (`a6NoContact` igual que `a6`). `app/platform/page.tsx`: `const [directory, plans] = await Promise.all([getPublicDirectory(host), getPublicPlans(host)]);` y pasar `plans` y `locale={await getLocale()}`.

- [ ] **Step 4: Ejecutar**

Run: `cd frontend && pnpm test -- src/lib/landing src/components/landing && pnpm typecheck && pnpm lint`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src frontend/messages
git commit -m "feat(frontend): la landing muestra los planes reales con precio mensual y anual

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 17: Portal: pantalla «PayPal»

**Files:**
- Create: `F/app/platform/console/settings/paypal/page.tsx`, `lazy-paypal-form.tsx`, `paypal-form.tsx`, `paypal-form.test.tsx`
- Modify: `F/components/app/platform-shell.tsx:36-51` (entrada en «Servicios»), `frontend/messages/es.json`, `en.json` (`platformPayPal`, `nav.paypal`)

**Interfaces:**
- Consumes: `PayPalSettings`, `PayPalTestResult`, `WebhookRegistration` (`lib/api/types`), `useApiForm`, `api`, `CopyField`, `RadioGroup`, `PasswordInput`, `Badge`.

- [ ] **Step 1: Prueba**

`paypal-form.test.tsx` (mismo esqueleto que `mail-form.test.tsx`):

```tsx
import type { PayPalSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { PayPalForm } from './paypal-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const configured: PayPalSettings = {
  mode: 'sandbox', configured: true, webhookConfigured: false, webhookUrl: 'https://api.aulasvirtuales.cloud/api/webhooks/paypal',
  fields: [
    { key: 'paypal.mode', secret: false, set: true, value: 'sandbox', last4: null },
    { key: 'paypal.client_id', secret: false, set: true, value: 'AbCdEfGh-client-id-000000', last4: null },
    { key: 'paypal.client_secret', secret: true, set: true, value: null, last4: '0000' },
    { key: 'paypal.webhook_id', secret: false, set: false, value: null, last4: null },
    { key: 'paypal.product_id', secret: false, set: false, value: null, last4: null },
  ],
};

describe('PayPalForm', () => {
  it('masks the secret, shows the webhook URL and saves only typed secrets', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body ?? '{}'))); return Response.json(configured); });
    const { container } = render(<PayPalForm initial={configured} />);
    expect(screen.getByText('••••0000')).toBeInTheDocument();
    expect(screen.getByDisplayValue('https://api.aulasvirtuales.cloud/api/webhooks/paypal')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('radio', { name: /Producción/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ mode: 'live', clientId: 'AbCdEfGh-client-id-000000', webhookId: '', productId: '' });
    await expectNoA11yViolations(container);
  });

  it('tests the connection and registers the webhook', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u) => String(u).endsWith('/test')
      ? Response.json({ ok: true, message: 'Credenciales válidas (sandbox)', elapsedMs: 120 })
      : Response.json({ webhookId: 'WHTEST00001', url: configured.webhookUrl, created: true }));
    render(<PayPalForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Credenciales válidas/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Registrar webhook' }));
    expect(await screen.findByText(/WHTEST00001/)).toBeInTheDocument();
    expect(refresh).toHaveBeenCalled();
  });
});
```

- [ ] **Step 2: Ver que falla**

Run: `cd frontend && pnpm test -- src/app/platform/console/settings/paypal`
Expected: FAIL.

- [ ] **Step 3: Implementar**

`page.tsx` (copiar `settings/mail/page.tsx` cambiando `platformMail`→`platformPayPal`, el tipo `PayPalSettings`, la ruta `/api/platform/settings/paypal` y `LazyPayPalForm`). `lazy-paypal-form.tsx` igual que `lazy-mail-form.tsx`.

`paypal-form.tsx`: esquema zod `{ mode: z.enum(['sandbox','live']), clientId: string ≤128, clientSecret: string ≤128, webhookId: string ≤32, productId: string ≤64 }`; `toBody` envía `mode`, `clientId`, `webhookId`, `productId` siempre y `clientSecret` solo si se escribió; `FIELD_OF_KEY` para los 422 con `missing`; secciones: **Modo** (`RadioGroup` sandbox/live con ayuda «usa el sandbox hasta que el primer cobro de prueba funcione»), **Credenciales** (client id, secreto con `PasswordInput` y `••••last4` + «Reemplazar»), **Webhook** (`CopyField` con `initial.webhookUrl`, campo `webhookId`, botón «Registrar webhook» que hace `api.post('platform/settings/paypal/webhook')`, muestra `webhookId` devuelto y `router.refresh()`), **Estado** (`Badge` configurado / webhook listo), botones «Probar conexión» (`api.post('platform/settings/paypal/test', { settings: toBody(values) })` con resultado `ok/message/elapsedMs`) y «Guardar». Textos `platformPayPal.*` (es): `title: "PayPal"`, `description: "Credenciales de la cuenta de PayPal de la plataforma. Todos los cobros (planes y, más adelante, membresías) entran en esta cuenta."`, `mode`, `modeSandbox: "Sandbox (pruebas)"`, `modeLive: "Producción"`, `modeHelp`, `clientId`, `clientSecret`, `replace`, `webhookTitle`, `webhookUrl`, `webhookUrlHelp: "Pega esta URL en PayPal o pulsa «Registrar webhook» para que lo creemos por ti."`, `webhookId`, `register: "Registrar webhook"`, `registered: "Webhook registrado: {id}"`, `test: "Probar conexión"`, `save: "Guardar"`, `saved`, `statusConfigured`, `statusMissing`, `webhookReady`, `webhookMissing`, `productId`, `productIdHelp: "Lo crea el primer cobro; solo cámbialo si PayPal lo pide."`. `nav.paypal: "PayPal"`. `platform-shell.tsx`: en el grupo de servicios, tras `mail`: `{ href: '/console/settings/paypal', label: t('paypal'), icon: CreditCard }`.

- [ ] **Step 4: Ejecutar**

Run: `cd frontend && pnpm test -- src/app/platform/console/settings/paypal && pnpm typecheck && pnpm lint`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src frontend/messages
git commit -m "feat(frontend): pantalla PayPal del portal (modo, credenciales, prueba y registro del webhook)

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 18: Portal: Cobros (planes y ajustes, suscripciones, pagos, cupones)

**Files:**
- Create: `F/app/platform/console/billing/plans/{page,plans-view,lazy-plans-view,plans-view.test}.tsx`, `F/app/platform/console/billing/subscriptions/{page,subscriptions-view,subscriptions-view.test}.tsx`, `F/app/platform/console/billing/subscriptions/[id]/{page,tenant-billing-view,lazy-tenant-billing-view,tenant-billing-view.test}.tsx`, `F/app/platform/console/billing/payments/{page,payments-view,payments-view.test}.tsx`, `F/app/platform/console/billing/coupons/{page,coupons-view,lazy-coupons-view,coupons-view.test}.tsx`
- Create: `F/lib/platform-billing/{api,keys,hooks}.ts`
- Modify: `F/components/app/platform-shell.tsx` (grupo «Cobros»), `F/proxy.ts` (nada: `/console/**` ya protegido), `frontend/messages/es.json`, `en.json` (`platformBilling.*`, `nav.groupBilling`, `nav.billingPlans`, `nav.billingSubscriptions`, `nav.billingPayments`, `nav.billingCoupons`)

**Interfaces:**
- `lib/platform-billing/api.ts`: `platformBillingApi.plans()`, `createPlan(body)`, `updatePlan(id, body)`, `settings()`, `updateSettings(body)`, `subscriptions(params)`, `tenant(id)`, `grant(id, body)`, `revoke(id)`, `payments(params)`, `refunded(paymentId)`, `coupons()`, `createCoupon(body)`, `updateCoupon(id, body)` (rutas `platform/billing/...`).
- `keys.ts`: `platformBillingKey`, `plansKey`, `settingsKey`, `subscriptionsKey(params)`, `tenantKey(id)`, `paymentsKey(params)`, `couponsKey`.
- `hooks.ts`: `useQuery`/`useApiMutation` por recurso, invalidando la clave del recurso.

- [ ] **Step 1: Pruebas (una por vista, con `fetch` simulado y axe)**

- `plans-view.test.tsx`: lista los planes con precio mensual y anual calculado; editar el precio de BASIC envía `PATCH /bff/platform/billing/plans/{id}` con `{ monthlyPriceCents: 2500 }`; el plan FREE no tiene interruptor «Activo»; el formulario de ajustes envía `PUT /bff/platform/billing/settings` con `{ annualDiscountPct: 20 }`; crear plan con `code` en minúsculas muestra el error de validación.
- `subscriptions-view.test.tsx`: tabla con institución, plan, periodo, estado (`Badge`), «usuarios 4/5», renovación; el filtro de estado y el buscador cambian la query (`status=PAST_DUE`, `query=insti`); cada fila enlaza a `/console/billing/subscriptions/{tenantId}`.
- `tenant-billing-view.test.tsx`: detalle con plan actual, programado, historial y pagos; «Asignar plan» abre el diálogo (plan, periodo, fecha de fin, nota) y envía `POST .../tenants/{id}/subscription`; con suscripción manual vigente aparece «Retirar plan manual» (`DELETE`).
- `payments-view.test.tsx`: tabla con fecha, institución, plan, importe, estado; filtros de fechas e institución; «Marcar reembolsado» pide confirmación (`AlertDialog`) y envía `POST .../payments/{id}/refunded`; los `REFUNDED` no tienen botón.
- `coupons-view.test.tsx`: crear cupón (plan, periodo, canjes, caducidad, nota; código opcional) muestra el código devuelto con `CopyField`; desactivar envía `PATCH` con `{ active: false }`; la tabla muestra `redeemedCount/maxRedemptions`.

- [ ] **Step 2: Ver que fallan**

Run: `cd frontend && pnpm test -- src/app/platform/console/billing`
Expected: FAIL.

- [ ] **Step 3: Implementar**

Páginas (servidor): patrón de `settings/mail/page.tsx` con `requireSession('/console/billing/<x>', (access) => serverApi<T>('/api/platform/billing/<x>', access))` y `PageHeader`; la de suscripciones recibe `searchParams` (`status`, `query`, `page`) y los pasa a la vista; la de detalle usa `params.id`.

Vistas (cliente) con los componentes de `components/ui`:

- **`plans-view.tsx`**: `Table` (código, nombre, tipo, usuarios, mensual, anual, activo, PayPal listo ✓/—, acciones «Editar»); diálogo de edición (`Dialog` + `useApiForm` con `name`, `maxUsers`, `monthlyPriceCents` como USD con dos decimales convertido a centavos, `annualAllowed`, `active` (deshabilitado en FREE), `sortOrder`, `description`); botón «Nuevo plan» (mismo formulario más `code` y `kind`); tarjeta «Ajustes de cobros» (`annualDiscountPct`, `graceDays`, `salesContactUrl`, `payoutFeePct` con ayuda «se usa en los retiros de las instituciones (fase C)»). Al guardar precio o descuento, `toast` con «Los planes de PayPal se volverán a crear en el próximo pago».
- **`subscriptions-view.tsx`**: barra de filtros (`Select` de estado: todos, FREE, ACTIVE, PAST_DUE, PENDING; `Input` de búsqueda con `?query=` en la URL mediante `router.replace`), `Table` con `TableRow interactive` que navega al detalle, `Pagination` por `page`.
- **`tenant-billing-view.tsx`**: cabecera (nombre, slug, enlace a `/console/tenants/{id}`), tarjeta del plan actual (plan, periodo, origen, estado, periodo, usuarios usados/tope), tarjeta «Programado», `Table` del historial (plan, periodo, origen, estado, desde, hasta), `Table` de pagos; acciones «Asignar plan» (diálogo: `Select` de plan (no FREE), periodo, `Input type="datetime-local"` de fin, nota; advertencia «Si hay una suscripción de PayPal vigente se cancelará») y «Retirar plan manual» (`AlertDialog`), ambas con `useApiMutation` e invalidación de `tenantKey(id)` y `subscriptionsKey`.
- **`payments-view.tsx`**: filtros `from`/`to` (`Input type="date"`, se envían como ISO a medianoche UTC) y `tenantId` (campo de texto con el slug: el backend filtra por `tenantId`, así que la vista resuelve el slug con `GET /bff/platform/billing/subscriptions?query=` y toma `tenantId` de la primera coincidencia exacta), `Table`, botón «Marcar reembolsado» con `AlertDialog`.
- **`coupons-view.tsx`**: formulario de creación en `Card` (código opcional con ayuda «vacío = generado», `Select` de plan (no FREE), periodo (anual deshabilitado si el plan no lo admite), canjes máximos, caducidad opcional, nota); al crear, `Alert tone="success"` con `CopyField` del código; `Table` (código con copiar, plan, periodo, canjes `x/y`, caduca, activo `Switch` que hace `PATCH`, nota).

`platform-shell.tsx`: nuevo grupo tras «Servicios»:

```tsx
      ...group('platform.billing', t('groupBilling'), CreditCard, [
        { href: '/console/billing/plans', label: t('billingPlans'), icon: Layers },
        { href: '/console/billing/subscriptions', label: t('billingSubscriptions'), icon: Building2 },
        { href: '/console/billing/payments', label: t('billingPayments'), icon: Receipt },
        { href: '/console/billing/coupons', label: t('billingCoupons'), icon: Ticket },
      ]),
```

Textos `platformBilling.*` (es/en) para todas las etiquetas anteriores; `nav.groupBilling: "Cobros"`, `nav.billingPlans: "Planes"`, `nav.billingSubscriptions: "Suscripciones"`, `nav.billingPayments: "Pagos"`, `nav.billingCoupons: "Cupones"`.

- [ ] **Step 4: Ejecutar**

Run: `cd frontend && pnpm test -- src/app/platform/console/billing src/components/app && pnpm typecheck && pnpm lint && pnpm build`
Expected: PASS; presupuesto de bundle OK (cada ruta nueva ≤ 300 KB; si alguna se pasa, mover el formulario a un `lazy-*.tsx` con `dynamic()`).

- [ ] **Step 5: Commit**

```bash
git add frontend/src frontend/messages
git commit -m "feat(frontend): portal de cobros con planes y ajustes, suscripciones por institución, pagos y cupones

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

### Task 19: Verificación final, memoria y documentación

**Files:**
- Modify: `memory/context/estado-actual.md` (entrada de cierre de A), `memory/knowledge/aprendizajes.md` (sección «Cobros»), `memory/backlog.md` (pendientes y diferidos de A), `memory/00-index.md` (enlace al plan), `frontend/README.md` (rutas nuevas), `docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md` §17 (enmiendas que surjan al implementar)

- [ ] **Step 1: Suites completas**

Run (backend): `cd backend && ./mvnw -q verify` → `EXIT=0`, 0 fallos. Run (frontend): `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → en verde y presupuesto OK. Anotar totales (pruebas backend, archivos/pruebas Vitest, KB de las rutas nuevas).

- [ ] **Step 2: Humo local**

Levantar el backend local (`backend/README.md`) con `app.billing.paypal.api-base-url` apuntando a un `FakePayPal` o con credenciales sandbox reales, y ejecutar `API=http://localhost:8080 ./infra/smoke-billing.sh`. Con sandbox real: hacer un checkout completo desde `/admin/billing` de una institución local y comprobar `ACTIVE` y el pago en `/console/billing/payments`.

- [ ] **Step 3: Memoria (obsidian-markdown, con wikilinks y properties)**

- `estado-actual.md`: nueva primera viñeta «**Cobros, subproyecto A implementado (fecha, rama, commits, migración V27; pendiente de revisión final, fusión y despliegue)**» con: módulo `billing`, qué entra, totales de verificación, qué NO se probó (PayPal real salvo lo que se haya hecho), siguiente paso (revisión de rama, despliegue §20, luego spec de B).
- `aprendizajes.md`: sección «Cobros» con (1) tablas globales sin RLS y su efecto en `RlsInvariantTest`/`BackupFlowTest`; (2) la SPI `UserSlotGuard` para evitar el ciclo `identity → billing → notification → identity`; (3) `start_time` futuro en PayPal para cambiar de plan sin prorrateo; (4) verificación del webhook con los bytes crudos; (5) `platform_setting.updated_by` exige un `platform_user` incluso cuando escribe la app pública.
- `backlog.md`: «Cobros A: pendientes y diferidos» — cupones de porcentaje, reembolsos desde el portal vía API, prorrateo, facturas, métricas de ingresos, B (membresías) y C (retiros).
- `00-index.md`: añadir el plan junto a la spec.

- [ ] **Step 4: Commit**

```bash
git add memory frontend/README.md docs
git commit -m "docs(memoria): cobros A implementado; aprendizajes y pendientes

Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>"
```

---

## Autorrevisión del plan (hecha al escribirlo)

- **Cobertura de la spec:** §1 (modelo) → Tareas 1, 2; §2 decisiones → 1–8; §3 módulo → 2, 3; §4 datos → 1; §4.1 ajustes → 1, 4, 5; §5 precios/PayPal → 4, 5; §6 ciclo de vida → 6, 8, 10; §7 webhook → 7; §8 tope e IA → 3, 11, 15; §9 cupones → 9, 14, 18; §10 avisos → 7; §11 API → 4–10; §12 frontend → 13–18; §13 seguridad → 3, 4, 7, 9; §14 pruebas → cada tarea + 12, 19; §15 despliegue → 12; §17 enmiendas → 1 (E1), 3 (E2), 4 (E3).
- **Review Focus:** 1 → `UserSlotGuardTest.concurrentCreatesNeverExceedTheLimit`; 2 → `PayPalWebhookTest.activatedEventActivatesAndSaleCompletedRecordsOnePaymentEvenIfRepeated`; 3 → `CouponFlowTest.couponIsNotApplicableOverAPaidSubscriptionAndPayingDuringACouponStartsAtItsEnd` y `SubscriptionFlowTest.upgradeApplies…`; 4 → `PlanCatalogTest.changingTheDiscountOrThePriceInvalidatesPayPalPlans`; 5 → `BillingReconcilerTest.expiredManualFallsToFreeKeepingUsersAndNotifies`.
- **Consistencia de tipos:** `SubscriptionStore.Sub` (18 campos) se usa igual en Tareas 2, 3, 6–11; `Entitlement` (9 campos) en 2, 11, 13; `PayPalClient.Subscription(id, status, approveUrl, startTime, nextBillingTime, planId)` en 4, 6; `BillingNotifier` con 6 métodos en 6, 7, 8, 9; `SubscriptionService.changed/notifyActivated/plus/expire/markPastDue/reconcile` en 6–10.
- **Sin marcadores:** las notas «comprobar el nombre real de X» señalan verificaciones contra el código existente, no trabajo sin especificar.
