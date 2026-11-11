-- compat: additive
-- Periodo académico (año lectivo, semestre o convocatoria): una etiqueta con estado que se asigna a cursos y cohortes. Al cerrarse
-- (CLOSED) sus cursos quedan en solo lectura; eso lo resuelve el catálogo, aquí solo el esquema y el permiso.
-- En las instituciones nuevas el permiso llega por DefaultRoles (admin lo recibe por Capabilities.ALL); aquí se concede a las existentes
-- por arquetipo: period:manage a MANAGER. Debe coincidir con DefaultRoles / Capabilities.ALL.
INSERT INTO capability(code, component, risk) VALUES ('period:manage', 'catalog', 2);

CREATE TABLE academic_period (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  name       text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 120),
  code       text CHECK (code IS NULL OR char_length(code) <= 50),
  starts_on  date,
  ends_on    date,
  status     text NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED','ACTIVE','CLOSED')),
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT academic_period_dates_ck CHECK (starts_on IS NULL OR ends_on IS NULL OR ends_on >= starts_on)
);
CREATE UNIQUE INDEX academic_period_name_idx ON academic_period(tenant_id, lower(name));
ALTER TABLE academic_period ENABLE ROW LEVEL SECURITY;
ALTER TABLE academic_period FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON academic_period
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Un curso y una cohorte pertenecen como mucho a un periodo; si el periodo se borra, quedan sin periodo.
ALTER TABLE course ADD COLUMN period_id uuid REFERENCES academic_period(id) ON DELETE SET NULL;
CREATE INDEX course_period_idx ON course(period_id) WHERE period_id IS NOT NULL;
ALTER TABLE cohort ADD COLUMN period_id uuid REFERENCES academic_period(id) ON DELETE SET NULL;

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
    FOR r IN SELECT id FROM role WHERE tenant_id = t.id AND archetype = 'MANAGER' LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r.id, 'period:manage', sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
