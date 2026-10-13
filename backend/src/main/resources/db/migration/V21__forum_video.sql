-- Comentarios en vídeo: espacios de foro anclados a un ítem de vídeo (spec docs/superpowers/specs/2026-10-13-comentarios-en-video-diseno.md §3).
-- Tabla nueva con RLS forzada y sin GRANT (default privileges, como V9+). No hay backfill: no se toca ninguna fila existente.

-- ---------------------------------------------------------------- forum_space: además del muro y las actividades, espacios de vídeo
ALTER TABLE forum_space DROP CONSTRAINT forum_space_kind_check;
ALTER TABLE forum_space ADD CONSTRAINT forum_space_kind_check CHECK (kind IN ('WALL','ACTIVITY','VIDEO'));

-- ---------------------------------------------------------------- espacio de comentarios del vídeo (1:1 con su espacio y con su ítem)
CREATE TABLE forum_video (
  space_id   uuid PRIMARY KEY REFERENCES forum_space(id) ON DELETE CASCADE,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id    uuid NOT NULL UNIQUE REFERENCES course_item(id) ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE forum_video ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_video FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_video
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- segundo del vídeo al que se ancla un tema (NULL en muro y actividades)
ALTER TABLE forum_topic ADD COLUMN video_second int CHECK (video_second IS NULL OR video_second BETWEEN 0 AND 86399);
CREATE INDEX forum_topic_video_idx ON forum_topic(space_id, video_second, created_at, id) WHERE video_second IS NOT NULL;
