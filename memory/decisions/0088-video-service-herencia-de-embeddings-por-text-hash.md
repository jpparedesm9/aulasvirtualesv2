---
tipo: adr
estado: aceptada
fecha: 2026-10-27
tags: [decision, video, media, video-service, conocimiento, embeddings]
---

# ADR-0088: Al reingestar el conocimiento, el trozo con el mismo `text_hash` hereda su embedding

## Contexto
El servicio reanaliza con un nuevo `arev`; casi todo el texto de los trozos no cambia. Reembeber cada vez cuesta dinero y tiempo. El diseño ([[0084-proveedor-de-video-propio-video-service]]) lo dejaba abierto.

## Decisión
La ingesta transaccional de un `arev` nuevo copia el embedding del trozo saliente con **idéntico `text_hash`** (1:1); si el texto cambia, el embedding se borra y el programador lo recalcula con `AiGateway.embed`. Un `knowledge.json` de otro `arev` o líneas corruptas de `chunks.jsonl` se descartan sin dejar la ingesta a medias.

## Consecuencias
- Menos llamadas de embeddings; búsqueda consistente durante la reingesta.
- Un `chunks.jsonl` con 0 líneas válidas guarda el conocimiento con 0 trozos y borra los anteriores (menor diferido en [[backlog]]).
