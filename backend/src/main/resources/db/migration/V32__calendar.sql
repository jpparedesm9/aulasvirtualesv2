-- Calendario de eventos, fase 1 (spec 2026-10-15-calendario-de-eventos).
-- Tabla con RLS (sin GRANT: default privileges, como V9+). starts_at es el instante absoluto; timezone, la zona IANA en que se creó.
CREATE TABLE event (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id        uuid REFERENCES course(id) ON DELETE CASCADE,        -- NULL: evento de toda la institución
  title            text NOT NULL CHECK (char_length(title) BETWEEN 1 AND 200),
  description      text NOT NULL DEFAULT '' CHECK (char_length(description) <= 5000),
  starts_at        timestamptz NOT NULL,
  duration_minutes integer NOT NULL CHECK (duration_minutes BETWEEN 30 AND 1440),
  timezone         text NOT NULL CHECK (char_length(timezone) BETWEEN 1 AND 64),
  location_kind    text NOT NULL CHECK (location_kind IN ('ONLINE', 'IN_PERSON')),
  location_url     text CHECK (location_url IS NULL OR char_length(location_url) <= 512),
  location_address text CHECK (location_address IS NULL OR char_length(location_address) <= 300),
  cover_asset_id   uuid REFERENCES asset(id) ON DELETE SET NULL,
  created_by       uuid NOT NULL,                                       -- app_user (sin FK: mismo criterio que withdrawal.requested_by)
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  sequence         integer NOT NULL DEFAULT 0,                          -- SEQUENCE del ICS: sube con cada cambio visible
  reminder_sent_at timestamptz,
  CONSTRAINT event_location_ck CHECK (
    (location_kind = 'ONLINE' AND location_url IS NOT NULL AND location_address IS NULL) OR
    (location_kind = 'IN_PERSON' AND location_address IS NOT NULL AND location_url IS NULL))
);
CREATE INDEX event_tenant_starts_idx ON event (tenant_id, starts_at);
CREATE INDEX event_course_starts_idx ON event (tenant_id, course_id, starts_at);
CREATE INDEX event_reminder_idx ON event (starts_at) WHERE reminder_sent_at IS NULL;

ALTER TABLE event ENABLE ROW LEVEL SECURITY;
ALTER TABLE event FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- propósito de asset EVENT_COVER (portada pública del evento)
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check
  CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE','FORUM_ATTACHMENT','ASSIGNMENT_SUBMISSION','EVENT_COVER'));

-- ---------------------------------------------------------------- capability event:manage (eventos de toda la institución)
-- Rol MANAGER de cada institución existente (en las nuevas llega por DefaultRoles, que usa Capabilities.ALL).
INSERT INTO capability(code, component, risk) VALUES ('event:manage', 'calendar', 2);

-- Mismo bloque que V27/V31: las migraciones corren con el dueño, por eso cada consulta filtra por tenant_id.
DO $$
DECLARE
  t record;
  sys bigint;
  r record;
BEGIN
  FOR t IN SELECT id FROM tenant LOOP
    PERFORM set_config('app.tenant_id', t.id::text, true);
    SELECT id INTO sys FROM scope_node WHERE tenant_id = t.id AND level = 10 ORDER BY id LIMIT 1;
    IF sys IS NULL THEN CONTINUE; END IF;
    FOR r IN SELECT id FROM role WHERE tenant_id = t.id AND archetype = 'MANAGER' LOOP
      INSERT INTO role_capability(id, tenant_id, role_id, capability_code, node_id, permission)
      VALUES (gen_random_uuid(), t.id, r.id, 'event:manage', sys, 1) ON CONFLICT DO NOTHING;
    END LOOP;
  END LOOP;
  PERFORM set_config('app.tenant_id', '', true);
END
$$;
