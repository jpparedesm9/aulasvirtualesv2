# Video SDK 0.2.0, transcripción bajo demanda y subtítulos visibles — Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development. Steps use checkbox syntax.

**Goal:** Subir el SDK de vídeo a 0.2.0, dejar que un editor pida/repita la transcripción, y mostrar qué subtítulos tiene cada vídeo.

**Architecture:** Spring Boot 4 backend (módulos `media`, `material`), Flyway, frontend Next/React con vitest. El SDK se consume desde `backend/libs-repo`. Cambios de C y B siguen los patrones existentes de `MediaService`, `MediaVideo`, `MaterialService`.

**Tech Stack:** Java 21, Spring Boot 4.1, JUnit/FakeVideoService, Flyway, Next 16, vitest, Playwright.

**Spec:** `docs/superpowers/specs/2026-10-28-video-subtitulos-sdk-0.2.0-diseno.md`. Contratos detallados de C en
`/Users/juanpabloparedesmunoz/Documents/LocalDevelopment/VideoProcessor/docs/integration/briefs/2026-10-27-aulasvirtuales-transcripcion-bajo-demanda.md`
(secciones Backend, Frontend, Decisiones, Plan sugerido tareas 1–4) y de A/B en el brief 2026-10-28 del mismo directorio.

## Global Constraints

- No publicar el SDK en ningún registro; se consume solo desde `backend/libs-repo`.
- No registrar ni persistir URL presignadas, `analysisId`, claves, secretos ni mensajes de `VideoServiceException`.
- No tocar `PlaybackSigner`, el controlador de webhooks ni montar `<track>`.
- TDD; un commit por tarea; mensajes en español estilo `feat(media): …`; sin push.
- Suites completas en verde por tarea que toque su capa: `./mvnw -pl backend test`; frontend `pnpm test && pnpm typecheck && pnpm lint`.
- Código nuevo sigue el estilo del contiguo (comentarios en español, densidad similar).

## Review Focus

- Tarea 3: `requestAnalysis` con vídeo no `READY`/otro proveedor no llama al servicio (VIDEO_NOT_READY).
- Tarea 3: `ANALYSIS_NOT_ENABLED` no cambia la BD; mismo `arev` en `queued` no modifica la fila.
- Tarea 4: estudiante 403, curso oculto 404, respuesta `no-store`.
- Tarea 6: `Video.subtitles()` `null` o vacío → `''`; `storyboard()` `null` → `false`.
- Tarea 7: código de idioma inválido no rompe el render.

---

### Task 1: SDK 0.2.0 (A)

**Files:** `backend/libs-repo/com/kiwikoders/video/video-sdk/` (añadir 0.2.0, borrar 0.1.1), `backend/pom.xml`,
tests `MediaServiceRemoteViewTest`, `support/FakeVideoService` si procede.

- [ ] Copiar jar y pom de `~/.m2/repository/com/kiwikoders/video/video-sdk/0.2.0/`; borrar `0.1.1`; pom `<version>0.2.0</version>` y comentario «etiqueta sdk-java-0.2.0, commit 1b33439».
- [ ] Compilar tests; añadir al final `null, List.of()` (`Video`) y `null` (`AnalysisSummary`) donde se construyan a mano. `src/main` no cambia.
- [ ] `./mvnw -pl backend -q dependency:go-offline` y `./mvnw -pl backend test` verdes; `docker build` del backend (contexto `backend/`) sin credenciales.
- [ ] Commit `chore(media): SDK del servicio de vídeo 0.2.0 (miniaturas y subtítulos)`.

### Task 2: Dominio y puerto de transcripción (C1)

Según «Plan sugerido» 1 del brief de transcripción: `MediaVideo.analysisRequested(int arev, String status)`,
`VideoView.analysisStatus`, `AnalysisRequested(int arev, String status)`, `Videos.requestAnalysis(UUID, boolean)`,
`ErrorCode` `VIDEO_ANALYSIS_NOT_ENABLED`/`VIDEO_ANALYSIS_EXISTS` (CONFLICT) y `VIDEO_ANALYSIS_BUDGET_EXCEEDED` (429)
con mensajes es/en. Tests de `MediaVideo` primero. Commit `feat(media): dominio y puerto para pedir el análisis`.

### Task 3: `MediaService.requestAnalysis` (C2)

Implementación y mapeo de errores del brief; ampliar `FakeVideoService` con `rejectAnalysisRequest(int, String)` y
`409 ANALYSIS_EXISTS` automático. Tests: 202 nuevo, 202 repetido, reanalyze, cada error, PROCESSING, otro proveedor,
no configurado. Auditorías `videoservice.analysis.requested` y `.unavailable` (limitador horario existente).
Commit `feat(media): pedir el análisis de un vídeo ya subido`.

### Task 4: Material: servicio, endpoint, DTO (C3)

`MaterialService.requestVideoTranscription`, `POST /items/{itemId}/knowledge/request` con `RequestKnowledge`,
`VideoInfo.analysisStatus`, test de controlador y flow test del brief. Commit `feat(material): endpoint para pedir la transcripción`.

### Task 5: Frontend de transcripción (C4)

Tipos, `requestVideoTranscription`, `useRequestVideoTranscription`, sondeo, `TranscribeButton` en `item-meta.tsx`,
usos en `item-row.tsx` y `video-player.tsx`, i18n es/en, tests vitest y e2e `material-video-service.spec.ts`.
`pnpm test && pnpm typecheck && pnpm lint && pnpm build`. Commit `feat(frontend): botón Transcribir para editores`.

### Task 6: Subtítulos y storyboard en el backend (B)

Migración `V38__video_subtitles.sql` (aditiva, columnas del spec), `MediaVideo` campos y relleno en
`applyServiceRemote`, `RemoteView` con `subtitleLanguages`/`storyboard` (`Video.subtitles()` null→`[]`, `storyboard()!=null`),
`VideoView` y `VideoInfo` los exponen. Tests: `MediaServiceRemoteViewTest` y persistencia. Commit `feat(media): expone idiomas de subtítulos y storyboard`.

### Task 7: Subtítulos en el detalle del contenido (B)

Tipos del frontend, línea «Subtítulos: Español, English» (solo editores, `Intl.DisplayNames`, código inválido → mayúsculas),
i18n, test vitest. Todo el frontend en verde incl. `pnpm build`. Commit `feat(frontend): muestra los idiomas de subtítulos del vídeo`.

### Task 8: Memoria y docs

ADR `0092` («SDK 0.2.0; miniaturas y subtítulos los sirve el iframe; transcripción bajo demanda») y, si procede, otro corto para
la persistencia de V38; `memory/context/estado-actual.md`, `memory/00-index.md`, `memory/knowledge/aprendizajes.md`,
`memory/tasks/backlog.md`; `docs/deploy.md` §33 según el brief de transcripción. Commit `docs(memory): SDK 0.2.0, subtítulos y transcripción bajo demanda`.
