-- compat: additive
-- Cancelación de suscripciones: quién pidió la baja, cuándo, por qué y cuándo quedó confirmada en PayPal. Spec
-- docs/superpowers/specs/2026-11-10-cobros-cancelacion-de-suscripciones-diseno.md. Las filas ya marcadas con cancel_at_period_end
-- quedan con estos campos nulos. Sin GRANT: default privileges.
-- additive: columnas nulas (o con DEFAULT) que el backend N-1 ignora. El índice único member_sub_one_open se sustituye por uno más
-- laxo (member_sub_one_renewing), así que N-1 sigue cumpliendo la unicidad que espera; la vuelta atrás de esquema solo es posible
-- mientras ningún usuario tenga una marcada y una sucesora abiertas a la vez.
-- Historia: fue V44 en la rama feat/cobros-cancelacion y se renumeró a V45 al integrar main, que ya tenía
-- V44__theme_catalog_contrast.sql. Nunca se ha aplicado en producción; una base local que aplicó la antigua V44 de la rama
-- debe recrearse (docs/deploy.md §38).

-- 1) Datos de la baja, en la suscripción de miembro y en la de plan.
ALTER TABLE member_subscription
  ADD COLUMN cancel_requested_at timestamptz,
  ADD COLUMN cancel_origin       text CHECK (cancel_origin IN ('SELF','ADMIN','USER_SUSPENDED','TENANT_SUSPENDED','PAYPAL','PLATFORM')),
  ADD COLUMN cancel_reason_code  text CHECK (cancel_reason_code IS NULL OR char_length(cancel_reason_code) <= 40),
  ADD COLUMN cancel_reason_text  text CHECK (cancel_reason_text IS NULL OR char_length(cancel_reason_text) <= 500),
  ADD COLUMN cancel_actor        uuid,                        -- quien la pidió (app_user, sin FK: tabla con RLS); nulo si fue el sistema
  ADD COLUMN cancel_note         text CHECK (cancel_note IS NULL OR char_length(cancel_note) <= 500),
  ADD COLUMN cancel_confirmed_at timestamptz;                 -- la baja ya consta en PayPal

ALTER TABLE tenant_subscription
  ADD COLUMN cancel_requested_at timestamptz,
  ADD COLUMN cancel_origin       text CHECK (cancel_origin IN ('SELF','ADMIN','USER_SUSPENDED','TENANT_SUSPENDED','PAYPAL','PLATFORM')),
  ADD COLUMN cancel_reason_code  text CHECK (cancel_reason_code IS NULL OR char_length(cancel_reason_code) <= 40),
  ADD COLUMN cancel_reason_text  text CHECK (cancel_reason_text IS NULL OR char_length(cancel_reason_text) <= 500),
  ADD COLUMN cancel_actor        uuid,
  ADD COLUMN cancel_note         text CHECK (cancel_note IS NULL OR char_length(cancel_note) <= 500),
  ADD COLUMN cancel_confirmed_at timestamptz;

-- 2) Sucesora: la suscripción nueva que releva a una marcada para terminar (la anterior sigue dando acceso hasta su fin).
ALTER TABLE member_subscription ADD COLUMN succeeds_id uuid REFERENCES member_subscription(id);
CREATE INDEX member_sub_succeeds_idx ON member_subscription (succeeds_id) WHERE succeeds_id IS NOT NULL;

-- 3) Cobro tardío: el que llega después de pedida la baja (la baja en PayPal aún no se había confirmado).
ALTER TABLE billing_payment ADD COLUMN late_charge boolean NOT NULL DEFAULT false;

-- 3b) Reembolso del último pago pedido por la institución: se marca antes de pedirlo a PayPal (con la clave de idempotencia
-- «admin-» + id del pago). Solo un pago marcado puede reanudar un reembolso a medias; nunca se deduce del libro mayor.
ALTER TABLE billing_payment ADD COLUMN admin_refund_requested_at timestamptz;

-- 4) Una marcada para terminar y su sucesora conviven abiertas: la unicidad pasa a las que siguen renovando.
DROP INDEX member_sub_one_open;
CREATE UNIQUE INDEX member_sub_one_renewing ON member_subscription (tenant_id, user_id)
  WHERE status IN ('PENDING','ACTIVE','PAST_DUE') AND NOT cancel_at_period_end;
