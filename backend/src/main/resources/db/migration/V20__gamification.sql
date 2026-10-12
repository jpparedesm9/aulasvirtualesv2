-- Gamificación: insignias y marcas de actividad (spec docs/superpowers/specs/2026-10-12-gamificacion-diseno.md §3).
-- Tablas nuevas con RLS forzada y sin GRANT (default privileges, como V9+). No hay backfill ni FK a forum/material:
-- la actividad puede borrarse y la insignia permanece; space_id y course_id son referencias blandas.

-- ---------------------------------------------------------------- badge_award: insignia concedida (una por usuario y código)
CREATE TABLE badge_award (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  badge_code text NOT NULL CHECK (badge_code IN ('FIRST_PARTICIPATION','ON_TIME_5','ACCEPTED_ANSWER')),
  awarded_at timestamptz NOT NULL DEFAULT now(),
  course_id  uuid,
  space_id   uuid,
  UNIQUE (user_id, badge_code)
);
ALTER TABLE badge_award ENABLE ROW LEVEL SECURITY;
ALTER TABLE badge_award FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON badge_award
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- activity_mark: primera participación por usuario y actividad
CREATE TABLE activity_mark (
  tenant_id     uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id       uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  space_id      uuid NOT NULL,
  on_time       boolean NOT NULL,
  first_post_at timestamptz NOT NULL,
  PRIMARY KEY (user_id, space_id)
);
CREATE INDEX activity_mark_on_time_idx ON activity_mark(user_id) WHERE on_time;
ALTER TABLE activity_mark ENABLE ROW LEVEL SECURITY;
ALTER TABLE activity_mark FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON activity_mark
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
