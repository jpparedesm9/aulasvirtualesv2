---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, dominio]
---

# ADR-0011: Fixtures dorados con modos moodle y recomendado

## Contexto
Los 168 casos dorados verificados (gradebook 107, permisos 22, restricciones/finalización 39) tienen 25 divergencias en las que se recomienda NO copiar el comportamiento de Moodle: ciclos de fórmulas y de condiciones no detectados, referencias colgantes que bajo NOT conceden acceso, `has_capability` verdadero con matrícula suspendida, keephigh ignorado en silencio, etc. ([[moodle-golden-fixtures-guia]]).

## Decisión
Mantener los fixtures JSON (`attachments/moodle-lab/golden/`) con dos expectativas: `esperado` (lo que hace Moodle) y `esperado_recomendado` (lo que exige la plataforma). La suite JUnit se ejecuta por defecto en modo `recomendado` y en modo `moodle` solo para el subconjunto de compatibilidad (p. ej. migración). Toda divergencia nueva se registra en el propio caso con justificación.

## Consecuencias
Compatibilidad medible y mejoras explícitas; coste: mantener dos expectativas en los casos divergentes.

Relacionado: [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]] · [[decisions/README|ADR]]
