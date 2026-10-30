---
tipo: adr
estado: aceptada
fecha: 2026-10-29
tags: [decision, video, media, video-service, aula, miniaturas, mini-reproductor, csp, bundle]
---

# ADR-0093: Aula cómoda: póster en endpoint aparte y mini reproductor solo con CSS

## Contexto
Continúa [[0092-video-service-sdk-0-2-0-subtitulos-y-transcripcion-bajo-demanda]]. Rama `feat/aula-video-comodo` (commits `f4797dd3` a `bcd8ea29`), sin fusionar ni desplegar. Diseño: `docs/superpowers/specs/2026-10-29-aula-video-comodo-diseno.md`. Dos mejoras de lectura: miniaturas con avance en el índice del aula y un mini reproductor flotante al leer bajo el vídeo.

## Decisión
1. **El póster va en un endpoint aparte:** `GET /courses/{courseId}/material/video-posters` (respuesta `{"posters": {itemId: url}}`, `Cache-Control: no-store`). Motivo: el token firmado de la URL autoriza **todos los recursos del vídeo, el original incluido**; por eso no puede viajar en la carga compartida del material, que ven más actores y se cachea. La URL del póster es `<delivery>/p/<projectId>/<exp>/<sig>/<vid>/poster.jpg`.
2. **URL estable por hora:** `exp` = inicio de la hora UTC siguiente + `app.media.videoservice.poster-validity`; el navegador y las cachés la reutilizan dentro de la hora. La validez se acota a `[PT1H, PT23H]` (por defecto `PT3H`; el arranque falla fuera de rango) y `exp` se recorta a `now + 24 h`. Los ítems que comparten vídeo reciben la misma URL; la visibilidad sigue las reglas del material (editor ve todo; el resto solo sección e ítem vivos).
3. **CSP:** `img-src` incluye `VIDEO_SERVICE_ORIGINS` (`proxy.ts`, filtrado `strictHttps` como el CDN de medios).
4. **Mini reproductor solo con CSS:** `DockedPlayer` cambia únicamente las clases del contenedor (`fixed`, abajo a la derecha); **el iframe no se mueve ni se remonta**. Se acopla solo tras empezar la reproducción (primer tick) y con el hueco original fuera de vista por arriba. Alcance: servicio de vídeo y S3 nativo.
5. **Presupuesto de bundle:** la excepción de `/tenant/courses/[id]` sube de 318 a 319 KB (decisión del Ruling; todo se monta al cargar, así que no se puede diferir con carga perezosa). Queda **sin margen**.

## Consecuencias
- Un token de alcance solo-póster haría falta del servicio de vídeo; hoy la capacidad completa va en cada URL (ver [[backlog]]).
- Si el póster caduca o falla, la miniatura pide refrescar la lista una vez (con freno de 2 s).
- Un vídeo en varios ítems comparte póster; la disponibilidad de `poster.jpg` en vídeos antiguos no está verificada.
- Antes de desplegar: reconstruir backend y redesplegar los Workers; sin variable nueva ni migración. Ver [[estado-actual]].
