-- compat: breaking
-- Cobros «dinero correcto»: el libro mayor registra la venta neta (cargo de la pasarela y comisión de la plataforma como asientos propios)
-- y admite varios reembolsos parciales por pago. Spec docs/superpowers/specs/2026-11-09-cobros-dinero-correcto-diseno.md. ledger_entry sigue de solo añadir
-- (no se toca el disparador ledger_entry_no_update). Sin GRANT: default privileges.
-- breaking: el UNIQUE (payment_id, kind) pasa a índice parcial y el backend N-1 asienta con ON CONFLICT (payment_id, kind), que ya no
-- encuentra restricción: sus webhooks de venta, reembolso y reversión de membresía fallan con 500. No hay vuelta atrás de esquema: el
-- UNIQUE no se puede recrear en cuanto un pago tenga dos reembolsos. Ver docs/deploy.md §37.

-- 1) Cargos por pago, nulos por defecto: los pagos anteriores no los conocen y los asientos nuevos los escribe el código.
ALTER TABLE billing_payment
  ADD COLUMN fee_cents        int CHECK (fee_cents IS NULL OR fee_cents >= 0),
  ADD COLUMN fee_estimated    boolean,
  ADD COLUMN commission_pct   numeric(5,2) CHECK (commission_pct IS NULL OR commission_pct >= 0),
  ADD COLUMN commission_cents int CHECK (commission_cents IS NULL OR commission_cents >= 0);

-- 2) Referencia externa del asiento (id del reembolso en la pasarela): identifica cada reembolso parcial y lo hace idempotente.
ALTER TABLE ledger_entry ADD COLUMN external_ref text;

-- 3) Tipos nuevos: PROCESSOR_FEE (cargo de la pasarela), SALE_COMMISSION (comisión de la plataforma) y COMMISSION_REFUND (su devolución).
ALTER TABLE ledger_entry DROP CONSTRAINT IF EXISTS ledger_entry_kind_check;
ALTER TABLE ledger_entry ADD CONSTRAINT ledger_entry_kind_check CHECK (kind IN
  ('SALE','REFUND','REVERSAL','WITHDRAWAL','COMMISSION','ADJUSTMENT','PROCESSOR_FEE','SALE_COMMISSION','COMMISSION_REFUND'));

-- 4) La unicidad (payment_id, kind) impedía más de un reembolso por pago. Su nombre es el generado: se localiza por catálogo.
DO $$
DECLARE
  c record;
BEGIN
  FOR c IN SELECT conname FROM pg_constraint
            WHERE conrelid = 'ledger_entry'::regclass AND contype = 'u'
              AND pg_get_constraintdef(oid) = 'UNIQUE (payment_id, kind)' LOOP
    EXECUTE format('ALTER TABLE ledger_entry DROP CONSTRAINT %I', c.conname);
  END LOOP;
END
$$;

-- Idempotencia ante webhooks repetidos: un solo asiento de venta, cargo y comisión por pago.
CREATE UNIQUE INDEX ledger_entry_sale_once ON ledger_entry (payment_id, kind) WHERE kind IN ('SALE','PROCESSOR_FEE','SALE_COMMISSION');
-- Cada reembolso de la pasarela deja un asiento por tipo: la misma referencia no se registra dos veces.
CREATE UNIQUE INDEX ledger_entry_external_ref ON ledger_entry (kind, external_ref) WHERE external_ref IS NOT NULL;
