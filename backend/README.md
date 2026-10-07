# Backend — Aulas Virtuales v2

Spring Boot 4 · Java 21 · PostgreSQL 17 · S3. Multi-tenant por fila con Row Level Security.

    docker compose -f ../infra/docker-compose.dev.yml up -d
    ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
    ./mvnw verify                     # tests (Testcontainers: necesita Docker)

- Plataforma: `http://localhost:8080` · Tenant: `http://<slug>.localhost:8080`
- OpenAPI: `http://localhost:8080/swagger-ui.html` (desactivada en `prod` salvo `SPRINGDOC_ENABLED=true`)
- Diseño: `../docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md`
- Despliegue: `../docs/deploy.md` (roles de BD, Caddy, S3, Cloud Run)
- Módulos (Spring Modulith): `shared`, `tenancy`, `identity`, `access`, `auth`, `theming`, `storage`, `platform`, `catalog`, `enrollment`, `backup`.
- Catálogo, matrícula y respaldos nativos: `../docs/superpowers/specs/2026-10-07-matricula-y-respaldos-diseno.md`. Un módulo con tablas por tenant debe registrar un `BackupContributor` (`shared.backup`); un test lo exige.
- Sin Docker: `./mvnw test -Dtest.external-db=jdbc:postgresql://localhost:5433/aulas` contra un Postgres propio con el rol `aulas_app` (`src/test/resources/db-test-app-role.sql`). El almacenamiento es externo (R2/S3): los tests no levantan ningún S3.

Reglas: esquema solo por Flyway; tablas con `tenant_id` solo vía JPA; mensajes en `messages*.properties` (es/en).
La aplicación corre con un rol NOSUPERUSER/NOBYPASSRLS (`aulas_app`); Flyway usa el rol dueño (`aulas`).
