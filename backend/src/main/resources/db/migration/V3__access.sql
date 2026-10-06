CREATE TABLE capability (
  code      text PRIMARY KEY,
  component text NOT NULL,
  risk      smallint NOT NULL DEFAULT 0
);
INSERT INTO capability(code, component, risk) VALUES
  ('tenant:settings:manage','tenancy',2),
  ('tenant:domains:manage','tenancy',2),
  ('tenant:theme:manage','theming',1),
  ('users:view','identity',1),
  ('users:manage','identity',2),
  ('roles:manage','access',3),
  ('assets:upload','storage',1);

CREATE TABLE scope_node (
  id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  level     smallint NOT NULL,                 -- 10 SYSTEM, 40 CATEGORY, 50 COURSE, 70 MODULE (futuro)
  ref_id    uuid,
  path      ltree NOT NULL,
  version   bigint NOT NULL DEFAULT 0,
  UNIQUE (tenant_id, level, ref_id)
);
CREATE INDEX scope_node_path_gist ON scope_node USING gist(path);
ALTER TABLE scope_node ENABLE ROW LEVEL SECURITY;
ALTER TABLE scope_node FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON scope_node
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE role (
  id        uuid PRIMARY KEY,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  code      text NOT NULL,
  name      text NOT NULL,
  archetype text CHECK (archetype IS NULL OR archetype IN ('MANAGER','AUTHENTICATED')), -- 'MANAGER' | 'AUTHENTICATED' | NULL
  sort_order int NOT NULL DEFAULT 0,
  UNIQUE (tenant_id, code)
);
CREATE UNIQUE INDEX role_one_authenticated ON role(tenant_id) WHERE archetype = 'AUTHENTICATED';
ALTER TABLE role ENABLE ROW LEVEL SECURITY;
ALTER TABLE role FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON role
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE role_capability (
  id              uuid PRIMARY KEY,
  tenant_id       uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  role_id         uuid NOT NULL REFERENCES role(id) ON DELETE CASCADE,
  capability_code text NOT NULL REFERENCES capability(code),
  node_id         bigint NOT NULL REFERENCES scope_node(id) ON DELETE CASCADE,
  permission      smallint NOT NULL CHECK (permission IN (1, -1, -1000)),
  UNIQUE (role_id, capability_code, node_id)
);
ALTER TABLE role_capability ENABLE ROW LEVEL SECURITY;
ALTER TABLE role_capability FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON role_capability
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE role_assignment (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id     uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  role_id     uuid NOT NULL REFERENCES role(id) ON DELETE CASCADE,
  node_id     bigint NOT NULL REFERENCES scope_node(id) ON DELETE CASCADE,
  source_type text NOT NULL DEFAULT 'manual',
  source_id   text NOT NULL DEFAULT '',
  created_at  timestamptz NOT NULL DEFAULT now(),
  UNIQUE (user_id, role_id, node_id, source_type, source_id)
);
CREATE INDEX role_assignment_user_idx ON role_assignment(user_id);
ALTER TABLE role_assignment ENABLE ROW LEVEL SECURITY;
ALTER TABLE role_assignment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON role_assignment
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
