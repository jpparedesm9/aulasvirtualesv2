-- Rol de runtime de la aplicación: sin SUPERUSER ni BYPASSRLS, para que la RLS aísle los tenants.
-- Las migraciones (Flyway) corren con el rol dueño `aulas` (POSTGRES_USER).
CREATE ROLE aulas_app LOGIN PASSWORD 'aulas_app' NOSUPERUSER NOBYPASSRLS;
GRANT USAGE ON SCHEMA public TO aulas_app;
ALTER DEFAULT PRIVILEGES FOR ROLE aulas IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO aulas_app;
ALTER DEFAULT PRIVILEGES FOR ROLE aulas IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO aulas_app;
