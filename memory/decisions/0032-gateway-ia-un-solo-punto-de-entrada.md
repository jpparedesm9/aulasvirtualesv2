---
tipo: adr
estado: aceptada
fecha: 2026-10-10
tags: [decision, ia, gateway, arquitectura]
---

# ADR-0032 — Un solo punto de entrada a la IA: módulo `ai` con secciones Profesores / Estudiantes / Embeddings

## Contexto
Varios módulos futuros (RAG, chats, tutores) necesitarán IA. Sin una puerta común cada uno elegiría proveedor, credenciales, límites y caché por su cuenta. El superadmin quiere un modelo inteligente para profesores y uno liviano para estudiantes, con respaldo.

## Decisión
- Módulo Modulith `ai` con API pública `AiGateway.chat/embed/status`; los llamadores pasan solo `AiSlot` (TEACHER, STUDENT, EMBEDDING), nunca un modelo.
- Tres secciones globales (proveedor + modelo independientes); catálogo `ai_model` editable y sembrado inactivo hasta «Probar». Profesores y Estudiantes llevan primario + respaldo; **Embeddings no tiene respaldo** (un índice RAG admite un solo modelo): `AiRouter` ignora cualquier respaldo para EMBEDDING, `AiCatalog.assign` lo rechaza con 422 y `embed()` nunca cae a otro modelo.
- Proveedores iniciales: Amazon Bedrock (Converse + InvokeModel) y DeepInfra (API compatible OpenAI). Añadir uno = implementar `ChatProvider`/`EmbeddingProvider`.
- Respaldo (solo chat) cuando el primario está saturado (cola agotada), falla (429/5xx/timeout) o tiene el breaker abierto; después `AI_BUSY` 503 con `Retry-After`.
- Un modelo asignado no cambia de identidad: el portal rechaza (409 `error.ai.model-in-use`) cambiar su `kind` y, si es de Embeddings, su proveedor, id o dimensiones.
- Probar otra URL de DeepInfra exige proponer la clave (`step=config` si no); el audit `ai.test` registra `host=`/`region=` del destino, para que la clave guardada no viaje a un host elegido por el admin.

## Consecuencias
- Un módulo no puede usar un modelo no asignado; el costo y el uso quedan centralizados en `ai_call` (métrica global, fuera de `RlsInvariantTest` y del respaldo por institución).
- `ai_assignment` no lleva `tenant_id` en esta fase (evita RLS y filas globales ocultas); el override por institución llegará con su migración.
- Streaming, pgvector, override por institución y presupuestos quedan para fases siguientes ([[backlog]]).

Relacionado: [[0033-cupo-global-de-concurrencia-en-postgres]] · [[0034-cache-de-ia-en-postgres]] · spec `docs/superpowers/specs/2026-10-10-modulo-ia-proveedores-y-gateway-diseno.md` (§14 enmiendas)
