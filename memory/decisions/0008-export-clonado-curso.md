---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, backup]
---

# ADR-0008: Exportación, importación y clonación de curso como capacidad de dominio

## Contexto
El backup/restore de Moodle con datos de usuario no escala (restore de 1 506 usuarios y 2 301 intentos: 455–515 s, ~400 k consultas), no tiene rollback ni reanudación y su round-trip falla en PostgreSQL; la copia de curso reutiliza ese motor ([[moodle-ejecucion-backup-restore]], [[moodle-ejecucion-copia-reset-borrado]]).

## Decisión
Formato de intercambio de curso versionado (JSON/ZIP) y esquema estable, importación **transaccional y reanudable** con progreso real y mapa de IDs persistido, clonación de estructura **directa en BD** (sin pasar por ficheros) y datos de usuario solo por exportación explícita y por lotes. Papelera como *soft delete* con restauración probada.

## Consecuencias
Operaciones de curso escalables y recuperables; coste: definir y versionar el formato de dominio.

**Actualización 2026-10-07:** el respaldo/restauración de **toda la institución** ya está implementado ([[0024-respaldo-nativo-institucion]]); la exportación/clonación **por curso** sigue pendiente.

Relacionado: [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]] · [[decisions/README|ADR]]
