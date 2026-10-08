-- Material de curso, fase 1 (spec docs/superpowers/specs/2026-10-07-material-de-curso-y-bunny-diseno.md §4).
-- Secciones e ítems del curso, vídeos (YouTube; Bunny en la fase 2, ya admitido por el esquema) y cuotas por institución.
-- Mismo patrón que V9: tenant_id + RLS forzada + política tenant_isolation. El rol de runtime (aulas_app) recibe
-- SELECT/INSERT/UPDATE/DELETE por las default privileges de init (infra/postgres/init*/01-app-role.*): no hay GRANT explícito.

-- ---------------------------------------------------------------- archivos: propósito del asset
ALTER TABLE asset ADD COLUMN purpose text NOT NULL DEFAULT 'BRANDING';
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check CHECK (purpose IN ('BRANDING','COURSE_MATERIAL'));
CREATE INDEX asset_purpose_status_idx ON asset(tenant_id, purpose, status);

-- ---------------------------------------------------------------- vídeos
CREATE TABLE media_video (
  id                  uuid PRIMARY KEY,
  tenant_id           uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  provider            text NOT NULL CHECK (provider IN ('BUNNY','YOUTUBE')),
  external_id         text NOT NULL,
  title               text NOT NULL CHECK (length(title) BETWEEN 1 AND 255),
  status              text NOT NULL CHECK (status IN ('CREATED','UPLOADING','PROCESSING','READY','FAILED')),
  encode_progress     int NOT NULL DEFAULT 0 CHECK (encode_progress BETWEEN 0 AND 100),
  duration_seconds    int CHECK (duration_seconds IS NULL OR duration_seconds >= 0),
  size_bytes          bigint CHECK (size_bytes IS NULL OR size_bytes >= 0),          -- storageSize real de Bunny (fase 2)
  thumbnail_url       text,
  declared_size_bytes bigint CHECK (declared_size_bytes IS NULL OR declared_size_bytes >= 0), -- reserva de cuota (fase 2)
  error               text,
  created_by          uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT media_video_youtube_id_ck CHECK (provider <> 'YOUTUBE' OR external_id ~ '^[A-Za-z0-9_-]{11}$')
);
-- El GUID de Bunny identifica un vídeo en toda la plataforma; un mismo vídeo de YouTube puede insertarse en varios cursos e instituciones.
CREATE UNIQUE INDEX media_video_bunny_uq ON media_video(external_id) WHERE provider = 'BUNNY';
CREATE INDEX media_video_pending_idx ON media_video(updated_at) WHERE status IN ('CREATED','UPLOADING','PROCESSING');
ALTER TABLE media_video ENABLE ROW LEVEL SECURITY;
ALTER TABLE media_video FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON media_video
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- secciones
CREATE TABLE course_section (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id  uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  title      text NOT NULL CHECK (length(title) BETWEEN 1 AND 255),
  summary    text NOT NULL DEFAULT '',
  position   int NOT NULL CHECK (position >= 0),
  status     text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED','SCHEDULED')),
  publish_at timestamptz,   -- PUBLISHED: fecha de publicación; SCHEDULED: fecha programada; DRAFT: nula
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT course_section_publication_ck CHECK ((status = 'DRAFT') = (publish_at IS NULL)),
  CONSTRAINT course_section_course_uq UNIQUE (id, course_id),
  -- diferible: reordenar renumera varias filas en una transacción
  CONSTRAINT course_section_position_uq UNIQUE (course_id, position) DEFERRABLE INITIALLY DEFERRED
);
CREATE INDEX course_section_due_idx ON course_section(publish_at) WHERE status = 'SCHEDULED';
ALTER TABLE course_section ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_section FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_section
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- ítems (columnas tipadas por caso, no JSON libre)
CREATE TABLE course_item (
  id                 uuid PRIMARY KEY,
  tenant_id          uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id          uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  section_id         uuid NOT NULL,
  kind               text NOT NULL CHECK (kind IN ('PAGE','FILE','LINK','VIDEO')),
  title              text NOT NULL CHECK (length(title) BETWEEN 1 AND 255),
  position           int NOT NULL CHECK (position >= 0),
  status             text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED','SCHEDULED')),
  publish_at         timestamptz,
  publish_when_ready boolean NOT NULL DEFAULT false,                 -- solo vídeo (fase 2)
  page_html          text,                                           -- PAGE: HTML ya sanitizado (fase 3)
  page_doc           jsonb,                                          -- PAGE: documento del editor (fase 3)
  asset_id           uuid REFERENCES asset(id) ON DELETE NO ACTION,   -- FILE
  link_url           text CHECK (link_url IS NULL OR length(link_url) <= 2048), -- LINK
  video_id           uuid REFERENCES media_video(id) ON DELETE NO ACTION,        -- VIDEO
  created_by         uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT course_item_section_fk FOREIGN KEY (section_id, course_id) REFERENCES course_section(id, course_id) ON DELETE CASCADE,
  CONSTRAINT course_item_publication_ck CHECK ((status = 'DRAFT') = (publish_at IS NULL)),
  CONSTRAINT course_item_kind_ck CHECK (
    (kind = 'PAGE'  AND page_html IS NOT NULL AND page_doc IS NOT NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL) OR
    (kind = 'FILE'  AND asset_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND link_url IS NULL AND video_id IS NULL) OR
    (kind = 'LINK'  AND link_url IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND video_id IS NULL) OR
    (kind = 'VIDEO' AND video_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL)),
  CONSTRAINT course_item_when_ready_ck CHECK (NOT publish_when_ready OR kind = 'VIDEO'),
  CONSTRAINT course_item_position_uq UNIQUE (section_id, position) DEFERRABLE INITIALLY DEFERRED
);
CREATE INDEX course_item_course_idx ON course_item(course_id);
CREATE INDEX course_item_due_idx ON course_item(publish_at) WHERE status = 'SCHEDULED';
CREATE UNIQUE INDEX course_item_asset_uq ON course_item(asset_id) WHERE asset_id IS NOT NULL;
CREATE INDEX course_item_video_idx ON course_item(video_id) WHERE video_id IS NOT NULL;
ALTER TABLE course_item ENABLE ROW LEVEL SECURITY;
ALTER TABLE course_item FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON course_item
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- cuotas por institución (NULL = valor por defecto de plataforma)
CREATE TABLE tenant_quota (
  tenant_id         uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  video_bytes_limit bigint CHECK (video_bytes_limit IS NULL OR video_bytes_limit >= 0),
  file_bytes_limit  bigint CHECK (file_bytes_limit IS NULL OR file_bytes_limit >= 0),
  max_video_bytes   bigint CHECK (max_video_bytes IS NULL OR max_video_bytes > 0),
  max_file_bytes    bigint CHECK (max_file_bytes IS NULL OR max_file_bytes > 0),
  updated_at        timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE tenant_quota ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_quota FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_quota
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
