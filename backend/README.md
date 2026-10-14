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

## Cobros (módulo `billing`)

Planes de plataforma por institución (Gratis, Básico, Estándar, Pro; Comunidad solo por asignación), suscripciones de PayPal, cupones y suscripciones manuales del superadmin, historial de pagos y un repaso programado (`BillingReconciler`, cada 6 h bajo un candado consultivo de sesión: el *datasource* debe ser conexión directa o en modo sesión). Las tablas (V27) son globales y sin RLS a propósito. Las credenciales de PayPal son ajustes del portal (cifrados con `SETTINGS_MASTER_KEY`), no variables de entorno. Spec: `../docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md`; despliegue: `../docs/deploy.md` §20.

- Variables: `PUBLIC_API_BASE_URL` (base de la URL del webhook, por defecto `https://api.${APP_BASE_DOMAIN}`), `BILLING_PAYPAL_API_BASE_URL` (solo pruebas), `APP_BILLING_ENFORCE_PLAN` (`app.billing.enforce-plan`, por defecto `true`; `false` desactiva todos los límites del plan, solo para pruebas), `app.billing.reconcile-delay` / `reconcile-initial-delay` y `app.rate-limit.checkout-per-minute`.
- Pruebas: el perfil `test` fija `app.billing.enforce-plan=false` (los tests que no hablan de planes no chocan con el tope de Gratis); las pruebas de cobros lo activan con `BillingTestSupport`. PayPal se simula con `FakePayPal` (`src/test/java/.../support/FakePayPal.java`, un `HttpServer` local con oauth, productos, planes, suscripciones, verificación y registro de webhooks) y se apunta con `app.billing.paypal.api-base-url`. El estado del fake es global a la JVM: `FakePayPal.get().reset()` en cada `@BeforeEach`.
- Humo contra un despliegue: `API=https://api.aulasvirtuales.cloud ../infra/smoke-billing.sh`.
