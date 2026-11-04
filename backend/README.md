# Backend — Aulas Virtuales v2

Spring Boot 4 · Java 21 · PostgreSQL 17 · S3. Multi-tenant por fila con Row Level Security.

    docker compose -f ../infra/compose.dev.yml up -d      # solo Postgres (o `make infra` desde la raíz)
    ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
    ./mvnw verify                     # tests (Testcontainers: necesita Docker)

Sin JDK, `make up` (raíz del repositorio) levanta Postgres, backend y frontend en Docker (perfil `full`) con datos de ejemplo; ese perfil **compite por 8080 y 3000**
con el backend y el frontend que corras tú. Con puertos ocupados usa `POSTGRES_PORT`, `BACKEND_PORT` y `FRONTEND_PORT` (con `POSTGRES_PORT=55432`, arranca
el backend con `DB_URL=jdbc:postgresql://localhost:55432/aulas` y, si 8080 está ocupado, `PORT=8082`). `FRONTEND_PORT` mueve los hosts de las instituciones a
`<slug>.localhost:<puerto>`. El backend del perfil `full` usa una clave JWT efímera: sus sesiones no sobreviven a un reinicio. Ver `../infra/README.md`.

- Plataforma: `http://localhost:8080` · Tenant: `http://<slug>.localhost:8080`
- OpenAPI: `http://localhost:8080/swagger-ui.html` (desactivada en `prod` salvo `SPRINGDOC_ENABLED=true`)
- Diseño: `../docs/superpowers/specs/2026-10-06-base-plataforma-multitenant-diseno.md`
- Despliegue: `../docs/deploy.md` (roles de BD, Caddy, S3, Cloud Run) · migraciones desde V40: primera línea `-- compat: additive|breaking` (`../CONTRIBUTING.md`; la exige `MigrationHeaderTest`)
- Módulos (Spring Modulith): `shared`, `tenancy`, `identity`, `access`, `auth`, `theming`, `storage`, `platform`, `catalog`, `enrollment`, `backup`.
- Catálogo, matrícula y respaldos nativos: `../docs/superpowers/specs/2026-10-07-matricula-y-respaldos-diseno.md`. Un módulo con tablas por tenant debe registrar un `BackupContributor` (`shared.backup`); un test lo exige.
- Sin Docker: `./mvnw test -Dtest.external-db=jdbc:postgresql://localhost:5433/aulas` contra un Postgres propio con el rol `aulas_app` (`src/test/resources/db-test-app-role.sql`). El almacenamiento es externo (R2/S3): los tests no levantan ningún S3.

Reglas: esquema solo por Flyway; tablas con `tenant_id` solo vía JPA; mensajes en `messages*.properties` (es/en).
La aplicación corre con un rol NOSUPERUSER/NOBYPASSRLS (`aulas_app`); Flyway usa el rol dueño (`aulas`).

## Cobros (módulo `billing`)

Planes de plataforma por institución (Gratis, Básico, Estándar, Pro; Comunidad solo por asignación), suscripciones de PayPal, cupones y suscripciones manuales del superadmin, historial de pagos y un repaso programado (`BillingReconciler`, cada 6 h bajo un candado consultivo de sesión: el *datasource* debe ser conexión directa o en modo sesión). Las tablas (V27) son globales y sin RLS a propósito. Las credenciales de PayPal son ajustes del portal (cifrados con `SETTINGS_MASTER_KEY`), no variables de entorno. Spec: `../docs/superpowers/specs/2026-10-14-cobros-a-planes-de-plataforma-diseno.md`; despliegue: `../docs/deploy.md` §20.

- Variables: `PUBLIC_API_BASE_URL` (base de la URL del webhook, por defecto `https://api.${APP_BASE_DOMAIN}`), `BILLING_PAYPAL_API_BASE_URL` (solo pruebas), `APP_BILLING_ENFORCE_PLAN` (`app.billing.enforce-plan`, por defecto `true`; `false` desactiva todos los límites del plan, solo para pruebas), `app.billing.reconcile-delay` / `reconcile-initial-delay` y `app.rate-limit.checkout-per-minute`.
- Pruebas: el perfil `test` fija `app.billing.enforce-plan=false` (los tests que no hablan de planes no chocan con el tope de Gratis); las pruebas de cobros lo activan con `BillingTestSupport`. PayPal se simula con `FakePayPal` (`src/test/java/.../support/FakePayPal.java`, un `HttpServer` local con oauth, productos, planes, suscripciones, verificación y registro de webhooks) y se apunta con `app.billing.paypal.api-base-url`. El estado del fake es global a la JVM: `FakePayPal.get().reset()` en cada `@BeforeEach`.
- Humo contra un despliegue: `TENANT=https://<slug>.aulasvirtuales.cloud API=https://api.aulasvirtuales.cloud ../infra/smoke-billing.sh` (las rutas de institución van por el BFF: el host `api.` no resuelve institución).

## Membresías (módulo `membership`)

Una institución en modo comunidad vende una membresía mensual de toda la institución (spec `../docs/superpowers/specs/2026-10-14-cobros-b-membresias-de-institucion-diseno.md`, ADR `../memory/decisions/0067-membresia-de-institucion-matricula-por-membresia-y-libro-mayor.md`; despliegue: `../docs/deploy.md` §24). El modelo (V30, tablas globales y sin RLS a propósito): `membership_offer` (una por institución: precio, título, beneficios, plan de PayPal del precio), `member_subscription` (una abierta por usuario; el precio se conserva al contratar) y `ledger_entry` (libro mayor de solo añadir, un asiento por pago y tipo; saldo disponible = asientos con `available_at <= now()`, retención `billing.hold_days`).

- **SPI síncrona, sin oyentes transaccionales:** `billing.PayPalSubscriptionHandler` es la interfaz con la que `billing` entrega a `membership` el webhook de PayPal, los reembolsos y el barrido; `billing` no depende de `membership` (solo lee `ledger_entry` para anotar un segundo reembolso parcial). El HTTP de PayPal nunca va dentro de una transacción de BD; el repaso y el barrido corren sin transacción exterior bajo el candado de sesión (`SessionAdvisoryLock`, también `membership:plan:<institución>` al crear el plan de PayPal).
- **Matrícula `MEMBERSHIP`:** un método de matrícula por curso, sincronizado desde `enrollment` (que consulta `membership.Memberships`; `membership` no depende de `enrollment`): al activarse una membresía matricula en los cursos visibles, al vencer suspende conservando el progreso, y el repaso periódico repara lo que falte.
- **Alta pública:** `/api/public/membership` (oferta pública), `join`, `return` y `confirm`, con cuenta PENDING hasta que PayPal aprueba (precio > 0) o el correo se confirma (precio 0). Límites: `app.rate-limit.membership-join-per-minute` (5) y `membership-public-per-minute` (30) por IP, y 30 altas por institución y hora (contadas en BD).
- **Pruebas:** `MembershipTestSupport` hereda de `BillingTestSupport` (mismo contexto de Spring: no se añaden contextos) y `paypal_event` es global, así que cada prueba usa ids de evento únicos y limpia lo que crea.
- Humo contra un despliegue: `TENANT=https://<slug>.aulasvirtuales.cloud API=https://api.aulasvirtuales.cloud ../infra/smoke-membership.sh`.

## Retiros (módulo `withdrawal`)

La institución en modo comunidad retira su saldo disponible del libro mayor de B (spec `../docs/superpowers/specs/2026-10-14-cobros-c-retiros-diseno.md`; despliegue: `../docs/deploy.md` §25). El modelo (V31, tablas globales y sin RLS a propósito): `withdrawal` (una solicitud abierta por institución, bruto = comisión + neto) y `withdrawal_event` (historial de solo añadir); los asientos van en `ledger_entry` de B (`withdrawal_id`, un asiento por retiro y tipo).

- **Depende de `membership.Ledger`:** el saldo y los asientos se leen y escriben con el libro mayor de B; toda transición es una transacción corta cuya primera sentencia es el candado `withdrawal:tenant:<institución>`. Las escrituras `SALE`/`REFUND` de B no toman ese candado: un reembolso simultáneo puede dejar el saldo negativo (aceptado por la spec).
- **Destinos cifrados:** el destino (PayPal o banco) se cifra con `SecretBox` y `SETTINGS_MASTER_KEY` (contexto = institución + retiro) antes de abrir la transacción; sin clave, `WITHDRAWAL_UNAVAILABLE` (503). Solo el portal (`PLATFORM_ADMIN`, host de plataforma) lo descifra y cada lectura queda en `platform_audit` y en `withdrawal_event`. Cambiar la clave deja los destinos ilegibles (sin rotación).
- **Pago fuera del sistema:** el portal aprueba, rechaza o marca pagado con una referencia única; el sistema no mueve dinero.
- **Pruebas:** `WithdrawalTestSupport` hereda de `BillingTestSupport` (mismo contexto de Spring: no se añaden contextos); cada prueba limpia lo que crea (tablas globales compartidas).
- Humo contra un despliegue: `API=https://<slug>.aulasvirtuales.cloud PUBLIC_API=https://api.aulasvirtuales.cloud [ADMIN_API=… PLATFORM_TOKEN=…] ../infra/smoke-withdrawals.sh`. Las rutas de la institución se prueban por el BFF (`/bff/tenant/**`); el cierre de `/api/platform/withdrawals` (devuelve el destino descifrado) se sondea directamente contra `PUBLIC_API`, y sin él el script dice «NO COMPROBADO».
