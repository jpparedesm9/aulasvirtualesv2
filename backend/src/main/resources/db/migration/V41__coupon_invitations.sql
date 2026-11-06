-- compat: additive
-- Cupones por correo (ADR-0102): un cupón de un solo uso por destinatario, con duración en días (en lugar del periodo del plan) y
-- lote de envío. Todas las columnas son opcionales: los cupones existentes siguen funcionando igual.
ALTER TABLE billing_coupon
  ADD COLUMN recipient_email text CHECK (recipient_email IS NULL OR length(recipient_email) BETWEEN 3 AND 254),
  ADD COLUMN grant_days      int  CHECK (grant_days IS NULL OR grant_days BETWEEN 1 AND 730),
  ADD COLUMN sent_at         timestamptz,
  ADD COLUMN batch_id        uuid;
CREATE INDEX billing_coupon_batch_idx ON billing_coupon (batch_id) WHERE batch_id IS NOT NULL;
