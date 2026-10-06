---
tipo: backlog
actualizado: 2026-10-06
tags: [tarea, backlog]
---

# Backlog

Cada tarea es una nota `tasks/NNNN-titulo.md` con properties `tipo: tarea`, `estado`, `fecha`, `tags`. Ver la vista en [[dashboard.base|Dashboard]].

## Ejecutar el plan de la base backend
- Tareas 1–14 de `docs/superpowers/plans/2026-10-06-base-plataforma-multitenant.md` (método de ejecución por decidir: subagentes o inline).

## Ideas iniciales
- Definir alcance del MVP ([[objetivos]]).
- Crear estructura monorepo (backend Spring Boot, frontend Next.js).

- Revisar y aceptar/rechazar ADR 0001–0005 (ver [[moodle-sintesis-nueva-plataforma]]).
- Definir contrato `ActivityType` y bus de eventos ([[moodle-actividad-como-plugin]]).
- Diseñar DDL de identity/access/catalog/enrollment a partir de [[moodle-contextos-roles-capabilities]] y [[moodle-matricula-enrol]].
- Convertir las historias de [[moodle-flujos-funcionales-por-rol]] en épicas del MVP.
- Portar los casos dorados verificados a JUnit ([[moodle-validacion-calificaciones-casos-dorados]], [[moodle-validacion-permisos-restricciones-finalizacion]]).
- Montar escenario de carga reproducible (k6/Gatling) con la mezcla de [[moodle-prueba-carga-capacidad]].
- Revisar ADR 0006–0009 y decidir qué trampas de Moodle se copian o se corrigen.
- Integrar `golden/*.json` en la suite JUnit/Vitest ([[moodle-golden-fixtures-guia]]) y decidir el modo por defecto (ADR 0011).
- Fijar presupuesto de bundle y pruebas a11y en CI (ADR 0010).
- Revisión legal de reutilización de ideas/fixtures (ADR 0012).
- Estudios pendientes (ver huecos en [[moodle-requisitos-verificados-y-cobertura]]): carga real de Moodle, plugins de terceros, Moodle 5.1+.

Volver a [[00-index]] · [[estado-actual]]
