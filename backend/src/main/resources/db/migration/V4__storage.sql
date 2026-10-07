CREATE TABLE asset (
  id                uuid PRIMARY KEY,
  tenant_id         uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  storage_key       text NOT NULL UNIQUE,
  content_type      text NOT NULL,
  size_bytes        bigint NOT NULL CHECK (size_bytes >= 0),
  etag              text,
  original_filename text NOT NULL,
  visibility        text NOT NULL CHECK (visibility IN ('PUBLIC','PRIVATE')),
  status            text NOT NULL CHECK (status IN ('PENDING','READY','REJECTED')),
  owner_user_id     uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at        timestamptz NOT NULL DEFAULT now(),
  completed_at      timestamptz
);
CREATE INDEX asset_tenant_idx ON asset(tenant_id);
ALTER TABLE asset ENABLE ROW LEVEL SECURITY;
ALTER TABLE asset FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON asset
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
