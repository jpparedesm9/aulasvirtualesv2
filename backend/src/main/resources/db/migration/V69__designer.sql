-- compat: additive
-- Class designer, stage 1 "Describe" (spec docs/superpowers/specs/2026-12-11-disenador-de-clases-etapa-1-describir-diseno.md §5.6 and §5.9):
-- the per-unit draft, its pasted-text sources and the per-institution switch.
-- additive: new tables only; the N-1 backend neither knows nor reads them.
--
-- Same RLS pattern as the rest of the schema (V64): ENABLE + FORCE + tenant_isolation policy. No GRANT: default privileges (as V9+).
-- unit_design and unit_design_source enter the native backup (DesignerBackupContributor). designer_access does not: it is a platform
-- fact (the platform turns the designer on for an institution), like tenant_quota, and restoring a backup must not change it.

-- One row per unit. brief_saved_at NULL: the row exists only because a source was added; with a date: the teacher saved the draft.
-- The exact set of durations and levels is validated by the service; SQL only keeps the outer bounds.
CREATE TABLE unit_design (
  section_id      uuid PRIMARY KEY REFERENCES course_section(id) ON DELETE CASCADE,
  tenant_id       uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  course_id       uuid NOT NULL,
  objective       text NOT NULL CHECK (length(objective) <= 2000),
  duration_weeks  smallint NOT NULL CHECK (duration_weeks BETWEEN 1 AND 8),
  level           text NOT NULL CHECK (length(level) <= 60),
  language        text NOT NULL CHECK (language IN ('es', 'en')),
  tone            text NOT NULL CHECK (tone IN ('WARM', 'FORMAL', 'MOTIVATING')),
  blocks          text[] NOT NULL CHECK (cardinality(blocks) >= 1
                                         AND blocks <@ ARRAY['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT', 'LIVE']::text[]),
  brief_saved_at  timestamptz,
  created_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now(),
  updated_by      uuid,
  -- the draft cannot claim a course other than the one its unit belongs to
  CONSTRAINT unit_design_section_fk FOREIGN KEY (section_id, course_id) REFERENCES course_section(id, course_id) ON DELETE CASCADE
);
CREATE INDEX unit_design_course_idx ON unit_design (tenant_id, course_id);

-- Sources of a draft. Only pasted text in this stage; file and video will arrive as new values of kind.
CREATE TABLE unit_design_source (
  id          uuid PRIMARY KEY,
  tenant_id   uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE,
  section_id  uuid NOT NULL REFERENCES unit_design(section_id) ON DELETE CASCADE,
  kind        text NOT NULL CHECK (kind = 'TEXT'),
  title       text NOT NULL CHECK (length(title) BETWEEN 1 AND 120),
  body        text NOT NULL CHECK (length(body) BETWEEN 1 AND 20000),
  created_at  timestamptz NOT NULL DEFAULT now(),
  created_by  uuid
);
CREATE INDEX unit_design_source_section_idx ON unit_design_source (section_id, created_at);

-- Per-institution switch, set from the platform console. No row = off.
CREATE TABLE designer_access (
  tenant_id   uuid PRIMARY KEY REFERENCES tenant(id) ON DELETE CASCADE,
  enabled     boolean NOT NULL DEFAULT false,
  updated_at  timestamptz NOT NULL DEFAULT now(),
  updated_by  uuid
);

ALTER TABLE unit_design ENABLE ROW LEVEL SECURITY;
ALTER TABLE unit_design FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON unit_design
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

ALTER TABLE unit_design_source ENABLE ROW LEVEL SECURITY;
ALTER TABLE unit_design_source FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON unit_design_source
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());

ALTER TABLE designer_access ENABLE ROW LEVEL SECURITY;
ALTER TABLE designer_access FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON designer_access
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
