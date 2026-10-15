---
tipo: adr
estado: aceptada
fecha: 2026-10-15
tags: [decision, video, s3, mp4, frontend, faststart, codecs]
---

# ADR-0066 — Preparación del vídeo S3 en el navegador del docente antes de subirlo

## Contexto
Un vídeo S3 ([[0028-video-s3-por-defecto-bunny-con-permiso]]) se servía tal cual lo exportaba el docente: con el `moov` al final (OBS por defecto) el navegador necesita el final del archivo antes de empezar; un MP4 HEVC pasaba el filtro de tipo, se subía entero y no se veía en Chrome/Firefox/Android; nada avisaba de un bitrate que corta a quien tiene mala conexión; y `duration_seconds` quedaba nulo en S3. La regla [[0025-archivos-solo-en-s3-videos-bunny]] impide procesar bytes en la plataforma.

## Decisión
- **Módulo `frontend/src/lib/material/mp4/`**, sin dependencias: lectura de cajas por `Blob.slice` (cabeceras de 16 bytes y solo el `moov` entero), inspección (`mvhd`, `tkhd`, `hdlr`+`stsd`, `cmov`, posición respecto al `mdat`), reordenado `qt-faststart` (`moov` tras `ftyp`, `stco`/`co64` += tamaño del `moov`, el resto `slice` del original), sonda con `<video>` oculto (solo `MEDIA_ERR_SRC_NOT_SUPPORTED` bloquea) y orquestador `prepareVideoUpload`.
- **Bloquea** códecs fuera de {`avc1`,`avc3`,`av01`,`vp09`} / {`mp4a`,`Opus`,`fLaC`}; **avisa** (sin bloquear) de bitrate > 5 Mbps y de `moov` no reordenable (`cmov` o > 32 MiB); **cualquier fallo del analizador deja el original** sin duración.
- **Sin conversión `stco`→`co64`** (enmienda a la spec): con el tope de 1 GiB por vídeo ningún desplazamiento puede desbordar 32 bits; si ocurriera, se sube sin reordenar con aviso.
- La duración (`mvhd`, si no la sonda) viaja con la tarea de subida y entra como cuerpo opcional `{durationSeconds: 1..86400}` de «completar»; el backend la valida y la guarda. Sin cuerpo (cliente anterior) todo sigue igual.
- Solo camino S3 y solo MP4; WebM solo sonda; Bunny no cambia.

## Consecuencias
- Un vídeo reordenado arranca con el primer `Range`; el HEVC se rechaza antes de gastar la subida; los comentarios con minuto y «reanudar» tienen duración en todo vídeo S3 nuevo.
- Los vídeos ya subidos no se reprocesan. AV1/VP9 pasan aunque un navegador antiguo del alumno no los reproduzca.
- La integración de la fila de subida en las pruebas simula el módulo (`content-video.test.tsx`); la preparación tiene sus pruebas unitarias con MP4 sintéticos.
- Pendiente ([[backlog]]): pósteres, subtítulos, reinspección de vídeos antiguos, `co64` si algún día sube el tope.

## Alternativas descartadas
- **Transcodificar o reordenar en el servidor:** rompe la regla de bytes fuera de la plataforma (ya descartado en ADR-0028).
- **`mp4box.js` o `ffmpeg.wasm`:** cientos de KB o MB de dependencia para leer tres cajas y mover una; el analizador propio son < 400 líneas.
- **Bloquear por la sonda del docente:** el navegador del docente no es el del alumno; solo `unsupported` bloquea y el filtro de códec es el criterio principal.

Relacionado: [[0065-video-s3-entrega-por-el-borde]] · [[0028-video-s3-por-defecto-bunny-con-permiso]] · [[0047-comentarios-de-video-sobre-el-motor-del-foro]] · [[decisions/README|ADR]]
