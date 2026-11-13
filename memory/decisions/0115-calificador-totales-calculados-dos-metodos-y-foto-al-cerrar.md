---
tipo: adr
estado: aceptada
fecha: 2026-11-12
tags: [decision, frente-e, calificador, libro-de-notas, moodle, certificados]
---

# ADR-0115: Calificador: totales calculados al pedirlos, dos métodos y foto al cerrar

## Contexto
Los clientes de la plataforma usan Moodle; Aulas Virtuales se presenta como la alternativa eficiente. El frente E de [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]] empieza por el calificador, base de cuestionarios, SCORM, LTI y xAPI. Hoy solo la tarea tiene nota y no hay libro del curso. Investigación sobre el libro de Moodle: `docs/superpowers/specs/2026-11-12-frente-e-calificador-investigacion-moodle.md`. Spec aprobada: `docs/superpowers/specs/2026-11-12-frente-e-calificador-diseno.md`. El usuario delegó el diseño («propón lo que consideres mejor»).

## Decisión
- **Celdas guardadas, totales calculados al pedirlos** con una función pura: nunca hay totales desactualizados ni recálculos (la mayor queja de Moodle). Las tareas siguen siendo la fuente de su nota; el libro la lee por un puerto único que usarán las próximas fuentes.
- **Dos métodos:** «Suma de puntos» (solo ítems) y «Porcentajes» (ítems o categorías; deben sumar exactamente 100 %, validado al guardar).
- **Estructura:** bloques de evaluación (trimestres, parciales) o categorías libres, hasta dos niveles; plantilla opcional de la institución; escala sobre 10 o 100, nota mínima y equivalencias cualitativas.
- **Una sola regla de vacías:** pendiente no cuenta; cerrada sin entrega = 0; exonerado no cuenta (y cuenta como resuelto/completado para certificados).
- **Publicación** solo de notas manuales y cualitativas; la nota oficial es la que ve el estudiante (solo lo publicado), y es la que usan los certificados.
- **Cerrar un bloque o el curso** guarda una foto que manda desde entonces; no se cierra con entregas sin calificar; cerrar en todo un periodo empareja por identificador de plantilla.
- **Acciones del personal sobre todo el curso no emiten certificados** solas (como [[0113-certificados-emision-por-cola-de-actos-y-un-solo-dia-impreso]]).
- **El frente E se reparte:** E1 calificador, E2 cuestionarios (nuevo), E3 SCORM, E4 LTI con notas, E5 xAPI.

## Alternativas descartadas
- Totales guardados con cola de recálculo (como Moodle): estados sucios y totales atrasados.
- Copiar el modelo completo de Moodle (8 métodos, fórmulas): hereda su complejidad.
- Ocultar también las notas de las tareas: haría depender la tarea del libro.

## Consecuencias
- Reemplaza la propuesta [[0005-evaluacion-proyeccion]] (el libro no es una proyección asíncrona: lee las fuentes y calcula al momento).
- ★ Con el libro por defecto, la nota de los certificados incluye todas las tareas del curso, no solo las obligatorias.
- ★ Con la aprobación activa, **una tarea sin fecha y no obligatoria deja la nota «al día», no definitiva**: nunca se cierra, así que quien no la entregó la tiene pendiente. Personas que hoy figuran «Cumple» en la aprobación pueden pasar a «En curso» tras desplegar, hasta que entreguen, se las exonere en el libro o la tarea reciba una fecha. Consulta previa y aviso a las instituciones en `docs/deploy.md` §45.
- La plantilla de la institución solo se aplica sola a los cursos creados después de guardarla (oyente de `CourseCreated`); un curso que ya existía sigue con «Suma de puntos» (spec §5), y su nota y sus certificados no cambian al guardar una plantilla; la aplica a mano con «Aplicar la plantilla» (Ruling 8 revisado).
- Con el curso (la raíz) cerrado, una tarea obligatoria que la foto del curso dejó sin entrega cuenta como resuelta para la aprobación; la foto de un bloque sola no (Ruling 43).
- Quien no tiene foto de un bloque cerrado (se matriculó después del cierre) sí se califica allí; quien la tiene sigue bloqueado con `GRADEBOOK_BLOCK_CLOSED` (Ruling 44).
- Quedan para después: examen supletorio, importar desde Moodle, XLSX y libretas PDF.
