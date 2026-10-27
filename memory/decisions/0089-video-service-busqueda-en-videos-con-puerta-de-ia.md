---
tipo: adr
estado: aceptada
fecha: 2026-10-27
tags: [decision, video, media, video-service, busqueda, ia, planes]
---

# ADR-0089: La búsqueda en los vídeos del curso exige el derecho de IA, como el foro

## Contexto
`GET /api/tenant/courses/{id}/videos/search` embebe la consulta y compara con los trozos del curso, igual que la búsqueda semántica del foro ([[0048-busqueda-semantica-del-foro-sin-pgvector]]). La puerta de IA por plan es [[0062-derecho-derivado-tope-de-usuarios-y-puerta-de-ia]].

## Decisión
- La búsqueda replica el gating del foro: sin derecho de IA o con embeddings desactivados responde `503 VIDEO_SEARCH_NOT_READY` (también si aún no hay nada indexado); el programador de embeddings tampoco indexa para instituciones sin IA.
- Campos del resultado `itemTitle`; `limit` máximo 20; `HEAD` también limitado por la tasa.
- El frontend muestra la caja solo si algún ítem visible tiene `video.hasKnowledge` y presenta el 503 como «No disponible todavía».

## Consecuencias
- Una institución sin plan de IA tiene panel de conocimiento pero no búsqueda.
