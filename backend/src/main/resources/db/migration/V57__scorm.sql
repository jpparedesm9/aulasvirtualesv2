-- compat: additive
-- Contenido SCORM 1.2 y 2004 (frente E, entrega 3; spec docs/superpowers/specs/2026-11-14-frente-e-entrega-3-scorm-diseno.md §9):
-- la actividad (1:1 con el ítem), sus paquetes (el .zip es un asset SCORM_PACKAGE; lo descomprimido vive en R2 bajo
-- t/<tenant>/scorm/<packageId>/), el árbol de módulos de cada paquete, los intentos y el seguimiento por intento y módulo.
-- Tablas nuevas con RLS forzada y sin GRANT (default privileges, como V9+). No hay backfill: no se toca ninguna fila existente.
-- En la base solo se guarda la forma; los límites de la aplicación (cmi de 256 KiB compacto, suspend_data de 64 KiB) los valida el
-- servicio y el CHECK de cmi es solo un respaldo más holgado (384 KiB sobre el texto de jsonb, que añade espacios).

-- ---------------------------------------------------------------- course_item: tipo SCORM (sin página, archivo, enlace ni vídeo)
ALTER TABLE course_item DROP CONSTRAINT course_item_kind_check;
ALTER TABLE course_item ADD CONSTRAINT course_item_kind_check CHECK (kind IN ('PAGE','FILE','LINK','VIDEO','FORUM','ASSIGNMENT','QUIZ','SCORM'));
ALTER TABLE course_item DROP CONSTRAINT course_item_kind_ck;
ALTER TABLE course_item ADD CONSTRAINT course_item_kind_ck CHECK (
  (kind = 'PAGE'  AND page_html IS NOT NULL AND page_doc IS NOT NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL) OR
  (kind = 'FILE'  AND asset_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND link_url IS NULL AND video_id IS NULL) OR
  (kind = 'LINK'  AND link_url IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND video_id IS NULL) OR
  (kind = 'VIDEO' AND video_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL) OR
  (kind IN ('FORUM','ASSIGNMENT','QUIZ','SCORM') AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL));

-- ---------------------------------------------------------------- asset.purpose: el .zip del paquete
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check
  CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE','FORUM_ATTACHMENT','ASSIGNMENT_SUBMISSION','EVENT_COVER','CERTIFICATE','QUIZ_IMAGE','SCORM_PACKAGE'));

-- ---------------------------------------------------------------- configuración de la actividad (1:1 con el ítem)
CREATE TABLE scorm_activity (
  item_id        uuid PRIMARY KEY REFERENCES course_item(id) ON DELETE CASCADE,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  open_at        timestamptz,
  close_at       timestamptz,
  max_attempts   int DEFAULT 1 CHECK (max_attempts IS NULL OR max_attempts BETWEEN 1 AND 10),   -- NULL: ilimitados
  score_method   text NOT NULL DEFAULT 'AVERAGE' CHECK (score_method IN ('AVERAGE','HIGHEST','SUM','COMPLETED_SCOS')),
  attempt_method text NOT NULL DEFAULT 'HIGHEST' CHECK (attempt_method IN ('HIGHEST','AVERAGE','FIRST','LAST')),
  max_points     numeric(6,2) NOT NULL DEFAULT 10.00 CHECK (max_points > 0 AND max_points <= 1000),
  completion     text NOT NULL DEFAULT 'ALL_SCOS' CHECK (completion IN ('ALL_SCOS','FIRST_LAUNCH')),
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT scorm_activity_dates_ck CHECK (open_at IS NULL OR close_at IS NULL OR open_at < close_at)
);
CREATE INDEX scorm_activity_close_idx ON scorm_activity(close_at) WHERE close_at IS NOT NULL;
ALTER TABLE scorm_activity ENABLE ROW LEVEL SECURITY;
ALTER TABLE scorm_activity FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON scorm_activity
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- paquetes: uno vigente por actividad; el reemplazo convive hasta quedar READY
-- version: NULL mientras procesa (o si falló antes de leer el manifiesto). UNAVAILABLE: restaurado sin archivos («vuelve a subirlo»).
-- asset_id: el .zip; si el asset se borra, el paquete queda (sus intentos lo referencian) sin poder reprocesarse.
CREATE TABLE scorm_package (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id        uuid NOT NULL REFERENCES scorm_activity(item_id) ON DELETE CASCADE,
  asset_id       uuid REFERENCES asset(id) ON DELETE SET NULL,
  version        text CHECK (version IS NULL OR version IN ('1.2','2004')),
  status         text NOT NULL DEFAULT 'PROCESSING' CHECK (status IN ('PROCESSING','READY','FAILED','UNAVAILABLE')),
  failure_reason text CHECK (failure_reason IS NULL OR failure_reason IN ('not-zip','too-large','too-many-files','unsafe-path','no-manifest',
                                                                           'bad-manifest','no-launch','unsupported','quota','storage')),
  is_current     boolean NOT NULL DEFAULT false,
  title          text,
  unzipped_bytes bigint NOT NULL DEFAULT 0 CHECK (unzipped_bytes >= 0),
  file_count     int NOT NULL DEFAULT 0 CHECK (file_count >= 0),
  claimed_at     timestamptz,                -- concesión del trabajo de fondo: quién lo procesa y desde cuándo (se renueva)
  claim_token    uuid,                       -- ficha del reclamo: solo su dueño puede renovar o marcar el paquete
  claim_count    int NOT NULL DEFAULT 0 CHECK (claim_count >= 0),   -- reclamos desde el alta o el último reencolado (paquete venenoso)
  created_by     uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at     timestamptz NOT NULL DEFAULT now(),
  ready_at       timestamptz,
  superseded_at  timestamptz,
  CONSTRAINT scorm_package_failure_ck CHECK ((status = 'FAILED') = (failure_reason IS NOT NULL)),
  CONSTRAINT scorm_package_version_ck CHECK (status <> 'READY' OR version IS NOT NULL)
);
CREATE UNIQUE INDEX scorm_package_current_uq ON scorm_package(item_id) WHERE is_current;
CREATE INDEX scorm_package_item_idx ON scorm_package(item_id, created_at);
CREATE INDEX scorm_package_processing_idx ON scorm_package(created_at) WHERE status = 'PROCESSING';
CREATE INDEX scorm_package_asset_idx ON scorm_package(asset_id) WHERE asset_id IS NOT NULL;
ALTER TABLE scorm_package ENABLE ROW LEVEL SECURITY;
ALTER TABLE scorm_package FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON scorm_package
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- módulos del paquete (árbol de la organización por defecto)
-- position: orden en PREORDEN dentro del paquete (cada padre antes que sus hijos): el respaldo inserta por (package_id, position).
-- href: obligatorio en un SCO; NULL en una carpeta; un ASSET puede no tener inicio (href ausente o fuera del .zip). parameters solo con href.
CREATE TABLE scorm_sco (
  id                   uuid PRIMARY KEY,
  tenant_id            uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  package_id           uuid NOT NULL REFERENCES scorm_package(id) ON DELETE CASCADE,
  identifier           text NOT NULL CHECK (char_length(identifier) >= 1),
  parent_id            uuid REFERENCES scorm_sco(id) ON DELETE CASCADE,
  position             int NOT NULL CHECK (position >= 0),
  title                text NOT NULL,
  kind                 text NOT NULL CHECK (kind IN ('SCO','ASSET','FOLDER')),
  href                 text,
  parameters           text,
  mastery_score        numeric(5,2),
  completion_threshold numeric(5,4),
  scaled_passing_score numeric(5,4),
  launch_data          text,
  CONSTRAINT scorm_sco_identifier_uq UNIQUE (package_id, identifier),
  CONSTRAINT scorm_sco_href_ck CHECK (
    (kind = 'SCO' AND href IS NOT NULL) OR
    (kind = 'FOLDER' AND href IS NULL) OR
    kind = 'ASSET'),
  CONSTRAINT scorm_sco_parameters_ck CHECK (parameters IS NULL OR href IS NOT NULL)
);
CREATE INDEX scorm_sco_package_idx ON scorm_sco(package_id, position);
CREATE INDEX scorm_sco_parent_idx ON scorm_sco(parent_id) WHERE parent_id IS NOT NULL;
ALTER TABLE scorm_sco ENABLE ROW LEVEL SECURITY;
ALTER TABLE scorm_sco FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON scorm_sco
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- intentos: el paquete con el que se hizo (sin cascada: un paquete con
-- intentos no se borra suelto; el barrido solo borra los que no tienen). Un solo intento sin terminar por persona y actividad.
CREATE TABLE scorm_attempt (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id          uuid NOT NULL REFERENCES scorm_activity(item_id) ON DELETE CASCADE,
  user_id          uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  number           int NOT NULL CHECK (number >= 1),
  package_id       uuid NOT NULL REFERENCES scorm_package(id),
  started_at       timestamptz NOT NULL DEFAULT now(),
  last_activity_at timestamptz NOT NULL DEFAULT now(),
  finished_at      timestamptz,
  last_launch_at   timestamptz,
  CONSTRAINT scorm_attempt_number_uq UNIQUE (item_id, user_id, number)
);
CREATE UNIQUE INDEX scorm_attempt_open_uq ON scorm_attempt(item_id, user_id) WHERE finished_at IS NULL;
CREATE INDEX scorm_attempt_package_idx ON scorm_attempt(package_id);
CREATE INDEX scorm_attempt_user_idx ON scorm_attempt(user_id);
ALTER TABLE scorm_attempt ENABLE ROW LEVEL SECURITY;
ALTER TABLE scorm_attempt FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON scorm_attempt
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- seguimiento: un registro por intento y módulo
-- score_scaled: el que informó el paquete; score: el puntaje normalizado de 0 a 1 (o NULL si no informó ninguno).
-- cmi: jsonb plano elemento → valor; seq: secuencia de guardado (un seq menor o igual al guardado es un commit viejo).
CREATE TABLE scorm_track (
  id              uuid PRIMARY KEY,
  tenant_id       uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  attempt_id      uuid NOT NULL REFERENCES scorm_attempt(id) ON DELETE CASCADE,
  sco_id          uuid NOT NULL REFERENCES scorm_sco(id),
  completion      text NOT NULL DEFAULT 'NOT_ATTEMPTED' CHECK (completion IN ('COMPLETED','INCOMPLETE','NOT_ATTEMPTED','UNKNOWN')),
  success         text NOT NULL DEFAULT 'UNKNOWN' CHECK (success IN ('PASSED','FAILED','UNKNOWN')),
  score_raw       numeric(12,4),
  score_min       numeric(12,4),
  score_max       numeric(12,4),
  score_scaled    numeric(8,7),
  score           numeric(8,7) CHECK (score IS NULL OR (score >= 0 AND score <= 1)),
  total_seconds   bigint NOT NULL DEFAULT 0 CHECK (total_seconds >= 0),
  session_seconds bigint NOT NULL DEFAULT 0 CHECK (session_seconds >= 0),
  cmi             jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(cmi) = 'object' AND octet_length(cmi::text) <= 393216),
  seq             int NOT NULL DEFAULT 0 CHECK (seq >= 0),
  started_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT scorm_track_uq UNIQUE (attempt_id, sco_id)
);
CREATE INDEX scorm_track_sco_idx ON scorm_track(sco_id);
ALTER TABLE scorm_track ENABLE ROW LEVEL SECURITY;
ALTER TABLE scorm_track FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON scorm_track
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
