-- Base de prueba del arnés de respaldos: imita lo esencial de producción.
-- Todas las tablas de negocio tienen FORCE ROW LEVEL SECURITY, así que un rol sin
-- BYPASSRLS (aulas_app) no ve ninguna fila sin `app.tenant` en la sesión.
CREATE TABLE flyway_schema_history (version text, success bool);
INSERT INTO flyway_schema_history VALUES ('38', true), ('39', true), ('40', false);

CREATE ROLE aulas_app LOGIN NOSUPERUSER NOBYPASSRLS;
GRANT SELECT ON flyway_schema_history TO aulas_app;

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['tenant', 'course', 'asset', 'event'] LOOP
    EXECUTE format('CREATE TABLE %I (id int, tenant_id int)', t);
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($p$CREATE POLICY tenant_isolation ON %I USING (tenant_id = current_setting('app.tenant', true)::int)$p$, t);
    EXECUTE format('GRANT SELECT ON %I TO aulas_app', t);
    EXECUTE format('INSERT INTO %I VALUES (1, 1), (2, 1), (3, 2)', t);
  END LOOP;
END $$;
