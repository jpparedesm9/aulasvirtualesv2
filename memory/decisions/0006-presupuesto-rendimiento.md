---
tipo: adr
estado: propuesta
fecha: 2026-10-06
tags: [decision, moodle, rendimiento]
---

# ADR-0006: Presupuesto de rendimiento medido en CI

## Contexto
Moodle gasta ~93 ms de CPU, ~55 transacciones, ~7 000 filas leídas y 1,4 conexiones nuevas por petición; escribe en peticiones de lectura y su login cuesta ~0,2 s de CPU ([[moodle-prueba-carga-capacidad]]). Escala por CPU, no por workers.

## Decisión
Fijar presupuestos: ≤15 ms de CPU y ≤10 consultas por petición de lectura, pool de conexiones, lecturas sin escritura transaccional (log/visitas por evento asíncrono), sesiones/JWT fuera del hash lento y cola de admisión para el login y el intento de examen. Mantener una prueba de carga reproducible (k6/Gatling) con la mezcla observada (28 % dashboard, 30 % curso, 14 % cuestionario) y medir CPU exacta por proceso.

## Consecuencias
Capacidad predecible y regresiones detectadas en CI; coste: mantener el escenario de carga y la instrumentación desde el MVP.

Relacionado: [[moodle-requisitos-verificados-y-cobertura]] · [[moodle-sintesis-nueva-plataforma]] · [[decisions/README|ADR]]
