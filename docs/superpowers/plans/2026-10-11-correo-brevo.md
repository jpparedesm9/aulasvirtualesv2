# Correo saliente con proveedor intercambiable (Brevo) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Enviar los correos de la plataforma por Brevo, con el proveedor y sus credenciales configurables desde el portal superadmin y con la costura para cambiar a SES u otro sin tocar a los llamadores.

**Architecture:** Módulo nuevo `mail` (API pública = el `EmailSender` ya existente en `shared.mail`, que no cambia). `RoutingEmailSender` elige el proveedor (`EmailProvider`: `log` o `brevo`) leyendo ajustes cifrados de plataforma y entrega el envío a un `MailDispatcher` (cola en memoria acotada + trabajadores fijos sobre hilos virtuales), de modo que `send` vuelve de inmediato. Pantalla «Correo» en el portal con el patrón de Bunny.

**Tech Stack:** Spring Boot 4 / Java 21 / Spring Modulith, `java.net.http.HttpClient`, Jackson 3 (`tools.jackson`), JUnit 5 + AssertJ + Testcontainers, Next.js 16 + React Hook Form + zod/mini + Vitest.

**Spec:** `docs/superpowers/specs/2026-10-11-correo-brevo-diseno.md` (aprobada). Referencia, no fuente: el prototipo descartable del commit `cad58d4` (`git show cad58d4:<ruta>`); se portan piezas solo después de escribir y ver fallar su test.

## Global Constraints

- `EmailSender` y `EmailMessage(to, subject, body)` en `shared.mail` **no cambian**. Sin migración Flyway. Sin cola duradera, reintentos, plantillas HTML ni webhooks.
- Claves nuevas: `mail.provider` (`log`|`brevo`; vacío = `log`), `mail.from_address`, `mail.from_name` (≤ 100, sin caracteres de control), `mail.reply_to`, `mail.brevo.api_key` (**secreta**, sin espacios, 16–256).
- Con Brevo son obligatorias `mail.from_address` y `mail.brevo.api_key`. Un proveedor elegido pero incompleto **falla con mensaje claro** y nunca cae al log.
- `app.mail`: `log-body` (defecto `true`; prod `false`), `brevo.api-base-url` (defecto `https://api.brevo.com/v3`; **https obligatorio salvo `localhost`/`127.0.0.1`**, validado al arrancar), `brevo.connect-timeout` 5 s, `brevo.request-timeout` 10 s, `send.workers` 8, `send.queue-capacity` 2000, `send.shutdown-wait` 10 s.
- Brevo: `POST /smtp/email` (cabecera `api-key`, sin redirecciones, cuerpo de respuesta limitado a 64 KiB) y `GET /account` para verificar sin enviar. Mensaje de Brevo recortado a 200 caracteres. El 401 menciona «clave rechazada **o IP del servidor no autorizada**».
- La clave nunca aparece en respuestas, logs, auditoría ni `toString()`. En logs de fallo el destinatario va enmascarado (`a***@dominio`).
- `PUT`: no secreto en blanco = borrar; secreto en blanco = conservar; un resultado incompleto → `422` con `missing` y **no guarda nada**. `POST /test` no guarda nada. Auditoría `mail.test` sin valores.
- Límites de módulo Modulith: todo bajo `mail.internal`; `ModularityTest` debe seguir en verde. Textos de UI en `messages/es.json` y `messages/en.json`. Controladores de portal con `@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")` y `@ConditionalOnProperty(app.platform.admin-api-enabled)`.
- Ejecución: los tests de integración backend necesitan Docker (`docker ps`; si falla, `sudo dockerd > /tmp/claude-0/dockerd.log 2>&1 &`). Backend: `cd backend && ./mvnw -q test -Dtest=<Clase>`. Frontend con Node 22: `npm_config_engine_strict=false pnpm i --frozen-lockfile` una vez; luego `npx vitest run <ruta>`, `npx tsc --noEmit`, `npx eslint .` desde `frontend/`.
- Rama `feature/correo-brevo`. Commits al final de cada tarea, con las líneas de atribución exigidas por la sesión.

## Review Focus

1. Destinatario con saltos de línea o caracteres de control: el log de fallo no debe producir líneas falsas y debe ir enmascarado (Task 4).
2. Brevo responde 2xx con cuerpo vacío o no JSON: el envío cuenta como correcto, sin excepción (Task 3).
3. Asunto y cuerpo con tildes, ñ y emoji llegan como UTF-8 intacto a Brevo (Task 3).
4. Se cambia el proveedor o se borra la clave mientras hay correos en cola: los ya encolados usan la configuración **capturada al encolar** y ninguno lanza `NullPointerException` (Task 5).
5. `to` en blanco o nulo, y envío tras iniciar el apagado: el primero falla en el acto con `MailException`; el segundo se descarta con aviso, sin propagar excepción (Tasks 4 y 5).

---

### Task 0: Retirar el prototipo

**Files:** revierte `cad58d4` (sin tocar la spec ni este plan).

- [ ] **Step 1:** `git revert --no-commit cad58d4`. Esperado: `LoggingEmailSender.java` y su test vuelven; desaparecen `mail/`, `FakeBrevo.java`, `frontend/src/app/platform/console/settings/mail/` y las claves/estrings de correo.
- [ ] **Step 2:** `cd backend && ./mvnw -q test -Dtest=LoggingEmailSenderTest,ModularityTest` → PASS.
- [ ] **Step 3: Commit** `revert(mail): retira el prototipo; se rehace con TDD según la spec` (el historial conserva `cad58d4` como referencia).

### Task 1: Claves de ajuste y validadores

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingKeys.java`, `.../settings/internal/SettingRegistry.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/settings/internal/MailSettingRegistryTest.java` (mismo estilo que `AiSettingRegistryTest`)

**Interfaces:**
- Produces: `SettingKeys.MAIL_PROVIDER`, `MAIL_FROM_ADDRESS`, `MAIL_FROM_NAME`, `MAIL_REPLY_TO`, `MAIL_BREVO_API_KEY` (strings con los nombres de la tabla de la spec §4) y `SettingKeys.MAIL: List<String>` con las cinco; `SettingRegistry.require(key)` las reconoce (la API key como `secret=true`).

- [ ] **Step 1: Test que falla** — `MailSettingRegistryTest`: `mail.provider` acepta `log` y `brevo`, rechaza `smtp`, `""` y `BREVO`; `mail.from_address`/`mail.reply_to` aceptan `no-reply@aulasvirtuales.cloud`, rechazan `Aulas <a@b.co>`, `a@b`, `a b@c.co`, `a@b.co\r\nBcc: x@y.co`; `mail.from_name` acepta «Aulas Virtuales» y 100 caracteres, rechaza 101 y `"A\nB"`; `mail.brevo.api_key` acepta 16 y 256 caracteres sin espacios, rechaza 15, 257 y una con espacio; `SettingRegistry.require(MAIL_BREVO_API_KEY).secret()` es true y las otras cuatro false; `SettingKeys.MAIL` contiene exactamente las cinco.
- [ ] **Step 2:** `./mvnw -q test -Dtest=MailSettingRegistryTest` → FAIL (no compila).
- [ ] **Step 3:** Añadir las constantes, `SettingKeys.MAIL` y los cinco `def(...)` al registro con patrones propios (`EMAIL`, conjunto `log`/`brevo`, `displayName` sin `Character.isISOControl`, `API_KEY` ya existente de 16–256 sin espacios).
- [ ] **Step 4:** Misma orden → PASS; además `-Dtest=SettingRegistryTest,AiSettingRegistryTest,PlatformSettingServiceTest` → PASS.
- [ ] **Step 5: Commit** `feat(mail): claves de ajuste del correo y sus validadores`.

### Task 2: Núcleo del módulo y proveedor `log`

**Files:**
- Create en `backend/src/main/java/cloud/aulasvirtuales/lms/mail/internal/`: `MailConfig.java`, `MailException.java`, `MailProperties.java`, `EmailProvider.java`, `MailConfigProvider.java`, `LogEmailProvider.java`
- Modify: `backend/src/main/resources/application.yml` (bloque `app.mail` de la spec §4)
- Test (en `src/test/.../mail/internal/`): `MailConfigTest`, `MailPropertiesTest`, `LogEmailProviderTest`, `MailConfigProviderTest`

**Interfaces:**
- Produces:
  - `record MailConfig(String provider, String fromAddress, String fromName, String replyTo, String brevoApiKey)` con `String effectiveProvider()` (`log` si es nulo/blanco), `List<String> missing()` (con Brevo: `"mail.from_address"`, `"mail.brevo.api_key"` en ese orden), `boolean isConfigured()` (proveedor ≠ `log` y sin faltantes), `MailConfig withProposed(String provider, String fromAddress, String fromName, String replyTo, String brevoApiKey)` (no vacío se superpone, vacío o nulo conserva), constantes `LOG="log"`, `BREVO="brevo"`; `toString()` sin la clave.
  - `class MailException extends RuntimeException` con `MailException(int status, String message[, Throwable cause])`, `int status()`, `boolean transientFailure()` (status 0, 429 o ≥ 500).
  - `record MailProperties(boolean logBody, Brevo brevo, Send send)` (`@ConfigurationProperties("app.mail")`, `@DefaultValue` de la spec); `record Brevo(String apiBaseUrl, Duration connectTimeout, Duration requestTimeout)` con validación https/bucle local en el constructor compacto; `record Send(int workers, int queueCapacity, Duration shutdownWait)` (workers y capacidad ≥ 1).
  - `interface EmailProvider { String id(); void send(MailConfig config, EmailMessage message); String verify(MailConfig config); }` (ambos lanzan `MailException`).
  - `@Component MailConfigProvider` con `MailConfig current()`; si `PlatformSettings.snapshot()` lanza `DataAccessException` devuelve configuración vacía (proveedor `log`) y avisa solo con la clase de la excepción.
  - `@Component LogEmailProvider implements EmailProvider` (`id()` = `log`): registra `to`/`subject` siempre y el cuerpo solo con `logBody`.
- Nota: **`LoggingEmailSender` se mantiene** hasta la Task 5 (no puede quedar el contexto sin un `EmailSender`).

- [ ] **Step 1: Tests que fallan.** `MailConfigTest`: vacío → `effectiveProvider()=="log"` y `isConfigured()==false`; `brevo` sin nada → `missing()==["mail.from_address","mail.brevo.api_key"]`; `brevo` completo → `isConfigured()`; `withProposed("", null, "x", " ", null)` conserva lo guardado y aplica solo `"x"`; `toString()` no contiene la clave. `MailPropertiesTest`: defaults `workers==8`, `queueCapacity==2000`, `shutdownWait==10s`, URL `https://api.brevo.com/v3`; `http://127.0.0.1:1234/v3` y `http://localhost/v3` válidas; `http://api.brevo.com/v3` lanza `IllegalArgumentException`. `LogEmailProviderTest`: portar los tres casos de `LoggingEmailSenderTest` (cuerpo omitido con `logBody=false` y argumento sin el cuerpo; cuerpo presente con `true`). `MailConfigProviderTest` (mock de `PlatformSettings`): lee los cinco valores; con `DataAccessException` devuelve `effectiveProvider()=="log"`.
- [ ] **Step 2:** `./mvnw -q test -Dtest='MailConfigTest,MailPropertiesTest,LogEmailProviderTest,MailConfigProviderTest'` → FAIL.
- [ ] **Step 3:** Implementar las seis clases y el YAML (`log-body: ${MAIL_LOG_BODY:true}`, `brevo.api-base-url: ${MAIL_BREVO_API_BASE_URL:https://api.brevo.com/v3}`, timeouts, `send.*`); `application-prod.yml` conserva `log-body: ${MAIL_LOG_BODY:false}`.
- [ ] **Step 4:** Misma orden → PASS; `-Dtest=ModularityTest,LoggingEmailSenderTest` → PASS.
- [ ] **Step 5: Commit** `feat(mail): núcleo del módulo, configuración y proveedor log`.

### Task 3: Proveedor Brevo y servidor simulado

**Files:**
- Create: `.../mail/internal/BrevoEmailProvider.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/support/FakeBrevo.java`
- Modify: `backend/src/test/java/cloud/aulasvirtuales/lms/AbstractIntegrationTest.java` (añadir `app.mail.brevo.api-base-url` → `FakeBrevo.get().baseUrl()`)
- Test: `.../mail/internal/BrevoEmailProviderTest.java`

**Interfaces:**
- Consumes: `EmailProvider`, `MailConfig`, `MailException`, `MailProperties` (Task 2).
- Produces: `@Component BrevoEmailProvider implements EmailProvider` (`id()` = `brevo`); `static String describe(int status, String brevoMessage)`; `FakeBrevo` (singleton por JVM, `API_KEY`, `baseUrl()` terminada en `/v3`, `reset()`, `sent(): List<Sent>` con `from/fromName/to/subject/text/replyTo`, `failWith(int)`, y un modo para responder 201 con cuerpo vacío o no JSON); valida la cabecera `api-key` (401 si no coincide) y atiende `GET /v3/account` y `POST /v3/smtp/email`.

- [ ] **Step 1: Tests que fallan** (`FakeBrevo` primero, sin `BrevoEmailProvider`): envía remitente, nombre, destinatario, asunto, texto y `replyTo`; omite nombre y `replyTo` si no hay; `verify` devuelve texto con «Aulas Test» y `sent()` queda vacío; clave equivocada → `MailException` status 401, `transientFailure()==false`, mensaje con «clave API» e «IP» y **sin** la clave; `failWith(503)` y `failWith(429)` → `transientFailure()==true` (el de 429 menciona «429»); host inalcanzable → status 0; `describe(400, "x".repeat(500))` termina en «…» y mide < 260; **Review Focus 2:** respuesta 201 con cuerpo vacío y con `"no-json"` → `send` no lanza; **Review Focus 3:** asunto `"Contraseña — ¡Hola! 🎓"` y cuerpo con `ñ`/emoji llegan idénticos a `FakeBrevo.sent()`.
- [ ] **Step 2:** `./mvnw -q test -Dtest=BrevoEmailProviderTest` → FAIL.
- [ ] **Step 3:** Implementar con `HttpClient` (sin redirecciones, `connectTimeout`/`requestTimeout`, lectura limitada a 64 KiB, JSON UTF-8). Cuerpo de envío: `sender{email,name?}`, `to[{email}]`, `subject`, `textContent`, `replyTo{email}?`. `verify` lee `GET /account` y devuelve «Clave API de Brevo válida (cuenta <companyName|email>)».
- [ ] **Step 4:** Misma orden → PASS.
- [ ] **Step 5: Commit** `feat(mail): proveedor Brevo sobre la API transaccional v3`.

### Task 4: Despachador acotado

**Files:**
- Create: `.../mail/internal/MailDispatcher.java`, `.../mail/internal/MaskedAddress.java`
- Test: `MailDispatcherTest.java`, `MaskedAddressTest.java`

**Interfaces:**
- Consumes: `EmailProvider`, `MailConfig`, `MailException`, `MailProperties.Send`.
- Produces: `record Delivery(EmailProvider provider, MailConfig config, EmailMessage message)`; `@Component MailDispatcher` con `void submit(Delivery d)` (no lanza nunca; si la cola está llena o se está apagando, **descarta con aviso**) y cierre `@PreDestroy` que espera hasta `shutdownWait`; `static String MaskedAddress.of(String address)` → `a***@dominio` (nulo/sin `@` → `***`; elimina caracteres de control).
- Diseño: `ThreadPoolExecutor(workers, workers, …, ArrayBlockingQueue(queueCapacity), hilos virtuales)`; `RejectedExecutionException` = descarte. Cada tarea captura `RuntimeException` y registra una sola vez tipo de fallo + destinatario enmascarado, sin reintento.

- [ ] **Step 1: Tests que fallan.** `MaskedAddressTest`: `ana@example.test` → `a***@example.test`; `null`, `""`, `"sin-arroba"` → `***`; **Review Focus 1:** `"a\r\nINFO fake@x.co"` no deja `\r`/`\n` en la salida. `MailDispatcherTest` (proveedor falso con `CountDownLatch`/contador): `submit` vuelve antes de que termine un envío bloqueado; con `workers=3` y 20 entregas el máximo observado de envíos simultáneos es ≤ 3 y las 20 se completan; con `workers=8`, `queueCapacity=2000` se completan 1000 sin pérdida; con `workers=1`, `queueCapacity=2` y el primer envío bloqueado, la 4.ª entrega se descarta con aviso y `submit` no lanza; un proveedor que lanza `MailException` no impide las demás y el log contiene el destinatario enmascarado y no el completo (ListAppender de logback); **Review Focus 5:** `submit` tras `close()` no lanza y avisa; el cierre espera a los envíos en curso hasta `shutdownWait` y no más.
- [ ] **Step 2:** `./mvnw -q test -Dtest='MailDispatcherTest,MaskedAddressTest'` → FAIL.
- [ ] **Step 3:** Implementar según el diseño; el constructor acepta `MailProperties` (o `MailProperties.Send`) para poder probar con tamaños pequeños.
- [ ] **Step 4:** Misma orden → PASS (ejecutarla dos veces seguidas: no debe haber tests dependientes del tiempo).
- [ ] **Step 5: Commit** `feat(mail): despachador de envíos con cola acotada y trabajadores fijos`.

### Task 5: Enrutador, «probar» y sustitución del sender de log

**Files:**
- Create: `.../mail/internal/RoutingEmailSender.java`, `.../mail/internal/MailTester.java`
- Delete: `backend/src/main/java/cloud/aulasvirtuales/lms/platform/internal/LoggingEmailSender.java` y su `LoggingEmailSenderTest.java`
- Test: `RoutingEmailSenderTest.java`, `MailTesterTest.java`

**Interfaces:**
- Consumes: `MailConfigProvider.current()`, `List<EmailProvider>`, `MailDispatcher.submit(Delivery)`, `Delivery`.
- Produces: `@Component RoutingEmailSender implements EmailSender, ApplicationRunner` con `void send(EmailMessage)` y `EmailProvider provider(MailConfig c)` (lanza `MailException` si el proveedor es desconocido —«Proveedor de correo desconocido: x»— o si `c.missing()` no está vacío —«Correo sin configurar: falta mail.from_address, …»—); `run(...)` registra el aviso de modo solo registro o de proveedor incompleto al arrancar. `@Component MailTester` con `record TestResult(boolean ok, String step, String message, long elapsedMs)` y `TestResult test(MailConfig c, String sendTo)`: `step` ∈ `config` · `verify` · `send` · `done`; síncrono y **sin pasar por el despachador**; con `sendTo` en blanco solo verifica.
- Reglas de `send`: lee `MailConfig` **una vez** y lo captura en el `Delivery` (**Review Focus 4**); `to` nulo o en blanco → `MailException` inmediata (**Review Focus 5**); el resto del trabajo es del despachador.

- [ ] **Step 1: Tests que fallan.** `RoutingEmailSenderTest` (proveedores falsos y despachador real pequeño o falso): sin ajustes → envía por `log`; con `brevo` completo → por `brevo`, y al cambiar a `log` en caliente → por `log`; `brevo` incompleto → `MailException` con ambas claves en el mensaje y nada llega a `log`; proveedor `ses` → `MailException` que lo nombra; `to` blanco → `MailException`; **Review Focus 4:** se encola con Brevo completo (despachador bloqueado), se borra la clave, se libera → el envío usó la clave original y nadie lanzó; `send` vuelve antes de que el proveedor termine. `MailTesterTest`: incompleto → `step=="config"`; clave rechazada → `ok=false`, `step=="verify"`; verifica y no envía sin `sendTo`; con `sendTo` envía y `message` lo dice; con `log` el mensaje dice «registrado en el log».
- [ ] **Step 2:** `./mvnw -q test -Dtest='RoutingEmailSenderTest,MailTesterTest'` → FAIL.
- [ ] **Step 3:** Implementar ambas; borrar `LoggingEmailSender` y su test (su cobertura ya vive en `LogEmailProviderTest`).
- [ ] **Step 4:** `./mvnw -q test -Dtest='RoutingEmailSenderTest,MailTesterTest,ModularityTest,PasswordResetFlowTest,RegistrationFlowTest,ContextLoadsTest'` → PASS (`RecordingEmailSender`, `@Primary` de tests, sigue siendo el sender de los flujos).
- [ ] **Step 5: Commit** `feat(mail): enrutador por proveedor, prueba de conexión y retirada del sender de log`.

### Task 6: API del portal

**Files:**
- Create: `.../mail/internal/web/MailSettingsDtos.java`, `.../mail/internal/web/PlatformMailController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/mail/internal/web/PlatformMailControllerTest.java` (mismo andamiaje que `PlatformBunnyControllerTest`; limpia `SettingKeys.MAIL` en `@AfterEach`)

**Interfaces:**
- Consumes: `PlatformSettings` (`view`, `validate`, `update`, `recordAudit`), `MailConfigProvider`, `MailTester`.
- Produces: `GET|PUT /api/platform/settings/mail`, `POST /api/platform/settings/mail/test`. DTOs: `MailView(List<SettingView> fields, String provider, boolean configured, List<String> missing)`; `MailUpdate(provider, fromAddress, fromName, replyTo, brevoApiKey)` con `Map<String,String> toValues()`, `MailConfig mergeInto(MailConfig)` y `MailConfig applyTo(MailConfig)`; `MailTestRequest(MailUpdate settings, String sendTo)`. El `422` por incompletitud lleva `DomainException(VALIDATION, …).withProperty("missing", List<String>)`; un `sendTo` inválido da `422` con `sendTo: dirección de correo no válida`.

- [ ] **Step 1: Tests que fallan.** Solo `PLATFORM_ADMIN` (401 sin token; 403 con admin de institución); inicio en `provider=="log"`, `configured==false`, 5 campos; guardar Brevo completo → `configured==true`, `last4` de la clave `0000`, el cuerpo no contiene la clave, y `RoutingEmailSender.send` llega a `FakeBrevo.sent()` (esperar con timeout corto, es asíncrono); validaciones `422` (proveedor `smtp`, dirección con nombre, nombre con `\r\n`); `PUT {"provider":"brevo"}` → `422` con `$.missing == ["mail.from_address","mail.brevo.api_key"]` y el proveedor sigue en `log`; `POST /test` con ajustes propuestos válidos → `ok` y `FakeBrevo.sent()` vacío y nada guardado; clave equivocada → `ok=false`, `step=="verify"`, respuesta y auditoría sin la clave; con `sendTo` válido envía un correo real a `FakeBrevo`; `sendTo` inválido → `422`; `{"settings":{"provider":"brevo"}}` → `step=="config"`; la auditoría contiene `mail.test` con `ok=false` y ningún `xkeysib`.
- [ ] **Step 2:** `./mvnw -q test -Dtest=PlatformMailControllerTest` → FAIL.
- [ ] **Step 3:** Implementar DTOs y controlador con las reglas de en blanco de las Global Constraints (se puede portar de `git show cad58d4:backend/.../PlatformMailController.java` tras ver fallar el test).
- [ ] **Step 4:** Misma orden → PASS; luego `./mvnw -q test` completo → `BUILD SUCCESS` (esperado ≈ 1063+ tests, 0 fallos).
- [ ] **Step 5: Commit** `feat(mail): API del portal para configurar y probar el correo`.

### Task 7: Pantalla «Correo» del portal

**Files:**
- Create: `frontend/src/app/platform/console/settings/mail/{page.tsx,lazy-mail-form.tsx,mail-form.tsx,mail-form.test.tsx}`
- Modify: `frontend/src/lib/api/types.ts` (`MailProvider = 'log'|'brevo'`, `MailSettings { fields: SettingView[]; provider: MailProvider; configured: boolean; missing: string[] }`, `MailTestResult = StorageTestResult`), `frontend/src/components/app/platform-shell.tsx` (entrada `/console/settings/mail`, icono `Mail`, tras «Cuotas de material»), `frontend/messages/{es,en}.json` (clave `nav.mail` y bloque `platformMail`; referencia de textos: `git show cad58d4:frontend/messages/es.json`)

**Interfaces:**
- Consumes: `GET|PUT /bff/platform/settings/mail`, `POST /bff/platform/settings/mail/test` con cuerpo `{ settings, sendTo? }`; `useApiForm`, `RadioGroup`, `Field`, `Alert`, `Badge`, `Card` de `@/components/ui`; patrón de `bunny-form.tsx`.
- Produces: `MailForm({ initial }: { initial: MailSettings })`.

- [ ] **Step 1: Test que falla** (`mail-form.test.tsx`): aviso «Modo solo registro» y sin campo de clave hasta elegir Brevo; la clave guardada no se pinta (`type=password`, `autocomplete=new-password`, `placeholder` «••••0000», valor vacío); guardar envía `{provider, fromAddress, fromName, replyTo}` y solo incluye `brevoApiKey` si se escribió, luego `router.refresh()`; un `422` con `missing: ['mail.from_address','mail.brevo.api_key']` marca dos veces «Obligatorio para este proveedor»; «Probar conexión» envía `{ settings: {...} }` y muestra «Correcto (42 ms): …»; «Enviar correo de prueba» está deshabilitado sin destino y envía `sendTo`; un fallo muestra «Falló en el paso «verify»: …»; con `missing: ['mail.brevo.api_key']` aparece «Falta configurar: Clave API de Brevo.»; `expectNoA11yViolations`.
- [ ] **Step 2:** `npx vitest run src/app/platform/console/settings/mail` → FAIL.
- [ ] **Step 3:** Implementar tipos, página en servidor (`requireSession` + `serverApi<MailSettings>`), carga diferida, formulario, entrada de menú y textos es/en (incluida la guía de Brevo con los cinco pasos de la spec §8).
- [ ] **Step 4:** Misma orden → PASS; `npx tsc --noEmit`, `npx eslint .` y `npx vitest run` completo → sin errores; si el presupuesto de bundle se ve afectado, `npx next build && node scripts/check-bundle.mjs`.
- [ ] **Step 5: Commit** `feat(mail): pantalla de correo en el portal de plataforma`.

### Task 8: Despliegue, humo, memoria y verificación final

**Files:**
- Modify: `docs/deploy.md` (nueva sección «13. Correo saliente (módulo `mail`)» tras la §12), `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`
- Create: `infra/smoke-mail.sh` (mismo esqueleto que `infra/smoke-ai.sh`: `/api/platform/settings/mail` debe dar 401 o 404 en la app pública; con `ADMIN_API` y `PLATFORM_TOKEN`, `GET` devuelve `"provider"` y `POST /test` responde `ok`), `memory/decisions/0035-correo-proveedor-intercambiable.md`, `memory/decisions/0036-envio-asincrono-acotado-sin-cola-duradera.md` (formato y `properties` de `0034-…`, con wikilinks)

- [ ] **Step 1:** Escribir la sección de despliegue (pasos en Brevo: autenticar dominio con código de Brevo/DKIM/DMARC en Cloudflare, crear remitente, generar clave, IP autorizada si procede; pasos en el portal; comprobación con `smoke-mail.sh`; «sin migración y sin cambio de comportamiento hasta configurar»; ajuste fino de `send.workers` si Brevo da 429).
- [ ] **Step 2:** Escribir `smoke-mail.sh` y comprobar sintaxis con `bash -n infra/smoke-mail.sh`.
- [ ] **Step 3:** ADR 0035 (proveedor intercambiable por ajuste, Brevo por API, sin SMTP) y ADR 0036 (envío asíncrono con cola en memoria acotada y sin durabilidad; motivo: no filtrar existencia de cuentas por tiempo; los lotes no se pierden hasta `queue-capacity`); actualizar `estado-actual` (campo `actualizado` y qué cambió), el índice y `aprendizajes`.
- [ ] **Step 4: Verificación completa:** `cd backend && ./mvnw -q test` y `cd frontend && npx tsc --noEmit && npx eslint . && npx vitest run` → todo verde, con las cifras reales en el mensaje de cierre.
- [ ] **Step 5:** Revisión de la rama con la skill `requesting-code-review` (diff contra `main` + spec) y corregir hallazgos; luego commit `docs(mail): despliegue, humo y memoria del correo` y `git push -u origin feature/correo-brevo`.
