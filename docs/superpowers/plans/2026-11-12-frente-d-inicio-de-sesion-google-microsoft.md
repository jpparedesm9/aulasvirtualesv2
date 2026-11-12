# Frente D: inicio de sesión con Google y Microsoft — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que cada institución active «Entrar con Google» y «Entrar con Microsoft» junto a la contraseña, con alta abierta por defecto o cerrada a sus dominios.

**Architecture:** El backend hace OIDC (código + PKCE) directamente con Google y Microsoft usando las aplicaciones de la plataforma; el regreso llega a una ruta central del dominio principal, que valida el ID token, resuelve la cuenta en la institución del flujo y devuelve a la institución un pase de un solo uso atado al navegador; el BFF de la institución canjea el pase por la sesión de siempre. Configuración por institución en `tenant_auth_method`; credenciales cifradas en el portal de la plataforma.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, PostgreSQL 17 con RLS forzada, Flyway; `nimbus-jose-jwt` (ya transitivo, se declara explícito); Next.js 16 BFF en Cloudflare Workers, next-intl, Vitest + vitest-axe, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-12-frente-d-inicio-de-sesion-google-microsoft-diseno.md` (aprobada; ADR-0114). Léela entera: este plan argumenta desde ella y no repite sus reglas.

## Global Constraints

- Solo proveedores `google` y `microsoft`; códigos exactos en minúsculas en API, `tenant_auth_method.method_code` y URLs.
- Ingreso siempre híbrido: nada de este frente desactiva usuario y contraseña ni cambia `LocalPasswordAuthMethod`.
- `config` de `tenant_auth_method`: `{"signup": "ANYONE" | "DOMAINS" | "NONE", "domains": [...]}`; por defecto al activar: `ANYONE`, `[]`. `DOMAINS` exige ≥ 1 dominio; ≤ 20 dominios; sin comodines; nunca `gmail.com`, `googlemail.com`, `outlook.com`, `hotmail.com`, `live.com`, `msn.com`, `yahoo.com`, `icloud.com`, `proton.me`, `protonmail.com`.
- Microsoft: authority `https://login.microsoftonline.com/common/v2.0`; cuentas personales = `tid` `9188040d-6c67-4c5b-b112-36a304b66dad`. Google issuer `https://accounts.google.com`.
- Permisos `openid email profile`; `response_type=code`, `response_mode=query`, PKCE `S256`, `state`, `nonce`, `prompt=select_account`.
- `redirect_uri` = `<app.sso.callback-base-url>/sso/callback/{provider}`; por defecto `https://aulasvirtuales.cloud`; en dev `http://localhost:3000`.
- Caducidades: flujo 10 min; pase 60 s; cookie `av_sso` 10 min, HttpOnly, `SameSite=Lax`, ruta `/bff/sso`, `Secure` según `COOKIE_SECURE`.
- Llamadas al proveedor con tiempo máximo 10 s; JWKS y descubrimiento en caché (1 h).
- Límites por IP y minuto: `/api/auth/sso/start` 60, `/api/public/sso/callback` 60, `/api/auth/sso/exchange` 60.
- Códigos de aviso `sso_error` (exactos): `not_registered`, `suspended`, `pending`, `no_seats`, `linked_elsewhere`, `domain_not_allowed`, `cancelled`, `not_enabled`, `failed`.
- Ajustes de plataforma: `auth.google.client_id`, `auth.google.client_secret` (secreto), `auth.microsoft.client_id`, `auth.microsoft.client_secret` (secreto), `auth.microsoft.secret_expires_at` (fecha ISO `YYYY-MM-DD`); aviso en la consola ≤ 30 días antes.
- Migración nueva `V54__sso.sql` con cabecera `-- compat: additive`; mantener en sincronía `RlsInvariantTest.EXPECTED`, exclusiones de `BackupFlowTest`, `MigrationHeaderTest`, `MessageBundlesTest`, `ModularityTest`.
- Nunca registrar tokens, secretos, `code`, pases ni correos completos (enmascarar `m***@dominio`).
- Textos es/en con paridad; a11y (axe) y sin desbordamiento a 320 px en cada pantalla nueva o tocada.
- Errores de validación: código `VALIDATION` (HTTP 422), como el resto del repo.
- Presupuesto de bundle: no subir límites de ruta; si hace falta, un límite por ruta con comentario y se dice en el informe.

## Review Focus

1. **Doble clic o pestaña duplicada en «Entrar con Google»** — dos flujos para el mismo navegador: el segundo `start` sustituye la cookie `av_sso`; el primer regreso debe acabar en `failed` limpio, nunca en sesión de otro flujo. Prueba en Tarea 6.
2. **Regreso tras 10 min o con `state` ya usado (atrás del navegador)** — aviso `failed` en la institución correcta, sin 500. Prueba en Tarea 6.
3. **Correo con mayúsculas o espacios distinto del registrado** (`Maria@Colegio.edu.ec` vs `maria@colegio.edu.ec`) — debe reconocer la cuenta. Prueba en Tarea 5.
4. **`next` malicioso** (`//evil.com`, `https://evil.com`, `/\evil`) en el inicio — termina en `/`. Prueba en Tarea 8.
5. **Institución que desactiva el proveedor entre el inicio y el regreso** — el regreso termina en `not_enabled`, sin crear cuenta. Prueba en Tarea 6.

---

### Task 1: Esquema V54 y almacenes

**Files:**
- Create: `backend/src/main/resources/db/migration/V54__sso.sql`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/sso/domain/{ExternalIdentity,SsoFlow,SsoPass}.java`, `.../sso/repo/{ExternalIdentityRepository,SsoFlowRepository,SsoPassRepository}.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/sso/TenantSignInConfig.java`, `.../sso/TenantSignInStore.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/internal/IdentityBackupContributor.java` (añadir `user_external_identity`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/RlsInvariantTest.java`, `.../backup/internal/BackupFlowTest.java`, `.../auth/internal/sso/SsoStoresTest.java`

**Interfaces:**
- Produces: tabla `user_external_identity(id uuid pk, tenant_id, user_id → app_user ON DELETE CASCADE, provider text CHECK IN ('google','microsoft'), subject text, email_at_link text, linked_at, last_used_at)`, únicos `(tenant_id, provider, subject)` y `(tenant_id, user_id, provider)`, RLS forzada `tenant_isolation`.
- Produces: tablas globales sin RLS `sso_flow(state_hash pk, tenant_id, provider, nonce, code_verifier, return_host, next_path, binding_hash, created_at, expires_at)` y `sso_pass(pass_hash pk, tenant_id, user_id, binding_hash, expires_at, used_at)`, índices por `expires_at`. Se excluyen del respaldo.
- Produces: `record TenantSignInConfig(String provider, boolean enabled, int position, Signup signup, List<String> domains)` con `enum Signup { ANYONE, DOMAINS, NONE }`; `TenantSignInStore.list(): List<TenantSignInConfig>`, `find(String provider): Optional<TenantSignInConfig>` y `save(TenantSignInConfig)` (contexto de la institución; lee/escribe `tenant_auth_method`).
- Produces: `SsoFlowRepository.consumeByStateHash(String): Optional<SsoFlow>` (borra y devuelve en una sentencia, un solo uso); `SsoPassRepository.consume(String passHash, UUID tenantId, Instant now): Optional<SsoPass>` (marca `used_at` solo si no usado y no caducado).

- [ ] **Step 1: Write the failing tests**
  - `RlsInvariantTest.EXPECTED` gana `user_external_identity`; `sso_flow`, `sso_pass` van a la lista de tablas globales permitidas.
  - `BackupFlowTest`: `user_external_identity` se respalda y restaura; `sso_flow`, `sso_pass` en exclusiones.
  - `SsoStoresTest.flowIsConsumedOnce`: guardar un flujo, `consumeByStateHash` dos veces → presente, luego vacío.
  - `SsoStoresTest.passCannotBeUsedTwiceNorAfterExpiry`: `consume` dos veces → presente/vacío; con `now` > `expires_at` → vacío; con otro `tenantId` → vacío.
  - `SsoStoresTest.signInConfigRoundTrip`: `save` de `google` con `DOMAINS` y `["colegio.edu.ec"]`, `find("google")` devuelve lo mismo; otra institución no lo ve.
- [ ] **Step 2: Run** `cd backend && ./mvnw -B -q test -Dtest='RlsInvariantTest,BackupFlowTest,SsoStoresTest,MigrationHeaderTest'` — Expected: FAIL.
- [ ] **Step 3: Implement** la migración (cabecera `-- compat: additive`), entidades, repositorios y `TenantSignInStore` (JSON de `config` con Jackson; ausencia de fila = deshabilitado).
- [ ] **Step 4: Run** lo mismo — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): esquema V54 de vínculos, flujos y pases`

### Task 2: Credenciales de la plataforma (portal)

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingKeys.java`, `.../settings/internal/SettingRegistry.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/internal/web/SsoSettingsController.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/SsoProviders.java` (interfaz pública)
- Create: `frontend/src/app/platform/console/settings/sso/{page.tsx,sso-form.tsx,lazy-sso-form.tsx}` (+ tests), entrada en la navegación de ajustes de la consola
- Modify: `backend/.../auth/internal/security/RateLimitFilter.java` (`/api/platform/settings/sso/test` 10)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/web/SsoSettingsControllerTest.java`

**Interfaces:**
- Produces: `GET /api/platform/settings/sso` → `{google: {clientId, secretSet: bool}, microsoft: {clientId, secretSet: bool, secretExpiresAt: "YYYY-MM-DD"|null, expiresSoon: bool}}`; `PUT` mismo cuerpo con `clientSecret` opcional (vacío = no cambia); `POST /api/platform/settings/sso/test {provider}` → `{ok, detail}` (descubrimiento responde y campos completos).
- Produces: `interface SsoProviders { boolean configured(String provider); }` — `true` si id y secreto existen.

- [ ] **Step 1: Write the failing tests** — `SsoSettingsControllerTest`: `PUT` guarda el secreto cifrado y `GET` nunca lo devuelve (`secretSet: true`); `expiresSoon` verdadero con vencimiento a 30 días y falso a 31; `test` con descubrimiento caído → `ok:false`; sin `PLATFORM_ADMIN` → 403. Frontend: el formulario envía el cuerpo exacto, no muestra secretos, muestra el aviso de vencimiento; axe.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=SsoSettingsControllerTest` y `pnpm vitest run src/app/platform/console/settings/sso` — Expected: FAIL.
- [ ] **Step 3: Implement** siguiendo el patrón de `bunny`/`storage` (claves en `SettingKeys` y `SettingRegistry.DEFINITIONS`, secretos `secret=true`).
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): credenciales de Google y Microsoft en el portal de la plataforma`

### Task 3: Configuración de la institución y métodos públicos

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/sso/web/TenantSignInController.java`, `.../sso/SignInDomains.java`
- Modify: `backend/.../auth/internal/web/PublicAuthMethodsController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/sso/web/TenantSignInControllerTest.java`, `.../sso/SignInDomainsTest.java`

**Interfaces:**
- Consumes: `TenantSignInStore` (T1), `SsoProviders` (T2).
- Produces: `GET /api/tenant/sign-in` → `{providers: [{provider, available: bool, enabled, signup, domains}]}`; `PUT /api/tenant/sign-in/{provider} {enabled, signup, domains}` → mismo elemento; capacidad `tenant:settings:manage`.
- Produces: `SignInDomains.normalize(List<String>): List<String>` (minúsculas, sin espacios, sin duplicados), `SignInDomains.validate(Signup, List<String>)` que lanza `VALIDATION` con detalle por dominio, y `SignInDomains.domainOf(String email): String` (tras la última `@`, minúsculas).
- Produces: `GET /api/public/auth-methods` → `{methods: ["local", ...]}` en orden de `position`; `google`/`microsoft` solo si `configured` y `enabled`.

- [ ] **Step 1: Write the failing tests**
  - `SignInDomainsTest`: `" Colegio.EDU.ec "` → `colegio.edu.ec`; `*.colegio.edu.ec`, `gmail.com`, `hotmail.com`, `no_dominio`, 21 dominios → `VALIDATION`; `DOMAINS` con `[]` → `VALIDATION`; `ANYONE` con `[]` → ok; `domainOf("Ana@Alumnos.Colegio.edu.ec")` → `alumnos.colegio.edu.ec`.
  - `TenantSignInControllerTest`: activar un proveedor no configurado por la plataforma → `VALIDATION` (`available:false`); activar `google` sin `signup` → guarda `ANYONE`; sin `tenant:settings:manage` → 403; `auth-methods` con `google` activado pero sin credenciales → solo `["local"]`; con ambos → `["local","google","microsoft"]` según `position`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='SignInDomainsTest,TenantSignInControllerTest,PublicAuthMethods*'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): configuración de Google y Microsoft por institución`

### Task 4: Cliente OIDC y validación del ID token

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/sso/oidc/{OidcClient,OidcProperties,VerifiedIdentity,IdentityRules,SsoFailure}.java`
- Modify: `backend/pom.xml` (declarar `com.nimbusds:nimbus-jose-jwt`, versión gestionada por Spring Boot), `backend/src/main/resources/application.yml` (`app.sso.*`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/sso/oidc/{OidcClientTest,IdentityRulesTest}.java`

**Interfaces:**
- Produces: `@ConfigurationProperties("app.sso") record OidcProperties(String callbackBaseUrl, String googleIssuer, String microsoftAuthority, Duration timeout, Duration flowTtl, Duration passTtl)` con los valores de Global Constraints (env `SSO_CALLBACK_BASE_URL`, `SSO_GOOGLE_ISSUER`, `SSO_MICROSOFT_AUTHORITY`).
- Produces: `class SsoFailure extends RuntimeException { String code(); }` (códigos de Global Constraints).
- Produces: `OidcClient.authorizationUrl(String provider, String state, String nonce, String codeChallenge): URI`; `OidcClient.exchange(String provider, String code, String codeVerifier, String expectedNonce): VerifiedIdentity` (lanza `SsoFailure("failed")` ante cualquier fallo de red, de token o de validación).
- Produces: `record VerifiedIdentity(String provider, String subject, String email, boolean managed, String hostedDomain, String name)`. `subject`: Google `sub`; Microsoft `tid + ":" + oid`. `managed`: Google con `hd` presente; Microsoft con `tid` distinto del de cuentas personales.
- Produces: `IdentityRules.emailFor(String provider, JWTClaimsSet claims): String` según spec §6 (Google exige `email_verified`; Microsoft organización: `email` si `xms_edov` es verdadero, si no `preferred_username`; Microsoft personal: `email` o `preferred_username`); devuelve el correo en minúsculas y recortado o lanza `SsoFailure("failed")`.
- Issuer de Microsoft: validar `iss == "https://login.microsoftonline.com/" + tid + "/v2.0"` (la metadata de `common` trae `{tenantid}`), con el prefijo de `app.sso.microsoft-authority` en pruebas.

- [ ] **Step 1: Write the failing tests** — con un JWKS y un endpoint de tokens locales (el servidor HTTP de pruebas que ya use el repo; si no hay, `com.sun.net.httpserver.HttpServer` del JDK):
  - `OidcClientTest.authorizationUrlCarriesPkceStateNonceAndSelectAccount` (cada parámetro de Global Constraints y `redirect_uri`).
  - `rejectsBadSignature`, `rejectsWrongAudience`, `rejectsExpired`, `rejectsNonceMismatch`, `rejectsMicrosoftIssuerForOtherTenant`, `providerTimeoutIsFailed` (tiempo configurado bajo en la prueba).
  - `IdentityRulesTest`: Google `email_verified=false` → `failed`; Google con `hd=colegio.edu.ec` → `managed=true`; Microsoft organización sin `xms_edov` usa `preferred_username`; con `xms_edov=true` usa `email`; Microsoft personal → `managed=false`; `"  Maria@Colegio.EDU.ec "` → `maria@colegio.edu.ec`.
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest='OidcClientTest,IdentityRulesTest'` — Expected: FAIL.
- [ ] **Step 3: Implement** con `nimbus-jose-jwt` (fuente JWK remota con caché, `DefaultJWTProcessor`) y `java.net.http.HttpClient` con tiempo máximo.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): cliente OIDC de Google y Microsoft con validación del ID token`

### Task 5: Resolver la cuenta

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/sso/SsoAccountResolver.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/NewUserFromProvider.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/identity/UserAccounts.java`, `.../identity/internal/UserAccountService.java`, `.../identity/internal/domain/AppUser.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/sso/SsoAccountResolverTest.java`

**Interfaces:**
- Consumes: `VerifiedIdentity`, `SsoFailure` (T4), `TenantSignInConfig` (T1), `ExternalIdentityRepository` (T1), `SignInDomains` (T3).
- Produces: `UserAccounts.createFromProvider(NewUserFromProvider n): UserAccount` — `record NewUserFromProvider(String email, String displayName, String locale)`; usuario generado como `MembershipJoinService.username(email)` (moverlo a un helper de `identity` si hace falta), ACTIVE, sin contraseña, pasa por el tope del plan (sin cupo → la excepción que ya usa el tope, que el resolutor traduce a `no_seats`), no publica `UserCreated`.
- Produces: `UserAccounts.touchLastLogin(UUID userId)` — solo `last_login_at`; no toca el bloqueo.
- Produces: `SsoAccountResolver.resolve(UUID tenantId, VerifiedIdentity id, TenantSignInConfig cfg): UUID` (corre con `TenantContext.runAs(tenantId, …)`; lanza `SsoFailure(code)`), en este orden (spec §6–§7):
  1. `DOMAINS` y (`domainOf(email)` ∉ `domains`, o `!managed`, o en Google `hostedDomain` ∉ `domains`) → `domain_not_allowed`;
  2. vínculo `(provider, subject)` → su cuenta, que debe estar ACTIVE (`suspended`/`pending`);
  3. cuenta por correo, sin distinguir mayúsculas: no ACTIVE → `suspended`/`pending` sin vincular; ya vinculada a este proveedor con otro `subject` → `linked_elsewhere`; si no, crea el vínculo;
  4. sin cuenta: `NONE` → `not_registered`; `ANYONE`/`DOMAINS` → `createFromProvider` + vínculo;
  5. al final, `last_used_at` del vínculo y `touchLastLogin`.

- [ ] **Step 1: Write the failing tests** — `SsoAccountResolverTest` (integración con la base de pruebas):
  - `linksExistingAccountByEmailIgnoringCase` (`Maria@Colegio.edu.ec` vs registrada `maria@colegio.edu.ec`; Review Focus 3).
  - `knownSubjectWinsOverEmailChange` (vínculo previo, otro correo → misma cuenta).
  - `refusesSecondSubjectForSameAccountAndProvider` → `linked_elsewhere`.
  - `anyoneCreatesAccountWithoutPasswordAndNoWelcome` (Gmail; sin `UserCreated`; sin roles extra; sin matrícula).
  - `domainsRejectsPersonalAccountWithDomainEmail` (Google sin `hd`) → `domain_not_allowed`; `domainsAcceptsSecondaryDomainWithPrimaryHd` (`ana@alumnos.colegio.edu.ec`, `hd=colegio.edu.ec`, ambos declarados); `domainsRejectsExistingAccountOfOtherDomain` → `domain_not_allowed`.
  - `noneRejectsUnknown` → `not_registered`; `noSeats` → `no_seats`; `suspended`; `pendingIsNotLinked` (y no queda vínculo).
  - `doesNotClearPasswordLockout` (cuenta con `locked_until` futuro sigue bloqueada para la contraseña tras entrar con Google).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=SsoAccountResolverTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): reconocer, vincular o crear la cuenta según la institución`

### Task 6: Inicio, regreso central y canje

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/sso/{SsoService,SsoPurgeJob}.java`, `.../sso/web/{SsoAuthController,SsoCallbackController}.java`
- Modify: `backend/.../auth/internal/SecurityConfig.java`, `.../auth/internal/security/RateLimitFilter.java`, `backend/src/main/resources/application.yml` (`app.rate-limit.sso-*`)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/sso/SsoFlowTest.java`

**Interfaces:**
- Consumes: T1, T3 (`TenantSignInStore`, `SsoProviders`), T4 (`OidcClient`), T5 (`SsoAccountResolver`), `TokenService.issueUserTokens(UUID userId, String locale, String userAgent, String ip)`, `TenantLookup` (host primario; el host de regreso es el de la petición de inicio, ya verificado por `TenantContextFilter`).
- Produces: `POST /api/auth/sso/start {provider, next}` (contexto de institución) → `{authorizationUrl, binding}`; proveedor no disponible → 422 `VALIDATION` con `code: not_enabled`.
- Produces: `POST /api/public/sso/callback {provider, code?, state, error?}` (contexto de plataforma) → `{redirect}`: `https://<returnHost>/bff/sso/finish?pase=<raw>` o `https://<returnHost>/login?sso_error=<code>&next=<next>`; `state` desconocido o caducado → `{redirect: null}`; `error=access_denied` → `cancelled`; otro `error` → `failed`. Antes de resolver, vuelve a leer la configuración: proveedor ya no activo → `not_enabled`.
- Produces: `POST /api/auth/sso/exchange {pase, binding}` (contexto de institución) → mismo `TokenResponse` que `/api/auth/login`; pase inválido, usado, caducado, de otra institución o con otro `binding` → 401 `INVALID_CREDENTIALS`.
- `SsoPurgeJob`: borra flujos y pases caducados cada 5 min (respeta `app.scheduling.enabled`).
- Rutas nuevas en `permitAll` y en el `ignored` del `BearerTokenResolver`; límites de Global Constraints en `RateLimitFilter`.

- [ ] **Step 1: Write the failing tests** — `SsoFlowTest` (MockMvc con hosts de institución y de plataforma, proveedor simulado de T4):
  - `fullFlowIssuesSessionOnTheStartingHost` (subdominio) y `fullFlowOnVerifiedCustomDomain`.
  - `stateIsSingleUse` (segundo regreso → `redirect: null`) y `expiredFlowEndsInFailed` (Review Focus 2).
  - `passIsSingleUseBoundToBrowserAndTenant` (repetido, otro `binding`, otra institución, caducado → 401).
  - `secondStartReplacesBindingFirstReturnFails` (Review Focus 1).
  - `providerDisabledBetweenStartAndReturnGivesNotEnabled` (Review Focus 5; sin crear cuenta).
  - `accessDeniedGivesCancelled`; `nextIsPreservedOnErrors`.
  - `rateLimitsApply` (61.ª petición de `start` por IP en un minuto → 429).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=SsoFlowTest` — Expected: FAIL.
- [ ] **Step 3: Implement** (`state`, `nonce`, `binding`, verificador y pase con `SecureRandom`, 32 bytes en base64url; en base solo su SHA-256, como `TokenService.hash`).
- [ ] **Step 4: Run** — Expected: PASS; y `./mvnw -B -q test -Dtest='ModularityTest,RlsInvariantTest'` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): inicio, regreso central y canje del pase por la sesión`

### Task 7: Vínculos visibles y quitables

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/sso/web/ExternalIdentitiesController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/sso/web/ExternalIdentitiesControllerTest.java`

**Interfaces:**
- Produces: `GET /api/tenant/users/{id}/identities` y `DELETE /api/tenant/users/{id}/identities/{provider}` (capacidad `users:manage`); `GET /api/auth/me/identities` y `DELETE /api/auth/me/identities/{provider}` (la propia cuenta). Elemento: `{provider, emailAtLink, linkedAt, lastUsedAt}` (nunca `subject`).

- [ ] **Step 1: Write the failing tests** — listar y quitar como administrador y como la propia persona; otra persona sin `users:manage` → 403; quitar un vínculo inexistente → 404; tras quitarlo, el siguiente ingreso vuelve a vincular por correo (proveedor simulado).
- [ ] **Step 2: Run** `./mvnw -B -q test -Dtest=ExternalIdentitiesControllerTest` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): ver y quitar los vínculos con Google y Microsoft`

### Task 8: BFF y regreso central en el frontend

**Files:**
- Create: `frontend/src/app/bff/sso/start/[provider]/route.ts`, `frontend/src/app/bff/sso/finish/route.ts`, `frontend/src/app/platform/sso/callback/[provider]/route.ts` (+ tests)
- Modify: `frontend/src/proxy.ts` (el regreso se sirve en el dominio principal en los dos modos del Worker; nunca en una institución), `frontend/src/lib/auth/cookies.ts` (cookie `av_sso`)
- Test: `frontend/src/app/bff/sso/sso.test.ts`, `frontend/src/proxy.test.ts`

**Interfaces:**
- Consumes: endpoints de T6.
- Produces: `GET /bff/sso/start/{provider}?next=` → 302 a `authorizationUrl` con `Set-Cookie: av_sso=<binding>`; `not_enabled` → 302 a `/login?sso_error=not_enabled`.
- Produces: `GET /sso/callback/{provider}` (dominio principal) → 302 a `redirect`, o a `/?sso_error=failed` si es nulo; no fija cookies ni reenvía las del navegador.
- Produces: `GET /bff/sso/finish?pase=` → canje, `applyCookies(sessionCookies(...))`, borra `av_sso`, 302 a `safeNext(next)`; 401 → 302 a `/login?sso_error=failed`.

- [ ] **Step 1: Write the failing tests** — cabeceras exactas de cada ruta; `av_sso` con `HttpOnly`, `SameSite=Lax`, `Path=/bff/sso`, `Max-Age=600`; `next` malicioso (`//evil.com`, `https://evil.com`, `/\evil`) → `/` (Review Focus 4); el regreso en un host de institución → 404; el regreso no reenvía cookies; `finish` sin cookie → `failed`.
- [ ] **Step 2: Run** `pnpm vitest run src/app/bff/sso src/proxy.test.ts src/app/platform/sso` — Expected: FAIL.
- [ ] **Step 3: Implement** reutilizando `postAuth`/`buildUpstreamRequest` y `safeNext`.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): rutas del BFF y regreso central en el dominio principal`

### Task 9: Pantalla de entrada

**Files:**
- Modify: `frontend/src/app/tenant/login/page.tsx`, `frontend/src/components/auth/login-form.tsx`, `frontend/messages/{es,en}.json`
- Create: `frontend/src/components/auth/provider-buttons.tsx` (+ test), logos SVG en `frontend/public/brand/providers/`

**Interfaces:**
- Consumes: `GET /api/public/auth-methods` (T3), leído en el servidor; rutas de T8.
- Produces: botones «Entrar con Google» / «Entrar con Microsoft» (enlaces a `/bff/sso/start/{provider}?next=…`) encima del formulario, con el separador «o»; aviso por `sso_error` en `role="alert"` con estos textos (es; en equivalente):
  - `not_registered`: «Tu cuenta no está registrada en {institución}. Pide a tu institución que te dé de alta.»
  - `suspended`: «Tu cuenta está suspendida.»
  - `pending`: «Completa primero tu inscripción desde el correo que te enviamos.»
  - `no_seats`: «{institución} no tiene cupos libres para cuentas nuevas.»
  - `linked_elsewhere`: «Esta cuenta ya está vinculada a otra cuenta de {proveedor}. Pide a tu institución que revise el vínculo.»
  - `domain_not_allowed`: «{institución} solo permite entrar con cuentas de su organización.»
  - `cancelled`: «Cancelaste el ingreso o tu organización aún no aprobó Aulas Virtuales. Si tu organización lo bloquea, pide a tu área de informática que lo apruebe.»
  - `not_enabled`: «Este método de ingreso no está disponible.»
  - `failed`: «No pudimos completar el ingreso. Inténtalo otra vez o entra con tu contraseña.»

- [ ] **Step 1: Write the failing tests** — sin métodos la página queda como hoy (sin separador); con `google` y `microsoft`, dos enlaces con `href` exacto y nombre accesible; cada `sso_error` muestra su texto; código desconocido → texto de `failed`; axe; sin desbordamiento a 320 px.
- [ ] **Step 2: Run** `pnpm vitest run src/components/auth src/app/tenant/login` — Expected: FAIL.
- [ ] **Step 3: Implement** según las guías de marca de Google (logo «G» multicolor) y Microsoft (logo de cuatro cuadros).
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sso): botones de Google y Microsoft en la pantalla de entrada`

### Task 10: Administración «Inicio de sesión», ficha y perfil

**Files:**
- Create: `frontend/src/app/tenant/(app)/admin/sign-in/{page.tsx,sign-in-form.tsx,lazy-sign-in-form.tsx}` (+ tests), `frontend/src/lib/sign-in/{api,hooks,types}.ts`
- Modify: `frontend/src/components/app/tenant-shell.tsx` (entrada «Inicio de sesión» con `tenant:settings:manage`), la ficha de `frontend/src/app/tenant/(app)/admin/users/[id]/` (sección «Cuentas vinculadas»), `frontend/src/app/tenant/(app)/profile/page.tsx` (sección «Cuentas vinculadas»), `frontend/messages/{es,en}.json`

**Interfaces:**
- Consumes: T3 (`/api/tenant/sign-in`), T7 (vínculos).
- Produces: por proveedor, interruptor; si `available:false`, desactivado con «La plataforma aún no ofrece este método»; grupo de radio «Quién puede crear cuenta»: «Cualquiera con cuenta de Google/Microsoft» (por defecto) · «Solo correos de estos dominios» (lista editable; ayuda «Declara también el dominio principal de tu organización») · «Nadie nuevo: solo cuentas existentes»; ayuda fija: «Si tu institución tiene correo propio en Google Workspace o Microsoft 365, cierra a tus dominios.»; «Usuario y contraseña» siempre activo, sin interruptor.

- [ ] **Step 1: Write the failing tests** — el `PUT` lleva el cuerpo exacto; los errores `VALIDATION` por dominio salen junto a su dominio; `DOMAINS` sin dominios no se envía; entrada de navegación solo con la capacidad; ficha y perfil listan y quitan vínculos (confirmación antes de quitar); axe; 320 px.
- [ ] **Step 2: Run** `pnpm vitest run "src/app/tenant/(app)/admin/sign-in" src/lib/sign-in "src/app/tenant/(app)/profile"` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `pnpm vitest run`, `pnpm typecheck`, `pnpm lint`, `pnpm build` — Expected: PASS (presupuesto OK).
- [ ] **Step 5: Commit** `feat(sso): administración del inicio de sesión y cuentas vinculadas`

### Task 11: Privacidad y términos

**Files:**
- Create: `frontend/src/app/platform/{privacidad,terminos}/page.tsx` (+ tests); contenido en `frontend/messages/{es,en}.json` o en archivos de contenido junto a cada página
- Modify: pie de la página principal (`LandingPage`) y de la pantalla de entrada de la institución (enlaces absolutos al dominio principal)

**Interfaces:**
- Produces: páginas públicas del dominio principal (servidas también con el Worker en modo `public`), indexables, con «Última actualización». Contenido según spec §12, con un encabezado visible «Borrador — pendiente de revisión» que se quita cuando el usuario lo revise.

- [ ] **Step 1: Write the failing tests** — ambas páginas responden en el dominio principal y no en una institución; enlaces del pie; axe; 320 px.
- [ ] **Step 2: Run** `pnpm vitest run src/app/platform/privacidad src/app/platform/terminos` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(sitio): política de privacidad y términos (borrador)`

### Task 12: E2E, runbook, changelog y memoria

**Files:**
- Create: `frontend/e2e/support/fake-oidc.ts`, `frontend/e2e/sso.spec.ts`
- Modify: `frontend/e2e/mobile-reflow.spec.ts`, `frontend/README.md` (§E2E: variables `SSO_*` del backend), `docs/deploy.md` (§44 «Inicio de sesión con Google y Microsoft (V54)»), `CHANGELOG.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`

**Interfaces:**
- Consumes: todo lo anterior.
- `fake-oidc.ts`: proveedor OIDC simulado en `127.0.0.1:18092` (como `fake-bunny-api.ts`), con `/google/.well-known/openid-configuration` y `/microsoft/v2.0/.well-known/openid-configuration` (issuer con `{tenantid}`), autorización que redirige al instante con la persona que elige la prueba, token y JWKS. El backend de e2e arranca con `SSO_GOOGLE_ISSUER=http://127.0.0.1:18092/google`, `SSO_MICROSOFT_AUTHORITY=http://127.0.0.1:18092/microsoft`, `SSO_CALLBACK_BASE_URL=http://localhost:3000`; la prueba guarda credenciales de prueba por la API de la plataforma.

- [ ] **Step 1: Write** la e2e: la plataforma guarda credenciales; la institución activa Google con «Cualquiera»; una persona con cuenta existente entra con Google y vuelve a `next`; una persona nueva crea su cuenta; con «Solo dominios» una cuenta personal recibe `domain_not_allowed`; con «Nadie nuevo» una desconocida recibe `not_registered`; quitar el vínculo desde el perfil; Microsoft con cuenta de organización; axe en entrada y administración. 320 px: entrada con botones, `/admin/sign-in`, privacidad.
- [ ] **Step 2: Run** la e2e completa contra el backend de la rama sobre una base desechable (la levanta el controlador) — Expected: 0 fallos.
- [ ] **Step 3: Write** §44: V54, propiedades `app.sso.*` y límites; guía del dueño de la plataforma (Google y Microsoft paso a paso, con `xms_edov`, cuentas personales y verificación de publicador); guía corta para instituciones (aprobar la aplicación en Google Workspace y en Microsoft Entra); comprobaciones con sesión (incluida una prueba real con las aplicaciones de la plataforma); vuelta atrás (V54 aditiva; quitar las credenciales del portal apaga los botones); ★ para instituciones (abierto por defecto; cerrar a dominios). `CHANGELOG.md` en «Sin publicar». Memoria: estado, backlog (cerrar frente D; anotar el límite de 20 por IP del ingreso con contraseña en aulas y la decisión 1 de abajo), aprendizajes.
- [ ] **Step 4: Run** `cd backend && ./mvnw -B clean test` (el controlador, sin backend de e2e en marcha) y `cd frontend && pnpm vitest run && pnpm typecheck && pnpm lint && pnpm build` — Expected: verde.
- [ ] **Step 5: Commit** `docs(sso): e2e, runbook §44, changelog y memoria del frente D`

---

## Decisiones de planificación (★ = las ve una persona)

1. **Hoy no existe cambio de correo:** `AppUser.setEmail` no tiene llamadores, así que la regla «cambiar el correo borra los vínculos» (spec §7) no tiene dónde engancharse. Se anota en el backlog para quien añada el cambio de correo; mientras, el vínculo único por cuenta y proveedor protege de una reasignación.
2. **El inicio de sesión con proveedor no pasa por `AuthMethodRegistry`** (sigue siendo de contraseña): servicio aparte que reutiliza `TokenService` (spec §15).
3. ★ **Al activar un proveedor, el valor por defecto es «Cualquiera».** Las instituciones cerradas lo cambian a «Solo dominios».
4. **Flujos y pases en tablas globales** (el regreso central no tiene institución); vínculos en tabla de la institución con RLS y en el respaldo.
5. **Proveedor simulado propio para pruebas y e2e**, no las cuentas reales de Google y Microsoft; la prueba real con las aplicaciones de la plataforma es una comprobación con sesión de §44.
