# Cobros · Subproyecto A — Planes de plataforma, PayPal, tope de usuarios, puerta de IA y cupones

Fecha: 2026-10-14 · Estado: spec para revisión · ADR: [[0060-modelo-de-negocio-dos-modos-de-institucion]], [[0061-paypal-subscriptions-y-webhook]] · Migración prevista: `V27__billing_plans.sql` · Base: `main` en `dec3f4c` (última migración V26).

Subproyectos relacionados (specs posteriores): **B** monetización de contenido (membresía de la institución, alta pública de miembros desde la landing, libro mayor de ingresos) y **C** retiros (métodos de retiro, solicitudes, aprobación e historial en el portal, comisión). Esta spec fija el modelo de negocio completo (§1) y diseña solo A.

## 1. Modelo de negocio (decidido, cubre A, B y C)

Dos fuentes de ingreso: **suscripción de la institución a la plataforma** y **comisión sobre lo que las instituciones venden**. Toda institución está en uno de dos modos, determinado por su plan:

| | Modo institución (cerrado) | Modo comunidad (abierto, estilo Skool) |
|---|---|---|
| Planes | `FREE` ≤5 usuarios $0 · `BASIC` 6–20 $20/mes · `STANDARD` 21–50 $50/mes · `PRO` 51–100 $100/mes · >100: «contactar ventas» (plan a medida asignado por el superadmin) | `COMMUNITY` $20/mes, **solo mensual** |
| Periodo | mensual o anual (anual con descuento, 15 % por defecto) | mensual |
| Tope de usuarios | por tramo; cuenta **todos** los usuarios activos o pendientes (admins, docentes, estudiantes) | **sin límite** |
| Cómo entran los estudiantes | el administrador los crea y matricula | **se inscriben solos** desde la página pública pagando la membresía de la institución (precio ≥ 0 fijado por la institución); el administrador conserva el alta manual para becados y personal (B) |
| Venta de contenido | no | sí; la plataforma gana la **comisión del 10 %** (parametrizable) al **retirar** fondos (C). No hay segunda comisión al vender |
| IA | solo con plan pagado; el gratuito muestra «la plataforma incluye IA; se activa con un plan de pago» | sí |
| Cobro | PayPal, cuenta de la plataforma, credenciales del superadmin | igual; lo que pagan los miembros entra a la cuenta de la plataforma y se acredita a la institución en su libro mayor (B); retira con solicitud aprobada a mano en 24 h (C) |

Reglas transversales: USD único; sin facturas fiscales ni reembolsos automáticos (un reembolso se hace en PayPal y se registra a mano); **al vencer un plan nadie pierde acceso**: la institución cae a `FREE`, no puede crear usuarios por encima del tope y se apaga la IA; los compradores de membresía son usuarios de la institución (en `COMMUNITY` no cuentan porque no hay tope). Cupones del superadmin regalan un plan (mensual o anual) durante un periodo.

**Éxito de A:** (1) el superadmin pega sus credenciales de PayPal, prueba, registra el webhook y edita precios sin tocar código; (2) un administrador pasa de `FREE` a `BASIC` desde su panel, PayPal cobra cada mes y la plataforma lo refleja sola; (3) el sexto usuario de una institución gratuita se rechaza con un mensaje que lleva a los planes; (4) la IA solo responde con plan pagado; (5) un cupón activa un plan sin pasar por PayPal y vence solo.

## 2. Decisiones de A

| Tema | Decisión | Descartado |
|---|---|---|
| Recurrencia | **PayPal Subscriptions API** (producto + *billing plan* por plan×periodo + suscripción aprobada una vez) con **webhook verificado** e idempotente, más conciliación al volver del checkout y repaso periódico | Orders API con renovación manual (churn; inservible para membresías mensuales de B) |
| Cliente PayPal | `RestClient` propio contra `api-m(.sandbox).paypal.com`; sin SDK | SDK Java de PayPal (abandonado) |
| Dónde corre | Checkout, retorno, webhook y conciliación en la app pública (`app`); el portal (`platform-app`) solo configura, prueba, registra el webhook y edita planes/cupones/suscripciones manuales | — |
| Tablas | **Globales, sin RLS** (como `ai_call`, `platform_setting`): el portal las lista entre instituciones; son registros de dinero y **no entran en el respaldo** de la institución | tablas con RLS (el portal tendría que recorrer `runAs` por tenant) |
| Derecho (entitlement) | Derivado de la suscripción vigente, cacheado 30 s por institución; sin fila ⇒ `FREE` | columna `plan` en `tenant` |
| Cambio de plan | Nueva suscripción PayPal con `start_time = fin del periodo actual` y cancelación de la anterior: **sin doble cobro ni prorrateo**. Subir aplica al instante; bajar o cambiar periodo aplica al fin del periodo | `revise` de PayPal (exige reaprobación y no cambia de frecuencia); cancelar y pagar de nuevo perdiendo días |
| Vencimiento | Pago fallido ⇒ `PAST_DUE` con gracia (7 días, parametrizable) manteniendo el derecho; después `EXPIRED` ⇒ `FREE` | corte inmediato |
| Cupón | Regala un plan por **un periodo** (`source=COUPON`, sin PayPal); solo si no hay suscripción pagada vigente; códigos aleatorios y canje con límite de intentos | cupones de porcentaje (se añaden si hace falta: la tabla ya admite `discount_pct` nulo) |
| `COMMUNITY` en A | Sembrado pero **`active=false`** hasta que B entregue la venta; el superadmin puede activarlo antes bajo su responsabilidad | ocultarlo del todo |
| Ventas a medida | El superadmin crea planes con cualquier `max_users` y asigna suscripciones `MANUAL` con fecha de fin (facturadas fuera) | — |
| Quién recibe los correos | Los usuarios con rol `admin` de la institución (`Permissions.usersWithRole("admin")`) mediante avisos del módulo `notification` (correo derivado, ADR-0037) | — |

## 3. Módulo `billing`

Paquete `cloud.aulasvirtuales.lms.billing` (Spring Modulith, `@ApplicationModule(displayName = "Cobros")`). Depende de `settings`, `tenancy`, `identity` (conteo de usuarios), `access` (`usersWithRole`), `notification`, `shared`. Dependen de él: `auth` (expone el derecho en `/me`), `identity` (tope) y los consumidores de IA (`forum` hoy). Nadie más.

> `identity` ↔ `billing` sería un ciclo (`billing` cuenta usuarios con `UserAccounts`). Se evita así: `billing` **no** importa `identity`; el conteo se hace con una consulta JDBC propia (`SELECT count(*) FROM app_user WHERE status IN ('ACTIVE','PENDING')`, bajo RLS de la institución), e `identity` sí importa `billing.Entitlements`. Igual con `access`: `usersWithRole` se consume desde `billing` y `access` no depende de `billing`. `ModularityTest` lo verifica.

API pública (raíz del paquete):

```java
public enum PlanKind { FREE, TIERED, COMMUNITY }
public enum SubscriptionStatus { PENDING, ACTIVE, PAST_DUE, CANCELLED, EXPIRED }
public record Entitlement(String planCode, PlanKind kind, Integer maxUsers /* null = ilimitado */, int usedUsers,
                          boolean aiEnabled, boolean sellingEnabled, SubscriptionStatus status /* null en FREE */,
                          Instant periodEnd /* null en FREE */, boolean cancelAtPeriodEnd) { }
public interface Entitlements {
    Entitlement current(UUID tenantId);           // caché Caffeine 30 s; invalidada por SubscriptionChanged
    Entitlement current();                        // TenantContext.require()
    void requireUserSlot();                       // 409 PLAN_LIMIT_REACHED si no cabe un usuario más (ver §8)
    void requireAi();                             // 403 AI_NOT_IN_PLAN si el plan no incluye IA
}
public record SubscriptionChanged(UUID tenantId) { }   // evento tras commit
```

Reglas de derecho: `FREE` ⇒ `maxUsers` del plan `FREE` (5, editable), `aiEnabled=false`, `sellingEnabled=false`. Plan vigente ⇒ `maxUsers` del plan, `aiEnabled=true`, `sellingEnabled = kind==COMMUNITY`. `PAST_DUE` dentro de la gracia conserva el derecho.

Interno (`billing.internal`): `BillingPlanStore`, `SubscriptionStore`, `PaymentStore`, `CouponStore`, `PayPalEventStore` (JdbcClient, estilo `gamification`), `PlanCatalogService`, `SubscriptionService` (checkout, retorno, cambio, cancelación, conciliación), `CouponService`, `EntitlementService`, `PayPalClient`, `PayPalConfigProvider`, `PayPalWebhookService`, `BillingNotifier`, `BillingReconciler` (`@Scheduled`), `web/` con los controladores de tenant, público, webhook y portal.

## 4. Datos (`V27__billing_plans.sql`)

Tablas globales sin RLS ni `GRANT` (privilegios por defecto, como V9+). `tenant_id` con `REFERENCES tenant(id)` **sin cascada**: una institución con historial de cobros no se borra, solo se suspende (hoy no existe borrado de instituciones).

```sql
CREATE TABLE billing_plan (
  id                     uuid PRIMARY KEY,
  code                   text NOT NULL UNIQUE CHECK (code ~ '^[A-Z][A-Z0-9_]{1,31}$'),
  name                   text NOT NULL CHECK (length(name) BETWEEN 1 AND 80),
  kind                   text NOT NULL CHECK (kind IN ('FREE','TIERED','COMMUNITY')),
  max_users              int CHECK (max_users IS NULL OR max_users >= 1),          -- NULL = ilimitado
  monthly_price_cents    int NOT NULL CHECK (monthly_price_cents >= 0),
  annual_allowed         boolean NOT NULL DEFAULT true,
  active                 boolean NOT NULL DEFAULT true,                            -- visible y contratable
  sort_order             int NOT NULL DEFAULT 100,
  description            text CHECK (description IS NULL OR length(description) <= 500),
  paypal_plan_monthly_id text, paypal_plan_annual_id text,                        -- creados perezosamente; NULL tras cambiar precio
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CHECK (kind <> 'FREE' OR monthly_price_cents = 0),
  CHECK (kind <> 'COMMUNITY' OR max_users IS NULL)
);
CREATE UNIQUE INDEX billing_plan_single_free_idx ON billing_plan((1)) WHERE kind = 'FREE';
-- Semilla (ids fijos para tests y para B): FREE(5,0) BASIC(20,2000) STANDARD(50,5000) PRO(100,10000)
-- COMMUNITY(NULL,2000, annual_allowed=false, active=false).

CREATE TABLE billing_coupon (
  id              uuid PRIMARY KEY,
  code            text NOT NULL UNIQUE CHECK (code ~ '^[A-Z0-9]{8,24}$'),
  plan_id         uuid NOT NULL REFERENCES billing_plan(id),
  period          text NOT NULL CHECK (period IN ('MONTHLY','ANNUAL')),
  discount_pct    int CHECK (discount_pct IS NULL OR discount_pct BETWEEN 1 AND 99),  -- reservado; NULL = regalo del 100 %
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
  tenant_id              uuid NOT NULL REFERENCES tenant(id),
  plan_id                uuid NOT NULL REFERENCES billing_plan(id),
  period                 text NOT NULL CHECK (period IN ('MONTHLY','ANNUAL')),
  source                 text NOT NULL CHECK (source IN ('PAYPAL','COUPON','MANUAL')),
  status                 text NOT NULL CHECK (status IN ('PENDING','ACTIVE','PAST_DUE','CANCELLED','EXPIRED')),
  paypal_subscription_id text UNIQUE,
  effective_from         timestamptz NOT NULL,            -- desde cuándo otorga derecho (subir = ahora; bajar = fin del periodo anterior)
  current_period_start   timestamptz,
  current_period_end     timestamptz,                     -- NULL mientras PENDING
  cancel_at_period_end   boolean NOT NULL DEFAULT false,
  coupon_id              uuid REFERENCES billing_coupon(id),
  replaces_id            uuid REFERENCES tenant_subscription(id),  -- suscripción que sustituye (cambio de plan)
  expiring_notified_at   timestamptz,                     -- aviso de «vence en 7 días» ya enviado (cupón/manual)
  note                   text CHECK (note IS NULL OR length(note) <= 500),   -- MANUAL: referencia de la venta
  created_by             uuid,                            -- app_user o platform_user según source
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CHECK (source <> 'PAYPAL' OR paypal_subscription_id IS NOT NULL),
  CHECK (source <> 'COUPON' OR coupon_id IS NOT NULL)
);
CREATE INDEX tenant_subscription_tenant_idx ON tenant_subscription(tenant_id, status);
-- Invariante de servicio (no de índice): por institución, como máximo una suscripción vigente (effective_from <= now)
-- y una programada (effective_from > now) entre las no terminales (PENDING, ACTIVE, PAST_DUE).

CREATE TABLE billing_coupon_redemption (
  id              uuid PRIMARY KEY,
  coupon_id       uuid NOT NULL REFERENCES billing_coupon(id),
  tenant_id       uuid NOT NULL REFERENCES tenant(id),
  subscription_id uuid NOT NULL REFERENCES tenant_subscription(id),
  redeemed_by     uuid NOT NULL,                       -- app_user
  redeemed_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (coupon_id, tenant_id)
);

CREATE TABLE billing_payment (
  id              uuid PRIMARY KEY,
  tenant_id       uuid NOT NULL REFERENCES tenant(id),
  subscription_id uuid REFERENCES tenant_subscription(id),
  kind            text NOT NULL CHECK (kind IN ('PLATFORM_PLAN')),   -- B añade 'MEMBERSHIP'
  amount_cents    int NOT NULL CHECK (amount_cents >= 0),
  currency        text NOT NULL DEFAULT 'USD' CHECK (currency = 'USD'),
  paypal_sale_id  text UNIQUE,
  status          text NOT NULL CHECK (status IN ('COMPLETED','REFUNDED')),
  paid_at         timestamptz NOT NULL,
  refunded_at     timestamptz,
  created_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX billing_payment_tenant_idx ON billing_payment(tenant_id, paid_at DESC);
CREATE INDEX billing_payment_paid_idx ON billing_payment(paid_at DESC);

CREATE TABLE paypal_event (
  id            text PRIMARY KEY,                       -- id del evento en PayPal: idempotencia
  event_type    text NOT NULL,
  resource_id   text,                                   -- id de suscripción o de venta
  received_at   timestamptz NOT NULL DEFAULT now(),
  processed_at  timestamptz,
  error         text
);
```

Capability nueva `billing:manage` (`Capabilities.BILLING_MANAGE`): INSERT en `capability` + backfill al rol `admin` de cada institución (patrón V18) + `Capabilities.ALL` + `DefaultRoles` (solo `admin`).

Pruebas de invariantes: las seis tablas quedan **fuera** de `RlsInvariantTest.EXPECTED` (son globales) y se añaden a la lista de excluidas de `BackupFlowTest` si el test las detecta por la columna `tenant_id`.

### 4.1 Ajustes de plataforma nuevos (`SettingKeys` + `SettingRegistry`)

| Clave | Tipo | Validación | Por defecto |
|---|---|---|---|
| `paypal.mode` | texto | `sandbox` \| `live` | `sandbox` |
| `paypal.client_id` | texto | `[A-Za-z0-9_-]{20,128}` | — |
| `paypal.client_secret` | **secreto** | `[A-Za-z0-9_-]{20,128}` | — |
| `paypal.webhook_id` | texto | `[A-Z0-9]{10,32}` | — (lo rellena «Registrar webhook» o se pega a mano) |
| `paypal.product_id` | texto | `[A-Za-z0-9_-]{1,64}` | — (lo crea el primer checkout; editable) |
| `billing.annual_discount_pct` | entero | 0–90 | `15` |
| `billing.grace_days` | entero | 0–30 | `7` |
| `billing.sales_contact_url` | URL `https`/`mailto` | — | — (sin valor, el botón «Contactar ventas» no se muestra) |
| `billing.payout_fee_pct` | entero | 0–50 | `10` (lo usa C; se registra aquí para que el portal ya lo muestre) |

Propiedades de entorno (no ajustes): `app.billing.paypal.api-base-url` (vacío = derivado del modo; los tests apuntan al fake), `app.billing.public-api-base-url` (`PUBLIC_API_BASE_URL`, p. ej. `https://api.aulasvirtuales.cloud`; de él sale la URL del webhook).

## 5. Precios, PayPal y catálogo

- **Precio anual** = `round(monthly_price_cents × 12 × (100 − d) / 100)` con `d = billing.annual_discount_pct`; se calcula al vuelo, nunca se guarda. Cambiar `d` o `monthly_price_cents` pone a NULL `paypal_plan_*_id` del plan (o de todos los planes si cambia `d`) y los que ya pagan conservan su precio (PayPal no toca suscripciones existentes).
- **`PayPalClient`** (`RestClient`): `token()` (OAuth client-credentials cacheado hasta 60 s antes de expirar; se invalida al cambiar credenciales), `createProduct`, `createPlan(name, price, interval MONTH|YEAR)` (`payment_preferences.auto_bill_outstanding=true`, `payment_failure_threshold=2`), `createSubscription(planId, customId, startTime?, returnUrl, cancelUrl)` → `{id, approveUrl}`, `getSubscription(id)`, `cancelSubscription(id, reason)`, `verifyWebhookSignature(headers, body)`, `createWebhook(url, eventTypes)`, `listWebhooks`. Tiempo de espera 15 s; errores 4xx/5xx se traducen a `DomainException(PAYPAL_ERROR, 502)` sin reenviar el cuerpo de PayPal al cliente y **sin registrar credenciales ni tokens**.
- `PayPalConfigProvider` lee `settings.snapshot()` (`fresh()` en el portal antes de probar) y expone `configured()`; sin credenciales el checkout responde `503 PAYPAL_NOT_CONFIGURED`.
- **Producto y planes perezosos**: al primer checkout que los necesite se crean en PayPal y se guardan (`paypal.product_id`; `billing_plan.paypal_plan_*_id`). Carrera entre réplicas: `pg_advisory_xact_lock(hashtext('billing:plan:' || plan.id))` alrededor de la creación. `paypal.product_id` lo escribe `app` mediante `PlatformSettings.update` (hoy solo escribe `platform-app`; el permiso de tabla ya existe para ambos procesos).

## 6. Ciclo de vida de la suscripción (`SubscriptionService`)

1. **Checkout** `POST /api/tenant/billing/checkout {planCode, period}` (`billing:manage`): valida plan activo, `period=ANNUAL` solo si `annual_allowed`, precio > 0 (si es `FREE` ⇒ ruta «bajar a gratis» de §6.4). Calcula `startTime`: si hay suscripción vigente con `current_period_end` futuro ⇒ ese instante; si no ⇒ ahora. Crea la suscripción en PayPal (`custom_id = tenantId`, `return_url = https://{primaryHostname}/admin/billing?paypal=return`, `cancel_url = …?paypal=cancel`), inserta fila `PENDING` con `replaces_id` = la vigente y `effective_from` provisional, devuelve `{approveUrl, subscriptionId}`. Límite: 10 checkouts por institución y hora; una `PENDING` previa del mismo plan y periodo se reutiliza si tiene menos de 1 h.
2. **Retorno** `POST /api/tenant/billing/return {subscriptionId}`: comprueba que la fila pertenece a la institución, hace `getSubscription` y **concilia** (§6.3). Responde el estado; el frontend muestra «Activando…» y sondea `GET /billing` hasta 30 s si aún está `PENDING` (PayPal a veces activa unos segundos después del retorno).
3. **Conciliar** (`reconcile(sub)`, misma lógica para retorno, webhook y repaso): lee PayPal; mapea `ACTIVE` ⇒ `ACTIVE` con `current_period_start = start_time`/último pago y `current_period_end = billing_info.next_billing_time` (si falta, `start + 1 mes/año`); `SUSPENDED` ⇒ `PAST_DUE`; `CANCELLED`/`EXPIRED` ⇒ si `current_period_end` futuro, `ACTIVE` + `cancel_at_period_end=true`, si no `EXPIRED`; `APPROVAL_PENDING` ⇒ sigue `PENDING`. Al pasar a `ACTIVE` por primera vez: fija `effective_from` (subida ⇒ ahora; bajada o cambio de periodo ⇒ `current_period_end` de la sustituida; «subida» = `max_users` mayor, o `NULL`, o pasar a `COMMUNITY`), cancela en PayPal la sustituida (`replaces_id`) y la marca `CANCELLED` si la nueva ya rige o `cancel_at_period_end=true` si rige después; publica `SubscriptionChanged`; avisa `billing.subscription-activated`.
4. **Bajar a `FREE`** `POST /api/tenant/billing/cancel`: cancela en PayPal la vigente y pone `cancel_at_period_end=true`; conserva el derecho hasta `current_period_end`; aviso `billing.subscription-cancelled`. Una `COUPON`/`MANUAL` se cancela igual sin PayPal. Una programada (`effective_from` futuro) se cancela al instante (`CANCELLED`).
5. **Vencimiento** (`BillingReconciler`, cada 6 h en `app`, bloqueo asesor global `billing:reconcile`): (a) `ACTIVE` con `cancel_at_period_end` y `current_period_end < now` ⇒ `EXPIRED`; (b) `PAST_DUE` con `current_period_end + grace_days < now` ⇒ `EXPIRED`; (c) `PENDING` de más de 24 h ⇒ `CANCELLED`; (d) `ACTIVE`/`PAST_DUE` con `source=PAYPAL` ⇒ `reconcile` (máx. 200 por tick, las más antiguas primero por `updated_at`); (e) `COUPON`/`MANUAL` que vencen en 7 días ⇒ aviso `billing.subscription-expiring` una sola vez (`expiring_notified_at`); (f) `COUPON`/`MANUAL` con `current_period_end < now` ⇒ `EXPIRED`. Cada paso a `EXPIRED` publica `SubscriptionChanged` y avisa `billing.subscription-expired`.
6. **Suscripción manual** (portal) `POST /api/platform/billing/tenants/{id}/subscription {planCode, period, periodEnd, note}`: crea `MANUAL` `ACTIVE` con `effective_from=now`; si había una vigente pagada, se cancela en PayPal y se marca `CANCELLED` (el superadmin lo confirma en la UI). `DELETE …/subscription` la vence al instante.

## 7. Webhook (`POST /api/webhooks/paypal`, solo `app`)

- `permitAll` en `SecurityConfig` (y en la lista de rutas sin CSRF, como Bunny); fuera de la resolución de tenant. Cuerpo leído con tope de **64 KB**; más ⇒ 401 vacío.
- Verificación con `POST /v1/notifications/verify-webhook-signature` usando `paypal.webhook_id` y las cabeceras `PAYPAL-TRANSMISSION-ID/TIME/SIG`, `PAYPAL-CERT-URL`, `PAYPAL-AUTH-ALGO` más el cuerpo **tal cual llegó** (bytes, no reserializado). `verification_status != SUCCESS`, cabeceras ausentes, webhook sin configurar o PayPal caído ⇒ **401** (PayPal reintenta hasta 3 días). Nunca se registra el cuerpo ni las cabeceras.
- Idempotencia: `INSERT … ON CONFLICT (id) DO NOTHING` en `paypal_event` en una transacción corta; si ya existía con `processed_at` ⇒ 200 sin reprocesar. El procesamiento va en una segunda transacción; si lanza, se guarda `error`, `processed_at` queda NULL y se responde **500** para que PayPal reintente (el reintento encuentra la fila sin procesar y la procesa).
- Eventos y acción (siempre por `resource.id` o `resource.billing_agreement_id`, **nunca** solo por `custom_id`; evento de una suscripción desconocida ⇒ 200 y se marca procesado con `error='unknown subscription'`):
  - `BILLING.SUBSCRIPTION.ACTIVATED`, `UPDATED`, `RE-ACTIVATED` ⇒ `reconcile`.
  - `PAYMENT.SALE.COMPLETED` ⇒ `billing_payment` (`paypal_sale_id` único, `amount_cents` de `resource.amount.total`, `paid_at = create_time`), `reconcile` (extiende el periodo), aviso `billing.payment-received`. Un `PAST_DUE` vuelve a `ACTIVE`.
  - `PAYMENT.SALE.REFUNDED`, `REVERSED` ⇒ el pago pasa a `REFUNDED`; sin tocar el derecho (decisión humana en el portal).
  - `BILLING.SUBSCRIPTION.PAYMENT.FAILED`, `SUSPENDED` ⇒ `PAST_DUE`, aviso `billing.payment-failed`.
  - `BILLING.SUBSCRIPTION.CANCELLED`, `EXPIRED` ⇒ `reconcile` (⇒ `cancel_at_period_end` o `EXPIRED`).
  - Cualquier otro tipo ⇒ se guarda y se marca procesado sin acción.
- **Registrar webhook** desde el portal: `POST /api/platform/settings/paypal/webhook` crea en PayPal el webhook con `url = {public-api-base-url}/api/webhooks/paypal` y los diez tipos de evento anteriores, guarda `paypal.webhook_id` y audita. Si ya existe uno con esa URL (`listWebhooks`), reutiliza su id.

## 8. Tope de usuarios y puerta de IA

- `UserAccountService.create` llama a `entitlements.requireUserSlot()` **dentro de la transacción y tras `pg_advisory_xact_lock(hashtext('billing:users:' || tenant_id))`** para que dos altas simultáneas no superen el tope. Cuenta `app_user` con `status IN ('ACTIVE','PENDING')` **sin caché** (el derecho sí se cachea; el conteo de `requireUserSlot` es siempre fresco). `update(status=ACTIVE)` sobre un `SUSPENDED` también lo exige. El registro de la institución (primer admin) no pasa por el tope. Error: `409 PLAN_LIMIT_REACHED` con `details {maxUsers, used, planCode}`; el frontend añade el enlace a `/admin/billing`.
- IA: `SemanticSearchService` (y todo consumidor futuro de `AiGateway` en contexto de institución) llama a `entitlements.requireAi()` antes de embeber; la búsqueda semántica responde su estado `NOT_IN_PLAN` (200, como `NOT_READY`) para que la UI muestre el aviso. El gateway no cambia: la puerta vive en el consumidor porque el gateway también sirve tareas sin petición (indexado). `SemanticIndexJobs` **omite** las instituciones sin `aiEnabled` (no gasta embeddings en quien no paga).
- `GET /api/auth/me` (`MeResponse`) gana `entitlement` (el record `Entitlement` de §3 serializado) para usuarios de institución y `null` para plataforma; `usedUsers` se calcula junto al derecho (caché de 30 s).

## 9. Cupones

- Portal: `POST /api/platform/billing/coupons {code?, planCode, period, maxRedemptions, expiresAt?, note?}`; sin `code` se genera uno de 12 caracteres `[A-Z0-9]` con `SecureRandom` (sin `0/O/1/I`). `PATCH` permite `active=false`, `expiresAt`, `maxRedemptions` (≥ `redeemed_count`), `note`. `GET` lista con canjes.
- Tenant: `POST /api/tenant/billing/coupon {code}` (`billing:manage`): rechaza con `422 COUPON_INVALID` si no existe, inactivo, caducado, agotado o ya canjeado por esta institución (mismo mensaje para todos: no revela qué códigos existen); `409 COUPON_NOT_APPLICABLE` si hay una suscripción **pagada** vigente o programada (`PAYPAL`/`MANUAL` en `ACTIVE`/`PAST_DUE`/`PENDING`). Canje: `UPDATE billing_coupon SET redeemed_count = redeemed_count + 1 WHERE id=? AND redeemed_count < max_redemptions` (0 filas ⇒ agotado), inserta la redención y una `tenant_subscription` `COUPON` `ACTIVE` con `effective_from=now`, `current_period_end = now + 1 mes/año`; publica `SubscriptionChanged`; aviso `billing.subscription-activated`. Límite de intentos: **5 por institución cada 10 minutos** (misma mecánica que la clave de autoservicio).
- Pagar durante un cupón: el checkout fija `start_time = current_period_end` del cupón y `effective_from` igual (no se pierde el regalo), salvo subida de plan (inmediata).

## 10. Avisos y correos

Tipos nuevos en `notification` (aviso persistido + correo derivado con `EmailLayout`): `billing.subscription-activated` (plan, periodo, próximo cobro), `billing.payment-received` (importe, fecha, plan), `billing.payment-failed` (gracia hasta, enlace a PayPal), `billing.subscription-expiring` (solo cupón/manual, 7 días antes), `billing.subscription-expired` (ya en `FREE`, tope y IA), `billing.subscription-cancelled` (fecha en que termina). Destinatarios: `usersWithRole("admin")`. Enlace de acción: `/admin/billing`. Claves `notification.billing.*` y `mail.*` en `messages*.properties`.

## 11. API

| Ámbito | Método y ruta | Notas |
|---|---|---|
| Público | `GET /api/public/plans` | `{plans:[{code,name,kind,maxUsers,monthlyPriceCents,annualPriceCents,annualAllowed,description}], annualDiscountPct, salesContactUrl}`; solo `active`; caché HTTP 5 min; válido en cualquier host |
| Tenant `billing:manage` | `GET /api/tenant/billing` | `{entitlement, current, scheduled, plans (como público), payments (últimos 50), paypalConfigured}` |
| | `POST /api/tenant/billing/checkout` | §6.1 |
| | `POST /api/tenant/billing/return` | §6.2 |
| | `POST /api/tenant/billing/cancel` | §6.4 |
| | `POST /api/tenant/billing/coupon` | §9 |
| Webhook | `POST /api/webhooks/paypal` | §7 |
| Portal `PLATFORM_ADMIN` | `GET/PUT /api/platform/settings/paypal` · `POST …/test` · `POST …/webhook` | `PUT` parcial (secreto en blanco = sin cambio); `test` obtiene un token con los valores propuestos o los efectivos y devuelve `{ok, message, elapsedMs}` |
| | `GET /api/platform/billing/settings` · `PUT` | `annual_discount_pct`, `grace_days`, `sales_contact_url`, `payout_fee_pct` |
| | `GET/POST /api/platform/billing/plans` · `PATCH /{id}` | crear (código, nombre, tipo, tope, precio, anual permitido, descripción); editar todo salvo `code` y `kind`; `active=false` oculta sin borrar; no se puede desactivar el `FREE` |
| | `GET /api/platform/billing/subscriptions?status&query&page` | por institución: plan, periodo, origen, estado, periodo actual, próximo cobro, `usedUsers/maxUsers` |
| | `GET /api/platform/billing/tenants/{id}` · `POST/DELETE …/subscription` | detalle con historial y suscripción manual (§6.6) |
| | `GET /api/platform/billing/payments?from&to&tenantId&page` | historial de pagos; `POST /{id}/refunded` marca reembolsado a mano |
| | `GET/POST /api/platform/billing/coupons` · `PATCH /{id}` | §9 |

Toda mutación del portal escribe `platform_audit` (`billing.plan.create|update`, `billing.settings.update`, `billing.subscription.manual|revoke`, `billing.payment.refunded`, `billing.coupon.create|update`, `paypal.settings.update`, `paypal.test`, `paypal.webhook.register`) con claves y resultado, nunca secretos.

## 12. Frontend

- **Tenant `/admin/billing`** (`billing:manage`; entrada «Plan y pagos» en Administración › Institución): tarjeta del plan actual (nombre, periodo, estado con `Badge`, «renueva el»/«termina el», barra `QuotaBar` «Usuarios 4 de 5» o «ilimitados»); tarjeta «Programado» si hay cambio pendiente; cuadrícula de planes con conmutador Mensual/Anual (anual con «−15 %» y precio mensual equivalente), botón «Elegir» (abre confirmación: qué cambia y cuándo) y tarjeta «¿Más de 100 usuarios? Contactar ventas» si hay URL; «Canjear cupón» (campo + botón); historial de pagos (`Table`); «Cancelar plan» en `AlertDialog`. Estados: `?paypal=return` ⇒ llama a `return` y muestra «Activando tu plan…» con sondeo; `?paypal=cancel` ⇒ aviso neutro. Sin PayPal configurado ⇒ los botones de pago se deshabilitan con tooltip «cobros en configuración».
- **Tope**: `/admin/users` muestra barra de uso y banner al ≥ 80 %; el formulario de alta muestra el error `PLAN_LIMIT_REACHED` con enlace a los planes.
- **IA**: la búsqueda semántica muestra, en estado `NOT_IN_PLAN`, «Esta plataforma incluye IA. Se activa con un plan de pago» con enlace a `/admin/billing` si `billing:manage`, o texto plano si no. Componente reutilizable `AiPlanNotice` en `components/app/` para las superficies futuras.
- **Landing del apex**: la sección «Precios» pasa a leer `GET /api/public/plans` (servidor, caché 5 min, misma tolerancia a fallos que el directorio: sin datos ⇒ texto actual «estamos cerrando los planes»). Tarjetas Gratis/Básico/Estándar/Pro con usuarios y precio mensual/anual, «Comunidad» solo si está activo, y «Contactar ventas». FAQ `a5`/`a6` actualizadas.
- **Portal** (grupo «Cobros» en la barra, icono `CreditCard`): `/console/billing/plans` (tabla editable + ajustes de descuento, gracia, contacto y comisión de retiro), `/console/billing/subscriptions` (lista con filtros y detalle por institución con suscripción manual), `/console/billing/payments` (historial con rango de fechas), `/console/billing/coupons` (crear, listar, desactivar, copiar código), `/console/settings/paypal` (modo, client id, secreto enmascarado con «Reemplazar», webhook id, «Probar conexión», «Registrar webhook», URL del webhook con `CopyField`).
- i18n es/en; presupuesto de bundle ≤ 300 KB por ruta (las pantallas nuevas usan `dynamic()` para formularios); WCAG 2.2 AA.

## 13. Seguridad

- Secretos solo en `platform_setting` cifrados; el portal devuelve `{set, last4}`. Logs sin tokens, cuerpos ni cabeceras de PayPal.
- Webhook: firma verificada **antes** de parsear; tope de cuerpo; respuesta 401 vacía; idempotencia por id; nunca se confía en `custom_id` para resolver la institución.
- Checkout y retorno exigen que la suscripción pertenezca a la institución del contexto (`tenant_id` en la consulta, no solo el id).
- Cupones: códigos aleatorios de 12, límite de intentos, un mensaje único para todo fallo de validación.
- `requireUserSlot` con bloqueo asesor por institución (carrera de altas).
- Rate limit existente por IP en el webhook (60/min) y en `checkout` (10/h por institución).

## 14. Pruebas

- `support/FakePayPal` (servidor HTTP local como `FakeBunny`): `/v1/oauth2/token`, `/v1/catalogs/products`, `/v1/billing/plans`, `/v1/billing/subscriptions` (+ `/{id}`, `/{id}/cancel`), `/v1/notifications/verify-webhook-signature` (SUCCESS salvo cabecera `PAYPAL-TRANSMISSION-SIG: invalid`), `/v1/notifications/webhooks`. Guarda estado en memoria; `activate(id)`, `fail(id)`, `cancel(id)` para simular PayPal; `webhookBody(type, resource)` construye cuerpos. Cableado en `AbstractIntegrationTest.containerProps` (`app.billing.paypal.api-base-url`), credenciales de prueba en `application-test.yml`.
- Integración (`billing/internal/*Test`): semilla y `GET /public/plans`; precio anual con descuento; checkout → `PENDING` → webhook `ACTIVATED` → `ACTIVE` con periodo y aviso; `SALE.COMPLETED` crea pago, extiende y vuelve de `PAST_DUE`; evento duplicado ⇒ 200 sin segundo pago; firma inválida ⇒ 401 sin fila; `PAYMENT.FAILED` ⇒ `PAST_DUE` conserva derecho; repaso ⇒ `EXPIRED` tras la gracia y `FREE`; sexto usuario con `FREE` ⇒ 409 y reactivar un suspendido también; `COMMUNITY` sin tope; subir aplica al instante y cancela la anterior; bajar aplica al fin del periodo; cancelar conserva hasta el fin; cupón canjea, no se canjea dos veces, agotado, caducado, `NOT_APPLICABLE` con pagada vigente, aviso a 7 días y vencimiento; suscripción manual del portal; `requireAi` ⇒ `NOT_IN_PLAN` en búsqueda semántica e indexado omitido; `ModularityTest`, `RlsInvariantTest`, `BackupFlowTest`; migración V27 sobre datos existentes (instituciones previas quedan en `FREE` sin fila).
- Frontend: Vitest + axe para `/admin/billing`, la barra de usuarios, `AiPlanNotice`, la sección de precios de la landing y las cinco pantallas del portal (estados vacío, cargando, error, con datos).
- Humo `infra/smoke-billing.sh`: `GET /api/public/plans` 200 con 4 planes; `POST /api/webhooks/paypal` sin firma ⇒ 401; `GET /api/tenant/billing` sin sesión ⇒ 401; portal `/console/billing/plans` ⇒ 302 de Access.

## 15. Despliegue (resumen; detalle en `docs/deploy.md` §20 cuando llegue el plan)

1. Respaldo de la BD; probar V27 sobre una copia (`billing_plan` con 5 filas, capability `billing:manage` en todos los `admin`).
2. `.env` de `app` y `platform-app`: `PUBLIC_API_BASE_URL=https://api.aulasvirtuales.cloud`. Reconstruir `app` ×2 y `platform-app`; Workers público y admin.
3. Portal: pegar credenciales **sandbox** primero, «Probar», «Registrar webhook», hacer un checkout de prueba en una institución de pruebas con una cuenta *buyer* del sandbox, comprobar `ACTIVE` y el pago; luego cambiar a `live` y repetir el registro del webhook (los ids difieren por entorno).
4. Vigilar `paypal_event.error` la primera semana.

## 16. Fuera de alcance de A

Venta de membresías y alta pública de miembros (B); libro mayor, retiros y comisión (C); reembolsos automáticos; prorrateo; impuestos y facturas; monedas distintas de USD; cupones de porcentaje (columna reservada); métricas de ingresos en el portal más allá del historial de pagos (B/C añaden el tablero).

## 17. Enmiendas al escribir el plan (2026-10-14)

- **E1 · FK con cascada.** `tenant_id` de las tablas de cobros lleva `ON DELETE CASCADE` como el resto del esquema: las pruebas de integración borran sus instituciones al terminar (`DELETE FROM tenant`) y un `RESTRICT` las rompería. La protección «una institución con cobros no se borra» es de producto (no existe endpoint de borrado), no de esquema. Sustituye lo dicho en §4.
- **E2 · `UserSlotGuard` como SPI de `identity`.** `notification` depende de `identity`, así que `identity → billing → notification` sería un ciclo. `identity` publica la interfaz `UserSlotGuard { void requireSlot(); }` en su raíz y la inyecta como `ObjectProvider<UserSlotGuard>` (sin implementación ⇒ sin tope); `billing` la implementa. `Entitlements.requireUserSlot()` de §3 pasa a ser ese método. `auth → billing` y `forum → billing` no generan ciclos (`billing` depende de `settings`, `tenancy`, `access`, `notification`, `identity` (solo la SPI), `shared`).
- **E3 · Cliente HTTP.** `PayPalClient` usa `java.net.http.HttpClient` (como `ProviderHttp` de correo y `DeepInfraClient`), no `RestClient`; mismo tope de tiempo (15 s) y mismo trato de errores.
- **E4 · Salir de SUSPENDED necesita plaza.** Cualquier transición que saque a un usuario de `SUSPENDED` (a `ACTIVE` o a `PENDING`) requiere una plaza libre del plan; `PENDING → ACTIVE` no la requiere (el usuario `PENDING` ya la ocupa).
- **E5 · Indicador `app.billing.enforce-plan`.** Por defecto `true`. Con `false` el plan, el estado y el periodo siguen siendo los reales pero no limitan (sin tope de usuarios; IA y venta habilitadas). El perfil de pruebas lo fija en `false`; en producción no debe tocarse.
- **E6 · Checkout.** Responde 409 `BILLING_STATE` mientras exista un cambio programado aprobado. Además del límite por IP, cada institución puede crear como máximo 10 suscripciones de PayPal por hora (429). En la primera activación se retiran todas las demás suscripciones abiertas de la institución: primero se cancela en PayPal y solo tras confirmarlo pasa a `CANCELLED` en local.
- **E7 · Verificación del webhook.** El cuerpo se analiza de forma estricta y el texto ORIGINAL se incrusta como `webhook_event`, de modo que el CRC de PayPal se calcula sobre los bytes recibidos y no sobre una reserialización.
- **E8 · Repaso.** Corre sin transacción externa bajo un candado consultivo de sesión (el *datasource* debe ser conexión directa o en modo sesión). Antes de vencer una suscripción de PayPal sin marca de baja lee PayPal; las marcadas (`cancel_at_period_end`) se mantienen abiertas hasta que PayPal confirma la cancelación.
- **E9 · Reglas del derecho (`inForce`).** Depende de la fuente: `COUPON` y `MANUAL` conceden hasta `current_period_end`; `PAYPAL` en `ACTIVE` sin marca `cancel_at_period_end`, hasta el fin del periodo más `graceDays` (con la marca, solo hasta el fin del periodo); `PAST_DUE`, hasta el fin del periodo más `graceDays`; `CANCELLED`, `EXPIRED` y `PENDING` nunca.
- **E10 · Cambio de entorno de PayPal.** `PUT /api/platform/settings/paypal` que cambia `mode` o `clientId` (valor efectivo distinto del guardado) borra `paypal.product_id` y `paypal.webhook_id`, pone a NULL los ids de plan de PayPal (mensual y anual) de todos los planes y registra `paypal.environment.reset` (solo claves). El token OAuth cacheado ya está ligado a credenciales, modo y URL base. El webhook debe volver a registrarse; las suscripciones creadas en el entorno anterior no se migran.
- **E11 · `pending` en el resumen.** `GET /api/tenant/billing` (y las respuestas de return/cancel/coupon) añade `pending`: la suscripción PENDING de PayPal abierta más reciente, sin importar su `effective_from` (una institución FREE la crea con inicio «ahora» y no está en `current` ni en `scheduled`). `scheduled` es solo una ACTIVE con inicio futuro. El retorno de PayPal confirma el id de `pending` (POST `/return` y sondeo); sin nada pendiente no anuncia activación. `cancel` cierra toda PENDING abierta.
- **E12 · APPROVAL_PENDING se cierra en local.** PayPal solo admite cancelar suscripciones ACTIVE o SUSPENDED. Una PENDING cuya suscripción sigue `APPROVAL_PENDING` (o que PayPal ya no conoce) no puede cobrar: al abandonarla (24 h), al retirarla en la activación de otra o con `cancel` se marca `CANCELLED` en local sin pedir la baja. Si la persona la aprueba después, la conciliación por retorno o webhook la ve «varada» y la cancela en PayPal. Sustituye lo dicho en E6 y E8 para las PENDING.
- **E13 · `/api/auth/me` sin cobros.** Si el cálculo del derecho falla, `/me` responde 200 con `entitlement: null` y registra un WARN con solo la clase de la excepción; el frontend ya trata el nulo.
- **E14 · Avisos con sucesora.** Si al vencer una suscripción ya rige otra (bajada, continuación tras cupón o plan asignado) no se avisa «pasó al plan gratuito»: se avisa `subscription-activated` de la sucesora si empezó justo al terminar la anterior. La aprobación de un cambio que aún no rige no avisa «activado» y «vence pronto» se omite si hay un cambio aprobado programado (la fila se marca igualmente).
