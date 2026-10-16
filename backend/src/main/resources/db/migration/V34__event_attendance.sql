-- Calendario fase 3B: asistencia («Asistiré» / «No asistiré») por ocurrencia (spec 2026-10-16-calendario-fase-3-diseno §3B).
-- Una fila por usuario y evento; borrar el evento (o la ocurrencia), el usuario o la institución borra sus respuestas.
CREATE TABLE event_attendance (
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  event_id     uuid NOT NULL REFERENCES event(id) ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  status       text NOT NULL,
  responded_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (event_id, user_id),
  CONSTRAINT event_attendance_status_ck CHECK (status IN ('GOING', 'NOT_GOING'))
);
CREATE INDEX event_attendance_tenant_idx ON event_attendance (tenant_id);
CREATE INDEX event_attendance_user_idx ON event_attendance (user_id);

ALTER TABLE event_attendance ENABLE ROW LEVEL SECURITY;
ALTER TABLE event_attendance FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event_attendance
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
