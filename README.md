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

Hosts de desarrollo: plataforma `http://localhost:8080`, tenant `http://<slug>.localhost:8080`.
