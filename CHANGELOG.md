# Registro de cambios

Una línea por módulo y por etiqueta `vX.Y.Z` (reglas de versión y de migraciones en `CONTRIBUTING.md`). Lo más reciente
arriba. Lo que aún no tiene etiqueta va en «Sin publicar».

## Sin publicar

- (nada)

## v1.0.1 (2026-11-05)

- infra: el humo de `deploy.sh` pide `/.well-known/jwks.json` con el `Host` del dominio base; en `v1.0.0` daba 404 y el script terminaba con error aunque el despliegue estaba sano.

## v1.0.0 (2026-11-05)

- infra: desarrollo con Docker (`make up`, perfil `full`, `infra/dev/seed.sh`), compose de producción por etiqueta de imagen (`compose.prod.yml`), `deploy.sh` y `rollback.sh`, respaldos cifrados con `age` cada 6 h fuera del servidor con prueba de restauración semanal, `status.sh` y tareas programadas. Se retiran el S3 local de desarrollo y el compose de servidor único (`docker-compose.prod.yml`).
- backend: `MigrationHeaderTest` exige la cabecera `-- compat: additive|breaking` en las migraciones desde V40.
- docs: `docs/deploy.md` §0–§6 pasan al procedimiento por etiqueta; `infra/README.md`, `CONTRIBUTING.md` y este archivo.

## Antes de las etiquetas

Hasta el 2026-11-04 el backend se desplegaba subiendo el código por `tar | ssh`; el historial de funciones está en
`memory/context/estado-actual.md` y en `docs/deploy.md` (una sección por módulo, hasta V39). La primera etiqueta
(propuesta: `v1.0.0`, sobre un commit **sin migraciones nuevas** respecto a V39) la crea el operador al estrenar
`deploy.sh` (`docs/deploy.md` §6.12).
