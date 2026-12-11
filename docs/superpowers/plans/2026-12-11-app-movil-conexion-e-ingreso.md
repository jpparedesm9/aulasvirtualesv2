# App móvil, etapa 1 (conectar institución e ingresar) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Flutter app (iOS and Android) that connects to an institution, shows its logo, signs in with password or Google/Microsoft, keeps several institutions, and leaves the structure ready for later screens.

**Architecture:** The app calls `https://<institution-host>/bff/app/...`, a new bearer-token route in the Next.js frontend that forwards to the backend like the web BFF. Google/Microsoft open in the system browser sheet and return through `aulasvirtuales://`. The Flutter code is split by feature on top of a `core` that owns network, storage and session.

**Tech Stack:** Flutter 3.50.2 / Dart 3.14.2 (`~/development/flutter/bin/flutter`) · `flutter_riverpod ^3.5.0` · `go_router ^18.2.0` · `dio ^5.11.1` · `flutter_secure_storage ^11.2.0` · `shared_preferences ^2.5.6` · `flutter_web_auth_2 ^6.1.0` · `mobile_scanner ^7.5.0` · `flutter_svg ^2.5.1` · `path_provider ^2.1.6` · `url_launcher ^6.3.3` · `package_info_plus ^10.2.2` · `crypto ^3.0.8` · `uuid ^4.7.0` · Spring Boot 4 / Java 21 · Next.js 16.

**Spec:** `docs/superpowers/specs/2026-12-11-app-movil-conexion-e-ingreso-diseno.md`

## Global Constraints

- All code comments in English, Natural Docs format (`Class:` / `Function:` / `File:`); no `@param`. Translate Spanish comments in any file you touch.
- UI text lives in ARB files (`es` template, `en`); Spanish copy uses «tú». No user-facing string literal in widgets. The raw `detail` of a server error is never shown.
- Tokens only in the system secure store; the access token only in memory. Never log tokens, passes, bindings or passwords.
- Import rules (a test enforces them): `features/x` never imports `features/y`; `core` never imports `features`, `app.dart` or `app_router.dart`; only `core/network` imports `dio`; only `core/storage` imports `flutter_secure_storage`.
- No literal colors outside `core/theme`. System font, no bundled fonts, no entry animations. Touch targets ≥ 48 dp; every icon button has a semantic label.
- Release builds speak `https` only. `http` only with `--dart-define=ALLOW_HTTP=true` in debug, and only to `localhost` / `*.localhost`.
- Base domain `aulasvirtuales.cloud` (override `--dart-define=BASE_DOMAIN=...`). Return scheme `aulasvirtuales`. App id `cloud.aulasvirtuales.app`.
- Riverpod without code generation; automatic retry off (`ProviderScope(retry: (_, __) => null)`). DTOs are hand written.
- Backend migration is additive and starts with `-- compat: additive`.
- Work on `main` (project default). One commit per task.

## Review Focus

1. A pasted, messy address (`" HTTPS://MiColegio.aulasvirtuales.cloud/login?x=1 "`) connects; an e-mail typed instead gives an inline hint and no request. → Task 6
2. A host that answers but is not AulasVirtuales (HTML, redirect, captive portal) says «No encontramos esa institución», never crashes. → Tasks 4 and 6
3. Double tap on «Ingresar» or on a provider button sends one request / opens one sheet. → Tasks 8 and 9
4. Connecting an institution that is already saved opens it; the list gets no duplicate. → Task 5
5. Unreadable stored data (corrupt preferences, secure store that throws after a phone restore) still opens the app; the account shows «Sin sesión». → Task 5

## File Structure

```
backend/…/auth/internal/sso/            client column, app return branch          (Task 1)
frontend/src/app/bff/app/[...path]/     mobile route                              (Task 2)
frontend/src/app/bff/sso/_shared.ts     return allow-list                         (Task 2)
mobile/lib/
  main.dart  app.dart  app_router.dart  composition (the only place that sees core AND features)
  core/config/     app_config.dart, url_opener.dart
  core/theme/      app_colors.dart, theme.dart
  core/l10n/       app_es.arb, app_en.arb, gen/
  core/errors/     failure.dart, failure_messages.dart
  core/network/    api_client.dart, logo_store.dart
  core/storage/    prefs.dart, secret_store.dart
  core/session/    account.dart, institution_brand.dart, institution_api.dart,
                   accounts_controller.dart, session_manager.dart, authorized_client.dart
  core/router/     routes.dart, guard.dart
  core/widgets/    institution_logo.dart, primary_button.dart, error_text.dart
  features/institutions/{domain,presentation}/
  features/auth/{data,domain,presentation}/
  features/home/presentation/
  features/settings/{domain,presentation}/
mobile/test/       mirrors lib/, plus support/fake_server.dart and support/harness.dart
```

---

### Task 1: Backend — Google/Microsoft can return to the app

**Files:**
- Create: `backend/src/main/resources/db/migration/V67__sso_flow_client.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/auth/internal/sso/{SsoService.java, domain/SsoFlow.java, oidc/OidcProperties.java, web/SsoAuthController.java}`, `backend/src/main/resources/application.yml:226-239`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/auth/internal/sso/SsoFlowTest.java` (and the existing `new SsoFlow(` / `new OidcProperties(` call sites in tests)

**Interfaces:**
- Produces: `POST /api/auth/sso/start {provider, next, client?}`; with `client: "app"` the central callback returns `aulasvirtuales://sso?pase=<pass>` or `aulasvirtuales://sso?error=<code>`. `exchange` is unchanged.

- [ ] **Step 1: Write the failing tests** in `SsoFlowTest`

```java
Started startApp(String host, String next, String client) {
    MvcTestResult r = mvc.post().uri("/api/auth/sso/start").header("Host", host).header("X-Forwarded-For", ip)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("provider", "google", "next", next, "client", client))).exchange();
    assertThat(r).hasStatusOk();
    return started(TenantApi.json(r, "$.authorizationUrl"), TenantApi.json(r, "$.binding"));
}

@Test
void appFlowReturnsThroughTheAppScheme() {
    ProvisionedTenant t = tenantWithGoogle("sso-app1", Signup.ANYONE);
    String[] u = registered(t, "appflow");
    Started s = startApp(t.host(), "/ignored", "app");
    SsoFlow stored = flows.findById(TokenService.hash(s.state())).orElseThrow();
    assertThat(stored.getClient()).isEqualTo("app");
    assertThat(stored.getNextPath()).isNull();

    String redirect = callback(s.state(), providerReturns(s, "sub-" + u[1], u[1]), null);

    assertThat(redirect).startsWith("aulasvirtuales://sso?pase=");
    assertSignedInAs(exchange(t.host(), redirect.substring(redirect.indexOf("pase=") + 5), s.binding()), t.host(), u[0]);
}

@Test
void appFlowReportsErrorsThroughTheAppScheme() {
    ProvisionedTenant t = tenantWithGoogle("sso-app2", Signup.ANYONE);
    Started cancelled = startApp(t.host(), "/", "app");
    assertThat(callback(cancelled.state(), null, "access_denied")).isEqualTo("aulasvirtuales://sso?error=cancelled");

    Started gone = startApp(t.host(), "/", "app");
    tenantStatus(t, "SUSPENDED");
    try {
        assertThat(callback(gone.state(), "any-code", null)).isEqualTo("aulasvirtuales://sso?error=failed");
    } finally {
        tenantStatus(t, "ACTIVE");
    }
}

@Test
void anyOtherClientValueStaysOnTheWeb() {
    ProvisionedTenant t = tenantWithGoogle("sso-app3", Signup.ANYONE);
    Started s = startApp(t.host(), "/y", "ios");
    assertThat(callback(s.state(), null, "access_denied"))
            .isEqualTo("https://" + t.host() + "/login?sso_error=cancelled&next=%2Fy");
}
```

- [ ] **Step 2: Run** `cd backend && ./mvnw -q test -Dtest=SsoFlowTest` — expected: compilation error, `getClient` undefined (Docker must be running).

- [ ] **Step 3: Implement**
  - Migration: `ALTER TABLE sso_flow ADD COLUMN client text NOT NULL DEFAULT 'web' CHECK (client IN ('web', 'app'));`
  - `SsoFlow`: field `String client`, getter `getClient()`, new last constructor parameter `String client`. Update test call sites with `"web"`.
  - `OidcProperties`: new last component `String appReturnScheme`, default `aulasvirtuales`; reject `http`, `https` and anything not matching `[a-z][a-z0-9+.-]*`. Method `String appReturn(String query)` → `appReturnScheme + "://sso?" + query`. Update test call sites with a trailing `null`.
  - `application.yml`: `app-return-scheme: ${SSO_APP_RETURN_SCHEME:aulasvirtuales}`.
  - `StartRequest(String provider, String next, String client)`; `SsoService.start(String provider, String next, String requestHost, String client)` — only the exact value `app` is app; for app flows `next` is stored as `null`. Keep the three-argument `start` delegating with `"web"`.
  - `SsoService.callback`: decide the app branch **before** `returnOrigin`. Success → `props.appReturn("pase=" + pass)`; `SsoFailure` → `props.appReturn("error=" + e.code())`; other `RuntimeException` → `props.appReturn("error=failed")`. The destination comes only from the stored flow.

- [ ] **Step 4: Run** `./mvnw -q test -Dtest='Sso*Test,Oidc*Test,RateLimitFilterTest,MigrationHeaderTest'` — expected: BUILD SUCCESS.

- [ ] **Step 5: Commit** `feat(auth): Google/Microsoft sign-in can return to the mobile app`

---

### Task 2: Frontend — mobile route and return allow-list

**Files:**
- Create: `frontend/src/app/bff/app/[...path]/route.ts`, `frontend/src/app/bff/app/[...path]/route.test.ts`
- Modify: `frontend/src/lib/bff/upstream.ts`, `frontend/src/app/bff/sso/_shared.ts`, `frontend/src/app/platform/sso/callback/[provider]/route.ts`, `frontend/src/lib/env.ts`
- Test: `frontend/src/app/bff/sso/sso.test.ts`

**Interfaces:**
- Consumes: Task 1 return URLs.
- Produces: `GET|POST|PUT|PATCH|DELETE https://<institution>/bff/app/<public|auth|tenant>/...`; reads only `Authorization: Bearer`.
- `isAllowedAppPath(path: string): boolean` (upstream.ts) · `isAllowedReturn(location: string, o: { allowHttp: boolean; appScheme: string }): boolean` (sso/_shared.ts) · env `SSO_APP_RETURN_SCHEME` default `aulasvirtuales`.

Needs Node 24 (`nvm use 24`).

- [ ] **Step 1: Write the failing route test** (same `beforeAll` and `req`/`ctx` helpers as `frontend/src/app/bff/[...path]/route.test.ts`)

```ts
let seen: Headers | undefined;
const capture = () => server.use(http.get('http://api.test/api/auth/me', ({ request }) => {
  seen = request.headers;
  return HttpResponse.json({ id: 'u1' }, { headers: { 'set-cookie': 'x=1' } });
}));
const url = 'https://inst.aulasvirtuales.cloud/bff/app/auth/me';

it('forwards the bearer and the institution host, never cookies', async () => {
  capture();
  const res = await GET(req(url, { headers: { authorization: 'Bearer jwt', cookie: 'av_at=cookie' } }), ctx(['auth', 'me']));
  expect(seen?.get('authorization')).toBe('Bearer jwt');
  expect(seen?.get('cookie')).toBeNull();
  expect(seen?.get('x-forwarded-host')).toBe('inst.aulasvirtuales.cloud');
  expect(seen?.get('x-proxy-token')).toBe('t0k');
  expect(res.headers.get('set-cookie')).toBeNull();
  expect(res.headers.get('cache-control')).toBe('no-store');
});
it('does not turn a session cookie into a bearer', async () => {
  capture();
  await GET(req(url, { headers: { cookie: 'av_at=cookie' } }), ctx(['auth', 'me']));
  expect(seen?.get('authorization')).toBeNull();
});
it('accepts a POST with no Origin or Sec-Fetch-Site', async () => {
  server.use(http.post('http://api.test/api/auth/login', () => HttpResponse.json({ ok: true })));
  const res = await POST(req('https://inst.aulasvirtuales.cloud/bff/app/auth/login', { method: 'POST', body: '{}' }), ctx(['auth', 'login']));
  expect(res.status).toBe(200);
});
it.each([[['platform', 'tenants']], [['webhooks', 'x']], [['tenant', '..', 'platform']]])('404 for %j', async (path) => {
  expect((await GET(req(url), ctx(path))).status).toBe(404);
});
it('404 on a platform host', async () => {
  expect((await GET(req(url, { headers: { 'x-tenant-kind': 'platform' } }), ctx(['auth', 'me']))).status).toBe(404);
});
```

- [ ] **Step 2: Write the failing allow-list tests** inside the callback `describe` of `sso.test.ts`

```ts
const answer = (redirect: string) => server.use(http.post(`${API}/api/public/sso/callback`, () => HttpResponse.json({ redirect })));
const go = () => callback(main('/sso/callback/google?code=c&state=s'), ctx('google'));

it.each(['aulasvirtuales://sso?pase=p1', 'aulasvirtuales://sso?error=cancelled', `https://${INST}/login?sso_error=failed`])('follows %s', async (to) => {
  answer(to);
  expect(location(await go())).toBe(to);
});
it.each(['https://evil.test/phish', 'evil://sso?pase=p1', 'aulasvirtuales://other?pase=p1', `http://${INST}/bff/sso/finish?pase=p1`, 'javascript:alert(1)', '//evil.test/login'])('refuses %s', async (to) => {
  process.env.COOKIE_SECURE = 'true';
  __resetEnvForTests();
  try {
    answer(to);
    expect(location(await go())).toBe('/?sso_error=failed');
  } finally {
    process.env.COOKIE_SECURE = 'false';
    __resetEnvForTests();
  }
});
```

- [ ] **Step 3: Run** `cd frontend && pnpm test src/app/bff` — expected: FAIL (route module missing, refused URLs followed).

- [ ] **Step 4: Implement**
  - `isAllowedAppPath`: `isAllowedPath(path) && !path.startsWith('platform/')`.
  - Route: 404 if `kindOf(req) === 'PLATFORM'` or path not allowed; `accessToken` from `/^Bearer (.+)$/i` on `authorization`; `buildUpstreamRequest` with re-encoded segments and `accessHeaders`; `passthroughResponse`, then set `cache-control: no-store` if absent; `upstreamUnavailable(502)` on fetch error. No `assertSameOrigin`, no cookie helpers.
  - `isAllowedReturn`: parse with `new URL` (throw → false). True for protocol `${appScheme}:` with host `sso`; or `https:` (also `http:` when `allowHttp`) with pathname `/bff/sso/finish` or `/login`. The host is not checked: institutions have custom domains that only the backend knows.
  - Callback route: follow `body.redirect` only if allowed (`allowHttp: !env().COOKIE_SECURE`).

- [ ] **Step 5: Run** `pnpm test src/app/bff && pnpm typecheck && pnpm lint` — expected: all pass.

- [ ] **Step 6: Commit** `feat(bff): bearer route for the mobile app and allow-list for the SSO return`

---

### Task 3: Flutter project, theme, texts, architecture test and CI

**Files:**
- Create: `mobile/` (generated), `mobile/lib/{main.dart, app.dart, app_router.dart}`, `mobile/lib/core/config/{app_config.dart, url_opener.dart}`, `mobile/lib/core/theme/{app_colors.dart, theme.dart}`, `mobile/lib/core/router/routes.dart`, `mobile/lib/core/l10n/{app_es.arb, app_en.arb}`, `mobile/l10n.yaml`, `mobile/README.md`
- Modify: `.github/workflows/ci.yml`
- Test: `mobile/test/architecture_test.dart`, `mobile/test/core/theme_test.dart`

**Interfaces — Produces:**
- `AppConfig.baseDomain`, `AppConfig.allowHttp` (`kDebugMode && ALLOW_HTTP`), `AppConfig.callbackScheme`
- `typedef UrlOpener = Future<bool> Function(Uri url); final urlOpenerProvider = Provider<UrlOpener>(...)`
- `ThemeData buildTheme(Brightness)`; `AppColors extends ThemeExtension<AppColors>` with `surface, surfaceAlt, ink, inkMuted, border, action, onAction, danger, warning, success, logoCard`; `context.colors`
- `Routes.connect='/connect', scan='/connect/scan', login='/login', institutions='/institutions', home='/home', settings='/settings'`
- `AppLocalizations.of(context)` (class generated into `core/l10n/gen`)

| Token | Light | Dark |
|---|---|---|
| surface | `#FFFFFF` | `#121214` |
| surfaceAlt | `#F4F4F5` | `#1C1C1F` |
| ink | `#18181B` | `#F4F4F5` |
| inkMuted | `#52525B` | `#A1A1AA` |
| border | `#D4D4D8` | `#3F3F46` |
| action | `#18181B` | `#F4F4F5` |
| onAction | `#FFFFFF` | `#18181B` |
| danger | `#B42318` | `#FDA29B` |
| warning | `#93610A` | `#FEC84B` |
| success | `#067647` | `#75E0A7` |
| logoCard | `#FFFFFF` | `#FFFFFF` |

Spanish copy (ARB keys; write the English equivalents):

| Key | `es` |
|---|---|
| connectTitle / addressLabel / addressHint | Conectar / Dirección de tu institución / micolegio.aulasvirtuales.cloud |
| continueButton / scanQr / needHelp | Continuar / Escanear código QR / ¿Necesitas ayuda? |
| helpBody | Es la dirección que usas en el navegador para entrar a tu aula virtual. Si no la sabes, pídela a tu institución. |
| userLabel / passwordLabel / signIn | Correo o usuario / Contraseña / Ingresar |
| forgotPassword / change / signingIn | ¿Olvidaste tu contraseña? / Cambiar / Ingresando… |
| continueWithGoogle / continueWithMicrosoft | Continuar con Google / Continuar con Microsoft |
| institutionsTitle / addInstitution | Tus instituciones / Agregar institución |
| sessionExpired / signedOut | Sesión vencida / Sin sesión |
| removeInstitution / removeConfirm / cancel / remove | Quitar institución / ¿Quitar {name} de este teléfono? / Cancelar / Quitar |
| homeTitle / greeting / comingSoon | Inicio / Hola, {name} / Aquí irán tus cursos, el calendario y los avisos. |
| switchInstitution / signOut | Cambiar de institución / Cerrar sesión |
| settingsTitle / language / appearance / about | Configuración / Idioma / Apariencia / Acerca de |
| system / light / dark | Sistema / Claro / Oscuro |
| errorAddressInvalid | Escribe la dirección de tu institución, por ejemplo micolegio.aulasvirtuales.cloud |
| errorInstitutionNotFound | No encontramos esa institución. Revisa la dirección. |
| errorOffline | Sin conexión. Revisa tu internet e inténtalo de nuevo. |
| errorServiceUnavailable | El servicio no está disponible. Inténtalo de nuevo en unos minutos. |
| errorMaintenance | La institución está en mantenimiento. |
| errorRateLimited | Demasiados intentos. Espera {seconds} segundos. |
| errorInvalidCredentials | Usuario o contraseña incorrectos. |
| errorAccountLocked | Cuenta bloqueada por varios intentos fallidos. Inténtalo más tarde. |
| errorAccountSuspended | Tu cuenta está suspendida. Habla con tu institución. |
| errorUnknown | Algo salió mal. Inténtalo de nuevo. |
| ssoNotRegistered | No tienes una cuenta en esta institución. |
| ssoPending | Tu cuenta todavía no está activa. |
| ssoNoSeats | La institución no tiene cupos disponibles. |
| ssoLinkedElsewhere | Esa cuenta ya está vinculada a otro usuario. |
| ssoDomainNotAllowed | Tu correo no pertenece a un dominio permitido por la institución. |
| ssoNotEnabled | Este ingreso no está disponible en tu institución. |
| ssoFailed | No se pudo ingresar. Inténtalo de nuevo. |

- [ ] **Step 1: Create the project**

```bash
~/development/flutter/bin/flutter create --org cloud.aulasvirtuales --project-name app --platforms=ios,android mobile
```
Then in `mobile/`: `flutter pub add` each package in the header, `flutter pub add flutter_localizations --sdk=flutter`, `flutter pub add intl:any`; delete `test/widget_test.dart`.

- [ ] **Step 2: Write the failing architecture test**

`findViolations(Map<String, String> sourcesByPath)` returns one message per broken import rule (Global Constraints), resolving relative and `package:app/` imports.

```dart
test('the checker catches each rule', () {
  expect(findViolations({
    'lib/features/auth/a.dart': "import 'package:app/features/home/h.dart';",
    'lib/core/session/b.dart': "import '../../features/auth/a.dart';",
    'lib/features/home/h.dart': "import 'package:dio/dio.dart';",
    'lib/core/session/c.dart': "import 'package:flutter_secure_storage/flutter_secure_storage.dart';",
  }), hasLength(4));
});
test('lib/ respects the rules', () => expect(findViolations(readLibSources()), isEmpty));
```

and in `theme_test.dart`:

```dart
test('themes are neutral: the action color is gray in both modes', () {
  for (final b in Brightness.values) {
    final c = buildTheme(b).extension<AppColors>()!.action;
    expect((c.r - c.g).abs() < 0.03 && (c.g - c.b).abs() < 0.03, isTrue);
  }
});
```

- [ ] **Step 3: Run** `flutter test` — expected: FAIL, `buildTheme` and `findViolations` undefined.

- [ ] **Step 4: Implement** config, colors, theme (one `FilledButton` style using `action`/`onAction`, 48 dp minimum), routes, ARB files, `l10n.yaml` (`arb-dir: lib/core/l10n`, `template-arb-file: app_es.arb`, `output-dir: lib/core/l10n/gen`, `format: true`; `generate: true` in `pubspec.yaml`), and an app shell: `MaterialApp.router` with both themes and delegates, `app_router.dart` with one placeholder route.

- [ ] **Step 5: Platform basics** — iOS and Android display name `AulasVirtuales`. Android main manifest: `<uses-permission android:name="android.permission.INTERNET"/>` and `android:allowBackup="false"`; debug manifest: `android:usesCleartextTraffic="true"`. iOS `Info.plist`: `NSAppTransportSecurity > NSAllowsLocalNetworking`.

- [ ] **Step 6: CI** — in `ci.yml` add output and filter `mobile=$(touches "$self|^mobile/")`, add `mobile` to the fallback `for key in …` list and to `ci-ok.needs`, and a job `mobile` («App móvil (análisis, pruebas)», `ubuntu-latest`, 30 min, `contents: read`, same pinned checkout):

```yaml
      - name: Preparar Flutter 3.50.2
        run: |
          set -euo pipefail
          git clone --depth 1 --branch 3.50.2 https://github.com/flutter/flutter.git "$RUNNER_TEMP/flutter"
          echo "$RUNNER_TEMP/flutter/bin" >> "$GITHUB_PATH"
      - name: Analizar y probar
        working-directory: mobile
        run: |
          set -euo pipefail
          flutter pub get
          dart format --output=none --set-exit-if-changed lib test
          flutter analyze
          flutter test
```

- [ ] **Step 7: Run** `dart format lib test && flutter analyze && flutter test && flutter build ios --simulator --debug` — expected: no issues, tests pass, build succeeds.

- [ ] **Step 8: Commit** `feat(mobile): Flutter project with neutral theme, texts, import rules and CI`

---

### Task 4: Network client and failures

**Files:**
- Create: `mobile/lib/core/errors/{failure.dart, failure_messages.dart}`, `mobile/lib/core/network/api_client.dart`, `mobile/test/support/fake_server.dart`
- Test: `mobile/test/core/network/api_client_test.dart`

**Interfaces — Produces:**

```dart
enum FailureKind { offline, institutionNotFound, serviceUnavailable, maintenance, rateLimited,
  invalidCredentials, accountLocked, accountSuspended, unauthorized, sessionExpired, sso, unknown }
class Failure implements Exception { const Failure(this.kind, {this.code, this.retryAfter});
  final FailureKind kind; final String? code; final Duration? retryAfter; }
String failureMessage(AppLocalizations l10n, Failure f);

class ApiClient { ApiClient(Uri origin, {HttpClientAdapter? adapter});
  final Uri origin;
  Future<ApiResponse> get(String path, {String? bearer, String? ifNoneMatch});   // path e.g. 'public/tenant'
  Future<ApiResponse> post(String path, {Object? body, String? bearer}); }
class ApiResponse { final int status; final Map<String, dynamic> json; final String? etag;
  bool get notModified; }
final httpAdapterProvider = Provider<HttpClientAdapter?>((_) => null);
final apiClientProvider = Provider.family<ApiClient, String>(/* by origin string */);

// test support
class FakeServer implements HttpClientAdapter {
  final List<RequestOptions> requests;
  void on(String method, String path, FutureOr<FakeReply> Function(RequestOptions r) handler); // path under bff/app/
  int count(String method, String path); }
// FakeReply.json(Map body, {int status, Map<String,String> headers}), .problem(int status, String code, {headers, errors}),
// .html(String body, {int status}), .offline(). Unregistered routes answer .html('', status: 404).
```

Failure mapping: connection/timeout → `offline`; `TENANT_NOT_FOUND`, any 3xx other than 304, a 2xx with a non-empty body that is not JSON, or a 4xx without a problem body → `institutionNotFound`; `MAINTENANCE` → `maintenance`; `UPSTREAM_UNAVAILABLE` or any other 5xx → `serviceUnavailable`; 429 → `rateLimited` with `Retry-After` seconds (default 60); `INVALID_CREDENTIALS`, `ACCOUNT_LOCKED`, `ACCOUNT_SUSPENDED` → same names; `UNAUTHORIZED` → `unauthorized`; `TOKEN_INVALID` → `sessionExpired`; `VALIDATION` whose `errors[0].field == 'provider'` → `sso` with `code = errors[0].reason`; else `unknown`. A 2xx with an empty body (logout answers 204) succeeds with `json == {}`.

`failureMessage` maps kinds to the `error*` keys; `unauthorized`/`sessionExpired` → `sessionExpired`; `sso` maps `code` to the `sso*` keys (`suspended` → `errorAccountSuspended`, unknown → `ssoFailed`).

- [ ] **Step 1: Write the failing tests**

```dart
late FakeServer server;
late ApiClient client;
setUp(() { server = FakeServer(); client = ApiClient(Uri.parse('https://inst.test'), adapter: server); });

Future<Failure> failureOf(FakeReply reply) async {
  server.on('GET', 'public/tenant', (_) => reply);
  try { await client.get('public/tenant'); } on Failure catch (f) { return f; }
  fail('expected a Failure');
}

test('calls /bff/app on the institution origin with the bearer', () async {
  server.on('GET', 'auth/me', (_) => FakeReply.json({'id': 'u1'}));
  expect((await client.get('auth/me', bearer: 'jwt')).json['id'], 'u1');
  expect(server.requests.single.uri.toString(), 'https://inst.test/bff/app/auth/me');
  expect(server.requests.single.headers['Authorization'], 'Bearer jwt');
});
test('maps problem codes', () async {
  const cases = [
    (404, 'TENANT_NOT_FOUND', FailureKind.institutionNotFound), (401, 'INVALID_CREDENTIALS', FailureKind.invalidCredentials),
    (423, 'ACCOUNT_LOCKED', FailureKind.accountLocked), (403, 'ACCOUNT_SUSPENDED', FailureKind.accountSuspended),
    (401, 'UNAUTHORIZED', FailureKind.unauthorized), (401, 'TOKEN_INVALID', FailureKind.sessionExpired),
    (503, 'MAINTENANCE', FailureKind.maintenance), (502, 'UPSTREAM_UNAVAILABLE', FailureKind.serviceUnavailable),
    (418, 'SOMETHING_NEW', FailureKind.unknown),
  ];
  for (final (status, code, kind) in cases) {
    expect((await failureOf(FakeReply.problem(status, code))).kind, kind, reason: code);
  }
});
test('rate limit carries Retry-After', () async {
  final f = await failureOf(FakeReply.problem(429, 'RATE_LIMITED', headers: {'retry-after': '60'}));
  expect(f.retryAfter, const Duration(seconds: 60));
});
test('a web page or a redirect is not an institution', () async {
  expect((await failureOf(FakeReply.html('<html>hi</html>'))).kind, FailureKind.institutionNotFound);
  expect((await failureOf(FakeReply.html('', status: 302))).kind, FailureKind.institutionNotFound);
});
test('no network is offline', () async => expect((await failureOf(FakeReply.offline())).kind, FailureKind.offline));
test('304 and 204 are normal answers', () async {
  server.on('GET', 'public/theme', (_) => FakeReply.html('', status: 304));
  expect((await client.get('public/theme', ifNoneMatch: '"a"')).notModified, isTrue);
  server.on('POST', 'auth/logout', (_) => FakeReply.html('', status: 204));
  expect((await client.post('auth/logout', body: {'refreshToken': 'r'})).json, isEmpty);
});
```

- [ ] **Step 2: Run** `flutter test test/core/network` — expected: FAIL, undefined classes.
- [ ] **Step 3: Implement** the interfaces. Dio: `followRedirects: false`, `validateStatus: (_) => true`, connect 10 s, receive 20 s, `Accept-Language` from the platform locale. No logging interceptor.
- [ ] **Step 4: Run** `flutter test` — expected: PASS.
- [ ] **Step 5: Commit** `feat(mobile): HTTP client per institution and typed failures`

---

### Task 5: Saved accounts, session and route guard

**Files:**
- Create: `mobile/lib/core/storage/{prefs.dart, secret_store.dart}`, `mobile/lib/core/session/{account.dart, institution_brand.dart, accounts_controller.dart, session_manager.dart, authorized_client.dart}`, `mobile/lib/core/router/guard.dart`, `mobile/test/support/harness.dart`
- Modify: `mobile/lib/main.dart` (open preferences before `runApp`, override `prefsProvider`)
- Test: `mobile/test/core/session/{accounts_controller_test.dart, session_manager_test.dart}`, `mobile/test/core/router/guard_test.dart`

**Interfaces — Consumes:** `ApiClient`, `apiClientProvider`, `Failure`, `Routes`.
**Produces:**

```dart
abstract interface class Prefs { String? getString(String k); Future<void> setString(String k, String v); Future<void> remove(String k); }
class SharedPrefs implements Prefs { static Future<SharedPrefs> open(); }   class MemoryPrefs implements Prefs {}
abstract interface class SecretStore { Future<String?> read(String k); Future<void> write(String k, String v); Future<void> delete(String k); }
class KeychainSecretStore implements SecretStore {}  // iOS: first_unlock_this_device (not in backups)
class MemorySecretStore implements SecretStore {}
final prefsProvider = Provider<Prefs>(...);  final secretStoreProvider = Provider<SecretStore>(...);

class InstitutionBrand { const InstitutionBrand({required this.tenantId, required this.name, this.logoUrl, this.themeEtag}); }
enum AccountStatus { signedOut, signedIn, expired }
class Account { final String id, origin, tenantId, institutionName; final String? logoUrl, themeEtag, userId, userName;
  final AccountStatus status; String get host; Account copyWith(...); Map<String, dynamic> toJson(); factory Account.fromJson(Map<String, dynamic>); }

class AccountsState { const AccountsState(this.accounts, this.activeId);
  final List<Account> accounts; final String? activeId; Account? get active; Account? byId(String id); }
class AccountsController extends Notifier<AccountsState> {
  Future<Account> addInstitution(Uri origin, InstitutionBrand brand);  // see «Account identity»; makes it active
  Future<void> select(String id);   Future<void> save(Account account);   Future<void> remove(String id);  // also deletes its token
  Future<Account> markSignedIn(String id, {required String userId, required String userName});
  Future<void> markExpired(String id);   Future<void> markSignedOut(String id);  // signedOut clears userId and userName
}
final accountsProvider = NotifierProvider<AccountsController, AccountsState>(AccountsController.new);

class Tokens { const Tokens({required this.accessToken, required this.refreshToken}); factory Tokens.fromJson(Map<String, dynamic>); }
class SessionManager {
  Future<Account> completeSignIn(String accountId, Tokens tokens);   // store refresh, GET auth/me (id, displayName), markSignedIn
  Future<String> accessToken(String accountId);
  Future<String> refresh(String accountId, {String? stale});          // single flight per account
  Future<void> signOut(String accountId);                            // POST auth/logout best effort, always clears locally
}
final sessionManagerProvider = Provider<SessionManager>(...);
class AuthorizedClient { Future<ApiResponse> get(String path); Future<ApiResponse> post(String path, {Object? body}); }
final authorizedClientProvider = Provider<AuthorizedClient?>(...);   // follows the active account

String startLocation(AccountsState s);
String? guard(String location, AccountsState s);

// test/support/harness.dart
Account fakeAccount({String id = 'a1', String origin = 'https://inst.test', String name = 'Colegio San Marcos',
  AccountStatus status = AccountStatus.signedOut, String? userName});
ProviderContainer makeContainer({List<Account> accounts = const [], FakeServer? server, SecretStore? secrets, MemoryPrefs? prefs});
class ThrowingSecretStore implements SecretStore {}   // every method throws
```

Persisted under `accounts.v1` (JSON list) and `accounts.active`; refresh token under `refresh.<accountId>`. With exactly one saved account, it is the active one.

Account identity: one saved account per origin in this stage. Same origin and same `tenantId` → reuse it (update name and logo). Same origin, different `tenantId` → delete the old account and its token, create a new one. **A different origin is always a different account, even if it claims the same `tenantId`:** `tenantId` is public, and a token must never travel to a host other than the one that issued it. (This is stricter than the spec's `tenantId` + `userId` key.) `fakeAccount` uses `tenantId: 't1'`.

Refresh rules: `POST auth/refresh {refreshToken}`; store the new refresh token **before** returning the access token. If `stale` differs from the cached access token, return the cached one without calling. `sessionExpired` → `markExpired`, drop token, rethrow. Offline or 5xx → rethrow, account unchanged. Missing token or a secure store that throws → `markSignedOut`, throw `Failure(FailureKind.sessionExpired)`. `AuthorizedClient` retries once after `FailureKind.unauthorized`.

Guard rules: `startLocation`: no accounts → `connect`; exactly one and `signedIn` → `home`; else `institutions`. `guard`: `home` without a signed-in active account → `login` if there is an active one, else `startLocation`; `login` without active → `startLocation`; `login` with a signed-in active → `home`; otherwise `null`.

- [ ] **Step 1: Write the failing tests**

```dart
// accounts_controller_test.dart
const brand = InstitutionBrand(tenantId: 't1', name: 'Colegio San Marcos');
test('connecting a saved institution again does not duplicate it', () async {
  final c = makeContainer();
  final first = await c.read(accountsProvider.notifier).addInstitution(Uri.parse('https://inst.test'), brand);
  final again = await c.read(accountsProvider.notifier).addInstitution(Uri.parse('https://inst.test'), brand);
  expect(again.id, first.id);
  expect(c.read(accountsProvider).accounts, hasLength(1));
});
test('another host claiming the same institution never inherits the session', () async {
  final c = makeContainer(accounts: [fakeAccount(status: AccountStatus.signedIn)]);
  final other = await c.read(accountsProvider.notifier).addInstitution(Uri.parse('https://evil.test'), brand);
  expect(other.id, isNot('a1'));
  expect(other.status, AccountStatus.signedOut);
  expect(c.read(accountsProvider).byId('a1')!.origin, 'https://inst.test');
});
test('accounts survive a restart', () async {
  final prefs = MemoryPrefs();
  await makeContainer(prefs: prefs).read(accountsProvider.notifier).addInstitution(Uri.parse('https://inst.test'), brand);
  expect(makeContainer(prefs: prefs).read(accountsProvider).accounts.single.institutionName, 'Colegio San Marcos');
});
test('corrupt preferences give an empty list, not a crash', () async {
  final prefs = MemoryPrefs();
  await prefs.setString('accounts.v1', '{not json');
  expect(makeContainer(prefs: prefs).read(accountsProvider).accounts, isEmpty);
});
test('removing an account deletes its refresh token', () async {
  final secrets = MemorySecretStore();
  await secrets.write('refresh.a1', 'r1');
  final c = makeContainer(accounts: [fakeAccount()], secrets: secrets);
  await c.read(accountsProvider.notifier).remove('a1');
  expect(await secrets.read('refresh.a1'), isNull);
});

// session_manager_test.dart
late FakeServer server;
late MemorySecretStore secrets;
late ProviderContainer c;
setUp(() async {
  server = FakeServer();
  secrets = MemorySecretStore();
  await secrets.write('refresh.a1', 'r1');
  c = makeContainer(accounts: [fakeAccount(status: AccountStatus.signedIn)], server: server, secrets: secrets);
});
void refreshOk() => server.on('POST', 'auth/refresh', (_) async {
  await Future<void>.delayed(const Duration(milliseconds: 20));
  return FakeReply.json({'accessToken': 'at2', 'refreshToken': 'r2', 'tokenType': 'Bearer', 'expiresIn': 900});
});
test('simultaneous requests share one refresh and the rotated token is stored', () async {
  refreshOk();
  final m = c.read(sessionManagerProvider);
  expect(await Future.wait([m.accessToken('a1'), m.accessToken('a1'), m.accessToken('a1')]), ['at2', 'at2', 'at2']);
  expect(server.count('POST', 'auth/refresh'), 1);
  expect(await secrets.read('refresh.a1'), 'r2');
});
test('TOKEN_INVALID marks the account expired and keeps it', () async {
  server.on('POST', 'auth/refresh', (_) => FakeReply.problem(401, 'TOKEN_INVALID'));
  await expectLater(c.read(sessionManagerProvider).accessToken('a1'), throwsA(isA<Failure>()));
  expect(c.read(accountsProvider).byId('a1')!.status, AccountStatus.expired);
});
test('no network during refresh changes nothing', () async {
  server.on('POST', 'auth/refresh', (_) => FakeReply.offline());
  await expectLater(c.read(sessionManagerProvider).accessToken('a1'), throwsA(isA<Failure>()));
  expect(c.read(accountsProvider).byId('a1')!.status, AccountStatus.signedIn);
  expect(await secrets.read('refresh.a1'), 'r1');
});
test('a secure store that throws leaves the account signed out', () async {
  final broken = makeContainer(accounts: [fakeAccount(status: AccountStatus.signedIn)], secrets: ThrowingSecretStore());
  await expectLater(broken.read(sessionManagerProvider).accessToken('a1'), throwsA(isA<Failure>()));
  expect(broken.read(accountsProvider).byId('a1')!.status, AccountStatus.signedOut);
});
test('a 401 refreshes and repeats the request once', () async {
  refreshOk();
  var calls = 0;
  server.on('GET', 'auth/me', (r) => ++calls == 1 ? FakeReply.problem(401, 'UNAUTHORIZED') : FakeReply.json({'id': 'u1'}));
  expect((await c.read(authorizedClientProvider)!.get('auth/me')).json['id'], 'u1');
});
test('signing out offline still clears the phone', () async {
  server.on('POST', 'auth/logout', (_) => FakeReply.offline());
  await c.read(sessionManagerProvider).signOut('a1');
  expect(await secrets.read('refresh.a1'), isNull);
  expect(c.read(accountsProvider).byId('a1')!.status, AccountStatus.signedOut);
});

// guard_test.dart
final inA = fakeAccount(status: AccountStatus.signedIn), outB = fakeAccount(id: 'b', origin: 'https://b.test');
test('start screen', () {
  expect(startLocation(const AccountsState([], null)), Routes.connect);
  expect(startLocation(AccountsState([inA], 'a1')), Routes.home);
  expect(startLocation(AccountsState([outB], 'b')), Routes.institutions);
  expect(startLocation(AccountsState([inA, outB], 'a1')), Routes.institutions);
});
test('guard', () {
  expect(guard(Routes.home, AccountsState([outB], 'b')), Routes.login);
  expect(guard(Routes.login, AccountsState([inA], 'a1')), Routes.home);
  expect(guard(Routes.login, const AccountsState([], null)), Routes.connect);
  expect(guard(Routes.settings, const AccountsState([], null)), isNull);
});
```

- [ ] **Step 2: Run** `flutter test test/core` — expected: FAIL, undefined classes.
- [ ] **Step 3: Implement** the interfaces.
- [ ] **Step 4: Run** `flutter test` — expected: PASS.
- [ ] **Step 5: Commit** `feat(mobile): saved institutions, secure session with single-flight refresh, route guard`

---

### Task 6: «Conectar institución» screen

**Files:**
- Create: `mobile/lib/features/institutions/domain/institution_address.dart`, `mobile/lib/features/institutions/presentation/connect_screen.dart`, `mobile/lib/core/session/institution_api.dart`, `mobile/lib/core/network/logo_store.dart`, `mobile/lib/core/widgets/{institution_logo.dart, primary_button.dart, error_text.dart}`
- Modify: `mobile/lib/app_router.dart`, `mobile/test/support/harness.dart`
- Test: `mobile/test/features/institutions/{institution_address_test.dart, connect_screen_test.dart}`, `mobile/test/core/session/institution_api_test.dart`, `mobile/test/core/network/logo_store_test.dart`

**Interfaces — Consumes:** Task 4, Task 5.
**Produces:**

```dart
Uri? parseInstitutionAddress(String input, {required String baseDomain, required bool allowHttp});  // returns an origin
class InstitutionApi { InstitutionApi(ApiClient client);
  Future<InstitutionBrand> fetchBrand();                       // public/tenant (id, name) + public/theme (logoUrl, ETag)
  Future<InstitutionBrand?> refreshBrand(Account account); }   // sends If-None-Match; null when name and theme are unchanged
class LogoImage { final Uint8List bytes; final bool isSvg; }
class LogoStore { LogoStore({required Future<Directory> Function() directory, HttpClientAdapter? adapter, required bool allowHttp});
  static const maxBytes = 5 * 1024 * 1024;
  Future<LogoImage?> load(String url); }                       // disk cache keyed by sha256(url); null on any problem
final logoStoreProvider = Provider<LogoStore>(...);
String initials(String name);                                  // 'Colegio San Marcos' → 'CS', 'Academia' → 'AC'
class InstitutionLogo extends ConsumerWidget { const InstitutionLogo({required this.name, this.logoUrl, this.size = 64}); }
class PrimaryButton extends StatelessWidget { const PrimaryButton({required this.label, required this.onPressed, this.busy = false}); }

// app_router.dart
GoRouter buildRouter(Ref ref, {String? initialLocation});   // default startLocation; redirect = guard; re-runs when accounts change
final initialLocationProvider = Provider<String?>((_) => null);
final routerProvider = Provider<GoRouter>((ref) => buildRouter(ref, initialLocation: ref.watch(initialLocationProvider)));

// harness.dart
Future<ProviderContainer> pumpApp(WidgetTester t, {List<Account> accounts = const [], FakeServer? server,
  SecretStore? secrets, String? location, List overrides = const []});   // Spanish platform locale, real router
```

Address rules: trim, lowercase the host; accept with or without `http(s)://`, drop path, query, trailing slash and trailing dot; a single label gets `.<baseDomain>`; scheme is always `https`, except `http` when `allowHttp` and the host is `localhost` or ends in `.localhost`; reject empty, spaces inside, `@`, or characters outside `[a-z0-9.-]` (plus `:port`).

Screen (the AulasVirtuales name in gray on top; keys `address-field`, `connect-button`, `scan-button`, `help-button`, `settings-button`): parse → invalid shows `errorAddressInvalid` under the field and sends nothing; otherwise `fetchBrand`, `addInstitution`, `go(Routes.login)` (the guard forwards to home if already signed in). While busy the button shows a spinner and ignores taps. Failures show `failureMessage` under the field. «¿Necesitas ayuda?» opens a bottom sheet with `helpBody`. `scan-button` is wired in Task 7.

Logo: a white `logoCard` tile with border; `initials` when there is no URL or `load` returns null or the bytes fail to decode (ICO and PDF uploads land here). SVG via `flutter_svg`, raster with `cacheWidth`. `LogoStore` sends no `Authorization`, follows at most 3 redirects and only to `https` (or local `http` when `allowHttp`).

- [ ] **Step 1: Write the failing tests**

```dart
// institution_address_test.dart
Uri? p(String s, {bool http = false, String base = 'aulasvirtuales.cloud'}) => parseInstitutionAddress(s, baseDomain: base, allowHttp: http);
test('accepts the ways people type it', () {
  const cases = {
    'micolegio': 'https://micolegio.aulasvirtuales.cloud',
    'micolegio.aulasvirtuales.cloud': 'https://micolegio.aulasvirtuales.cloud',
    ' HTTPS://MiColegio.aulasvirtuales.cloud/login?next=x ': 'https://micolegio.aulasvirtuales.cloud',
    'campus.colegio.edu/': 'https://campus.colegio.edu',
    'http://campus.colegio.edu.': 'https://campus.colegio.edu',
  };
  cases.forEach((input, out) => expect(p(input).toString(), out, reason: input));
});
test('rejects what is not an address', () {
  for (final s in ['', '   ', 'ana@colegio.edu', 'mi colegio', 'https://', 'a_b.com']) {
    expect(p(s), isNull, reason: s);
  }
});
test('http only for local hosts when allowed', () {
  expect(p('demo', http: true, base: 'localhost:3000').toString(), 'http://demo.localhost:3000');
  expect(p('demo', base: 'localhost:3000').toString(), 'https://demo.localhost:3000');
});

// institution_api_test.dart  (server + client as in api_client_test)
test('reads name and logo', () async {
  server.on('GET', 'public/tenant', (_) => FakeReply.json({'id': 't1', 'name': 'Colegio San Marcos'}));
  server.on('GET', 'public/theme', (_) => FakeReply.json({'logoUrl': 'https://cdn.test/l.png'}, headers: {'etag': '"v1"'}));
  final b = await InstitutionApi(client).fetchBrand();
  expect((b.tenantId, b.name, b.logoUrl, b.themeEtag), ('t1', 'Colegio San Marcos', 'https://cdn.test/l.png', '"v1"'));
});
test('JSON without id or name is not an institution', () async {
  server.on('GET', 'public/tenant', (_) => FakeReply.json({'hello': 'world'}));
  await expectLater(InstitutionApi(client).fetchBrand(),
      throwsA(isA<Failure>().having((f) => f.kind, 'kind', FailureKind.institutionNotFound)));
});

// logo_store_test.dart  (own fake adapter serving bytes by full URL; temp directory)
// 1. https image → LogoImage; second load makes no request.
// 2. 'http://cdn.test/l.png' with allowHttp false → null, no request.
// 3. body of LogoStore.maxBytes + 1 → null.
// 4. 302 to 'http://evil.test/x' → null.
// 5. request headers contain no 'Authorization'.
// 6. content-type 'image/svg+xml' → isSvg true.

// connect_screen_test.dart  (setUp: server = FakeServer())
testWidgets('connects and shows the login of that institution', (t) async {
  server.on('GET', 'public/tenant', (_) => FakeReply.json({'id': 't1', 'name': 'Colegio San Marcos'}));
  server.on('GET', 'public/theme', (_) => FakeReply.json({'logoUrl': null}));
  server.on('GET', 'public/auth-methods', (_) => FakeReply.json({'methods': ['local']}));
  final c = await pumpApp(t, server: server, location: Routes.connect);
  await t.enterText(find.byKey(const Key('address-field')), 'micolegio');
  await t.tap(find.byKey(const Key('connect-button')));
  await t.pumpAndSettle();
  expect(c.read(accountsProvider).active!.origin, 'https://micolegio.aulasvirtuales.cloud');
  expect(find.text('Colegio San Marcos'), findsOneWidget);
});
testWidgets('unknown institution: message under the field', (t) async {
  server.on('GET', 'public/tenant', (_) => FakeReply.problem(404, 'TENANT_NOT_FOUND'));
  await pumpApp(t, server: server, location: Routes.connect);
  await t.enterText(find.byKey(const Key('address-field')), 'nadie');
  await t.tap(find.byKey(const Key('connect-button')));
  await t.pumpAndSettle();
  expect(find.text('No encontramos esa institución. Revisa la dirección.'), findsOneWidget);
});
testWidgets('an e-mail is not an address and sends nothing', (t) async {
  await pumpApp(t, server: server, location: Routes.connect);
  await t.enterText(find.byKey(const Key('address-field')), 'ana@colegio.edu');
  await t.tap(find.byKey(const Key('connect-button')));
  await t.pumpAndSettle();
  expect(server.requests, isEmpty);
  expect(find.textContaining('Escribe la dirección'), findsOneWidget);
});
```

(The first widget test needs the login route: register a temporary stub in `app_router.dart` that shows the active institution name; Task 8 replaces it.)

- [ ] **Step 2: Run** `flutter test` — expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `flutter analyze && flutter test` — expected: PASS, architecture test included.
- [ ] **Step 5: Commit** `feat(mobile): connect an institution by address and show its logo`

---

### Task 7: Scan the institution QR

**Files:**
- Create: `mobile/lib/features/institutions/presentation/scan_screen.dart`
- Modify: `mobile/lib/features/institutions/domain/institution_address.dart`, `connect_screen.dart`, `app_router.dart`, `mobile/ios/Runner/Info.plist`
- Test: `mobile/test/features/institutions/institution_address_test.dart`

**Interfaces — Produces:** `Uri? institutionFromQr(String raw, {required String baseDomain, required bool allowHttp})`; route `Routes.scan` pops with the raw `String`.

- [ ] **Step 1: Failing test**

```dart
test('a QR must carry a web address', () {
  Uri? q(String s) => institutionFromQr(s, baseDomain: 'aulasvirtuales.cloud', allowHttp: false);
  expect(q('https://campus.colegio.edu/login').toString(), 'https://campus.colegio.edu');
  for (final s in ['micolegio', 'WIFI:S:red;;', 'mailto:a@b.com', '']) {
    expect(q(s), isNull, reason: s);
  }
});
```

- [ ] **Step 2: Run** `flutter test test/features/institutions` — expected: FAIL.
- [ ] **Step 3: Implement.** `institutionFromQr` requires an `http(s)://` prefix, then delegates to `parseInstitutionAddress`. `ScanScreen` uses `mobile_scanner`, pops on the first code, shows a plain message with a back button if the camera is denied. The connect screen fills the field with the result and runs the same connect flow; a code that is not an address shows `errorAddressInvalid`. `NSCameraUsageDescription`: «Se usa la cámara para escanear el código QR de tu institución.»
- [ ] **Step 4: Run** `flutter analyze && flutter test && flutter build ios --simulator --debug` — expected: PASS.
- [ ] **Step 5: Commit** `feat(mobile): connect an institution by scanning its QR`

---

### Task 8: Sign in with password

**Files:**
- Create: `mobile/lib/features/auth/data/auth_api.dart`, `mobile/lib/features/auth/presentation/login_screen.dart`
- Modify: `mobile/lib/app_router.dart` (replace the stub)
- Test: `mobile/test/features/auth/login_screen_test.dart`

**Interfaces — Consumes:** `SessionManager.completeSignIn`, `InstitutionApi.refreshBrand`, `InstitutionLogo`, `urlOpenerProvider`.
**Produces:**

```dart
class AuthApi { AuthApi(ApiClient client);
  Future<List<String>> methods();                         // GET public/auth-methods → ['local','google',...]
  Future<Tokens> login(String user, String password); }   // POST auth/login {login, password}
class LoginScreen extends ConsumerStatefulWidget {}       // works on the active account
```

Screen: logo, institution name, host in small muted text; fields `login-user`, `login-password`; button `login-submit`; «¿Olvidaste tu contraseña?» (`forgot-password`) opens `<origin>/forgot-password` in the external browser; `change-institution` goes to `institutions` if more than one account, else `connect`; provider area filled in Task 9. The saved name and logo paint at once; `refreshBrand` runs behind and saves only if changed, ignoring its failures. If `auth-methods` fails, show the password form plus the failure message with a retry.

- [ ] **Step 1: Failing tests**

```dart
late FakeServer server;
setUp(() {
  server = FakeServer();
  server.on('GET', 'public/auth-methods', (_) => FakeReply.json({'methods': ['local']}));
});
Future<void> signIn(WidgetTester t) async {
  await t.pumpAndSettle();
  await t.enterText(find.byKey(const Key('login-user')), 'ana');
  await t.enterText(find.byKey(const Key('login-password')), 'secreta');
  await t.tap(find.byKey(const Key('login-submit')));
}
testWidgets('shows the institution and its host', (t) async {
  await pumpApp(t, accounts: [fakeAccount()], server: server, location: Routes.login);
  await t.pumpAndSettle();
  expect(find.text('Colegio San Marcos'), findsOneWidget);
  expect(find.text('inst.test'), findsOneWidget);
});
testWidgets('signs in and lands on home', (t) async {
  server.on('POST', 'auth/login', (_) => FakeReply.json({'accessToken': 'at', 'refreshToken': 'rt'}));
  server.on('GET', 'auth/me', (_) => FakeReply.json({'id': 'u1', 'displayName': 'Ana Pérez'}));
  final secrets = MemorySecretStore();
  final c = await pumpApp(t, accounts: [fakeAccount()], server: server, secrets: secrets, location: Routes.login);
  await signIn(t);
  await t.pumpAndSettle();
  expect(c.read(accountsProvider).active!.userName, 'Ana Pérez');
  expect(await secrets.read('refresh.a1'), 'rt');
});
testWidgets('wrong password: message, still on the form', (t) async {
  server.on('POST', 'auth/login', (_) => FakeReply.problem(401, 'INVALID_CREDENTIALS'));
  await pumpApp(t, accounts: [fakeAccount()], server: server, location: Routes.login);
  await signIn(t);
  await t.pumpAndSettle();
  expect(find.text('Usuario o contraseña incorrectos.'), findsOneWidget);
});
testWidgets('a double tap sends one request', (t) async {
  server.on('POST', 'auth/login', (_) async {
    await Future<void>.delayed(const Duration(seconds: 1));
    return FakeReply.problem(401, 'INVALID_CREDENTIALS');
  });
  await pumpApp(t, accounts: [fakeAccount()], server: server, location: Routes.login);
  await signIn(t);
  await t.tap(find.byKey(const Key('login-submit')), warnIfMissed: false);
  await t.pumpAndSettle(const Duration(seconds: 2));
  expect(server.count('POST', 'auth/login'), 1);
});
```

- [ ] **Step 2: Run** `flutter test test/features/auth` — expected: FAIL.
- [ ] **Step 3: Implement.** Use `AutofillGroup` with username/password hints; submit on keyboard «done»; empty fields do not send. Home is still a stub route.
- [ ] **Step 4: Run** `flutter analyze && flutter test` — expected: PASS.
- [ ] **Step 5: Commit** `feat(mobile): sign in with user and password`

---

### Task 9: Sign in with Google and Microsoft

**Files:**
- Create: `mobile/lib/features/auth/domain/sso_callback.dart`, `mobile/lib/features/auth/data/{web_auth.dart, sso_sign_in.dart}`
- Modify: `login_screen.dart`, `mobile/android/app/src/main/AndroidManifest.xml`
- Test: `mobile/test/features/auth/{sso_sign_in_test.dart, login_sso_test.dart}`

**Interfaces — Consumes:** Task 1 contract through Task 2 route; `AuthApi.methods`.
**Produces:**

```dart
({String? pass, String? error}) parseSsoCallback(Uri uri);
abstract interface class WebAuth { Future<Uri?> authenticate(Uri url); }   // null = the person closed the sheet
class SystemWebAuth implements WebAuth {}   // FlutterWebAuth2, scheme AppConfig.callbackScheme
final webAuthProvider = Provider<WebAuth>((_) => SystemWebAuth());
sealed class SsoOutcome {}
class SsoSignedIn extends SsoOutcome { final Tokens tokens; }
class SsoCancelled extends SsoOutcome {}
class SsoSignIn { SsoSignIn(ApiClient client, WebAuth web); Future<SsoOutcome> run(String provider); }  // errors throw Failure(FailureKind.sso, code:)
```

`run`: `POST auth/sso/start {provider, client: 'app'}` → open `authorizationUrl` → parse → `POST auth/sso/exchange {pase, binding}`. The binding stays in memory. `error=cancelled` or a closed sheet → `SsoCancelled`, no message. A callback without pass or error → `Failure(sso, code: 'failed')`.

Buttons `sso-google`, `sso-microsoft`, only for methods the server returns; while running show «Ingresando…» and disable every button.

- [ ] **Step 1: Failing tests**

```dart
// test/support/fake_web_auth.dart
class FakeWebAuth implements WebAuth {
  FakeWebAuth(this.result, {this.delay = Duration.zero});
  final Uri? result; final Duration delay; int opened = 0;
  @override
  Future<Uri?> authenticate(Uri url) async { opened++; await Future<void>.delayed(delay); return result; }
}

// sso_sign_in_test.dart
late FakeServer server;
late ApiClient client;
setUp(() {
  server = FakeServer();
  client = ApiClient(Uri.parse('https://inst.test'), adapter: server);
  server.on('POST', 'auth/sso/start', (_) => FakeReply.json({'authorizationUrl': 'https://accounts.test/o', 'binding': 'b1'}));
  server.on('POST', 'auth/sso/exchange', (_) => FakeReply.json({'accessToken': 'at', 'refreshToken': 'rt'}));
});
test('exchanges the pass with the binding it kept', () async {
  final out = await SsoSignIn(client, FakeWebAuth(Uri.parse('aulasvirtuales://sso?pase=p1'))).run('google');
  expect((out as SsoSignedIn).tokens.accessToken, 'at');
  expect(server.requests.first.data, {'provider': 'google', 'client': 'app'});
  expect(server.requests.last.data, {'pase': 'p1', 'binding': 'b1'});
});
test('closing the sheet or cancelling is not an error', () async {
  for (final result in [null, Uri.parse('aulasvirtuales://sso?error=cancelled')]) {
    expect(await SsoSignIn(client, FakeWebAuth(result)).run('google'), isA<SsoCancelled>());
  }
});
test('a provider error reaches the screen with its code', () async {
  await expectLater(SsoSignIn(client, FakeWebAuth(Uri.parse('aulasvirtuales://sso?error=not_registered'))).run('google'),
      throwsA(isA<Failure>().having((f) => f.code, 'code', 'not_registered')));
});

// login_sso_test.dart  (setUp: same server routes plus public/auth-methods {'methods': ['local', 'google']})
Future<void> open(WidgetTester t, FakeWebAuth web) async {
  await pumpApp(t, accounts: [fakeAccount()], server: server, location: Routes.login,
      overrides: [webAuthProvider.overrideWithValue(web)]);
  await t.pumpAndSettle();
}
testWidgets('offers only the providers of the institution', (t) async {
  await open(t, FakeWebAuth(null));
  expect(find.byKey(const Key('sso-google')), findsOneWidget);
  expect(find.byKey(const Key('sso-microsoft')), findsNothing);
});
testWidgets('a double tap opens one sheet', (t) async {
  final web = FakeWebAuth(null, delay: const Duration(seconds: 1));
  await open(t, web);
  await t.tap(find.byKey(const Key('sso-google')));
  await t.pump();
  await t.tap(find.byKey(const Key('sso-google')), warnIfMissed: false);
  await t.pumpAndSettle(const Duration(seconds: 2));
  expect(web.opened, 1);
});
testWidgets('not_registered shows its message', (t) async {
  await open(t, FakeWebAuth(Uri.parse('aulasvirtuales://sso?error=not_registered')));
  await t.tap(find.byKey(const Key('sso-google')));
  await t.pumpAndSettle();
  expect(find.text('No tienes una cuenta en esta institución.'), findsOneWidget);
});
```

- [ ] **Step 2: Run** `flutter test test/features/auth` — expected: FAIL.
- [ ] **Step 3: Implement.** Register the callback activity for scheme `aulasvirtuales` exactly as the README of the installed `flutter_web_auth_2` version describes (Android only; iOS needs nothing).
- [ ] **Step 4: Run** `flutter analyze && flutter test && flutter build apk --debug` — expected: PASS. If Gradle rejects the default JDK, set `flutter config --jdk-dir` to a JDK 17 or 21 and say so in the report.
- [ ] **Step 5: Commit** `feat(mobile): sign in with Google and Microsoft through the system browser`

---

### Task 10: Institution list, home and startup

**Files:**
- Create: `mobile/lib/features/institutions/presentation/institutions_screen.dart`, `mobile/lib/features/home/presentation/home_screen.dart`
- Modify: `mobile/lib/app_router.dart`
- Test: `mobile/test/features/institutions/institutions_screen_test.dart`, `mobile/test/features/home/home_screen_test.dart`, `mobile/test/app_router_test.dart`

**Interfaces — Consumes:** `buildRouter` (Task 6; replace its remaining stubs here), `SessionManager.signOut`, `AccountsController`, `InstitutionApi.refreshBrand`.

List: one row per account (`row-<id>`): logo, name, then the person's name, or «Sesión vencida» in `warning`, or «Sin sesión». Tap → `select`, then `home` (the guard sends to `login` if needed). Row menu `menu-<id>` → «Quitar institución» → confirm dialog → `signOut` then `remove`; with none left go to `connect`. Button `add-institution` → `connect`. Gear → settings.

Home: logo in the app bar, «Hola, {name}», the `comingSoon` block, `switch-institution` → `institutions`, `sign-out` → `signOut` → `institutions`. Home paints from the saved account; `refreshBrand` runs behind, as on the login screen.

- [ ] **Step 1: Failing tests**

```dart
// app_router_test.dart
testWidgets('no institutions: connect', (t) async {
  await pumpApp(t);
  await t.pumpAndSettle();
  expect(find.byKey(const Key('address-field')), findsOneWidget);
});
testWidgets('one signed in: straight to home, even with no network', (t) async {
  final server = FakeServer()
    ..on('GET', 'public/tenant', (_) => FakeReply.offline())
    ..on('GET', 'public/theme', (_) => FakeReply.offline());
  await pumpApp(t, accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')], server: server);
  await t.pumpAndSettle();
  expect(find.text('Hola, Ana'), findsOneWidget);
});
testWidgets('a session that expires while on home goes to that login', (t) async {
  final c = await pumpApp(t, accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')]);
  await c.read(accountsProvider.notifier).markExpired('a1');
  await t.pumpAndSettle();
  expect(find.byKey(const Key('login-user')), findsOneWidget);
});

// institutions_screen_test.dart
final three = [
  fakeAccount(status: AccountStatus.signedIn, userName: 'Ana Pérez'),
  fakeAccount(id: 'a2', origin: 'https://b.test', name: 'Instituto Técnico', status: AccountStatus.expired),
  fakeAccount(id: 'a3', origin: 'https://c.test', name: 'Academia Norte'),
];
testWidgets('shows who is signed in where', (t) async {
  await pumpApp(t, accounts: three, location: Routes.institutions);
  await t.pumpAndSettle();
  for (final text in ['Ana Pérez', 'Sesión vencida', 'Sin sesión']) {
    expect(find.text(text), findsOneWidget);
  }
});
testWidgets('an expired one opens its login', (t) async {
  await pumpApp(t, accounts: three, location: Routes.institutions);
  await t.pumpAndSettle();
  await t.tap(find.byKey(const Key('row-a2')));
  await t.pumpAndSettle();
  expect(find.byKey(const Key('login-user')), findsOneWidget);
});
testWidgets('removing asks first', (t) async {
  final c = await pumpApp(t, accounts: three, location: Routes.institutions);
  await t.pumpAndSettle();
  Future<void> ask() async {
    await t.tap(find.byKey(const Key('menu-a3')));
    await t.pumpAndSettle();
    await t.tap(find.text('Quitar institución'));
    await t.pumpAndSettle();
  }
  await ask();
  await t.tap(find.text('Cancelar'));
  await t.pumpAndSettle();
  expect(c.read(accountsProvider).accounts, hasLength(3));
  await ask();
  await t.tap(find.text('Quitar'));
  await t.pumpAndSettle();
  expect(c.read(accountsProvider).accounts, hasLength(2));
});

// home_screen_test.dart
testWidgets('signing out revokes on the server and keeps the institution', (t) async {
  final server = FakeServer()..on('POST', 'auth/logout', (_) => FakeReply.html('', status: 204));
  final secrets = MemorySecretStore();
  await secrets.write('refresh.a1', 'r1');
  await pumpApp(t, accounts: [fakeAccount(status: AccountStatus.signedIn, userName: 'Ana')], server: server, secrets: secrets);
  await t.pumpAndSettle();
  await t.tap(find.byKey(const Key('sign-out')));
  await t.pumpAndSettle();
  expect(server.count('POST', 'auth/logout'), 1);
  expect(find.text('Sin sesión'), findsOneWidget);
});
```

- [ ] **Step 2: Run** `flutter test` — expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `flutter analyze && flutter test` — expected: PASS.
- [ ] **Step 5: Commit** `feat(mobile): institution list, minimal home and startup routing`

---

### Task 11: App settings

**Files:**
- Create: `mobile/lib/features/settings/domain/app_settings.dart`, `mobile/lib/features/settings/presentation/settings_screen.dart`
- Modify: `mobile/lib/app.dart` (locale and theme mode), `app_router.dart`
- Test: `mobile/test/features/settings/settings_test.dart`

**Interfaces — Produces:**

```dart
class AppSettings { const AppSettings({this.locale, this.themeMode = ThemeMode.system}); final Locale? locale; final ThemeMode themeMode; }
class SettingsController extends Notifier<AppSettings> { Future<void> setLocale(Locale? l); Future<void> setThemeMode(ThemeMode m); }
final settingsProvider = NotifierProvider<SettingsController, AppSettings>(SettingsController.new);
```

Persisted under `settings.locale` (`es`, `en`, absent = system) and `settings.theme`. Screen: «Idioma» (Sistema, Español, English), «Apariencia» (Sistema, Claro, Oscuro), «Acerca de» → version from `package_info_plus` and `showLicensePage`. `pumpApp` sets the test platform locale to `es` and lets `settingsProvider` decide.

- [ ] **Step 1: Failing tests**

```dart
test('choices survive a restart', () async {
  final prefs = MemoryPrefs();
  final n = makeContainer(prefs: prefs).read(settingsProvider.notifier);
  await n.setLocale(const Locale('en'));
  await n.setThemeMode(ThemeMode.dark);
  final s = makeContainer(prefs: prefs).read(settingsProvider);
  expect((s.locale, s.themeMode), (const Locale('en'), ThemeMode.dark));
});
testWidgets('changing the language changes the screen at once', (t) async {
  await pumpApp(t, location: Routes.settings);
  await t.pumpAndSettle();
  await t.tap(find.text('Idioma'));
  await t.pumpAndSettle();
  await t.tap(find.text('English'));
  await t.pumpAndSettle();
  expect(find.text('Settings'), findsOneWidget);
});
```

- [ ] **Step 2: Run** `flutter test test/features/settings` — expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `flutter analyze && flutter test` — expected: PASS.
- [ ] **Step 5: Commit** `feat(mobile): app settings for language and appearance`

---

### Task 12: Run it for real, and document

**Files:**
- Modify: `mobile/README.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md` (only if something was learned)

- [ ] **Step 1: Start the local stack** — `make up` (repo root); the demo institution is `http://demo.localhost:3000`.
- [ ] **Step 2: iOS simulator** — `cd mobile && flutter run --dart-define=BASE_DOMAIN=localhost:3000 --dart-define=ALLOW_HTTP=true`. Walk: connect `demo` → logo and name → sign in with the seed user → home → close and reopen (lands on home) → sign out → list says «Sin sesión» → remove. Check light and dark, and the largest system font on the login screen. Take screenshots.
- [ ] **Step 3: Android emulator** — `adb reverse tcp:3000 tcp:3000`, same walk. If `demo.localhost` does not resolve on the emulator, report it as not verified; do not weaken the address rules to work around it.
- [ ] **Step 4: Google/Microsoft** — needs an institution with Google active and a provider client whose return URL reaches the stack. If the local stack has none, try it after Tasks 1 and 2 are deployed and report it as not verified until then; do not deploy without the owner's order.
- [ ] **Step 5: Write `mobile/README.md`** (how to run, the two `--dart-define`s, the folder structure, the import rules, how to add a feature) and update `estado-actual.md` with what was verified and what was not.
- [ ] **Step 6: Commit** `docs(mobile): how to run the app and current state`
