-- Tareas: la tarea como actividad del curso (spec docs/superpowers/specs/2026-10-13-tareas-design.md).
-- Tablas nuevas con RLS forzada y sin GRANT (default privileges, como V9+). No hay backfill: no se toca ninguna fila existente.

-- ---------------------------------------------------------------- course_item: tipo ASSIGNMENT (sin página, archivo, enlace ni vídeo)
ALTER TABLE course_item DROP CONSTRAINT course_item_kind_check;
ALTER TABLE course_item ADD CONSTRAINT course_item_kind_check CHECK (kind IN ('PAGE','FILE','LINK','VIDEO','FORUM','ASSIGNMENT'));
ALTER TABLE course_item DROP CONSTRAINT course_item_kind_ck;
ALTER TABLE course_item ADD CONSTRAINT course_item_kind_ck CHECK (
  (kind = 'PAGE'  AND page_html IS NOT NULL AND page_doc IS NOT NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL) OR
  (kind = 'FILE'  AND asset_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND link_url IS NULL AND video_id IS NULL) OR
  (kind = 'LINK'  AND link_url IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND video_id IS NULL) OR
  (kind = 'VIDEO' AND video_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL) OR
  (kind IN ('FORUM','ASSIGNMENT') AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL));

-- ---------------------------------------------------------------- asset.purpose: entregas privadas
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check
  CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE','FORUM_ATTACHMENT','ASSIGNMENT_SUBMISSION'));

-- ---------------------------------------------------------------- configuración de la tarea (1:1 con el ítem)
CREATE TABLE assignment_activity (
  item_id          uuid PRIMARY KEY REFERENCES course_item(id) ON DELETE CASCADE,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  instructions     text NOT NULL CHECK (length(instructions) BETWEEN 1 AND 10000),
  accept_files     boolean NOT NULL,
  accept_text      boolean NOT NULL,
  accept_link      boolean NOT NULL,
  max_files        int NOT NULL DEFAULT 3 CHECK (max_files BETWEEN 1 AND 10),
  max_file_bytes   bigint NOT NULL DEFAULT 26214400 CHECK (max_file_bytes > 0),
  max_words        int CHECK (max_words IS NULL OR max_words BETWEEN 1 AND 100000),
  open_at          timestamptz,
  due_at           timestamptz,
  cutoff_at        timestamptz,
  max_points       numeric(6,2) NOT NULL CHECK (max_points > 0 AND max_points <= 1000),
  reminder_sent_at timestamptz,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT assignment_types_ck CHECK (accept_files OR accept_text OR accept_link),
  CONSTRAINT assignment_dates_ck CHECK (
    (open_at IS NULL OR due_at IS NULL OR open_at <= due_at) AND
    (due_at IS NULL OR cutoff_at IS NULL OR due_at <= cutoff_at) AND
    (open_at IS NULL OR cutoff_at IS NULL OR open_at <= cutoff_at))
);
CREATE INDEX assignment_activity_due_idx ON assignment_activity(due_at) WHERE reminder_sent_at IS NULL AND due_at IS NOT NULL;
ALTER TABLE assignment_activity ENABLE ROW LEVEL SECURITY;
ALTER TABLE assignment_activity FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON assignment_activity
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- entregas (un intento por estudiante en v1)
CREATE TABLE assignment_submission (
  id           uuid PRIMARY KEY,
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id      uuid NOT NULL REFERENCES assignment_activity(item_id) ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  body_text    text CHECK (body_text IS NULL OR length(body_text) <= 200000),
  link_url     text CHECK (link_url IS NULL OR length(link_url) <= 2048),
  submitted_at timestamptz NOT NULL,
  updated_at   timestamptz NOT NULL,
  late         boolean NOT NULL DEFAULT false,
  points       numeric(6,2) CHECK (points IS NULL OR points >= 0),
  feedback     text CHECK (feedback IS NULL OR length(feedback) <= 10000),
  graded_by    uuid REFERENCES app_user(id) ON DELETE SET NULL,
  graded_at    timestamptz,
  CONSTRAINT assignment_submission_uq UNIQUE (item_id, user_id),
  CONSTRAINT assignment_grade_ck CHECK ((points IS NULL) = (graded_at IS NULL))
);
CREATE INDEX assignment_submission_item_idx ON assignment_submission(item_id, submitted_at);
ALTER TABLE assignment_submission ENABLE ROW LEVEL SECURITY;
ALTER TABLE assignment_submission FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON assignment_submission
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE assignment_submission_file (
  submission_id uuid NOT NULL REFERENCES assignment_submission(id) ON DELETE CASCADE,
  tenant_id     uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  asset_id      uuid NOT NULL REFERENCES asset(id) ON DELETE NO ACTION,
  position      int NOT NULL CHECK (position >= 0),
  PRIMARY KEY (submission_id, asset_id)
);
CREATE INDEX assignment_submission_file_asset_idx ON assignment_submission_file(asset_id);
ALTER TABLE assignment_submission_file ENABLE ROW LEVEL SECURITY;
ALTER TABLE assignment_submission_file FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON assignment_submission_file
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
