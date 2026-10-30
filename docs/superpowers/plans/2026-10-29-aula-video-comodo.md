# Aula cómoda para ver vídeo — Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans. Steps use checkbox syntax.

**Goal:** Mini reproductor flotante al bajar a leer, y miniaturas reales con avance en el índice del aula.

**Architecture:** El backend firma localmente la URL del `poster.jpg` de cada vídeo del servicio y la sirve en un endpoint de material aparte (no en el payload del curso); el frontend la lee con un hook y la pasa a `ItemThumb`. El mini reproductor es un contenedor que cambia a `position: fixed` sin mover el iframe.

**Tech Stack:** Java 21 / Spring Boot 4 (`media`, `material`), Next 16 / React 19, vitest, react-query.

**Spec:** `docs/superpowers/specs/2026-10-29-aula-video-comodo-diseno.md`

## Global Constraints

- El token firmado vale para todos los recursos del vídeo: la URL del póster **nunca** va en el payload del material, ni en logs, ni en auditoría; solo en `GET …/material/video-posters` con `Cache-Control: no-store`.
- No tocar `PlaybackSigner` (solo se llama) ni el controlador de webhooks.
- El iframe del reproductor no se desmonta ni se mueve en el DOM al acoplarse.
- Presupuesto de bundle: `/tenant/courses/[id]` en 318/318 KB; el código nuevo es mínimo y cualquier subida de límite se registra con `Ruling:`.
- TDD; un commit por tarea; mensajes en español `feat(media): …`; sin push ni despliegue sin pedirlo. Atribución: línea `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Backend: `cd backend && ./mvnw test` (dos pruebas con temporización inestable conocidas: `BillingReconcilerTest`, `MailDispatcherTest`). Frontend: Node 24 (`nvm use 24`), `pnpm test && pnpm typecheck && pnpm lint && pnpm build` (Next 16.4.0 puede abortar la primera compilación: repetir una vez).
- Estilo del código contiguo: comentarios en español, misma densidad.

## Review Focus

- Tarea 1: un alumno no recibe URL de ítems que no puede ver (curso oculto → 404, sección no publicada/programada → ausente); sin servicio configurado la respuesta es `{}`, no error.
- Tarea 1: la URL es idéntica dos veces dentro de la misma hora y distinta en la hora siguiente; `exp` nunca supera `PT24H`.
- Tarea 3: si la imagen devuelve 403 (URL caducada con la pestaña abierta) la fila vuelve al icono y se pide una URL nueva una sola vez.
- Tarea 4: pausar con «Cerrar» no deja el vídeo acoplado ni oculto para siempre; un vídeo sin empezar nunca se acopla; con `prefers-reduced-motion` no hay transición.
- Tarea 4: en móvil el mini reproductor no tapa el botón «Índice» de la barra inferior.

---

### Task 1: Endpoint de pósters (backend)

**Files:** `media/Videos.java`, `media/internal/MediaService.java`, `media/internal/videoservice/VideoServiceProperties.java`, `material/internal/MaterialService.java`, `material/internal/web/MaterialController.java`, `material/internal/web/MaterialRequests.java` o DTO nuevo, tests en `material/internal/` y `media/internal/`.

**Interfaces:**
- Produces: `Videos.posterUrls(Collection<UUID> videoIds): Map<UUID, String>` (solo `VIDEO_SERVICE` en `READY`; servicio sin configurar → mapa vacío; sin llamada de red).
- Produces: `MaterialService.videoPosters(UUID courseId): Map<UUID, String>` por `itemId`, con la autorización del material (mismo gate de vista que `knowledgeMarkdown`: curso oculto → 404; solo ítems visibles para el llamador).
- Produces: `GET /courses/{courseId}/material/video-posters` → `200 {"posters": {"<itemId>": "<url https>"}}`, `Cache-Control: no-store`.
- Produces: propiedad `app.media.videoservice.poster-validity` (`Duration`, defecto `PT3H`, máximo `PT24H`: valor mayor falla el arranque, igual que `playbackTtl`).

- [ ] Escribir primero los tests: forma de la URL `<delivery>/p/<projectId>/<exp>/<sig>/<vid>/poster.jpg`; misma URL dos veces en la misma hora y distinta en la hora siguiente (reloj inyectable o `Clock` de pruebas); `exp` = inicio de la próxima hora + `poster-validity`; solo `VIDEO_SERVICE` + `READY`; servicio sin configurar → `{}`.
- [ ] Tests del endpoint: editor y alumno reciben solo los ítems que pueden ver; curso oculto → 404; respuesta `no-store`; la URL no aparece en logs capturados.
- [ ] Implementar `posterUrls` en `MediaService` con `PlaybackSigner.sign` (una lectura de configuración por llamada, no por vídeo) y `videoPosters` en `MaterialService` + endpoint.
- [ ] Verificar: suite backend completa en verde.
- [ ] Commit `feat(media): endpoint de pósters de los vídeos del servicio`.

### Task 2: CSP para el póster (frontend)

**Files:** `frontend/src/proxy.ts` (+ su test de CSP, `lib/security/*` donde viva `buildCsp`).

- [ ] Test primero: con `VIDEO_SERVICE_ORIGINS` definido, `img-src` incluye el origen de entrega; sin la variable no cambia nada; el origen sigue sin entrar en `media-src` ni `script-src`.
- [ ] En `proxy.ts` añadir `videoService` a `mediaImgOrigins` (ya filtrado a https con la expresión de `mediaCdn`); no crear variable nueva.
- [ ] Verificar: test de CSP, `typecheck` y `lint`.
- [ ] Commit `feat(frontend): la CSP admite imágenes del origen de entrega del servicio de vídeo`.

### Task 3: Miniaturas con avance en el índice (frontend)

**Files:** `lib/material/posters.ts` (+ test), `item-thumb.tsx`, `outline-panel.tsx`, `item-row.tsx`, `classroom-view.tsx`, `course-home.tsx`, `content-tab.tsx`, mensajes `es.json`/`en.json`.

**Interfaces:**
- Consumes: `GET tenant/courses/{id}/material/video-posters` de la Tarea 1.
- Produces: `useVideoPosters(courseId, enabled): Record<string, string>` (react-query, `staleTime` 30 min, sin reintentos agresivos) y `VideoPostersProvider` / contexto leído por `ItemThumb`.

- [ ] Tests primero: `ItemThumb` usa `thumbnailUrl` si existe, si no el póster del contexto para `VIDEO_SERVICE`, si no el icono; un `onError` invalida la consulta de pósters **una sola vez** y deja el icono mientras tanto; `OutlinePanel` pinta la barra de avance (posición/duración de `progress.items`, nada si no hay seguimiento) y marca «viendo» en la fila actual con texto para lector de pantalla.
- [ ] Hook, proveedor y su colocación en `classroom-view`, `course-home` y la vista del editor (solo con vídeos del servicio presentes, para no pedir en vano).
- [ ] i18n es/en de «viendo» y de la barra de avance.
- [ ] Verificar: `pnpm test && pnpm typecheck && pnpm lint && pnpm build` y revisar la línea de presupuesto de `/tenant/courses/[id]`.
- [ ] Commit `feat(frontend): miniaturas con avance en el índice del aula`.

### Task 4: Mini reproductor flotante (frontend)

**Files:** `content/docked-player.tsx` (+ test), `content/video-player.tsx` (+ test), mensajes `es.json`/`en.json`, `scripts/check-bundle.mjs` solo si es inevitable.

**Interfaces:**
- Produces: `DockedPlayer({ started, onClose, children })` con un marcador `aspect-video` que conserva el hueco y un contenedor que pasa a `fixed` (esquina inferior derecha, ancho ~18 rem, por encima de la barra inferior en móvil) cuando `started` y el marcador está fuera de pantalla por arriba (`IntersectionObserver`); botones «Volver al vídeo» (desplaza al marcador) y «Cerrar» (pausa con el `control` y oculta hasta que el marcador reaparezca).
- Consumes: `control` y los ticks de `VideoPlayer` (`vsBeacon.onTick` y `beacon.onTick`) para `started`.

- [ ] Tests primero con `IntersectionObserver` simulado: sin `started` nunca se acopla; fuera de pantalla por arriba con `started` se acopla; fuera por abajo no; «Volver» desplaza; «Cerrar» llama a `pause` y se oculta, y reaparece al volver el marcador a pantalla; con `prefers-reduced-motion` no hay clase de transición; los hijos (iframe) no se remontan (misma referencia de elemento entre estados).
- [ ] Envolver los marcos del servicio de vídeo y del `<video>` nativo en `VideoPlayer`; Bunny y YouTube sin cambios.
- [ ] i18n es/en de «Volver al vídeo» y «Cerrar vídeo flotante».
- [ ] Verificar: suite del frontend completa y `pnpm build` con la línea de presupuesto; si `/tenant/courses/[id]` desborda 318 KB, mover a carga diferida lo que se pueda antes de tocar el límite y anotar `Ruling:`.
- [ ] Comprobación manual con el navegador integrado (`preview_start`) contra el entorno local: reproducir, bajar, ver el acople sin corte, volver y cerrar; en ancho móvil comprobar que no tapa «Índice». Anotar lo que no se pudo probar.
- [ ] Commit `feat(frontend): mini reproductor flotante al leer bajo el vídeo`.

### Task 5: Memoria y docs

- [ ] ADR `0093` (póster en endpoint aparte y por qué —el token vale para todos los recursos—, URL estable por hora, mini reproductor sin remontar); `memory/context/estado-actual.md` (campo `actualizado` y sección), `memory/00-index.md`, `memory/knowledge/aprendizajes.md` (incluida la restricción de no mover el iframe), `memory/tasks/backlog.md` (lectura lateral B; tokens de alcance solo-póster pedidos al servicio de vídeo; resaltar capítulo activo).
- [ ] `docs/deploy.md` §33.2: reconstruir backend y redesplegar los dos Workers; `VIDEO_SERVICE_ORIGINS` ya vale, sin variable nueva; comprobar tras desplegar que `poster.jpg` responde 200 para un vídeo viejo y uno nuevo.
- [ ] Commit `docs(memory): aula cómoda con mini reproductor y miniaturas`.
