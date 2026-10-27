# Migración del backend al SDK Java del servicio de vídeo — Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax.

**Goal:** que `backend` hable con el servicio de vídeo solo a través de `com.kiwikoders.video:video-sdk:0.1.1` y desaparezca el cliente HTTP a mano.

**Architecture:** `VideoServiceClients` construye un `VideoServiceClient` del SDK por llamada sobre un `HttpClient` compartido; `VideoServiceTransport` conserva lo que el SDK no cubre (HEAD de entrega, descarga de artefactos con política anti-SSRF). Firmas y webhooks pasan a `PlaybackSigner` / `Webhooks`. Contrato HTTP, frontend y migraciones no cambian.

**Tech Stack:** Spring Boot 4.1.1 (Jackson 3), Java 21, SDK con Jackson 2, JUnit.

**Spec:** el brief «migrar el backend al SDK Java del servicio de vídeo» (2026-10-27, origen VideoProcessor `memory/tasks/0020-aulasvirtuales-migracion-al-sdk.md`), pegado por el usuario en la sesión; su tabla de sustitución es normativa. Paquete de trabajo: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/videoservice/` (= `videoservice/`).

## Global Constraints

- Rama `feat/video-service-sdk`; un commit por tarea; mensajes de commit terminan con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- `maxRetries(0)` en el SDK; `userAgent("aulasvirtuales-backend")`; `followRedirects(NEVER)`.
- No añadir nada al SDK. No pasar el `ObjectMapper` de Spring al SDK.
- Ningún log, excepción persistida ni mensaje lleva clave, secreto, URL prefirmada ni cuerpo de respuesta. Nunca `e.getMessage()` del SDK en texto persistido/registrado/mostrado.
- Código en español como el resto (comentarios, mensajes); mismo estilo que el código vecino.
- Bytes de reproducción y webhook idénticos a hoy; la URL de embed la sigue montando `MediaService.videoServicePlayback`.
- Decisiones 1–7 del brief cerradas; registrar `Ruling:` solo para lo que el brief no cierre (p. ej. `AllowedOrigins` de AV vs SDK: por número de usos).

## Review Focus

- Respuesta de `createUpload` con `upload()==null` → error de proveedor, no NPE.
- `status()==0` con código `NETWORK_ERROR`/`TIMEOUT`/`INTERRUPTED` es transitorio; `ARTIFACT_*` definitivo.
- `describe` y `MediaJobs` no filtran el mensaje del SDK (puede llevar el host).
- 404 de `getVideo`/`deleteVideo`/`getAnalysis` conserva la semántica actual (vacío/false/vacío).
- `forConfig` con clave vacía lanza: los llamadores ya pasaron por `require()`/`isConfigured()`.

---

### Task 1: Dependencia del SDK y test de vectores

**Files:**
- Already staged on branch: `backend/libs-repo/com/kiwikoders/video/video-sdk/0.1.1/{jar,pom}`
- Modify: `backend/pom.xml`, `backend/Dockerfile`
- Create: `backend/src/test/resources/video-service/{playback-vector.json,webhook-vector.json}` (copiar de `../VideoProcessor/docs/integration/`), `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoSdkVectorsTest.java`

**Interfaces:** Produces: SDK en el classpath (`com.kiwikoders.video.*`).

- [ ] **Step 1:** Escribir `VideoSdkVectorsTest` con dos tests: `playbackFirstVector` (primer caso de `playback-vector.json` → `PlaybackSigner.sign(secret, videoId, exp)` igual al token esperado) y `webhookMainVector` (caso principal de `webhook-vector.json` → `Webhooks.verify(...)` true). Leer la forma de los JSON antes de escribirlo.
- [ ] **Step 2:** Run `./mvnw -pl backend -q test -Dtest=VideoSdkVectorsTest` → FAIL (no compila: falta dependencia).
- [ ] **Step 3:** `pom.xml`: `<repositories><repository><id>kiwikoders-local</id><url>file://${project.basedir}/libs-repo</url></repository></repositories>` y dependencia `video-sdk:0.1.1` con comentario «jar de VideoProcessor, etiqueta `sdk-java-0.1.1`, commit `14bb808`». `Dockerfile`: `COPY libs-repo libs-repo` antes del `RUN ... dependency:go-offline`.
- [ ] **Step 4:** Run el test → PASS. Run `./mvnw -pl backend dependency:tree -Dincludes=com.fasterxml.jackson.core` → `jackson-databind` 2.x presente. Run `docker build backend` (si Docker no está disponible, anotarlo en el ledger y verificar con `./mvnw -o dependency:go-offline`).
- [ ] **Step 5:** Commit `build(media): dependencia del SDK del servicio de vídeo 0.1.1 desde libs-repo`.

### Task 2: Firmas con el SDK

**Files:** Modify `media/internal/MediaService.java` (~l.718), `media/internal/web/VideoServiceWebhookController.java` (l.52-53), `FakeVideoServiceTest`, `VideoServicePlaybackFlowTest`; Delete `videoservice/VideoServiceSignatures.java` y `VideoServiceSignaturesTest`.

**Interfaces:** Consumes: `PlaybackSigner.sign(String secret, String videoId, long exp)`, `Webhooks.verify(secret, timestampHeader, byte[] rawBody, signatureHeader, long nowSec, long toleranceSec)`, `Webhooks.DEFAULT_TOLERANCE_SEC` (verificar firmas exactas en `../VideoProcessor/sdk/java/src/main/java/com/kiwikoders/video/`).

- [ ] **Step 1:** Cambiar en los dos tests (`FakeVideoServiceTest`, `VideoServicePlaybackFlowTest`) las llamadas a `VideoServiceSignatures` por las del SDK. Run → siguen en verde (no hay cambio de bytes).
- [ ] **Step 2:** Cambiar `MediaService` y `VideoServiceWebhookController` a SDK. Run `./mvnw -pl backend test -Dtest='VideoService*,FakeVideoServiceTest,VideoSdkVectorsTest'` → PASS.
- [ ] **Step 3:** Borrar `VideoServiceSignatures` y su test; `grep -rn VideoServiceSignatures backend/src` vacío; compilar.
- [ ] **Step 4:** Commit `refactor(media): firmas de reproducción y webhook con el SDK`.

### Task 3: `VideoServiceTransport` (HEAD y descarga de artefactos)

**Files:** Create `videoservice/VideoServiceTransport.java`, `VideoServiceClients.java` (solo el `HttpClient` compartido por ahora; `forConfig` en Task 4); mover tests de descargas/SSRF/tope/plazo desde `VideoServiceHttpClientTest` a `VideoServiceTransportTest`; Modify `VideoKnowledgeIngest`, `VideoServiceConnectionTester`, `VideoKnowledgeIngestTest`.

**Interfaces:**
- Produces: `@Component VideoServiceTransport` con `int headStatus(String url)` y `byte[] downloadArtifact(VideoServiceConfig c, String url, long maxBytes)`; costura `resolver(...)` para pruebas; lanza `com.kiwikoders.video.VideoServiceException`. Reusar de `VideoServiceHttpClient` la forma de construcción con `ArtifactUrlPolicy`, el ejecutor de hilos virtuales y el plazo total.
- `VideoServiceClients` expone el `HttpClient` compartido (`followRedirects(NEVER)`, `connectTimeout(props.connectTimeout())`, `@PreDestroy` cierra).
- Códigos (status 0): `ARTIFACT_URL_INVALID`, `ARTIFACT_URL_REJECTED`, `ARTIFACT_TOO_LARGE`; red/plazo `NETWORK_ERROR`/`TIMEOUT`/`INTERRUPTED`; mensajes fijos sin URL.

- [ ] **Step 1:** Mover los tests; adaptar para esperar la excepción del SDK y su `code()`. Run → FAIL (no existe la clase).
- [ ] **Step 2:** Implementar moviendo el código de `headStatus`/`downloadArtifact`. Run tests → PASS.
- [ ] **Step 3:** `VideoKnowledgeIngest` (descargas) y `VideoServiceConnectionTester` (HEAD) usan `VideoServiceTransport`. Mientras convivan ambas excepciones, capturar también la del SDK donde el compilador lo exija; `isTransient` y `describe` se adaptan en Task 4.
- [ ] **Step 4:** Run `./mvnw -pl backend test -Dtest='VideoKnowledge*,VideoServiceTransportTest,VideoServiceConnectionTester*'` → PASS. Commit `refactor(media): transporte propio para HEAD de entrega y descarga de artefactos`.

### Task 4: Cliente del SDK y retirada del cliente a mano

**Files:** Modify `videoservice/VideoServiceClients.java` (añadir `forConfig`), `MediaService`, `MediaJobs`, `VideoServiceOriginsSync`, `VideoServiceConnectionTester`, `VideoKnowledgeIngest`, `web/PlatformVideoServiceController`, `FakeVideoServiceTest`, `VideoServiceOriginsSyncTest`, `VideoKnowledgeIngestTest`; Delete `VideoServiceHttpClient`, `VideoServiceHttpClientTest`, `videoservice/VideoServiceException`, `VideoServiceVideoView`, `UploadGrantView`, `AnalysisView`, `CreateUploadRequest`.

**Interfaces:**
- Produces: `VideoServiceClient VideoServiceClients.forConfig(VideoServiceConfig c)` = builder del SDK con `httpClient(shared)`, `apiKey(c.apiKey())`, `baseUrl(c.apiBaseUrl())`, `timeout(props.requestTimeout())`, `maxRetries(0)`, `userAgent("aulasvirtuales-backend")`.
- Tabla de sustitución del brief normativa para cada llamada (createUpload con builder: `externalId`, `collection`, `title`, `metadata(Map.of("tenantId", …, "itemId", …))`, `retainOriginal(true)`, `autoProcess(true)`, `uploadTtlSec(86400)`, `uploadProfile` si no vacío, `durationSec` si >0, `analysis(enabled, language si no vacío)`; mismo cuerpo que hoy, validado por `FakeVideoService`).
- 404: `getVideo` → `Optional.empty()` en `MediaService.refreshVideoService`; `deleteVideo(id,true)` → `false` en `MediaJobs`; `getAnalysis` → vacío si 404 o `409 ANALYSIS_NOT_READY` en `VideoKnowledgeIngest.fetch`.
- `isTransient(e)`: `(status==0 && code ∈ {NETWORK_ERROR,TIMEOUT,INTERRUPTED}) || status>=500 || status==429`.
- `describe(e)`: con status 0, texto fijo por código («Tiempo de espera agotado con el servicio de vídeo» / «Sin conexión con el servicio de vídeo»); sin `getMessage()`.
- `MediaJobs` persiste `status + " " + code`; `PlatformVideoServiceController.syncOrigins` registra `status` y `code`.
- `MediaService`: `result.upload()==null` → `DomainException MEDIA_PROVIDER_ERROR` (como hoy ante respuesta sin URL de subida); `record RemoteView` privado con mapeo de `Video` para `applyServiceView`/`applyServiceRemote`.

- [ ] **Step 1 (tests):** en `VideoKnowledgeIngestTest`, tests de `isTransient` (NETWORK_ERROR, TIMEOUT, INTERRUPTED, 503, 429 sí; `HTTP_400` y `ARTIFACT_TOO_LARGE` no) y de `describe` (no contiene el host de una `IOException`); `FakeVideoServiceTest` recorre el fake con `VideoServiceClient` (create/get/complete/renew/delete/orígenes/perfiles/análisis); test de `createUpload` con `upload()==null`. Run → FAIL.
- [ ] **Step 2:** Implementar `forConfig`; migrar cada llamador según la tabla; adaptar `isTransient`, `describe` y mensajes. Compilar por clase.
- [ ] **Step 3:** Borrar las clases listadas. `grep -rn "VideoServiceHttpClient\|VideoServiceSignatures\|UploadGrantView\|AnalysisView\|VideoServiceVideoView\|videoservice.VideoServiceException\|videoservice.CreateUploadRequest" backend/src` → vacío.
- [ ] **Step 4:** Run `./mvnw -pl backend test` completo → PASS.
- [ ] **Step 5:** Commit `refactor(media): el backend usa el SDK oficial del servicio de vídeo`.

### Task 5: Fake y suites completas

**Files:** Modify `backend/src/test/.../support/FakeVideoService.java` solo si el SDK parsea algo que el fake no devuelve.

- [ ] **Step 1:** Comprobar que el fake devuelve `created`, `statusUrl`, `maxBytes`, `protocol`/`method` en `upload` y `max` en orígenes; añadir lo que falte con su test en `FakeVideoServiceTest`.
- [ ] **Step 2:** Run `./mvnw -pl backend test`; `pnpm test && pnpm typecheck && pnpm lint && pnpm build`; e2e Playwright de vídeo. Todo en verde.
- [ ] **Step 3:** Commit solo si hubo cambios: `test(media): fake del servicio de vídeo alineado con el SDK`.

### Task 6: Memoria

**Files:** `memory/decisions/` (ADR «el cliente del servicio de vídeo es el SDK oficial», decisiones 1–7 y pérdidas aceptadas), `memory/context/estado-actual.md` (`actualizado` + cambios), `memory/00-index.md`, `memory/knowledge/aprendizajes.md`, backlog «publicar el SDK en GitHub Packages (o Maven Central) y quitar `backend/libs-repo`», `docs/deploy.md` §33 si menciona el cliente. Wikilinks y properties (`tipo`, `estado`, `fecha`, `tags`) con la skill obsidian-markdown.

- [ ] **Step 1:** Escribir las notas. **Step 2:** Commit `docs(memory): migración al SDK del servicio de vídeo`.

### Cierre

- [ ] Revisión final de toda la rama (`superpowers:requesting-code-review`) con foco en Review Focus; arreglar hallazgos; presentar el menú de cierre (`superpowers:finishing-a-development-branch`).
