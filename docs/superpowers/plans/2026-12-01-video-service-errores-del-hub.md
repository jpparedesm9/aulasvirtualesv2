# Errores del hub (ComputeHub) en el servicio de vídeo — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que AulasVirtuales dé un error claro (y no un `502 MEDIA_PROVIDER_ERROR` genérico) cuando ComputeHub suspende el proyecto, le apaga el servicio de vídeo o agota su tope, y que la ingesta del conocimiento no gaste su presupuesto de fallos por esas causas.

**Architecture:** un clasificador único `HubBlocks` (paquete `media.internal.videoservice`) reconoce los bloqueos del hub en una `VideoServiceException` del SDK. `MediaService.providerError` lo consulta antes de devolver `MEDIA_PROVIDER_ERROR`; `VideoKnowledgeIngest` trata la suspensión y el apagado como pasajeros; `VideoServiceConnectionTester.describe` les da texto propio. El SDK (`com.kiwikoders.video:video-sdk:0.3.1`) no cambia.

**Tech Stack:** Spring Boot, Java 21, JUnit 5 + AssertJ, `FakeVideoService` (soporte de pruebas), `./mvnw`.

**Spec:** no hay spec propia de AulasVirtuales. Fuentes del comportamiento del gateway una vez enlazado al hub:
- `../VideoProcessor/docs/superpowers/specs/2026-11-25-computehub-video-design.md` §3.b–3.d (líneas 88–107 y 170–186).
- `../ComputeHub/docs/superpowers/specs/2026-11-29-video-service-design.md` §4 y §7.3 (códigos de error documentados al cliente).

## Qué hace el gateway enlazado (hechos, no decisiones)

| Respuesta | Cuándo | Qué rutas |
|---|---|---|
| `402 TENANT_SUSPENDED` | el hub suspendió el proyecto (saldo en cero o a mano) | solo **trabajo nuevo**: `POST /v1/videos` (subida y desde URL), pedir análisis, documentos nuevos… Lecturas, borrados, reproducción y webhook siguen |
| `429 BUDGET_EXCEEDED` | gasto del mes ≥ tope del hub (mismo código que el presupuesto local del gateway) | las mismas rutas de trabajo nuevo |
| `403 SERVICE_DISABLED` | el dueño apagó el servicio `video` en el hub | **toda** la API de vídeo, lecturas incluidas; la entrega sigue |
| `403 KEY_SERVICE_MISMATCH` | clave creada en el hub solo para `documents` | toda la API de vídeo. La clave heredada de AulasVirtuales no tiene alcance y nunca lo da |

Corrección a lo dicho en la conversación del 2026-12-01: las colas de AulasVirtuales **no** reintentan sin fin un `429` ni pierden subidas por un `402`. Subir y pedir análisis son peticiones síncronas del usuario; el sondeo, los borrados y la sincronización de orígenes solo registran el fallo y repiten en la pasada siguiente. Lo que sí falla hoy:
1. Subir un vídeo o renovar la subida con el proyecto suspendido, apagado o sin tope → `502 MEDIA_PROVIDER_ERROR` («falló el proveedor»), que no dice qué hacer.
2. Pedir un análisis con el proyecto suspendido o apagado → lo mismo.
3. Con el servicio apagado, `VideoKnowledgeIngest` recibe `403` (definitivo según `isTransient`) y **cuenta un fallo**: tras 10 pasadas el análisis queda en `ingest_failed` aunque el servicio vuelva.
4. «Probar conexión» dice «rechazó la clave API (HTTP 403)» cuando el servicio está apagado.

## Global Constraints

- Todo comentario de código en **inglés**, formato Natural Docs (`Function:`, `Parameters:`, `Returns:`; sin `@param`): `docs/convencion-comentarios-natural-docs.md`. Si se toca un comentario en español, se traduce.
- Textos de interfaz y mensajes de error en `messages.properties` (español) y `messages_en.properties` (inglés); claves `error.video.*`.
- Nunca registrar ni persistir `getMessage()` de una excepción del SDK: solo `status()` y `code()` (ADR-0091, «Higiene de errores»).
- El SDK, el `pom.xml` y `backend/libs-repo` no cambian.
- Primero la prueba, después el código. Sin `git push` ni despliegue sin aprobación del usuario.

## Review Focus

1. **`429 BUDGET_EXCEEDED` al pedir un análisis** debe seguir dando `VIDEO_ANALYSIS_BUDGET_EXCEEDED` (prueba existente `budgetExceededMapsToItsOwnError`); el clasificador nuevo no puede adelantarse a esa rama. Task 2, paso 1 lo fija.
2. **`429` con otro código** (`RATE_LIMITED`, `UPLOAD_LIMIT_REACHED`) sigue siendo `MEDIA_PROVIDER_ERROR`: solo cuenta el par exacto estado + código. Task 1 y la prueba existente `providerErrorOnCreateLeavesNothingBehind`.
3. **Un `402` o `403` con código ajeno** (`403 ANALYSIS_NOT_ENABLED`, `403 FORBIDDEN`) no se trata como bloqueo del hub: `ANALYSIS_NOT_ENABLED` conserva su camino de «reintentar sin análisis». Task 1.
4. **Subida rechazada por el hub no deja nada:** ni ítem ni bytes de cuota, igual que con `MEDIA_PROVIDER_ERROR`. Task 2.
5. **Servicio apagado y luego encendido:** la ingesta retoma sin `ingest_failed`. Task 3.

---

### Task 1: Clasificador `HubBlocks` y códigos de error

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/videoservice/HubBlocks.java`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java` (junto a `VIDEO_ANALYSIS_BUDGET_EXCEEDED`, línea 54)
- Modify: `backend/src/main/resources/messages.properties`, `backend/src/main/resources/messages_en.properties` (junto a `error.video.analysis-budget`, línea 105)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/HubBlocksTest.java`

**Interfaces:**
- Produces:
  - `ErrorCode.VIDEO_SERVICE_SUSPENDED(HttpStatus.SERVICE_UNAVAILABLE, "error.video.service-suspended")`
  - `ErrorCode.VIDEO_SERVICE_DISABLED(HttpStatus.SERVICE_UNAVAILABLE, "error.video.service-disabled")`
  - `ErrorCode.VIDEO_SERVICE_BUDGET_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "error.video.service-budget")`
  - `public final class HubBlocks` con
    - `public static Optional<ErrorCode> errorFor(VideoServiceException e)`: `402 TENANT_SUSPENDED` → `VIDEO_SERVICE_SUSPENDED`; `403 SERVICE_DISABLED` → `VIDEO_SERVICE_DISABLED`; `429 BUDGET_EXCEEDED` → `VIDEO_SERVICE_BUDGET_EXCEEDED`; cualquier otro → vacío.
    - `public static boolean waitsForTheHub(VideoServiceException e)`: `true` solo para `402 TENANT_SUSPENDED` y `403 SERVICE_DISABLED` (estados que se levantan desde el hub; el `429` ya es pasajero en el SDK).

- [ ] **Step 1: Write the failing test** `HubBlocksTest`

```java
static VideoServiceException sdk(int status, String code) { return new VideoServiceException(status, code, "sdk message"); }

@Test
void mapsTheThreeHubBlocks() {
    assertThat(HubBlocks.errorFor(sdk(402, "TENANT_SUSPENDED"))).contains(ErrorCode.VIDEO_SERVICE_SUSPENDED);
    assertThat(HubBlocks.errorFor(sdk(403, "SERVICE_DISABLED"))).contains(ErrorCode.VIDEO_SERVICE_DISABLED);
    assertThat(HubBlocks.errorFor(sdk(429, "BUDGET_EXCEEDED"))).contains(ErrorCode.VIDEO_SERVICE_BUDGET_EXCEEDED);
}

@Test
void onlyTheExactStatusAndCodePair() {
    for (var t : new Object[][] {{429, "RATE_LIMITED"}, {429, "UPLOAD_LIMIT_REACHED"}, {403, "ANALYSIS_NOT_ENABLED"}, {403, "KEY_SERVICE_MISMATCH"},
            {403, "FORBIDDEN"}, {402, "PAYMENT_REQUIRED"}, {409, "TENANT_SUSPENDED"}, {0, "NETWORK_ERROR"}, {500, "SERVICE_DISABLED"}}) {
        assertThat(HubBlocks.errorFor(sdk((Integer) t[0], (String) t[1]))).as("%s %s", t[0], t[1]).isEmpty();
    }
}

@Test
void waitsForTheHubOnlyWhenSuspendedOrDisabled() {
    assertThat(HubBlocks.waitsForTheHub(sdk(402, "TENANT_SUSPENDED"))).isTrue();
    assertThat(HubBlocks.waitsForTheHub(sdk(403, "SERVICE_DISABLED"))).isTrue();
    assertThat(HubBlocks.waitsForTheHub(sdk(429, "BUDGET_EXCEEDED"))).isFalse();
    assertThat(HubBlocks.waitsForTheHub(sdk(403, "KEY_SERVICE_MISMATCH"))).isFalse();
    assertThat(HubBlocks.waitsForTheHub(sdk(404, "NOT_FOUND"))).isFalse();
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=HubBlocksTest`
Expected: FAIL de compilación (`HubBlocks` y los tres `ErrorCode` no existen).

- [ ] **Step 3: Implement `HubBlocks`, los tres `ErrorCode` y sus mensajes**

Mensajes exactos:

```properties
# messages.properties
error.video.service-suspended=El servicio de vídeo de la plataforma está suspendido. Los vídeos ya subidos se siguen viendo; vuelve a intentarlo más tarde o avisa al administrador de la plataforma.
error.video.service-disabled=El servicio de vídeo está desactivado para esta plataforma. Avisa al administrador de la plataforma.
error.video.service-budget=Se agotó el presupuesto mensual del servicio de vídeo. Vuelve a intentarlo más tarde o avisa al administrador de la plataforma.
# messages_en.properties
error.video.service-suspended=The platform's video service is suspended. Videos already uploaded still play; try again later or contact the platform administrator.
error.video.service-disabled=The video service is turned off for this platform. Contact the platform administrator.
error.video.service-budget=The video service's monthly budget has been used up. Try again later or contact the platform administrator.
```

`HubBlocks` compara `status()` y `code()` con `equals` exactos; constructor privado; comentario de clase Natural Docs que cite este plan.

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest=HubBlocksTest`
Expected: PASS. Si existe una prueba que exige mensaje para cada `ErrorCode`, correrla también (`grep -rln "ErrorCode.values()" src/test`).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/videoservice/HubBlocks.java backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/HubBlocksTest.java
git commit -m "feat(video): classify ComputeHub blocks from the video service"
```

### Task 2: Subir, renovar y pedir análisis devuelven el bloqueo del hub

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaService.java` (`providerError`, línea ~532)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoServiceUploadFlowTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoAnalysisRequestTest.java`

**Interfaces:**
- Consumes: `HubBlocks.errorFor(VideoServiceException)`, los tres `ErrorCode` (Task 1).
- Produces: `providerError(e)` devuelve `new DomainException(code)` si `HubBlocks.errorFor(e)` trae un código; si no, lo de hoy (`MEDIA_PROVIDER_ERROR`). El `log.warn` de estado y código se mantiene en los dos casos.

- [ ] **Step 1: Write the failing tests**

En `VideoServiceUploadFlowTest`, junto a `providerErrorOnCreateLeavesNothingBehind`:

```java
@Test
void hubBlocksOnCreateAreReportedAndLeaveNothingBehind() {
    String s = section("Vídeos");
    for (var t : new Object[][] {{402, "TENANT_SUSPENDED", 503, "VIDEO_SERVICE_SUSPENDED"}, {403, "SERVICE_DISABLED", 503, "VIDEO_SERVICE_DISABLED"},
            {429, "BUDGET_EXCEEDED", 429, "VIDEO_SERVICE_BUDGET_EXCEEDED"}}) {
        service.clearFailures();
        service.failWith("POST", "/v1/videos", (Integer) t[0], (String) t[1]);
        assertThat(requestServiceVideo(teacher, s, "clase.mp4", 10)).as("%s", t[1]).hasStatus((Integer) t[2])
                .bodyJson().extractingPath("$.code").isEqualTo(t[3]);
    }
    assertThat(itemTitles(teacher, s)).isEmpty();
    assertThat(videoBytesUsed()).isZero();
}
```

En `VideoAnalysisRequestTest`, junto a `budgetExceededMapsToItsOwnError`:

```java
@Test
void suspendedOrDisabledServiceIsReportedAsSuch() {
    Seeded s = seed("READY");
    fake.rejectAnalysisRequest(402, "TENANT_SUSPENDED");
    assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_SERVICE_SUSPENDED);
    fake.rejectAnalysisRequest(403, "SERVICE_DISABLED");
    assertThat(errorOf(s.id(), false)).isEqualTo(ErrorCode.VIDEO_SERVICE_DISABLED);
    assertThat(row(s.id())).containsEntry("analysis_status", "none");
}
```

`budgetExceededMapsToItsOwnError` y `everythingElseIsAProviderError` no cambian y deben seguir en verde (Review Focus 1 y 2). `service` es el `FakeVideoService` de la clase base; `clearFailures()` es público (`FakeVideoService.java:271`). `renewUpload` también termina en `providerError` (`MediaService.java:490`), así que queda cubierto sin prueba propia.

- [ ] **Step 2: Run tests to verify they fail**

Run: `cd backend && ./mvnw -q test -Dtest='VideoServiceUploadFlowTest,VideoAnalysisRequestTest'`
Expected: FAIL en las dos pruebas nuevas (`502 MEDIA_PROVIDER_ERROR` en vez del código esperado); las demás en verde.

- [ ] **Step 3: Implement** — en `providerError`, `HubBlocks.errorFor(e).map(code -> new DomainException(code)).orElseGet(() -> new DomainException(ErrorCode.MEDIA_PROVIDER_ERROR, e.status()))`. `requestAnalysis` no cambia: su rama `429 BUDGET_EXCEEDED` va antes de `providerError`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd backend && ./mvnw -q test -Dtest='VideoServiceUploadFlowTest,VideoAnalysisRequestTest,MediaServiceTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaService.java backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoServiceUploadFlowTest.java backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoAnalysisRequestTest.java
git commit -m "feat(video): report ComputeHub suspension, shutdown and budget on upload and analysis"
```

### Task 3: La ingesta del conocimiento espera al hub sin contar fallos

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoKnowledgeIngest.java` (`fetch` línea ~73 y `download` línea ~106)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoKnowledgeIngestTest.java`

**Interfaces:**
- Consumes: `HubBlocks.waitsForTheHub(VideoServiceException)` (Task 1).
- Produces: `IngestException.transientFailure()` es `true` cuando `e.isTransient() || HubBlocks.waitsForTheHub(e)`.

- [ ] **Step 1: Write the failing test**, junto a `transientFailuresNeverCountTowardsIngestFailed` y con su misma forma:

```java
@Test
void hubBlocksNeverCountTowardsIngestFailed() {
    Seeded s = seed(tenant, 1);
    publish(s, 1);
    for (int i = 0; i < 12; i++) {
        fake.clearFailures();
        fake.failWith("GET", analysisPath(s), i % 2 == 0 ? 403 : 402, i % 2 == 0 ? "SERVICE_DISABLED" : "TENANT_SUSPENDED");
        tick(tenant);
    }
    MediaVideo v = row(tenant, s.id());
    assertThat(v.getAnalysisIngestFailures()).isZero();
    assertThat(v.getAnalysisStatus()).isEqualTo("ready");
    assertThat(v.getAnalysisError()).isNull();

    fake.clearFailures();
    tick(tenant);
    assertThat(TenantContext.runAs(tenant, () -> knowledge.hasKnowledge(s.id()))).isTrue();
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=VideoKnowledgeIngestTest#hubBlocksNeverCountTowardsIngestFailed`
Expected: FAIL (`analysisIngestFailures` > 0).

- [ ] **Step 3: Implement** — en los dos `catch (VideoServiceException e)` de `VideoKnowledgeIngest`, pasar `e.isTransient() || HubBlocks.waitsForTheHub(e)` como `transientFailure`. Traducir al inglés los comentarios en español que se toquen.

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest=VideoKnowledgeIngestTest`
Expected: PASS (incluidas `tenFailuresMarkIngestFailedAndRefreshKeepsIt` y `validationFailuresDoCountTowardsIngestFailed`).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoKnowledgeIngest.java backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoKnowledgeIngestTest.java
git commit -m "fix(video): knowledge ingest waits out ComputeHub suspension or shutdown"
```

### Task 4: «Probar conexión» nombra el bloqueo del hub

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoServiceConnectionTester.java` (`describe`, línea ~58)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoServiceConnectionTesterTest.java` (crear; en el mismo paquete, `describe` es de paquete)

**Interfaces:**
- Consumes: nada de tareas anteriores (textos de consola de plataforma, en español como los de hoy; no pasan por i18n).
- Produces: `describe(VideoServiceException)` con estos casos **antes** del `case 401, 403` actual (ese `case` queda para lo demás):

| Estado y código | Texto exacto |
|---|---|
| `402 TENANT_SUSPENDED` | `El proyecto está suspendido en ComputeHub: no acepta vídeos ni análisis nuevos (HTTP 402)` |
| `403 SERVICE_DISABLED` | `El servicio de vídeo está desactivado en ComputeHub para este proyecto (HTTP 403)` |
| `403 KEY_SERVICE_MISMATCH` | `La clave API no tiene permiso para el servicio de vídeo: crea en ComputeHub una clave para «video» (HTTP 403)` |
| `429 BUDGET_EXCEEDED` | `Se alcanzó el tope de gasto del mes del servicio de vídeo (HTTP 429)` |

- [ ] **Step 1: Write the failing test**

```java
@Test
void namesComputeHubBlocks() {
    assertThat(VideoServiceConnectionTester.describe(sdk(402, "TENANT_SUSPENDED"))).contains("suspendido en ComputeHub").contains("HTTP 402");
    assertThat(VideoServiceConnectionTester.describe(sdk(403, "SERVICE_DISABLED"))).contains("desactivado en ComputeHub");
    assertThat(VideoServiceConnectionTester.describe(sdk(403, "KEY_SERVICE_MISMATCH"))).contains("clave para «video»");
    assertThat(VideoServiceConnectionTester.describe(sdk(429, "BUDGET_EXCEEDED"))).contains("tope de gasto");
}

@Test
void otherForbiddenStillBlamesTheKey() {
    assertThat(VideoServiceConnectionTester.describe(sdk(403, "FORBIDDEN"))).isEqualTo("El servicio de vídeo rechazó la clave API (HTTP 403)");
    assertThat(VideoServiceConnectionTester.describe(sdk(401, "UNAUTHORIZED"))).isEqualTo("El servicio de vídeo rechazó la clave API (HTTP 401)");
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd backend && ./mvnw -q test -Dtest=VideoServiceConnectionTesterTest`
Expected: FAIL en `namesComputeHubBlocks`.

- [ ] **Step 3: Implement** — antes del `switch (e.status())`, un `switch` sobre `e.status() + " " + e.code()` con los cuatro textos de la tabla; si no coincide, el `switch` de hoy.

- [ ] **Step 4: Run test to verify it passes**

Run: `cd backend && ./mvnw -q test -Dtest='VideoServiceConnectionTesterTest,PlatformVideoServiceControllerTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoServiceConnectionTester.java backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/videoservice/VideoServiceConnectionTesterTest.java
git commit -m "feat(video): connection test names ComputeHub blocks"
```

### Task 5: Verificación completa y memoria

**Files:**
- Create: `memory/decisions/<siguiente número>-video-service-errores-de-computehub.md` (ADR: los tres bloqueos, `503` para suspendido o apagado, `429` para el tope, la ingesta espera, «Probar conexión»; enlaza [[0091-video-service-cliente-es-el-sdk-oficial]] y [[0084-proveedor-de-video-propio-video-service]]; «Se mantiene el SDK; no se pasa a REST»).
- Modify: `memory/context/estado-actual.md` (campo `actualizado` y una sección corta), `memory/knowledge/aprendizajes.md` (el `403 SERVICE_DISABLED` cierra también las lecturas), `CHANGELOG.md` (sección sin publicar).

- [ ] **Step 1: Run the whole backend suite**

Run: `make test BACKEND_ARGS=` (o `cd backend && ./mvnw verify`)
Expected: BUILD SUCCESS, sin pruebas omitidas nuevas.

- [ ] **Step 2: Write ADR, estado actual, aprendizajes y CHANGELOG** con la skill obsidian-markdown (properties `tipo`, `estado`, `fecha`, `tags`).

- [ ] **Step 3: Commit**

```bash
git add memory CHANGELOG.md
git commit -m "docs(video): ComputeHub blocks in the video service"
```

## Fuera de este plan

- «Probar conexión» no detecta un proyecto **suspendido**: su paso `auth` es una lectura (`GET /v1/allowed-origins`) y las lecturas no se cortan. Detectarlo exigiría una llamada de trabajo nuevo; no se hace.
- Avisar por correo al administrador de la plataforma cuando el hub bloquea: no se pide; el log `warn` de `providerError` ya lo registra.
- Enlazar el proyecto de AulasVirtuales en el hub (`:link`, tope fijado antes): es operación de ComputeHub y espera a que el hub tenga producción.
- Publicar el SDK en GitHub Packages y quitar `backend/libs-repo`: ya está en [[backlog]].
