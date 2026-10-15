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
  swept_at               timestamptz,                         -- último paso del barrido (rotación justa; no es estado de cobro)
  created_account        boolean NOT NULL DEFAULT false,      -- el alta pública creó la cuenta PENDING: solo entonces su cierre puede borrarla
  client_ip_hash         text,                                -- alta pública: SHA-256 de tenant_id ':' IP (tope por IP y hora); nunca la IP en claro
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX member_sub_one_open ON member_subscription (tenant_id, user_id) WHERE status IN ('PENDING','ACTIVE','PAST_DUE');
CREATE INDEX member_sub_open_idx ON member_subscription (swept_at NULLS FIRST, id) WHERE status IN ('PENDING','ACTIVE','PAST_DUE');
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
