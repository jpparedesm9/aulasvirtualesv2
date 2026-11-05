-- compat: additive
-- Curso por unidades (spec docs/superpowers/specs/2026-11-04-curso-por-unidades-diseno.md §4.2): apartado del ítem y unidad del evento.
ALTER TABLE course_item ADD COLUMN block text NOT NULL DEFAULT 'RESOURCES'
  CONSTRAINT course_item_block_ck CHECK (block IN ('RESOURCES','ACTIVITIES','ASSESSMENT','PROJECT','LIVE'));
-- Relleno por inquilino: course_item tiene FORCE ROW LEVEL SECURITY (tenant_id = app_current_tenant()), que en una migración ejecutada por
-- un dueño no superusuario es NULL y un UPDATE directo no tocaría ninguna fila (ver V12, V39 y los bucles de V14 y V31).
DO $$
DECLARE t record;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    UPDATE course_item SET block = 'ACTIVITIES' WHERE tenant_id = t.id AND kind IN ('FORUM','ASSIGNMENT');
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
ALTER TABLE event ADD COLUMN section_id uuid REFERENCES course_section(id) ON DELETE SET NULL;
-- Por section_id solo: sirve a la acción de la FK al borrar una unidad (WHERE section_id = $1).
CREATE INDEX event_section_idx ON event (section_id) WHERE section_id IS NOT NULL;
