# Aulas Virtuales v2

Plataforma de educación virtual multi-tenant. Monorepo:

- `backend/` — Spring Boot (Java 21), PostgreSQL, S3. Ver `backend/README.md`.
- `frontend/` — Next.js (pendiente).
- `infra/` — Docker Compose (dev y servidor único), Caddy.
- `docs/` — especificaciones y planes.
- `memory/` — memoria del proyecto (Obsidian).

## Arranque rápido (backend)

```bash
docker compose -f infra/docker-compose.dev.yml up -d
cd backend && ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

El contenedor de Postgres crea el rol de runtime `aulas_app` (NOSUPERUSER, NOBYPASSRLS; ver `infra/postgres/init/01-app-role.sql`), con el que se conecta la aplicación;
Flyway migra con el rol dueño `aulas`. Si ya tenías un volumen `pgdata` previo, recréalo (`docker compose -f infra/docker-compose.dev.yml down -v`).
La aplicación se niega a arrancar si su rol es superuser o BYPASSRLS (`APP_RLS_GUARD`).

Hosts de desarrollo: plataforma `http://localhost:8080`, tenant `http://<slug>.localhost:8080`.
