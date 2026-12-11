-- compat: additive
-- Mobile app, stage 1 (spec docs/superpowers/specs/2026-12-11-app-movil-conexion-e-ingreso-diseno.md §8.2): which client started the
-- Google/Microsoft sign-in, so the central return goes back to the web or to the app. The N-1 backend does not write the column and gets
-- the default.
ALTER TABLE sso_flow ADD COLUMN client text NOT NULL DEFAULT 'web' CHECK (client IN ('web', 'app'));
