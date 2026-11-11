-- compat: additive
-- Carga masiva de usuarios por CSV: el trabajo (uno activo por institución), sus filas con el resultado de cada persona y la cola
-- persistida de bienvenidas. Son datos de operación, no de la institución: no entran en el respaldo (spec frente B §7).
CREATE TABLE user_import_job (
  id                uuid PRIMARY KEY,
  tenant_id         uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  status            text NOT NULL CHECK (status IN ('PENDING','RUNNING','COMPLETED','FAILED')),
  send_welcome      boolean NOT NULL,
  created_by        uuid REFERENCES app_user(id) ON DELETE SET NULL,
  created_by_locale text,
  total_rows        int NOT NULL DEFAULT 0,
  total_people      int NOT NULL DEFAULT 0,
  processed_people  int NOT NULL DEFAULT 0,
  created_count     int NOT NULL DEFAULT 0,
  existing_count    int NOT NULL DEFAULT 0,
  error_rows        int NOT NULL DEFAULT 0,
  error             text,
  created_at        timestamptz NOT NULL DEFAULT now(),
  started_at        timestamptz,
  finished_at       timestamptz
);
-- Un solo trabajo pendiente o en curso por institución.
CREATE UNIQUE INDEX user_import_job_one_active ON user_import_job(tenant_id) WHERE status IN ('PENDING','RUNNING');
CREATE INDEX user_import_job_tenant_idx ON user_import_job(tenant_id, created_at DESC);
-- La clave ajena a app_user (ON DELETE SET NULL): borrar una cuenta no recorre la tabla.
CREATE INDEX user_import_job_created_by_idx ON user_import_job(created_by);
ALTER TABLE user_import_job ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_import_job FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON user_import_job
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE user_import_row (
  id        uuid PRIMARY KEY,
  tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  job_id    uuid NOT NULL REFERENCES user_import_job(id) ON DELETE CASCADE,
  line      int NOT NULL,
  email_key text NOT NULL,
  payload   jsonb NOT NULL,
  status    text NOT NULL CHECK (status IN ('PENDING','DONE','ERROR')),
  outcome   text CHECK (outcome IN ('CREATED','EXISTING','ERROR')),
  reason    text,
  note      text,
  user_id   uuid,
  username  text
);
CREATE INDEX user_import_row_job_idx ON user_import_row(job_id, status, email_key);
ALTER TABLE user_import_row ENABLE ROW LEVEL SECURITY;
ALTER TABLE user_import_row FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON user_import_row
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

CREATE TABLE welcome_queue (
  id           uuid PRIMARY KEY,
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  job_id       uuid REFERENCES user_import_job(id) ON DELETE SET NULL,
  status       text NOT NULL CHECK (status IN ('PENDING','DELIVERED','SKIPPED','FAILED')),
  attempts     int NOT NULL DEFAULT 0,
  last_error   text,
  created_at   timestamptz NOT NULL DEFAULT now(),
  delivered_at timestamptz
);
CREATE INDEX welcome_queue_status_idx ON welcome_queue(status, created_at);
-- Una cuenta no tiene dos bienvenidas pendientes.
CREATE UNIQUE INDEX welcome_queue_one_pending ON welcome_queue(user_id) WHERE status = 'PENDING';
-- El sondeo del diálogo cuenta las bienvenidas de un trabajo cada pocos segundos, y las claves ajenas a user_import_job
-- (ON DELETE SET NULL, en la limpieza) y a app_user (ON DELETE CASCADE) no deben recorrer la cola entera.
CREATE INDEX welcome_queue_job_idx ON welcome_queue(job_id);
CREATE INDEX welcome_queue_user_idx ON welcome_queue(user_id);
ALTER TABLE welcome_queue ENABLE ROW LEVEL SECURITY;
ALTER TABLE welcome_queue FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON welcome_queue
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
