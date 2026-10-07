---
tipo: conocimiento
actualizado: 2026-10-06
tags: [conocimiento, aprendizajes]
---

# Aprendizajes

Registro de lecciones y conocimiento acumulado.

## 2026-10-06
- Stack inicial: Spring Boot + PostgreSQL + Next.js (compatible Cloudflare Pages). Nuevas tecnologías se registrarán aquí.

- Moodle 5.0.11 (estudio del código): monolito PHP ~1,5 M LOC, 487 tablas, ~755 funciones web service. Su esquema **no crea FKs** (`$foreign_keys=false`), usa EAV/CSV/epoch int; su valor es el dominio. Detalle: [[moodle-sintesis-nueva-plataforma]].
- Moodle 5.0 eliminó `mod_chat`, `mod_survey`, Atto, Oracle, auth CAS/MNet; añadió `mod_subsection`, `mod_qbank` (bancos en contexto de módulo), router Slim `/api/rest/v2`, subsistemas `ai/`, `sms/`, `communication/`, penalización de calificación (`gradepenalty_duedate`).
- Core de Moodle **no** incluye certificados, Stripe, Elasticsearch ni proveedor OAuth2.
- Método: shallow clone de `MOODLE_500_STABLE` + 7 agentes en paralelo por área, escribiendo notas directamente en el vault.
- Verificado ejecutando Moodle: 487 tablas, **0 FKs reales**, 756 capabilities, 754 funciones web service, 1 767 ajustes de admin. Crear una actividad crea a la vez `course_modules`, la fila de la actividad y su `grade_item`; un intento de quiz es un log append-only (`todo → complete → gradedright/gaveup`) y publica la nota al libro en la misma petición. ([[moodle-huella-datos-por-flujo]])
- Trampas de instalación: `max_input_vars≥5000`, el instalador descarga idiomas de Internet, el generador de datos exige `debug=DEVELOPER`. ([[moodle-laboratorio-ejecucion-real]])
- Corrección: en matrícula manual `role_assignments.component` queda vacío; sólo los plugins con `roles_protected()` (cohort, meta…) llevan dueño `enrol_x`.

- **Capacidad medida (4 vCPU):** ~93 ms de CPU por petición (58 PHP + 33 PostgreSQL), ~41 req/s, ≈10 usuarios activos por vCPU a ritmo de 15 s; los workers de PHP no ayudan (CPU-bound); login ~25/s como máximo. ([[moodle-prueba-carga-capacidad]])
- El cron de Moodle se queda vivo `cron_keepalive`=180 s; en un sitio vacío el trabajo real fueron 17 s, casi todo compilar SCSS. ([[moodle-cron-colas-observado]])
- Casos dorados verificados: gradebook 96/102, permisos+restricciones 119/120; la lógica numérica de Moodle es fiable y reutilizable como oráculo. ([[moodle-requisitos-verificados-y-cobertura]])
- Moodle restore/copia con usuarios no escala (455–515 s para 1 506 usuarios y 2 301 intentos), sin rollback ni reanudación. ([[moodle-ejecucion-backup-restore]])
- Higiene: los agentes pueden dejar credenciales de laboratorio en el repo (tokens); revisar `git ls-files` antes de cada push.

- **Ablación (4 vCPU):** conexiones PG persistentes +46 %/+90 %, `debug=0` +11 %, log apagado +4 %; Redis local no acelera (sesiones −6 %, MUC −13 %): sirve para compartir estado entre nodos. ([[moodle-prueba-carga-ablacion-optimizaciones]])
- Las cachés de Moodle enmascaran datos dañados (categoría de preguntas inexistente) hasta el primer arranque en frío; no hay FKs que lo impidan.
- App móvil oficial: contrato duro por lista de funciones de `get_site_info`; Moodle devuelve errores con HTTP 200 y la app los detecta por `exception`. ([[moodle-profundo-app-movil-arquitectura-login]])
- Estado oficial a 2026-10-06: 5.0 sin soporte de seguridad desde 2026-10-05; 5.3 LTS vigente; ciclo semestral. Router es de 4.5, `public/` de 5.1. ([[moodle-profundo-notas-version-5x-roadmap]])
- Frontend de Moodle: ~1,3 MB por página y bundle AMD de 3,67 MB descargado varias veces; accesibilidad sólida pero con fallos 2.5.3/2.5.8/1.4.10/2.4.3. ([[moodle-ejecucion-frontend-rendimiento-navegador]], [[moodle-ejecucion-accesibilidad-wcag]])
- Motor de preguntas: estado ≠ nota (adaptive, interactive, CBM), la unidad equivocada solo penaliza, el intento conserva su versión. ([[moodle-validacion-motor-preguntas]])

Volver a [[00-index]] · [[estado-actual]]

## 2026-10-06 — Diseño de la base backend
- La trampa de Moodle a evitar primero no es funcional sino operativa: sesión en servidor + archivos en disco impiden escalar horizontalmente. La base se diseñó stateless desde el día 1 (JWT, S3, caches con TTL) antes de pensar en cursos.
- Multi-tenancy: `tenant_id` + RLS **forzada** cuesta poco y convierte un bug de consulta en "cero filas" en vez de fuga de datos; la condición es que todo acceso a tablas de tenant pase por la conexión que fija `app.tenant_id` (JPA), nunca por `JdbcClient`.
- Registro de instituciones: exigir siempre el slug y tratar el dominio propio como añadido verificable evita que una institución quede sin acceso si su DNS falla, y permite verificar TXT sin bloquear el alta.
- Spring Boot 4 cambia nombres de starters y paquetes de test: el plan genera el proyecto con Initializr en lugar de fijar coordenadas a mano.

## 2026-10 — Base backend multi-tenant
- **RLS + Hibernate**: `MultiTenantConnectionProvider` fija `app.tenant_id` con `set_config(..., false)` y lo limpia al devolver la conexión; `FORCE ROW LEVEL SECURITY` filtra incluso al dueño de la tabla. `JdbcClient` no pasa por ahí → ve cero filas: regla "tablas con `tenant_id` solo vía JPA".
- Spring Boot 4.1.1 **no** auto-cablea `CurrentTenantIdentifierResolver`/`MultiTenantConnectionProvider`: hizo falta un `HibernatePropertiesCustomizer` (`HibernateMultiTenancyConfig`).
- Los superusuarios de Postgres ignoran RLS incluso con `FORCE`: el runtime usa el rol `aulas_app` (NOSUPERUSER NOBYPASSRLS), Flyway el rol dueño, y `RlsRoleGuard` aborta el arranque si el rol es superuser/bypassrls.
- **`runAs` y transacciones**: `TenantContext.runAs` debe ENVOLVER la transacción (`runAs(t, () -> txTemplate.execute(...))`); dentro de un método ya `@Transactional` no cambia el tenant de la sesión Hibernate (aplica a inicializadores de aprovisionamiento, `PermissionService.initializeTenant`, `ThemeService.initializeTenant`).
- **Lanzar + persistir no conviven**: marcar un estado y lanzar una excepción en la misma tx se revierte. Contadores de login con `REQUIRES_NEW` en un bean aparte; revocación de familia de refresh con `noRollbackFor = DomainException`; en otros casos (verificación de dominio, assets rechazados) se acepta no persistir.
- Los caches locales (host→tenant, permisos, `TenantInfo`) se invalidan `afterCommit`, nunca dentro de la tx.
- Las carreras check-then-insert (slug, dominio, usuario, `tenant_theme`) se cierran con `saveAndFlush` + captura de `DataIntegrityViolationException` → 409; las rotaciones (refresh, reset token) con UPDATE condicional atómico (`where revoked_at is null`).
- **Spring Boot 4**: generar con Initializr para obtener los starters correctos (`-webmvc`, `-test` separados); Initializr devolvió `4.1.1.RELEASE` (inexistente en Maven Central) → usar `4.1.1`; `search.maven.org` está desactualizado, consultar `maven-metadata.xml` en repo1. `@AutoConfigureMockMvc` vive ahora en `org.springframework.boot.webmvc.test.autoconfigure`; `MockMvcTester` + AssertJ es la forma cómoda de probar.
- **Testcontainers 2**: artefacto `testcontainers-minio`, clase `org.testcontainers.postgresql.PostgreSQLContainer`; la imagen `minio/minio` ya no existe en Docker Hub → `chainguard/minio`.
- **Modulith**: las interfaces de extensión (`TenantInitializer`, `AuthMethod`, `DnsVerifier`, `EmailSender`) viven en el paquete raíz del módulo dueño o en `shared`; `ApplicationModules.verify()` atrapa ciclos pronto. Su observability (añadida por Initializr) proxyaba `ProblemAdvice` con CGLIB y rompía `ResponseEntityExceptionHandler` (método final) → se eliminó.
- **Rate limit** sobre `getRequestURI()` se evade con percent-encoding → usar `UrlPathHelper.getPathWithinApplication`.
- Un `Bearer` obsoleto rompe endpoints `permitAll` (incl. `/refresh`) → `BearerTokenResolver` que ignora la cabecera en login/refresh/reset/public.
- **Objetos S3**: prefijos `pub/`/`prv/` con política anónima solo en `t/*/pub/*`; `contentLength` firmado en el PUT y `If-None-Match: *` contra sobrescritura ([[0017-almacenamiento-s3]]).
- **Theming**: `fontFamily` por allowlist y `CustomCssPolicy` (rechaza `<`, `@import`, `\`, etc.); el frontend debe aplicar CSP ([[0016-temas-tokens]]).
- **Operación**: prod arranca con `LoggingEmailSender` (solo destinatario/asunto) hasta que exista un proveedor real; `/internal/*` solo accesible por Caddy vía listener interno con `X-Internal-Token`.
- **Lecciones Moodle aplicadas**: orden de `authenticate_user_login` (usuario → suspendido → bloqueado → contraseña), ventana deslizante de bloqueo, re-hash transparente, `PROHIBIT` absoluto en la cadena de nodos, rol implícito AUTHENTICATED ([[moodle-autenticacion-sesiones]], [[moodle-profundo-diseno-equivalente-spring-postgresql]]).
