-- Módulo de notificaciones (spec docs/superpowers/specs/2026-10-11-notificaciones-diseno.md §3).
-- Ambas tablas por tenant con RLS forzada. Sin GRANT: default privileges (como V9+).

-- ---------------------------------------------------------------- avisos: una fila por destinatario
CREATE TABLE notification (
  id                 uuid PRIMARY KEY,
  tenant_id          uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id            uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  type               text NOT NULL CHECK (length(type) BETWEEN 1 AND 64),
  course_id          uuid REFERENCES course(id) ON DELETE CASCADE,
  actor_id           uuid REFERENCES app_user(id) ON DELETE SET NULL,
  params             jsonb NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(params) = 'array' AND jsonb_array_length(params) <= 5),
  -- ruta interna, nunca un esquema ni una URL protocolo-relativa
  link               text CHECK (link IS NULL OR (link LIKE '/%' AND link NOT LIKE '//%' AND length(link) <= 512)),
  created_at         timestamptz NOT NULL DEFAULT now(),
  read_at            timestamptz,
  email_requested_at timestamptz
);
CREATE INDEX notification_user_list_idx   ON notification(user_id, created_at DESC, id DESC);  -- lista
CREATE INDEX notification_user_unread_idx ON notification(user_id, created_at DESC) WHERE read_at IS NULL;  -- contador
CREATE INDEX notification_created_idx     ON notification(created_at);  -- retención
CREATE INDEX notification_course_idx      ON notification(course_id) WHERE course_id IS NOT NULL;  -- cascada

ALTER TABLE notification ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- preferencias: solo excepciones al valor por defecto
CREATE TABLE notification_preference (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  type       text CHECK (type IS NULL OR length(type) BETWEEN 1 AND 64),
  course_id  uuid REFERENCES course(id) ON DELETE CASCADE,
  mode       text NOT NULL CHECK (mode IN ('ALL','IN_APP','NONE')),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CHECK ((type IS NULL) <> (course_id IS NULL))  -- exactamente un ámbito
);
CREATE UNIQUE INDEX notification_pref_type_idx   ON notification_preference(user_id, type) WHERE type IS NOT NULL;
CREATE UNIQUE INDEX notification_pref_course_idx ON notification_preference(user_id, course_id) WHERE course_id IS NOT NULL;

ALTER TABLE notification_preference ENABLE ROW LEVEL SECURITY;
ALTER TABLE notification_preference FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON notification_preference
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
