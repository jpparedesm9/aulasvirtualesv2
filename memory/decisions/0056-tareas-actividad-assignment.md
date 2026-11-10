---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, tareas, assignment, material, storage, respaldos, notificaciones]
---

# ADR-0056 — Tareas como actividad `assignment`

## Contexto
Primera actividad calificable del LMS: el estudiante entrega texto, enlace y/o archivos y el docente califica. Spec `docs/superpowers/specs/2026-10-13-tareas-design.md`, plan `docs/superpowers/plans/2026-10-13-tareas.md`. Rama `feat/tareas`, migración **V24** (nunca desplegada, editable en sitio).

## Decisión
- **Mismo patrón que el foro:** el ítem es de material (`ItemKind.ASSIGNMENT`, `ItemKind.isActivity`) y se crea/renombra/borra con las sobrecargas `Materials.*(…, ItemKind)` ([[0045-invariantes-del-ciclo-de-vida-de-la-actividad]]). La configuración vive en `assignment_activity` (1:1 con el ítem, `ON DELETE CASCADE`).
- **Evento público `material.ItemDeleting`**, publicado ANTES de la cascada, para que un módulo que posee recursos externos (aquí los objetos S3 de las entregas) pueda recogerlos mientras las filas aún existen. Un listener posterior a la cascada ya no vería qué borrar.
- **Calificar = `course:update`** (la misma capacidad que editar el curso); queda reservada una futura `assignment:grade` ([[backlog]]).
- **Un intento reemplazable hasta que se califica.** «Devolver» quita nota, comentario y calificador y desbloquea el reemplazo; `late` es **pegajoso** (una entrega marcada tardía no vuelve a puntual al reemplazarla dentro del plazo).
- **Fronteras de la ventana:** `NOT_OPEN` antes de `open_at`; `due_at` exacto = a tiempo (`OPEN`); pasado `due_at` = `LATE`; `cutoff_at` exacto = `LATE` (aún se acepta); pasado `cutoff_at` = `CLOSED`. Fechas nulas = sin límite. El **servidor es la autoridad de la ventana** (`dto.window`); el cliente no la adelanta con su reloj y relee la tarea UNA vez poco después de cada frontera.
- **Orden de bloqueos** (entrega, calificación y edición): ítem `FOR KEY SHARE` → configuración → fila del entregador → assets. El borrado toma el ítem `FOR UPDATE`, así que nunca se cruza con una entrega en curso.
- **`assignment_submission_file.asset_id` es FK a `asset`** (v1: `NO ACTION`; las filas de archivo se borran antes que los assets). Los assets `ASSIGNMENT_SUBMISSION` son privados y su propósito tiene tope propio (`app.storage.assignment.max-upload-bytes`, 25 MiB, nunca más que el técnico del PUT); el tope efectivo se expone en `GET …/assignments/limits` para el diálogo del docente.
- **Barrido de huérfanos cada 24 h** (`AssignmentJobs`): assets de entrega subidos que nunca se adjuntaron a una entrega, borrados bajo el mismo bloqueo asesor que la entrega y tras recomprobar.
- **Respaldos (cambiado el 2026-11-10 por [[0106-paralelo-como-grupo-del-curso-periodo-y-permiso-de-calificar]]: las entregas, su nota y sus archivos ya entran en el respaldo; lo que sigue es la decisión original):** solo `assignment_activity` (orden 75, tras los ítems). Las entregas y sus archivos **quedan fuera del respaldo y se pierden al restaurar**, como el progreso. Las filas de `asset` con `purpose = 'ASSIGNMENT_SUBMISSION'` se filtran (`BackupTable.withRowFilter`, alias `t`) tanto en el volcado como en los archivos del paquete; la restauración sigue vaciando `asset` completa (los objetos S3 huérfanos son pendiente: [[backlog]]). `FORUM_ATTACHMENT` NO se filtra todavía (comportamiento sin cambios).
- **Avisos:** `assignment.graded` y `assignment.reminder` (campana y correo, ninguno obligatorio). `assignment.submitted` se quitó de los tipos registrados porque nunca se publicaba; ver [[backlog]].

## Consecuencias
- `ItemDeleting` y el filtro de filas de `BackupTable` son extensiones reutilizables.
- Bundle: `/tenant/courses/[id]` ≈ 296/300 KB gzip; el margen es mínimo ([[0010-frontend-accesibilidad-presupuesto]]).
- Aprendizajes en [[aprendizajes]]; estado en [[estado-actual]].

## Verificación manual (antes de fusionar y desplegar)
- [ ] Crear una tarea (título, consigna, tipos, puntaje, fechas) y publicarla; el estudiante la ve en el aula, el borrador no.
- [ ] Entregar texto, enlace https y archivo (tope 25 MB, el diálogo del docente no ofrece más); reemplazar antes de calificar.
- [ ] Entregar tras `due_at` → marca «Tardía»; tras `cutoff_at` → rechazo y formulario oculto.
- [ ] Calificar con comentario; el estudiante ve la nota y recibe el aviso en la campana (y correo si lo tiene activo); no puede reemplazar.
- [ ] «Devolver»: se quita la nota y el estudiante puede volver a entregar.
- [ ] El ítem se marca completado en el progreso del estudiante al entregar.
- [ ] Un estudiante desmatriculado no cuenta en «N por calificar».
- [ ] Borrar la tarea y comprobar en el almacén que no quedan objetos de las entregas ni filas `asset`.
- [ ] Respaldo con archivos: el paquete no trae `ASSIGNMENT_SUBMISSION` en `data/asset.ndjson` ni `files/<id>` de entregas; restaurar deja la configuración y no las entregas.
