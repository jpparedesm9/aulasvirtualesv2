CREATE EXTENSION IF NOT EXISTS ltree;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Tenant actual fijado por la aplicación en la conexión: SELECT set_config('app.tenant_id', '<uuid>', false)
CREATE OR REPLACE FUNCTION app_current_tenant() RETURNS uuid
LANGUAGE sql STABLE AS $$
  SELECT NULLIF(current_setting('app.tenant_id', true), '')::uuid
$$;

CREATE TABLE tenant (
  id                uuid PRIMARY KEY,
  slug              text NOT NULL UNIQUE,
  name              text NOT NULL,
  status            text NOT NULL CHECK (status IN ('PENDING','ACTIVE','SUSPENDED')),
  default_locale    text NOT NULL DEFAULT 'es',
  supported_locales text[] NOT NULL DEFAULT ARRAY['es','en'],
  settings          jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT tenant_slug_format CHECK (slug ~ '^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])?$'),
  -- el UUID cero es TenantContext.PLATFORM: ningún tenant real puede usarlo
  CONSTRAINT tenant_id_not_zero CHECK (id <> '00000000-0000-0000-0000-000000000000')
);

CREATE TABLE tenant_domain (
  id                  uuid PRIMARY KEY,
  tenant_id           uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  hostname            text NOT NULL UNIQUE,
  kind                text NOT NULL CHECK (kind IN ('SUBDOMAIN','CUSTOM')),
  is_primary          boolean NOT NULL DEFAULT false,
  verification_status text NOT NULL CHECK (verification_status IN ('PENDING','VERIFIED','FAILED')),
  verification_token  text,
  verified_at         timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT tenant_domain_lowercase CHECK (hostname = lower(hostname))
);
CREATE UNIQUE INDEX tenant_domain_one_primary ON tenant_domain(tenant_id) WHERE is_primary;
CREATE INDEX tenant_domain_tenant_idx ON tenant_domain(tenant_id);

CREATE TABLE platform_user (
  id            uuid PRIMARY KEY,
  email         text NOT NULL,
  password_hash text NOT NULL,
  active        boolean NOT NULL DEFAULT true,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX platform_user_email_idx ON platform_user(lower(email));
