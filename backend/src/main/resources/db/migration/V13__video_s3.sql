-- Vídeo en S3 por defecto y Bunny Stream solo con permiso (spec docs/superpowers/specs/2026-10-08-video-s3-por-defecto-diseno.md, ADR-0028).
-- Sin GRANT: el rol de runtime recibe DML por las default privileges de init (como V9, V11 y V12). No hay tablas nuevas.

-- ---------------------------------------------------------------- vídeos subidos directamente a S3/R2
ALTER TABLE media_video DROP CONSTRAINT media_video_provider_check;
ALTER TABLE media_video ADD CONSTRAINT media_video_provider_check CHECK (provider IN ('BUNNY','YOUTUBE','S3'));
-- El objeto vive en un asset COURSE_VIDEO; borrar el asset exige borrar antes el vídeo (NO ACTION). external_id = id del asset.
ALTER TABLE media_video ADD COLUMN asset_id uuid REFERENCES asset(id) ON DELETE NO ACTION;
ALTER TABLE media_video ADD CONSTRAINT media_video_asset_ck CHECK ((provider = 'S3') = (asset_id IS NOT NULL));
CREATE UNIQUE INDEX media_video_asset_uq ON media_video(asset_id) WHERE asset_id IS NOT NULL;
-- Subidas a S3 nunca completadas (limpieza a las 24 h).
CREATE INDEX media_video_s3_pending_idx ON media_video(created_at) WHERE provider = 'S3' AND status = 'CREATED';

-- ---------------------------------------------------------------- propósito de los objetos de vídeo
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO'));

-- ---------------------------------------------------------------- permiso de Bunny por institución (lo cambia solo el superadmin)
ALTER TABLE tenant_quota ADD COLUMN bunny_enabled boolean NOT NULL DEFAULT false;
