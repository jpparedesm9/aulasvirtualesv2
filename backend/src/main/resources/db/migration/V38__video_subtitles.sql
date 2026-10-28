-- Idiomas de subtítulos y storyboard de un vídeo del servicio (spec docs/superpowers/specs/2026-10-28-video-subtitulos-sdk-0.2.0-diseno.md, decisión 1).
-- Aditiva, sin backfill: se rellenan cuando AV relee el vídeo (webhooks video.ready / video.analysis_ready, sondeo). media_video ya tiene su
-- RLS (V12); las columnas nuevas no cambian políticas. Un backend anterior ignora las columnas: la reversión no necesita volcado.
ALTER TABLE media_video
  ADD COLUMN subtitle_languages text    NOT NULL DEFAULT '',   -- códigos separados por coma, en orden de llegada
  ADD COLUMN storyboard         boolean NOT NULL DEFAULT false;
