-- Fase de dominio: catálogo (categorías y cursos), matrícula (métodos, matrículas, cohortes) y respaldos nativos.

-- ---------------------------------------------------------------- capabilities y arquetipos de rol
INSERT INTO capability(code, component, risk) VALUES
  ('course:browse','catalog',0),
  ('course:view','catalog',0),
  ('course:viewhidden','catalog',1),
  ('course:create','catalog',1),
  ('course:update','catalog',1),
  ('course:delete','catalog',3),
  ('category:manage','catalog',2),
  ('enrol:view','enrollment',1),
  ('enrol:manage','enrollment',2),
  ('enrol:config','enrollment',2),
  ('enrol:self','enrollment',0),
  ('cohort:view','enrollment',1),
  ('cohort:manage','enrollment',2),
  ('backup:manage','backup',3);

ALTER TABLE role DROP CONSTRAINT role_archetype_check;
ALTER TABLE role ADD CONSTRAINT role_archetype_check
  CHECK (archetype IS NULL OR archetype IN ('MANAGER','AUTHENTICATED','EDITING_TEACHER','TEACHER','STUDENT'));

-- ---------------------------------------------------------------- catálogo
CREATE TABLE course_category (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  parent_id   uuid REFERENCES course_category(id) DEFERRABLE INITIALLY IMMEDIATE,
  node_id     bigint NOT NULL REFERENCES scope_node(id),
  name        text NOT NULL,
  id_number   text,
  description text NOT NULL DEFAULT '',
  visible     boolean NOT NULL DEFAULT true,
  sort_order  int NOT NULL DEFAULT 0,
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX course_category_idnumber_idx ON course_category(tenant_id, id_number) WHERE id_number IS NOT NULL;
CREATE INDEX course_category_parent_idx ON course_category(parent_id);
ALTER TABLE course_category ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_category FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_category
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE course (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  category_id uuid REFERENCES course_category(id) DEFERRABLE INITIALLY IMMEDIATE,
  node_id     bigint NOT NULL REFERENCES scope_node(id),
  short_name  text NOT NULL,
  full_name   text NOT NULL,
  id_number   text,
  summary     text NOT NULL DEFAULT '',
  visible     boolean NOT NULL DEFAULT true,
  start_at    timestamptz,
  end_at      timestamptz,
  created_at  timestamptz NOT NULL DEFAULT now(),
  updated_at  timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT course_dates_order CHECK (end_at IS NULL OR start_at IS NULL OR end_at > start_at)
);
CREATE UNIQUE INDEX course_short_name_idx ON course(tenant_id, lower(short_name));
CREATE UNIQUE INDEX course_idnumber_idx ON course(tenant_id, id_number) WHERE id_number IS NOT NULL;
CREATE INDEX course_category_fk_idx ON course(category_id);
ALTER TABLE course ENABLE ROW LEVEL SECURITY;
ALTER TABLE course FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- cohortes
CREATE TABLE cohort (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  name        text NOT NULL,
  id_number   text,
  description text NOT NULL DEFAULT '',
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX cohort_idnumber_idx ON cohort(tenant_id, id_number) WHERE id_number IS NOT NULL;
ALTER TABLE cohort ENABLE ROW LEVEL SECURITY;
ALTER TABLE cohort FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cohort
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE cohort_member (
  id        uuid PRIMARY KEY,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  cohort_id uuid NOT NULL REFERENCES cohort(id) ON DELETE CASCADE,
  user_id   uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  added_at  timestamptz NOT NULL DEFAULT now(),
  UNIQUE (cohort_id, user_id)
);
CREATE INDEX cohort_member_user_idx ON cohort_member(user_id);
ALTER TABLE cohort_member ENABLE ROW LEVEL SECURITY;
ALTER TABLE cohort_member FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cohort_member
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- matrícula
-- Método de matrícula (≈ mdl_enrol): cómo se accede a un curso. La configuración específica va en columnas tipadas.
CREATE TABLE enrol_method (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id      uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  type           text NOT NULL CHECK (type IN ('MANUAL','SELF','COHORT')),
  name           text NOT NULL DEFAULT '',
  status         text NOT NULL DEFAULT 'ENABLED' CHECK (status IN ('ENABLED','DISABLED')),
  role_code      text NOT NULL,
  period_seconds bigint CHECK (period_seconds IS NULL OR period_seconds > 0), -- duración por defecto de cada matrícula
  available_from timestamptz,                                                  -- ventana en la que el método admite altas
  available_to   timestamptz,
  key_hash       text,                                                         -- clave de matriculación (SELF)
  max_enrolled   int CHECK (max_enrolled IS NULL OR max_enrolled > 0),         -- cupo (SELF)
  cohort_id      uuid REFERENCES cohort(id) ON DELETE CASCADE,                 -- COHORT
  expiry_action  text NOT NULL DEFAULT 'SUSPEND' CHECK (expiry_action IN ('SUSPEND','UNENROL')),
  removed_action text NOT NULL DEFAULT 'UNENROL' CHECK (removed_action IN ('SUSPEND','UNENROL')), -- COHORT: al salir de la cohorte
  sort_order     int NOT NULL DEFAULT 0,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT enrol_method_cohort_ck CHECK ((type = 'COHORT') = (cohort_id IS NOT NULL)),
  CONSTRAINT enrol_method_window_ck CHECK (available_to IS NULL OR available_from IS NULL OR available_to > available_from)
);
CREATE INDEX enrol_method_course_idx ON enrol_method(course_id);
CREATE INDEX enrol_method_cohort_idx ON enrol_method(cohort_id) WHERE cohort_id IS NOT NULL;
ALTER TABLE enrol_method ENABLE ROW LEVEL SECURITY;
ALTER TABLE enrol_method FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON enrol_method
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Matrícula (≈ mdl_user_enrolments). `effective` = los roles de curso están concedidos (role_assignment 'enrol'/<id>).
CREATE TABLE enrollment (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  method_id  uuid NOT NULL REFERENCES enrol_method(id) ON DELETE CASCADE,
  course_id  uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  role_code  text NOT NULL,
  status     text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','SUSPENDED')),
  starts_at  timestamptz,
  ends_at    timestamptz,
  effective  boolean NOT NULL DEFAULT false,
  created_by uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (method_id, user_id),
  CONSTRAINT enrollment_window_ck CHECK (ends_at IS NULL OR starts_at IS NULL OR ends_at > starts_at)
);
CREATE INDEX enrollment_course_idx ON enrollment(course_id);
CREATE INDEX enrollment_user_idx ON enrollment(user_id);
CREATE INDEX enrollment_window_idx ON enrollment(starts_at, ends_at) WHERE starts_at IS NOT NULL OR ends_at IS NOT NULL;
ALTER TABLE enrollment ENABLE ROW LEVEL SECURITY;
ALTER TABLE enrollment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON enrollment
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- respaldos nativos (los archivos viven solo en S3)
CREATE TABLE backup_job (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  kind           text NOT NULL CHECK (kind IN ('BACKUP','RESTORE','IMPORT')),
  trigger        text NOT NULL DEFAULT 'MANUAL' CHECK (trigger IN ('MANUAL','SCHEDULED','PRE_RESTORE')),
  status         text NOT NULL CHECK (status IN ('AWAITING_UPLOAD','PENDING','RUNNING','COMPLETED','FAILED')),
  include_files  boolean NOT NULL DEFAULT false,
  storage_key    text,
  filename       text,
  size_bytes     bigint,
  sha256         text,
  source_job_id  uuid,                 -- RESTORE: respaldo que se restauró
  schema_version text,
  stats          jsonb NOT NULL DEFAULT '{}'::jsonb,
  error          text,
  created_by     uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at     timestamptz NOT NULL DEFAULT now(),
  started_at     timestamptz,
  finished_at    timestamptz
);
-- Una sola operación de respaldo/restauración pendiente o en curso por institución.
CREATE UNIQUE INDEX backup_job_one_active ON backup_job(tenant_id) WHERE kind IN ('BACKUP','RESTORE') AND status IN ('PENDING','RUNNING');
CREATE INDEX backup_job_tenant_idx ON backup_job(tenant_id, created_at DESC);
ALTER TABLE backup_job ENABLE ROW LEVEL SECURITY;
ALTER TABLE backup_job FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON backup_job
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE backup_policy (
  tenant_id      uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  enabled        boolean NOT NULL DEFAULT false,
  interval_hours int NOT NULL DEFAULT 24 CHECK (interval_hours BETWEEN 1 AND 720),
  keep_last      int NOT NULL DEFAULT 7 CHECK (keep_last BETWEEN 1 AND 100),
  include_files  boolean NOT NULL DEFAULT false,
  next_run_at    timestamptz,
  updated_at     timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE backup_policy ENABLE ROW LEVEL SECURITY;
ALTER TABLE backup_policy FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON backup_policy
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- instituciones existentes: roles de curso y capabilities
-- Las migraciones corren con el rol dueño y las tablas tienen RLS forzada: se fija el tenant en cada vuelta.
DO $$
DECLARE
  t record;
  sys bigint;
  r_admin uuid;
  r_user uuid;
  r_teacher uuid;
  r_assistant uuid;
  r_student uuid;
  cap text;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    SELECT id INTO sys FROM scope_node WHERE level = 10;
    IF sys IS NULL THEN CONTINUE; END IF;
    SELECT id INTO r_admin FROM role WHERE archetype = 'MANAGER' ORDER BY sort_order LIMIT 1;
    SELECT id INTO r_user FROM role WHERE archetype = 'AUTHENTICATED';

    r_teacher := gen_random_uuid(); r_assistant := gen_random_uuid(); r_student := gen_random_uuid();
    INSERT INTO role(id, tenant_id, code, name, archetype, sort_order) VALUES
      (r_teacher, t.id, 'teacher', 'Profesor', 'EDITING_TEACHER', 20),
      (r_assistant, t.id, 'assistant', 'Profesor sin edición', 'TEACHER', 30),
      (r_student, t.id, 'student', 'Estudiante', 'STUDENT', 40)
    ON CONFLICT (tenant_id, code) DO NOTHING;
    SELECT id INTO r_teacher FROM role WHERE code = 'teacher';
    SELECT id INTO r_assistant FROM role WHERE code = 'assistant';
    SELECT id INTO r_student FROM role WHERE code = 'student';

    IF r_admin IS NOT NULL THEN
      FOREACH cap IN ARRAY ARRAY['course:browse','course:view','course:viewhidden','course:create','course:update','course:delete',
          'category:manage','enrol:view','enrol:manage','enrol:config','enrol:self','cohort:view','cohort:manage','backup:manage'] LOOP
        INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
        VALUES (gen_random_uuid(), t.id, r_admin, cap, sys, 1) ON CONFLICT DO NOTHING;
      END LOOP;
    END IF;
    IF r_user IS NOT NULL THEN
      FOREACH cap IN ARRAY ARRAY['course:browse','enrol:self'] LOOP
        INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
        VALUES (gen_random_uuid(), t.id, r_user, cap, sys, 1) ON CONFLICT DO NOTHING;
      END LOOP;
    END IF;
    FOREACH cap IN ARRAY ARRAY['course:view','course:viewhidden','course:update','enrol:view','enrol:manage','cohort:view'] LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r_teacher, cap, sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
    FOREACH cap IN ARRAY ARRAY['course:view','course:viewhidden','enrol:view'] LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r_assistant, cap, sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
    INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
    VALUES (gen_random_uuid(), t.id, r_student, 'course:view', sys, 1) ON CONFLICT DO NOTHING;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
