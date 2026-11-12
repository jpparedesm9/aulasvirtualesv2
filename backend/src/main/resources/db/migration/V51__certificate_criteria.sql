-- compat: additive
-- Certificados de curso (entrega 1): criterios por curso, visto bueno por estudiante y los datos que los alimentan
-- (ítems obligatorios, horas del curso, cédula, reunión celebrada y asistencia por evento).
-- En las instituciones nuevas los permisos llegan por DefaultRoles (admin los recibe por Capabilities.ALL); aquí se conceden a las
-- existentes por arquetipo: certificate:issue a MANAGER, EDITING_TEACHER y TEACHER; certificate:manage a MANAGER. Debe coincidir con
-- DefaultRoles / Capabilities.ALL.
INSERT INTO capability(code, component, risk) VALUES ('certificate:issue', 'certificate', 2);
INSERT INTO capability(code, component, risk) VALUES ('certificate:manage', 'certificate', 3);

ALTER TABLE course_item ADD COLUMN required_for_certificate boolean NOT NULL DEFAULT true;
ALTER TABLE course ADD COLUMN hours numeric(6,1) CHECK (hours IS NULL OR (hours > 0 AND hours <= 9999));
ALTER TABLE app_user ADD COLUMN national_id text CHECK (national_id IS NULL OR char_length(national_id) BETWEEN 1 AND 30);

-- Primera vez que se inició la reunión del evento; nunca se borra (distingue «no se celebró» de «nadie entró»).
ALTER TABLE event ADD COLUMN meeting_held_at timestamptz;
ALTER TABLE event_meeting_join ADD COLUMN event_id uuid REFERENCES event(id) ON DELETE CASCADE;
CREATE INDEX event_meeting_join_event_idx ON event_meeting_join(event_id, user_id);

CREATE TABLE course_certificate (
  tenant_id            uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id            uuid PRIMARY KEY REFERENCES course(id) ON DELETE CASCADE,
  participation_enabled boolean NOT NULL DEFAULT false,
  approval_enabled     boolean NOT NULL DEFAULT false,
  min_attendance_percent int CHECK (min_attendance_percent BETWEEN 1 AND 100),
  min_grade_percent    int NOT NULL DEFAULT 70 CHECK (min_grade_percent BETWEEN 1 AND 100),
  require_endorsement  boolean NOT NULL DEFAULT false,
  updated_by           uuid REFERENCES app_user(id) ON DELETE SET NULL,
  updated_at           timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE course_certificate ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_certificate FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_certificate
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE certificate_endorsement (
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id   uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  user_id     uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  endorsed_by uuid REFERENCES app_user(id) ON DELETE SET NULL,
  endorsed_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (course_id, user_id)
);
ALTER TABLE certificate_endorsement ENABLE ROW LEVEL SECURITY;
ALTER TABLE certificate_endorsement FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON certificate_endorsement
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Las migraciones corren con el rol dueño (SUPERUSER en producción, no sujeto a la RLS): cada consulta filtra por tenant_id.
DO $$
DECLARE
  t record;
  sys bigint;
  r record;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    SELECT id INTO sys FROM scope_node WHERE tenant_id = t.id AND level = 10 ORDER BY id LIMIT 1;
    IF sys IS NULL THEN CONTINUE; END IF;
    FOR r IN SELECT id, archetype FROM role WHERE tenant_id = t.id AND archetype IN ('MANAGER', 'EDITING_TEACHER', 'TEACHER') LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r.id, 'certificate:issue', sys, 1) ON CONFLICT DO NOTHING;
      IF r.archetype = 'MANAGER' THEN
        INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
        VALUES (gen_random_uuid(), t.id, r.id, 'certificate:manage', sys, 1) ON CONFLICT DO NOTHING;
      END IF;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
