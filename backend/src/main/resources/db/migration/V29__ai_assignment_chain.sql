-- Cadena ordenada de respaldos por sección (hasta 4; primario = posición 0 en ai_assignment.primary_model_id).
CREATE TABLE ai_assignment_model (
  slot     text NOT NULL REFERENCES ai_assignment(slot) ON DELETE CASCADE,
  position int  NOT NULL CHECK (position BETWEEN 1 AND 4),
  model_id uuid NOT NULL REFERENCES ai_model(id) ON DELETE CASCADE,
  PRIMARY KEY (slot, position),
  UNIQUE (slot, model_id)
);

-- El respaldo único existente pasa a ser el primero de la cadena.
INSERT INTO ai_assignment_model (slot, position, model_id)
SELECT slot, 1, fallback_model_id FROM ai_assignment WHERE fallback_model_id IS NOT NULL;

-- Al borrar la columna cae también el CHECK (primary <> fallback) que la referenciaba.
ALTER TABLE ai_assignment DROP COLUMN fallback_model_id;
