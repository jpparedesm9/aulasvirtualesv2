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
