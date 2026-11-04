# Aulas Virtuales v2

Plataforma de educación virtual multi-tenant. Monorepo:

- `backend/` — Spring Boot (Java 21), PostgreSQL, S3. Ver `backend/README.md`.
- `frontend/` — Next.js 16 (BFF, i18n es/en, design system). Ver `frontend/README.md`.
- `infra/` — Docker Compose (dev y servidor único), Caddy.
- `media-worker/` — Worker de Cloudflare que entrega los vídeos S3 desde el borde (token HMAC, caché por trozos). Ver `media-worker/README.md`.
- `docs/` — especificaciones y planes.
- `memory/` — memoria del proyecto (Obsidian).

## Arranque rápido

Requisitos: Docker, JDK 21 y Node 24 (`nvm use` en `frontend/`; pnpm vía `corepack enable`).

```bash
# 1. Postgres (el almacenamiento de archivos es siempre un S3 externo; sin configurarlo, solo fallan las subidas)
docker compose -f infra/compose.dev.yml up -d

# 2. Backend (terminal 1). PROXY_TOKEN debe coincidir con BFF_PROXY_TOKEN del frontend.
cd backend && PROXY_TOKEN=dev-proxy-token ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev

# 3. Frontend (terminal 2)
cd frontend && nvm use && pnpm i && cp .env.example .env && pnpm dev
```

Sin JDK ni Node (solo Docker): `docker compose -f infra/compose.dev.yml --profile full up -d --build` levanta Postgres, backend y frontend en `http://localhost:3000`
(la primera construcción tarda varios minutos). Puertos alternativos con `POSTGRES_PORT`, `BACKEND_PORT` y `FRONTEND_PORT`.

Hosts de desarrollo: plataforma `http://localhost:3000`, tenant `http://<slug>.localhost:3000` (frontend); la API directa sigue en `http://localhost:8080`.
Registra una institución en `http://localhost:3000/register` y entra con `http://<slug>.localhost:3000/login`.
Si 8080, 8081 o 5432 están ocupados en tu máquina, ver "Arranque" en `frontend/README.md` (puertos alternativos).

El contenedor de Postgres crea el rol de runtime `aulas_app` (NOSUPERUSER, NOBYPASSRLS; ver `infra/postgres/init/01-app-role.sql`), con el que se conecta la aplicación;
Flyway migra con el rol dueño `aulas`. Si ya tenías un volumen `pgdata` previo, recréalo (`docker compose -f infra/compose.dev.yml down -v`).
La aplicación se niega a arrancar si su rol es superuser o BYPASSRLS (`APP_RLS_GUARD`).

## Más información

- Backend: `backend/README.md` · Frontend: `frontend/README.md`
- Despliegue (backend en un CT con Caddy, Cloud Run, Cloudflare Workers + R2): `docs/deploy.md`
- Producción (backend): `APP_VERSION=<etiqueta> docker compose -f infra/compose.prod.yml --env-file infra/.env up -d --build --scale app=2` (`APP_VERSION` es obligatoria; ver `infra/.env.example`)
