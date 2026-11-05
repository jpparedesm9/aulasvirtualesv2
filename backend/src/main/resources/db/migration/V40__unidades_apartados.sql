-- compat: additive
-- Curso por unidades (spec docs/superpowers/specs/2026-11-04-curso-por-unidades-diseno.md §4.2): apartado del ítem y unidad del evento.
ALTER TABLE course_item ADD COLUMN block text NOT NULL DEFAULT 'RESOURCES'
  CONSTRAINT course_item_block_ck CHECK (block IN ('RESOURCES','ACTIVITIES','ASSESSMENT','PROJECT','LIVE'));
UPDATE course_item SET block = 'ACTIVITIES' WHERE kind IN ('FORUM','ASSIGNMENT');
ALTER TABLE event ADD COLUMN section_id uuid REFERENCES course_section(id) ON DELETE SET NULL;
CREATE INDEX event_section_idx ON event (tenant_id, section_id) WHERE section_id IS NOT NULL;
