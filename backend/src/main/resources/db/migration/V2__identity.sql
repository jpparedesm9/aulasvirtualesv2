CREATE TABLE app_user (
  id                   uuid PRIMARY KEY,
  tenant_id            uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  username             text NOT NULL,
  email                text NOT NULL,
  password_hash        text,
  auth_method          text NOT NULL DEFAULT 'LOCAL',
  status               text NOT NULL CHECK (status IN ('PENDING','ACTIVE','SUSPENDED')),
  display_name         text NOT NULL,
  locale               text NOT NULL DEFAULT 'es',
  timezone             text NOT NULL DEFAULT 'UTC',
  failed_login_count   int  NOT NULL DEFAULT 0,
  last_failed_login_at timestamptz,
  locked_until         timestamptz,
  last_login_at        timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX app_user_tenant_email_idx ON app_user(tenant_id, lower(email));
CREATE UNIQUE INDEX app_user_tenant_username_idx ON app_user(tenant_id, username);
ALTER TABLE app_user ENABLE ROW LEVEL SECURITY;
ALTER TABLE app_user FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON app_user
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE refresh_token (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id     uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  token_hash  text NOT NULL UNIQUE,
  family_id   uuid NOT NULL,
  expires_at  timestamptz NOT NULL,
  revoked_at  timestamptz,
  replaced_by uuid,
  user_agent  text,
  ip          text,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX refresh_token_user_idx ON refresh_token(user_id);
CREATE INDEX refresh_token_family_idx ON refresh_token(family_id);
ALTER TABLE refresh_token ENABLE ROW LEVEL SECURITY;
ALTER TABLE refresh_token FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON refresh_token
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE password_reset_token (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  token_hash text NOT NULL UNIQUE,
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE password_reset_token ENABLE ROW LEVEL SECURITY;
ALTER TABLE password_reset_token FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON password_reset_token
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE tenant_auth_method (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  method_code text NOT NULL,
  enabled     boolean NOT NULL DEFAULT true,
  position    int NOT NULL DEFAULT 0,
  config      jsonb NOT NULL DEFAULT '{}'::jsonb,
  UNIQUE (tenant_id, method_code)
);
ALTER TABLE tenant_auth_method ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_auth_method FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_auth_method
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
