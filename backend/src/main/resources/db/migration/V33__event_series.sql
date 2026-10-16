-- Calendario fase 2: eventos que se repiten (spec 2026-10-15-calendario-fase-2-recurrencia).
-- La regla vive en event_series; cada ocurrencia es una fila de event con series_id y series_date (día local del hueco en la zona de la serie).
CREATE TABLE event_series (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id        uuid REFERENCES course(id) ON DELETE CASCADE,          -- NULL: serie de toda la institución
  freq             text NOT NULL CHECK (freq IN ('DAILY', 'WEEKLY', 'MONTHLY')),
  interval_n       smallint NOT NULL CHECK (interval_n BETWEEN 1 AND 4),
  weekdays         smallint CHECK (weekdays BETWEEN 1 AND 127),           -- máscara lunes=1 … domingo=64
  until_date       date,
  occurrence_count smallint CHECK (occurrence_count BETWEEN 1 AND 100),
  timezone         text NOT NULL CHECK (char_length(timezone) BETWEEN 1 AND 64),
  start_date       date NOT NULL,                                         -- día local del ancla de la regla (desde él cuenta occurrence_count)
  excluded_dates   date[] NOT NULL DEFAULT '{}',                          -- días locales borrados con «solo este»
  created_by       uuid NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT event_series_weekdays_ck CHECK ((freq = 'WEEKLY') = (weekdays IS NOT NULL)),
  CONSTRAINT event_series_end_ck CHECK ((until_date IS NULL) <> (occurrence_count IS NULL))
);
CREATE INDEX event_series_tenant_idx ON event_series (tenant_id);

ALTER TABLE event_series ENABLE ROW LEVEL SECURITY;
ALTER TABLE event_series FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON event_series
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

ALTER TABLE event ADD COLUMN series_id uuid REFERENCES event_series(id) ON DELETE CASCADE;
ALTER TABLE event ADD COLUMN series_date date;
ALTER TABLE event ADD COLUMN detached boolean NOT NULL DEFAULT false;
ALTER TABLE event ADD CONSTRAINT event_series_pair_ck CHECK ((series_id IS NULL) = (series_date IS NULL));
ALTER TABLE event ADD CONSTRAINT event_series_date_uq UNIQUE (series_id, series_date);
CREATE INDEX event_series_starts_idx ON event (series_id, starts_at) WHERE series_id IS NOT NULL;
