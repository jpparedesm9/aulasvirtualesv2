-- Endurecimiento: el rol de runtime (aulas_app) no debe poder alterar el historial de migraciones de Flyway.
-- Las default privileges de init le conceden DML sobre las tablas que crea el dueño, incluida flyway_schema_history.
-- Flyway escribe el historial como dueño del esquema, así que no necesita nada de esto.
REVOKE INSERT, UPDATE, DELETE ON flyway_schema_history FROM PUBLIC;
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'aulas_app') THEN
    EXECUTE 'REVOKE INSERT, UPDATE, DELETE ON flyway_schema_history FROM aulas_app';
  END IF;
END
$$;
