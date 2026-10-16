-- Calendario fase 3C: un evento o una serie pueden limitarse a una cohorte (spec 2026-10-16-calendario-fase-3-diseno §3C).
-- Borrar la cohorte no borra eventos: vuelven a verse en todo su ámbito.
ALTER TABLE event_series ADD COLUMN cohort_id uuid REFERENCES cohort(id) ON DELETE SET NULL;
ALTER TABLE event ADD COLUMN cohort_id uuid REFERENCES cohort(id) ON DELETE SET NULL;
CREATE INDEX event_series_cohort_idx ON event_series (cohort_id) WHERE cohort_id IS NOT NULL;
CREATE INDEX event_cohort_idx ON event (cohort_id) WHERE cohort_id IS NOT NULL;
