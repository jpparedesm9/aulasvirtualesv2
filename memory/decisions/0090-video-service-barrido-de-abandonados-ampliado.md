---
tipo: adr
estado: aceptada
fecha: 2026-10-27
tags: [decision, video, media, video-service, limpieza, subidas]
---

# ADR-0090: El barrido de subidas abandonadas incluye los FAILED por caducidad

## Contexto
El spec §3.4 barría solo filas `CREATED` con más de 48 h. Pero el sondeo mueve las subidas sin terminar a `FAILED` (`UPLOAD_EXPIRED`) a las ~24 h, así que el barrido nunca las encontraría. Parte de [[0084-proveedor-de-video-propio-video-service]].

## Decisión
Candidatos = `CREATED` + `FAILED` con error `UPLOAD_EXPIRED`, `remote-not-found` o `remote-deleted`, más antiguos que `staleUploadAge`; el barrido sigue exigiendo confirmar con `GET` (`failed`, `deleted` o 404) antes de borrar el ítem y encolar el borrado remoto.

## Consecuencias
- Los marcadores de posición fallidos desaparecen a las 48 h.
- `UPLOAD_SIZE_MISMATCH` y `UPLOAD_INVALID` aún no se barren (menor diferido en [[backlog]]).
