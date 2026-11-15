---
tipo: adr
estado: aceptada
fecha: 2026-11-14
tags: [decision, frente-e, xapi, lrs, hoja-de-ruta, aplazado, a-discutir]
---

# ADR-0119: xAPI queda aplazado hasta definir qué herramientas enviarían sentencias

## Contexto

La [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]] ponía como entrega 5 del frente E un **LRS mínimo de xAPI**:

- recursos de sentencias y de estado;
- los verbos `completed`, `passed` y `scored` actualizan el progreso y el calificador cuando el objeto es una actividad del curso;
- los paquetes TinCan reutilizan el alojamiento de SCORM.

«Cumplido» (tarjeta 2) significaba: una herramienta externa envía sentencias xAPI que se ven en el progreso del estudiante. Límite declarado: LRS funcional, sin la conformidad completa de ADL; cmi5 fuera.

Al aplazar LTI en [[0118-lti-aplazado-hasta-definir-las-herramientas]] quedó claro que xAPI tiene la misma duda de fondo: **qué herramienta externa enviaría sentencias** en el primer uso. El usuario decidió (2026-11-14) aplazarlo también, solo en la memoria («Si por E5, xAP también aplazarlo»).

## Decisión

- **xAPI no se diseña ni se construye ahora.** Pasa a ser una característica **a discutir**, sin fecha.
- La tarjeta 2 de la hoja de ruta («xAPI y LTI 1.3») queda **sin cumplir entera** hasta retomar al menos una de las dos.
- El frente E se da por cerrado en lo construible hoy: calificador, cuestionarios y SCORM (entregas 1 a 3).
- No se escribe spec ni plan.

## Lo que hay que decidir al retomarlo

1. **Qué emisores** (por nombre): una herramienta de autor que publique en TinCan o cmi5, H5P, un simulador, una aplicación propia. Define todo lo demás.
2. **Si basta con paquetes TinCan alojados** (el reproductor de SCORM sirviendo el `tincan.xml`) o hace falta un LRS abierto a herramientas de fuera.
3. **Cómo se autentica el emisor:** credenciales Basic por actividad, token corto firmado en el lanzamiento (como el de SCORM), o OAuth. Afecta a la superficie expuesta.
4. **Identidad del actor:** `account{homePage, name}` con el id interno, o `mbox` con el correo. El correo es dato personal que sale hacia la herramienta.
5. **Qué verbos cuentan** para progreso y nota, y cómo se asigna una sentencia a una actividad del curso (IRI del objeto).
6. **Si cmi5 entra.** Hoy está fuera; algunas herramientas de autor solo publican en cmi5 y no en TinCan.
7. **Retención y volumen** de sentencias: crecen rápido y van en el respaldo.

## Lo que ya se sabe (2026-11-14)

- **Código:** no hay nada de xAPI.
  - La nota entraría por el puerto común `grading`, como tareas, cuestionarios y SCORM.
  - El reproductor de SCORM ([[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]]) ya aloja paquetes en `aulas-contenido.kiwikoders.com` con token firmado en la ruta; TinCan podría reutilizar ese alojamiento y ese token.
- **Moodle (referencia):**
  - `lib/xapi` es un LRS mínimo usado sobre todo por `mod_h5pactivity`; las sentencias llegan por el servicio `core_xapi_statement_post`.
  - Rechaza un `object.id` que no sea IRI y genera el IRI desde el contexto de la actividad. Observado en [[moodle-ejecucion-actividades-contenido-externo]].
  - El catálogo de herramientas lo pone como prioridad media, «fase 2», junto a H5P ([[moodle-admin-tools-catalogo]]).
- **Alcance ya fijado por la hoja de ruta:** sin conformidad completa de ADL; cmi5 fuera.

## Consecuencias

- La tarjeta 2 no se puede afirmar mientras xAPI y LTI sigan aplazados.
- Retomarlo empieza por la pregunta 1, dentro de un diseño nuevo (brainstorming → spec → plan). Conviene retomarlo junto a LTI si las mismas herramientas resuelven las dos preguntas.
- Si aparece H5P como necesidad, es el camino más probable para xAPI (igual que en Moodle).
- Queda en el [[backlog]] como «a discutir».
