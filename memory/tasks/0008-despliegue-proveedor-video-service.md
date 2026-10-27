---
tipo: tarea
estado: pendiente
fecha: 2026-10-27
tags: [tarea, video, media, proveedor, implementacion, despliegue, produccion, consola]
---

# Implementar y desplegar el proveedor de vídeo propio (`VIDEO_SERVICE`, V37)

Diseño: `docs/superpowers/specs/2026-10-27-proveedor-video-service-diseno.md` · plan: `docs/superpowers/plans/2026-10-27-proveedor-video-service.md` (20 tareas, dos fases) · ADR [[0084-proveedor-de-video-propio-video-service]] · contexto [[estado-actual]] · guion anterior de vídeo [[0006-despliegue-comentarios-video]] · infra [[infra-produccion]].

## Implementación (otro agente, rama `feat/proveedor-video-service` desde `main`)
- [ ] Fase A, tareas 1–15 del plan (migración V37, ajustes, cliente y firmas, fake, consola, selección por institución, subida, webhook/sondeo/borrado, reproducción, orígenes, frontend, e2e, `docs/deploy.md` §33). Ejecutar con `superpowers:subagent-driven-development`, revisión por tarea y revisión final de la rama.
- [ ] Fase B, tareas 16–19 (ingesta del conocimiento, embeddings, API y búsqueda, panel y búsqueda en el frontend).
- [ ] Tarea 20: memoria ([[estado-actual]], esta nota, [[aprendizajes]], [[backlog]]).
- [ ] Suites completas en verde: `./mvnw -pl backend test`; `pnpm test && pnpm typecheck && pnpm lint && pnpm build` (presupuesto de bundle).
- [ ] Revisión final de la rama y fusión en `main`.

## Lo que hace el usuario (operador del servicio de vídeo) — spec §10.1 y §12
- [ ] En el panel del servicio (`https://video-api.kiwikoders.com`): proyecto para AV, perfil de almacenamiento con el bucket R2 de AV (y «Probar»), clave API `aulasvirtuales-prod`, rotar y copiar el **secreto de reproducción** y el **secreto de webhooks**, URL de webhook `https://api.aulasvirtuales.cloud/api/webhooks/video-service`, `analysisEnabled=true` + `analysisEnabledDefault=false`, presupuesto (`monthlyBudgetUsd`, `analysisMinutesLimit`).
- [ ] **CORS del bucket R2** para `PUT` (+ `Content-Type`) desde `https://*.aulasvirtuales.cloud` y los dominios propios verificados (o `*`: decisión del usuario, spec §11.7).
- [ ] Decidir si el análisis va `on` (≈ 0,19 USD por hora de vídeo) u `off`.
- [ ] Ventana de despliegue (V37 sin reversión automática).

## Despliegue (spec §10.2, `docs/deploy.md` §33)
- [ ] Volcado `pre-v37-<fecha>.dump` en `/root/backups/` del CT 103 y ensayo de V37 sobre una copia (`backfill` de `tenant_quota.video_provider`, RLS de las tres tablas nuevas, función `media_video_tenant_by_provider`).
- [ ] Variables: backend `MEDIA_VIDEOSERVICE_*` (opcionales); frontend `VIDEO_SERVICE_ORIGINS="https://video.kiwikoders.com https://<endpoint R2>"` en `wrangler.jsonc`, `wrangler.admin.jsonc` y `infra/docker-compose.prod.yml`.
- [ ] Reconstruir `app` ×2 y `platform-app` (Flyway 36 → 37) y, acto seguido, los dos Workers (`pnpm cf:build && pnpm cf:deploy:public && pnpm cf:deploy:admin`).
- [ ] Consola `/console/settings/video-service`: pegar URLs, `prj_…`, clave y secretos; «Probar conexión» (`auth`, `profile`, `delivery`); «Sincronizar orígenes ahora».
- [ ] Humo: subir un vídeo corto en `testing` → `PROCESSING` reproduce el original → `READY` ≤ 2 min → HLS; progreso, comentario anclado, panel de conocimiento y búsqueda (si el análisis está `on`); borrar el ítem y ver `deleted` en el panel del servicio.
- [ ] Vigilar `media_remote_deletion` (`provider='VIDEO_SERVICE'`, `attempts > 3`), logs `videoservice`, coste del análisis.

Volver a [[backlog]].
