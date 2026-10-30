---
tipo: adr
estado: aceptada
fecha: 2026-10-30
tags: [decision, video, media, video-service, sdk, descargas, limites]
---

# ADR-0094: SDK 0.3.0/0.3.1: límites, ayudas y descargas en el SDK

## Contexto
Continúa [[0091-video-service-cliente-es-el-sdk-oficial]] y [[0092-video-service-sdk-0-2-0-subtitulos-y-transcripcion-bajo-demanda]]. Rama `feat/video-sdk-0.3.0`, sin fusionar ni desplegar. Plan: `docs/superpowers/plans/2026-10-30-video-sdk-0.3.0.md`. La SDK 0.3.x absorbe código que AV mantenía a mano.

## Decisión
1. **Límites en el SDK:** `forConfig` fija `maxResponseBytes` (256 KB) y el `request-timeout` pasa a ser un **plazo total** hasta el último byte. `request-timeout` debe ser positivo (si no, el arranque falla).
2. **Descargas de artefactos en el SDK:** `downloadArtifact(analysis, kind, maxBytes)` con `ArtifactPolicy` (`timeout` = `knowledge.downloadTimeout`, `trustOrigin(deliveryOrigin)`). Bytes crudos, incluido el Markdown.
3. **Historia:** la 0.3.0 solo ofrecía `downloadKnowledge`/`downloadChunks` tipadas (sin Markdown, pierden `inputs` y campos extra, fallan enteras por una línea mala, un único `maxBytes`). El brief suponía una API que no existía; se comprobó **leyendo el código del SDK** y se pidió la pieza que faltaba. La 0.3.1 (tag `sdk-java-0.3.1`, commit `5f0738d`, en `backend/libs-repo`, no publicada) trae la descarga cruda. Por eso la descarga esperó a la 0.3.1.
4. **Se queda en AV:** validación de `knowledge.json` y `chunks.jsonl`, topes por artefacto, conteo de líneas inválidas, Markdown opcional, mapeo de errores (nombre + estado + código). La clasificación de transitorios es ahora `e.isTransient()` del SDK.
5. **Borrado:** `VideoServiceTransport.downloadArtifact`, `ArtifactUrlPolicy` y sus pruebas en `VideoServiceTransportTest` (queda `headStatus`).
6. **Iframe:** el `src` usa `embedUrl` (forma del contrato) y `base` para `setSource`; una prueba fija la igualdad con la SDK.

## Consecuencias (cambios de comportamiento aceptados)
- La SDK acepta literales IP públicas con `https`; el código viejo de AV rechazaba todo literal.
- `RESPONSE_TOO_LARGE` es un código definitivo con estado 0 y texto fijo en `describe()`.
- Las pruebas con fakes comparten origen API y entrega, así que los artefactos son de confianza vía el origen de la API; `trustOrigin(entrega)` se prueba con un origen aparte.
- Pendiente: distinguir techo de plataforma y de proyecto (ver [[backlog]]). Estado en [[estado-actual]].
