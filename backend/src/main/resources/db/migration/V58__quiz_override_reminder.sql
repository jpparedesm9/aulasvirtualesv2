-- compat: additive
-- Cuestionarios: recordatorio de 24 h al cierre propio de cada excepción (cierra el límite de §46). La marca de «ya avisado» vive en la
-- excepción, como la del cuestionario (quiz_activity.reminder_sent_at): un UPDATE condicional la reclama, así que dos réplicas no avisan
-- dos veces, y cambiar el cierre de la excepción la vuelve a armar.
-- Una columna anulable y un relleno acotado: hasta ahora el recordatorio general llegaba a todos, así que una excepción cuyo cierre ya
-- está dentro de la ventana de 24 h de un cuestionario ya recordado se marca avisada (si no, se avisaría otra vez al desplegar). Sin
-- tablas nuevas, así que RLS y respaldo (quiz_override ya viaja) no cambian.
ALTER TABLE quiz_override ADD COLUMN reminder_sent_at timestamptz;
CREATE INDEX quiz_override_close_idx ON quiz_override(close_at) WHERE reminder_sent_at IS NULL AND close_at IS NOT NULL;

-- Relleno por institución (como V55): con RLS forzada, cada pasada fija app.tenant_id y filtra por tenant_id.
DO $$
DECLARE
  t record;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    UPDATE quiz_override o SET reminder_sent_at = now()
      FROM quiz_activity q
     WHERE o.tenant_id = t.id AND q.tenant_id = t.id AND q.item_id = o.item_id
       AND q.reminder_sent_at IS NOT NULL AND o.reminder_sent_at IS NULL
       AND o.close_at IS NOT NULL AND o.close_at > now() AND o.close_at <= now() + interval '24 hours';
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
