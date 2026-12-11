# Retirar Bunny Stream — diseño y plan

Fecha: 2026-12-11. Aprobado en conversación (opción «borrar esos videos»).

## Intención

AulasVirtuales deja de ofrecer Bunny como destino de video. No queda código ni pruebas de esa función. S3, YouTube y el servicio de video propio (`VIDEO_SERVICE`) siguen igual.

## Enfoques

1. Freno: la migración aborta si hay videos de Bunny. Descartado por el usuario.
2. **Borrado (elegido):** la migración elimina los videos de Bunny y sus ítems de curso. Irreversible; solo se revierte restaurando el volcado previo.

## Fuera de alcance

- Migraciones Flyway antiguas (V11, V12, V13, V37): no se editan.
- Notas históricas en `docs/` y `memory/`.
- Borrar archivos en la cuenta de Bunny (lo hace el usuario al darla de baja).

## Contrato de API resultante

- `MediaProvider` = `YOUTUBE | S3 | VIDEO_SERVICE`.
- `VideoUploadTicket` = `{provider: "S3"|"VIDEO_SERVICE", itemId, videoId, assetId, uploadUrl, headers, expiresAt}`. Desaparecen `libraryId`, `endpoint`, `signature`, `expire`, `collectionId`.
- `VideoProviderDto` pierde `bunnyConfigured`.
- `PlaybackView.protocol` = `youtube | video-service`.
- Desaparecen `/api/platform/settings/bunny*` y `/api/webhooks/bunny-stream`.

## Configuración

`MediaScheduler` usa `app.media.bunny.poll-delay` y `app.media.bunny.deletion-delay` también para el servicio de video propio. Pasan a `app.media.poll-delay`, `app.media.poll-initial-delay`, `app.media.deletion-delay`, `app.media.deletion-initial-delay` (variables `MEDIA_POLL_DELAY`, `MEDIA_DELETION_DELAY`). Cualquier otra propiedad de `BunnyProperties` que use otra función (p. ej. `poll-min-age`) se traslada igual a `app.media.*`, no se pierde.

## Migración `V68__remove_bunny.sql`

1. Borrar ítems de curso y filas dependientes de videos `provider='BUNNY'` (revisar **todas** las claves foráneas y referencias sin FK a `media_video`), luego los videos.
2. Borrar de `media_remote_deletion` las filas `BUNNY`; quitar el valor y el `DEFAULT 'BUNNY'`.
3. `tenant_quota.video_provider = 'BUNNY'` → `NULL`; nuevo `CHECK`.
4. `DROP TABLE media_collection`, `DROP FUNCTION media_video_tenant(text)`, `DROP INDEX media_video_stale_upload_idx`; nuevo `CHECK` de `media_video.provider`.
5. Borrar ajustes `media.bunny.*` de la tabla de ajustes de plataforma.

Restricción clave: en producción Flyway corre con un dueño que **no** es superusuario y las tablas tienen `FORCE ROW LEVEL SECURITY`. Un `DELETE`/`UPDATE` ingenuo no ve filas. La migración debe afectar las filas de todas las instituciones con ese rol.

## Plan

1. **Backend** (`backend/`): primero una prueba de la migración V68 con datos Bunny en dos instituciones y rol dueño no superusuario; luego migración, código y pruebas. Las pruebas propias de Bunny se borran; las que usan Bunny solo como ejemplo de comportamiento general (cuotas, foros, limpieza, estados, copias de seguridad) se pasan a `VIDEO_SERVICE` o S3. Verificación: suite completa de Maven en verde.
2. **Frontend e infra** (`frontend/`, `infra/`, compose, `.env*`, CI, README): quitar página de ajustes, subida TUS y `tus-js-client`, protocolo de iframe, reglas CSP, textos es/en, e2e y dobles. Misma regla para las pruebas. Verificación: lint, tipos, vitest y build en verde.
3. Revisión de la rama completa, ADR y memoria.

## Riesgos a revisar

- Subida y reproducción S3 y servicio de video intactas, incluida la reanudación de una subida.
- La limpieza de subidas abandonadas y la cola de borrados remotos siguen corriendo.
- Restaurar una copia de seguridad antigua con filas de Bunny no debe romper la restauración.
- CSP: no quitar orígenes que use otra función.
- La política de privacidad deja de nombrar a Bunny sin romperse.
