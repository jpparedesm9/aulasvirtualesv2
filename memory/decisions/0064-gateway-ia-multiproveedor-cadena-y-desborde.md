---
tipo: adr
estado: aceptada
fecha: 2026-10-14
tags: [decision, ia, anthropic, cadena, desborde, capacidad, gateway]
---

# ADR-0064 — Gateway de IA multiproveedor: cadena ordenada y desborde por cupo

## Contexto
El gateway ([[0032-gateway-ia-un-solo-punto-de-entrada]]) tenía dos proveedores (DeepInfra y Bedrock) y, por sección, un modelo primario con un único respaldo que solo se usaba tras un fallo. En los picos (muchos docentes generando contenido a la vez) el primario llegaba a su cupo global ([[0033-cupo-global-de-concurrencia-en-postgres]]) y las llamadas esperaban en cola hasta `AI_BUSY`, aunque hubiera otros modelos con cupo libre. Además se pidió poder usar Claude de Anthropic.

## Decisión
- **Anthropic (Claude) como tercer proveedor**, vía Messages API, solo Chat. **Sin embeddings** (Anthropic no ofrece API de embeddings; Embeddings sigue con un único modelo). La clave y la URL viven solo en los ajustes cifrados del portal (V28 siembra tres modelos Claude **inactivos**); nunca en el repositorio ni en variables de despliegue.
- **Cadena ordenada de hasta 5 modelos por sección** (primario + 4 respaldos, V29 `ai_assignment_model`), **sin pesos**. Embeddings no admite cadena.
- **Desborde por cupo, no balanceo ponderado:** el primario es siempre el preferente; solo si su cupo está lleno (o enfriándose tras un 429, o con el breaker abierto) la llamada pasa de inmediato al siguiente candidato. Así el pico se reparte sin configurar porcentajes. Si todos están ocupados hay una segunda pasada de espera acotada por `maxWait`; no se reintenta el mismo modelo mientras haya otro candidato.
- Mecánica: pasada de desborde con `maxWait=ZERO`, pista de saturación en proceso, enfriamiento tras un 429 con `Retry-After` acotado a 30 s, y pasada de espera sobre los candidatos ocupados que vuelve a barrer en cualquier liberación o cada 1 s. La vista de uso añade `spilloverCalls` y `circuitOpen`; `status()` considera toda la cadena.

## Consecuencias y compromisos
- **La pasada de espera no es FIFO:** un recién llegado puede adelantar a quien espera (el desborde inmediato lo permite); lo acota `maxWait`. Con sobrecarga sostenida, quien llegó antes puede recibir `AI_BUSY` mientras otro posterior es atendido.
- **`ai.queue.fallback_wait_ms` ya no influye en el chat:** queda como ajuste muerto (se mantiene por ahora para no tocar vista de ajustes, pruebas y frontend); un campo del portal que no hace nada hasta retirarlo o reutilizarlo ([[backlog]]).
- **La pista de saturación es por proceso:** cada réplica la aprende por su cuenta; no se comparte en Postgres. Las pistas que saltan un candidato escriben filas `ai_call` BUSY, así que su volumen sigue la tasa de peticiones en el pico.
- **Sin equidad por institución:** una sola institución puede ocupar todo el cupo de un modelo y dejar en cola a las demás. Idea futura: máximo 25 % del cupo por institución.
- **`AiCatalog` lee asignación y cadena en dos sentencias** (caché de 30 s): otra réplica podría cachear cadena nueva con primario viejo hasta 30 s. Pendiente leerlo en una sola instantánea.
- **`status()` ignora el breaker:** informa la disponibilidad por cadena y cupo, no por el estado del circuito.
- **V28/V29 no son aditivas:** el backend anterior no puede leer el catálogo tras migrar (filas `ANTHROPIC`, columna `fallback_model_id` eliminada); desplegar parando/reemplazando todas las réplicas a la vez con un `pg_dump` previo, y deshacer = restaurar el dump o SQL inverso (ver `docs/deploy.md` §21).
- La fórmula del TTL del lease cambia (ver la enmienda de [[0033-cupo-global-de-concurrencia-en-postgres]]); la caché de IA ([[0034-cache-de-ia-en-postgres]]) no cambia.

Relacionado: [[0032-gateway-ia-un-solo-punto-de-entrada]] · [[0033-cupo-global-de-concurrencia-en-postgres]] · [[0034-cache-de-ia-en-postgres]]
