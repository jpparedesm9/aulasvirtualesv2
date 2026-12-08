---
tipo: adr
estado: aceptada
fecha: 2026-10-15
tags: [decision, video, s3, cloudflare, workers, cache, rendimiento, metricas]
---

# ADR-0065 — Vídeo S3 entregado por el borde de Cloudflare con token HMAC y caché por trozos

## Contexto
Un vídeo S3 ([[0028-video-s3-por-defecto-bunny-con-permiso]]) se reproducía con un GET prefirmado contra el endpoint S3 de R2, que no pasa por la caché del borde: cada `Range` de cada alumno iba al origen y treinta alumnos viendo la misma clase eran treinta lectores del mismo objeto. No había ninguna métrica de reproducción. El producto apunta a miles de alumnos y exige que el backend no cargue con el vídeo. Al analizarlo se descubrió además que el dominio público de R2 servía los objetos `prv/` sin firma (cerrado con una regla WAF, ver [[infra-produccion]]).

## Decisión
- **Worker propio `aulasvirtuales-media`** (`media-worker/`, dominio `media.<dominio>`): lee el bucket por **binding R2** (sin API S3 ni credenciales), valida un token `exp`+`sig` (`HMAC-SHA256(secret, "v1\n" + key + "\n" + exp)`) que firma el backend con la misma regla de visibilidad que hoy, sirve `Range` de un solo rango y cachea **por trozos de 8 MiB** en la Cache API con claves **sin token** (`/_c/<key>/<n>`, `/_m/<key>`), 30 días (los objetos son inmutables). Sin lectura adelantada: cancelar deja de leer el bucket.
- **Backend:** `app.storage.edge.{base-url,signing-key,ttl}` (entorno, no portal: la clave vive también en el Worker); `Assets.streamUrl` devuelve la URL del borde si está configurado y el GET prefirmado si no; `MaterialService.playback` la usa. Slug `media` reservado.
- **Medición:** `NativeVideo` mide arranque (`play`→`playing`) y cortes (`waiting` tras el primer `playing`) y lo envía una vez por montaje a `POST …/playback/report`, que solo escribe registro y contadores Micrometer (`video.playback.*{delivery}`), nada en base de datos.
- **Latido de progreso a 30 s** (antes 15; enmienda a [[0050-progreso-del-estudiante-latido-y-servidor]]): la mitad de peticiones al backend por alumno activo; el tope del servidor no cambia.
- Enmienda a [[0028-video-s3-por-defecto-bunny-con-permiso]]: «se reproduce desde el almacenamiento» pasa a «desde el borde cuando está configurado».

## Consecuencias
- Los bytes de vídeo no tocan el backend ni el Worker del frontend; el backend recibe una firma por alumno y hora y un informe por reproducción.
- Sin configurar, nada cambia; el rollback es quitar dos variables. El Worker caído no rompe URL ya emitidas durante su hora.
- La caché es por centro de datos: el primer alumno de cada zona paga la lectura de R2; una avalancha simultánea sobre un vídeo nuevo lee el primer trozo tantas veces como alumnos (aceptado).
- Rotar la clave invalida las URL en vuelo (el reproductor pide otra y reanuda).
- Pendientes: subproyecto 2 (`moov` al principio, códec, bitrate y duración en el navegador), panel de métricas, guarda `s3.` en el Worker si la regla WAF desapareciera ([[backlog]]).

## Alternativas descartadas
- **Dominio público de R2 con caché de Cloudflare:** la lectura pública es todo-o-nada por bucket; serviría `prv/` sin firma (es justo lo que la regla WAF acaba de cerrar).
- **Worker con `fetch` y `cf.cacheEverything` sobre el dominio público:** mismo problema y tope de tamaño cacheable por plan (512 MB fuera de Enterprise).
- **HLS/calidades adaptativas:** exige transcodificar; sigue siendo Bunny con permiso.
- **Tabla de métricas:** una migración y un panel para una primera medición; el registro y los contadores bastan para decidir por institución.

**Actualización 2026-12-07:** `media-worker` ya no lee por binding R2: lee por la API S3 con el secreto `STORAGE_S3` (clave de solo lectura) y además sirve lo público en `s3.<dominio>`. El resto del diseño (token, trozos de 8 MiB, caché) no cambia. Ver [[0150-almacenamiento-independiente-del-proveedor]].

Relacionado: [[0028-video-s3-por-defecto-bunny-con-permiso]] · [[0025-archivos-solo-en-s3-videos-bunny]] · [[0017-almacenamiento-s3]] · [[0050-progreso-del-estudiante-latido-y-servidor]] · [[decisions/README|ADR]]
