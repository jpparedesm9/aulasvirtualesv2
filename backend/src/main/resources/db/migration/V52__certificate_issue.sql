-- compat: additive
-- Certificados de curso (entrega 2): plantillas, certificados emitidos, cola de verificación, órdenes masivas y barrido de periodos cerrados.
-- Sin GRANT: default privileges (como V9+). Las tablas nuevas llevan tenant_id y RLS forzada.

-- ---------------------------------------------------------------- propósito de asset CERTIFICATE (PDF emitido y logos/firmas de la plantilla)
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check
  CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO','SITE_IMAGE','FORUM_ATTACHMENT','ASSIGNMENT_SUBMISSION','EVENT_COVER','CERTIFICATE'));

-- ---------------------------------------------------------------- plantillas de la institución
CREATE TABLE certificate_template (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  name             text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 80),
  style            text NOT NULL CHECK (style IN ('CLASSIC','MODERN','SOBER','BAND')),
  accent_color     text NOT NULL CHECK (accent_color ~ '^#[0-9a-fA-F]{6}$'),
  logo_asset_id    uuid REFERENCES asset(id) ON DELETE SET NULL,
  signatures       jsonb NOT NULL DEFAULT '[]',
  show_hours       boolean NOT NULL DEFAULT true,
  show_dates       boolean NOT NULL DEFAULT true,
  show_grade       boolean NOT NULL DEFAULT true,
  show_period      boolean NOT NULL DEFAULT false,
  show_national_id boolean NOT NULL DEFAULT false,
  footer_text      text CHECK (char_length(footer_text) <= 120),
  is_default       boolean NOT NULL DEFAULT false,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX certificate_template_default_uq ON certificate_template(tenant_id) WHERE is_default;
CREATE UNIQUE INDEX certificate_template_name_uq ON certificate_template(tenant_id, lower(name));
ALTER TABLE certificate_template ENABLE ROW LEVEL SECURITY;
ALTER TABLE certificate_template FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON certificate_template
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- Plantilla del curso; nulo = la plantilla por defecto de la institución.
ALTER TABLE course_certificate ADD COLUMN template_id uuid REFERENCES certificate_template(id) ON DELETE RESTRICT;

-- ---------------------------------------------------------------- certificados emitidos
-- Un curso o persona borrados conservan sus certificados (course_id / user_id pasan a nulo): el snapshot guarda lo que se mostró.
CREATE TABLE certificate (
  id             uuid PRIMARY KEY,
  tenant_id      uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id      uuid REFERENCES course(id) ON DELETE SET NULL,
  user_id        uuid REFERENCES app_user(id) ON DELETE SET NULL,
  type           text NOT NULL CHECK (type IN ('PARTICIPATION','APPROVAL')),
  code           text NOT NULL,
  status         text NOT NULL CHECK (status IN ('VALID','REVOKED')),
  issued_at      timestamptz NOT NULL,
  issued_by      uuid REFERENCES app_user(id) ON DELETE SET NULL,      -- nulo = emisión automática
  manual         boolean NOT NULL,
  manual_note    text CHECK (char_length(manual_note) <= 500),
  snapshot       jsonb NOT NULL,
  pdf_asset_id   uuid REFERENCES asset(id) ON DELETE SET NULL,
  regenerated_at timestamptz,
  regenerated_by uuid REFERENCES app_user(id) ON DELETE SET NULL,
  revoked_at     timestamptz,
  revoked_by     uuid REFERENCES app_user(id) ON DELETE SET NULL,
  revoke_reason  text CHECK (char_length(revoke_reason) BETWEEN 1 AND 500),
  expires_at     timestamptz,                                          -- reservado: siempre nulo (no caducan)
  CONSTRAINT certificate_revoked_ck CHECK ((status = 'REVOKED') = (revoked_at IS NOT NULL))
);
-- El código es único en toda la instalación (la verificación pública no conoce la institución): índice sin tenant_id.
CREATE UNIQUE INDEX certificate_code_uq ON certificate(code);
CREATE UNIQUE INDEX certificate_valid_uq ON certificate(course_id, user_id, type) WHERE status = 'VALID';
CREATE INDEX certificate_tenant_issued_idx ON certificate(tenant_id, issued_at DESC);
CREATE INDEX certificate_user_idx ON certificate(user_id);
ALTER TABLE certificate ENABLE ROW LEVEL SECURITY;
ALTER TABLE certificate FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON certificate
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- cola: personas a re-evaluar (solo la provoca un acto sobre la persona)
CREATE TABLE certificate_check (
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id   uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  user_id     uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  enqueued_at timestamptz NOT NULL DEFAULT now(),
  attempts    int NOT NULL DEFAULT 0,
  PRIMARY KEY (course_id, user_id)
);
ALTER TABLE certificate_check ENABLE ROW LEVEL SECURITY;
ALTER TABLE certificate_check FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON certificate_check
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- órdenes masivas (emitir a todos los que cumplen, regenerar)
CREATE TABLE certificate_order (
  id           uuid PRIMARY KEY,
  tenant_id    uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id    uuid NOT NULL REFERENCES course(id) ON DELETE CASCADE,
  kind         text NOT NULL CHECK (kind IN ('ISSUE_QUALIFIED','REGENERATE')),
  type         text CHECK (type IN ('PARTICIPATION','APPROVAL')),
  user_ids     jsonb NOT NULL DEFAULT '[]',
  requested_by uuid REFERENCES app_user(id) ON DELETE SET NULL,
  status       text NOT NULL CHECK (status IN ('PENDING','RUNNING','DONE','FAILED')),
  done         int NOT NULL DEFAULT 0,
  failed       int NOT NULL DEFAULT 0,
  created_at   timestamptz NOT NULL DEFAULT now(),
  finished_at  timestamptz
);
ALTER TABLE certificate_order ENABLE ROW LEVEL SECURITY;
ALTER TABLE certificate_order FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON certificate_order
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

-- ---------------------------------------------------------------- barrido de periodos cerrados: hasta cuándo se ha revisado
CREATE TABLE certificate_sweep (
  tenant_id    uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  closed_until timestamptz NOT NULL
);
ALTER TABLE certificate_sweep ENABLE ROW LEVEL SECURITY;
ALTER TABLE certificate_sweep FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON certificate_sweep
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
