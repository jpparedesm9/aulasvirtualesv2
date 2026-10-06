---
tipo: estado
proyecto: "Aulas Virtuales v2"
estado: idea
actualizado: 2026-10-06
tags: [contexto, estado]
---

# Estado actual

Proyecto en fase de **idea**. Repositorio vacío; solo se definió el stack base (Spring Boot, PostgreSQL, Next.js desplegable en Cloudflare Pages) y el propósito: un entorno de educación virtual.

## Hecho (2026-10-06)
- Estudio de **Moodle 5.0.11** desde su código fuente: 44 notas en `knowledge/moodle/` (arquitectura, identidad/roles/matrícula, cursos, actividades, evaluación, integración, datos/operación/seguridad). Entrada: [[moodle-00-mapa]]; conclusiones: [[moodle-sintesis-nueva-plataforma]].
- ADR 0001–0005 en estado *propuesta* (monolito modular, PostgreSQL con integridad real, permisos por contexto, actividades como SPI, gradebook como proyección).

- Laboratorio: Moodle 5.0.11 instalado y ejecutado (PostgreSQL 16); 45 capturas, huella de BD por flujo, historias de usuario por rol y catálogo de ajustes ([[moodle-laboratorio-ejecucion-real]]).

- Pase profundo (21 notas leídas en código) y **experimentos en vivo**: carga y capacidad, cron, validación de 222 casos dorados (gradebook, permisos, restricciones, finalización), actividades, API/REST v2/LTI y backup/restore. Cierre y huecos: [[moodle-requisitos-verificados-y-cobertura]].
- ADR 0006–0009 propuestos (rendimiento, API, export/clonación de curso, casos dorados).

## En curso
- Revisión de los ADR propuestos (0001–0009) y definición del alcance del MVP.

## Bloqueos
- Ninguno.

Relacionado: [[00-index]] · [[objetivos]] · [[backlog]]
