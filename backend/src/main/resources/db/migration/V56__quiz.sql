-- compat: additive
-- Cuestionarios (frente E, entrega 2; spec docs/superpowers/specs/2026-11-13-frente-e-entrega-2-cuestionarios-diseno.md §12):
-- banco de preguntas por curso, el cuestionario como actividad del curso, casillas, excepciones, intentos con foto de cada pregunta
-- e historial de calificación que solo crece; además, las importaciones pendientes de confirmar. Tablas nuevas con RLS forzada y sin GRANT (default privileges, como V9+).
-- No hay backfill: no se toca ninguna fila existente. En la base solo se guarda la forma; los límites de longitud y de puntos
-- (p. ej. puntaje > 0 de una casilla) los valida el servicio. Los puntajes admiten 0 porque una pregunta DESCRIPTION no puntúa.

-- ---------------------------------------------------------------- course_item: tipo QUIZ (sin página, archivo, enlace ni vídeo)
ALTER TABLE course_item DROP CONSTRAINT course_item_kind_check;
ALTER TABLE course_item ADD CONSTRAINT course_item_kind_check CHECK (kind IN ('PAGE','FILE','LINK','VIDEO','FORUM','ASSIGNMENT','QUIZ'));
ALTER TABLE course_item DROP CONSTRAINT course_item_kind_ck;
ALTER TABLE course_item ADD CONSTRAINT course_item_kind_ck CHECK (
  (kind = 'PAGE'  AND page_html IS NOT NULL AND page_doc IS NOT NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL) OR
  (kind = 'FILE'  AND asset_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND link_url IS NULL AND video_id IS NULL) OR
  (kind = 'LINK'  AND link_url IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND video_id IS NULL) OR
  (kind = 'VIDEO' AND video_id IS NOT NULL AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL) OR
  (kind IN ('FORUM','ASSIGNMENT','QUIZ') AND page_html IS NULL AND page_doc IS NULL AND asset_id IS NULL AND link_url IS NULL AND video_id IS NULL));

-- ---------------------------------------------------------------- asset.purpose: imágenes de las preguntas
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check
  CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE','FORUM_ATTACHMENT','ASSIGNMENT_SUBMISSION','EVENT_COVER','CERTIFICATE','QUIZ_IMAGE'));

-- ---------------------------------------------------------------- banco de preguntas
CREATE TABLE quiz_question_category (
  id        uuid PRIMARY KEY,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  name      text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 100),
  position  int NOT NULL DEFAULT 0,
  CONSTRAINT quiz_question_category_name_uq UNIQUE (course_id, name)
);
ALTER TABLE quiz_question_category ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_question_category FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_question_category
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE quiz_question (
  id                  uuid PRIMARY KEY,
  tenant_id           uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id           uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  category_id         uuid NOT NULL REFERENCES quiz_question_category(id),
  type                text NOT NULL CHECK (type IN ('SINGLE_CHOICE','MULTI_CHOICE','TRUE_FALSE','SHORT_ANSWER','NUMERICAL','MATCHING','ORDERING','ESSAY','DESCRIPTION')),
  name                text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 255),
  text_md             text NOT NULL CHECK (char_length(text_md) BETWEEN 1 AND 20000),
  images              jsonb NOT NULL DEFAULT '[]'::jsonb,
  default_points      numeric(5,2) NOT NULL DEFAULT 1 CHECK (default_points >= 0 AND default_points <= 100),
  general_feedback_md text CHECK (general_feedback_md IS NULL OR char_length(general_feedback_md) <= 5000),
  data                jsonb NOT NULL DEFAULT '{}'::jsonb,
  version             int NOT NULL DEFAULT 1,
  archived_at         timestamptz,
  origin              text NOT NULL DEFAULT 'MANUAL' CHECK (origin IN ('MANUAL','IMPORT','COPY')),
  created_by          uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_at          timestamptz NOT NULL DEFAULT now(),
  updated_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX quiz_question_bank_idx ON quiz_question(course_id, category_id) WHERE archived_at IS NULL;
ALTER TABLE quiz_question ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_question FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_question
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- importación pendiente (Moodle XML o GIFT)
-- El archivo de una vista previa hasta que su autor la confirma; vence a los 15 minutos (expires_at, reloj de la base). Una por persona
-- y curso. En la base y no en memoria porque el backend corre con varias réplicas. Temporal: fuera del respaldo.
CREATE TABLE quiz_import (
  id         uuid PRIMARY KEY,
  tenant_id  uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id  uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  user_id    uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  format     text NOT NULL CHECK (format IN ('XML','GIFT')),
  content    bytea NOT NULL CHECK (octet_length(content) <= 10485760),
  expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX quiz_import_expires_idx ON quiz_import(expires_at);
CREATE INDEX quiz_import_owner_idx ON quiz_import(user_id, course_id);
ALTER TABLE quiz_import ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_import FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_import
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- configuración del cuestionario (1:1 con el ítem)
CREATE TABLE quiz_activity (
  item_id            uuid PRIMARY KEY REFERENCES course_item(id) ON DELETE CASCADE,
  tenant_id          uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  open_at            timestamptz,
  close_at           timestamptz,
  time_limit_minutes int CHECK (time_limit_minutes IS NULL OR time_limit_minutes BETWEEN 1 AND 600),
  max_attempts       int DEFAULT 1 CHECK (max_attempts IS NULL OR max_attempts BETWEEN 1 AND 10),
  grade_method       text NOT NULL DEFAULT 'HIGHEST' CHECK (grade_method IN ('HIGHEST','AVERAGE','FIRST','LAST')),
  max_points         numeric(6,2) NOT NULL DEFAULT 10.00 CHECK (max_points > 0 AND max_points <= 1000),
  password           text CHECK (password IS NULL OR char_length(password) <= 50),
  shuffle_questions  boolean NOT NULL DEFAULT false,
  shuffle_options    boolean NOT NULL DEFAULT false,
  paging             text NOT NULL DEFAULT 'ALL' CHECK (paging IN ('ALL','EACH','MANUAL')),
  review             jsonb NOT NULL DEFAULT '{"afterAttempt":{"marks":true,"correctness":false,"rightAnswer":false,"feedback":false},"afterClose":{"marks":true,"correctness":true,"rightAnswer":true,"feedback":true}}'::jsonb,
  reminder_sent_at   timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT quiz_activity_dates_ck CHECK (open_at IS NULL OR close_at IS NULL OR open_at < close_at)
);
CREATE INDEX quiz_activity_close_idx ON quiz_activity(close_at) WHERE reminder_sent_at IS NULL AND close_at IS NOT NULL;
ALTER TABLE quiz_activity ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_activity FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_activity
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- casillas: pregunta fija o categoría al azar
CREATE TABLE quiz_slot (
  id                 uuid PRIMARY KEY,
  tenant_id          uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id            uuid NOT NULL REFERENCES quiz_activity(item_id) ON DELETE CASCADE,
  position           int NOT NULL CHECK (position >= 0),
  page               int NOT NULL DEFAULT 1 CHECK (page >= 1),
  question_id        uuid REFERENCES quiz_question(id),
  random_category_id uuid REFERENCES quiz_question_category(id),
  points             numeric(5,2) NOT NULL DEFAULT 1 CHECK (points >= 0 AND points <= 100),
  CONSTRAINT quiz_slot_source_ck CHECK ((question_id IS NULL) <> (random_category_id IS NULL))
);
CREATE INDEX quiz_slot_item_idx ON quiz_slot(item_id, position);
CREATE INDEX quiz_slot_question_idx ON quiz_slot(question_id) WHERE question_id IS NOT NULL;
CREATE INDEX quiz_slot_category_idx ON quiz_slot(random_category_id) WHERE random_category_id IS NOT NULL;
ALTER TABLE quiz_slot ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_slot FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_slot
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- excepciones por persona
CREATE TABLE quiz_override (
  id                 uuid PRIMARY KEY,
  tenant_id          uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id            uuid NOT NULL REFERENCES quiz_activity(item_id) ON DELETE CASCADE,
  user_id            uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  open_at            timestamptz,
  close_at           timestamptz,
  time_limit_minutes int CHECK (time_limit_minutes IS NULL OR time_limit_minutes BETWEEN 1 AND 600),
  max_attempts       int CHECK (max_attempts IS NULL OR max_attempts BETWEEN 1 AND 10),
  CONSTRAINT quiz_override_uq UNIQUE (item_id, user_id)
);
ALTER TABLE quiz_override ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_override FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_override
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- intentos
CREATE TABLE quiz_attempt (
  id           uuid PRIMARY KEY,
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  item_id      uuid NOT NULL REFERENCES quiz_activity(item_id) ON DELETE CASCADE,
  course_id    uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  number       int NOT NULL CHECK (number >= 1),
  state        text NOT NULL CHECK (state IN ('IN_PROGRESS','SUBMITTED','NEEDS_GRADING','GRADED')),
  preview      boolean NOT NULL DEFAULT false,
  started_at   timestamptz NOT NULL,
  deadline_at  timestamptz,
  submitted_at timestamptz,
  raw_points   numeric(9,4),
  raw_max      numeric(9,4)
);
-- los intentos de vista previa no ocupan número ni cuentan contra el límite
CREATE UNIQUE INDEX quiz_attempt_number_uq ON quiz_attempt(item_id, user_id, number) WHERE NOT preview;
CREATE UNIQUE INDEX quiz_attempt_open_uq ON quiz_attempt(item_id, user_id) WHERE state = 'IN_PROGRESS';
CREATE INDEX quiz_attempt_deadline_idx ON quiz_attempt(deadline_at) WHERE state = 'IN_PROGRESS';
CREATE INDEX quiz_attempt_course_idx ON quiz_attempt(course_id, user_id);
ALTER TABLE quiz_attempt ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_attempt FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_attempt
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- preguntas del intento: la foto de lo que vio el estudiante
CREATE TABLE quiz_attempt_question (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  attempt_id       uuid NOT NULL REFERENCES quiz_attempt(id) ON DELETE CASCADE,
  position         int NOT NULL CHECK (position >= 0),
  page             int NOT NULL DEFAULT 1 CHECK (page >= 1),
  slot_id          uuid REFERENCES quiz_slot(id) ON DELETE SET NULL,
  question_id      uuid NOT NULL REFERENCES quiz_question(id),
  question_version int NOT NULL,
  snapshot         jsonb NOT NULL,
  option_order     jsonb,
  points_max       numeric(5,2) NOT NULL CHECK (points_max >= 0 AND points_max <= 100),
  response         jsonb,
  seq              int NOT NULL DEFAULT 0,
  saved_at         timestamptz,
  flagged          boolean NOT NULL DEFAULT false,
  fraction         numeric(8,7),
  points           numeric(9,4),
  manual           boolean NOT NULL DEFAULT false,
  comment          text CHECK (comment IS NULL OR char_length(comment) <= 10000),
  graded_by        uuid REFERENCES app_user(id) ON DELETE SET NULL,
  graded_at        timestamptz,
  CONSTRAINT quiz_attempt_question_pos_uq UNIQUE (attempt_id, position)
);
CREATE INDEX quiz_attempt_question_question_idx ON quiz_attempt_question(question_id);
CREATE INDEX quiz_attempt_question_slot_idx ON quiz_attempt_question(slot_id) WHERE slot_id IS NOT NULL;
ALTER TABLE quiz_attempt_question ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_attempt_question FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_attempt_question
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- historial de calificación (solo crece)
CREATE TABLE quiz_grade_history (
  id                  uuid PRIMARY KEY,
  tenant_id           uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  attempt_question_id uuid NOT NULL REFERENCES quiz_attempt_question(id) ON DELETE CASCADE,
  attempt_id          uuid NOT NULL REFERENCES quiz_attempt(id) ON DELETE CASCADE,
  before              jsonb,
  after               jsonb NOT NULL,
  source              text NOT NULL CHECK (source IN ('MANUAL','REGRADE')),
  actor_id            uuid REFERENCES app_user(id) ON DELETE SET NULL,
  at                  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX quiz_grade_history_attempt_idx ON quiz_grade_history(attempt_id, at);
CREATE INDEX quiz_grade_history_question_idx ON quiz_grade_history(attempt_question_id);
ALTER TABLE quiz_grade_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE quiz_grade_history FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON quiz_grade_history
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
