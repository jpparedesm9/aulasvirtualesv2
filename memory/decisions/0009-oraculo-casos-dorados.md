---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, calidad]
---

# ADR-0009: Casos dorados verificados como contrato de pruebas del dominio

## Contexto
Se derivaron y contrastaron con una instancia real 102 subcasos del libro de calificaciones (96 coinciden, 6 corregidos) y 120 de permisos/restricciones/finalización (119 coinciden) ([[moodle-validacion-calificaciones-casos-dorados]], [[moodle-validacion-permisos-restricciones-finalizacion]]).

## Decisión
Portar los casos dorados verificados a JUnit como suite de aceptación del dominio (gradebook, evaluación de permisos, restricciones y finalización), con fixtures JSON y propiedades (monotonía, idempotencia). Las divergencias deliberadas respecto a Moodle se documentan en el propio caso.

## Consecuencias
Regresión fuerte desde el primer módulo y trazabilidad al comportamiento de referencia; coste: mantener los fixtures y decidir qué trampas de Moodle se copian y cuáles se corrigen.

Relacionado: [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]] · [[decisions/README|ADR]]
