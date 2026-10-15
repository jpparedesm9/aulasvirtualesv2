-- Cobros, subproyecto C: retiros (spec docs/superpowers/specs/2026-10-14-cobros-c-retiros-diseno.md §4; plan R5–R11).
-- Tablas GLOBALES (sin RLS, sin GRANT: default privileges), como V27/V30: el portal las lista entre instituciones y son registros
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
  CHECK (status <> 'REJECTED' OR reject_reason IS NOT NULL),
  -- Aprobar y rechazar escriben decided_by/decided_at; pagar (solo desde APPROVED) conserva los de la aprobación y escribe paid_by.
  CHECK (status NOT IN ('APPROVED','PAID','REJECTED') OR (decided_by IS NOT NULL AND decided_at IS NOT NULL)),
  CHECK (status <> 'PAID' OR paid_by IS NOT NULL)
);
CREATE UNIQUE INDEX withdrawal_one_open ON withdrawal (tenant_id) WHERE status IN ('REQUESTED','APPROVED');
-- Mitigación del doble pago (spec §8): una referencia de pago externo identifica un solo retiro.
CREATE UNIQUE INDEX withdrawal_paid_reference ON withdrawal (paid_reference) WHERE paid_reference IS NOT NULL;
CREATE INDEX withdrawal_tenant_idx ON withdrawal (tenant_id, requested_at DESC);
CREATE INDEX withdrawal_status_idx ON withdrawal (status, requested_at);

-- Historial de solo añadir (R10): quién hizo qué. actor_id es app_user (TENANT_USER) o platform_user (PLATFORM_USER).
-- DESTINATION_READ (spec §10 E5): cada lectura en claro del destino por el portal deja una fila.
CREATE TABLE withdrawal_event (
  id            uuid PRIMARY KEY,
  withdrawal_id uuid NOT NULL REFERENCES withdrawal(id) ON DELETE CASCADE,
  tenant_id     uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  action        text NOT NULL CHECK (action IN ('REQUESTED','APPROVED','REJECTED','PAID','CANCELLED','DESTINATION_READ')),
  actor_kind    text NOT NULL CHECK (actor_kind IN ('TENANT_USER','PLATFORM_USER')),
  actor_id      uuid NOT NULL,
  at            timestamptz NOT NULL DEFAULT now(),
  detail        text CHECK (detail IS NULL OR length(detail) <= 500)
);
CREATE INDEX withdrawal_event_withdrawal_idx ON withdrawal_event (withdrawal_id, at);

-- Asientos de C en el libro mayor de B (R6, R8): FK con cascada y un asiento por (retiro, tipo).
-- Este FK debe seguir siendo ON DELETE CASCADE o NO ACTION, nunca SET NULL: ledger_entry_no_update rechaza cualquier UPDATE.
-- (ledger_entry.tenant_id ya lleva ON DELETE CASCADE en V30.)
ALTER TABLE ledger_entry ADD CONSTRAINT ledger_entry_withdrawal_fk FOREIGN KEY (withdrawal_id) REFERENCES withdrawal(id) ON DELETE CASCADE;
CREATE UNIQUE INDEX ledger_entry_withdrawal_kind ON ledger_entry (withdrawal_id, kind) WHERE withdrawal_id IS NOT NULL;

-- Ajuste de A renombrado (R2): mismo rango y significado.
UPDATE platform_setting SET key = 'billing.withdrawal_commission_pct' WHERE key = 'billing.payout_fee_pct';
UPDATE platform_setting_version SET version = version + 1 WHERE id = 1;

-- ---------------------------------------------------------------- capability withdrawal:manage (solo el rol admin)
-- Solo el rol con code 'admin' (el «administrador principal» de la spec), no los roles MANAGER personalizados. Distinto de lo
-- que hicieron V27 (billing:manage) y V30 (membership:manage): su relleno de las instituciones existentes recorre todos los roles
-- con archetype = 'MANAGER' (pese a su título «solo el rol admin»). En las instituciones nuevas las tres capacidades llegan solo al
-- rol admin por defecto (DefaultRoles, Capabilities.ALL).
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
