---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, arquitectura]
---

# ADR-0001: Monolito modular con bounded contexts

## Contexto
Moodle es un monolito de ~1,5 M LOC con acoplamiento por globales y convenciones de nombres ([[moodle-arquitectura-core]]). Un equipo pequeño no justifica microservicios.

## Decisión
Spring Boot como monolito modular (Spring Modulith) con 12 contextos (identity, access, catalog, enrollment, learning, assessment, gradebook, content, communication, insight, integration, platform), eventos internos con outbox y un esquema PostgreSQL por módulo.

## Consecuencias
Fronteras verificables por tests; posible extracción futura de módulos; coste: disciplina para no cruzar esquemas.

Relacionado: [[moodle-sintesis-nueva-plataforma]] · [[moodle-00-mapa]] · [[decisions/README|ADR]]
