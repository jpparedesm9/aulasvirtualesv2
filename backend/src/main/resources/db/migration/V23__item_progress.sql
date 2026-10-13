-- Progreso del estudiante por ítem de material (spec 2026-10-13-progreso-del-estudiante).
CREATE TABLE item_progress (
  tenant_id        uuid        NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id          uuid        NOT NULL,
  item_id          uuid        NOT NULL REFERENCES course_item(id) ON DELETE CASCADE,
  course_id        uuid        NOT NULL,
  watched_seconds  integer     NOT NULL DEFAULT 0 CHECK (watched_seconds >= 0),
  last_position    integer     NOT NULL DEFAULT 0 CHECK (last_position >= 0),
  duration_seconds integer     CHECK (duration_seconds IS NULL OR duration_seconds BETWEEN 1 AND 86400),
  completed_at     timestamptz,
  completed_by     text        CHECK (completed_by IS NULL OR completed_by IN ('AUTO', 'MANUAL')),
  last_beat_at     timestamptz,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, user_id, item_id)
);
CREATE INDEX item_progress_course_user_idx ON item_progress (tenant_id, course_id, user_id);

ALTER TABLE item_progress ENABLE ROW LEVEL SECURITY;
ALTER TABLE item_progress FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON item_progress
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
