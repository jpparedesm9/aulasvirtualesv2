-- compat: additive
-- Paralelos del curso: grupos de estudiantes dentro de un curso, el modo por curso (NONE/VISIBLE/SEPARATE) y el permiso de
-- gestionarlos. La pertenencia (course_group_member) la rellena la matrícula; aquí solo el esquema.
-- En las instituciones nuevas los permisos llegan por DefaultRoles; aquí se conceden a las existentes por arquetipo:
-- group:manage a MANAGER y EDITING_TEACHER, group:access_all a MANAGER. Debe coincidir con DefaultRoles / Capabilities.ALL.
INSERT INTO capability(code, component, risk) VALUES ('group:manage', 'enrollment', 2), ('group:access_all', 'enrollment', 1);

ALTER TABLE course ADD COLUMN group_mode text NOT NULL DEFAULT 'NONE' CHECK (group_mode IN ('NONE','VISIBLE','SEPARATE'));

CREATE TABLE course_group (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id   uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  name        text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 100),
  id_number   text CHECK (id_number IS NULL OR char_length(id_number) <= 100),
  description text NOT NULL DEFAULT '',
  sort_order  int NOT NULL DEFAULT 0,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX course_group_name_idx ON course_group(course_id, lower(name));
CREATE UNIQUE INDEX course_group_idnumber_idx ON course_group(course_id, id_number) WHERE id_number IS NOT NULL;
ALTER TABLE course_group ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_group FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_group
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Pertenencia a un paralelo. MANUAL la pone una persona; ENROL la pone un método de matrícula (y cae con él).
CREATE TABLE course_group_member (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  group_id    uuid NOT NULL REFERENCES course_group(id) ON DELETE CASCADE,
  course_id   uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  user_id     uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  source_type text NOT NULL CHECK (source_type IN ('MANUAL','ENROL')),
  source_id   uuid REFERENCES enrol_method(id) ON DELETE CASCADE,
  added_at    timestamptz NOT NULL DEFAULT now(),
  UNIQUE (group_id, user_id),
  CONSTRAINT course_group_member_source_ck CHECK ((source_type = 'ENROL') = (source_id IS NOT NULL))
);
CREATE INDEX course_group_member_course_user_idx ON course_group_member(course_id, user_id);
ALTER TABLE course_group_member ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_group_member FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_group_member
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Paralelo de destino de un método de matrícula; si el paralelo se borra, el método sigue pero sin paralelo.
ALTER TABLE enrol_method ADD COLUMN group_id uuid REFERENCES course_group(id) ON DELETE SET NULL;
ALTER TABLE enrol_method ADD CONSTRAINT enrol_method_group_ck CHECK (group_id IS NULL OR type IN ('SELF','COHORT'));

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
    FOR r IN SELECT id, archetype FROM role WHERE tenant_id = t.id AND archetype IN ('MANAGER', 'EDITING_TEACHER') LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r.id, 'group:manage', sys, 1) ON CONFLICT DO NOTHING;
      IF r.archetype = 'MANAGER' THEN
        INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
        VALUES (gen_random_uuid(), t.id, r.id, 'group:access_all', sys, 1) ON CONFLICT DO NOTHING;
      END IF;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
