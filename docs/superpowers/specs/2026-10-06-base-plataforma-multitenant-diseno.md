# Base de la plataforma Aulas Virtuales v2 — Diseño (backend)

> Documento de diseño que alimenta el plan `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md`.
> Fuente de criterio: estudio de Moodle 5.0.11 en `memory/knowledge/moodle/` (ver `moodle-sintesis-nueva-plataforma`, `moodle-autenticacion-sesiones`, `moodle-ux-temas-navegacion`, `moodle-profundo-diseno-equivalente-spring-postgresql`, `moodle-file-api-repositorios-contentbank-h5p`) y ADR 0001–0012 en `memory/decisions/`.

## 1. Alcance de esta fase

**Entra (solo backend):**
- Monorepo con `backend/` (Spring Boot), `infra/` (Docker, Caddy, compose) y `docs/`. `frontend/` (Next.js) queda reservado; no se diseña UI.
- Multi-tenant por fila (`tenant_id`) con **Row Level Security** de PostgreSQL como defensa en profundidad.
- Registro de instituciones (tenants) con elección de **subdominio** `slug.aulasvirtuales.cloud` y, opcionalmente, **dominio propio** verificado por DNS.
- Resolución de tenant por `Host` en cada petición (stateless).
- Identidad: usuarios por tenant, contraseñas Argon2id, política de contraseñas y bloqueo por intentos configurables por tenant.
- Autenticación local (email/usuario + contraseña) con JWT de acceso + refresh token rotatorio; SPI `AuthMethod` para añadir OIDC/LDAP/SAML después.
- Autorización base: modelo rol × capability × nodo de alcance (ADR-0003) con un solo nivel de nodo (SYSTEM del tenant) por ahora, pero con el algoritmo completo (más cercano gana, `PROHIBIT` absoluto, rol implícito AUTHENTICATED).
- Temas: catálogo global de temas definidos como **tokens de diseño JSON**; cada tenant elige uno y lo personaliza (overrides validados, logo, favicon, CSS extra acotado). El frontend consume `GET /api/public/theme`.
- Almacenamiento: nada en disco; port `ObjectStorage` sobre S3 (AWS SDK v2) compatible con MinIO, Cloudflare R2 y GCS interop; subida por URL prefirmada.
- i18n: resolución de locale (usuario → `Accept-Language` → tenant) y mensajes de error/correo localizados (`es`, `en`).
- Operación: Dockerfile, compose de desarrollo y de servidor único (Caddy con TLS bajo demanda), probes para Cloud Run, logs JSON con `tenant_id`.

**No entra:** cursos, matrícula, actividades, calificaciones, frontend, OIDC real, correo SMTP real (solo port + adaptador de log), Redis (se documenta cuándo hace falta), pagos, IA.

## 2. Stack y restricciones globales

| Área | Decisión |
|---|---|
| Lenguaje / runtime | Java 21 (Temurin), hilos virtuales activados |
| Framework | Spring Boot **4.x** (última GA disponible en start.spring.io al ejecutar; 4.1.x esperado), Spring Modulith 2.x, Spring Security 7, Spring Data JPA (Hibernate 7) |
| Build | Maven 3.9 con wrapper (`./mvnw`) |
| BD | PostgreSQL 17 (`ltree`, `pgcrypto`), Flyway, FK y `CHECK` reales, `timestamptz`, `jsonb` (ADR-0002) |
| Tests | JUnit 5, Testcontainers (`postgres:17-alpine`, MinIO), `MockMvcTester`, cobertura de integración obligatoria para RLS y auth |
| Almacenamiento | AWS SDK v2 `s3` + `S3Presigner`; `forcePathStyle` configurable |
| API | REST + OpenAPI (springdoc 3.x), errores RFC 9457 (`ProblemDetail`) localizados, paginación `page/size` con tope 200 (ADR-0007) |
| Despliegue | Imagen `eclipse-temurin:21-jre`; puerto por variable `PORT` (Cloud Run); `server.forward-headers-strategy=framework`; sin estado en memoria que importe (caches locales con TTL ≤ 60 s) |
| Dominio base | `aulasvirtuales.cloud`; hosts de plataforma: `aulasvirtuales.cloud`, `www.aulasvirtuales.cloud` (+ `localhost` en dev) |
| Idiomas | `es` (por defecto) y `en`; claves en `messages*.properties`; fácil añadir `pt` |

Reglas de código:
- Paquete raíz `cloud.aulasvirtuales.lms`; un paquete de primer nivel por módulo Modulith: `shared` (abierto), `tenancy`, `identity`, `access`, `auth`, `theming`, `storage`, `platform`. Lo público de un módulo vive en su paquete raíz; lo demás en `internal`.
- Todo acceso a tablas con `tenant_id` pasa por JPA/`EntityManager` (así Hibernate fija `app.tenant_id` en la conexión). `JdbcClient` directo solo para tablas globales.
- Nunca `ddl-auto`; esquema solo por Flyway. Nunca `System.out`; SLF4J.
- IDs `uuid` generados en la aplicación (`UUID.randomUUID()`), salvo `scope_node` (`bigint identity`, por `ltree`).

## 3. Multi-tenancy

- **Tablas globales** (sin RLS): `tenant`, `tenant_domain`, `platform_user`, `theme`, `capability`.
- **Tablas por tenant** (con `tenant_id uuid NOT NULL` + RLS `ENABLE` + `FORCE`): `app_user`, `refresh_token`, `password_reset_token`, `tenant_auth_method`, `scope_node`, `role`, `role_capability`, `role_assignment`, `tenant_theme`, `asset`.
- Política RLS única: `USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant())`, donde `app_current_tenant()` = `NULLIF(current_setting('app.tenant_id', true), '')::uuid`.
- La aplicación fija `app.tenant_id` por conexión con `set_config(..., false)` desde un `MultiTenantConnectionProvider` de Hibernate y lo limpia al devolver la conexión al pool. Las entidades por tenant llevan `@TenantId UUID tenantId`; Hibernate añade el filtro y rellena la columna al insertar.
- `TenantContext` (ThreadLocal): `current()`, `set/clear`, `runAs(tenantId, supplier)`. Sentinela `PLATFORM = 00000000-0000-0000-0000-000000000000` cuando la petición llega por un host de plataforma: ninguna fila de tenant es visible.
- Cambiar de tenant dentro de una transacción abierta **no** cambia la conexión: `runAs` siempre se combina con `@Transactional(propagation = REQUIRES_NEW)`.

## 4. Resolución de host, subdominios y dominios propios

- Normalización: `Host` (o `X-Forwarded-Host` vía `ForwardedHeaderFilter`) → minúsculas, sin puerto, sin punto final.
- Si el host ∈ `platformHosts` → contexto PLATFORM (registro, login de administradores de plataforma, API `/api/platform/**`).
- Si no → `tenant_domain.hostname = host` y `verification_status = VERIFIED` → tenant. Caché Caffeine 60 s por host (positivo y negativo). Desconocido → `404 application/problem+json` tipo `tenant-not-found`.
- **Registro**: el slug es obligatorio siempre (identificador interno y acceso de respaldo `slug.aulasvirtuales.cloud`, verificado automáticamente). El dominio propio es opcional y nace `PENDING` con un token; la respuesta incluye las instrucciones DNS.
- **Verificación de dominio propio**: registro `TXT` en `_aulasvirtuales-verify.<dominio>` con valor `av-verify=<token>`; `POST /api/tenant/domains/{id}/verify` consulta DNS (port `DnsVerifier`, implementación JNDI) y pasa a `VERIFIED`. El tenant puede marcar un dominio `VERIFIED` como primario.
- **TLS**: en servidor único, Caddy emite certificados bajo demanda y pregunta a `GET /internal/tls/allow?domain=` (200 solo para `*.aulasvirtuales.cloud` o dominios `VERIFIED`). En Cloud Run, el mismo endpoint sirve a Cloudflare for SaaS / Certificate Manager; el wildcard se gestiona en el balanceador o en Cloudflare. Nada de esto vive en disco.
- Slug: `^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])?$`, mínimo 3 caracteres, lista de reservados (`www`, `api`, `app`, `admin`, `mail`, `static`, `cdn`, `assets`, `status`, `docs`, `auth`, `login`, `platform`, `internal`).

## 5. Identidad y autenticación

- `app_user`: único `(tenant_id, lower(email))` y `(tenant_id, username)`; `password_hash` nulo para métodos externos; `auth_method` (`LOCAL` por defecto); `status` (`ACTIVE`, `SUSPENDED`, `PENDING`); `locale`, `timezone`; contadores de bloqueo (`failed_login_count`, `last_failed_login_at`, `locked_until`).
- Contraseñas: `DelegatingPasswordEncoder` con `argon2` por defecto (`Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8()`) y `bcrypt` aceptado; re-hash transparente en login si el prefijo no es `{argon2}` (lección de `update_internal_user_password`).
- Política y bloqueo leídos de `tenant.settings` (jsonb) con valores por defecto: `password.minLength=8`, `requireDigit=true`, `requireUpper=false`, `requireSymbol=false`; `lockout.threshold=5`, `windowMinutes=30`, `durationMinutes=30` (ventana deslizante, igual que Moodle). El contador se persiste en transacción `REQUIRES_NEW` para sobrevivir al fallo de login.
- Tokens: JWT **RS256** (clave privada por variable `AUTH_JWT_PRIVATE_KEY_PEM`, PKCS#8; si falta en perfil `dev` se genera una efímera con WARN), `kid` + `GET /.well-known/jwks.json`. Acceso 15 min con claims `sub` (userId), `tid` (tenantId), `kind` (`user`|`platform`), `locale`, `iss` = `https://<host>`. Refresh opaco (32 bytes aleatorios) guardado como SHA-256, 30 días, rotación con `family_id` y detección de reutilización (revoca la familia).
- Un token emitido para el tenant A no vale en el host del tenant B: el conversor JWT compara `tid` con `TenantContext` y responde 401.
- SPI `AuthMethod { String code(); AuthOutcome authenticate(AuthRequest) }`; registro `AuthMethodRegistry`; `tenant_auth_method` habilita métodos por tenant con `config jsonb`. Solo `LocalPasswordAuthMethod` en esta fase. El flujo de login replica el de Moodle: buscar usuario → suspendido → bloqueado → `AuthMethod` → política de contraseña → re-hash → registrar éxito.
- Recuperación: `password_reset_token` (hash, 1 h, un solo uso); `EmailSender` port con `LoggingEmailSender` (dev/test); plantillas localizadas vía `MessageSource`.
- Login de plataforma: mismo `POST /api/auth/login` en host de plataforma autentica `platform_user`; su JWT lleva `kind=platform` y autoridad `PLATFORM_ADMIN`. Primer administrador por variables `PLATFORM_ADMIN_EMAIL`/`PLATFORM_ADMIN_PASSWORD` al arrancar si no existe ninguno.
- Límite por IP (Caffeine, por instancia): 20 logins/min, 5 registros/min, 5 solicitudes de reset/min. Cuando haya clúster, mover a Redis (ADR).

## 6. Autorización (acceso)

- Tablas: `scope_node(id bigint, tenant_id, level smallint, ref_id uuid, path ltree, version)`, `role(id, tenant_id, code, name, archetype)`, `capability(code pk, component, risk)` global, `role_capability(role_id, capability_code, node_id, permission ∈ {1 ALLOW, -1 PREVENT, -1000 PROHIBIT})`, `role_assignment(user_id, role_id, node_id, source_type, source_id)`.
- Algoritmo `PermissionService.has(userId, capability, nodeId)`: cadena = nodo + ancestros (`path @>`); roles del usuario = asignaciones en la cadena ∪ rol con `archetype = AUTHENTICATED`; para cada rol, permiso del nodo **más cercano**; si algún rol tiene `PROHIBIT` en la cadena → `false`; si alguno tiene `ALLOW` más cercano → `true`; si no → `false`. Caché Caffeine por `(tenant, user)` 60 s, invalidada al cambiar asignaciones.
- Capabilities base: `tenant:settings:manage`, `tenant:domains:manage`, `tenant:theme:manage`, `users:view`, `users:manage`, `roles:manage`, `assets:upload`.
- Al provisionar un tenant: nodo SYSTEM (`level=10`), rol `admin` (todas ALLOW), rol `user` (`archetype=AUTHENTICATED`, sin capabilities de gestión), administrador inicial con `admin` en SYSTEM (`source_type='provisioning'`).
- Uso en controladores: `@PreAuthorize("@perm.has('users:manage')")` (evalúa en el nodo SYSTEM del tenant actual). Endpoints de plataforma: `@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")`.

## 7. Temas

- `theme(code pk, name, description, tokens jsonb, version int, enabled bool)`: catálogo global, sembrado por Flyway con `aurora` (azul), `campus` (verde), `slate` (neutro oscuro), `sunset` (cálido).
- Forma de `tokens`: `colors{primary,onPrimary,background,surface,text,muted,accent,danger,success}`, `typography{fontFamily,headingFontFamily,baseSizePx}`, `shape{radiusPx}`, `layout{navStyle: sidebar|topbar, density: comfortable|compact}`, `darkMode: auto|light|dark`.
- `tenant_theme(tenant_id pk, theme_code, overrides jsonb, logo_asset_id, favicon_asset_id, custom_css text ≤ 20 000 chars)`; `overrides` validados por `ThemeOverridesValidator` (solo claves conocidas; colores `^#[0-9a-fA-F]{6}$`; `radiusPx` 0–32; `baseSizePx` 12–20) y fusionados en profundidad sobre `tokens`.
- `GET /api/public/theme` devuelve `{themeCode, tokens(merged), logoUrl, faviconUrl, customCss, version}` con `ETag` (hash del cuerpo) y `Cache-Control: public, max-age=60`.
- Equivalente a `themeorder` de Moodle (tema por curso/categoría) se añadirá cuando existan esos contextos; la resolución queda en un único punto (`ThemeResolver`).

## 8. Almacenamiento

- `asset(id, tenant_id, storage_key unique, content_type, size_bytes, etag, original_filename, visibility PUBLIC|PRIVATE, status PENDING|READY, owner_user_id, created_at)`.
- Clave: `t/<tenantId>/<pub|prv>/<yyyy>/<assetId>` (sin extensión; `pub` = PUBLIC, `prv` = PRIVATE; la política anónima de lectura solo cubre `t/*/pub/*`; el PUT prefirmado firma Content-Type, Content-Length e `If-None-Match: *`). Bucket único configurable; URL pública base configurable (CDN).
- Flujo: `POST /api/tenant/assets/uploads {filename, contentType, sizeBytes, visibility}` → `{assetId, uploadUrl (PUT prefirmado 10 min), headers}`; cliente sube; `POST /api/tenant/assets/{id}/complete` → `headObject` verifica tamaño ≤ 10 MB y `Content-Type` → `READY`; `GET /api/tenant/assets/{id}/url` → URL pública o GET prefirmado 10 min.
- Límite de tipo para logo/favicon: `image/png`, `image/jpeg`, `image/svg+xml`, `image/webp`, `image/x-icon`.

## 9. i18n

- `LocaleResolver` propio: claim `locale` del JWT → `Accept-Language` filtrado por `tenant.supported_locales` → `tenant.default_locale` → `es`.
- `MessageSource` con `messages.properties` (es) y `messages_en.properties`; `ProblemDetail.detail` y mensajes de validación (`{clave}`) localizados; correos localizados.
- `GET /api/public/tenant` expone `defaultLocale` y `supportedLocales` para que Next.js (next-intl) configure su router.

## 10. API (resumen)

| Grupo | Endpoints |
|---|---|
| Público (plataforma) | `POST /api/public/registrations`, `GET /api/public/slugs/{slug}/availability` |
| Público (tenant) | `GET /api/public/tenant`, `GET /api/public/theme` |
| Auth (ambos) | `POST /api/auth/login`, `POST /api/auth/refresh`, `POST /api/auth/logout`, `GET /api/auth/me`, `POST /api/auth/password-reset/request`, `POST /api/auth/password-reset/confirm`, `POST /api/auth/password/change`, `GET /.well-known/jwks.json` |
| Tenant admin | `GET/PUT /api/tenant/settings`; `GET/POST /api/tenant/domains`, `POST /api/tenant/domains/{id}/verify`, `POST /api/tenant/domains/{id}/primary`, `DELETE /api/tenant/domains/{id}`; `GET/POST /api/tenant/users`, `GET/PATCH /api/tenant/users/{id}`, `PUT /api/tenant/users/{id}/roles`; `GET /api/tenant/roles`; `GET /api/tenant/themes`, `GET/PUT /api/tenant/theme`; `POST /api/tenant/assets/uploads`, `POST /api/tenant/assets/{id}/complete`, `GET /api/tenant/assets/{id}/url` |
| Plataforma | `GET/POST /api/platform/tenants`, `GET /api/platform/tenants/{id}`, `POST /api/platform/tenants/{id}/suspend`, `POST /api/platform/tenants/{id}/activate` |
| Interno / ops | `GET /internal/tls/allow?domain=`, `/actuator/health/{liveness,readiness}`, `/v3/api-docs`, `/swagger-ui` |

Errores: `application/problem+json` con `type` (`https://aulasvirtuales.cloud/problems/<code>`), `title`, `status`, `detail` localizado, `code`, `errors[]` en validación.

## 11. Despliegue

- `infra/docker-compose.dev.yml`: `postgres:17`, `minio` (+ creación de bucket), app opcional.
- `infra/docker-compose.prod.yml`: `caddy` (imagen propia con plugin DNS Cloudflare para el wildcard, `on_demand_tls` con `ask`), `app` (réplicas escalables), `postgres`, `minio` (o S3 externo). Variables en `.env`.
- Cloud Run: misma imagen; `PORT`; Cloud SQL por conector o IP privada; GCS con interoperabilidad S3 o R2; dominios por Cloudflare for SaaS o LB + Certificate Manager; `min-instances ≥ 1` para evitar arranque en frío en login.
- Probes: `management.endpoint.health.probes.enabled=true`, `server.shutdown=graceful`.

## 12. Decisiones nuevas (ADR a crear como propuesta)

- ADR-0013 Multi-tenancy por fila con RLS forzada y `@TenantId`.
- ADR-0014 Resolución por host, slug obligatorio + dominio propio verificado por TXT, TLS bajo demanda.
- ADR-0015 Autenticación stateless JWT RS256 + refresh rotatorio, SPI `AuthMethod`.
- ADR-0016 Temas como tokens de diseño JSON con overrides validados.
- ADR-0017 Almacenamiento exclusivo en S3 con URLs prefirmadas.
