-- Comunidad del curso: muro de foro por curso (spec docs/superpowers/specs/2026-10-12-comunidad-del-curso-diseno.md §3, §4 y §14a).
-- Todas las tablas por tenant con RLS forzada. Sin GRANT: default privileges (como V9+).

-- ---------------------------------------------------------------- capabilities
INSERT INTO capability(code, component, risk) VALUES
  ('forum:view','forum',0),
  ('forum:post','forum',1),
  ('forum:announce','forum',1),
  ('forum:moderate','forum',2),
  ('forum:reopen','forum',2);

-- ---------------------------------------------------------------- propósito de asset FORUM_ATTACHMENT (adjuntos privados)
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check
  CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE','FORUM_ATTACHMENT'));

-- ---------------------------------------------------------------- espacio: uno por curso, creado al primer acceso
CREATE TABLE forum_space (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id   uuid NOT NULL UNIQUE REFERENCES course(id) ON DELETE CASCADE,
  kind        text NOT NULL CHECK (kind IN ('WALL')),
  reopened_at timestamptz,
  created_at  timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE forum_space ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_space FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_space
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- temas (el cuerpo es el forum_post raíz)
CREATE TABLE forum_topic (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  space_id         uuid NOT NULL REFERENCES forum_space(id) ON DELETE CASCADE,
  category         text NOT NULL CHECK (category IN ('ANNOUNCEMENTS','QUESTIONS','INTRODUCTIONS','GENERAL')),
  author_id        uuid REFERENCES app_user(id) ON DELETE SET NULL,
  title            text NOT NULL CHECK (length(title) BETWEEN 1 AND 200),
  title_search     tsvector GENERATED ALWAYS AS (to_tsvector('spanish', title)) STORED,
  pinned_at        timestamptz,
  closed_at        timestamptz,
  closed_by        uuid REFERENCES app_user(id) ON DELETE SET NULL,
  last_activity_at timestamptz NOT NULL DEFAULT now(),
  last_activity_by uuid REFERENCES app_user(id) ON DELETE SET NULL,
  reply_count      int NOT NULL DEFAULT 0,
  created_at       timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX forum_topic_wall_idx ON forum_topic(space_id, pinned_at DESC NULLS LAST, last_activity_at DESC, id DESC);
CREATE INDEX forum_topic_title_search_idx ON forum_topic USING GIN (title_search);
ALTER TABLE forum_topic ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_topic FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_topic
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- mensajes: depth 0 = raíz, 1 = respuesta al tema, 2 = respuesta a una respuesta
CREATE TABLE forum_post (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  topic_id    uuid NOT NULL REFERENCES forum_topic(id) ON DELETE CASCADE,
  parent_id   uuid REFERENCES forum_post(id) ON DELETE CASCADE,
  depth       smallint NOT NULL CHECK (depth BETWEEN 0 AND 2),
  author_id   uuid REFERENCES app_user(id) ON DELETE SET NULL,
  body        text NOT NULL CHECK (length(body) BETWEEN 1 AND 10000),
  body_search tsvector GENERATED ALWAYS AS (to_tsvector('spanish', body)) STORED,
  edited_at   timestamptz,
  deleted_at  timestamptz,
  hidden_at   timestamptz,
  hidden_by   uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at  timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT forum_post_depth_parent_ck CHECK ((depth = 0) = (parent_id IS NULL))
);
CREATE INDEX forum_post_topic_idx ON forum_post(topic_id, created_at, id);
CREATE INDEX forum_post_parent_idx ON forum_post(parent_id);
CREATE INDEX forum_post_body_search_idx ON forum_post USING GIN (body_search);
ALTER TABLE forum_post ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_post FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_post
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- reacciones (una por usuario y mensaje)
CREATE TABLE forum_reaction (
  post_id    uuid NOT NULL REFERENCES forum_post(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  kind       text NOT NULL CHECK (kind IN ('LIKE','HELPED','CELEBRATE')),
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (post_id, user_id)
);
ALTER TABLE forum_reaction ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_reaction FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_reaction
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- lectura: sin fila, o last_activity_at > last_read_at, = sin leer
CREATE TABLE forum_read (
  topic_id     uuid NOT NULL REFERENCES forum_topic(id) ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  last_read_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (topic_id, user_id)
);
ALTER TABLE forum_read ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_read FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_read
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- reportes de moderación
CREATE TABLE forum_report (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  post_id     uuid NOT NULL REFERENCES forum_post(id) ON DELETE CASCADE,
  reporter_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  reason      text NOT NULL CHECK (length(reason) <= 500),
  created_at  timestamptz NOT NULL DEFAULT now(),
  resolved_at timestamptz,
  resolved_by uuid REFERENCES app_user(id) ON DELETE SET NULL,
  resolution  text CHECK (resolution IN ('DISMISSED','HIDDEN')),
  UNIQUE (post_id, reporter_id)
);
CREATE INDEX forum_report_open_idx ON forum_report(tenant_id) WHERE resolved_at IS NULL;
ALTER TABLE forum_report ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_report FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_report
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- adjuntos (assets FORUM_ATTACHMENT, S3 privado)
CREATE TABLE forum_attachment (
  post_id   uuid NOT NULL REFERENCES forum_post(id) ON DELETE CASCADE,
  asset_id  uuid NOT NULL REFERENCES asset(id) ON DELETE CASCADE,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  PRIMARY KEY (post_id, asset_id)
);
CREATE INDEX forum_attachment_asset_idx ON forum_attachment(asset_id);
ALTER TABLE forum_attachment ENABLE ROW LEVEL SECURITY;
ALTER TABLE forum_attachment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON forum_attachment
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- instituciones existentes: capabilities por arquetipo
-- Las migraciones corren con el rol dueño, que en producción es SUPERUSER y por tanto NO está sujeto a la RLS:
-- cada consulta filtra explícitamente por tenant_id (set_config solo cubre el caso de un dueño sin privilegios).
-- Debe coincidir con DefaultRoles: STUDENT view+post; TEACHER y EDITING_TEACHER además announce+moderate; MANAGER todas.
DO $$
DECLARE
  t record;
  sys bigint;
  r record;
  cap text;
  caps text[];
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    SELECT id INTO sys FROM scope_node WHERE tenant_id = t.id AND level = 10 ORDER BY id LIMIT 1;
    IF sys IS NULL THEN CONTINUE; END IF;
    FOR r IN SELECT id, archetype FROM role
             WHERE tenant_id = t.id AND archetype IN ('STUDENT','TEACHER','EDITING_TEACHER','MANAGER') LOOP
      caps := CASE r.archetype
        WHEN 'STUDENT' THEN ARRAY['forum:view','forum:post']
        WHEN 'MANAGER' THEN ARRAY['forum:view','forum:post','forum:announce','forum:moderate','forum:reopen']
        ELSE ARRAY['forum:view','forum:post','forum:announce','forum:moderate']
      END;
      FOREACH cap IN ARRAY caps LOOP
        INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
        VALUES (gen_random_uuid(), t.id, r.id, cap, sys, 1) ON CONFLICT DO NOTHING;
      END LOOP;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
