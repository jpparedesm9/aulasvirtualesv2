---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, arquitectura]
---

# ADR-0002: Modelo de datos con integridad real, jsonb y timestamptz

## Contexto
Moodle no crea FKs, usa EAV, CSV de orden y epoch int por portabilidad entre 5 motores ([[moodle-modelo-datos-catalogo]]).

## Decisión
Solo PostgreSQL: FKs y CHECK reales, `timestamptz`, `boolean`, `jsonb` validado por JSON Schema en lugar de EAV, columna `position` en lugar de CSV, migraciones con Flyway.

## Consecuencias
Integridad garantizada por la BD; se pierde portabilidad (aceptado).

Relacionado: [[moodle-sintesis-nueva-plataforma]] · [[moodle-00-mapa]] · [[decisions/README|ADR]]
