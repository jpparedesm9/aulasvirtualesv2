---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, arquitectura]
---

# ADR-0003: Permisos por rol × capability × contexto jerárquico

## Contexto
El modelo de Moodle (`context.path`, PROHIBIT > ALLOW, rol por contexto) es el más probado del dominio ([[moodle-contextos-roles-capabilities]]).

## Decisión
Replicar el modelo con tabla `context` (path/ltree), `role`, `capability`, `role_capability`, `role_assignment` con origen (`source_type/source_id`); evaluación en un `PermissionEvaluator` con caché por usuario.

## Consecuencias
Granularidad alta y delegación; coste: cuidar invalidación de caché.

Relacionado: [[moodle-sintesis-nueva-plataforma]] · [[moodle-00-mapa]] · [[decisions/README|ADR]]
