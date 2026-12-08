---
tipo: adr
estado: aceptada
fecha: 2026-10-06
tags: [decision, almacenamiento, s3, archivos]
---

# ADR-0017: Almacenamiento exclusivo en S3 con URLs prefirmadas

## Contexto
Moodle guarda contenido deduplicado por SHA-1 en `moodledata` y sirve archivos a través de PHP con autorización por plugin ([[moodle-file-api-repositorios-contentbank-h5p]]). Nuestro backend no puede escribir en disco y debe escalar horizontalmente.

## Decisión
Port `ObjectStorage` (AWS SDK v2, compatible con MinIO, R2 y GCS interop) y tabla `asset` por tenant (RLS). Subida en tres pasos: `uploads` (PUT prefirmado 10 min) → el cliente sube directo al bucket → `complete` verifica tamaño y tipo con `HEAD` (borra el objeto si no coinciden). Clave `t/<tenantId>/<año>/<assetId>`; visibilidad `PUBLIC` (URL pública/CDN) o `PRIVATE` (GET prefirmado). Tipos permitidos acotados por caso de uso (imágenes y PDF en esta fase).

## Consecuencias
El backend nunca transporta bytes; escala con el bucket; un mismo código sirve en servidor único y Cloud Run. Coste: no hay deduplicación por hash (se añadirá si el volumen lo justifica) y la limpieza de assets `PENDING` requiere una tarea programada.

**Actualización 2026-10-07:** convertido en regla de proyecto (todo en S3; vídeos a bunny.net) en [[0025-archivos-solo-en-s3-videos-bunny]]; `ObjectStorage` gana `upload`/`download`/`putHeaders` para los respaldos del servidor.

**Actualización 2026-12-07:** el almacén deja de ser R2 en concreto: es cualquier S3, con OVHcloud como destino, y «Guardar» exige que pasen los pasos obligatorios de un sondeo de capacidades; se añaden los ajustes de estilo de ruta y escritura condicional (las claves `storage.r2.*` no se renombran). Ver [[0150-almacenamiento-independiente-del-proveedor]].

Relacionado: [[0013-multitenancy-rls]] · [[0016-temas-tokens]] · [[decisions/README|ADR]]
