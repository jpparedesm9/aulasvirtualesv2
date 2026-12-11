-- compat: breaking
-- Removes Bunny Stream (spec docs/superpowers/specs/2026-12-11-retirar-bunny-diseno.md). IRREVERSIBLE: every Bunny video is deleted
-- together with its course items (and what hangs from them: progress, video comments). The files stay in the Bunny account until it is
-- closed. Going back means restoring the dump taken before the deploy.

-- ---------------------------------------------------------------- 1. data, institution by institution
-- These tables have FORCE ROW LEVEL SECURITY and in production Flyway runs as an owner that is not a superuser: without
-- app.tenant_id a DELETE or UPDATE would not see a single row. Same loop as V40 and V58.
DO $$
DECLARE
  t record;
  sections uuid[];
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);

    SELECT coalesce(array_agg(DISTINCT i.section_id), '{}') INTO sections
      FROM course_item i JOIN media_video v ON v.id = i.video_id
     WHERE i.tenant_id = t.id AND v.tenant_id = t.id AND v.provider = 'BUNNY';

    -- The comment space of a video hangs from the course, not from the item: deleting the item only drops its forum_video row.
    -- Its topics and posts fall by cascade from the space.
    DELETE FROM forum_space s
     USING forum_video f, course_item i, media_video v
     WHERE s.tenant_id = t.id AND f.space_id = s.id AND i.id = f.item_id AND v.id = i.video_id AND v.provider = 'BUNNY';

    -- item_progress, forum_video and gradebook rows fall by cascade; event_recording.published_item_id becomes NULL.
    DELETE FROM course_item i
     USING media_video v
     WHERE i.tenant_id = t.id AND v.id = i.video_id AND v.provider = 'BUNNY';

    -- Positions stay consecutive, as when an item is deleted from the application (the unique constraint is deferred).
    UPDATE course_item c SET position = o.position
      FROM (SELECT id, row_number() OVER (PARTITION BY section_id ORDER BY position, id) - 1 AS position
              FROM course_item WHERE tenant_id = t.id AND section_id = ANY (sections)) o
     WHERE c.id = o.id AND c.position <> o.position;

    DELETE FROM media_video WHERE tenant_id = t.id AND provider = 'BUNNY';

    -- NULL = the platform's default destination
    UPDATE tenant_quota SET video_provider = NULL, updated_at = now() WHERE tenant_id = t.id AND video_provider = 'BUNNY';
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
-- Runs the deferred position checks now: ALTER TABLE refuses to run with pending trigger events.
SET CONSTRAINTS ALL IMMEDIATE;

-- ---------------------------------------------------------------- 2. remote deletion queue (global, without RLS)
DELETE FROM media_remote_deletion WHERE provider = 'BUNNY';
ALTER TABLE media_remote_deletion ALTER COLUMN provider DROP DEFAULT;
ALTER TABLE media_remote_deletion DROP CONSTRAINT media_remote_deletion_provider_check;
ALTER TABLE media_remote_deletion ADD CONSTRAINT media_remote_deletion_provider_check CHECK (provider IN ('VIDEO_SERVICE'));

-- ---------------------------------------------------------------- 3. destination of each institution
-- Adding a CHECK validates every row regardless of RLS: if the loop had missed any, the migration would fail here.
ALTER TABLE tenant_quota DROP CONSTRAINT tenant_quota_video_provider_check;
ALTER TABLE tenant_quota ADD CONSTRAINT tenant_quota_video_provider_check CHECK (video_provider IN ('S3','VIDEO_SERVICE'));

-- ---------------------------------------------------------------- 4. schema that only Bunny used
-- The definer_lookup policy on media_video stays: media_video_tenant_by_provider (video service webhook) needs it.
DROP TABLE media_collection;
DROP FUNCTION media_video_tenant(text);
DROP INDEX media_video_stale_upload_idx;
DROP INDEX media_video_bunny_uq;
ALTER TABLE media_video DROP CONSTRAINT media_video_provider_check;
ALTER TABLE media_video ADD CONSTRAINT media_video_provider_check CHECK (provider IN ('YOUTUBE','S3','VIDEO_SERVICE'));

-- ---------------------------------------------------------------- 5. platform settings (library id and keys)
DELETE FROM platform_setting WHERE key LIKE 'media.bunny.%';
