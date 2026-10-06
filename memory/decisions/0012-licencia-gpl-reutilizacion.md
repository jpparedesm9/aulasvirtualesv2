---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, legal]
---

# ADR-0012: Política de reutilización de código y licencia (GPL v3+ de Moodle)

## Contexto
Moodle es GPL v3 o posterior y la marca 'Moodle' está protegida; la política de plugins es ambigua sobre el alcance de la copyleft ([[moodle-profundo-politicas-plugins-licencias]]). Este estudio extrae **ideas, algoritmos observados y casos de prueba**, no código. Nota: no es asesoría legal.

## Decisión
Regla de trabajo: no copiar código de Moodle (ni fragmentos largos de sus tests) a la plataforma nueva; reimplementar a partir de la especificación observada (comportamiento y fixtures propios). Registrar la procedencia de cada fixture como 'observado en Moodle 5.0.11'. Pedir revisión legal antes de publicar o comercializar si se reutiliza cualquier fragmento, y no usar la marca 'Moodle' en el producto.

## Consecuencias
Riesgo de licencia acotado; coste: reimplementación limpia y revisión legal puntual.

Relacionado: [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]] · [[decisions/README|ADR]]
