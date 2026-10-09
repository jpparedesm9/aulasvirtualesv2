-- Portada editable de la institución y modo mantenimiento (módulo site).

-- ---------------------------------------------------------------- capabilities
INSERT INTO capability(code, component, risk) VALUES
  ('tenant:site:manage','site',1),
  ('tenant:maintenance:manage','site',2),
  ('tenant:maintenance:bypass','site',2);

-- ---------------------------------------------------------------- propósito de asset SITE_IMAGE (imágenes de la portada)
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE'));

-- ---------------------------------------------------------------- portada: borrador + publicada (una fila por institución)
CREATE TABLE site_home (
  tenant_id         uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  draft             jsonb NOT NULL,
  published         jsonb,
  draft_version     int NOT NULL DEFAULT 1,
  published_version int NOT NULL DEFAULT 0,
  show_to_signed_in boolean NOT NULL DEFAULT false,
  published_at      timestamptz,
  published_by      uuid REFERENCES app_user(id) ON DELETE SET NULL,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid REFERENCES app_user(id) ON DELETE SET NULL
);
ALTER TABLE site_home ENABLE ROW LEVEL SECURITY;
ALTER TABLE site_home FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON site_home
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Historial de publicaciones (se conservan las últimas 20 por institución).
CREATE TABLE site_home_revision (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  version    int NOT NULL,
  content    jsonb NOT NULL,
  note       text,
  created_at timestamptz NOT NULL DEFAULT now(),
  created_by uuid REFERENCES app_user(id) ON DELETE SET NULL
);
CREATE INDEX site_home_revision_tenant_idx ON site_home_revision(tenant_id, created_at DESC, id DESC);
ALTER TABLE site_home_revision ENABLE ROW LEVEL SECURITY;
ALTER TABLE site_home_revision FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON site_home_revision
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- mantenimiento
CREATE TABLE site_maintenance (
  tenant_id             uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  enabled               boolean NOT NULL DEFAULT false,
  title                 jsonb,
  message               jsonb,
  starts_at             timestamptz,
  ends_at               timestamptz,
  show_ends_at          boolean NOT NULL DEFAULT false,
  platform_hold         boolean NOT NULL DEFAULT false,
  platform_hold_message text,
  updated_at            timestamptz NOT NULL DEFAULT now(),
  updated_by            uuid REFERENCES app_user(id) ON DELETE SET NULL,
  CONSTRAINT site_maintenance_window_ck CHECK (ends_at IS NULL OR starts_at IS NULL OR ends_at > starts_at)
);
ALTER TABLE site_maintenance ENABLE ROW LEVEL SECURITY;
ALTER TABLE site_maintenance FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON site_maintenance
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- instituciones existentes: capabilities para el rol MANAGER
-- Las migraciones corren con el rol dueño, que en producción es SUPERUSER y por tanto NO está sujeto a la RLS:
-- cada consulta filtra explícitamente por tenant_id (set_config solo cubre el caso de un dueño sin privilegios).
DO $$
DECLARE
  t record;
  sys bigint;
  r_admin uuid;
  cap text;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    SELECT id INTO sys FROM scope_node WHERE tenant_id = t.id AND level = 10 ORDER BY id LIMIT 1;
    IF sys IS NULL THEN CONTINUE; END IF;
    SELECT id INTO r_admin FROM role WHERE tenant_id = t.id AND archetype = 'MANAGER' ORDER BY sort_order, id LIMIT 1;
    IF r_admin IS NOT NULL THEN
      FOREACH cap IN ARRAY ARRAY['tenant:site:manage','tenant:maintenance:manage','tenant:maintenance:bypass'] LOOP
        INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
        VALUES (gen_random_uuid(), t.id, r_admin, cap, sys, 1) ON CONFLICT DO NOTHING;
      END LOOP;
    END IF;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
