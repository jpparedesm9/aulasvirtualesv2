---
tipo: adr
estado: reemplazada
fecha: 2026-10-06
tags: [decision, moodle, arquitectura]
---

# ADR-0005: Gradebook como proyección de eventos y intentos como log

## Contexto
Moodle publica notas con `grade_update` y modela intentos como pasos append-only con preguntas versionadas ([[moodle-libro-calificaciones]], [[moodle-motor-preguntas]]).

## Decisión
Actividades emiten eventos de calificación; el gradebook los consume y recalcula de forma asíncrona; nota bruta y penalización separadas; preguntas = identidad + versión inmutable; intento = `attempt_step` append-only. DDL en [[moodle-evaluacion-modelo-postgresql]].

## Consecuencias
Auditabilidad y recálculo reproducible; coste: más tablas y consistencia eventual.

Relacionado: [[moodle-sintesis-nueva-plataforma]] · [[moodle-00-mapa]] · [[decisions/README|ADR]]

> [!note] Reemplazada (2026-11-12)
> El calificador real lo decide [[0115-calificador-totales-calculados-dos-metodos-y-foto-al-cerrar]]: celdas guardadas y totales calculados al pedirlos, no una proyección asíncrona.
