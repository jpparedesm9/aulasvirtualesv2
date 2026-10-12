-- Foro académico: el foro como actividad del curso (spec docs/superpowers/specs/2026-10-12-foro-academico-diseno.md §3).
-- Tabla nueva con RLS forzada y sin GRANT (default privileges, como V9+). No hay backfill: no se toca ninguna fila existente.

-- ---------------------------------------------------------------- forum_space: además del muro, espacios de actividad
ALTER TABLE forum_space DROP CONSTRAINT forum_space_kind_check;
ALTER TABLE forum_space ADD CONSTRAINT forum_space_kind_check CHECK (kind IN ('WALL','ACTIVITY'));
-- un solo muro por curso; las actividades pueden ser varias
ALTER TABLE forum_space DROP CONSTRAINT forum_space_course_id_key;
CREATE UNIQUE INDEX forum_space_wall_uq ON forum_space(course_id) WHERE kind = 'WALL';
CREATE INDEX forum_space_course_idx ON forum_space(course_id);

-- ---------------------------------------------------------------- course_item: tipo FORUM sin página, archivo, enlace ni vídeo
ALTER TABLE course_item DROP CONSTRAINT course_item_kind_check;   -- CHECK de columna de V11
ALTER TABLE course_item ADD CONSTRAINT course_item_kind_check CHECK (kind IN ('PAGE','FILE','LINK','VIDEO','FORUM'));
ALTER TABLE course_item DROP CONSTRAINT course_item_kind_ck;
ALTER TABLE course_item ADD CONSTRAINT course_item_kind_ck CHECK (
  (kind = 'PAGE'  AND page_html IS NOT NULL AND page_doc IS NOT NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL) OR
  (kind = 'FILE'  AND asset_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND link_url IS NULL AND video_id IS NULL) OR
  (kind = 'LINK'  AND link_url IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND video_id IS NULL) OR
  (kind = 'VIDEO' AND video_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL) OR
  (kind = 'FORUM' AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL));

-- ---------------------------------------------------------------- configuración de la actividad (1:1 con su espacio)
CREATE TABLE forum_activity (
  space_id           uuid PRIMARY KEY REFERENCES forum_space(id) ON DELETE CASCADE,
  tenant_id          uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id            uuid NOT NULL UNIQUE REFERENCES course_item(id) ON DELETE CASCADE,
  prompt             text NOT NULL CHECK (length(prompt) BETWEEN 1 AND 10000),
  policy             text NOT NULL CHECK (policy IN ('OPEN','SINGLE_DEBATE','ONE_PER_STUDENT','RESPOND_FIRST')),
  accept_answers     boolean NOT NULL DEFAULT false,
  due_at             timestamptz,
  close_at           timestamptz,
  reminder_sent_at   timestamptz,
  closed_notified_at timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT forum_activity_dates_ck CHECK (due_at IS NULL OR close_at IS NULL OR close_at >= due_at)
);
CREATE INDEX forum_activity_due_idx ON forum_activity(due_at) WHERE reminder_sent_at IS NULL AND due_at IS NOT NULL;
CREATE INDEX forum_activity_close_idx ON forum_activity(close_at) WHERE closed_notified_at IS NULL AND close_at IS NOT NULL;
ALTER TABLE forum_activity ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_activity FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_activity
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- respuesta aceptada (una por tema) y tema semilla
ALTER TABLE forum_post
  ADD COLUMN accepted_at timestamptz,
  ADD COLUMN accepted_by uuid REFERENCES app_user(id) ON DELETE SET NULL;
CREATE UNIQUE INDEX forum_post_accepted_uq ON forum_post(topic_id) WHERE accepted_at IS NOT NULL;

ALTER TABLE forum_topic ADD COLUMN seed boolean NOT NULL DEFAULT false;
CREATE INDEX forum_topic_author_idx ON forum_topic(space_id, author_id) WHERE NOT seed;
