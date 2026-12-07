-- compat: additive
-- Nexora as a second meeting provider next to RealtimeKit (spec docs/superpowers/specs/2026-12-06-reuniones-con-nexora-diseno.md §4.1).
-- Additive. No GRANT: the runtime role gets privileges through default privileges, as in V9+.

-- ---------------------------------------------------------------- 1. provider and Nexora meeting reference on the event
-- For a NEXORA event, meeting_id holds the event's own id and meeting_ref holds Nexora's own "mtg_..." id.
ALTER TABLE event DROP CONSTRAINT event_meeting_provider_check;
ALTER TABLE event ADD CONSTRAINT event_meeting_provider_check
  CHECK (meeting_provider IS NULL OR meeting_provider IN ('REALTIMEKIT', 'NEXORA'));
ALTER TABLE event ADD COLUMN meeting_ref text;
ALTER TABLE event ADD CONSTRAINT event_meeting_ref_ck
  CHECK (meeting_ref IS NULL OR meeting_provider IS NOT DISTINCT FROM 'NEXORA');
CREATE UNIQUE INDEX event_meeting_ref_uq ON event(meeting_ref) WHERE meeting_ref IS NOT NULL;
-- When the sweep last asked Nexora for the sessions of the event's current meeting after its window closed (NULL = not yet). It does
-- not depend on the webhooks: every Nexora meeting is reconciled once, so minutes are metered even if no notice ever arrived.
ALTER TABLE event ADD COLUMN meeting_reconciled_at timestamptz;

-- ---------------------------------------------------------------- 2. provider chosen per tenant (NULL = platform default)
ALTER TABLE tenant_quota ADD COLUMN meetings_provider text
  CHECK (meetings_provider IS NULL OR meetings_provider IN ('REALTIMEKIT', 'NEXORA'));

-- ---------------------------------------------------------------- 3. metered Nexora sessions (one row per session, so a repeated notice never bills twice)
-- The row outlives its event (SET NULL): a late notice for a deleted event must still find its session already billed. A session of
-- an event that no longer exists is stored with event_id NULL.
CREATE TABLE event_meeting_session (
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  session_id text PRIMARY KEY,
  event_id   uuid REFERENCES event(id) ON DELETE SET NULL,
  minutes    int NOT NULL CHECK (minutes >= 0),
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX event_meeting_session_event_idx ON event_meeting_session(tenant_id, event_id);

ALTER TABLE event_meeting_session ENABLE ROW LEVEL SECURITY;
ALTER TABLE event_meeting_session FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event_meeting_session
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
