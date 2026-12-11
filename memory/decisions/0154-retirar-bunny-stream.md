---
tipo: decision
estado: aceptada
fecha: 2026-12-11
tags: [video, bunny, migracion, breaking]
---

# 0154 — Retirar Bunny Stream

## Contexto

Bunny era uno de los destinos de video junto a S3, el servicio de video propio y YouTube. El usuario pidió eliminar por completo la función, código y pruebas incluidos.

## Decisión

- Se elimina Bunny del backend, frontend e infraestructura.
- La migración `V68__remove_bunny.sql` **borra** los videos de Bunny y sus ítems de curso (el usuario eligió borrar en vez de frenar el despliegue).
- Las instituciones asignadas a Bunny pasan al destino por defecto.
- Un respaldo antiguo con videos de Bunny sigue restaurando: esos videos se descartan con un aviso.
- `app.media.bunny.poll-delay` y `deletion-delay` pasan a `app.media.*` (`MEDIA_POLL_DELAY`, `MEDIA_DELETION_DELAY`), porque también los usa el servicio de video.

## Consecuencias

- `V68` es `-- compat: breaking`: el despliegue por CI aborta y se hace a mano (`docs/deploy.md` §6.5 y luego `make deploy-workers`). Sin reversión de imagen.
- Antes de desplegar conviene contar: `SELECT count(*) FROM media_video WHERE provider = 'BUNNY';`
- Los archivos siguen en la cuenta de Bunny hasta que se borren allí a mano.
- Las migraciones antiguas y las notas históricas siguen nombrando a Bunny.

Diseño: `docs/superpowers/specs/2026-12-11-retirar-bunny-diseno.md`.
