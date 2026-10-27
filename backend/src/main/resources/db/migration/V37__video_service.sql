-- Proveedor de vídeo propio VIDEO_SERVICE (spec docs/superpowers/specs/2026-10-27-proveedor-video-service-diseno.md §4).
-- Aditiva salvo la sustitución de tenant_quota.bunny_enabled por video_provider. Un backend anterior no puede leer filas con
-- provider='VIDEO_SERVICE' (enum): la reversión es restaurar el volcado (igual que V13).

-- ---------------------------------------------------------------- 1. proveedor
ALTER TABLE media_video DROP CONSTRAINT media_video_provider_check;
ALTER TABLE media_video ADD CONSTRAINT media_video_provider_check CHECK (provider IN ('BUNNY','YOUTUBE','S3','VIDEO_SERVICE'));
CREATE UNIQUE INDEX media_video_video_service_uq ON media_video(external_id) WHERE provider = 'VIDEO_SERVICE';
CREATE INDEX media_video_video_service_pending_idx ON media_video(created_at)
  WHERE provider = 'VIDEO_SERVICE' AND status IN ('CREATED','UPLOADING','PROCESSING');
-- media_video_asset_ck ((provider='S3') = (asset_id IS NOT NULL)) ya obliga asset_id NULL para VIDEO_SERVICE: correcto.

-- ---------------------------------------------------------------- 2. subida y análisis en la fila del vídeo
ALTER TABLE media_video
  ADD COLUMN upload_expires_at timestamptz,
  ADD COLUMN analysis_status   text NOT NULL DEFAULT 'none' CHECK (analysis_status IN ('none','queued','running','ready','failed')),
  ADD COLUMN analysis_arev     integer CHECK (analysis_arev IS NULL OR analysis_arev >= 1),
  ADD COLUMN analysis_error    text CHECK (analysis_error IS NULL OR length(analysis_error) <= 64),
  ADD COLUMN analysis_ingest_failures integer NOT NULL DEFAULT 0 CHECK (analysis_ingest_failures >= 0);
CREATE INDEX media_video_analysis_pending_idx ON media_video(updated_at)
  WHERE provider = 'VIDEO_SERVICE' AND analysis_status IN ('queued','running','ready');

-- ---------------------------------------------------------------- 3. búsqueda del tenant para el webhook
-- SECURITY DEFINER; la política definer_lookup de V12 ya cubre media_video.
CREATE OR REPLACE FUNCTION media_video_tenant_by_provider(p_provider text, p_external_id text) RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
  SELECT tenant_id FROM public.media_video WHERE provider = p_provider AND external_id = p_external_id LIMIT 1
$$;
-- Sin GRANT ni REVOKE, exactamente como media_video_tenant(text) en V12: el rol de runtime recibe EXECUTE por las default privileges.

-- ---------------------------------------------------------------- 4. destino por institución
ALTER TABLE tenant_quota ADD COLUMN video_provider text CHECK (video_provider IN ('S3','BUNNY','VIDEO_SERVICE'));
UPDATE tenant_quota SET video_provider = 'BUNNY' WHERE bunny_enabled;
ALTER TABLE tenant_quota DROP COLUMN bunny_enabled;

-- ---------------------------------------------------------------- 5. cola de borrados remotos: proveedor
ALTER TABLE media_remote_deletion ADD COLUMN provider text NOT NULL DEFAULT 'BUNNY' CHECK (provider IN ('BUNNY','VIDEO_SERVICE'));
-- Para VIDEO_SERVICE, library_id = project_id (prj_…): la UNIQUE(library_id, external_id) existente sigue valiendo.

-- ---------------------------------------------------------------- 6. conocimiento del vídeo (RLS forzada, como V22)
CREATE TABLE media_video_knowledge (
  video_id        uuid PRIMARY KEY REFERENCES media_video(id) ON DELETE CASCADE,
  tenant_id       uuid NOT NULL,
  analysis_id     text NOT NULL,
  arev            integer NOT NULL CHECK (arev >= 1),
  language        text,
  output_language text NOT NULL,
  duration_sec    numeric(10,3) NOT NULL CHECK (duration_sec > 0),
  summary         jsonb NOT NULL,
  chapters        jsonb NOT NULL,
  concepts        jsonb NOT NULL,
  highlights      jsonb NOT NULL,
  questions       jsonb NOT NULL,
  transcript      jsonb NOT NULL,
  markdown        text,
  inputs          jsonb,
  received_at     timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE media_video_chunk (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL,
  video_id   uuid NOT NULL REFERENCES media_video(id) ON DELETE CASCADE,
  arev       integer NOT NULL CHECK (arev >= 1),
  chunk_id   text NOT NULL,
  kind       text NOT NULL CHECK (kind IN ('transcript','visual','chapter','summary','concept')),
  chapter    integer,
  start_sec  numeric(10,3) NOT NULL,
  end_sec    numeric(10,3) NOT NULL,
  text       text NOT NULL,
  lang       text,
  text_hash  bytea NOT NULL,
  CONSTRAINT media_video_chunk_range_ck CHECK (start_sec < end_sec),
  CONSTRAINT media_video_chunk_uq UNIQUE (video_id, chunk_id)
);
CREATE INDEX media_video_chunk_video_idx ON media_video_chunk(video_id, start_sec);
CREATE TABLE media_video_chunk_embedding (
  chunk_id    uuid PRIMARY KEY REFERENCES media_video_chunk(id) ON DELETE CASCADE,
  tenant_id   uuid NOT NULL,
  video_id    uuid NOT NULL REFERENCES media_video(id) ON DELETE CASCADE,
  model_id    text NOT NULL,
  dimensions  integer NOT NULL CHECK (dimensions > 0),
  vector      real[] NOT NULL,
  norm        real NOT NULL CHECK (norm > 0),
  text_hash   bytea NOT NULL,
  embedded_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT media_video_chunk_embedding_dims_ck CHECK (cardinality(vector) = dimensions)
);
CREATE INDEX media_video_chunk_embedding_video_idx ON media_video_chunk_embedding(video_id, model_id);

-- RLS en las tres tablas, idéntica a forum_post_embedding (V22)
ALTER TABLE media_video_knowledge ENABLE ROW LEVEL SECURITY;
ALTER TABLE media_video_knowledge FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON media_video_knowledge
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE media_video_chunk ENABLE ROW LEVEL SECURITY;
ALTER TABLE media_video_chunk FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON media_video_chunk
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
ALTER TABLE media_video_chunk_embedding ENABLE ROW LEVEL SECURITY;
ALTER TABLE media_video_chunk_embedding FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON media_video_chunk_embedding
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
