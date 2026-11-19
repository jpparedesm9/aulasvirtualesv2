-- compat: additive
-- PagoPlux (Ecuador): cobro único con tarjeta mediante el Paybox, liquidado por el aviso (webhook) del procesador. Spec
-- docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.2, §4.3 y §4.8. Dos tablas nuevas (pedido de pago y aviso recibido), el proveedor
-- y la referencia externa en billing_payment y el origen PAGOPLUX en suscripciones, membresías y créditos. No se toca nada de PayPal.
-- additive: la fila con origen PAGOPLUX solo existe cuando pagoplux.enabled = true, apagado por defecto. Mientras siga apagado, el backend N-1
-- arranca y funciona contra este esquema (inserta billing_payment sin las columnas nuevas y toma los valores por defecto). Después de activarlo,
-- el valueOf de SubscriptionSource y MemberSource de la versión anterior rechazaría esa fila: no se retrocede de imagen con PagoPlux en uso.

-- 1) Pedido de pago. Tabla GLOBAL (sin RLS): es un registro de dinero que lista el portal entre instituciones y que no entra en el respaldo.
-- Sin GRANT: default privileges (como V9+). tenant_id con cascada como el resto del esquema.
-- Datos personales del pagador (nombre, teléfono, dirección, correo): no se guardan; de la identificación solo el HMAC.
CREATE TABLE payment_intent (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  payer_user_id  uuid,                                           -- app_user de la institución (sin FK: tabla con RLS); nulo en el alta pública
  purpose        text NOT NULL CHECK (purpose IN ('PLAN','PACK','MEMBERSHIP')),
  purpose_ref    text NOT NULL,                                  -- PLAN: <código>:<MONTHLY|ANNUAL>; PACK: código; MEMBERSHIP: id de la member_subscription
  amount_cents   int  NOT NULL CHECK (amount_cents > 0),         -- total cobrado en USD, fijado por el servidor
  base0_cents    int  NOT NULL CHECK (base0_cents >= 0),         -- desglose del Paybox: base 0 % y base con IVA
  base12_cents   int  NOT NULL CHECK (base12_cents >= 0),
  description    text NOT NULL CHECK (length(description) <= 120 AND description !~ '[&=]'),   -- el Paybox la manda como parámetro: sin & ni =
  payer_id_hash  text NOT NULL,                                  -- HMAC-SHA256 (con pimienta del servidor) de la identificación normalizada
  status         text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','CLAIMED','SETTLING','PAID','REVIEW','EXPIRED')),
  transaction_id text,                                           -- id_transaccion del procesador; único entre pedidos cuando existe
  payment_ref    uuid REFERENCES billing_payment(id) ON DELETE SET NULL,   -- pago resultante; SET NULL: el borrado de la institución borra ambos en cascada
  expires_at     timestamptz NOT NULL,
  claimed_at     timestamptz,
  paid_at        timestamptz,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  note           text,                                           -- motivo de REVIEW o último error
  CONSTRAINT payment_intent_breakdown_check CHECK (base0_cents + base12_cents = amount_cents)
);
-- Un id_transaccion pertenece a un solo pedido: reclamarlo para un segundo pedido es un choque de unicidad (el pedido pasa a REVIEW).
CREATE UNIQUE INDEX payment_intent_transaction_uidx ON payment_intent (transaction_id) WHERE transaction_id IS NOT NULL;
CREATE INDEX payment_intent_tenant_idx ON payment_intent (tenant_id, created_at DESC);
-- Los pedidos aún abiertos (caducidad, reintento de los SETTLING, bandeja de REVIEW).
CREATE INDEX payment_intent_open_idx ON payment_intent (status, updated_at) WHERE status IN ('PENDING','CLAIMED','SETTLING','REVIEW');

-- 2) Aviso recibido del procesador. Tabla global SIN tenant_id. El aviso no trae id de evento: UNIQUE (transaction_id, state) es la idempotencia.
-- No se guarda el cuerpo crudo ni nombre o identificación en claro (client_id_hash es el HMAC de la identificación).
CREATE TABLE pagoplux_event (
  id             uuid PRIMARY KEY,
  transaction_id text NOT NULL,
  state          text NOT NULL,
  amount_cents   int  NOT NULL CHECK (amount_cents >= 0),
  client_id_hash text,
  card_issuer    text,
  card_type      text,
  tipo_pago      text,
  voucher        text,                                           -- «token» del aviso
  paid_at        timestamptz,                                    -- «fecha» del aviso, zona America/Guayaquil
  received_at    timestamptz NOT NULL DEFAULT now(),
  intent_id      uuid,                                           -- pedido con el que se casó; nulo mientras queda en la bandeja (sin FK, como el spec)
  processed_at   timestamptz,
  note           text,
  UNIQUE (transaction_id, state)
);

-- 3) Proveedor y referencia externa del pago. Los pagos anteriores son de PayPal. Los pagos PagoPlux dejan paypal_sale_id en NULL, así los repasos
-- de PayPal (reembolsos perdidos, cobros tardíos, cancelación de membresías), que filtran por paypal_sale_id IS NOT NULL, los saltan solos.
ALTER TABLE billing_payment
  ADD COLUMN provider     text NOT NULL DEFAULT 'PAYPAL' CHECK (provider IN ('PAYPAL','PAGOPLUX')),
  ADD COLUMN external_ref text;                                  -- PagoPlux: id_transaccion
-- Un id_transaccion no puede dar dos pagos; los pagos sin referencia (todos los de PayPal) no entran en el índice.
CREATE UNIQUE INDEX billing_payment_provider_ref ON billing_payment (provider, external_ref) WHERE external_ref IS NOT NULL;

-- 4) Origen PAGOPLUX en suscripciones de plan, membresías y créditos. Cada CHECK de source se creó sin nombre propio (V27, V30, V42): se localiza
-- por catálogo como el único CHECK que cubre solo esa columna (el CHECK de tenant_subscription «source <> 'PAYPAL' OR ...» cubre dos y no se toca).
DO $$
DECLARE
  t text;
  c record;
BEGIN
  FOREACH t IN ARRAY ARRAY['tenant_subscription', 'member_subscription', 'tenant_credit'] LOOP
    FOR c IN SELECT con.conname FROM pg_constraint con
               JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attname = 'source'
              WHERE con.conrelid = t::regclass AND con.contype = 'c' AND con.conkey = ARRAY[a.attnum] LOOP
      EXECUTE format('ALTER TABLE %I DROP CONSTRAINT %I', t, c.conname);
    END LOOP;
  END LOOP;
END
$$;
ALTER TABLE tenant_subscription ADD CONSTRAINT tenant_subscription_source_check CHECK (source IN ('PAYPAL','COUPON','MANUAL','PAGOPLUX'));
ALTER TABLE member_subscription ADD CONSTRAINT member_subscription_source_check CHECK (source IN ('PAYPAL','FREE','MANUAL','PAGOPLUX'));
ALTER TABLE tenant_credit       ADD CONSTRAINT tenant_credit_source_check       CHECK (source IN ('PAYPAL_ORDER','MANUAL','PAGOPLUX'));
