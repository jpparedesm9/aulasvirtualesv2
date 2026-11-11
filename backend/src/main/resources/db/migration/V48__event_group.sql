-- compat: additive
-- Paralelos: un evento o una serie del curso pueden dirigirse a un paralelo (como V35 con la cohorte). Borrar el paralelo no borra
-- eventos: vuelven a verse en todo el curso. Un evento tiene a lo sumo una audiencia limitada: cohorte o paralelo, no las dos.
ALTER TABLE event_series ADD COLUMN group_id uuid REFERENCES course_group(id) ON DELETE SET NULL;
ALTER TABLE event ADD COLUMN group_id uuid REFERENCES course_group(id) ON DELETE SET NULL;
ALTER TABLE event_series ADD CONSTRAINT event_series_group_or_cohort CHECK (group_id IS NULL OR cohort_id IS NULL);
ALTER TABLE event ADD CONSTRAINT event_group_or_cohort CHECK (group_id IS NULL OR cohort_id IS NULL);
CREATE INDEX event_series_group_idx ON event_series (group_id) WHERE group_id IS NOT NULL;
CREATE INDEX event_group_idx ON event (group_id) WHERE group_id IS NOT NULL;
