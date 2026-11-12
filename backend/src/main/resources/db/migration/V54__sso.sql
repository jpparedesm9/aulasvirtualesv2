-- compat: additive
-- Frente D: inicio de sesión con Google y Microsoft (OIDC). Tabla nueva de vínculos de identidad (de la institución, RLS forzada,
-- entra en el respaldo) y dos tablas globales y temporales (flujo y pase de un solo uso). Las globales no tienen RLS a propósito:
-- el regreso central del proveedor llega sin institución en contexto y el flujo se busca por el hash del state (como tenant_domain).
-- La configuración por institución vive en tenant_auth_method (V2): ausencia de fila = proveedor deshabilitado.
-- Sin GRANT: default privileges (como V9+). El backend N-1 ignora las tablas nuevas.

-- ---------------------------------------------------------------- vínculo cuenta <-> identidad del proveedor
CREATE TABLE user_external_identity (
  id            uuid PRIMARY KEY,
  tenant_id     uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id       uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  provider      text NOT NULL CHECK (provider IN ('google', 'microsoft')),
  subject       text NOT NULL,          -- Google: sub; Microsoft: tid:oid
  email_at_link text NOT NULL,
  linked_at     timestamptz NOT NULL DEFAULT now(),
  last_used_at  timestamptz,
  CONSTRAINT user_external_identity_subject_uq UNIQUE (tenant_id, provider, subject),
  CONSTRAINT user_external_identity_user_uq UNIQUE (tenant_id, user_id, provider)
);
ALTER TABLE user_external_identity ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_external_identity FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON user_external_identity
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- flujo en curso (10 min), global y sin RLS
CREATE TABLE sso_flow (
  state_hash    text PRIMARY KEY,
  tenant_id     uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  provider      text NOT NULL CHECK (provider IN ('google', 'microsoft')),
  nonce         text NOT NULL,
  code_verifier text NOT NULL,
  return_host   text NOT NULL,
  next_path     text,
  binding_hash  text NOT NULL,
  created_at    timestamptz NOT NULL DEFAULT now(),
  expires_at    timestamptz NOT NULL
);
CREATE INDEX sso_flow_expires_idx ON sso_flow(expires_at);

-- ---------------------------------------------------------------- pase de un solo uso (60 s), global y sin RLS
CREATE TABLE sso_pass (
  pass_hash    text PRIMARY KEY,
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  binding_hash text NOT NULL,
  expires_at   timestamptz NOT NULL,
  used_at      timestamptz
);
CREATE INDEX sso_pass_expires_idx ON sso_pass(expires_at);
