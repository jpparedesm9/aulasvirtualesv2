---
tipo: adr
estado: aceptada
fecha: 2026-10-10
tags: [decision, ia, capacidad, postgres, concurrencia]
---

# ADR-0033 — Cupo global de concurrencia por modelo en Postgres (leases + LISTEN/NOTIFY)

## Contexto
DeepInfra admite ~200 llamadas simultáneas por modelo y cuenta (no 200 por segundo); por encima responde 429. El backend corre con N réplicas (compose) o autoescalado (Cloud Run): un semáforo por réplica no suma bien. No hay Redis.

## Decisión
- Semáforo local justo por modelo (acota hilos que tocan la BD, sin conexión mientras esperan) + lease en `ai_lease` tomado en una transacción corta con `pg_advisory_xact_lock` por modelo.
- Liberar = `DELETE` + `NOTIFY ai_lease`; un oyente por proceso (conexión propia fuera de Hikari) despierta a los que esperan; sondeo de seguridad de 1 s. El cupo despierta **de uno en uno con un contador de generación** (no `notifyAll`) para no vaciar el pool al liberar.
- Lease con `expires_at` derivado del plazo del proveedor (fórmula más abajo) y calculado con el reloj de la BD: una réplica muerta no deja cupo bloqueado. El cupo es parametrizable por modelo desde el portal.
- `AiLeases` toma una **conexión nueva del pool Hikari** (`dataSource.getConnection()`, JDBC plano, nunca la enlazada al hilo vía `DataSourceUtils`) con commit manual, solo durante la transacción corta de adquirir o liberar: con `JpaTransactionManager`, un `DataSourceTransactionManager` `REQUIRES_NEW` reutiliza la conexión del llamador y no aísla. Regla: **nunca llamar a `AiCapacity.acquire` dentro de una transacción abierta** (`AiGateway.chat/embed` lo comprueban y lanzan `IllegalStateException`). El TTL del lease se deriva del plazo del proveedor (primario `plazo × 2 + fast_fail + 5 s`, respaldo `plazo + 5 s`) y el semáforo local se rehace al ver otro cupo.
- El breaker caduca la prueba en media apertura (`probeUntil`) si nadie registra su resultado.

## Consecuencias
- Dos consultas cortas por llamada al LLM (irrelevantes frente a segundos de inferencia). Una conexión extra por proceso para el oyente (fuera del pool), más una del pool Hikari tomada solo durante la transacción corta de adquirir o liberar.
- Tras un pooler en modo transacción, `LISTEN` no funciona: `AI_LISTENER_ENABLED=false` y la cola vive del sondeo.
- Pendiente: liveness del oyente `LISTEN` ([[backlog]]).

Relacionado: [[0032-gateway-ia-un-solo-punto-de-entrada]]

## Enmienda 2026-10-14
Con la cadena de modelos y el desborde inmediato ([[0064-gateway-ia-multiproveedor-cadena-y-desborde]]):
- **Fórmula del TTL del lease:** depende de si otro candidato sigue en la cadena. Un primario con un respaldo detrás usa `plazo + 5 s` (no reintenta el mismo modelo); el último candidato conserva `plazo × 2 + fast_fail + 5 s`.
- **Los que esperan ya no se atienden en estricto FIFO:** un recién llegado puede adelantarse a quien espera en la pasada de espera; lo acota `maxWait`.
- **Pista de saturación:** cada proceso recuerda qué modelos acaban de estar llenos (y los enfriados por 429) para saltarlos sin ir a la BD.
