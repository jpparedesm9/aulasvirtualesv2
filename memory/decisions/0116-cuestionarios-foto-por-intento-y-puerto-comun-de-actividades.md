---
tipo: adr
estado: aceptada
fecha: 2026-11-13
tags: [decision, frente-e, cuestionarios, banco-de-preguntas, moodle, calificador, certificados]
---

# ADR-0116: Cuestionarios: foto de la pregunta por intento, nota calculada al pedirla y puerto común de actividades

## Contexto
Esta es la entrega 2 del frente E ([[0115-calificador-totales-calculados-dos-metodos-y-foto-al-cerrar]]). Hoy la plataforma evalúa solo con tareas y foros.

El usuario delegó el diseño. Su referencia es Moodle, mejorado donde se pueda («si estamos mejorando moodle mucho mejor»), y el objetivo es el primer uso real. Las preguntas se escriben a mano o se importan de Moodle (XML y GIFT).

La spec aprobada está en `docs/superpowers/specs/2026-11-13-frente-e-entrega-2-cuestionarios-diseno.md`. La referencia de Moodle está en [[moodle-cuestionario]], [[moodle-banco-preguntas]] y [[moodle-motor-preguntas]].

## Decisión
- **Módulo `quiz` propio con el patrón de la tarea.** El cuestionario es un ítem `QUIZ` del material, con tablas propias. El banco de preguntas es por curso y tiene categorías de un solo nivel.
- **Foto de la pregunta por intento.** Al empezar un intento se copia cada pregunta, con su clave. No hay tabla de versiones:
  - Los intentos nuevos usan la versión vigente.
  - «Recalificar», con vista previa, es la única forma de cambiar intentos pasados.
  - Una respuesta calificada a mano no cambia al recalificar.
- **La nota se calcula al pedirla.** Se calcula a partir de los intentos (más alta, promedio, primero o último), reescalada a la nota del cuestionario. No se guarda una nota por persona.
- **Ocho tipos:** opción múltiple de una o varias respuestas, verdadero o falso, respuesta corta (con opción de ignorar tildes), numérica (acepta coma decimal), emparejar, ordenar y ensayo manual. Además hay texto informativo. Cada tipo corrige con una función pura.
- **Tiempo controlado por el servidor.** El intento se envía solo al llegar su hora límite, nunca queda «abandonado». Si el periodo del curso se cierra, los intentos en curso se envían con lo guardado.
- **Puerto común de actividades en el calificador.** Reemplaza la dependencia directa de la tarea. Cada actividad da sus columnas (con tipo y desde cuándo las ven los estudiantes) y sus celdas en lote.
- **Ocultación por columna.** «Nota después del cierre» oculta la columna entera hasta el cierre general, así que la nota oficial nunca usa una nota que el estudiante no ve.
- **No se cierra un bloque con un cuestionario abierto** para alguien, ni con intentos por calificar.
- **Certificados:** miran actividades calificables (tarea o cuestionario), no solo tareas. El barrido de cierres pasa a ser por persona cuando hay excepciones y, al cierre, revisa también a quien rindió.

## Alternativas descartadas
- **Copiar la arquitectura de Moodle** (banco y motor separados, registro de cada acción, comportamientos como extensiones): el doble de trabajo sin beneficio para el primer uso.
- **Construir primero un motor genérico de actividades** ([[0004-actividades-como-plugins]]): obliga a rehacer tarea y foro, que ya están en producción.
- **Ocultar la nota por persona hasta su cierre propio:** no encaja con el libro de E1, que oculta por columna.
- **Fijar la versión de la pregunta por casilla** con tabla de versiones: más esquema y flujo para un caso raro (editar a mitad de examen).

## Consecuencias
- El puerto común deja preparado el camino para SCORM, LTI y xAPI (E3–E5).
- ★ Si un docente edita una pregunta durante un examen, estudiantes del mismo examen pueden ver versiones distintas. El editor lo avisa y ofrece «Guardar como pregunta nueva».
- ★ Un trimestre no se puede cerrar mientras un cuestionario siga abierto para alguien, incluidas las excepciones.
- **Precisado durante la ejecución (2026-11-13; registro `docs/superpowers/plans/2026-11-13-frente-e-entrega-2-cuestionarios-decisiones.md`):**
  - ★ Una columna con «nota después del cierre» no solo queda fuera de la nota oficial: **la deja «no definitiva» hasta el cierre general**, para que un certificado de aprobación (que es una foto) no se emita sin el cuestionario oculto.
  - Las opciones, elementos, enunciados y respuestas de un intento llevan **claves opacas propias del intento**, no los id del banco (el orden correcto de «Ordenar» se filtraba por ellos).
  - Ser un ítem `QUIZ` del material obliga a que la **vuelta atrás borre esos ítems**: la versión anterior no conoce el tipo y la vista del material dejaría de cargar (`docs/deploy.md` §46).
- Quedan en el [[backlog]]:
  - IA para generar preguntas;
  - banco de preguntas de la institución;
  - modo práctica;
  - más tipos de pregunta;
  - LaTeX;
  - navegador seguro y restricción por IP;
  - excepciones por paralelo;
  - exportar a Moodle XML.
