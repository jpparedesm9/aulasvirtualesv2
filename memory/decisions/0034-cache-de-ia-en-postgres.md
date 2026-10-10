---
tipo: adr
estado: aceptada
fecha: 2026-10-10
tags: [decision, ia, cache, postgres, costos]
---

# ADR-0034 — Caché de IA en Postgres: chat determinista por institución, embeddings globales, prompt caching del proveedor

## Contexto
Muchas instituciones repetirán prompts idénticos (deterministas) y reindexarán el mismo texto. Pagar dos veces lo mismo no escala. No hay Redis.

## Decisión
- `ai_chat_cache` bajo RLS (lleva texto): solo `cacheable && temperature == 0`, clave SHA-256 canónica, TTL configurable (0 = apagada). Queda fuera del respaldo por institución (caché re-derivable).
- `ai_embedding_cache` global sin texto (hash + vector), TTL configurable.
- Mensajes `stable` primero → `cachePoint` en Bedrock Converse; DeepInfra aprovecha la caché de prefijo automática. `cachedTokens` del `usage` del proveedor se registra y se cobra a precio de caché.
- Barrido cada 10 min **por institución** en la caché de chat: con `FORCE ROW LEVEL SECURITY` un barrido global no ve filas.
- El registro de uso (`ai_call`) cuenta como descartadas las filas de un lote cuya inserción falla (no reencola).

## Consecuencias
- Una respuesta de respaldo nunca se cachea bajo la clave del primario.
- Cambiar el modelo de embeddings invalida el índice: queda para la fase RAG.
- Los tests deben leer `ai_chat_cache` como tenant (RLS).

Relacionado: [[0032-gateway-ia-un-solo-punto-de-entrada]] · [[0033-cupo-global-de-concurrencia-en-postgres]]
