---
tipo: adr
estado: aceptada
fecha: 2026-10-27
tags: [decision, video, material, media, proveedor, webhooks, hls, transcripcion, embeddings, consola, plataforma]
---

# ADR-0084: El servicio de vídeo propio de Kiwikoders es el cuarto proveedor (`VIDEO_SERVICE`) y el predeterminado

## Contexto
AulasVirtuales tiene tres proveedores de vídeo: `S3` por defecto ([[0028-video-s3-por-defecto-bunny-con-permiso]]), `BUNNY` con permiso por institución ([[0027-video-bunny-subida-directa-reproduccion-firmada]]) y `YOUTUBE`. Ninguno transcodifica en infraestructura propia ni produce transcripción o conocimiento del vídeo. Kiwikoders desplegó el 2026-10-27 un **servicio de vídeo propio** (repositorio `VideoProcessor`: gateway en Cloudflare Workers, transcodificación HLS en GPU, reproductor embebible inteligente, webhooks firmados, análisis con Whisper + Claude) con subida directa por PUT prefirmado al **mismo bucket R2** que ya usa AV. El usuario pidió integrarlo como proveedor configurable desde la consola del superadministrador, **predeterminado**, con la carga por la API del servicio y con la transcripción y el registro del vídeo en la base de datos de AV. Pidió solo documentación: otro agente implementa.

## Decisión
Diseño completo en `docs/superpowers/specs/2026-10-27-proveedor-video-service-diseno.md`; plan en `docs/superpowers/plans/2026-10-27-proveedor-video-service.md`; despliegue en [[0008-despliegue-proveedor-video-service]].

1. **Proveedor `VIDEO_SERVICE`** en `MediaProvider` y migración **V37** (`media_video_provider_check`, índice único de `external_id` por proveedor, columnas `upload_expires_at`, `analysis_status/arev/error`, función `media_video_tenant_by_provider` `SECURITY DEFINER`, `media_remote_deletion.provider`).
2. **Ajustes de plataforma** `media.videoservice.*` (URLs, `project_id`, clave API, secreto de reproducción y secreto de webhooks cifrados, perfil opcional, `analysis` on/off, idioma) en la consola `/console/settings/video-service`, mismo patrón que Bunny.
3. **Predeterminado**: `tenant_quota.bunny_enabled` se sustituye por `video_provider` (`NULL` | `S3` | `BUNNY` | `VIDEO_SERVICE`); con `NULL` y el servicio configurado, el destino es `VIDEO_SERVICE`; si no, `S3`.
4. **Subida**: el backend crea el vídeo en el servicio (`externalId` = id de `media_video`, `collection` = tenant) fuera de transacción, registra la fila y el ítem, y devuelve al navegador el PUT prefirmado; `complete` y `renew` reenvían al servicio; el estado llega por **webhook firmado** (`POST /api/webhooks/video-service`, HMAC sobre bytes crudos, ±300 s) que solo dispara una relectura de `GET /v1/videos/:id`, más **sondeo** cada 2 min. `READY` es terminal.
5. **Reproducción**: iframe del embed del servicio con token HMAC **firmado localmente** (2 h, renovación por `setSource` sin recargar), `start` para reanudar, progreso por `vp-player` `timeupdate`, y comentarios anclados ([[0047-comentarios-de-video-sobre-el-motor-del-foro]]) a través de un `IframeVideoControl`. Orígenes del proyecto sincronizados automáticamente desde `tenant_domain` (`https://*.aulasvirtuales.cloud` + dominios propios verificados).
6. **Conocimiento**: tablas `media_video_knowledge`, `media_video_chunk`, `media_video_chunk_embedding` (RLS forzada, `real[]` + `forum_dot` como [[0048-busqueda-semantica-del-foro-sin-pgvector]]); ingesta de `knowledge.json`/`chunks.jsonl`/`knowledge.md` por `arev`; embeddings con `AiGateway.embed`; panel de conocimiento bajo el reproductor y «Buscar en los vídeos» del curso.

## Consecuencias
- Un backend anterior no puede leer filas `VIDEO_SERVICE`: V37 no tiene reversión (volcado previo), como V13.
- El servicio cobra análisis (~0,19 USD/h) si `media.videoservice.analysis` está `on` (por defecto): el superadministrador lo ve en la pantalla de ajustes.
- El bucket necesita CORS para `PUT` desde los orígenes de las instituciones; `allowedOrigins` del servicio admite 50 entradas (seguimiento en `VideoProcessor`).
- Enmienda a [[0050-progreso-del-curso]]: el embed del servicio sí reanuda posición (`start`).
- Seguimientos en `docs/superpowers/specs/2026-10-27-proveedor-video-service-diseno.md` §13 y en [[backlog]].

## Enmienda (2026-10-27, implementación)
- Implementado en la rama `feat/video-service-provider` (V37). Destino por institución: `tenant_quota.video_provider` (`NULL` = servicio si está configurado, si no `S3`) sustituye a `bunny_enabled`; `QuotaService` y el selector de la consola lo usan.
- Decisiones de detalle: [[0085-video-service-webhook-como-disparador-y-sondeo-como-verdad]], [[0086-video-service-project-id-inmutable-con-videos]], [[0087-video-service-sincronizacion-de-origenes-y-cors-automatico]], [[0088-video-service-herencia-de-embeddings-por-text-hash]], [[0089-video-service-busqueda-en-videos-con-puerta-de-ia]], [[0090-video-service-barrido-de-abandonados-ampliado]].
- Despliegue y reversión: `docs/deploy.md` §33.
