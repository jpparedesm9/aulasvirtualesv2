---
tipo: adr
estado: aceptada
fecha: 2026-12-08
tags: [decision, almacenamiento, workers, media-worker, scorm, desarrollo-local, tenancy, s3]
---

# ADR-0151: Workers opcionales (lo público y el SCORM por el backend)

## Contexto
Tras [[0150-almacenamiento-independiente-del-proveedor]] el almacén es el servicio S3 de cualquier proveedor, pero dos cosas solo funcionaban con los Workers de Cloudflare: los archivos públicos (logos, portadas), servidos por `aulasvirtuales-media` en `s3.aulasvirtuales.cloud`, y el contenido SCORM, servido por `aulasvirtuales-scorm`. Sin ellos, un equipo de desarrollo o una instalación propia no veía logos (la URL pública caía a la dirección del bucket, que es privado) y el SCORM solo existía con los perfiles `dev` y `test`. El usuario quiere poder configurar cualquier bucket S3 sin depender de Workers, sobre todo en equipos locales.

## Decisión
- El backend sirve lo público en `GET|HEAD /api/public/files/<clave>` con las mismas reglas que el Worker (solo claves `pub/`, tope de 32 MiB, mismas cabeceras, `502`/`503` sin caché, 600 por IP y minuto).
- `publicUrl` cae a esa ruta cuando el portal no tiene «URL pública» (`app.storage.public-files-base-url`, por defecto `<PUBLIC_API_BASE_URL>/api/public/files`).
- El SCORM por el backend se enciende con `app.scorm.backend-delivery` (no con el perfil), responde solo en el host de `app.scorm.content-base-url` y, fuera de `dev`/`test`, el backend no arranca si ese host falta o es el de la API.
- El filtro de institución deja pasar esas dos rutas (salvo rutas trucadas): se piden en hosts que no son de ninguna institución y la clave o el token ya la llevan.
- Producción sigue con los Workers; el modo sin Workers es para desarrollo e instalaciones propias. Runbook: `docs/deploy.md` §60. Spec: `docs/superpowers/specs/2026-12-08-workers-opcionales-diseno.md`.

## Alternativas
- Un emulador local de Workers (`wrangler dev`) en cada equipo: más piezas que mantener y no sirve para una instalación propia.
- Bucket con lectura pública para `pub/`: depende de cada proveedor (políticas, ACL) y rompe «nada público en el bucket».
- Renombrar `/api/dev/scorm`: movería el `SCORM_CONTENT_BASE_URL` de quien ya lo tenga, sin ganar nada.

## Consecuencias
- `make up` con un bucket de desarrollo y la «URL pública» vacía muestra logos, SCORM y vídeo sin Workers.
- Sin Workers, todo lo público y el SCORM pasan por el backend: más ancho de banda del servidor; detrás de Cloudflare hace falta una regla de caché para `/api/public/files/*`.
- El host de contenido del SCORM sin Worker necesita DNS, un bloque de Caddy propio y estar en `reserved-slugs`.
- Aprendido al implementar: el filtro de institución contestaba `TENANT_NOT_FOUND` al host de la API y al de contenido; sin la exención, ninguna de las dos rutas habría funcionado fuera de `localhost`.
