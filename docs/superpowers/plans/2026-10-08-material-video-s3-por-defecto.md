# Vídeo en S3 por defecto y Bunny Stream con permiso — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Que todo vídeo que suba un docente vaya por defecto directo del navegador a S3/R2 (URL prefirmada) y se reproduzca con un `<video>` nativo, y que Bunny Stream se use solo en las instituciones donde el superadministrador lo active, con una sola cuota de vídeo.

**Architecture:** V13 añade el proveedor `S3` a `media_video` (con `asset_id` hacia un asset de propósito nuevo `COURSE_VIDEO`) y el interruptor `tenant_quota.bunny_enabled`. El módulo `material` decide el destino (BUNNY solo con permiso **y** Bunny configurado) en el mismo `POST …/video-uploads`, que devuelve una unión discriminada por `provider`; para S3 crea asset `PENDING` + vídeo `CREATED` + ítem en borrador con la cuota reservada, y un endpoint nuevo `…/video-upload/complete` comprueba el objeto real (`HEAD`) y lo deja `READY` al instante. `playback` devuelve `type: "iframe" | "file"` (S3: GET prefirmado de 1 h, `inline`). El frontend reutiliza la tarea de subida (`upload-task.ts`) con un camino S3 (`putWithProgress`), un componente `NativeVideo` con renovación de URL y una tarjeta nueva en la ficha de la institución del portal.

**Tech Stack:** Spring Boot 4 + Spring Modulith 2.1 + JPA/Hibernate (RLS por tenant) + Flyway + Jackson 3 (`tools.jackson`) + Testcontainers Postgres 17 (sin MinIO: `InMemoryObjectStorage`; Bunny simulado con `support/FakeBunny`); Next.js 16 + React 19 + next-intl + TanStack Query 5 + Tailwind v4 + Vitest/axe + Playwright.

**Spec:** `docs/superpowers/specs/2026-10-08-video-s3-por-defecto-diseno.md` · ADR `memory/decisions/0028-video-s3-por-defecto-bunny-con-permiso.md` (ya escrito; enmienda ADR-0025 y ADR-0027) · Base: `main` en `2c401a6` (fase 2 de Bunny fusionada y desplegada; última migración aplicada en producción: **V12**) · Plan anterior (contexto, no se re-ejecuta): `docs/superpowers/plans/2026-10-07-material-fase-2-bunny.md`.

---

## Protocolo de ejecución para el agente

Este plan es **autocontenido**: no existe para ti ningún otro libro de decisiones (la carpeta `.superpowers/` no está en git). Todo lo aprendido en los planes anteriores que te afecta está copiado aquí.

**Orden.** Ejecuta las tareas **en orden numérico** (1 → 16). Cada tarea depende de las anteriores (tipos, métodos y claves que produce el bloque «Interfaces»). No empieces la siguiente hasta que la actual esté verde y commiteada.

**Rama.** Crea una rama desde `main`: `git checkout -b feature/video-s3-por-defecto`. Nunca commitees en `main`. **No hagas push** salvo que el usuario lo pida.

**Una tarea = un commit** convencional en español (`feat(backend):`, `feat(frontend):`, `test:`, `docs:`, `fix(...)`), con esta línea final exacta (y **ninguna** otra línea `Co-Authored-By` de otro modelo):

```
Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
```

Usa `git commit -F -` con un heredoc para que el salto de línea antes del trailer sea real. Si una tarea necesita un arreglo tras la revisión, el arreglo es otro commit (`fix(...)`) de la misma tarea.

**TDD estricto.** En cada tarea: escribe la prueba → **ejecútala y mírala fallar por el motivo esperado** (copia la salida relevante a tu informe) → implementa lo mínimo → mírala pasar → ejecuta la suite del lado que tocaste → commit. Una prueba que nunca viste fallar no cuenta.

**Revisión por tarea.** Al terminar cada tarea (antes de empezar la siguiente) revisa tu propio diff (`git show --stat HEAD` y `git show HEAD`) contra los pasos y las «Global Constraints»; si usas el flujo de subagentes, despacha un revisor por tarea con el texto de la tarea, el diff y estas reglas. Hallazgos «Importantes» se arreglan antes de seguir.

### Reglas aprendidas (obligatorias)

- **R-A — Nunca reescribas un fichero existente entero.** Cuando una tarea muestre código de un fichero que **ya existe**, aplica solo el cambio descrito sobre el código real (`Edit` incremental), conservando todo lo demás: arreglos de los planes 1 y 2 que el plan no menciona (cada tarea nombra los más delicados en «Conserva»). Si un ancla no aparece tal cual, busca su equivalente real y no dupliques métodos. Si una prueba existente contradice el plan, manda el código real: ajusta la prueba solo si el cambio de comportamiento es el pedido, y justifícalo en el commit.
- **R-B — Orden de bloqueos.** Siempre primero el curso (`MaterialService#lockCourse`, o sus envoltorios `lockedEditableSection` / `lockedEditableItem`, que bloquean **antes** de cargar la entidad) y después la institución (`QuotaService#lockInstitution`); nunca al revés. En lotes (limpieza), bloquea todos los cursos afectados, ordenados, **antes** de cargar sus ítems, y después las filas (`FOR UPDATE`).
- **R-C — Avisos post-commit.** No hay tabla `event_publication` de Spring Modulith: un `@TransactionalEventListener` haría fallar el commit. Lo que deba ocurrir tras el commit usa `TransactionSynchronizationManager.registerSynchronization(... afterCommit ...)` (patrón de `MaterialService#onVideoStatusChanged` y `AssetService#afterCommit`).
- **R-D — Llamadas de red fuera de transacción.** `HEAD` a S3 (`Assets#complete`) y cualquier llamada a Bunny van sin transacción abierta (métodos `@Transactional(propagation = NOT_SUPPORTED)` + `TransactionTemplate` corto después).
- **R-E — Tailwind 4:** `scale-*` emite la propiedad CSS `scale` (no `transform`); si animas escala, transiciona `scale`. Nada de hex ni `px` en `className`/`style`; solo tokens v2 y componentes de `src/components/ui/`.
- **R-F — Secretos.** Jamás claves reales (Bunny, R2, `SETTINGS_MASTER_KEY`) en el repositorio, en pruebas, en logs, en el plan ni en el chat. Las pruebas usan `FakeBunny`/`BunnyTestSettings` (backend) y `e2e/support/fake-bunny-api.ts` (E2E) con claves falsas; **nunca** la biblioteca real.
- **R-G — Respuestas con URLs firmadas** (`video-uploads`, `renew`, `complete` no lleva firma pero tampoco se cachea por ser mutación, `playback`): `Cache-Control: no-store`; en el cliente `gcTime: 0` para la reproducción (ya lo hace `usePlayback`).
- **R-H — Aislamiento de pruebas.** Cada prueba crea su institución (`TestFixtures.provision`); no dependas de tablas globales sin limpiarlas (`media_remote_deletion` es global). Pruebas con `@Import(MaterialFlowSupport.MemoryStorage.class)` comparten contexto.
- **R-I — Contrato de módulos.** `media` nunca depende de `material` (ni de `storage`); `material` orquesta `media` y `storage`. `ModularityTest` debe seguir verde. Nada de `package-info.java` nuevo.

### Cómo verificar

- **Backend** (Docker en marcha para Testcontainers): `cd backend && ./mvnw -q verify` (suite completa). Prueba enfocada: `cd backend && ./mvnw -q -Dtest=NombreTest test` (varias: `-Dtest='ATest,BTest'`). Expected al final de cada tarea de backend: `BUILD SUCCESS`, 0 fallos.
- **Frontend** (Node 24 obligatorio):
  ```bash
  export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH
  cd frontend && pnpm lint && pnpm typecheck && pnpm test && pnpm build
  ```
  Prueba enfocada: `pnpm vitest run ruta/al/test`. `pnpm build` termina con `✔ Presupuesto OK`: **300 KB gzip por ruta** (inicial + chunks diferidos). Hoy `/tenant/courses/[id]` ronda 272 KB: mide tras las tareas 10–12.
- **E2E aislado** (Task 14 y verificación final). No toques puertos ni contenedores ajenos; usa un proyecto de compose propio y puertos libres:
  ```bash
  # 1) Postgres + MinIO aislados (override con puertos libres, p. ej. 55432 y 59000/59001)
  cat > /tmp/avs3.override.yml <<'EOF'
  services:
    postgres:
      ports: !override ["55432:5432"]
    minio:
      ports: !override ["59000:9000", "59001:9001"]
  EOF
  docker compose -p avs3 -f infra/docker-compose.dev.yml -f /tmp/avs3.override.yml up -d
  # 2) Backend dev en :8082 con Bunny simulado, sin oEmbed y una clave maestra EFÍMERA
  (cd backend && PORT=8082 DB_URL=jdbc:postgresql://localhost:55432/aulas \
     APP_STORAGE_ENDPOINT=http://localhost:59000 APP_STORAGE_PUBLIC_BASE_URL=http://localhost:59000/aulas \
     MEDIA_YOUTUBE_OEMBED_ENABLED=false MEDIA_BUNNY_API_BASE_URL=http://127.0.0.1:18090 \
     SETTINGS_MASTER_KEY=$(openssl rand -base64 32) \
     PLATFORM_ADMIN_EMAIL=root@aulasvirtuales.cloud PLATFORM_ADMIN_PASSWORD='RootPassw0rd!' \
     ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=dev) &
  # 3) Frontend dev apuntando a ese backend (calienta /, /login y un tenant antes de lanzar Playwright)
  (cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && API_BASE_URL=http://localhost:8082 STORAGE_ORIGINS=http://localhost:59000 pnpm dev) &
  # 4) Playwright
  cd frontend && E2E_API_BASE_URL=http://localhost:8082 E2E_STORAGE_ORIGINS=http://localhost:59000 \
    E2E_PLATFORM_EMAIL=root@aulasvirtuales.cloud E2E_PLATFORM_PASSWORD='RootPassw0rd!' pnpm e2e
  # 5) Al terminar: parar next dev y el backend, y `docker compose -p avs3 -f infra/docker-compose.dev.yml down -v`
  ```
  Si los puertos 3000, 8082, 18090, 55432 o 59000 están ocupados, elige otros libres y ajusta todas las variables. Más detalle en `frontend/README.md` §E2E (dev server frío: Turbopack recompila en la primera visita y puede recargar durante axe; caliéntalo antes).

### Final

La **Task 16** es la verificación final con revisión de rama completa. **NO despliegues a producción**: el despliegue lo decide y lo hace el usuario siguiendo `docs/deploy.md` §10 (que escribe la Task 15). Tampoco apliques V13 a ninguna base que no sea de pruebas.

---

## Global Constraints

- Paquete raíz `cloud.aulasvirtuales.lms`. Cambios de vídeo en `media` (API pública `media/*.java`, resto en `media/internal`), orquestación en `material`, objetos en `storage`. `media` no depende de `material` ni de `storage`.
- Migración nueva **`V13__video_s3.sql`** (V12 es la última aplicada en producción; Flyway sin `out-of-order`). Sin `GRANT` (default privileges de init). No se toca ninguna migración existente (cambiar un comentario altera su checksum).
- Proveedores: `MediaProvider { BUNNY, YOUTUBE, S3 }`. Propósitos: `AssetPurpose { BRANDING, COURSE_MATERIAL, COURSE_VIDEO }`.
- Tipos del camino S3: exactamente `video/mp4` y `video/webm` (comparación en minúsculas, sin parámetros). Otro tipo → `422 VIDEO_FORMAT_UNSUPPORTED` (código nuevo, mensaje `error.media.video-format` con el tipo como `{0}`).
- Tope técnico por vídeo S3 = tope por PUT del material: `app.storage.material.max-upload-bytes` (`S3_MATERIAL_MAX_UPLOAD_BYTES`, por defecto `1073741824`).
- Valores de fábrica: `QuotaService.BUILTIN_VIDEO_BYTES_LIMIT = 21_474_836_480L` (20 GiB) y `BUILTIN_MAX_VIDEO_BYTES = 1_073_741_824L` (1 GiB). Archivos sin cambios (5 GiB / 200 MiB).
- Uso de vídeo = Σ `READY` (`coalesce(nullif(size_bytes,0), declared_size_bytes, 0)`) de BUNNY y S3 + Σ BUNNY `CREATED|UPLOADING|PROCESSING` declarado + Σ S3 `CREATED` creados en las últimas **24 h** declarado. `FAILED` no cuenta.
- `QuotaView` gana `videoProvider` (`MediaProvider`, último componente). `maxVideoBytes` efectivo = `min(configurado, tope técnico)` si el destino es S3; el configurado si es BUNNY. `VideoLimits#maxVideoBytes` (corte anti-coste de Bunny) sigue sin acotar.
- Destino: `BUNNY` ⇔ `tenant_quota.bunny_enabled = true` **y** `Videos#bunnyConfigured()`; si no, `S3`. Lo decide el backend en cada petición.
- Ticket S3: `{provider:"S3", itemId, assetId, uploadUrl, headers, expiresAt}`; Bunny: `{provider:"BUNNY", itemId, videoId, libraryId, endpoint, signature, expire, collectionId}` (los demás campos nulos). PUT prefirmado de 10 min (el de `AssetService`).
- Completar: `POST /api/tenant/items/{itemId}/video-upload/complete` → `ItemView`. `HEAD` fuera de transacción; tamaño real = declarado, `Content-Type` real = declarado (ausente también se rechaza para `COURSE_VIDEO`); idempotente si ya está `READY`.
- Reproducción: `{type:"iframe"|"file", embedUrl, url, expiresAt}`; S3 = GET prefirmado de **1 h** (`Duration.ofHours(1)`), `inline`; `video/mp4` y `video/webm` entran en `AssetTypePolicy.INLINE_SAFE`.
- Abandonados S3: vídeo `CREATED` con `created_at` de más de `app.material.orphan-asset-age` (PT24H) → se borran ítem, vídeo, asset y objeto. El barrido de assets `PENDING` excluye `COURSE_VIDEO`; el de huérfanos `READY` solo mira `COURSE_MATERIAL` (sin cambios).
- Portal: `GET|PUT /api/platform/tenants/{tenantId}/video-provider`; cuerpo PUT `{bunnyEnabled}` (obligatorio); respuesta `{tenantId, bunnyEnabled, bunnyConfigured, videoProvider}`; auditoría `material.video_provider.update` con detalle `tenant=<id> bunnyEnabled=<bool>`; clave i18n `platformAudit.actions.materialVideoProviderUpdate`.
- Frontend: solo componentes de `src/components/ui/` y tokens v2; nada de hex ni `px` en `className`/`style`; componente nuevo de `ui/` (`NativeVideo`) exportado en `ui/index.ts`, con entrada en `src/design/registry.tsx` y prueba con axe; textos en `messages/es.json` y `messages/en.json` con las **mismas claves** (lo comprueba `src/lib/i18n/messages.test.ts`); sentence case; `motion-reduce:` en lo animado; usable a 375 px.
- Presupuesto: 300 KB gzip por ruta (`pnpm build`). Sin dependencias nuevas.
- Commits en español con prefijo y la línea final `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Review Focus

Las cinco entradas o fallos que el spec implica y que más probablemente muerdan a un usuario real (cada una tiene su prueba en la tarea dueña):

1. **MP4 con un códec que el navegador no reproduce** (HEVC/ProRes/AV1 en un `.mp4`). El servidor no puede verlo: lo acepta y queda `READY`. Lo esperable: el visor no se queda en negro ni pide URLs en bucle; tras un único reintento muestra «Tu navegador no puede reproducir este vídeo… conviértelo a MP4 (H.264 y AAC)», y el diálogo de subida ya lo advertía. Prueba: `media-ui.test.tsx › NativeVideo › shows the convert-to-MP4 message when it fails again right after a fresh URL` (Task 12).
2. **La URL de 1 h caduca a mitad de una clase** (el alumno pausa, vuelve tras la comida y pulsa play). Lo esperable: se pide otra URL y la reproducción sigue en el mismo segundo, sin recargar la página; una segunda caída inmediata no provoca un bucle. Pruebas: `media-ui.test.tsx › NativeVideo › asks for a new URL once and resumes at the same second` (Task 12) y `material-viewer.test.tsx › MaterialViewer — S3 › asks for a fresh playback URL when the video fails` (Task 12).
3. **Interruptor activado sin Bunny configurado** (el superadmin activa el permiso antes de pegar las credenciales, o las borra después). Lo esperable: los vídeos siguen subiendo a S3 sin `MEDIA_NOT_CONFIGURED`, y la ficha avisa. Pruebas: `VideoDestinationFlowTest#permissionWithoutBunnyConfiguredFallsBackToS3` (Task 5), `PlatformVideoProviderControllerTest#bunnyIsOffByDefaultAndTheSwitchIsAudited` (Task 8) y `tenant-video-card.test.tsx › warns when Bunny is not configured` (Task 13).
4. **Institución con vídeos en Bunny que apaga el permiso.** Lo esperable: sus vídeos de Bunny se siguen reproduciendo (iframe firmado), el sondeo y la limpieza de Bunny siguen; los nuevos van a S3. Prueba: `VideoPlaybackFlowTest#turningThePermissionOffKeepsBunnyVideosPlayable` (Task 6).
5. **Subida cancelada o pestaña cerrada a mitad del PUT** (asset `PENDING`, vídeo `CREATED`, ítem en borrador). Lo esperable: la cuota se libera como mucho a las 24 h y la limpieza borra ítem, vídeo, asset y objeto sin romper el barrido (FK `ON DELETE NO ACTION`); cancelar desde la fila aborta el PUT y borra el ítem al instante. Pruebas: `S3VideoCleanupTest#abandonedS3UploadsAreRemovedAfter24HoursWithTheirItemAssetAndObject` y `#stalePendingSweepSkipsVideoAssetsSoTheForeignKeyNeverBreaksTheCleanup` (Task 7), y `upload-task-s3.test.ts › cancel aborts the PUT and deletes the item` (Task 10).

## Conflictos y decisiones (contra el código real, con recomendación)

1. **«El ticket devuelve `itemId`» vs «completar crea el vídeo y el ítem».** El contrato del ticket que pidió el usuario lleva `itemId`, y la fila de subida (`UploadRow` vía `useItemUpload(itemId)` en `item-row.tsx`) solo existe bajo un ítem ya creado; además la cuota debe quedar reservada mientras sube. **Decisión:** el ticket crea asset `PENDING` + `media_video(S3, CREATED)` + ítem en borrador (igual que Bunny); «completar» comprueba el objeto y marca el vídeo `READY` al instante. Un ticket abandonado se limpia a las 24 h.
2. **Propósito del asset.** Con `COURSE_MATERIAL`, los vídeos contarían en la cuota de archivos (`readyBytes`/`pendingBytes`) y el barrido de huérfanos (READY sin `course_item.asset_id`) los borraría a las 24 h. **Decisión:** propósito nuevo `COURSE_VIDEO` (V13 amplía `asset_purpose_check`). Consecuencia verificada: `AssetController` hoy solo rechaza `COURSE_MATERIAL` en `complete`/`url`; se cambia a «solo `BRANDING`» para que la API genérica tampoco sirva vídeos (Task 2).
3. **Dónde vive `bunny_enabled`.** `tenant_quota` ya es configuración de plataforma por institución con RLS forzada y fuera de los respaldos (`MaterialBackupContributor` lo excluye). **Decisión:** columna en `tenant_quota`; sin tabla nueva, `RlsInvariantTest.EXPECTED` no cambia. El `PUT …/quota` (reemplaza los 4 límites con `saveOverride`) no toca la columna; lo prueba la Task 8.
4. **Carrera FK en la limpieza.** El barrido de `PENDING` (`Assets#deleteStalePending`) mira `asset.created_at`; el vídeo S3 se crea microsegundos después que su asset en la misma transacción, así que un asset podría ser «viejo» y su vídeo todavía no, y el `DELETE` del asset violaría la FK y abortaría la limpieza de la institución. **Decisión:** el barrido de `PENDING` excluye `COURSE_VIDEO`; los vídeos S3 abandonados los borra una fase propia (vídeo primero, luego asset).
5. **E2E con MP4.** El Chromium de Playwright no trae códecs propietarios (H.264/AAC): un MP4 real no se reproduciría. **Decisión:** el E2E genera en el navegador un WebM (`MediaRecorder` sobre un `<canvas>`), formato admitido en el camino S3; el camino MP4 lo cubren las pruebas de backend y de componentes. Si `MediaRecorder` no estuviera disponible, el test se salta con un motivo explícito (no se finge).
6. **Respuesta de `playback`.** Para no romper clientes ni pruebas existentes se conserva `embedUrl` y se añaden `type` y `url` (`PlaybackView`); el frontend trata la ausencia de `type` como `iframe`.
7. **`MEDIA_NOT_CONFIGURED` en la subida.** Con S3 como respaldo, `video-uploads` ya no lo devuelve (sigue en `playback` de Bunny). La prueba `VideoUploadFlowTest#withoutBunnyTeachersGetAClearConflictAndNothingIsCreated` cambia de comportamiento a propósito (Task 5).
8. **Máximo por vídeo visible.** `TenantQuotaDto.effectiveMaxVideoBytes` y `QuotaView.maxVideoBytes` muestran el máximo **aplicable hoy** (acotado a 1 GiB si el destino es S3); el override guardado se sigue viendo en `maxVideoBytes` del DTO de plataforma.
9. **Respaldos con archivos.** Los bytes de los vídeos S3 entran en el paquete (son assets `READY`) y cuentan para `app.backup.max-archive-bytes`; un respaldo «con archivos» de una institución con muchos vídeos puede superarlo y fallar con su mensaje actual («create the backup without files»). Se documenta en `docs/deploy.md` §10; no se cambia el motor.
10. **Objeto huérfano si se borra un ítem durante su PUT** (otra pestaña u otro docente). El PUT termina después de borrar la fila del asset y el objeto queda en R2 sin referencia. Raro y barato; va al backlog (barrido de objetos sin fila).
11. **Valores de fábrica en producción.** Si el superadmin ya guardó `material.default.video_*` en el portal, esos valores siguen mandando sobre los de fábrica nuevos. La Task 15 lo añade a las comprobaciones del despliegue, junto con activar el permiso en las instituciones que ya usan Bunny (si no, sus vídeos nuevos irían a S3).

## Contratos

**REST tenant (`/api/tenant`):**

| Método y ruta | Cuerpo | Respuesta |
|---|---|---|
| `POST /courses/{courseId}/material/video-uploads` | `{sectionId, title?, filename, sizeBytes, contentType}` | 201 `VideoUploadTicket` (`provider` `BUNNY` o `S3`), `no-store`; 422 `VIDEO_FORMAT_UNSUPPORTED` (solo S3), 422 `UPLOAD_TOO_LARGE` (`maxBytes`, `quota:"video"`), 409 `QUOTA_EXCEEDED` (`quota:"video"`), 502 `MEDIA_PROVIDER_ERROR` (solo BUNNY) |
| `POST /items/{itemId}/video-upload/complete` (nuevo) | — | 200 `ItemView`; 422 `ASSET_INVALID` (objeto ausente o que no encaja; se borra), 409 `QUOTA_EXCEEDED` (ítem borrado), 404 si no es un vídeo S3 de la institución, 403 sin permiso de edición |
| `GET /items/{itemId}/playback` | — | `{type, embedUrl, url, expiresAt}` (`no-store`); 409 `VIDEO_NOT_READY` |
| `GET /courses/{courseId}/material/quota` | — | `QuotaView {fileBytesUsed, fileBytesLimit, maxFileBytes, videoBytesUsed, videoBytesLimit, maxVideoBytes, videoProvider}` |

**REST plataforma:** `GET|PUT /api/platform/tenants/{tenantId}/video-provider` (`VideoProviderUpdate {bunnyEnabled}` → `VideoProviderDto {tenantId, bunnyEnabled, bunnyConfigured, videoProvider}`).

**Java público:** `media.Videos` gana `registerS3`, `markS3Ready`, `staleS3Uploads` y renombra `bunnyBytesInUse` → `videoBytesInUse`; `media.VideoView` gana `assetId` (último); `storage.Assets` gana `downloadUrl(UUID, boolean, Duration)`; `material.QuotaView` gana `videoProvider`.

**Frontend:** `MediaProvider` incluye `'S3'`; `VideoUploadTicket` gana `provider?: 'BUNNY'`; nuevos `S3VideoUploadTicket`, `VideoUploadResponse`, `VideoProviderDto`; `PlaybackDto {type?, embedUrl: string | null, url?, expiresAt}`; `MaterialQuotaDto.videoProvider?`; `UploadTask.resumable?`; `isDirectVideoFile(file)` en `upload-task.ts`; componente `NativeVideo` en `ui/`; `VideoPlayer` (sustituye a `BunnyPlayer`) en `content/video-player.tsx`; `TenantVideoCard` en la ficha del portal.

## Estructura de archivos

**Backend — crear** (`backend/src/main/…`): `resources/db/migration/V13__video_s3.sql`.

**Backend — modificar** (`backend/src/main/java/cloud/aulasvirtuales/lms/…`): `media/{MediaProvider,Videos,VideoView}.java`, `media/internal/MediaService.java`, `media/internal/domain/MediaVideo.java`, `media/internal/repo/MediaVideoRepository.java`; `storage/{AssetPurpose,Assets}.java`, `storage/internal/{AssetService,AssetTypePolicy}.java`, `storage/internal/repo/AssetRepository.java`, `storage/internal/web/AssetController.java`; `material/QuotaView.java`, `material/internal/{QuotaService,MaterialService,MaterialViews}.java`, `material/internal/domain/TenantQuota.java`, `material/internal/web/{MaterialController,PlatformQuotaController,QuotaDtos}.java`; `shared/error/ErrorCode.java`; `resources/{messages.properties,messages_en.properties}`.

**Backend — pruebas** (`backend/src/test/java/cloud/aulasvirtuales/lms/…`): crear `material/internal/{VideoS3SchemaTest,S3VideoMediaTest,S3VideoUploadFlowTest,VideoDestinationFlowTest,S3VideoPlaybackFlowTest,S3VideoCleanupTest}.java`, `media/internal/V13MigrationTest.java`, `material/internal/web/PlatformVideoProviderControllerTest.java`; modificar `material/internal/{MaterialFlowSupport,VideoFlowSupport,VideoUploadFlowTest,VideoPlaybackFlowTest,MaterialVideoQuotaTest,MaterialBackupTest}.java`, `material/internal/web/PlatformQuotaControllerTest.java`, `media/internal/MediaBunnyServiceTest.java`, `storage/internal/{AssetTypePolicyTest,AssetPurposeTest}.java`, `support/InMemoryObjectStorage.java`.

**Frontend — crear** (`frontend/…`): `src/components/ui/native-video.tsx`, `src/lib/material/upload-task-s3.test.ts`, `src/app/platform/console/tenants/[id]/{tenant-video-card,tenant-video-card.test}.tsx`, `e2e/material-video-s3.spec.ts`; `src/app/tenant/(app)/courses/[id]/content/video-player.tsx` (por `git mv` de `bunny-player.tsx`).

**Frontend — modificar:** `src/lib/api/types.ts`, `src/lib/material/{errors,errors.test,upload-task}.ts`, `src/components/ui/{index.ts,__tests__/media-ui.test.tsx}`, `src/design/registry.tsx`, `src/app/tenant/(app)/courses/[id]/content/{add-file-dialog,item-row,item-viewer,video-preview-dialog,video-status,content-video.test,material-viewer.test}.tsx`, `src/app/platform/console/tenants/[id]/page.tsx`, `src/app/platform/console/audit/{audit-table,audit-table.test}.tsx`, `messages/{es,en}.json`, `e2e/material-video.spec.ts`, `README.md`.

**Docs y memoria:** `docs/deploy.md` (§10 nueva), `memory/knowledge/aprendizajes.md`, `memory/context/estado-actual.md`.

**Mapa de tareas:** 1 V13 y modelo · 2 propósito `COURSE_VIDEO` en storage · 3 vídeos S3 en `media` y cuota combinada · 4 cuota: destino, tope, fábrica, error de formato · 5 destino, ticket S3 y completar · 6 reproducción S3 · 7 borrado, limpieza y respaldo · 8 interruptor del superadmin (backend) y compuerta backend · 9 tipos, errores e i18n del frontend · 10 camino S3 de `upload-task` · 11 diálogo y fila · 12 reproductor nativo · 13 tarjeta del portal · 14 E2E y presupuesto · 15 documentación · 16 verificación final.

---

### Task 1: Migración V13 y modelo

**Files:**
- Create: `backend/src/main/resources/db/migration/V13__video_s3.sql`
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/MediaProvider.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/storage/AssetPurpose.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/domain/MediaVideo.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/domain/TenantQuota.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoS3SchemaTest.java` (nuevo), `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/V13MigrationTest.java` (nuevo)

**Interfaces:**
- Consumes: esquema de V11/V12 (`media_video`, `asset`, `tenant_quota`).
- Produces: columnas `media_video.asset_id`, `tenant_quota.bunny_enabled`; `MediaProvider.S3`; `AssetPurpose.COURSE_VIDEO`; `MediaVideo.s3(UUID id, UUID assetId, String title, long declaredBytes, UUID createdBy)`, `MediaVideo#markUploaded(long realSize): boolean`, `MediaVideo#getAssetId(): UUID`; `TenantQuota#isBunnyEnabled()`, `TenantQuota#setBunnyEnabled(boolean)`.

Cambios incrementales sobre el real (R-A). **Conserva** en `MediaVideo`: `OVER_QUOTA`, `applyRemote` (READY terminal), `markFailed`, `markOverQuota` (corte anti-coste de la ola final del Plan 2); en `TenantQuota`: `setFileLimits`/`setVideoLimits` tal cual.

- [ ] **Step 1: Comprobar los nombres de las restricciones que V13 va a sustituir**

Run: `cd backend && grep -n "provider\|asset_purpose_check" src/main/resources/db/migration/V11__material_contenido.sql`
Expected: `provider text NOT NULL CHECK (provider IN ('BUNNY','YOUTUBE'))` (CHECK de columna → PostgreSQL lo llama `media_video_provider_check`) y `ADD CONSTRAINT asset_purpose_check`.

- [ ] **Step 2: Escribir las pruebas del esquema (fallan: no hay V13)**

Crea `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoS3SchemaTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Invariantes de V13: un vídeo S3 apunta a un único asset (y solo los S3 lo hacen); ese asset no se puede borrar mientras exista. */
class VideoS3SchemaTest extends AbstractIntegrationTest {

    @Autowired Environment env;
    @Autowired TestFixtures fixtures;

    JdbcTemplate owner;
    UUID tenant;

    @BeforeEach
    void seed() {
        owner = new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
        tenant = fixtures.provision("vs3").tenantId();
    }

    private UUID asset(String purpose) {
        UUID id = UUID.randomUUID();
        owner.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'video/mp4', 10, 'clase.mp4', 'PRIVATE', 'PENDING', ?)""",
                id, tenant, "t/" + tenant + "/prv/2026/" + id, purpose);
        return id;
    }

    private void video(String provider, String externalId, UUID assetId) {
        owner.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, asset_id) VALUES (?, ?, ?, ?, 'Vídeo', 'CREATED', ?)",
                UUID.randomUUID(), tenant, provider, externalId, assetId);
    }

    @Test
    void courseVideoIsAValidAssetPurpose() {
        asset("COURSE_VIDEO");
        assertThatThrownBy(() -> asset("OTRO")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void anS3VideoNeedsExactlyOneAssetAndOnlyS3VideosHaveOne() {
        UUID a = asset("COURSE_VIDEO");
        video("S3", a.toString(), a);
        assertThatThrownBy(() -> video("S3", UUID.randomUUID().toString(), null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> video("S3", UUID.randomUUID().toString(), a)).isInstanceOf(DataIntegrityViolationException.class);
        UUID b = asset("COURSE_VIDEO");
        assertThatThrownBy(() -> video("BUNNY", UUID.randomUUID().toString(), b)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> video("VIMEO", "x", null)).isInstanceOf(DataIntegrityViolationException.class);
        video("BUNNY", UUID.randomUUID().toString(), null);                     // Bunny y YouTube siguen sin asset
        video("YOUTUBE", "dQw4w9WgXcQ", null);
    }

    @Test
    void aVideoAssetCannotBeDeletedWhileItsVideoExists() {
        UUID a = asset("COURSE_VIDEO");
        video("S3", a.toString(), a);
        assertThatThrownBy(() -> owner.update("DELETE FROM asset WHERE id = ?", a)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void bunnyPermissionIsOffByDefault() {
        owner.update("INSERT INTO tenant_quota(tenant_id) VALUES (?) ON CONFLICT (tenant_id) DO NOTHING", tenant);
        assertThat(owner.queryForObject("SELECT bunny_enabled FROM tenant_quota WHERE tenant_id = ?", Boolean.class, tenant)).isFalse();
    }
}
```

Crea `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/V13MigrationTest.java`:

```java
package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V13 sobre una base con datos de V12 (como producción): los vídeos, assets y cuotas existentes sobreviven con los valores por defecto. */
class V13MigrationTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    DriverManagerDataSource admin;
    DriverManagerDataSource db;
    String database;

    @BeforeEach
    void databaseAtV12() {
        String url = env.getRequiredProperty("spring.flyway.url");
        String user = env.getRequiredProperty("spring.flyway.user");
        String password = env.getRequiredProperty("spring.flyway.password");
        admin = new DriverManagerDataSource(url, user, password);
        database = "v13_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        new JdbcTemplate(admin).execute("CREATE DATABASE " + database);
        db = new DriverManagerDataSource(url.replaceFirst("(jdbc:postgresql://[^/]+/)[^?]*", "$1" + database), user, password);
        Flyway.configure().dataSource(db).locations("classpath:db/migration").target("12").load().migrate();
    }

    @AfterEach
    void dropDatabase() {
        new JdbcTemplate(admin).execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
    }

    @Test
    void existingVideosAssetsAndQuotasSurviveV13() {
        JdbcTemplate j = new JdbcTemplate(db);
        UUID tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, 'v13', 'V13', 'ACTIVE')", tenant);
        j.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status, size_bytes) VALUES (?, ?, 'BUNNY', ?, 'B', 'READY', 500)",
                UUID.randomUUID(), tenant, UUID.randomUUID().toString());
        j.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status) VALUES (?, ?, 'YOUTUBE', 'dQw4w9WgXcQ', 'Y', 'READY')",
                UUID.randomUUID(), tenant);
        j.update("INSERT INTO tenant_quota(tenant_id, video_bytes_limit) VALUES (?, 1000)", tenant);
        j.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'application/pdf', 4, 'g.pdf', 'PRIVATE', 'READY', 'COURSE_MATERIAL')""",
                UUID.randomUUID(), tenant, "t/" + tenant + "/prv/2026/g");

        Flyway.configure().dataSource(db).locations("classpath:db/migration").load().migrate();

        assertThat(j.queryForObject("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1", String.class))
                .isEqualTo("13");
        assertThat(j.queryForList("SELECT provider FROM media_video ORDER BY provider", String.class)).containsExactly("BUNNY", "YOUTUBE");
        assertThat(j.queryForObject("SELECT count(*) FROM media_video WHERE asset_id IS NOT NULL", Integer.class)).isZero();
        assertThat(j.queryForObject("SELECT bunny_enabled FROM tenant_quota WHERE tenant_id = ?", Boolean.class, tenant)).isFalse();
        assertThat(j.queryForObject("SELECT video_bytes_limit FROM tenant_quota WHERE tenant_id = ?", Long.class, tenant)).isEqualTo(1000L);
        assertThat(j.queryForObject("SELECT purpose FROM asset", String.class)).isEqualTo("COURSE_MATERIAL");
    }
}
```

- [ ] **Step 3: Ver fallar las pruebas**

Run: `cd backend && ./mvnw -q -Dtest='VideoS3SchemaTest,V13MigrationTest' test`
Expected: FAIL — `VideoS3SchemaTest` con `column "asset_id" of relation "media_video" does not exist` / `column "bunny_enabled" does not exist`, y `V13MigrationTest` con `expected: "13" but was: "12"`.

- [ ] **Step 4: Escribir V13**

Crea `backend/src/main/resources/db/migration/V13__video_s3.sql`:

```sql
-- Vídeo en S3 por defecto y Bunny Stream solo con permiso (spec docs/superpowers/specs/2026-10-08-video-s3-por-defecto-diseno.md, ADR-0028).
-- Sin GRANT: el rol de runtime recibe DML por las default privileges de init (como V9, V11 y V12). No hay tablas nuevas.

-- ---------------------------------------------------------------- vídeos subidos directamente a S3/R2
ALTER TABLE media_video DROP CONSTRAINT media_video_provider_check;
ALTER TABLE media_video ADD CONSTRAINT media_video_provider_check CHECK (provider IN ('BUNNY','YOUTUBE','S3'));
-- El objeto vive en un asset COURSE_VIDEO; borrar el asset exige borrar antes el vídeo (NO ACTION). external_id = id del asset.
ALTER TABLE media_video ADD COLUMN asset_id uuid REFERENCES asset(id) ON DELETE NO ACTION;
ALTER TABLE media_video ADD CONSTRAINT media_video_asset_ck CHECK ((provider = 'S3') = (asset_id IS NOT NULL));
CREATE UNIQUE INDEX media_video_asset_uq ON media_video(asset_id) WHERE asset_id IS NOT NULL;
-- Subidas a S3 nunca completadas (limpieza a las 24 h).
CREATE INDEX media_video_s3_pending_idx ON media_video(created_at) WHERE provider = 'S3' AND status = 'CREATED';

-- ---------------------------------------------------------------- propósito de los objetos de vídeo
ALTER TABLE asset DROP CONSTRAINT asset_purpose_check;
ALTER TABLE asset ADD CONSTRAINT asset_purpose_check CHECK (purpose IN ('BRANDING','COURSE_MATERIAL','COURSE_VIDEO'));

-- ---------------------------------------------------------------- permiso de Bunny por institución (lo cambia solo el superadmin)
ALTER TABLE tenant_quota ADD COLUMN bunny_enabled boolean NOT NULL DEFAULT false;
```

- [ ] **Step 5: Ver pasar las pruebas del esquema**

Run: `cd backend && ./mvnw -q -Dtest='VideoS3SchemaTest,V13MigrationTest' test`
Expected: PASS (5 tests).

- [ ] **Step 6: Mapear el modelo (cambios incrementales)**

`media/MediaProvider.java` — sustituye el cuerpo:

```java
/** Proveedor del vídeo: S3/R2 (por defecto, subida directa), Bunny Stream (solo con permiso de la institución) o YouTube. */
public enum MediaProvider { BUNNY, YOUTUBE, S3 }
```

`storage/AssetPurpose.java`:

```java
/** Para qué se sube un archivo: decide los tipos admitidos, el tope de tamaño y en qué cuota cuenta (COURSE_VIDEO: cuota de vídeo). */
public enum AssetPurpose { BRANDING, COURSE_MATERIAL, COURSE_VIDEO }
```

`media/internal/domain/MediaVideo.java` — añade el campo junto a `declaredSizeBytes`:

```java
    @Column(name = "asset_id") private UUID assetId;
```

añade, después de `bunny(...)`:

```java
    /** Vídeo que el navegador sube directo a S3/R2: el objeto es el asset COURSE_VIDEO; external_id = id del asset. */
    public static MediaVideo s3(UUID id, UUID assetId, String title, long declaredBytes, UUID createdBy) {
        MediaVideo v = new MediaVideo();
        v.id = id;
        v.provider = MediaProvider.S3;
        v.externalId = assetId.toString();
        v.assetId = assetId;
        v.title = title;
        v.status = VideoStatus.CREATED;
        v.encodeProgress = 0;
        v.declaredSizeBytes = declaredBytes;
        v.createdBy = createdBy;
        return v;
    }

    /** S3: el objeto ya está subido y comprobado (HEAD). READY al instante, sin codificación. True si cambió. */
    public boolean markUploaded(long realSize) {
        if (status == VideoStatus.READY) return false;
        updatedAt = Instant.now();
        status = VideoStatus.READY;
        encodeProgress = 100;
        sizeBytes = Math.max(0L, realSize);
        error = null;
        return true;
    }
```

y el getter `public UUID getAssetId() { return assetId; }` junto a los demás.

`material/internal/domain/TenantQuota.java` — añade el campo tras `maxFileBytes` y sus accesores:

```java
    @Column(name = "bunny_enabled", nullable = false) private boolean bunnyEnabled;
```

```java
    /** Permiso de Bunny Stream para los vídeos nuevos (solo lo cambia el superadministrador; ADR-0028). */
    public boolean isBunnyEnabled() { return bunnyEnabled; }

    public void setBunnyEnabled(boolean bunnyEnabled) {
        this.bunnyEnabled = bunnyEnabled;
        this.updatedAt = Instant.now();
    }
```

- [ ] **Step 7: Suite completa del backend**

Run: `cd backend && ./mvnw -q verify`
Expected: `BUILD SUCCESS` (las clases existentes que leen `media_video`/`tenant_quota` cargan con las columnas nuevas).

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/resources/db/migration/V13__video_s3.sql backend/src/main/java/cloud/aulasvirtuales/lms/media/MediaProvider.java \
  backend/src/main/java/cloud/aulasvirtuales/lms/storage/AssetPurpose.java backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/domain/MediaVideo.java \
  backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/domain/TenantQuota.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoS3SchemaTest.java backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/V13MigrationTest.java
git commit -F - <<'EOF'
feat(backend): V13 con vídeos en S3 (asset_id), propósito COURSE_VIDEO y permiso de Bunny por institución

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 2: Almacenamiento — propósito `COURSE_VIDEO`

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetTypePolicy.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/AssetService.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/storage/Assets.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/repo/AssetRepository.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/storage/internal/web/AssetController.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/support/InMemoryObjectStorage.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetTypePolicyTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetPurposeTest.java`

**Interfaces:**
- Consumes: `AssetPurpose.COURSE_VIDEO` (Task 1).
- Produces: `Assets#downloadUrl(UUID assetId, boolean inline, Duration ttl): String`; `COURSE_VIDEO` privado, tipos `video/mp4`/`video/webm`, tope `material.maxUploadBytes()`, `inline` permitido; `Assets#deleteStalePending` ya no toca `COURSE_VIDEO`; `complete` exige `Content-Type` real para `COURSE_VIDEO`; la API genérica `/api/tenant/assets/**` solo trabaja con `BRANDING`.

Cambios incrementales (R-A). **Conserva** en `AssetService`: `If-None-Match` (`uploadHeaders`), `complete` con `HEAD` fuera de transacción y borrado del objeto que no encaja, `afterCommit`/`deleteObjectQuietly`, `endpoints()`; en `AssetTypePolicy`: SVG/HTML nunca `inline` y `contentDisposition` con nombre saneado.

- [ ] **Step 1: Pruebas que fallan**

En `AssetTypePolicyTest.java` añade:

```java
    @Test
    void courseVideoOnlyAcceptsMp4AndWebmAndPlaysInline() {
        for (String ok : List.of("video/mp4", "video/webm", "VIDEO/MP4")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_VIDEO, ok)).as(ok).isTrue();
        }
        for (String no : List.of("video/quicktime", "video/x-matroska", "application/pdf", "image/png", "")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_VIDEO, no)).as(no).isFalse();
        }
        assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, "video/mp4")).isFalse();   // el material sigue sin vídeos
        assertThat(AssetTypePolicy.isInlineSafe("video/mp4")).isTrue();
        assertThat(AssetTypePolicy.isInlineSafe("video/webm")).isTrue();
    }
```

En `AssetPurposeTest.java` añade (usa los ayudantes `as`, `key`, `code` que ya tiene la clase):

```java
    UploadRequest courseVideo(String name, String type, long size) {
        return new UploadRequest(name, type, size, UploadRequest.Visibility.PRIVATE, AssetPurpose.COURSE_VIDEO);
    }

    @Test
    void courseVideoIsPrivateMp4OrWebmAndCappedLikeCourseMaterial() {
        UploadTicket ticket = as(() -> assets.requestUpload(courseVideo("clase.mp4", "video/mp4", 10), t.adminUserId()));
        assertThat(ticket.headers()).containsEntry("Content-Type", "video/mp4");
        storage.put(key(ticket.assetId()), "video/mp4", new byte[10]);
        AssetView v = as(() -> assets.complete(ticket.assetId()));
        assertThat(v.status()).isEqualTo("READY");
        assertThat(v.purpose()).isEqualTo("COURSE_VIDEO");
        assertThatThrownBy(() -> as(() -> assets.requestUpload(courseVideo("clase.mov", "video/quicktime", 10), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThatThrownBy(() -> as(() -> assets.requestUpload(new UploadRequest("c.mp4", "video/mp4", 10, UploadRequest.Visibility.PUBLIC,
                AssetPurpose.COURSE_VIDEO), t.adminUserId()))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThat(as(() -> assets.maxUploadBytes(AssetPurpose.COURSE_VIDEO))).isEqualTo(as(() -> assets.maxUploadBytes(AssetPurpose.COURSE_MATERIAL)));
        assertThatThrownBy(() -> as(() -> assets.requestUpload(courseVideo("enorme.mp4", "video/mp4", (1L << 30) + 1), t.adminUserId())))
                .satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
    }

    @Test
    void aVideoObjectWithoutContentTypeIsRejectedAndDeleted() {
        UploadTicket ticket = as(() -> assets.requestUpload(courseVideo("clase.mp4", "video/mp4", 10), t.adminUserId()));
        storage.put(key(ticket.assetId()), null, new byte[10]);
        assertThatThrownBy(() -> as(() -> assets.complete(ticket.assetId()))).satisfies(e -> assertThat(code(e)).isEqualTo(ErrorCode.ASSET_INVALID));
        assertThat(storage.exists(key(ticket.assetId()))).isFalse();
    }

    @Test
    void theGenericEndpointsNeverSignOrCompleteCourseVideos() {
        UploadTicket ticket = as(() -> assets.requestUpload(courseVideo("clase.mp4", "video/mp4", 3), t.adminUserId()));
        storage.put(key(ticket.assetId()), "video/mp4", new byte[3]);
        TenantApi api = new TenantApi(mvc, t.host());
        String admin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.post(admin, "/api/tenant/assets/uploads",
                "{\"filename\":\"c.mp4\",\"contentType\":\"video/mp4\",\"sizeBytes\":3,\"visibility\":\"PRIVATE\",\"purpose\":\"COURSE_VIDEO\"}"))
                .hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/assets/" + ticket.assetId() + "/complete", "")).hasStatus(422);
        as(() -> assets.complete(ticket.assetId()));
        assertThat(api.get(admin, "/api/tenant/assets/" + ticket.assetId() + "/url")).hasStatus(422);
    }

    @Test
    void theStalePendingSweepLeavesVideoAssetsToTheirOwnPhase() {
        UploadTicket doc = as(() -> assets.requestUpload(material("viejo.pdf", "application/pdf", 3), t.adminUserId()));
        UploadTicket vid = as(() -> assets.requestUpload(courseVideo("viejo.mp4", "video/mp4", 3), t.adminUserId()));
        java.time.Instant future = java.time.Instant.now().plusSeconds(60);
        assertThat(as(() -> assets.deleteStalePending(future))).isEqualTo(1);
        assertThat(as(() -> assets.find(doc.assetId()))).isEmpty();
        assertThat(as(() -> assets.find(vid.assetId()))).isPresent();
    }

    @Test
    void videoDownloadUrlsAreInlineWithTheRequestedLifetime() {
        UploadTicket ticket = as(() -> assets.requestUpload(courseVideo("clase.mp4", "video/mp4", 4), t.adminUserId()));
        storage.put(key(ticket.assetId()), "video/mp4", new byte[4]);
        as(() -> assets.complete(ticket.assetId()));
        String enc = URLEncoder.encode("inline; filename=\"clase.mp4\"", StandardCharsets.UTF_8);
        assertThat(as(() -> assets.downloadUrl(ticket.assetId(), true, java.time.Duration.ofHours(1))))
                .isEqualTo("memory://get/" + key(ticket.assetId()) + "?disposition=" + enc);
    }
```

`deleteStalePending(future)` es `@Transactional` y se llama desde el hilo de la prueba con `as(...)`: abre su propia transacción (como en `MaterialCleanupTest`).

- [ ] **Step 2: Ver fallar**

Run: `cd backend && ./mvnw -q -Dtest='AssetTypePolicyTest,AssetPurposeTest' test`
Expected: FAIL — `allows(COURSE_VIDEO, "video/mp4")` falso, `NullPointerException` en `InMemoryObjectStorage.put` con tipo nulo, el endpoint genérico devuelve 200 en `complete`, el barrido devuelve 2 y `downloadUrl(UUID, boolean, Duration)` no compila (error de compilación = rojo esperado).

- [ ] **Step 3: Implementar**

`support/InMemoryObjectStorage.java` (prueba) — permite simular un objeto sin `Content-Type` (un `ConcurrentHashMap` no admite valores nulos):

```java
    public void put(String key, String contentType, byte[] bytes) {
        objects.put(key, bytes);
        if (contentType == null) types.remove(key); else types.put(key, contentType);
    }
```

`AssetTypePolicy.java` — añade el conjunto y amplía `INLINE_SAFE` y `allows`:

```java
    /** Vídeo subido directo a S3 (ADR-0028): solo contenedores que los navegadores reproducen de forma nativa. */
    static final Set<String> COURSE_VIDEO = Set.of("video/mp4", "video/webm");
```

```java
    /** Tipos que el navegador puede mostrar sin ejecutar nada. SVG y HTML quedan fuera: siempre `attachment`. */
    static final Set<String> INLINE_SAFE = Set.of("application/pdf", "image/png", "image/jpeg", "image/gif", "image/webp",
            "text/plain", "audio/mpeg", "audio/mp4", "audio/ogg", "audio/wav", "audio/webm", "video/mp4", "video/webm");
```

```java
    static boolean allows(AssetPurpose purpose, String contentType) {
        String t = normalize(contentType);
        Set<String> allowed = switch (purpose) {
            case BRANDING -> BRANDING;
            case COURSE_MATERIAL -> COURSE_MATERIAL;
            case COURSE_VIDEO -> COURSE_VIDEO;
        };
        return !t.isEmpty() && allowed.contains(t);
    }
```

`AssetService.java`:
- en `requestUpload`, la comprobación de visibilidad pasa a todo lo que no es marca:
  ```java
          if (purpose != AssetPurpose.BRANDING && r.visibility() != UploadRequest.Visibility.PRIVATE) {
              throw new DomainException(ErrorCode.ASSET_INVALID, "visibility");
          }
  ```
- `maxBytes`:
  ```java
      /** Material y vídeo de curso comparten el tope técnico de un PUT (S3_MATERIAL_MAX_UPLOAD_BYTES); la marca tiene el suyo. */
      private long maxBytes(AssetPurpose purpose, StorageProperties props) {
          return purpose == AssetPurpose.BRANDING ? props.maxUploadBytes() : material.maxUploadBytes();
      }
  ```
- en `complete`, la línea `boolean typeOk = …` pasa a:
  ```java
          // Un vídeo sin Content-Type no se puede servir en línea con su tipo: se rechaza (R2/S3 guardan el tipo firmado en el PUT).
          boolean typeOk = meta.contentType() == null ? a.getPurpose() != AssetPurpose.COURSE_VIDEO
                  : meta.contentType().equalsIgnoreCase(a.getContentType());
  ```
- `downloadUrl` con duración (el de dos argumentos delega):
  ```java
      @Override
      @Transactional(readOnly = true)
      public String downloadUrl(UUID assetId, boolean inline) {
          return downloadUrl(assetId, inline, DOWNLOAD_TTL);
      }

      @Override
      @Transactional(readOnly = true)
      public String downloadUrl(UUID assetId, boolean inline, Duration ttl) {
          Asset a = assets.findById(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
          if (a.getStatus() != Asset.Status.READY) throw new DomainException(ErrorCode.CONFLICT);
          boolean asInline = inline && AssetTypePolicy.isInlineSafe(a.getContentType());
          return storage.presignGet(a.getStorageKey(), ttl, AssetTypePolicy.contentDisposition(asInline, a.getOriginalFilename()));
      }
  ```
- `deleteStalePending`:
  ```java
      /** COURSE_VIDEO queda fuera: su vídeo (FK NO ACTION) lo borra antes la limpieza de vídeos S3 abandonados del módulo material. */
      @Override
      public int deleteStalePending(Instant before) {
          List<UUID> ids = assets.idsByStatusCreatedBeforeExcept(Asset.Status.PENDING, before, AssetPurpose.COURSE_VIDEO);
          ids.forEach(this::delete);
          return ids.size();
      }
  ```

`AssetRepository.java` — añade:

```java
    @Query("select a.id from Asset a where a.status = :status and a.createdAt < :before and a.purpose <> :except")
    List<UUID> idsByStatusCreatedBeforeExcept(@Param("status") Asset.Status status, @Param("before") Instant before,
                                             @Param("except") AssetPurpose except);
```

`Assets.java` — añade la firma y actualiza el Javadoc:

```java
    /** Como {@link #downloadUrl(UUID, boolean)} pero con la vigencia dada (vídeo S3: 1 h, para no cortar una clase a los 10 min). */
    String downloadUrl(UUID assetId, boolean inline, java.time.Duration ttl);
```

y en `deleteStalePending`: `/** Borra los assets PENDING creados antes de {@code before} (subidas abandonadas), salvo COURSE_VIDEO: fila ya, objeto tras el commit. */`

`AssetController.java` — la API genérica solo sirve marca (renombra el ayudante y sus dos llamadas):

```java
    /** Material y vídeo de curso se sirven solo desde el módulo material (permisos por curso, cuota y descarga segura). */
    private void rejectCourseContent(UUID id) {
        assets.find(id).filter(a -> !AssetPurpose.BRANDING.name().equals(a.purpose()))
                .ifPresent(a -> { throw new DomainException(ErrorCode.ASSET_INVALID, "purpose"); });
    }
```

- [ ] **Step 4: Ver pasar**

Run: `cd backend && ./mvnw -q -Dtest='AssetTypePolicyTest,AssetPurposeTest,MaterialFilesFlowTest,MaterialCleanupTest' test`
Expected: PASS.

- [ ] **Step 5: Suite y commit**

Run: `cd backend && ./mvnw -q verify` → `BUILD SUCCESS`.

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/storage backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetTypePolicyTest.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/storage/internal/AssetPurposeTest.java backend/src/test/java/cloud/aulasvirtuales/lms/support/InMemoryObjectStorage.java
git commit -F - <<'EOF'
feat(backend): assets COURSE_VIDEO (MP4/WebM privados, en línea y fuera del barrido de PENDING)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 3: `media` — vídeos S3 en la API `Videos` y uso de vídeo combinado

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/media/Videos.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/media/VideoView.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/MediaService.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/media/internal/repo/MediaVideoRepository.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/QuotaService.java` (solo el renombrado), `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialViews.java` (solo si usa el constructor de `VideoView`: no lo usa; compila sin cambios)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoMediaTest.java` (nuevo), `backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/MediaBunnyServiceTest.java` (renombrado)

**Interfaces:**
- Consumes: `MediaVideo.s3`, `markUploaded`, `getAssetId` (Task 1); `Assets#requestUpload` con `COURSE_VIDEO` (Task 2, solo en la prueba).
- Produces (en `Videos`):
  - `VideoView registerS3(UUID assetId, String title, long declaredBytes, UUID createdBy)`
  - `VideoView markS3Ready(UUID videoId, long sizeBytes)` — 404 si no es S3 de la institución; publica `VideoStatusChanged(id, READY)` solo si cambia.
  - `List<UUID> staleS3Uploads(Instant before)`
  - `long videoBytesInUse()` (antes `bunnyBytesInUse`)
  - `VideoView` gana `UUID assetId` como último componente.
  - `playbackUrl` de un vídeo S3 → 404 (lo firma `material` con `Assets`).

Cambios incrementales (R-A). **Conserva** en `MediaService`: `UPLOAD_WINDOW`/`UPLOAD_CUTOFF` (47/48 h), `enqueueRemoteDeletion` con la biblioteca de `media_collection` (M-4), `confirmAbandoned`/`lockAbandoned`/`deleteAbandoned` (DELETE condicional), `refresh` fuera de transacción, `overQuota` (3 × declarado + 100 MiB o 3 × máximo; solo Bunny), `onBunnyWebhook` con antirrebote, `hasVideosOutsideLibrary`.

- [ ] **Step 1: Prueba que falla**

Crea `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoMediaTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

/** API de media para vídeos subidos a S3 (ADR-0028): registro, READY al completar, uso de vídeo combinado y abandonados. */
@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class S3VideoMediaTest extends MaterialFlowSupport {

    @Autowired Videos videos;
    @Autowired Assets assets;
    @Autowired ApplicationEvents events;

    <T> T as(Supplier<T> action) { return TenantContext.runAs(t.tenantId(), action); }

    UUID videoAsset(long size) {
        return as(() -> assets.requestUpload(new UploadRequest("clase.mp4", "video/mp4", size, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.COURSE_VIDEO), t.adminUserId())).assetId();
    }

    @Test
    void registersAPendingS3VideoThatPointsToItsAsset() {
        UUID asset = videoAsset(10);
        VideoView v = as(() -> videos.registerS3(asset, "Clase 1", 10, t.adminUserId()));
        assertThat(v.provider()).isEqualTo(MediaProvider.S3);
        assertThat(v.status()).isEqualTo(VideoStatus.CREATED);
        assertThat(v.assetId()).isEqualTo(asset);
        assertThat(v.externalId()).isEqualTo(asset.toString());
        assertThat(v.embedUrl()).isNull();
    }

    @Test
    void markingReadyStoresTheRealSizeAndAnnouncesItOnce() {
        UUID asset = videoAsset(10);
        UUID id = as(() -> videos.registerS3(asset, "Clase", 10, t.adminUserId())).id();
        VideoView ready = as(() -> videos.markS3Ready(id, 10));
        assertThat(ready.status()).isEqualTo(VideoStatus.READY);
        assertThat(ready.sizeBytes()).isEqualTo(10L);
        as(() -> videos.markS3Ready(id, 10));                                       // doble «completar»: sin segundo aviso
        assertThat(events.stream(VideoStatusChanged.class).filter(e -> e.videoId().equals(id))).hasSize(1);
        UUID yt = UUID.fromString((String) itemVideo(youtube(section("YT"), "https://youtu.be/dQw4w9WgXcQ"), "videoId"));
        assertThatThrownBy(() -> as(() -> videos.markS3Ready(yt, 10)))
                .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> as(() -> videos.playbackUrl(id)))
                .satisfies(e -> assertThat(((DomainException) e).code()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    void videoUsageCountsReadyAndRecentPendingS3VideosButNotStaleOnes() {
        UUID a1 = videoAsset(300);
        UUID ready = as(() -> videos.registerS3(a1, "Lista", 300, t.adminUserId())).id();
        as(() -> videos.markS3Ready(ready, 300));
        UUID a2 = videoAsset(100);
        as(() -> videos.registerS3(a2, "Subiendo", 100, t.adminUserId()));
        UUID a3 = videoAsset(5000);
        UUID stale = as(() -> videos.registerS3(a3, "Abandonada", 5000, t.adminUserId())).id();
        tenantSql(jdbc -> jdbc.update("UPDATE media_video SET created_at = now() - interval '25 hours' WHERE id = ?", stale));
        assertThat(as(() -> videos.videoBytesInUse())).isEqualTo(400L);
        assertThat(as(() -> videos.staleS3Uploads(Instant.now().minusSeconds(24 * 3600)))).containsExactly(stale);
    }
}
```

Añade a `MaterialFlowSupport.java` (lo usan esta y las tareas siguientes):

```java
    /** Valor de un campo del vídeo de un ítem en el material del docente (null si el ítem no está). */
    Object itemVideo(String itemId, String field) {
        List<Object> values = TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].video." + field);
        return values.isEmpty() ? null : values.get(0);
    }
```

- [ ] **Step 2: Ver fallar**

Run: `cd backend && ./mvnw -q -Dtest=S3VideoMediaTest test`
Expected: FAIL de compilación (`registerS3`, `markS3Ready`, `videoBytesInUse`, `staleS3Uploads`, `VideoView#assetId` no existen).

- [ ] **Step 3: Implementar**

`media/VideoView.java`:

```java
/** Vista de un vídeo para otros módulos. {@code embedUrl}: solo YouTube (Bunny se firma por reproducción). {@code assetId}: solo S3. */
public record VideoView(UUID id, MediaProvider provider, String externalId, String title, VideoStatus status, Integer durationSeconds,
                        Long sizeBytes, String thumbnailUrl, String embedUrl, UUID assetId) { }
```

`MediaService.view(...)`: añade `v.getAssetId()` como último argumento del constructor.

`media/Videos.java` — renombra `bunnyBytesInUse` y añade (con su Javadoc):

```java
    /** Bytes de vídeo de la institución actual (S3 + Bunny): real de los READY + declarado de los pendientes (S3: solo las últimas 24 h). */
    long videoBytesInUse();

    /** Registra un vídeo que el navegador sube directo a S3/R2 (CREATED) reservando {@code declaredBytes} de cuota durante 24 h. */
    VideoView registerS3(UUID assetId, String title, long declaredBytes, UUID createdBy);
    /** El objeto ya está en S3 con su tamaño comprobado: READY al instante. 404 si no es un vídeo S3 de la institución. Avisa con VideoStatusChanged si cambia. */
    VideoView markS3Ready(UUID videoId, long sizeBytes);
    /** Vídeos S3 aún CREATED creados antes de {@code before} (subidas nunca completadas). */
    List<UUID> staleS3Uploads(Instant before);
```

y en el Javadoc de `playbackUrl`: «… o YouTube sin cookies. Un vídeo S3 da 404: su URL la firma `material` con `Assets`.»

`media/internal/repo/MediaVideoRepository.java` — sustituye `bunnyBytesInUse()` por:

```java
    /**
     * Uso de cuota de vídeo de la institución actual (la RLS acota a ella): READY por su tamaño real; Bunny pendiente por lo declarado;
     * S3 CREATED solo si se pidió desde {@code pendingSince} (lo más viejo se considera abandonado y lo borra la limpieza). FAILED no cuenta.
     */
    @Query(value = """
            SELECT CAST(coalesce(sum(CASE
                     WHEN status = 'READY' THEN coalesce(nullif(size_bytes, 0), declared_size_bytes, 0)
                     WHEN provider = 'BUNNY' AND status IN ('CREATED','UPLOADING','PROCESSING') THEN coalesce(declared_size_bytes, 0)
                     WHEN provider = 'S3' AND status = 'CREATED' AND created_at >= :pendingSince THEN coalesce(declared_size_bytes, 0)
                     ELSE 0 END), 0) AS bigint)
            FROM media_video WHERE provider IN ('BUNNY','S3')""", nativeQuery = true)
    long videoBytesInUse(@Param("pendingSince") Instant pendingSince);
```

(Si Hibernate no enlazara `Instant` en la consulta nativa, pasa `java.sql.Timestamp.from(...)` y cambia el tipo del parámetro.)

`media/internal/MediaService.java`:
- constante junto a las demás: `/** Un vídeo S3 sin completar cuenta en la cuota este tiempo (igual que un ticket de archivo: QuotaService.PENDING_TTL). */ static final Duration S3_PENDING_TTL = Duration.ofHours(24);`
- sustituye `bunnyBytesInUse()`:
  ```java
      @Override
      @Transactional(readOnly = true)
      public long videoBytesInUse() { return videos.videoBytesInUse(Instant.now().minus(S3_PENDING_TTL)); }
  ```
- añade:
  ```java
      @Override
      public VideoView registerS3(UUID assetId, String title, long declaredBytes, UUID createdBy) {
          return view(videos.save(MediaVideo.s3(UUID.randomUUID(), assetId, truncate(title), declaredBytes, createdBy)));
      }

      /** Bajo FOR UPDATE de la fila (quien llama ya tiene el curso: orden curso → vídeo). El flush deja el uso de cuota al día. */
      @Override
      public VideoView markS3Ready(UUID videoId, long sizeBytes) {
          MediaVideo v = videos.lockById(videoId).filter(x -> x.getProvider() == MediaProvider.S3)
                  .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
          if (v.markUploaded(sizeBytes)) {
              videos.flush();
              events.publishEvent(new VideoStatusChanged(v.getId(), VideoStatus.READY));
          }
          return view(v);
      }

      @Override
      @Transactional(readOnly = true)
      public List<UUID> staleS3Uploads(Instant before) {
          return videos.idsCreatedBefore(MediaProvider.S3, List.of(VideoStatus.CREATED), before);
      }
  ```
- `delete` — la fila de un vídeo S3 sale de la base antes de que `material` borre su asset (FK `NO ACTION`):
  ```java
      @Override
      public void delete(UUID videoId) {
          videos.findById(videoId).ifPresent(v -> {
              if (v.getProvider() == MediaProvider.BUNNY) enqueueRemoteDeletion(v.getExternalId());
              videos.delete(v);
              if (v.getProvider() == MediaProvider.S3) videos.flush();   // antes que el asset, que borra material (Assets#delete)
          });
      }
  ```
- `playbackUrl` — tras cargar el vídeo, antes de la rama YouTube: `if (v.getProvider() == MediaProvider.S3) throw new DomainException(ErrorCode.NOT_FOUND);   // la firma material (Assets)`.

`material/internal/QuotaService.java` — en `current()` cambia `videos.bunnyBytesInUse()` por `videos.videoBytesInUse()` (nada más en esta tarea).

`MediaBunnyServiceTest.java` — renombra las 4 llamadas `videos.bunnyBytesInUse()` a `videos.videoBytesInUse()` (las cifras no cambian: solo hay vídeos Bunny).

Run: `cd backend && grep -rn "bunnyBytesInUse" src` → Expected: sin resultados.

- [ ] **Step 4: Ver pasar**

Run: `cd backend && ./mvnw -q -Dtest='S3VideoMediaTest,MediaBunnyServiceTest,MaterialVideoQuotaTest,VideoUploadFlowTest' test`
Expected: PASS.

- [ ] **Step 5: Suite y commit**

Run: `cd backend && ./mvnw -q verify` → `BUILD SUCCESS`.

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/media backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/QuotaService.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoMediaTest.java backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialFlowSupport.java \
  backend/src/test/java/cloud/aulasvirtuales/lms/media/internal/MediaBunnyServiceTest.java
git commit -F - <<'EOF'
feat(backend): vídeos S3 en media (registro, READY al completar) y uso de vídeo combinado S3 + Bunny

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 4: Cuota — destino, tope de S3, valores de fábrica y error de formato

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/QuotaView.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/QuotaService.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java`, `backend/src/main/resources/messages.properties`, `backend/src/main/resources/messages_en.properties`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialVideoQuotaTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformQuotaControllerTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialFlowSupport.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoFlowSupport.java`

**Interfaces:**
- Consumes: `Videos#videoBytesInUse`, `Videos#bunnyConfigured` (Task 3), `TenantQuota#isBunnyEnabled/setBunnyEnabled` (Task 1), `Assets#maxUploadBytes(COURSE_VIDEO)` (Task 2).
- Produces:
  - `QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes, long videoBytesUsed, long videoBytesLimit, long maxVideoBytes, MediaProvider videoProvider)`.
  - `QuotaService#bunnyEnabled(): boolean`, `#bunnyConfigured(): boolean`, `#videoDestination(): MediaProvider`, `#setBunnyEnabled(boolean): TenantQuota`, `#checkVideoAfterUpload(): void` (lanza `QUOTA_EXCEEDED` con `quota:"video"`).
  - `ErrorCode.VIDEO_FORMAT_UNSUPPORTED` (422, `error.media.video-format`).
  - Ayudantes de prueba en `MaterialFlowSupport`: `setBunnyEnabled(boolean)`, `setVideoQuota(Long, Long)` (movido desde `VideoFlowSupport`), `long quota(String field)`.

Cambios incrementales (R-A). **Conserva** en `QuotaService`: `lockInstitution()` (clave `material-quota:`), `checkFileUpload` con `pendingBytes` de `COURSE_MATERIAL` y comparación sin desbordamiento, `checkAfterUpload(long)` con `noRollbackFor`, `exceeded`/`exceededVideo` con `formatted(...)` y `withMessageKey("error.quota.video-exceeded")`, `checkVideoUpload` con `error.upload.video-too-large`, `maxVideoBytes()` de `VideoLimits` **sin acotar** (corte anti-coste de Bunny) y `saveOverride` de cuatro campos.

- [ ] **Step 1: Ayudantes de prueba**

En `MaterialFlowSupport.java` añade (y **borra** `setVideoQuota` de `VideoFlowSupport.java`, que lo hereda):

```java
    /** Permiso de Bunny de la institución (en producción solo lo cambia el superadmin, Task 8). */
    void setBunnyEnabled(boolean enabled) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, bunny_enabled) VALUES (?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET bunny_enabled = EXCLUDED.bunny_enabled""", t.tenantId(), enabled));
    }

    void setVideoQuota(Long limit, Long max) {
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO tenant_quota(tenant_id, video_bytes_limit, max_video_bytes) VALUES (?, ?, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET video_bytes_limit = EXCLUDED.video_bytes_limit, max_video_bytes = EXCLUDED.max_video_bytes""",
                t.tenantId(), limit, max));
    }

    /** Un campo de GET …/material/quota visto por la docente. */
    Object quota(String field) {
        return TenantApi.json(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota"), "$." + field);
    }
```

En `VideoFlowSupport.configureBunny()` añade al final `setBunnyEnabled(true);` (todas las pruebas de Bunny de los planes anteriores dan por hecho que los vídeos van a Bunny).

- [ ] **Step 2: Pruebas que fallan**

En `MaterialVideoQuotaTest.java`:
- en `videoUsageCountsRealSizeOfReadyVideosPlusReservationsOfPendingOnes` cambia los valores de fábrica: `53_687_091_200L` → `21_474_836_480L` y `5_368_709_120L` → `1_073_741_824L`, y añade `assertThat(empty).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");`.
- añade:

```java
    void s3Video(String status, long declared, Long size, int hoursAgo) {
        UUID asset = UUID.randomUUID();
        tenantSql(jdbc -> {
            jdbc.update("""
                    INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose, created_at)
                    VALUES (?, ?, ?, 'video/mp4', ?, 'v.mp4', 'PRIVATE', ?, 'COURSE_VIDEO', now() - make_interval(hours => ?))""",
                    asset, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + asset, size == null ? declared : size,
                    "READY".equals(status) ? "READY" : "PENDING", hoursAgo);
            jdbc.update("""
                    INSERT INTO media_video(id, tenant_id, provider, external_id, asset_id, title, status, size_bytes, declared_size_bytes, created_at)
                    VALUES (?, ?, 'S3', ?, ?, 'V', ?, ?, ?, now() - make_interval(hours => ?))""",
                    UUID.randomUUID(), t.tenantId(), asset.toString(), asset, status, size, declared, hoursAgo);
        });
    }

    @Test
    void oneVideoQuotaForS3AndBunnyWhileVideoAssetsNeverCountAsFiles() {
        video("READY", 300L, 999L);               // Bunny listo: real
        s3Video("READY", 400, 400L, 0);           // S3 listo: real
        s3Video("CREATED", 100, null, 1);         // S3 subiendo: declarado
        s3Video("CREATED", 5_000, null, 25);      // S3 abandonado (> 24 h): no cuenta
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.videoBytesUsed").isEqualTo(800);
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);
    }

    @Test
    void pendingVideoAssetsDoNotBlockFileUploads() {
        setQuota(1_000L, null);
        s3Video("CREATED", 900, null, 0);
        assertThat(requestTicket(teacher, "a.pdf", "application/pdf", 500)).hasStatus(201);
    }

    @Test
    void onS3TheMaxPerVideoIsCappedAtTheTechnicalCeiling() {
        setVideoQuota(null, 5_368_709_120L);
        var r = api.get(teacher, quota());
        assertThat(r).bodyJson().extractingPath("$.maxVideoBytes").isEqualTo(1_073_741_824);
        assertThat(r).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");
        setBunnyEnabled(true);                    // con permiso pero sin Bunny configurado sigue siendo S3
        assertThat(api.get(teacher, quota())).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");
    }
```

En `PlatformQuotaControllerTest.java`, valores de fábrica nuevos: líneas con `53_687_091_200L` → `21_474_836_480L` y `5_368_709_120L` del **vídeo** → `1_073_741_824L` (en `videoQuotasAreManagedLikeFileQuotasAndApplyToUploads` la de `$.maxVideoBytes` de los valores por defecto, y en `tenantPutReplacesAllFourQuotasSoAbsentFieldsClearTheOverride` las de `effectiveVideoBytesLimit`/`effectiveMaxVideoBytes`). No toques las de archivos (`effectiveFileBytesLimit` sigue en `5_368_709_120L`).

- [ ] **Step 3: Ver fallar**

Run: `cd backend && ./mvnw -q -Dtest='MaterialVideoQuotaTest,PlatformQuotaControllerTest' test`
Expected: FAIL — `expected: 21474836480L but was: 53687091200L`, `$.videoProvider` no existe, `maxVideoBytes` 5368709120. (`oneVideoQuotaForS3AndBunnyWhileVideoAssetsNeverCountAsFiles` y `pendingVideoAssetsDoNotBlockFileUploads` son pruebas de regresión del nivel HTTP: ya pasan porque las Tasks 2 y 3 separaron el propósito y combinaron el uso; para verlas fallar una vez, cambia temporalmente `videos.videoBytesInUse()` por `0L` en `current()` y `COURSE_MATERIAL` por `COURSE_VIDEO` en `checkFileUpload`, y deshazlo.)

- [ ] **Step 4: Implementar**

`material/QuotaView.java`:

```java
package cloud.aulasvirtuales.lms.material;

import cloud.aulasvirtuales.lms.media.MediaProvider;

/**
 * Uso y límites efectivos de la institución (bytes): archivos (R2) y vídeo (una sola cuota para S3 y Bunny). {@code videoProvider} es
 * el destino de los vídeos nuevos; con S3, {@code maxVideoBytes} ya está acotado por el tope técnico de un PUT (1 GiB por defecto).
 */
public record QuotaView(long fileBytesUsed, long fileBytesLimit, long maxFileBytes,
                        long videoBytesUsed, long videoBytesLimit, long maxVideoBytes, MediaProvider videoProvider) { }
```

`QuotaService.java`:
- constantes:
  ```java
      public static final long BUILTIN_VIDEO_BYTES_LIMIT = 21_474_836_480L; // 20 GiB de vídeo por institución (S3 + Bunny, ADR-0028)
      public static final long BUILTIN_MAX_VIDEO_BYTES = 1_073_741_824L;    // 1 GiB por vídeo
  ```
- `current()` (sustituye solo las líneas de vídeo y el `return`):
  ```java
          MediaProvider destination = videoDestination();
          long videoLimit = o.map(TenantQuota::getVideoBytesLimit).orElse(d.videoBytesLimit());
          long videoMax = o.map(TenantQuota::getMaxVideoBytes).orElse(d.maxVideoBytes());
          // En S3 un vídeo es un único PUT: nunca más que su tope técnico. Bunny (TUS) admite lo configurado.
          if (destination == MediaProvider.S3) videoMax = Math.min(videoMax, assets.maxUploadBytes(AssetPurpose.COURSE_VIDEO));
          return new QuotaView(assets.readyBytes(AssetPurpose.COURSE_MATERIAL), limit, max,
                  videos.videoBytesInUse(), videoLimit, videoMax, destination);
  ```
- nuevos métodos (junto a `maxVideoBytes()`):
  ```java
      /** ¿Tiene la institución actual permiso de Bunny? (ADR-0028; falso si no hay fila de cuota). */
      public boolean bunnyEnabled() {
          return override().map(TenantQuota::isBunnyEnabled).orElse(false);
      }

      public boolean bunnyConfigured() { return videos.bunnyConfigured(); }

      /** Destino de los vídeos nuevos: Bunny solo con permiso Y Bunny configurado (biblioteca + clave API); si no, S3. */
      public MediaProvider videoDestination() {
          return bunnyEnabled() && videos.bunnyConfigured() ? MediaProvider.BUNNY : MediaProvider.S3;
      }

      /** Solo la API de plataforma. No toca los cuatro límites (el PUT de cuotas tampoco toca este permiso). */
      @Transactional
      public TenantQuota setBunnyEnabled(boolean enabled) {
          UUID tenantId = TenantContext.require();
          TenantQuota q = quotas.findById(tenantId).orElseGet(() -> new TenantQuota(tenantId));
          q.setBunnyEnabled(enabled);
          return quotas.save(q);
      }

      /**
       * Al completar una subida de vídeo a S3, ya READY con su tamaño real y tras {@link #lockInstitution()}: si el uso supera el límite
       * (p. ej. se bajó la cuota mientras subía), QUOTA_EXCEEDED. {@code noRollbackFor}: quien completa borra el ítem y confirma.
       */
      @Transactional(readOnly = true, noRollbackFor = DomainException.class)
      public void checkVideoAfterUpload() {
          QuotaView q = current();
          if (q.videoBytesUsed() > q.videoBytesLimit()) throw exceededVideo(q);
      }
  ```
- import `cloud.aulasvirtuales.lms.media.MediaProvider`. Actualiza el Javadoc de la clase: «uso de vídeo = S3 + Bunny ({@link Videos#videoBytesInUse()})».

`ErrorCode.java` — tras `MEDIA_PROVIDER_ERROR`:

```java
    VIDEO_FORMAT_UNSUPPORTED(HttpStatus.UNPROCESSABLE_CONTENT, "error.media.video-format"),
```

`messages.properties` (tras `error.media.library-in-use`):

```properties
error.media.video-format=Este formato de vídeo ({0}) no se puede subir. Usa MP4 (H.264 y AAC) o WebM, o pide al administrador de la plataforma que active Bunny Stream para tu institución.
```

`messages_en.properties`:

```properties
error.media.video-format=This video format ({0}) cannot be uploaded. Use MP4 (H.264 and AAC) or WebM, or ask the platform administrator to enable Bunny Stream for your institution.
```

- [ ] **Step 5: Ver pasar y suite**

Run: `cd backend && ./mvnw -q -Dtest='MaterialVideoQuotaTest,PlatformQuotaControllerTest,MessageBundlesTest,VideoUploadFlowTest' test` → PASS.
Run: `cd backend && ./mvnw -q verify` → `BUILD SUCCESS`.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material/QuotaView.java backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/QuotaService.java \
  backend/src/main/java/cloud/aulasvirtuales/lms/shared/error/ErrorCode.java backend/src/main/resources/messages.properties backend/src/main/resources/messages_en.properties \
  backend/src/test/java/cloud/aulasvirtuales/lms/material/internal
git commit -F - <<'EOF'
feat(backend): una cuota de vídeo con destino S3 o Bunny, tope de 1 GiB en S3 y valores de fábrica 20 GiB / 1 GiB

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 5: Destino, ticket S3 y «completar»

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialViews.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoUploadFlowTest.java` (nuevo), `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoDestinationFlowTest.java` (nuevo), `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoUploadFlowTest.java`, `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialFlowSupport.java`

**Interfaces:**
- Consumes: `QuotaService#videoDestination/checkVideoUpload/lockInstitution/checkVideoAfterUpload` (Task 4); `Videos#registerS3/markS3Ready` (Task 3); `Assets#requestUpload/complete/find` (Task 2).
- Produces:
  - `MaterialViews.VideoUploadTicket(String provider, UUID itemId, String videoId, String libraryId, String endpoint, String signature, Long expire, String collectionId, UUID assetId, String uploadUrl, Map<String,String> headers, Instant expiresAt)` con fábricas `of(UUID itemId, TusUpload t)` (provider `"BUNNY"`) y `s3(UUID itemId, UploadTicket u)` (provider `"S3"`).
  - `MaterialService#createVideoUpload(UUID courseId, UUID sectionId, String title, String filename, long sizeBytes, String contentType)`.
  - `MaterialService#completeVideoUpload(UUID itemId): ItemView`; endpoint `POST /api/tenant/items/{itemId}/video-upload/complete`.
  - Ayudantes de prueba en `MaterialFlowSupport`: `requestS3Video(...)`, `completeVideo(...)`, `s3VideoItem(...)`.

Cambios incrementales (R-A). **Conserva** en `MaterialService`: el camino Bunny de `createVideoUpload` íntegro (comprobación de que la sección es del curso → 404, `createRemote` fuera de transacción, segunda comprobación bajo `lockedEditableSection` + `lockInstitution`, `discardRemote` si el registro falla), `requireAttachableAsset` (los assets `COURSE_VIDEO` siguen sin poder adjuntarse como `FILE`: lo impide su propósito), `discardUnattached`, `titleFromFilename` existente (no lo dupliques), `renewVideoUpload` (para un vídeo S3 `signUpload` responde 404, correcto), `onVideoStatusChanged` con `afterCommit` (R-C) — «Publicar cuando esté listo» funcionará también con S3 porque `markS3Ready` emite el evento.

- [ ] **Step 1: Ayudantes de prueba**

En `MaterialFlowSupport.java` añade:

```java
    MvcTestResult requestS3Video(String token, String sectionId, String filename, String contentType, long size) {
        return api.post(token, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"%s\",\"sizeBytes\":%d,\"contentType\":\"%s\"}".formatted(sectionId, filename, size, contentType));
    }

    MvcTestResult completeVideo(String token, String itemId) {
        return api.post(token, "/api/tenant/items/" + itemId + "/video-upload/complete", "{}");
    }

    /** Vídeo por el camino S3 como lo sube el navegador: ticket → PUT (en memoria) → completar. Devuelve el id del ítem. */
    String s3VideoItem(String sectionId, String filename, byte[] bytes) {
        var r = requestS3Video(teacher, sectionId, filename, "video/mp4", bytes.length);
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        String itemId = TenantApi.json(r, "$.itemId");
        storage.put(key(TenantApi.<String>json(r, "$.assetId")), "video/mp4", bytes);
        assertThat(completeVideo(teacher, itemId)).hasStatusOk();
        return itemId;
    }
```

(Si `TenantApi.json` no admite el testigo de tipo explícito, usa `String assetId = TenantApi.json(r, "$.assetId");` en una línea aparte.)

- [ ] **Step 2: Pruebas que fallan**

Crea `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoUploadFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Sin permiso de Bunny (por defecto) los vídeos van directos a S3: ticket, PUT del navegador y «completar» con HEAD (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class S3VideoUploadFlowTest extends MaterialFlowSupport {

    @Test
    void withoutPermissionAVideoGoesStraightToS3AndIsReadyWhenCompleted() {
        String s = section("Vídeos");
        var r = requestS3Video(teacher, s, "Clase_1.mp4", "video/mp4", 10);
        assertThat(r).hasStatus(201);
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(r).bodyJson().extractingPath("$.videoId").isNull();
        String itemId = TenantApi.json(r, "$.itemId");
        String assetId = TenantApi.json(r, "$.assetId");
        assertThat((String) TenantApi.json(r, "$.uploadUrl")).isEqualTo("memory://put/" + key(assetId));
        assertThat(r).bodyJson().extractingPath("$.headers['Content-Type']").isEqualTo("video/mp4");
        assertThat(r).bodyJson().extractingPath("$.expiresAt").isNotNull();

        assertThat(itemTitles(teacher, s)).containsExactly("Clase 1");
        assertThat(itemVideo(itemId, "provider")).isEqualTo("S3");
        assertThat(itemVideo(itemId, "status")).isEqualTo("CREATED");
        assertThat(quota("videoBytesUsed")).isEqualTo(10);                       // reservado mientras sube

        storage.put(key(assetId), "video/mp4", new byte[10]);
        var done = completeVideo(teacher, itemId);
        assertThat(done).hasStatusOk().bodyJson().extractingPath("$.video.status").isEqualTo("READY");
        assertThat(done).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");
        assertThat(completeVideo(teacher, itemId)).hasStatusOk();               // doble clic: idempotente
        assertThat(quota("videoBytesUsed")).isEqualTo(10);
        assertThat(quota("fileBytesUsed")).isEqualTo(0);
    }

    @Test
    void onlyMp4AndWebmAreAcceptedOnTheS3Path() {
        String s = section("Vídeos");
        var mov = requestS3Video(teacher, s, "clase.mov", "video/quicktime", 10);
        assertThat(mov).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_FORMAT_UNSUPPORTED");
        assertThat(mov).bodyJson().extractingPath("$.detail").asString().contains("video/quicktime").contains("MP4");
        assertThat(requestS3Video(teacher, s, "clase.mkv", "video/x-matroska", 10)).hasStatus(422);
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(requestS3Video(teacher, s, "clase.webm", "video/webm", 10)).hasStatus(201);
        assertThat(requestS3Video(teacher, s, "CLASE.MP4", "VIDEO/MP4", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.headers['Content-Type']").isEqualTo("video/mp4");
    }

    @Test
    void completingChecksTheRealObject() {
        String s = section("Vídeos");
        var r1 = requestS3Video(teacher, s, "sin-objeto.mp4", "video/mp4", 10);
        String i1 = TenantApi.json(r1, "$.itemId");
        String a1 = TenantApi.json(r1, "$.assetId");
        assertThat(completeVideo(teacher, i1)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(itemVideo(i1, "status")).isEqualTo("CREATED");
        storage.put(key(a1), "video/mp4", new byte[10]);
        assertThat(completeVideo(teacher, i1)).hasStatusOk();                   // reintento con el objeto ya subido

        var r2 = requestS3Video(teacher, s, "corto.mp4", "video/mp4", 10);
        String a2 = TenantApi.json(r2, "$.assetId");
        storage.put(key(a2), "video/mp4", new byte[7]);
        assertThat(completeVideo(teacher, TenantApi.json(r2, "$.itemId"))).hasStatus(422);
        assertThat(storage.exists(key(a2))).isFalse();                           // lo que no encaja se borra

        var r3 = requestS3Video(teacher, s, "tipo.mp4", "video/mp4", 10);
        String a3 = TenantApi.json(r3, "$.assetId");
        storage.put(key(a3), "video/webm", new byte[10]);
        assertThat(completeVideo(teacher, TenantApi.json(r3, "$.itemId"))).hasStatus(422);

        var r4 = requestS3Video(teacher, s, "sin-tipo.mp4", "video/mp4", 10);
        String a4 = TenantApi.json(r4, "$.assetId");
        storage.put(key(a4), null, new byte[10]);
        assertThat(completeVideo(teacher, TenantApi.json(r4, "$.itemId"))).hasStatus(422);
    }

    @Test
    void onlyEditorsCompleteAndOnlyS3VideoItemsOfTheirInstitution() {
        String s = section("Vídeos");
        var r = requestS3Video(teacher, s, "clase.mp4", "video/mp4", 10);
        String itemId = TenantApi.json(r, "$.itemId");
        storage.put(key(TenantApi.json(r, "$.assetId")), "video/mp4", new byte[10]);
        assertThat(completeVideo(student, itemId)).hasStatus(403);
        assertThat(completeVideo(teacher, link(s, "Enlace", "https://example.org"))).hasStatus(404);
        assertThat(completeVideo(teacher, youtube(s, "https://youtu.be/dQw4w9WgXcQ"))).hasStatus(404);
        TestFixtures.ProvisionedTenant other = fixtures.provision("s3x");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/items/" + itemId + "/video-upload/complete", "{}")).hasStatus(404);
        assertThat(itemVideo(itemId, "status")).isEqualTo("CREATED");
    }

    @Test
    void sizeAndQuotaAreCheckedAtTheTicketAndAgainOnComplete() {
        String s = section("Vídeos");
        var big = requestS3Video(teacher, s, "enorme.mp4", "video/mp4", 1_073_741_825L);
        assertThat(big).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(big).bodyJson().extractingPath("$.maxBytes").isEqualTo(1_073_741_824);
        assertThat(big).bodyJson().extractingPath("$.quota").isEqualTo("video");

        setVideoQuota(1_000L, null);
        var first = requestS3Video(teacher, s, "a.mp4", "video/mp4", 600);
        assertThat(first).hasStatus(201);
        var second = requestS3Video(teacher, s, "b.mp4", "video/mp4", 600);
        assertThat(second).hasStatus(409).bodyJson().extractingPath("$.quota").isEqualTo("video");

        String itemId = TenantApi.json(first, "$.itemId");
        String assetId = TenantApi.json(first, "$.assetId");
        storage.put(key(assetId), "video/mp4", new byte[600]);
        setVideoQuota(500L, null);                                               // la cuota baja mientras subía
        assertThat(completeVideo(teacher, itemId)).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(itemTitles(teacher, s)).isEmpty();
        assertThat(storage.exists(key(assetId))).isFalse();
        assertThat(quota("videoBytesUsed")).isEqualTo(0);
    }

    @Test
    void concurrentS3TicketsNeverExceedTheVideoQuota() throws Exception {
        setVideoQuota(1_000L, null);
        String s = section("Vídeos");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) {
                int n = i;
                results.add(pool.submit(() -> requestS3Video(teacher, s, "v" + n + ".mp4", "video/mp4", 600).getResponse().getStatus()));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) statuses.add(f.get(60, TimeUnit.SECONDS));
            assertThat(statuses).filteredOn(st -> st == 201).hasSize(1);
            assertThat(statuses).filteredOn(st -> st == 409).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(quota("videoBytesUsed")).isEqualTo(600);
    }
}
```

Crea `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoDestinationFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** El backend decide el destino: Bunny solo con permiso Y Bunny configurado; en cualquier otro caso S3 (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoDestinationFlowTest extends VideoFlowSupport {

    @Test
    void withPermissionAndBunnyConfiguredVideosGoToBunny() {
        var r = requestVideoUpload(teacher, section("Vídeos"), "clase.mp4", 10);
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("BUNNY");
        assertThat(r).bodyJson().extractingPath("$.uploadUrl").isNull();
        assertThat(bunny.count("POST", "/videos")).isEqualTo(1);
        assertThat(quota("videoProvider")).isEqualTo("BUNNY");
    }

    @Test
    void withoutPermissionVideosGoToS3EvenWithBunnyConfigured() {
        setBunnyEnabled(false);
        assertThat(requestVideoUpload(teacher, section("Vídeos"), "clase.mp4", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(bunny.count("POST", "/videos")).isZero();
        assertThat(quota("videoProvider")).isEqualTo("S3");
    }

    @Test
    void permissionWithoutBunnyConfiguredFallsBackToS3() {
        BunnyTestSettings.clear(settings, rootId);
        String s = section("Vídeos");
        assertThat(requestVideoUpload(teacher, s, "clase.mp4", 10)).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(itemTitles(teacher, s)).containsExactly("clase");
        assertThat(bunny.count("POST", "/videos")).isZero();
    }

    @Test
    void otherFormatsAreAcceptedOnBunnyButNotOnS3() {
        String s = section("Vídeos");
        assertThat(requestS3Video(teacher, s, "clase.mov", "video/quicktime", 10)).hasStatus(201)
                .bodyJson().extractingPath("$.provider").isEqualTo("BUNNY");
        setBunnyEnabled(false);
        assertThat(requestS3Video(teacher, s, "clase.mov", "video/quicktime", 10)).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VIDEO_FORMAT_UNSUPPORTED");
    }

    @Test
    void theMaxPerVideoCanBeRaisedForBunnyButIsCappedOnS3() {
        setVideoQuota(null, 5_368_709_120L);
        assertThat(quota("maxVideoBytes")).isEqualTo(5_368_709_120L);
        setBunnyEnabled(false);
        assertThat(quota("maxVideoBytes")).isEqualTo(1_073_741_824);
    }

    @Test
    void turningThePermissionOffSendsNewVideosToS3AndKeepsTheBunnyOnes() {
        String s = section("Vídeos");
        String bunnyItem = videoItem(s, "bunny.mp4", 10);
        setBunnyEnabled(false);
        assertThat(requestVideoUpload(teacher, s, "s3.mp4", 10)).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(itemVideo(bunnyItem, "provider")).isEqualTo("BUNNY");
        assertThat(guidOf(bunnyItem)).isNotBlank();
    }
}
```

En `VideoUploadFlowTest.java`:
- sustituye `withoutBunnyTeachersGetAClearConflictAndNothingIsCreated` por (cambio de comportamiento pedido, ADR-0028):
  ```java
      @Test
      void withoutBunnyConfiguredVideosFallBackToS3AndNothingGoesToBunny() {
          BunnyTestSettings.clear(settings, rootId);
          String s = section("Vídeos");
          assertThat(requestVideoUpload(teacher, s, "clase.mp4", 1_000)).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
          assertThat(bunny.count("POST", "/videos")).isZero();
      }
  ```
- en `createsADraftVideoItemReservesQuotaAndSignsTheTusUpload` añade tras `hasStatus(201)`: `assertThat(r).bodyJson().extractingPath("$.provider").isEqualTo("BUNNY");`.

- [ ] **Step 3: Ver fallar**

Run: `cd backend && ./mvnw -q -Dtest='S3VideoUploadFlowTest,VideoDestinationFlowTest,VideoUploadFlowTest' test`
Expected: FAIL — `$.provider` no existe, `MEDIA_NOT_CONFIGURED` 409 en lugar de 201, `…/video-upload/complete` 404 (ruta inexistente), `.mov` 201 sin permiso.

- [ ] **Step 4: Implementar**

`MaterialViews.java` — sustituye el record `VideoUploadTicket` (añade imports `cloud.aulasvirtuales.lms.storage.UploadTicket` y `java.util.Map`):

```java
    /**
     * Respuesta de POST …/video-uploads (contrato con el frontend), discriminada por {@code provider}. BUNNY: {@code videoId} es el GUID de
     * Bunny (cabecera TUS VideoId) y {@code expire} está en segundos. S3: PUT prefirmado ({@code uploadUrl} + {@code headers}) hasta
     * {@code expiresAt}, y luego POST …/video-upload/complete. Los campos del otro proveedor van nulos.
     */
    public record VideoUploadTicket(String provider, UUID itemId, String videoId, String libraryId, String endpoint, String signature, Long expire,
                                    String collectionId, UUID assetId, String uploadUrl, Map<String, String> headers, Instant expiresAt) {
        public static VideoUploadTicket of(UUID itemId, TusUpload t) {
            return new VideoUploadTicket("BUNNY", itemId, t.videoId(), t.libraryId(), t.endpoint(), t.signature(), t.expire(), t.collectionId(),
                    null, null, null, null);
        }

        public static VideoUploadTicket s3(UUID itemId, UploadTicket u) {
            return new VideoUploadTicket("S3", itemId, null, null, null, null, null, null, u.assetId(), u.uploadUrl(), u.headers(), u.expiresAt());
        }
    }
```

`MaterialService.java`:
- imports: `cloud.aulasvirtuales.lms.media.MediaProvider`, `java.util.Locale`.
- constante: `/** Tipos que se suben directos a S3 (ADR-0028): los navegadores los reproducen sin codificar. */ static final Set<String> DIRECT_VIDEO_TYPES = Set.of("video/mp4", "video/webm");`
- `createVideoUpload` gana el parámetro `String contentType` (último) y su primera transacción decide el destino; el camino Bunny que sigue **no cambia**:
  ```java
      @Transactional(propagation = Propagation.NOT_SUPPORTED)
      public VideoUploadTicket createVideoUpload(UUID courseId, UUID sectionId, String title, String filename, long sizeBytes, String contentType) {
          String name = blank(title) ? titleFromFilename(filename) : truncate(title.strip());
          UUID me = userId();
          MediaProvider destination = tx.execute(st -> {
              UUID sectionCourse = sections.findCourseId(sectionId).filter(courseId::equals)
                      .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
              access.requireEdit(sectionCourse);
              MediaProvider d = quotas.videoDestination();
              if (d == MediaProvider.S3) directVideoType(contentType);
              quotas.checkVideoUpload(sizeBytes);
              return d;
          });
          if (destination == MediaProvider.S3) {
              return createS3VideoUpload(courseId, sectionId, name, filename, directVideoType(contentType), sizeBytes, me);
          }
          RemoteVideo remote = videos.createRemote(name);
          // … (resto del método Bunny tal cual: Registered, discardRemote, VideoUploadTicket.of)
      }
  ```
  (Borra solo la línea `if (!videos.bunnyConfigured()) throw new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);` del bloque inicial: `createRemote` sigue lanzando `MEDIA_NOT_CONFIGURED` si Bunny se desconfigura entre medias.)
- añade, junto al camino Bunny:
  ```java
      /**
       * Camino S3 (ADR-0028), en una transacción con el orden curso → institución (R-B): asset PENDING (COURSE_VIDEO, privado, PUT de
       * 10 min), vídeo CREATED que reserva la cuota e ítem en borrador. Ningún byte pasa por aquí.
       */
      private VideoUploadTicket createS3VideoUpload(UUID courseId, UUID sectionId, String name, String filename, String contentType,
                                                    long sizeBytes, UUID me) {
          return tx.execute(st -> {
              CourseSection s = lockedEditableSection(sectionId);
              if (!s.getCourseId().equals(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
              quotas.lockInstitution();
              quotas.checkVideoUpload(sizeBytes);
              UploadTicket upload = assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                      AssetPurpose.COURSE_VIDEO), me);
              VideoView v = videos.registerS3(upload.assetId(), name, sizeBytes, me);
              CourseItem i = items.save(CourseItem.video(UUID.randomUUID(), courseId, s.getId(), name, nextItemPosition(s.getId()), v.id(), me));
              return VideoUploadTicket.s3(i.getId(), upload);
          });
      }

      /** MP4 o WebM (en minúsculas, sin parámetros); cualquier otro tipo, 422 VIDEO_FORMAT_UNSUPPORTED con el tipo en el mensaje. */
      static String directVideoType(String contentType) {
          String t = contentType == null ? "" : contentType.trim().toLowerCase(Locale.ROOT);
          if (!DIRECT_VIDEO_TYPES.contains(t)) throw new DomainException(ErrorCode.VIDEO_FORMAT_UNSUPPORTED, t.isEmpty() ? "?" : t);
          return t;
      }

      /**
       * El navegador terminó el PUT: HEAD del objeto fuera de transacción (R-D; Assets#complete exige existencia, tamaño y tipo reales y
       * borra lo que no encaja), y después, con el curso y la institución bloqueados (R-B), vídeo READY al instante y cuota recomprobada. Si ya
       * no cabe, se borran ítem, vídeo y objeto y se responde QUOTA_EXCEEDED (como createFile). Idempotente si el vídeo ya está READY.
       */
      @Transactional(propagation = Propagation.NOT_SUPPORTED)
      public ItemView completeVideoUpload(UUID itemId) {
          VideoView pending = tx.execute(st -> {
              access.requireEdit(items.findCourseId(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
              CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO)
                      .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
              return videos.find(i.getVideoId()).filter(v -> v.provider() == MediaProvider.S3)
                      .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
          });
          if (pending.status() != VideoStatus.READY) assets.complete(pending.assetId());
          Attached result = tx.execute(st -> {
              CourseItem i = lockedEditableItem(itemId);
              quotas.lockInstitution();
              AssetView a = assets.find(pending.assetId()).filter(x -> "READY".equals(x.status()))
                      .orElseThrow(() -> new DomainException(ErrorCode.CONFLICT));
              videos.markS3Ready(pending.id(), a.sizeBytes());
              try {
                  quotas.checkVideoAfterUpload();
              } catch (DomainException e) {
                  if (e.code() != ErrorCode.QUOTA_EXCEEDED) throw e;
                  UUID sectionId = i.getSectionId();
                  removeItem(i);
                  applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
                  return new Attached(null, e);
              }
              return new Attached(views.item(i, section(i.getSectionId()), Instant.now()), null);
          });
          if (result.rejection() != null) throw result.rejection();
          return result.item();
      }
  ```
- `removeItem` — el vídeo S3 se lleva su asset (fila ya, objeto tras el commit); sustituye la línea `if (i.getVideoId() != null) videos.delete(i.getVideoId());` por:
  ```java
          if (i.getVideoId() != null) {
              UUID videoAsset = videos.find(i.getVideoId()).map(VideoView::assetId).orElse(null);
              videos.delete(i.getVideoId());                       // S3: la fila sale antes que su asset (FK NO ACTION)
              if (videoAsset != null) assets.delete(videoAsset);   // objeto de R2 tras el commit
          }
  ```

`MaterialController.java`:
- `videoUpload` pasa el tipo: `material.createVideoUpload(courseId, b.sectionId(), b.title(), b.filename(), b.sizeBytes(), b.contentType())`. Actualiza su Javadoc: «Unión discriminada por `provider` (S3 por defecto, BUNNY con permiso). Puede llevar una firma: nunca se cachea.»
- nuevo endpoint:
  ```java
      /** Camino S3: el navegador terminó el PUT; el backend comprueba el objeto real y deja el vídeo READY (ADR-0028). */
      @PostMapping("/items/{itemId}/video-upload/complete")
      public ResponseEntity<ItemView> completeVideoUpload(@PathVariable UUID itemId) {
          return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(material.completeVideoUpload(itemId));
      }
  ```

Run: `cd backend && grep -rn "createVideoUpload(" src` → Expected: solo `MaterialService` y `MaterialController`.

- [ ] **Step 5: Ver pasar**

Run: `cd backend && ./mvnw -q -Dtest='S3VideoUploadFlowTest,VideoDestinationFlowTest,VideoUploadFlowTest,MaterialFilesFlowTest,MaterialItemsFlowTest' test`
Expected: PASS.

- [ ] **Step 6: Suite y commit**

Run: `cd backend && ./mvnw -q verify` → `BUILD SUCCESS`.

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material backend/src/test/java/cloud/aulasvirtuales/lms/material/internal
git commit -F - <<'EOF'
feat(backend): vídeos directos a S3 por defecto (ticket discriminado por proveedor y completar con HEAD)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 6: Reproducción S3

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialViews.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/MaterialController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoPlaybackFlowTest.java` (nuevo), `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/VideoPlaybackFlowTest.java`

**Interfaces:**
- Consumes: `Assets#downloadUrl(UUID, boolean, Duration)` (Task 2), `VideoView#assetId` (Task 3), `s3VideoItem` (Task 5).
- Produces: `MaterialViews.PlaybackView(String type, String embedUrl, String url, Instant expiresAt)` con `iframe(PlaybackUrl)` y `file(String, Instant)`; `MaterialService#playback(UUID): PlaybackView`; `MaterialService.S3_PLAYBACK_TTL = Duration.ofHours(1)`.

Cambios incrementales (R-A). **Conserva** la regla de visibilidad de `playback` tal cual (requireView → si no edita: sección e ítem vivos o 404) y la firma de Bunny de 15 min en `MediaService`.

- [ ] **Step 1: Pruebas que fallan**

Crea `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoPlaybackFlowTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/** Vídeo S3: GET prefirmado de 1 h, en línea, con la misma regla de visibilidad que Bunny (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class S3VideoPlaybackFlowTest extends MaterialFlowSupport {

    String playback(String itemId) { return "/api/tenant/items/" + itemId + "/playback"; }

    @Test
    void studentsGetAOneHourInlineUrlOnlyForPublishedItems() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[10]);
        assertThat(api.get(student, playback(item))).hasStatus(404);
        publishSection(s);
        publishItem(item);

        var r = api.get(student, playback(item));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r).bodyJson().extractingPath("$.type").isEqualTo("file");
        assertThat(r).bodyJson().extractingPath("$.embedUrl").isNull();
        String assetId = (String) itemVideo(item, "externalId");
        assertThat((String) TenantApi.json(r, "$.url")).startsWith("memory://get/" + key(assetId) + "?disposition=inline%3B");
        long expires = Instant.parse(TenantApi.json(r, "$.expiresAt")).getEpochSecond();
        long now = Instant.now().getEpochSecond();
        assertThat(expires).isBetween(now + 3600 - 60, now + 3600 + 60);
        assertThat(api.get(outsider, playback(item))).hasStatus(403);
    }

    @Test
    void teachersPreviewDraftsAndUnfinishedUploadsAreNotReady() {
        String s = section("Vídeos");
        assertThat(api.get(teacher, playback(s3VideoItem(s, "lista.mp4", new byte[4])))).hasStatusOk();
        String pending = TenantApi.json(requestS3Video(teacher, s, "subiendo.mp4", "video/mp4", 4), "$.itemId");
        assertThat(api.get(teacher, playback(pending))).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_NOT_READY");
    }

    @Test
    void studentsNeverGetAUrlForScheduledItemsDraftSectionsOrHiddenCourses() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[4]);
        publishItem(item);                                                 // ítem publicado dentro de una sección en borrador
        assertThat(api.get(student, playback(item))).hasStatus(404);
        publishSection(s);
        assertThat(api.get(student, playback(item))).hasStatusOk();
        String future = Instant.now().plusSeconds(3600).toString();
        assertThat(api.put(teacher, "/api/tenant/items/" + item + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(future))).hasStatusOk();
        assertThat(api.get(student, playback(item))).hasStatus(404);
        assertThat(api.get(teacher, playback(item))).hasStatusOk();
    }

    @Test
    void anotherInstitutionCannotSignOurVideos() {
        String item = s3VideoItem(section("Vídeos"), "clase.mp4", new byte[4]);
        TestFixtures.ProvisionedTenant other = fixtures.provision("s3p");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, playback(item))).hasStatus(404);
    }
}
```

En `VideoPlaybackFlowTest.java`:
- en `studentsGetASignedFifteenMinuteUrlOnlyForPublishedItems` añade tras `hasStatusOk()`: `assertThat(r).bodyJson().extractingPath("$.type").isEqualTo("iframe");` y `assertThat(r).bodyJson().extractingPath("$.url").isNull();`.
- en `youTubeItemsReturnTheirNoCookieEmbedAndOtherKindsAreNotFound` añade `assertThat(r).bodyJson().extractingPath("$.type").isEqualTo("iframe");`.
- añade (Review Focus 4):
  ```java
      @Test
      void turningThePermissionOffKeepsBunnyVideosPlayable() {
          String s = section("Vídeos");
          String item = readyVideo(s);
          setBunnyEnabled(false);
          var r = api.get(teacher, playback(item));
          assertThat(r).hasStatusOk().bodyJson().extractingPath("$.type").isEqualTo("iframe");
          assertThat(EMBED.matcher(TenantApi.json(r, "$.embedUrl")).matches()).isTrue();
          assertThat(requestVideoUpload(teacher, s, "nuevo.mp4", 10)).bodyJson().extractingPath("$.provider").isEqualTo("S3");
      }
  ```

- [ ] **Step 2: Ver fallar**

Run: `cd backend && ./mvnw -q -Dtest='S3VideoPlaybackFlowTest,VideoPlaybackFlowTest' test`
Expected: FAIL — el S3 da 404 (`MediaService#playbackUrl` de un S3) y `$.type` no existe.

- [ ] **Step 3: Implementar**

`MaterialViews.java` — añade (import `cloud.aulasvirtuales.lms.media.PlaybackUrl`):

```java
    /**
     * Reproducción: {@code iframe} (Bunny firmado 15 min y YouTube, en {@code embedUrl}) o {@code file} (S3: GET prefirmado de 1 h en
     * {@code url}, para un {@code <video>} nativo). {@code embedUrl} se conserva para los clientes anteriores.
     */
    public record PlaybackView(String type, String embedUrl, String url, Instant expiresAt) {
        public static PlaybackView iframe(PlaybackUrl p) { return new PlaybackView("iframe", p.embedUrl(), null, p.expiresAt()); }
        public static PlaybackView file(String url, Instant expiresAt) { return new PlaybackView("file", null, url, expiresAt); }
    }
```

`MaterialService.java` — constante `/** Una clase dura más de 10 min: la URL del vídeo S3 vale 1 h y el reproductor pide otra si caduca. */ static final Duration S3_PLAYBACK_TTL = Duration.ofHours(1);` y `playback`:

```java
    /** Exige sesión y acceso efectivo; a quien no edita solo se le firma si sección e ítem están vivos (si no, 404). */
    @Transactional(readOnly = true)
    public PlaybackView playback(UUID itemId) {
        CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        CourseView c = access.requireView(i.getCourseId());
        if (!access.canEdit(c)) {
            Instant now = Instant.now();
            if (!section(i.getSectionId()).liveAt(now) || !i.liveAt(now)) throw new DomainException(ErrorCode.NOT_FOUND);
        }
        VideoView v = videos.find(i.getVideoId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (v.provider() == MediaProvider.S3) {
            if (v.status() != VideoStatus.READY || v.assetId() == null) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
            Instant expiresAt = Instant.now().plus(S3_PLAYBACK_TTL).truncatedTo(ChronoUnit.SECONDS);
            return PlaybackView.file(assets.downloadUrl(v.assetId(), true, S3_PLAYBACK_TTL), expiresAt);
        }
        return PlaybackView.iframe(videos.playbackUrl(i.getVideoId()));
    }
```

(imports `java.time.temporal.ChronoUnit` y `MaterialViews.PlaybackView`; el import de `PlaybackUrl` en `MaterialService` queda sin uso: quítalo.)

`MaterialController.java` — `playback` devuelve `ResponseEntity<PlaybackView>` (import `MaterialViews.PlaybackView`; quita el de `PlaybackUrl`); Javadoc: «URL firmada (Bunny 15 min, S3 1 h): nunca se cachea».

- [ ] **Step 4: Ver pasar, suite y commit**

Run: `cd backend && ./mvnw -q -Dtest='S3VideoPlaybackFlowTest,VideoPlaybackFlowTest' test` → PASS.
Run: `cd backend && ./mvnw -q verify` → `BUILD SUCCESS`.

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material backend/src/test/java/cloud/aulasvirtuales/lms/material/internal
git commit -F - <<'EOF'
feat(backend): reproducción de vídeos S3 con URL prefirmada de 1 hora y tipo iframe/file

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 7: Borrado, limpieza y respaldo

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoCleanupTest.java` (nuevo), `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/MaterialBackupTest.java`

**Interfaces:**
- Consumes: `Videos#staleS3Uploads` (Task 3), `removeItem` con asset (Task 5), `Assets#deleteStalePending` sin `COURSE_VIDEO` (Task 2).
- Produces: `MaterialService.CleanupResult(int staleVideos, int pendingAssets, int orphanAssets, int staleS3Videos)`.

Cambios incrementales (R-A). **Conserva** en `cleanup`: la relectura en Bunny **fuera** de transacción (`confirmAbandoned`), la fase Bunny saltada sin Bunny configurado (M-4), el bloqueo `pg_try_advisory_xact_lock('material-cleanup:' …)`, `removeAbandonedVideos` con cursos bloqueados antes de cargar ítems (R-B) y `DELETE` condicional, y el barrido de huérfanos `COURSE_MATERIAL`.

- [ ] **Step 1: Pruebas que fallan**

Crea `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/S3VideoCleanupTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/** Borrado y limpieza de vídeos S3: nada queda en R2 ni en la cuota, y el barrido de huérfanos nunca toca un vídeo (ADR-0028). */
@Import(MaterialFlowSupport.MemoryStorage.class)
class S3VideoCleanupTest extends MaterialFlowSupport {

    @Autowired MaterialJobs jobs;

    MaterialService.CleanupResult cleanup() { return TenantContext.runAs(t.tenantId(), () -> jobs.cleanup()); }

    void age(String sql, Object id) { tenantSql(jdbc -> jdbc.update(sql, id)); }

    int rows(String sql, Object id) {
        int[] n = {0};
        tenantSql(jdbc -> n[0] = jdbc.queryForObject(sql, Integer.class, id));
        return n[0];
    }

    @Test
    void abandonedS3UploadsAreRemovedAfter24HoursWithTheirItemAssetAndObject() {
        String s = section("Vídeos");
        var old = requestS3Video(teacher, s, "abandonado.mp4", "video/mp4", 10);
        String asset = TenantApi.json(old, "$.assetId");
        storage.put(key(asset), "video/mp4", new byte[10]);                   // el PUT llegó, «completar» nunca
        requestS3Video(teacher, s, "reciente.mp4", "video/mp4", 10);
        age("UPDATE media_video SET created_at = now() - interval '25 hours' WHERE asset_id = ?::uuid", asset);
        age("UPDATE asset SET created_at = now() - interval '25 hours' WHERE id = ?::uuid", asset);

        MaterialService.CleanupResult r = cleanup();
        assertThat(r.staleS3Videos()).isEqualTo(1);
        assertThat(r.pendingAssets()).isZero();                               // el asset del vídeo lo borra su propia fase
        assertThat(itemTitles(teacher, s)).containsExactly("reciente");
        assertThat(storage.exists(key(asset))).isFalse();
        assertThat(rows("SELECT count(*) FROM asset WHERE id = ?::uuid", asset)).isZero();
        assertThat(rows("SELECT count(*) FROM media_video WHERE asset_id = ?::uuid", asset)).isZero();
        assertThat(quota("videoBytesUsed")).isEqualTo(10);
    }

    @Test
    void stalePendingSweepSkipsVideoAssetsSoTheForeignKeyNeverBreaksTheCleanup() {
        String s = section("Vídeos");
        var r = requestS3Video(teacher, s, "carrera.mp4", "video/mp4", 10);
        String asset = TenantApi.json(r, "$.assetId");
        age("UPDATE asset SET created_at = now() - interval '25 hours' WHERE id = ?::uuid", asset);   // asset viejo, vídeo aún no
        MaterialService.CleanupResult res = cleanup();
        assertThat(res.pendingAssets()).isZero();
        assertThat(res.staleS3Videos()).isZero();
        assertThat(itemTitles(teacher, s)).containsExactly("carrera");
    }

    @Test
    void completedS3VideosAreNeverSweptAsOrphansOrAbandoned() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[10]);
        String asset = (String) itemVideo(item, "externalId");
        age("UPDATE asset SET completed_at = now() - interval '30 days', created_at = now() - interval '30 days' WHERE id = ?::uuid", asset);
        age("UPDATE media_video SET created_at = now() - interval '30 days' WHERE asset_id = ?::uuid", asset);
        MaterialService.CleanupResult r = cleanup();
        assertThat(r.orphanAssets()).isZero();
        assertThat(r.staleS3Videos()).isZero();
        assertThat(storage.exists(key(asset))).isTrue();
        assertThat(api.get(teacher, "/api/tenant/items/" + item + "/playback")).hasStatusOk();
    }

    @Test
    void deletingAnS3VideoItemOrItsSectionDeletesTheVideoTheAssetAndTheObject() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[10]);
        String asset = (String) itemVideo(item, "externalId");
        assertThat(api.delete(teacher, "/api/tenant/items/" + item)).hasStatus(204);
        assertThat(storage.exists(key(asset))).isFalse();
        assertThat(rows("SELECT count(*) FROM asset WHERE id = ?::uuid", asset)).isZero();
        assertThat(rows("SELECT count(*) FROM media_video WHERE asset_id = ?::uuid", asset)).isZero();
        assertThat(quota("videoBytesUsed")).isEqualTo(0);

        String other = section("Otra");
        String inSection = s3VideoItem(other, "otra.mp4", new byte[5]);
        String otherAsset = (String) itemVideo(inSection, "externalId");
        assertThat(api.delete(teacher, "/api/tenant/sections/" + other)).hasStatus(204);
        assertThat(storage.exists(key(otherAsset))).isFalse();
    }
}
```

En `MaterialBackupTest.java` añade:

```java
    @Test
    void restoringABackupBringsBackS3VideosWithTheirObjectButNotTheBunnyPermission() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[]{1, 2, 3, 4, 5});
        String assetId = (String) itemVideo(item, "externalId");
        setBunnyEnabled(true);                                                         // tenant_quota queda fuera del respaldo

        var job = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
        assertThat(job).hasStatus(202).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        String backupId = TenantApi.json(job, "$.id");
        assertThat(api.get(admin, "/api/tenant/backups/" + backupId)).bodyJson().extractingPath("$.stats.media_video").isEqualTo(1);

        assertThat(api.delete(teacher, "/api/tenant/sections/" + s)).hasStatus(204);
        assertThat(storage.exists(key(assetId))).isFalse();
        setBunnyEnabled(false);

        assertThat(api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()))).hasStatus(202);
        String teacherAgain = api.login("profe", "ClaveUser123");
        assertThat(itemTitles(teacherAgain, s)).containsExactly("clase");
        assertThat(storage.exists(key(assetId))).isTrue();
        assertThat(api.get(teacherAgain, "/api/tenant/items/" + item + "/playback")).hasStatusOk().bodyJson().extractingPath("$.type").isEqualTo("file");
        tenantSql(jdbc -> {
            assertThat(jdbc.queryForObject("SELECT asset_id::text FROM media_video WHERE provider = 'S3'", String.class)).isEqualTo(assetId);
            assertThat(jdbc.queryForObject("SELECT bunny_enabled FROM tenant_quota", Boolean.class)).isFalse();
        });
    }
```

- [ ] **Step 2: Ver fallar**

Run: `cd backend && ./mvnw -q -Dtest='S3VideoCleanupTest,MaterialBackupTest' test`
Expected: FAIL de compilación (`staleS3Videos()` no existe); tras añadir solo el componente vacío, `abandonedS3Uploads…` falla con `staleS3Videos 0` y el ítem «abandonado» sigue.

- [ ] **Step 3: Implementar**

`MaterialService.java`:
- `public record CleanupResult(int staleVideos, int pendingAssets, int orphanAssets, int staleS3Videos) { }` y los dos `new CleanupResult(...)` de `cleanup` con el cuarto valor (`0` en la rama sin bloqueo).
- en la transacción de `cleanup`, tras `removeAbandonedVideos` y **antes** de `assets.deleteStalePending`:
  ```java
              Instant orphanBefore = now.minus(orphanAge);
              int staleS3 = removeStaleS3Uploads(orphanBefore);           // antes que el barrido de PENDING (FK NO ACTION)
              int pending = assets.deleteStalePending(orphanBefore);
  ```
  (mueve la declaración existente de `orphanBefore` aquí) y devuelve `new CleanupResult(staleVideos, pending, orphans, staleS3)`.
- añade:
  ```java
      /**
       * Subidas a S3 nunca completadas ({@code orphanAge}, 24 h): ítem, vídeo, asset PENDING y objeto (tras el commit). R-B: cursos
       * bloqueados (ordenados) antes de cargar ítems; se relee el estado bajo el bloqueo y lo completado entretanto se conserva.
       */
      private int removeStaleS3Uploads(Instant before) {
          List<UUID> stale = videos.staleS3Uploads(before);
          if (stale.isEmpty()) return 0;
          items.findCourseIdsByVideoIdIn(stale).forEach(this::lockCourse);
          int removed = 0;
          for (UUID videoId : stale) {
              VideoView v = videos.find(videoId).filter(x -> x.status() == VideoStatus.CREATED).orElse(null);
              if (v == null) continue;
              List<CourseItem> its = items.findByVideoId(videoId);
              for (CourseItem i : its) {
                  UUID sectionId = i.getSectionId();
                  removeItem(i);                                         // vídeo y asset incluidos
                  applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
              }
              if (its.isEmpty()) {
                  videos.delete(videoId);
                  if (v.assetId() != null) assets.delete(v.assetId());
              }
              removed++;
          }
          return removed;
      }
  ```
- actualiza el Javadoc de `cleanup` con la viñeta: «vídeos S3 que siguen CREATED {@code orphanAge} después de crearse (subida nunca completada), con su ítem, su asset y su objeto; el barrido de PENDING ya no toca COURSE_VIDEO».

- [ ] **Step 4: Ver pasar, suite y commit**

Run: `cd backend && ./mvnw -q -Dtest='S3VideoCleanupTest,MaterialBackupTest,MaterialCleanupTest,BackupFlowTest' test` → PASS.
Run: `cd backend && ./mvnw -q verify` → `BUILD SUCCESS`.

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/MaterialService.java backend/src/test/java/cloud/aulasvirtuales/lms/material/internal
git commit -F - <<'EOF'
feat(backend): borrado y limpieza de vídeos S3 (objeto incluido) y respaldo con asset_id

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 8: Interruptor de Bunny del superadmin (backend) y compuerta del backend

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformQuotaController.java`, `backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web/QuotaDtos.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformVideoProviderControllerTest.java` (nuevo)

**Interfaces:**
- Consumes: `QuotaService#bunnyEnabled/bunnyConfigured/videoDestination/setBunnyEnabled` (Task 4).
- Produces: `GET|PUT /api/platform/tenants/{tenantId}/video-provider`; `QuotaDtos.VideoProviderUpdate(@NotNull Boolean bunnyEnabled)`, `QuotaDtos.VideoProviderDto(UUID tenantId, boolean bunnyEnabled, boolean bunnyConfigured, MediaProvider videoProvider)`; auditoría `material.video_provider.update`.

Cambios incrementales (R-A). **Conserva** en `PlatformQuotaController`: el `PUT …/quota` que reemplaza los cuatro valores (M10), `requireTenant`, `@ConditionalOnProperty(app.platform.admin-api-enabled)` y `@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")`.

- [ ] **Step 1: Prueba que falla**

Crea `backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformVideoProviderControllerTest.java`:

```java
package cloud.aulasvirtuales.lms.material.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeBunny;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Permiso de Bunny por institución: solo el superadmin, endpoint propio y auditado (ADR-0028). */
class PlatformVideoProviderControllerTest extends AbstractIntegrationTest {

    static final String HOST = "aulasvirtuales.cloud";

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired TestFixtures fixtures;

    String root;
    UUID rootId;
    TestFixtures.ProvisionedTenant t;
    String uri;

    @BeforeEach
    void login() throws Exception {
        root = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", HOST).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(),
                "$.accessToken");
        rootId = JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'").query(UUID.class).single();
        t = fixtures.provision("pvp");
        uri = "/api/platform/tenants/" + t.tenantId() + "/video-provider";
    }

    @AfterEach
    void clearBunny() { BunnyTestSettings.clear(settings, rootId); }

    MvcTestResult get(String u) { return mvc.get().uri(u).header("Host", HOST).header("Authorization", "Bearer " + root).exchange(); }

    MvcTestResult put(String u, String json) {
        return mvc.put().uri(u).header("Host", HOST).header("Authorization", "Bearer " + root).contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void onlyPlatformAdminsChangeTheVideoProvider() {
        assertThat(mvc.get().uri(uri).header("Host", HOST)).hasStatus(401);
        assertThat(mvc.put().uri(uri).header("Host", HOST).contentType(MediaType.APPLICATION_JSON).content("{\"bunnyEnabled\":true}")).hasStatus(401);
        TenantApi api = new TenantApi(mvc, t.host());
        String tenantAdmin = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(tenantAdmin, uri)).hasStatus(403);
        assertThat(api.put(tenantAdmin, uri, "{\"bunnyEnabled\":true}")).hasStatus(403);
    }

    @Test
    void bunnyIsOffByDefaultAndTheSwitchIsAudited() {
        var r = get(uri);
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.bunnyEnabled").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.bunnyConfigured").isEqualTo(false);
        assertThat(r).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");

        var on = put(uri, "{\"bunnyEnabled\":true}");
        assertThat(on).hasStatusOk().bodyJson().extractingPath("$.bunnyEnabled").isEqualTo(true);
        assertThat(on).bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");      // permiso sin Bunny configurado: S3
        assertThat(settings.recentAudit(20)).anyMatch(e -> "material.video_provider.update".equals(e.action())
                && e.detail().contains(t.tenantId().toString()) && e.detail().contains("bunnyEnabled=true"));

        FakeBunny.get().reset();
        BunnyTestSettings.configure(settings, rootId);
        var configured = get(uri);
        assertThat(configured).bodyJson().extractingPath("$.bunnyConfigured").isEqualTo(true);
        assertThat(configured).bodyJson().extractingPath("$.videoProvider").isEqualTo("BUNNY");
        assertThat(put(uri, "{\"bunnyEnabled\":false}")).hasStatusOk().bodyJson().extractingPath("$.videoProvider").isEqualTo("S3");
    }

    @Test
    void theQuotaPutNeverTouchesTheSwitch() {
        assertThat(put(uri, "{\"bunnyEnabled\":true}")).hasStatusOk();
        assertThat(put("/api/platform/tenants/" + t.tenantId() + "/quota",
                "{\"fileBytesLimit\":1000,\"maxFileBytes\":500,\"videoBytesLimit\":2000,\"maxVideoBytes\":700}")).hasStatusOk();
        assertThat(get(uri)).bodyJson().extractingPath("$.bunnyEnabled").isEqualTo(true);
    }

    @Test
    void unknownInstitutionsAndIncompleteBodiesAreRejected() {
        assertThat(get("/api/platform/tenants/" + UUID.randomUUID() + "/video-provider")).hasStatus(404);
        assertThat(put("/api/platform/tenants/" + UUID.randomUUID() + "/video-provider", "{\"bunnyEnabled\":true}")).hasStatus(404);
        assertThat(put(uri, "{}")).hasStatus(422);
    }
}
```

- [ ] **Step 2: Ver fallar**

Run: `cd backend && ./mvnw -q -Dtest=PlatformVideoProviderControllerTest test`
Expected: FAIL — `GET …/video-provider` 404 (ruta inexistente) / 500 `NoResourceFoundException` según el manejador.

- [ ] **Step 3: Implementar**

`QuotaDtos.java` — añade (import `cloud.aulasvirtuales.lms.media.MediaProvider`):

```java
    /** Permiso de Bunny de una institución (ADR-0028). Obligatorio: un PUT vacío no apaga nada por accidente. */
    public record VideoProviderUpdate(@NotNull Boolean bunnyEnabled) { }

    /** {@code videoProvider}: destino real de los vídeos nuevos (BUNNY solo con permiso y Bunny configurado). */
    public record VideoProviderDto(UUID tenantId, boolean bunnyEnabled, boolean bunnyConfigured, MediaProvider videoProvider) { }
```

`PlatformQuotaController.java` — añade (imports de los dos records):

```java
    @GetMapping("/tenants/{tenantId}/video-provider")
    public VideoProviderDto videoProvider(@PathVariable UUID tenantId) {
        requireTenant(tenantId);
        return TenantContext.runAs(tenantId, () -> videoProviderView(tenantId));
    }

    /** Endpoint propio (no el PUT de cuotas, que reemplaza los cuatro límites); auditado. */
    @PutMapping("/tenants/{tenantId}/video-provider")
    public VideoProviderDto updateVideoProvider(@PathVariable UUID tenantId, @Valid @RequestBody VideoProviderUpdate body) {
        requireTenant(tenantId);
        VideoProviderDto out = TenantContext.runAs(tenantId, () -> {
            quotas.setBunnyEnabled(body.bunnyEnabled());
            return videoProviderView(tenantId);
        });
        settings.recordAudit(actor(), "material.video_provider.update", null, "tenant=" + tenantId + " bunnyEnabled=" + body.bunnyEnabled());
        return out;
    }

    private VideoProviderDto videoProviderView(UUID tenantId) {
        return new VideoProviderDto(tenantId, quotas.bunnyEnabled(), quotas.bunnyConfigured(), quotas.videoDestination());
    }
```

- [ ] **Step 4: Ver pasar**

Run: `cd backend && ./mvnw -q -Dtest='PlatformVideoProviderControllerTest,PlatformQuotaControllerTest' test` → PASS.

- [ ] **Step 5: Compuerta del backend**

Run: `cd backend && ./mvnw -q verify`
Expected: `BUILD SUCCESS`, 0 fallos. Comprueba en `backend/target/surefire-reports` que corrieron `RlsInvariantTest` (sin cambios en `EXPECTED`: no hay tablas nuevas), `ModularityTest`, `MessageBundlesTest`, `VideoS3SchemaTest`, `V13MigrationTest`, `S3VideoMediaTest`, `S3VideoUploadFlowTest`, `VideoDestinationFlowTest`, `S3VideoPlaybackFlowTest`, `S3VideoCleanupTest`, `PlatformVideoProviderControllerTest`:

```bash
cd backend && for c in RlsInvariantTest ModularityTest MessageBundlesTest VideoS3SchemaTest V13MigrationTest S3VideoMediaTest S3VideoUploadFlowTest \
  VideoDestinationFlowTest S3VideoPlaybackFlowTest S3VideoCleanupTest PlatformVideoProviderControllerTest; do ls target/surefire-reports | grep -q "$c" && echo "OK $c" || echo "FALTA $c"; done
grep -rl "test-api-key\|test-token-key" target/surefire-reports || echo "sin claves de prueba en los informes"
```

Expected: 11 líneas `OK` y «sin claves de prueba en los informes» (R-F).

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/cloud/aulasvirtuales/lms/material/internal/web backend/src/test/java/cloud/aulasvirtuales/lms/material/internal/web/PlatformVideoProviderControllerTest.java
git commit -F - <<'EOF'
feat(backend): permiso de Bunny por institución en la API de plataforma (auditado)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

(Si en el paso 5 la cadena de claves de prueba no coincide con las de `support/FakeBunny`/`BunnyTestSettings`, usa las constantes reales de esos ficheros; el objetivo es que ninguna aparezca en los informes.)

---

### Task 9: Frontend — tipos, errores e i18n

**Files:**
- Modify: `frontend/src/lib/api/types.ts`, `frontend/src/lib/material/errors.ts`, `frontend/src/lib/material/errors.test.ts`, `frontend/messages/es.json`, `frontend/messages/en.json`, `frontend/src/app/tenant/(app)/courses/[id]/content/bunny-player.tsx` (solo la guarda de `embedUrl` nulo)

**Interfaces:**
- Produces:
  - `MediaProvider = 'BUNNY' | 'YOUTUBE' | 'S3'`.
  - `VideoUploadTicket` (Bunny) con `provider?: 'BUNNY'`; `S3VideoUploadTicket { provider: 'S3'; itemId; assetId; uploadUrl; headers: Record<string,string>; expiresAt: string }`; `VideoUploadResponse = VideoUploadTicket | S3VideoUploadTicket`.
  - `PlaybackDto { type?: 'iframe' | 'file'; embedUrl: string | null; url?: string | null; expiresAt: string | null }`.
  - `MaterialQuotaDto.videoProvider?: 'S3' | 'BUNNY'`; `VideoProviderDto { tenantId: string; bunnyEnabled: boolean; bunnyConfigured: boolean; videoProvider: 'S3' | 'BUNNY' }`.
  - `materialErrorMessage` y `uploadErrorText` traducen `VIDEO_FORMAT_UNSUPPORTED` → `videoFormatUnsupported`; `uploadErrorText('ASSET_INVALID')` → `assetInvalid`.
  - Claves i18n (es/en): `material.videoFormatUnsupported`, `material.fileBodyVideoS3`, `material.videoCannotPlay`; espacio `platformVideo.*`; `platformAudit.actions.materialVideoProviderUpdate`.

Cambios incrementales (R-A). **Conserva** en `errors.ts`: `UnsupportedFileTypeError`, `scheduleErrorMessage`, los genéricos sin cifra (`quotaExceededGeneric`, `fileTooLargeGeneric`, `videoQuotaFull`, `videoTooLargeShort`), `quota: 'video'` y `ASSET_INVALID → assetInvalid`.

- [ ] **Step 1: Prueba que falla**

En `errors.test.ts`, dentro de `describe('materialErrorMessage')` añade:

```ts
  it('explains video formats that cannot go to S3', () => {
    expect(materialErrorMessage(new ApiError(422, 'VIDEO_FORMAT_UNSUPPORTED', 'x'), t, 'f')).toBe('videoFormatUnsupported');
  });
```

y en el `it` de `uploadErrorText`:

```ts
    expect(uploadErrorText('VIDEO_FORMAT_UNSUPPORTED', t)).toBe('videoFormatUnsupported');
    expect(uploadErrorText('ASSET_INVALID', t)).toBe('assetInvalid');
```

- [ ] **Step 2: Ver fallar**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/lib/material/errors.test.ts`
Expected: FAIL — `expected 'x' to be 'videoFormatUnsupported'` y `expected 'uploadFailed' to be 'videoFormatUnsupported'`.

- [ ] **Step 3: Implementar**

`errors.ts`:
- en el `switch` de `materialErrorMessage`, junto a los de vídeo: `case 'VIDEO_FORMAT_UNSUPPORTED': return t('videoFormatUnsupported');`
- en `uploadErrorText`: `case 'VIDEO_FORMAT_UNSUPPORTED': return t('videoFormatUnsupported');` y `case 'ASSET_INVALID': return t('assetInvalid');`

`types.ts`:
- `export type MediaProvider = 'BUNNY' | 'YOUTUBE' | 'S3';`
- `MaterialQuotaDto`: añade al final `/** Destino de los vídeos nuevos (S3 por defecto; BUNNY con permiso y Bunny configurado). */ videoProvider?: 'S3' | 'BUNNY'`.
- sustituye las dos líneas de `VideoUploadTicket` y `PlaybackDto` por:
  ```ts
  /** Ticket de Bunny (TUS) de POST …/material/video-uploads y de …/video-upload/renew: `videoId` es el GUID de Bunny; `expire` en segundos Unix. */
  export interface VideoUploadTicket { provider?: 'BUNNY'; itemId: string; videoId: string; libraryId: string; endpoint: string; signature: string; expire: number; collectionId: string }
  /** Ticket de S3 (ADR-0028): PUT prefirmado (10 min) con `headers` y luego POST …/items/{itemId}/video-upload/complete. */
  export interface S3VideoUploadTicket { provider: 'S3'; itemId: string; assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
  export type VideoUploadResponse = VideoUploadTicket | S3VideoUploadTicket;
  /** Reproductor: `iframe` (Bunny firmado / YouTube, en `embedUrl`) o `file` (S3, `url` prefirmada de 1 h). Sin `type` (backend anterior) = iframe. */
  export interface PlaybackDto { type?: 'iframe' | 'file'; embedUrl: string | null; url?: string | null; expiresAt: string | null }
  /** Permiso de Bunny de una institución (portal). `videoProvider`: destino real de los vídeos nuevos. */
  export interface VideoProviderDto { tenantId: string; bunnyEnabled: boolean; bunnyConfigured: boolean; videoProvider: 'S3' | 'BUNNY' }
  ```

`bunny-player.tsx` — `embedUrl` ahora puede ser nulo: la guarda pasa a `if (!data.embedUrl || !isHttpsUrl(data.embedUrl)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;` (nada más; la Task 12 lo sustituye por `VideoPlayer`).

`messages/es.json` — en `material` añade:

```json
"videoFormatUnsupported": "Este formato de vídeo no se puede subir. Conviértelo a MP4 (H.264 y AAC) o WebM, o pide que activen Bunny Stream para tu institución.",
"fileBodyVideoS3": "Vídeos en MP4 (H.264 y AAC) o WebM, hasta {max} por vídeo. Si un MP4 no se reproduce, conviértelo con H.264.",
"videoCannotPlay": "Tu navegador no puede reproducir este vídeo. Si lo subiste tú, conviértelo a MP4 (H.264 y AAC) y vuelve a subirlo."
```

un espacio nuevo de primer nivel (junto a `platformQuota`):

```json
"platformVideo": {
  "title": "Vídeo en Bunny Stream",
  "body": "Por defecto los vídeos se guardan en el almacenamiento (S3) y se reproducen tal cual, sin codificar. Con Bunny Stream se codifican en varias calidades y la subida se puede pausar y reanudar, pero tiene coste por almacenamiento y entrega.",
  "toggle": "Subir los vídeos nuevos de esta institución a Bunny Stream",
  "toggleHelp": "Los vídeos ya subidos no se mueven: si lo desactivas, los de Bunny se siguen reproduciendo y los nuevos van al almacenamiento.",
  "notConfigured": "Bunny Stream no está configurado en la plataforma: mientras tanto los vídeos se suben al almacenamiento. Configúralo en Ajustes → Vídeo (Bunny Stream).",
  "destination": "Destino de los vídeos nuevos",
  "destinationS3": "Almacenamiento (S3)",
  "destinationBUNNY": "Bunny Stream",
  "maxHint": "El tamaño máximo por vídeo de fábrica es 1 GB. Con Bunny puedes subirlo en «Cuotas de material» de esta ficha.",
  "enabledToast": "Bunny Stream activado para esta institución",
  "disabledToast": "Bunny Stream desactivado: los vídeos nuevos irán al almacenamiento",
  "saveError": "No se pudo guardar el cambio. Inténtalo de nuevo.",
  "loadError": "No se pudo cargar la configuración de vídeo de esta institución."
}
```

y en `platformAudit.actions`: `"materialVideoProviderUpdate": "Destino de vídeo de una institución"`.

`messages/en.json` — las mismas claves:

```json
"videoFormatUnsupported": "This video format cannot be uploaded. Convert it to MP4 (H.264 and AAC) or WebM, or ask for Bunny Stream to be enabled for your institution.",
"fileBodyVideoS3": "MP4 (H.264 and AAC) or WebM videos, up to {max} per video. If an MP4 does not play, convert it with H.264.",
"videoCannotPlay": "Your browser cannot play this video. If you uploaded it, convert it to MP4 (H.264 and AAC) and upload it again."
```

```json
"platformVideo": {
  "title": "Video on Bunny Stream",
  "body": "By default videos are stored in storage (S3) and played as they are, without encoding. With Bunny Stream they are encoded in several qualities and uploads can be paused and resumed, but storage and delivery cost money.",
  "toggle": "Upload this institution's new videos to Bunny Stream",
  "toggleHelp": "Videos already uploaded are not moved: if you turn it off, Bunny videos keep playing and new ones go to storage.",
  "notConfigured": "Bunny Stream is not configured on the platform: meanwhile videos are uploaded to storage. Configure it in Settings → Video (Bunny Stream).",
  "destination": "Destination of new videos",
  "destinationS3": "Storage (S3)",
  "destinationBUNNY": "Bunny Stream",
  "maxHint": "The factory maximum per video is 1 GB. With Bunny you can raise it in «Material quotas» on this page.",
  "enabledToast": "Bunny Stream enabled for this institution",
  "disabledToast": "Bunny Stream disabled: new videos will go to storage",
  "saveError": "The change could not be saved. Try again.",
  "loadError": "The video settings of this institution could not be loaded."
}
```

y `"materialVideoProviderUpdate": "Institution video destination"`.

- [ ] **Step 4: Ver pasar y comprobaciones**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/lib/material/errors.test.ts src/lib/i18n/messages.test.ts && pnpm lint && pnpm typecheck && pnpm test`
Expected: PASS (paridad es/en incluida; ninguna prueba existente rota).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/api/types.ts frontend/src/lib/material/errors.ts frontend/src/lib/material/errors.test.ts frontend/messages/es.json frontend/messages/en.json \
  "frontend/src/app/tenant/(app)/courses/[id]/content/bunny-player.tsx"
git commit -F - <<'EOF'
feat(frontend): tipos de vídeo S3, error de formato y textos del permiso de Bunny (es/en)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 10: `upload-task.ts` — camino S3

**Files:**
- Modify: `frontend/src/lib/material/upload-task.ts`
- Test: `frontend/src/lib/material/upload-task-s3.test.ts` (nuevo)

**Interfaces:**
- Consumes: `S3VideoUploadTicket`, `VideoUploadResponse` (Task 9); `putWithProgress(url, headers, body, onProgress?, signal?)` de `./upload` (existente).
- Produces: `UploadTask.resumable?: boolean` (falso en S3); `export const DIRECT_VIDEO_TYPES`; `export function isDirectVideoFile(file: Pick<File,'name'|'type'>): boolean`; el mismo `createVideoUploadTask` sigue el camino S3 cuando el ticket trae `provider: 'S3'` (PUT con progreso → `POST tenant/items/{itemId}/video-upload/complete` → `done`, sin sondeo).

Cambios incrementales (R-A). **Conserva**: `#gen` y las comprobaciones de generación, `BUNNY_TUS_ENDPOINT` fijo, `#freshTicket` con `RENEW_MARGIN_S`, `tusShouldRetry`, `#replacing` (crear primero y borrar el viejo al llegar el ticket), `#uploaded` (cancelar tras subir a Bunny no borra), `PROCESSING_TIMEOUT`, `toJSON` sin firma, oyentes protegidos con `try/catch`, `import('tus-js-client')` diferido.

- [ ] **Step 1: Prueba que falla**

Crea `frontend/src/lib/material/upload-task-s3.test.ts`:

```ts
import type { S3VideoUploadTicket } from '@/lib/api/types';
import { createVideoUploadTask, isDirectVideoFile, type UploadState, type UploadTask } from './upload-task';

const { put } = vi.hoisted(() => ({ put: vi.fn() }));
vi.mock('./upload', () => ({ putWithProgress: put }));
vi.mock('tus-js-client', () => ({ Upload: class { constructor() { throw new Error('TUS no se usa en el camino S3'); } } }));

const s3Ticket = (itemId = 'i1'): S3VideoUploadTicket => ({ provider: 'S3', itemId, assetId: `a-${itemId}`, uploadUrl: `https://s3.test/put/${itemId}`,
  headers: { 'Content-Type': 'video/mp4', 'If-None-Match': '*' }, expiresAt: new Date(Date.now() + 600_000).toISOString() });

type Call = { url: string; method: string; body: unknown };
function mockFetch(route: (url: string, method: string) => Response | undefined): Call[] {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return route(url, method) ?? new Response(null, { status: 204 });
  });
  return calls;
}
const problem = (status: number, code: string) => Response.json({ status, code, detail: code }, { status, headers: { 'content-type': 'application/problem+json' } });
function track(task: UploadTask) {
  const seen: UploadState[] = [task.state];
  task.subscribe((t) => { if (seen.at(-1) !== t.state) seen.push(t.state); });
  return seen;
}
const video = (name = 'Clase_1.mp4', type = 'video/mp4') => new File(['x'.repeat(10)], name, { type });
/** PUT que solo termina al abortar (rechaza con AbortError) o cuando se llama a `finish`. */
function heldPut() {
  let finish: () => void = () => undefined;
  put.mockImplementation((_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void, signal?: AbortSignal) =>
    new Promise<void>((resolve, reject) => {
      onProgress?.(40);
      finish = resolve;
      signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')));
    }));
  return { finish: () => finish() };
}

describe('createVideoUploadTask — S3', () => {
  beforeEach(() => { vi.restoreAllMocks(); put.mockReset(); });

  it('uploads straight to S3 with the signed headers and completes without polling', async () => {
    put.mockImplementation(async (_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void) => { onProgress?.(50); });
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json({ id: 'i1' }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    const seen = track(task);
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(seen).toEqual(['queued', 'uploading', 'done']);
    expect(put).toHaveBeenCalledWith('https://s3.test/put/i1', { 'Content-Type': 'video/mp4', 'If-None-Match': '*' }, task.file, expect.any(Function), expect.any(AbortSignal));
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual(['POST /bff/tenant/courses/c1/material/video-uploads', 'POST /bff/tenant/items/i1/video-upload/complete']);
    expect(task.progress).toBe(1);
    expect(task.resumable).toBe(false);
    expect(JSON.stringify(task)).not.toContain('s3.test');                 // la URL firmada no se serializa
  });

  it('pause does nothing on S3 and cancel aborts the PUT and deletes the item', async () => {
    heldPut();
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('uploading'));
    expect(task.progress).toBeCloseTo(0.4);
    task.pause();
    expect(task.state).toBe('uploading');
    task.cancel();
    expect(task.state).toBe('canceled');
    const signal = put.mock.calls[0]![4] as AbortSignal;
    expect(signal.aborted).toBe(true);
    await vi.waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined }));
    expect(calls.some((c) => c.url.endsWith('/video-upload/complete'))).toBe(false);
  });

  it('a failed PUT is retried with a new item and the old one is deleted', async () => {
    put.mockRejectedValueOnce(new Error('upload failed: 403')).mockResolvedValueOnce(undefined);
    let tickets = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(++tickets === 1 ? 'i1' : 'i2'), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json({ id: 'i2' }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('UPLOAD_FAILED');
    task.retry();
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(task.itemId).toBe('i2');
    expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined });
    expect(calls.filter((c) => c.url.endsWith('/material/video-uploads'))).toHaveLength(2);
  });

  it('a rejected completion fails with its code', async () => {
    put.mockResolvedValue(undefined);
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? problem(422, 'ASSET_INVALID') : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('ASSET_INVALID');
  });

  it('surfaces VIDEO_FORMAT_UNSUPPORTED when the backend refuses the format', async () => {
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? problem(422, 'VIDEO_FORMAT_UNSUPPORTED') : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video('clase.mov', 'video/quicktime') });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('VIDEO_FORMAT_UNSUPPORTED');
    expect(task.itemId).toBeNull();
    expect(put).not.toHaveBeenCalled();
  });
});

describe('isDirectVideoFile', () => {
  it.each([['a.mp4', ''], ['a.MP4', 'video/mp4'], ['a.webm', ''], ['a.bin', 'video/webm']])('accepts %s (%s)', (name, type) => {
    expect(isDirectVideoFile({ name, type })).toBe(true);
  });
  it.each([['a.mov', 'video/quicktime'], ['a.mkv', ''], ['a.avi', ''], ['a.m4v', '']])('rejects %s (%s)', (name, type) => {
    expect(isDirectVideoFile({ name, type })).toBe(false);
  });
});
```

- [ ] **Step 2: Ver fallar**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/lib/material/upload-task-s3.test.ts`
Expected: FAIL — `isDirectVideoFile` no exportado y, con el ticket S3, la tarea intenta TUS (`UPLOAD_FAILED` por `ticket.endpoint !== BUNNY_TUS_ENDPOINT`).

- [ ] **Step 3: Implementar (cambios incrementales en `upload-task.ts`)**

- imports: `import type { CourseMaterialDto, S3VideoUploadTicket, VideoUploadResponse, VideoUploadTicket } from '@/lib/api/types';` y `import { putWithProgress } from './upload';`.
- interfaz `UploadTask`: añade `readonly resumable?: boolean;` y en el comentario: «`resumable === false` (S3): un único PUT; no hay pausa ni reanudación y `retry()` crea un ítem nuevo (el viejo se borra al llegar el ticket).»
- tras `videoContentType`:
  ```ts
  /** Tipos que se suben directos a S3 (ADR-0028): el backend rechaza cualquier otro con VIDEO_FORMAT_UNSUPPORTED. */
  export const DIRECT_VIDEO_TYPES: ReadonlySet<string> = new Set(['video/mp4', 'video/webm']);

  /** ¿Puede ir por el camino S3? Con el tipo del navegador o, si no lo da, el de la extensión (mismo criterio que videoContentType). */
  export function isDirectVideoFile(file: Pick<File, 'name' | 'type'>): boolean { return DIRECT_VIDEO_TYPES.has(videoContentType(file)); }
  ```
- en `VideoUploadTask`: campos `#provider: 'BUNNY' | 'S3' | null = null;` y `#s3: AbortController | null = null;`; getter `get resumable() { return this.#provider !== 'S3'; }`; `#ticket` sigue tipado `VideoUploadTicket | null` (solo Bunny).
- `cancel()`: tras `this.#stopPolling();` añade `this.#s3?.abort(); this.#s3 = null;`.
- `retry()`: justo después de `if (!this.#itemId) { void this.#begin(gen); return; }` añade:
  ```ts
      if (this.#provider === 'S3') {                               // un PUT no se reanuda: ítem nuevo; el viejo se borra al llegar el ticket
        this.#replacing = true;
        void this.#begin(gen);
        return;
      }
  ```
- `#begin`: el `api.post` pasa a `api.post<VideoUploadResponse>(…)` (mismo cuerpo) y, tras borrar el ítem viejo, ramifica:
  ```ts
        const old = this.#replacing ? this.#itemId : null;
        this.#replacing = false;
        this.#uploaded = false;
        this.#itemId = ticket.itemId;
        if (old) void api.delete<void>(`tenant/items/${enc(old)}`).catch(ignore);
        if (ticket.provider === 'S3') {
          this.#provider = 'S3';
          this.#ticket = null;
          await this.#startS3(gen, ticket);
          return;
        }
        this.#provider = 'BUNNY';
        this.#ticket = ticket;
        await this.#startTus(gen);
  ```
  (sustituye las líneas actuales `const old …` … `await this.#startTus(gen);` conservando su orden: ítem nuevo primero, viejo borrado después).
- método nuevo:
  ```ts
    /**
     * S3 (ADR-0028): PUT directo con todas las cabeceras firmadas y progreso real, y después «completar» (el backend hace HEAD y deja el
     * vídeo READY). Sin sondeo ni procesamiento. El PUT se aborta al cancelar; `#uploaded` nunca se activa aquí: cancelar o descartar
     * un fallo borra el ítem (el objeto, si llegó, lo borra el backend con el ítem).
     */
    async #startS3(gen: number, ticket: S3VideoUploadTicket) {
      const controller = new AbortController();
      this.#s3 = controller;
      this.#set({ state: 'uploading', progress: 0, error: undefined });
      try {
        await putWithProgress(ticket.uploadUrl, ticket.headers, this.file, (percent) => {
          if (gen === this.#gen && this.#state === 'uploading') this.#set({ progress: Math.min(0.99, percent / 100) });
        }, controller.signal);
        if (gen !== this.#gen) return;
        await api.post<unknown>(`tenant/items/${enc(ticket.itemId)}/video-upload/complete`);
        if (gen !== this.#gen) return;
        this.#s3 = null;
        this.#set({ state: 'done', progress: 1 });
      } catch (e) {
        if (gen !== this.#gen) return;
        this.#s3 = null;
        this.#fail(e);
      }
    }
  ```
- `toJSON()` sin cambios (no incluye URL ni cabeceras).

- [ ] **Step 4: Ver pasar y suite**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/lib/material && pnpm lint && pnpm typecheck && pnpm test`
Expected: PASS (las pruebas de Bunny de `upload-task.test.ts` siguen verdes: sus tickets no traen `provider` y van por TUS).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material/upload-task.ts frontend/src/lib/material/upload-task-s3.test.ts
git commit -F - <<'EOF'
feat(frontend): subida de vídeo directa a S3 en la tarea de subida (PUT con progreso y completar)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 11: Diálogo «Archivo» y fila de subida con ambos destinos

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/add-file-dialog.tsx`, `frontend/src/app/tenant/(app)/courses/[id]/content/video-status.tsx`, `frontend/src/app/tenant/(app)/courses/[id]/content/item-row.tsx`
- Test: `frontend/src/app/tenant/(app)/courses/[id]/content/content-video.test.tsx`

**Interfaces:**
- Consumes: `isDirectVideoFile`, `UploadTask.resumable` (Task 10); `MaterialQuotaDto.videoProvider` y claves `videoFormatUnsupported`, `fileBodyVideoS3` (Task 9).
- Produces: el diálogo rechaza antes de pedir ticket un vídeo no MP4/WebM cuando `quota.videoProvider === 'S3'` y describe el camino S3; `ItemUpload` no ofrece pausar/reanudar si `task.resumable === false`; `item-row` trata igual Bunny y S3 (`hosted`: insignia de estado, «Ver vídeo», «Publicar cuando esté listo»).

Cambios incrementales (R-A). **Conserva** en `add-file-dialog.tsx`: `onCloseAutoFocus`, `onInteractOutside`/`onEscapeKeyDown` bloqueados durante la subida, `onBusyChange`, `titleTouched`, `readOnly`/`aria-busy`, `started(task)`, el aviso `videoUnavailable` para `MEDIA_NOT_CONFIGURED`, `t('fileUploading')` sin parámetro; en `item-row.tsx`: `ref`, `data-item-id`, `readOnly`, `moveButtons`, `savingLabel`/`errorLabel`, toda la gestión de foco (`rememberNeighbour`, `afterDialog`, `dialogOwnsFocus`, `focusRow`), `upload?.cancel()` en `onConfirm` y la marca de «Publicar cuando esté listo» que se puede quitar si el vídeo falló; en `video-status.tsx`: «Descartar» en `processing` y el error dentro del `role=status`.

- [ ] **Step 1: Pruebas que fallan**

En `content-video.test.tsx` (usa `mockApi`, `openFileDialog`, `section`, `quota` que ya define el fichero), añade al principio, junto al `vi.mock('tus-js-client', …)`:

```ts
const { put } = vi.hoisted(() => ({ put: vi.fn() }));
vi.mock('@/lib/material/upload', async (original) => ({ ...(await original<typeof import('@/lib/material/upload')>()), putWithProgress: put }));
```

(el resto de pruebas del fichero no usa `putWithProgress`: las de Bunny van por TUS). En la firma de `mockApi` del fichero amplía el tipo de la opción `quota` de `Record<string, number>` a `Record<string, unknown>` (la cuota S3 lleva `videoProvider: 'S3'`). Al final añade:

```ts
describe('Vídeo directo a S3', () => {
  beforeEach(() => { vi.restoreAllMocks(); put.mockReset(); });
  const s3Quota = { ...quota, maxVideoBytes: 1_073_741_824, videoProvider: 'S3' };
  const s3Item = (status: string): MaterialItemDto => ({ ...bunnyItem('v1', status), video: { ...bunnyItem('v1', status).video!, provider: 'S3', externalId: 'a-1' } });

  it('describes the S3 path and rejects other formats before asking for a ticket', async () => {
    const calls: Call[] = [];
    mockApi(calls, { quota: s3Quota });
    render(<ContentEditor courseId="c1" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'], 'clase.mov', { type: 'video/quicktime' }));
    expect(await within(dialog).findByText(/Este formato de vídeo no se puede subir/)).toBeInTheDocument();
    expect(within(dialog).getByText(/Vídeos en MP4 \(H\.264 y AAC\) o WebM, hasta 1\.00 GB por vídeo/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    expect(calls.some((c) => c.url.endsWith('/material/video-uploads'))).toBe(false);
  });

  it('uploads an MP4 to S3 from the row without offering pause and completes it', async () => {
    let finish: () => void = () => undefined;
    put.mockImplementation(() => new Promise<void>((resolve) => { finish = resolve; }));
    let state: 'none' | 'created' | 'ready' = 'none';
    const calls: Call[] = [];
    const ticket = { provider: 'S3', itemId: 'v1', assetId: 'a-1', uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'video/mp4' },
      expiresAt: new Date(Date.now() + 600_000).toISOString() };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      calls.push({ url, method });
      if (method === 'GET' && url.endsWith('/material')) {
        const items = state === 'none' ? [] : [s3Item(state === 'ready' ? 'READY' : 'CREATED')];
        return Response.json({ courseId: 'c1', canEdit: true, sections: [section(items)] });
      }
      if (method === 'GET' && url.endsWith('/material/quota')) return Response.json(s3Quota);
      if (url.endsWith('/material/video-uploads')) { state = 'created'; return Response.json(ticket, { status: 201 }); }
      if (url.endsWith('/video-upload/complete')) { state = 'ready'; return Response.json(s3Item('READY')); }
      return new Response(null, { status: 204 });
    });
    render(<ContentEditor courseId="c1" />);
    const dialog = await openFileDialog();
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['x'.repeat(10)], 'Clase_1.mp4', { type: 'video/mp4' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await screen.findByRole('progressbar');
    expect(screen.queryByRole('button', { name: /Pausar la subida/ })).toBeNull();
    expect(screen.getByRole('button', { name: /Cancelar la subida/ })).toBeInTheDocument();
    finish();
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/video-upload/complete'))).toBe(true));
    await waitFor(() => expect(screen.queryByRole('progressbar')).toBeNull());
  });

  it('offers «Ver vídeo» for a ready S3 video', async () => {
    mockApi([], { items: () => [s3Item('READY')], quota: s3Quota });
    render(<ContentEditor courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Clase 1»' }));
    expect(await screen.findByRole('menuitem', { name: 'Ver vídeo' })).toBeInTheDocument();
  });
});
```

(Si el nombre accesible del menú de acciones del ítem o del botón «Cancelar» difiere, cópialo de `messages/es.json` → `material.itemActions` / `material.uploadCancel`; las demás pruebas del fichero ya los usan.)

- [ ] **Step 2: Ver fallar**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/content-video.test.tsx"`
Expected: FAIL — no aparece el texto de formato, se muestra «Pausar la subida…» en S3 y no hay «Ver vídeo» para un vídeo S3.

- [ ] **Step 3: Implementar**

`add-file-dialog.tsx`:
- import: `import { isDirectVideoFile, type UploadTask } from '@/lib/material/upload-task';` (sustituye el `import type { UploadTask }`).
- la descripción con vídeo:
  ```tsx
    const description = video
      ? t(quota?.videoProvider === 'S3' ? 'fileBodyVideoS3' : 'fileBodyVideo', { max: quota ? formatBytes(quota.maxVideoBytes) : '…' })
      : t('fileBody', { max: quota ? formatBytes(quota.maxFileBytes) : '…' });
  ```
- primera línea de la rama de vídeo de `problem`:
  ```tsx
        // Camino S3 (ADR-0028): solo MP4/WebM. Con Bunny (permiso de la institución) se aceptan los demás formatos.
        if (quota?.videoProvider === 'S3' && !isDirectVideoFile(f)) return t('videoFormatUnsupported');
  ```

`video-status.tsx` (`ItemUpload`): `onPause={task.resumable === false ? undefined : () => task.pause()} onResume={task.resumable === false ? undefined : () => task.resume()}` y en el comentario del componente: «En S3 (un único PUT) no hay pausa.»

`item-row.tsx`: sustituye `const bunny = item.video?.provider === 'BUNNY' ? item.video : null;` por

```tsx
  // Vídeos alojados por la plataforma (Bunny o S3): estado, «Ver vídeo» y «Publicar cuando esté listo». YouTube no.
  const hosted = item.video && item.video.provider !== 'YOUTUBE' ? item.video : null;
```

y renombra cada uso de `bunny` a `hosted` en el fichero (cinco: `canAutoPublish`, la insignia de estado, la marca, el ítem «Ver vídeo» y el `VideoPreviewDialog`). Nada más cambia.

- [ ] **Step 4: Ver pasar y suite**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run "src/app/tenant/(app)/courses/[id]/content" && pnpm lint && pnpm typecheck && pnpm test`
Expected: PASS (incluidas `add-file-dialog.test.tsx` y las pruebas de foco de `content-items.test.tsx`).

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/content/add-file-dialog.tsx" "frontend/src/app/tenant/(app)/courses/[id]/content/video-status.tsx" \
  "frontend/src/app/tenant/(app)/courses/[id]/content/item-row.tsx" "frontend/src/app/tenant/(app)/courses/[id]/content/content-video.test.tsx"
git commit -F - <<'EOF'
feat(frontend): el diálogo y la fila de subida cubren el vídeo directo a S3 (formatos y sin pausa)

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 12: Reproductor nativo en el visor y en la vista previa

**Files:**
- Create: `frontend/src/components/ui/native-video.tsx`
- Rename: `frontend/src/app/tenant/(app)/courses/[id]/content/bunny-player.tsx` → `video-player.tsx` (`git mv`), componente `BunnyPlayer` → `VideoPlayer`
- Modify: `frontend/src/components/ui/index.ts`, `frontend/src/design/registry.tsx`, `frontend/src/app/tenant/(app)/courses/[id]/content/item-viewer.tsx`, `frontend/src/app/tenant/(app)/courses/[id]/content/video-preview-dialog.tsx`
- Test: `frontend/src/components/ui/__tests__/media-ui.test.tsx`, `frontend/src/app/tenant/(app)/courses/[id]/content/material-viewer.test.tsx`

**Interfaces:**
- Consumes: `PlaybackDto.type/url` (Task 9); `usePlayback(itemId, enabled)` → `{ data, error, isError, isPending, reload }` (existente).
- Produces: `NativeVideo({ src, title, unsupportedLabel, onExpired, className? })`, `isHttpUrl(src)`, `NATIVE_VIDEO_RETRY_GUARD_MS = 30_000`, `NATIVE_VIDEO_MAX_RETRIES = 3` en `ui/`; `VideoPlayer({ itemId, title, status })` en `content/video-player.tsx`.

Cambios incrementales (R-A). **Conserva** del reproductor de Bunny: no pedir URL si el vídeo no está `READY`, los mensajes de `FAILED`/procesando, el tratamiento de 404/409 (`materialErrorMessage` para 409), el `Skeleton` mientras llega la URL, la guarda https del iframe; en `item-viewer.tsx`: la guarda `isYouTubeEmbed`, `FileBody` (audio/PDF con renovación) y la gestión de foco del encabezado.

- [ ] **Step 1: Pruebas que fallan**

En `media-ui.test.tsx` cambia el import a `import { CopyField, NativeVideo, UploadRow, VideoFrame } from '@/components/ui';` y añade:

```tsx
describe('NativeVideo', () => {
  const setup = (src = 'https://s3.test/v?1') => {
    const onExpired = vi.fn();
    const view = render(<NativeVideo src={src} title="Vídeo: Clase 1" unsupportedLabel="No se puede reproducir" onExpired={onExpired} />);
    return { onExpired, ...view };
  };
  afterEach(() => vi.useRealTimers());

  it('renders a native player that only loads metadata and plays inline', async () => {
    const { container } = setup();
    const video = screen.getByLabelText('Vídeo: Clase 1');
    expect(video.tagName).toBe('VIDEO');
    expect(video).toHaveAttribute('controls');
    expect(video).toHaveAttribute('preload', 'metadata');
    expect(video).toHaveAttribute('playsinline');
    expect(video).not.toHaveAttribute('autoplay');
    await expectNoA11yViolations(container);
  });

  it('asks for a new URL once and resumes at the same second', () => {
    const { onExpired, rerender } = setup();
    const video = screen.getByLabelText('Vídeo: Clase 1') as HTMLVideoElement;
    Object.defineProperty(video, 'currentTime', { value: 754, writable: true, configurable: true });
    Object.defineProperty(video, 'paused', { value: false, configurable: true });
    const play = vi.spyOn(video, 'play').mockResolvedValue(undefined);
    fireEvent.error(video);
    expect(onExpired).toHaveBeenCalledTimes(1);
    rerender(<NativeVideo src="https://s3.test/v?2" title="Vídeo: Clase 1" unsupportedLabel="No se puede reproducir" onExpired={onExpired} />);
    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(754);
    expect(play).toHaveBeenCalled();
    expect(screen.queryByText('No se puede reproducir')).toBeNull();
  });

  it('shows the convert-to-MP4 message when it fails again right after a fresh URL', () => {
    const { onExpired } = setup();
    const video = screen.getByLabelText('Vídeo: Clase 1');
    fireEvent.error(video);
    fireEvent.error(video);                                   // < 30 s después: no es caducidad, es el formato
    expect(onExpired).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('alert')).toHaveTextContent('No se puede reproducir');
  });

  it('gives up after three renewals even if they are far apart', () => {
    vi.useFakeTimers();
    const { onExpired } = setup();
    const video = screen.getByLabelText('Vídeo: Clase 1');
    for (let i = 0; i < 4; i++) { fireEvent.error(video); vi.advanceTimersByTime(31_000); }
    expect(onExpired).toHaveBeenCalledTimes(3);
    expect(screen.getByRole('alert')).toBeInTheDocument();
  });

  it.each(['javascript:alert(1)', 'data:video/mp4;base64,AAAA', '/relative', 'not a url'])('does not render a video for %s', (src) => {
    setup(src);
    expect(screen.queryByLabelText('Vídeo: Clase 1')).toBeNull();
  });
});
```

En `material-viewer.test.tsx` añade:

```tsx
describe('MaterialViewer — S3', () => {
  beforeEach(() => vi.restoreAllMocks());

  const s3: MaterialItemDto = { ...base, id: 'm1', sectionId: 's1', kind: 'VIDEO', title: 'Clase S3', position: 0,
    video: { videoId: 'mv3', provider: 'S3', externalId: 'a-1', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: null } };
  const course: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
    { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [s3] }] };

  it('plays S3 videos natively and asks for a fresh playback URL when the video fails', async () => {
    let serial = 0;
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/playback')) {
        return Response.json({ type: 'file', embedUrl: null, url: `https://s3.test/clase.mp4?v=${++serial}`, expiresAt: new Date(Date.now() + 3_600_000).toISOString() });
      }
      return Response.json(course);
    });
    const { container } = render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase S3/ }));
    const video = await screen.findByLabelText('Vídeo: Clase S3');
    expect(video).toHaveAttribute('src', 'https://s3.test/clase.mp4?v=1');
    await expectNoA11yViolations(container);
    fireEvent.error(video);
    await waitFor(() => expect(screen.getByLabelText('Vídeo: Clase S3')).toHaveAttribute('src', 'https://s3.test/clase.mp4?v=2'));
    expect(fetch.mock.calls.filter(([u]) => String(u).endsWith('/playback'))).toHaveLength(2);
  });
});
```

- [ ] **Step 2: Ver fallar**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/components/ui/__tests__/media-ui.test.tsx "src/app/tenant/(app)/courses/[id]/content/material-viewer.test.tsx"`
Expected: FAIL — `NativeVideo` no se exporta; el visor muestra «No se pudo cargar el reproductor» (rama S3 inexistente).

- [ ] **Step 3: Implementar**

Crea `frontend/src/components/ui/native-video.tsx`:

```tsx
'use client';
import { useRef, useState } from 'react';
import { cn } from '@/lib/utils/cn';
import { Alert } from './alert';

/** Tras un fallo se pide otra URL como mucho una vez cada 30 s y 3 veces por montaje (mismo criterio que el audio/PDF del visor). */
export const NATIVE_VIDEO_RETRY_GUARD_MS = 30_000;
export const NATIVE_VIDEO_MAX_RETRIES = 3;

/** Solo http(s): un `javascript:` o `data:` nunca llega a un <video> (en desarrollo, MinIO sirve por http). */
export function isHttpUrl(src: string): boolean {
  try { return /^https?:$/.test(new URL(src).protocol); } catch { return false; }
}

export interface NativeVideoProps {
  src: string;
  /** Nombre accesible del reproductor («Vídeo: …»). */
  title: string;
  /** Texto si el navegador no puede reproducirlo (códec no soportado): qué hacer. */
  unsupportedLabel: string;
  /** La URL firmada pudo caducar: quien lo usa pide otra y cambia `src`; el reproductor reanuda en el mismo segundo. */
  onExpired: () => void;
  className?: string;
}

/**
 * Vídeo servido tal cual desde el almacenamiento (streaming progresivo con Range; ADR-0028). Sin autoplay; solo metadatos al cargar.
 * Un error justo después de una URL nueva no es caducidad (es el formato): se deja de reintentar y se explica qué hacer.
 */
export function NativeVideo({ src, title, unsupportedLabel, onExpired, className }: NativeVideoProps) {
  const ref = useRef<HTMLVideoElement>(null);
  const resume = useRef<{ time: number; play: boolean } | null>(null);
  const lastRetry = useRef(0);
  const retries = useRef(0);
  const [failed, setFailed] = useState(false);
  if (!isHttpUrl(src)) return null;
  const onError = () => {
    const now = Date.now();
    if (retries.current >= NATIVE_VIDEO_MAX_RETRIES || now - lastRetry.current < NATIVE_VIDEO_RETRY_GUARD_MS) { setFailed(true); return; }
    retries.current++;
    lastRetry.current = now;
    const el = ref.current;
    resume.current = el ? { time: el.currentTime, play: !el.paused } : null;
    onExpired();
  };
  const onLoadedMetadata = () => {
    setFailed(false);
    const el = ref.current;
    const r = resume.current;
    if (!el || !r) return;
    resume.current = null;
    el.currentTime = r.time;
    if (r.play) void el.play()?.catch(() => {});
  };
  return (
    <div className={cn('grid gap-4', className)}>
      <video ref={ref} src={src} controls preload="metadata" playsInline aria-label={title} onError={onError} onLoadedMetadata={onLoadedMetadata}
        className="aspect-video w-full rounded-xl bg-bg-sunken animate-in fade-in-0 duration-200 ease-out motion-reduce:animate-none" />
      {failed ? <Alert tone="danger">{unsupportedLabel}</Alert> : null}
    </div>
  );
}
```

(Si `Date.now()` arranca en un valor menor que 30 000 en el entorno de pruebas con temporizadores falsos, inicializa `lastRetry` con `-Infinity`: `useRef(Number.NEGATIVE_INFINITY)`.)

`ui/index.ts`: `export * from './native-video';` (junto a `video-frame`).

`src/design/registry.tsx` — entrada en el grupo `Superficies`, tras `VideoFrame`:

```tsx
  { group: 'Superficies', name: 'NativeVideo', render: () => <div className="max-w-md"><UI.NativeVideo src="https://video.invalid/clase.mp4" title="Vídeo de ejemplo" unsupportedLabel="Tu navegador no puede reproducir este vídeo." onExpired={() => {}} /></div> },
```

`git mv "frontend/src/app/tenant/(app)/courses/[id]/content/bunny-player.tsx" "frontend/src/app/tenant/(app)/courses/[id]/content/video-player.tsx"` y en el fichero:
- renombra `BunnyPlayer` → `VideoPlayer`, añade `NativeVideo` e `isHttpUrl` al import de `@/components/ui` (`isHttpUrl` desde `@/components/ui/native-video` si no se reexporta), toma `reload` de `usePlayback` y, tras `if (!data) return <Skeleton …/>;`:
  ```tsx
    if (data.type === 'file') {
      // S3 (ADR-0028): vídeo nativo con URL de 1 h; si caduca a mitad, se pide otra y se reanuda en el mismo segundo.
      if (!data.url || !isHttpUrl(data.url)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
      return <NativeVideo key={itemId} src={data.url} title={t('videoTitle', { title })} unsupportedLabel={t('videoCannotPlay')} onExpired={() => { void reload(); }} />;
    }
  ```
- actualiza el comentario: «Reproductor de un vídeo alojado (Bunny: iframe firmado de 15 min; S3: `<video>` nativo con URL de 1 h)…».

`item-viewer.tsx`: import `import { VideoPlayer } from './video-player';` y la primera línea de `ItemBody` pasa a `if (item.video && item.video.provider !== 'YOUTUBE') return <VideoPlayer itemId={item.id} title={item.title} status={item.video.status} />;` (la rama YouTube con `isYouTubeEmbed` sigue debajo).

`video-preview-dialog.tsx`: import y uso de `VideoPlayer` en lugar de `BunnyPlayer`.

Run: `cd frontend && grep -rn "BunnyPlayer\|bunny-player" src` → Expected: sin resultados.

- [ ] **Step 4: Ver pasar, suite y presupuesto**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm lint && pnpm typecheck && pnpm test && pnpm build`
Expected: PASS y `✔ Presupuesto OK`; anota en el informe el tamaño de `/tenant/courses/[id]` (debe seguir < 300 KB).

Si axe marcara `video-caption` como **violación** (axe-core la suele dar como «incompleta» sin `<track>`), no añadas una pista vacía: los subtítulos están fuera de alcance (backlog). Documenta el caso en el informe y pide decisión.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/ui/native-video.tsx frontend/src/components/ui/index.ts frontend/src/components/ui/__tests__/media-ui.test.tsx frontend/src/design/registry.tsx \
  "frontend/src/app/tenant/(app)/courses/[id]/content"
git commit -F - <<'EOF'
feat(frontend): reproductor nativo para vídeos S3 con renovación de URL en el visor y la vista previa

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 13: Tarjeta «Vídeo en Bunny Stream» en la ficha de la institución

**Files:**
- Create: `frontend/src/app/platform/console/tenants/[id]/tenant-video-card.tsx`, `frontend/src/app/platform/console/tenants/[id]/tenant-video-card.test.tsx`
- Modify: `frontend/src/app/platform/console/tenants/[id]/page.tsx`, `frontend/src/app/platform/console/audit/audit-table.tsx`, `frontend/src/app/platform/console/audit/audit-table.test.tsx`

**Interfaces:**
- Consumes: `VideoProviderDto` y espacio `platformVideo` (Task 9); `GET|PUT /api/platform/tenants/{id}/video-provider` (Task 8).
- Produces: `TenantVideoCard({ tenantId, initial: VideoProviderDto | null })`; acción de auditoría traducida `materialVideoProviderUpdate`.

Cambios incrementales (R-A). **Conserva** en `page.tsx`: `requireSession`, la validación del UUID con `notFound()`, la carga de la cuota con `.catch(() => null)` y `TenantQuotaCard` (con `initial` nulo si falla); en `audit-table.tsx`: `actionKey` y la regla «acción desconocida se muestra tal cual».

- [ ] **Step 1: Pruebas que fallan**

Crea `tenant-video-card.test.tsx`:

```tsx
import type { VideoProviderDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantVideoCard } from './tenant-video-card';

const off: VideoProviderDto = { tenantId: 't1', bunnyEnabled: false, bunnyConfigured: true, videoProvider: 'S3' };

describe('TenantVideoCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('explains the choice, shows the destination and turns Bunny on', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...off, bunnyEnabled: true, videoProvider: 'BUNNY' });
    });
    const { container } = render(<TenantVideoCard tenantId="t1" initial={off} />);
    expect(screen.getByRole('heading', { name: 'Vídeo en Bunny Stream' })).toBeInTheDocument();
    expect(screen.getByText('Almacenamiento (S3)')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    const toggle = screen.getByRole('switch', { name: 'Subir los vídeos nuevos de esta institución a Bunny Stream' });
    expect(toggle).toHaveAccessibleDescription(/Los vídeos ya subidos no se mueven/);
    await userEvent.click(toggle);
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/video-provider', method: 'PUT', body: { bunnyEnabled: true } }));
    expect(await screen.findByText('Bunny Stream', { selector: '[data-tone]' })).toBeInTheDocument();
    expect(screen.getByRole('switch')).toBeChecked();
  });

  // Por texto y no por rol: el proveedor de toasts de renderWithProviders puede tener sus propias regiones status/alert.
  it('warns when Bunny is not configured', () => {
    render(<TenantVideoCard tenantId="t1" initial={{ ...off, bunnyEnabled: true, bunnyConfigured: false }} />);
    expect(screen.getByText(/Bunny Stream no está configurado en la plataforma/).closest('[data-tone]')).toHaveAttribute('data-tone', 'warning');
    expect(screen.getByText('Almacenamiento (S3)')).toBeInTheDocument();
  });

  it('keeps the previous state and says so when saving fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 500, code: 'INTERNAL_ERROR' }, { status: 500 }));
    render(<TenantVideoCard tenantId="t1" initial={off} />);
    await userEvent.click(screen.getByRole('switch'));
    expect(await screen.findByText(/No se pudo guardar el cambio/)).toBeInTheDocument();
    expect(screen.getByRole('switch')).not.toBeChecked();
  });

  it('shows a load error when the settings could not be read', () => {
    render(<TenantVideoCard tenantId="t1" initial={null} />);
    expect(screen.getByText(/No se pudo cargar la configuración de vídeo/)).toBeInTheDocument();
    expect(screen.queryByRole('switch')).toBeNull();
  });
});
```

En `audit-table.test.tsx`, en el primer `it`, añade una entrada `entry({ id: '4', action: 'material.video_provider.update', detail: 'tenant=t bunnyEnabled=true' })` al array y `expect(screen.getByText('Destino de vídeo de una institución')).toBeInTheDocument();` (y `toHaveLength(4)` en la aserción de actores).

- [ ] **Step 2: Ver fallar**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm vitest run src/app/platform/console/tenants src/app/platform/console/audit`
Expected: FAIL — el módulo `./tenant-video-card` no existe; la auditoría muestra `material.video_provider.update` sin traducir.

- [ ] **Step 3: Implementar**

Crea `tenant-video-card.tsx`:

```tsx
'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Badge, Card, CardContent, CardDescription, CardHeader, CardTitle, Switch, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { VideoProviderDto } from '@/lib/api/types';

/** Permiso de Bunny Stream de la institución (ADR-0028). `initial` es null si no se pudo cargar: la ficha sigue y la tarjeta avisa. */
export function TenantVideoCard({ tenantId, initial }: { tenantId: string; initial: VideoProviderDto | null }) {
  const t = useTranslations('platformVideo');
  const { toast } = useToast();
  const switchId = useId();
  const helpId = useId();
  const [state, setState] = useState(initial);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const header = <CardHeader><CardTitle>{t('title')}</CardTitle><CardDescription>{t('body')}</CardDescription></CardHeader>;
  if (!state) return <Card>{header}<CardContent><Alert tone="danger">{t('loadError')}</Alert></CardContent></Card>;
  const change = async (enabled: boolean) => {
    setPending(true);
    setError(null);
    try {
      const saved = await api.put<VideoProviderDto>(`platform/tenants/${encodeURIComponent(tenantId)}/video-provider`, { bunnyEnabled: enabled });
      setState(saved);
      toast({ title: t(saved.bunnyEnabled ? 'enabledToast' : 'disabledToast'), tone: 'success' });
    } catch {
      setError(t('saveError'));
    } finally {
      setPending(false);
    }
  };
  return (
    <Card>
      {header}
      <CardContent className="grid gap-6">
        <Switch id={switchId} checked={state.bunnyEnabled} disabled={pending} label={t('toggle')} aria-describedby={helpId}
          onCheckedChange={(v) => { void change(v); }} />
        <p id={helpId} className="text-sm text-fg-muted">{t('toggleHelp')}</p>
        {state.bunnyEnabled && !state.bunnyConfigured ? <Alert tone="warning">{t('notConfigured')}</Alert> : null}
        <div className="flex flex-wrap items-center gap-3 text-sm">
          <span className="text-fg-muted">{t('destination')}</span>
          <Badge tone={state.videoProvider === 'BUNNY' ? 'accent' : 'neutral'}>{t(`destination${state.videoProvider}`)}</Badge>
        </div>
        <p className="text-sm text-fg-muted">{t('maxHint')}</p>
        {error ? <Alert tone="danger">{error}</Alert> : null}
      </CardContent>
    </Card>
  );
}
```

(`Alert` pinta `data-tone` con su tono; `tone="danger"` usa `role="alert"` y el resto `role="status"`. Si `CardTitle` no renderiza un encabezado con rol `heading`, ajusta la prueba a `getByText('Vídeo en Bunny Stream')`.)

`page.tsx`: añade a `Promise.all`:

```tsx
    // El permiso de Bunny también es secundario: si falla, la tarjeta lo dice.
    serverApi<VideoProviderDto>(`/api/platform/tenants/${id}/video-provider`, access).catch(() => null),
```

(desestructura `[tenant, quota, video]`, importa `VideoProviderDto` y `TenantVideoCard`) y tras la tarjeta de cuota:

```tsx
      <div className="mt-7"><TenantVideoCard tenantId={tenant.id} initial={video} /></div>
```

`audit-table.tsx`: añade `'materialVideoProviderUpdate'` al `Set` `KNOWN`.

- [ ] **Step 4: Ver pasar y suite**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm lint && pnpm typecheck && pnpm test && pnpm build`
Expected: PASS y `✔ Presupuesto OK` (anota `/platform/console/tenants/[id]`).

Comprobación manual a 375 px (si hay navegador): con `pnpm dev` y el backend de la sección «Cómo verificar», abre `/console/tenants/<id>` en el host de administración con el ancho de un teléfono: sin desbordamiento horizontal, interruptor y texto legibles.

- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/platform/console/tenants/[id]" frontend/src/app/platform/console/audit
git commit -F - <<'EOF'
feat(frontend): tarjeta del permiso de Bunny Stream en la ficha de la institución

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 14: E2E — vídeo S3 y Bunny con permiso; presupuesto

**Files:**
- Create: `frontend/e2e/material-video-s3.spec.ts`
- Modify: `frontend/e2e/material-video.spec.ts`, `frontend/README.md` (§E2E, una viñeta)

**Interfaces:**
- Consumes: todo lo anterior; ayudantes de `e2e/fixtures.ts` (`test`, `expect`, `login`, `apiBaseUrl`, `Tenant`) y `e2e/a11y.ts` (`expectAccessible`).
- Produces: E2E del camino S3 contra el MinIO local (sin credenciales de plataforma) y `material-video.spec.ts` activando el permiso de Bunny de su institución.

Cambios incrementales (R-A) en `material-video.spec.ts`. **Conserva**: la API de Bunny simulada en `beforeAll`/`afterAll` (deja Bunny «sin configurar» en `try/finally`), `stubBunnyNetwork`, `settled`, `publish`, `loginAs`, la firma HMAC del webhook y las aserciones de bytes TUS.

- [ ] **Step 1: Activar el permiso en el spec de Bunny (rojo primero)**

Ejecuta el spec de Bunny **antes** de tocarlo con el entorno aislado de «Cómo verificar»:

Run: `cd frontend && E2E_API_BASE_URL=http://localhost:8082 E2E_STORAGE_ORIGINS=http://localhost:59000 E2E_PLATFORM_EMAIL=root@aulasvirtuales.cloud E2E_PLATFORM_PASSWORD='RootPassw0rd!' pnpm e2e e2e/material-video.spec.ts`
Expected: FAIL — sin permiso el vídeo va a S3: nunca aparece «Procesando el vídeo…» y `tus.bytes` es 0.

En `material-video.spec.ts`, cambia `platform()` para que devuelva el JSON y añade un ayudante:

```ts
async function platform<T = unknown>(method: string, path: string, body?: unknown): Promise<T> {
  // … mismo login y fetch que ahora …
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status}`);
  const text = await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

/** Bunny solo con permiso (ADR-0028): el superadmin lo activa para la institución del test. */
async function enableBunnyFor(t: Tenant) {
  const page = await platform<{ content: { id: string; slug: string }[] }>('GET', '/api/platform/tenants?size=200');
  const id = page.content.find((x) => x.slug === t.slug)?.id;
  if (!id) throw new Error(`institución ${t.slug} no encontrada`);
  await platform('PUT', `/api/platform/tenants/${id}/video-provider`, { bunnyEnabled: true });
}
```

y llama `await enableBunnyFor(tenant);` como primera línea del test (antes de `stubBunnyNetwork`).

Run (mismo comando): Expected: PASS.

- [ ] **Step 2: Escribir el E2E de S3**

Crea `frontend/e2e/material-video-s3.spec.ts`:

```ts
import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';

const PASSWORD = 'ClaveUser123!';
const STORAGE = process.env.E2E_STORAGE_ORIGINS ?? 'http://localhost:9000';

async function call<T = unknown>(page: Page, method: string, path: string, body?: unknown): Promise<T> {
  return page.evaluate(async ({ method, path, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path, body });
}

/** axe mide el contraste con el color ya compuesto: espera a que terminen los fundidos de entrada. */
async function settled(page: Page) {
  await page.evaluate(() => Promise.race([
    Promise.all(document.getAnimations().filter((a) => a.effect?.getComputedTiming().iterations !== Infinity).map((a) => a.finished.catch(() => undefined))),
    new Promise((resolve) => setTimeout(resolve, 2000)),
  ]));
}

async function publish(page: Page, menuLabel: string) {
  await page.getByRole('button', { name: menuLabel }).click();
  const saved = page.waitForResponse((res) => res.request().method() === 'PUT' && res.url().includes('/publication'));
  await page.getByRole('menuitem', { name: 'Publicar' }).click();
  expect((await saved).ok()).toBe(true);
}

async function loginAs(page: Page, t: Tenant, username: string) {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(username);
  await page.getByLabel(/^Contraseña/).fill(PASSWORD);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(`http://${t.host}/`);
}

/**
 * Un WebM real de ~1,5 s grabado en el propio navegador (MediaRecorder sobre un canvas). Chromium de Playwright no trae H.264, así que
 * un MP4 no se podría reproducir aquí; el camino MP4 lo cubren las pruebas de backend y de componentes (conflicto 5 del plan).
 */
async function recordWebm(page: Page): Promise<Buffer | null> {
  const b64 = await page.evaluate(async () => {
    if (typeof MediaRecorder === 'undefined' || !MediaRecorder.isTypeSupported('video/webm')) return null;
    const canvas = document.createElement('canvas');
    canvas.width = 160;
    canvas.height = 90;
    const ctx = canvas.getContext('2d')!;
    const rec = new MediaRecorder(canvas.captureStream(15), { mimeType: 'video/webm' });
    const chunks: Blob[] = [];
    rec.ondataavailable = (e) => { if (e.data.size) chunks.push(e.data); };
    const stopped = new Promise<void>((resolve) => { rec.onstop = () => resolve(); });
    let frame = 0;
    const timer = setInterval(() => { ctx.fillStyle = frame++ % 2 ? 'blue' : 'orange'; ctx.fillRect(0, 0, 160, 90); }, 66);
    rec.start(100);
    await new Promise((resolve) => setTimeout(resolve, 1500));
    clearInterval(timer);
    rec.stop();
    await stopped;
    const bytes = new Uint8Array(await new Blob(chunks, { type: 'video/webm' }).arrayBuffer());
    let s = '';
    for (const b of bytes) s += String.fromCharCode(b);
    return btoa(s);
  });
  return b64 ? Buffer.from(b64, 'base64') : null;
}

test('a teacher uploads a video straight to storage and a student plays it natively', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const webm = await recordWebm(page);
  test.skip(!webm, 'MediaRecorder sin WebM en este navegador: no se puede generar el vídeo de prueba');
  const student = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users',
    { username: 'alumna-s3', email: `alumna-s3@${tenant.slug}.test`, displayName: 'Alumna S3', password: PASSWORD, locale: 'es' });
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'S3V101', fullName: 'Vídeo S3 101' });
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [student.user.id], roleCode: 'student' });
  await call(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await page.getByRole('button', { name: 'Agregar a «Unidad 1»' }).click();
  await page.getByRole('menuitem', { name: 'Archivo' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  // Un .mov se rechaza antes de pedir nada (sin permiso de Bunny solo MP4/WebM).
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'clase.mov', mimeType: 'video/quicktime', buffer: Buffer.alloc(16, 1) });
  await expect(dialog.getByText(/Este formato de vídeo no se puede subir/)).toBeVisible();

  const putToStorage = page.waitForRequest((r) => r.method() === 'PUT' && r.url().startsWith(STORAGE));
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'clase.webm', mimeType: 'video/webm', buffer: webm! });
  await dialog.getByRole('button', { name: 'Subir' }).click();
  await expect(dialog).toHaveCount(0);
  expect((await putToStorage).url()).toContain('X-Amz-Signature');          // los bytes van directos al almacenamiento
  await expect(page.getByRole('progressbar')).toHaveCount(0, { timeout: 30_000 });
  await expect(page.getByText('Esperando la subida')).toHaveCount(0);
  await settled(page);
  await expectAccessible(page);

  await publish(page, 'Acciones de la sección «Unidad 1»');
  await publish(page, 'Acciones de «clase»');

  const ctx = await browser.newContext();
  const phone = await ctx.newPage();
  await loginAs(phone, tenant, 'alumna-s3');
  await phone.goto(`http://${tenant.host}/courses/${course.id}`);
  await phone.getByRole('button', { name: /clase/ }).click();
  const player = phone.getByLabel('Vídeo: clase');
  await expect(player).toBeVisible();
  const src = await player.getAttribute('src');
  expect(src).toMatch(new RegExp(`^${STORAGE.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}/`));
  await expect.poll(() => player.evaluate((v: HTMLVideoElement) => v.readyState), { timeout: 15_000 }).toBeGreaterThan(0);
  const range = await phone.request.get(src!, { headers: { Range: 'bytes=0-15' } });
  expect(range.status()).toBe(206);                                          // streaming progresivo
  expect(range.headers()['content-type']).toBe('video/webm');
  await settled(phone);
  await expectAccessible(phone);
  await ctx.close();
});
```

(Etiquetas verificadas en `messages/es.json`: `material.addTo`/`sectionActions`/`itemActions`, «Archivo», «Subir», `videoCREATED` = «Esperando la subida», `videoTitle` = «Vídeo: {title}». Si alguna difiere en el código real, usa la real.)

- [ ] **Step 3: Ejecutar el E2E nuevo y verlo pasar; mutación**

Run: `cd frontend && E2E_API_BASE_URL=http://localhost:8082 E2E_STORAGE_ORIGINS=http://localhost:59000 pnpm e2e e2e/material-video-s3.spec.ts`
Expected: `1 passed`.

Mutación (prueba de que no es vacío): comenta temporalmente la llamada `await api.post<unknown>(…/video-upload/complete)` en `upload-task.ts` → el spec falla (la barra no desaparece o la alumna no ve el vídeo); restáuralo y vuelve a verlo pasar. Anota ambas salidas en el informe.

- [ ] **Step 4: Suite E2E completa y presupuesto**

Run: `cd frontend && E2E_API_BASE_URL=http://localhost:8082 E2E_STORAGE_ORIGINS=http://localhost:59000 E2E_PLATFORM_EMAIL=root@aulasvirtuales.cloud E2E_PLATFORM_PASSWORD='RootPassw0rd!' pnpm e2e`
Expected: todos `passed` (17: los 16 anteriores + el nuevo).

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && rm -rf .next && pnpm build`
Expected: `✔ Presupuesto OK`; anota los KB de `/tenant/courses/[id]` y `/platform/console/tenants/[id]`.

`frontend/README.md` §E2E — añade la viñeta: «`material-video-s3.spec.ts` sube al MinIO local un WebM grabado en el propio navegador (Chromium de Playwright no trae H.264) y lo reproduce como estudiante; no necesita credenciales de plataforma. `material-video.spec.ts` activa antes el permiso de Bunny de su institución (`PUT /api/platform/tenants/{id}/video-provider`).»

Al terminar, para `next dev`, el backend y `docker compose -p avs3 -f infra/docker-compose.dev.yml down -v`.

- [ ] **Step 5: Commit**

```bash
git add frontend/e2e/material-video-s3.spec.ts frontend/e2e/material-video.spec.ts frontend/README.md
git commit -F - <<'EOF'
test: E2E de vídeo directo a S3 (MinIO) y Bunny solo con el permiso de la institución

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 15: Documentación — `docs/deploy.md` §10 y memoria

**Files:**
- Modify: `docs/deploy.md` (sección nueva al final), `memory/knowledge/aprendizajes.md` (bloque nuevo al final), `memory/context/estado-actual.md` (punto de «En curso»)

**Interfaces:**
- Consumes: todo lo implementado. El ADR `memory/decisions/0028-video-s3-por-defecto-bunny-con-permiso.md`, el spec y las entradas de `memory/00-index.md` y `memory/tasks/backlog.md` **ya existen**: no los dupliques; solo corrige el ADR si algo de lo implementado difiere de lo que dice.

- [ ] **Step 1: Comprobar que la sección no existe**

Run: `grep -n "^## " docs/deploy.md | tail -3`
Expected: la última es `## 9. Vídeo con Bunny Stream (V12)`.

- [ ] **Step 2: Escribir §10 en `docs/deploy.md`**

Añade al final:

````markdown
## 10. Vídeo en S3 por defecto y Bunny con permiso (V13)

Decisión: `memory/decisions/0028-video-s3-por-defecto-bunny-con-permiso.md` (ADR-0028). Por defecto los vídeos van del navegador a R2 con
una URL prefirmada y se reproducen con un `<video>` nativo (URL de 1 h, `Range`); Bunny Stream solo para las instituciones con el permiso
activado por el superadmin (ficha de la institución → «Vídeo en Bunny Stream»).

### 10.1 Migración `V13__video_s3.sql`

- `media_video`: proveedor `S3`, columna `asset_id` (FK a `asset`, `ON DELETE NO ACTION`, única), `CHECK` «`asset_id` si y solo si S3» e
  índice de subidas abandonadas. `asset.purpose` admite `COURSE_VIDEO`. `tenant_quota.bunny_enabled boolean NOT NULL DEFAULT false`.
- Sin tablas nuevas ni `GRANT`. **No hay migración inversa**: un backend anterior no sabe leer filas `provider = 'S3'` (enum desconocido) y
  fallaría al listar el material de esos cursos; deshacer = restaurar el `pg_dump` del paso 1 con el backend anterior.

### 10.2 Antes de desplegar

1. Respaldo: `pg_dump` en el CT 103 (`/root/backups/pre-v13-<fecha>.dump`), como antes de V9, V11 y V12.
2. Probar **V13 sobre una copia de la base de producción** (V12 → V13) antes de tocar producción.
3. Instituciones que ya usan Bunny (si no se activa su permiso, sus vídeos **nuevos** irían a R2):
   ```sql
   SELECT DISTINCT t.slug FROM media_video v JOIN tenant t ON t.id = v.tenant_id WHERE v.provider = 'BUNNY';
   ```
   (como `aulas`, superusuario; `aulas_app` no ve filas sin institución). Tras desplegar, activa su permiso en `/console/tenants/<id>`.
4. Valores de fábrica nuevos: **20 GiB de vídeo por institución y 1 GiB por vídeo** (antes 50 GiB / 5 GiB). Si en
   `/console/settings/material` ya hay valores de plataforma guardados, mandan ellos: revísalos. Las instituciones con Bunny que suban vídeos de
   más de 1 GiB necesitan un «Tamaño máximo por vídeo» propio en su ficha.
5. R2: el PUT de un vídeo va al endpoint S3 de R2 (`https://<account>.r2.cloudflarestorage.com`, hasta 5 GiB por PUT); nunca a través de un
   dominio con proxy de Cloudflare (límite de 100 MB por petición). `S3_MATERIAL_MAX_UPLOAD_BYTES` (por defecto `1073741824`) es el tope por
   vídeo y por archivo. El CORS del bucket ya admite `PUT`/`GET` desde las instituciones (§6.8, «Preparar bucket»). `STORAGE_ORIGINS` de ambos
   Workers ya incluye el endpoint de R2 (la CSP ya permite `media-src` desde él): no hay variables nuevas.

### 10.3 Orden de despliegue

1. Backend (`app` ×2 y `platform-app`): Flyway aplica V13.
2. **Inmediatamente después**, ambos Workers (`aulasvirtuales-frontend` y `aulasvirtuales-admin`): un frontend anterior recibiría un ticket
   `provider: "S3"` que no sabe subir (la subida fallaría con un error genérico hasta redesplegar).
3. Activar el permiso de Bunny en las instituciones del paso 10.2.3, si procede.
4. Humo (10.5).

### 10.4 Operación y límites conocidos

- Los vídeos S3 cuentan en la **cuota de vídeo** (una sola para S3 y Bunny), no en la de archivos. Un vídeo no completado reserva su tamaño 24 h;
  la limpieza horaria borra a las 24 h el ítem, el vídeo, el asset y el objeto.
- Solo MP4 (H.264/AAC) y WebM en S3; otros formatos se rechazan antes de subir. Un MP4 con otro códec (HEVC, ProRes…) se sube pero el navegador
  no lo reproduce: el visor lo explica. Sin calidades adaptativas ni subida reanudable: para vídeos grandes o conexiones malas, Bunny.
- Los respaldos «con archivos» incluyen los bytes de los vídeos S3 y cuentan para `app.backup.max-archive-bytes`; si se supera, el respaldo
  pide crearse sin archivos.
- Apagar el permiso de Bunny no toca los vídeos de Bunny existentes (siguen reproduciéndose, sondeándose y limpiándose); encenderlo no migra los
  de S3. El cambio queda en la auditoría de plataforma («Destino de vídeo de una institución»).

### 10.5 Comprobaciones

- `SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;` → `13`.
- En una institución **sin** permiso: subir un MP4 corto como docente → la fila muestra el progreso y termina sin «Procesando»; publicarlo y
  abrirlo como estudiante → se reproduce, y saltar a mitad del vídeo funciona (peticiones `206` en la pestaña Red). Subir un `.mov` → mensaje de
  formato antes de subir.
- En una institución **con** permiso y Bunny configurado: el flujo de §9.7 sigue igual (TUS, «Procesando», webhook).
- Ficha de la institución en el portal: la tarjeta «Vídeo en Bunny Stream» muestra el destino real y avisa si Bunny no está configurado.
````

- [ ] **Step 3: Memoria**

`memory/knowledge/aprendizajes.md` — bloque nuevo al final (usa la fecha real de ejecución):

```markdown
## <AAAA-MM-DD> (vídeo en S3 por defecto, ADR-0028)
- Un asset referenciado desde otra tabla con `ON DELETE NO ACTION` obliga a ordenar los barridos: el de `PENDING` excluye `COURSE_VIDEO` y una fase propia borra primero el vídeo; si no, una carrera de microsegundos entre `asset.created_at` y `media_video.created_at` aborta la limpieza de la institución entera.
- Un propósito de asset nuevo arrastra tres sitios que filtraban por `COURSE_MATERIAL`: la cuota de archivos (`readyBytes`/`pendingBytes`), el barrido de huérfanos y la API genérica `/api/tenant/assets/**` (que debe admitir solo `BRANDING`).
- El Chromium de Playwright no trae códecs propietarios: un E2E que reproduzca vídeo necesita WebM (se puede grabar en la página con `MediaRecorder` sobre un `<canvas>`).
- Un `<video>` con URL prefirmada caducada da el mismo error que un códec no soportado: se distingue por el tiempo (un fallo justo después de una URL nueva es el formato).
- <cifras de la verificación final: tests de backend, Vitest, E2E, KB por ruta>
```

`memory/context/estado-actual.md` — en el punto de «En curso» que menciona el plan de vídeo en S3 (lo dejó el planificador), cambia el texto a «implementado en la rama `feature/video-s3-por-defecto`, pendiente de revisión final, fusión y despliegue (`docs/deploy.md` §10)» y actualiza la propiedad `actualizado` a la fecha real.

- [ ] **Step 4: Comprobar enlaces y rutas**

Run: `grep -n "0028-video-s3-por-defecto-bunny-con-permiso\|2026-10-08-material-video-s3-por-defecto" memory/00-index.md memory/context/estado-actual.md docs/deploy.md`
Expected: al menos una aparición en cada fichero.

- [ ] **Step 5: Commit**

```bash
git add docs/deploy.md memory/knowledge/aprendizajes.md memory/context/estado-actual.md
git commit -F - <<'EOF'
docs: despliegue de V13 (vídeo en S3 por defecto y Bunny con permiso) y aprendizajes

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

---

### Task 16: Verificación final y revisión de rama

**Files:** ninguno nuevo (solo arreglos que salgan de la revisión, cada uno en su commit `fix(...)`), y `memory/context/estado-actual.md` con las cifras.

- [ ] **Step 1: Backend completo**

Run: `cd backend && ./mvnw -q verify`
Expected: `BUILD SUCCESS`, 0 fallos (anota el número de tests de `target/surefire-reports`). `grep -rl` de las claves de prueba de `FakeBunny` en `target/surefire-reports` → sin resultados (R-F).

- [ ] **Step 2: Frontend completo**

Run: `cd frontend && export PATH=~/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm lint && pnpm typecheck && pnpm test && rm -rf .next && pnpm build`
Expected: todo verde y `✔ Presupuesto OK` (≤ 300 KB por ruta).

- [ ] **Step 3: E2E completo en entorno aislado** (sección «Cómo verificar»)

Expected: todos `passed`. Para todo al terminar (`down -v`).

- [ ] **Step 4: Revisión de rama**

Revisa `git diff main...HEAD` completo (o despacha un revisor por backend y otro por frontend con el spec, este plan y el diff) buscando, como mínimo:
- R-B: todo camino nuevo que cambia material bloquea curso → institución y carga entidades tras el bloqueo (`createS3VideoUpload`, `completeVideoUpload`, `removeStaleS3Uploads`).
- R-D: `Assets#complete` (HEAD) nunca dentro de una transacción abierta.
- Que `media` no importe nada de `material` ni de `storage` (`ModularityTest`) y que la API genérica de assets no sirva `COURSE_VIDEO`.
- Que ningún log/mensaje incluya URLs firmadas ni claves; que `toJSON` de la tarea no serialice `uploadUrl`.
- Los cinco puntos de «Review Focus» con su prueba en verde.
- Que no quede ninguna referencia a `bunnyBytesInUse`, `BunnyPlayer` ni a los valores de fábrica antiguos en el código (`grep -rn "53_687_091_200\|bunnyBytesInUse\|BunnyPlayer" backend/src frontend/src`).
- Commits: todos en español, con la línea `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>` y sin otra `Co-Authored-By` (`git log main..HEAD --format=%B | grep -c "Co-Authored-By"` = nº de commits).

Cada hallazgo Importante se arregla con TDD en un commit `fix(...)`; los menores van al backlog (`memory/tasks/backlog.md`, sección «Vídeo en S3 (ADR-0028)») en el commit de cierre.

- [ ] **Step 5: Cierre**

Actualiza `memory/context/estado-actual.md` con las cifras finales (tests de backend, Vitest, E2E, KB por ruta) y commitea:

```bash
git add memory/context/estado-actual.md memory/tasks/backlog.md
git commit -F - <<'EOF'
docs: cifras de la verificación final del vídeo en S3 por defecto

Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>
EOF
```

**NO despliegues.** Informa al usuario: rama, commits, cifras, hallazgos diferidos y que el despliegue se hace siguiendo `docs/deploy.md` §10 cuando él lo decida.
