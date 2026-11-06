-- compat: additive
-- Modelo de precios v2 (ADR-0101) y exención por institución (ADR-0103). Spec docs/superpowers/specs/2026-11-06-modelo-de-precios-v2-diseno.md.
-- Sin GRANT: default privileges (como V9+). Las tablas de dinero son globales sin RLS (como billing_coupon); event_meeting_join lleva RLS forzada.

-- 1) Cupos mensuales, comisión y dominio propio por plan. NULL en un cupo = sin límite (planes a medida y heredados).
ALTER TABLE billing_plan
  ADD COLUMN ai_calls_month              int CHECK (ai_calls_month IS NULL OR ai_calls_month >= 0),
  ADD COLUMN meeting_minutes_month       int CHECK (meeting_minutes_month IS NULL OR meeting_minutes_month >= 0),
  ADD COLUMN recording_minutes_month     int CHECK (recording_minutes_month IS NULL OR recording_minutes_month >= 0),
  ADD COLUMN transcription_minutes_month int CHECK (transcription_minutes_month IS NULL OR transcription_minutes_month >= 0),
  ADD COLUMN video_gb                    int CHECK (video_gb IS NULL OR video_gb >= 0),
  ADD COLUMN commission_pct              int CHECK (commission_pct IS NULL OR commission_pct BETWEEN 0 AND 50),
  ADD COLUMN custom_domain               boolean NOT NULL DEFAULT false;

-- 2) Siembra de la escalera v2 (spec §3). Los precios que cambian anulan los ids de PayPal: el próximo pago crea el plan nuevo en PayPal;
--    las suscripciones ya aprobadas conservan su precio en PayPal (spec §7).
UPDATE billing_plan SET max_users = 30, ai_calls_month = 100, meeting_minutes_month = 300, recording_minutes_month = 0, transcription_minutes_month = 0,
       video_gb = 2, commission_pct = NULL, description = 'Hasta 30 usuarios activos al mes. Incluye IA, reuniones y vídeo con cupos para empezar.', updated_at = now()
 WHERE code = 'FREE';
UPDATE billing_plan SET name = 'Básico', max_users = 100, monthly_price_cents = 2500, ai_calls_month = 1000, meeting_minutes_month = 2000, recording_minutes_month = 200,
       transcription_minutes_month = 180, video_gb = 25, commission_pct = 8, description = 'Hasta 100 usuarios activos al mes. Todo incluido con cupos mensuales.',
       paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL, updated_at = now()
 WHERE code = 'BASIC';
UPDATE billing_plan SET name = 'Pro', max_users = 300, monthly_price_cents = 5900, ai_calls_month = 2500, meeting_minutes_month = 5000, recording_minutes_month = 600,
       transcription_minutes_month = 600, video_gb = 100, commission_pct = 5, custom_domain = true,
       description = 'Hasta 300 usuarios activos al mes. Cupos amplios y dominio propio.', paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL, updated_at = now()
 WHERE code = 'PRO';
INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, annual_allowed, active, sort_order, description,
                          ai_calls_month, meeting_minutes_month, recording_minutes_month, transcription_minutes_month, video_gb, commission_pct, custom_domain)
VALUES ('00000000-0000-0000-0000-00000000b006', 'CAMPUS', 'Campus', 'TIERED', 1000, 16900, true, true, 45,
        'Hasta 1 000 usuarios activos al mes. Para colegios e institutos; soporte con gestor.', 8000, 12000, 1500, 1800, 300, 3, true)
ON CONFLICT (code) DO NOTHING;
-- Planes anteriores: ocultos para nuevos, vigentes para quien los tiene (spec §7). STANDARD hereda los cupos de Pro; COMMUNITY los de Básico (sin tope
-- de usuarios). Conservan la comisión global (commission_pct NULL): quien los contrató sigue con las condiciones que aceptó.
UPDATE billing_plan SET active = false, ai_calls_month = 2500, meeting_minutes_month = 5000, recording_minutes_month = 600, transcription_minutes_month = 600,
       video_gb = 100, updated_at = now() WHERE code = 'STANDARD';
UPDATE billing_plan SET active = false, ai_calls_month = 1000, meeting_minutes_month = 2000, recording_minutes_month = 200, transcription_minutes_month = 180,
       video_gb = 25, updated_at = now() WHERE code = 'COMMUNITY';

-- 3) Exención por institución (ADR-0103): todas las funciones sin suscripción (despliegues que no cobran). La decide el superadmin.
CREATE TABLE billing_exemption (
  tenant_id  uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  note       text CHECK (note IS NULL OR length(note) <= 500),
  created_by uuid NOT NULL REFERENCES platform_user(id),
  created_at timestamptz NOT NULL DEFAULT now()
);

-- 4) Uso por institución y mes calendario (UTC). *_from_credits = parte del uso cubierta por paquetes.
CREATE TABLE tenant_usage_month (
  tenant_id                    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  month                        date NOT NULL,
  ai_calls                     int NOT NULL DEFAULT 0 CHECK (ai_calls >= 0),
  ai_from_credits              int NOT NULL DEFAULT 0 CHECK (ai_from_credits >= 0),
  meeting_minutes              int NOT NULL DEFAULT 0 CHECK (meeting_minutes >= 0),
  meeting_from_credits         int NOT NULL DEFAULT 0 CHECK (meeting_from_credits >= 0),
  recording_minutes            int NOT NULL DEFAULT 0 CHECK (recording_minutes >= 0),
  recording_from_credits       int NOT NULL DEFAULT 0 CHECK (recording_from_credits >= 0),
  transcription_seconds        bigint NOT NULL DEFAULT 0 CHECK (transcription_seconds >= 0),
  updated_at                   timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, month)
);

-- 5) Créditos (paquetes) que no caducan. kind: AI (consultas), MEETING (minutos de reunión), RECORDING (minutos de grabación).
CREATE TABLE tenant_credit (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  kind       text NOT NULL CHECK (kind IN ('AI','MEETING','RECORDING')),
  units      int NOT NULL CHECK (units > 0),
  source     text NOT NULL CHECK (source IN ('PAYPAL_ORDER','MANUAL')),
  reference  text CHECK (reference IS NULL OR length(reference) <= 100),
  note       text CHECK (note IS NULL OR length(note) <= 500),
  created_by uuid,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX tenant_credit_tenant_idx ON tenant_credit (tenant_id, kind);

-- 6) Catálogo de paquetes (editable por el superadmin) y pedidos de PayPal Orders.
CREATE TABLE billing_addon_pack (
  code         text PRIMARY KEY CHECK (code ~ '^[A-Z][A-Z0-9_]{1,31}$'),
  name         text NOT NULL CHECK (length(name) BETWEEN 1 AND 80),
  kind         text NOT NULL CHECK (kind IN ('AI','MEETING','RECORDING')),
  units        int NOT NULL CHECK (units > 0),
  bonus_kind   text CHECK (bonus_kind IS NULL OR bonus_kind IN ('AI','MEETING','RECORDING')),
  bonus_units  int CHECK (bonus_units IS NULL OR bonus_units > 0),
  price_cents  int NOT NULL CHECK (price_cents > 0),
  active       boolean NOT NULL DEFAULT true,
  sort_order   int NOT NULL DEFAULT 100,
  updated_at   timestamptz NOT NULL DEFAULT now()
);
INSERT INTO billing_addon_pack (code, name, kind, units, bonus_kind, bonus_units, price_cents, sort_order) VALUES
  ('AI_1000',   'Paquete de IA',        'AI',      1000, NULL,        NULL, 700, 10),
  ('MEET_1000', 'Paquete de reuniones', 'MEETING', 1000, 'RECORDING', 100,  600, 20)
ON CONFLICT (code) DO NOTHING;

CREATE TABLE tenant_pack_order (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  pack_code        text NOT NULL REFERENCES billing_addon_pack(code),
  paypal_order_id  text UNIQUE,
  status           text NOT NULL CHECK (status IN ('CREATED','COMPLETED','CANCELLED')),
  amount_cents     int NOT NULL CHECK (amount_cents > 0),
  created_by       uuid NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  completed_at     timestamptz
);
CREATE INDEX tenant_pack_order_tenant_idx ON tenant_pack_order (tenant_id, created_at DESC);

-- 7) Un pago puede ser de un paquete.
ALTER TABLE billing_payment DROP CONSTRAINT IF EXISTS billing_payment_kind_check;
ALTER TABLE billing_payment ADD CONSTRAINT billing_payment_kind_check CHECK (kind IN ('PLATFORM_PLAN','MEMBERSHIP','ADDON_PACK'));

-- 8) Entradas a reuniones (una fila por reunión y persona) para medir minutos × participantes al terminar; y grabación ya contada.
CREATE TABLE event_meeting_join (
  tenant_id       uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  meeting_id      uuid NOT NULL,
  user_id         uuid NOT NULL,
  first_joined_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (meeting_id, user_id)
);
ALTER TABLE event_meeting_join ENABLE ROW LEVEL SECURITY;
ALTER TABLE event_meeting_join FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event_meeting_join
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE event_recording ADD COLUMN billed_seconds int CHECK (billed_seconds IS NULL OR billed_seconds >= 0);
