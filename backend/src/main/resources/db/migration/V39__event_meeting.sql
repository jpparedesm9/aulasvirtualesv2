-- Reuniones RealtimeKit por evento, grabadas a R2 (spec docs/superpowers/specs/2026-11-03-reuniones-realtimekit-diseno.md §4.1).
-- Aditiva. Sin GRANT: el rol de runtime recibe privilegios por default privileges, como V9+.

-- ---------------------------------------------------------------- 1. reunión en el evento
ALTER TABLE event
  ADD COLUMN meeting_provider text CHECK (meeting_provider IS NULL OR meeting_provider = 'REALTIMEKIT'),
  ADD COLUMN meeting_id uuid,                      -- id de la reunión en RealtimeKit; NULL hasta la primera entrada
  ADD COLUMN meeting_live_since timestamptz;       -- meeting.started → ahora; meeting.ended → NULL
CREATE UNIQUE INDEX event_meeting_id_uq ON event(meeting_id) WHERE meeting_id IS NOT NULL;
-- location_kind='ONLINE' y location_url = URL de la plataforma siguen cumpliendo event_location_ck.

-- ---------------------------------------------------------------- 2. grabaciones
CREATE TABLE event_recording (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id         uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  event_id          uuid NOT NULL REFERENCES event(id) ON DELETE CASCADE,
  rtk_recording_id  uuid NOT NULL UNIQUE,
  rtk_meeting_id    uuid NOT NULL,                 -- reunión que la produjo (puede ya no ser event.meeting_id)
  rtk_session_id    uuid,
  status            text NOT NULL CHECK (status IN ('RECORDING','UPLOADING','IMPORTING','READY','FAILED')),
  error             text CHECK (error IS NULL OR length(error) <= 64),
  asset_id          uuid REFERENCES asset(id) ON DELETE CASCADE,    -- NOT NULL cuando READY (CHECK); borrar el asset borra la fila
  inbox_key         text,                                           -- <path>/<output_file_name> en la bandeja
  size_bytes        bigint CHECK (size_bytes IS NULL OR size_bytes >= 0),
  duration_seconds  integer CHECK (duration_seconds IS NULL OR duration_seconds >= 0),
  started_at        timestamptz,
  stopped_at        timestamptz,
  published_item_id uuid REFERENCES course_item(id) ON DELETE SET NULL,  -- última publicación (informativo)
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT event_recording_ready_ck CHECK (status <> 'READY' OR asset_id IS NOT NULL)
);
CREATE INDEX event_recording_event_idx ON event_recording(tenant_id, event_id, created_at);
CREATE INDEX event_recording_pending_idx ON event_recording(updated_at) WHERE status IN ('RECORDING','UPLOADING','IMPORTING');
CREATE INDEX event_recording_meeting_idx ON event_recording(rtk_meeting_id);

ALTER TABLE event_recording ENABLE ROW LEVEL SECURITY;
ALTER TABLE event_recording FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event_recording
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- 3. tenant de una reunión para el webhook (llega sin host ni tenant)
-- Con FORCE ROW LEVEL SECURITY y un dueño que no es superusuario (producción migra con `aulas`), una función SECURITY DEFINER
-- sigue sujeta a tenant_isolation y no vería filas. Esta política solo la cumple el dueño de la tabla (dentro de la función
-- current_user es el dueño); el rol de runtime nunca la cumple. Mismo patrón que V12 (media_video). Se necesita en las dos tablas.
CREATE POLICY definer_lookup ON event FOR SELECT
  USING (current_user = (SELECT pg_get_userbyid(c.relowner) FROM pg_class c WHERE c.oid = 'public.event'::regclass));
CREATE POLICY definer_lookup ON event_recording FOR SELECT
  USING (current_user = (SELECT pg_get_userbyid(c.relowner) FROM pg_class c WHERE c.oid = 'public.event_recording'::regclass));

-- Primero la reunión vigente del evento; si no, una reunión anterior que ya dejó grabaciones. Solo sale el tenant_id.
CREATE OR REPLACE FUNCTION event_tenant_by_meeting(p_meeting_id uuid) RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS $$
  SELECT tenant_id FROM public.event WHERE meeting_id = p_meeting_id
  UNION ALL
  SELECT tenant_id FROM public.event_recording WHERE rtk_meeting_id = p_meeting_id
  LIMIT 1
$$;

-- ---------------------------------------------------------------- 4. interruptor por institución
ALTER TABLE tenant_quota ADD COLUMN meetings_enabled boolean NOT NULL DEFAULT false;
