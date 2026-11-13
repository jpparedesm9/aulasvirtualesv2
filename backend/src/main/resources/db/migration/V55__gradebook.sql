-- compat: additive
-- Calificador (frente E, entrega 1): estructura del libro de notas por curso (categorías e ítems), celdas manuales/cualitativas y
-- exoneraciones, historial que solo crece, fotos de cierre y la plantilla de la institución. La nota de las tareas sigue viviendo en
-- assignment_submission; aquí solo se guardan los datos propios del libro.
-- En las instituciones nuevas el permiso llega por DefaultRoles (admin lo recibe por Capabilities.ALL); aquí se concede a las
-- existentes por arquetipo: grades:viewall a MANAGER. Debe coincidir con DefaultRoles / Capabilities.ALL.
INSERT INTO capability(code, component, risk) VALUES ('grades:viewall', 'gradebook', 2);

CREATE TABLE gradebook_category (
  id                uuid PRIMARY KEY,
  tenant_id         uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id         uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  parent_id         uuid REFERENCES gradebook_category(id) ON DELETE CASCADE,
  kind              text NOT NULL CHECK (kind IN ('ROOT', 'BLOCK', 'CATEGORY')),
  name              text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 120),
  method            text NOT NULL DEFAULT 'SUM' CHECK (method IN ('SUM', 'PERCENT')),
  weight            numeric(5,2) CHECK (weight IS NULL OR (weight >= 0 AND weight <= 100)),
  position          int NOT NULL DEFAULT 0,
  starts_on         date,
  ends_on           date,
  template_block_id uuid,
  status            text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
  closed_at         timestamptz,
  closed_by         uuid REFERENCES app_user(id) ON DELETE SET NULL,
  version           bigint NOT NULL DEFAULT 0,
  -- ajuste del curso sobre el esquema de la institución (solo en la raíz; nulo = hereda)
  scale             smallint CHECK (scale IN (10, 100)),
  passing           numeric(5,2) CHECK (passing > 0),
  CHECK (kind = 'ROOT' OR (scale IS NULL AND passing IS NULL)),
  CHECK (scale IS NULL OR passing IS NULL OR passing <= scale),
  CHECK ((kind = 'ROOT') = (parent_id IS NULL)),
  CHECK (starts_on IS NULL OR ends_on IS NULL OR starts_on <= ends_on)
);
CREATE UNIQUE INDEX gradebook_category_root_idx ON gradebook_category(course_id) WHERE kind = 'ROOT';
CREATE INDEX gradebook_category_course_idx ON gradebook_category(course_id, parent_id, position);

CREATE TABLE gradebook_item (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id        uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  category_id      uuid NOT NULL REFERENCES gradebook_category(id) ON DELETE CASCADE,
  source           text NOT NULL CHECK (source IN ('ACTIVITY', 'MANUAL', 'QUALITATIVE')),
  activity_item_id uuid REFERENCES course_item(id) ON DELETE CASCADE,
  name             text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 120),
  max_points       numeric(6,2) CHECK (max_points IS NULL OR (max_points > 0 AND max_points <= 1000)),
  labels           jsonb,
  weight           numeric(5,2) CHECK (weight IS NULL OR (weight >= 0 AND weight <= 100)),
  published        boolean NOT NULL DEFAULT false,
  position         int NOT NULL DEFAULT 0,
  UNIQUE (course_id, activity_item_id),
  CHECK ((source = 'ACTIVITY') = (activity_item_id IS NOT NULL)),
  CHECK (source <> 'MANUAL' OR max_points IS NOT NULL),
  CHECK (source <> 'QUALITATIVE' OR labels IS NOT NULL)
);
CREATE INDEX gradebook_item_category_idx ON gradebook_item(category_id, position);

CREATE TABLE gradebook_cell (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id          uuid REFERENCES gradebook_item(id) ON DELETE CASCADE,
  activity_item_id uuid REFERENCES course_item(id) ON DELETE CASCADE,
  course_id        uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  user_id          uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  points           numeric(6,2) CHECK (points IS NULL OR points >= 0),
  label            text CHECK (label IS NULL OR char_length(label) <= 40),
  exempt           boolean NOT NULL DEFAULT false,
  exempt_reason    text CHECK (exempt_reason IS NULL OR char_length(exempt_reason) BETWEEN 1 AND 500),
  updated_by       uuid REFERENCES app_user(id) ON DELETE SET NULL,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  version          bigint NOT NULL DEFAULT 0,
  CHECK ((item_id IS NULL) <> (activity_item_id IS NULL)),
  CHECK (NOT exempt OR exempt_reason IS NOT NULL)
);
CREATE UNIQUE INDEX gradebook_cell_item_idx ON gradebook_cell(item_id, user_id) WHERE item_id IS NOT NULL;
CREATE UNIQUE INDEX gradebook_cell_activity_idx ON gradebook_cell(activity_item_id, user_id) WHERE activity_item_id IS NOT NULL;
CREATE INDEX gradebook_cell_course_user_idx ON gradebook_cell(course_id, user_id);

-- Solo crece: cada cambio de una celda (manual, importación, exoneración, reapertura, nota de tarea) deja antes y después.
CREATE TABLE gradebook_cell_history (
  id        uuid PRIMARY KEY,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  user_id   uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  ref       uuid NOT NULL,
  before    jsonb,
  after     jsonb,
  reason    text CHECK (reason IS NULL OR char_length(reason) <= 500),
  actor_id  uuid REFERENCES app_user(id) ON DELETE SET NULL,
  -- origen del cambio: GRID (edición en la grilla), IMPORT (CSV), CLOSE y REOPEN (cierre/reapertura de bloque), EXEMPT
  -- (exoneración), ACTIVITY (nota de una tarea), SYSTEM (recálculos y migraciones)
  source    text NOT NULL CHECK (source IN ('GRID', 'IMPORT', 'CLOSE', 'REOPEN', 'EXEMPT', 'ACTIVITY', 'SYSTEM')),
  at        timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX gradebook_cell_history_user_idx ON gradebook_cell_history(course_id, user_id, at);
CREATE INDEX gradebook_cell_history_ref_idx ON gradebook_cell_history(ref, at);

CREATE TABLE gradebook_snapshot (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  category_id uuid NOT NULL REFERENCES gradebook_category(id) ON DELETE CASCADE,
  user_id     uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  cells       jsonb NOT NULL,
  totals      jsonb NOT NULL,
  taken_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX gradebook_snapshot_category_idx ON gradebook_snapshot(category_id, user_id, taken_at);

-- Una por institución.
CREATE TABLE gradebook_template (
  tenant_id  uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  payload    jsonb NOT NULL,
  editable   boolean NOT NULL DEFAULT true,
  updated_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE gradebook_category ENABLE ROW LEVEL SECURITY;
ALTER TABLE gradebook_category FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON gradebook_category
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE gradebook_item ENABLE ROW LEVEL SECURITY;
ALTER TABLE gradebook_item FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON gradebook_item
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE gradebook_cell ENABLE ROW LEVEL SECURITY;
ALTER TABLE gradebook_cell FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON gradebook_cell
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE gradebook_cell_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE gradebook_cell_history FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON gradebook_cell_history
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE gradebook_snapshot ENABLE ROW LEVEL SECURITY;
ALTER TABLE gradebook_snapshot FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON gradebook_snapshot
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE gradebook_template ENABLE ROW LEVEL SECURITY;
ALTER TABLE gradebook_template FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON gradebook_template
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
    FOR r IN SELECT id FROM role WHERE tenant_id = t.id AND archetype = 'MANAGER' LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r.id, 'grades:viewall', sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
