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

## En curso
- Revisión de los ADR propuestos y definición del alcance del MVP.

## Bloqueos
- Ninguno.

Relacionado: [[00-index]] · [[objetivos]] · [[backlog]]
