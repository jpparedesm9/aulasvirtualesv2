---
tipo: adr
estado: aceptada
fecha: 2026-10-27
tags: [decision, video, media, video-service, consola, integridad]
---

# ADR-0086: `project_id` del servicio no se cambia mientras existan vídeos `VIDEO_SERVICE`

## Contexto
`media_video` no guarda el proyecto del servicio: el `videoId` solo tiene sentido dentro de `project_id`. Cambiar o **vaciar** el valor dejaría vídeos huérfanos y un estado sin restauración posible. Parte de [[0084-proveedor-de-video-propio-video-service]].

## Decisión
Cualquier cambio de `media.videoservice.project_id` (incluido dejarlo en blanco) se rechaza con `project-in-use` mientras existan vídeos `VIDEO_SERVICE` en **cualquier** institución. Repetir el mismo valor es un no-op.

## Consecuencias
- Para cambiar de proyecto hay que borrar los vídeos o editar la base de datos a mano (decisión consciente del operador).
- La comprobación es un escaneo y tiene una carrera mínima entre verificar y guardar (menor diferido en [[backlog]]).
