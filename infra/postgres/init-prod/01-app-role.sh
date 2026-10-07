#!/bin/bash
# Rol de runtime de la aplicación (producción): sin SUPERUSER ni BYPASSRLS, para que la RLS aísle los tenants.
# Equivalente parametrizado de ../init/01-app-role.sql (desarrollo). Corre solo al crear el volumen de datos
# (entrypoint de la imagen oficial de postgres). Las migraciones usan el rol dueño POSTGRES_USER.
#
# Variables: APP_DB_USER (por defecto aulas_app), APP_DB_PASSWORD (obligatoria).
set -euo pipefail

: "${APP_DB_PASSWORD:?APP_DB_PASSWORD es obligatoria}"
APP_DB_USER="${APP_DB_USER:-aulas_app}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v app_user="$APP_DB_USER" -v app_password="$APP_DB_PASSWORD" -v owner="$POSTGRES_USER" <<'SQL'
CREATE ROLE :"app_user" LOGIN PASSWORD :'app_password' NOSUPERUSER NOBYPASSRLS;
GRANT USAGE ON SCHEMA public TO :"app_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO :"app_user";
SQL
