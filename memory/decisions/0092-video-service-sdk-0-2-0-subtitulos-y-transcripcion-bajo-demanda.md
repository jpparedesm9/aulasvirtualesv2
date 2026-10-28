---
tipo: adr
estado: aceptada
fecha: 2026-10-28
tags: [decision, video, media, video-service, sdk, subtitulos, transcripcion, migracion]
---

# ADR-0092: SDK 0.2.0; miniaturas y subtítulos los sirve el iframe; transcripción bajo demanda

## Contexto
Continúa [[0091-video-service-cliente-es-el-sdk-oficial]]. El servicio publica el SDK `com.kiwikoders.video:video-sdk:0.2.0` (repositorio `VideoProcessor`, etiqueta `sdk-java-0.2.0`, commit `1b33439`) con miniaturas, subtítulos y storyboard, y permite pedir el análisis de un vídeo ya subido. Rama `feat/video-subtitulos-sdk-0.2.0` (commits `64a083d8` a `2cd21c5d`). Diseño: `docs/superpowers/specs/2026-10-28-video-subtitulos-sdk-0.2.0-diseno.md`.

## Decisión
1. **SDK 0.2.0** vendorizado en `backend/libs-repo` (igual que 0.1.1; sigue pendiente publicarlo, ver [[backlog]]). El cambio de versión es de salto menor porque la forma de los `record` cambia.
2. **Miniaturas y subtítulos los sirve el iframe del servicio.** AV no monta `<track>` ni toca `PlaybackSigner` ni los webhooks ([[0085-video-service-webhook-como-disparador-y-sondeo-como-verdad]]); solo muestra los idiomas de subtítulos disponibles.
3. **Transcripción bajo demanda:** `POST /items/{itemId}/knowledge/request`, con errores nuevos, límite de tasa propio (30/min/IP), solo editores. `reanalyze` solo se envía desde «Volver a transcribir»; «Transcribir» pide el análisis de un vídeo que nunca lo tuvo.
4. **V38** persiste `subtitle_languages` y `storyboard` en `media_video`: migración aditiva, sin relleno de datos previos; la reversión no necesita volcado.
5. **Nunca se persisten las URL prefirmadas** de `Analysis.subtitles()` (ni se registran): solo los idiomas.
6. **El estado del análisis es del editor.** `analysisStatus` sale solo para quien puede editar (`null` para el alumno y en la vista de estudiante) y solo el editor sondea mientras se transcribe (`queued`/`running`; `ready` sin conocimiento, como mucho 10 min: después la fila ofrece «Volver a transcribir»). El `status` del 202 se guarda solo si es `queued|running|ready|failed` (si no, `queued`) y un `arev` menor que el local nunca lo sustituye.

## Consecuencias
- Los vídeos **analizados antes del 2026-10-28** no tienen idiomas guardados: hace falta «Volver a transcribir».
- Los vídeos **procesados antes** de la 0.2.0 no tienen subtítulos ni storyboard en el servicio: hace falta reprocesarlos desde el panel del servicio. No hay botón en AV por el coste de GPU.
- El proyecto debe tener el interruptor de análisis activo en el panel del servicio, o «Transcribir» fallará.
- Antes de desplegar: reconstruir el backend (V38), redesplegar Workers; e2e de `material-video-service` sin ejecutar. Ver [[estado-actual]].
