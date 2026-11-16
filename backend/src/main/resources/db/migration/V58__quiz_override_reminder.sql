-- compat: additive
-- Cuestionarios: recordatorio de 24 h al cierre propio de cada excepción (cierra el límite de §46). La marca de «ya avisado» vive en la
-- excepción, como la del cuestionario (quiz_activity.reminder_sent_at): un UPDATE condicional la reclama, así que dos réplicas no avisan
-- dos veces, y cambiar el cierre de la excepción la vuelve a armar.
-- Solo se añade una columna anulable: no hay backfill ni se toca ninguna fila existente (una excepción ya creada se avisa en la primera
-- pasada que su cierre caiga en la ventana). Sin tablas nuevas, así que RLS y respaldo (quiz_override ya viaja) no cambian.
ALTER TABLE quiz_override ADD COLUMN reminder_sent_at timestamptz;
CREATE INDEX quiz_override_close_idx ON quiz_override(close_at) WHERE reminder_sent_at IS NULL AND close_at IS NOT NULL;
