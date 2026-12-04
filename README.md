# Aulas Virtuales v2

Plataforma de educación virtual multi-tenant. Monorepo:

- `backend/` — Spring Boot (Java 21), PostgreSQL, S3. Ver `backend/README.md`.
- `frontend/` — Next.js 16 (BFF, i18n es/en, design system). Ver `frontend/README.md`.
- `infra/` — Docker Compose de desarrollo y de producción (backend por etiqueta de imagen), Caddy, scripts de despliegue y respaldos. Ver `infra/README.md`.
- `media-worker/` — Worker de Cloudflare que entrega los vídeos S3 desde el borde (token HMAC, caché por trozos). Ver `media-worker/README.md`.
- `docs/` — especificaciones, planes y el procedimiento de despliegue (`docs/deploy.md`).
- `memory/` — memoria del proyecto (Obsidian).

> **Programadores:** guía paso a paso para correrlo desde IntelliJ con base de datos local en `docs/manual-entorno-local.md`.

## Arrancar (solo Docker y git)

```bash
git clone <url-del-repositorio> aulasvirtuales && cd aulasvirtuales
make up      # Postgres + backend + frontend construidos con Docker, y datos de ejemplo
make help    # lista de objetivos (down, reset, logs, ps, seed, test, test-docker, check, deploy-workers)
```

La primera construcción tarda varios minutos. Al terminar, `make up` imprime las credenciales de la institución de
ejemplo (`demo`) y se entra en `http://demo.localhost:3000` (los navegadores resuelven `*.localhost` a 127.0.0.1). La
plataforma está en `http://localhost:3000` y la API directa en `http://localhost:8080`. `make down` detiene todo
conservando la base de datos; `make reset` la borra.

**Puertos.** Si los tuyos están ocupados: `POSTGRES_PORT`, `BACKEND_PORT` y `FRONTEND_PORT`
(p. ej. `FRONTEND_PORT=3001 make up`). Al cambiar `FRONTEND_PORT` las instituciones pasan a `http://<slug>.localhost:<puerto>`.
El perfil completo **compite por 8080 y 3000** con un backend o frontend que corras tú: elige un modo.

**Modo híbrido** (recarga en caliente; necesita JDK 21 y Node 24 con `nvm use` en `frontend/` y pnpm vía `corepack enable`):

```bash
make infra   # solo Postgres (el almacenamiento de archivos es siempre un S3 externo; sin configurarlo solo fallan las subidas)

# Backend (terminal 1). PROXY_TOKEN debe coincidir con BFF_PROXY_TOKEN del frontend.
cd backend && PROXY_TOKEN=dev-proxy-token ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev

# Frontend (terminal 2)
cd frontend && nvm use && pnpm i && cp .env.example .env && pnpm dev

make seed    # datos de ejemplo en el backend en marcha (desde la raíz del repositorio)
```

Registra tu propia institución en `http://localhost:3000/register` y entra con `http://<slug>.localhost:3000/login`.
Con el backend del perfil completo, las sesiones se pierden al reiniciarlo (clave JWT efímera).

El contenedor de Postgres crea el rol de runtime `aulas_app` (NOSUPERUSER, NOBYPASSRLS; ver `infra/postgres/init/01-app-role.sql`), con el que se conecta la aplicación;
Flyway migra con el rol dueño `aulas`. Si ya tenías un volumen de base de datos de antes, recréalo con `make reset`.
La aplicación se niega a arrancar si su rol es superuser o BYPASSRLS (`APP_RLS_GUARD`).

## Contribuir y desplegar

- Flujo, `make check` antes del *pull request*, cabecera `-- compat:` en las migraciones y etiquetas `vX.Y.Z`: `CONTRIBUTING.md` · cambios por versión: `CHANGELOG.md`.
- Producción (backend en el CT 103 con Caddy; Workers de Cloudflare + R2): `infra/bin/deploy.sh <etiqueta>` en el servidor y `make deploy-workers` desde tu máquina; procedimiento completo en `docs/deploy.md`.
- Respaldos cifrados y restauración: `infra/bin/README.md`.

## Más información

- Backend: `backend/README.md` · Frontend: `frontend/README.md` · Infraestructura: `infra/README.md`
- Despliegue (backend en un CT con Caddy, Cloud Run, Cloudflare Workers + R2): `docs/deploy.md`
