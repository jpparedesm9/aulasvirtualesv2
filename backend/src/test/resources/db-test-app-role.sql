-- Rol de runtime de la aplicación en tests: sin SUPERUSER ni BYPASSRLS, para que la RLS se aplique de verdad.
-- Flyway (migraciones) sigue usando el superusuario del contenedor, dueño de las tablas.
CREATE ROLE aulas_app LOGIN PASSWORD 'aulas_app' NOSUPERUSER NOBYPASSRLS;
GRANT USAGE ON SCHEMA public TO aulas_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO aulas_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO aulas_app;
