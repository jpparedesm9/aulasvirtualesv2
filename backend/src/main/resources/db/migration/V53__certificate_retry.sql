-- compat: additive
-- Certificados de curso (entrega 2, ronda final): la cola de emisión automática reintenta con espera creciente y el certificado tiene
-- un índice por curso y persona que sirve a las lecturas de todos los estados (los revocados incluidos).
-- Sin GRANT: default privileges (como V9+). El backend N-1 ignora la columna nueva (nula = toca ya) y el índice.

-- ---------------------------------------------------------------- cola: próximo intento tras un fallo (nulo = en cuanto se pueda)
ALTER TABLE certificate_check ADD COLUMN IF NOT EXISTS retry_at timestamptz;

-- ---------------------------------------------------------------- lecturas por curso y persona sin filtrar por estado
-- issuedTypes, latestByUser y el filtro por curso de la lista cuentan también los revocados: el índice parcial certificate_valid_uq
-- (status = 'VALID') no les sirve.
CREATE INDEX IF NOT EXISTS certificate_course_user_idx ON certificate(course_id, user_id);
