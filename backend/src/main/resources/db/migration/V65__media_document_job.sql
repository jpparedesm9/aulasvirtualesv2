-- compat: additive
-- Document conversions through the documents service (spec docs/superpowers/specs/2026-12-04-documentos-conexion-y-ocr-diseno.md §6.3).
-- One row per conversion. Global table without RLS: tenant_id is NULL for the platform console tests and the media module filters by
-- it in every query. It is not part of the institution backups. It never stores secrets nor signed URLs.
-- No GRANT: default privileges (as V9+). additive: new table; the N-1 backend does not know nor read it.
CREATE TABLE media_document_job (
  id             uuid PRIMARY KEY,
  tenant_id      uuid REFERENCES tenant(id) ON DELETE CASCADE,
  reference      varchar(200),
  filename       varchar(255) NOT NULL,
  content_type   varchar(120) NOT NULL,
  size_bytes     bigint NOT NULL,
  ocr            boolean NOT NULL,
  status         varchar(16) NOT NULL CHECK (status IN ('SUBMITTING', 'PROCESSING', 'READY', 'FAILED')),
  remote_id      varchar(64),
  remote_deleted boolean NOT NULL DEFAULT false,
  pages          int,
  scanned_pages  int,
  image_count    int,
  output_bytes   bigint,
  warnings       jsonb,
  error_code     varchar(64),
  error_message  varchar(500),
  storage_prefix varchar(200) NOT NULL,
  failures       int NOT NULL DEFAULT 0,
  next_check_at  timestamptz,
  lease_until    timestamptz,
  lease_token    uuid,
  created_at     timestamptz NOT NULL DEFAULT now(),
  submitted_at   timestamptz,
  finished_at    timestamptz,
  updated_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX media_document_job_due_idx ON media_document_job (next_check_at) WHERE status = 'PROCESSING';
CREATE INDEX media_document_job_tenant_idx ON media_document_job (tenant_id, created_at DESC);
CREATE INDEX media_document_job_remote_idx ON media_document_job (remote_id);
