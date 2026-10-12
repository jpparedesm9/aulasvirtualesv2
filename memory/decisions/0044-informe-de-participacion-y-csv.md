---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, foro, actividad, informe, csv, seguridad]
---

# ADR-0044 — Informe de participación por estudiante y exportación CSV

## Contexto
El docente necesita saber quién participó en una actividad, incluidos los de participación cero, y exportarlo. Es la base que engancharán la calificación y la finalización cuando existan.

## Decisión
- **Contenido.** Un renglón por estudiante matriculado (los de participación cero incluidos; la matrícula suspendida o expirada no cuenta) con `topics`, `replies`, `firstAt`, `lastAt`, `late` y `acceptedAnswers`. El roster sale de `Enrollments.enrolledStudentIds`, método nuevo de la API pública del módulo de matrícula. **`late` es un entero (recuento)** de mensajes con `created_at > due_at` (se llama con `row.dueAt()`); el frontend lo consume como número. Un mensaje **oculto cuenta** como participación; uno **eliminado no**. `acceptedAnswers` ignora mensajes ocultos o eliminados.
- **R4 — el informe no se filtra por «responde primero»**: es solo para docentes.
- **R10 — acceso.** La ruta pasa primero por `requireView`; después exige `forum:moderate` o `course:update`. Un usuario con solo `course:update` que no está matriculado y no modera recibe **404** en el servidor (los roles docentes por defecto tienen `forum:moderate`). **R12 — la interfaz** lo refleja: «Participación» se muestra a quien `canModerate` **o** puede editar el curso; «Editar» solo a quien puede editar el curso (el `PUT` de la actividad exige `course:update`).
- **Paginación.** Cursor sobre el roster ordenado; el orden por columna es O(roster) (se ordena todo el roster para paginar).
- **CSV.** UTF-8 con BOM; celdas que empiezan por `=`, `+`, `-`, `@`, tabulación o retorno se prefijan con `'` (un salto de línea inicial no se prefija: menor conocido); **tope de 20 000 filas** (más ⇒ 422 `FORUM_REPORT_TOO_LARGE`); **sin correos** (nombre visible y usuario); `Cache-Control: no-store`; `Content-Disposition` con el nombre de la actividad convertido a slug. **El BFF ahora reenvía `content-disposition`** (antes el CSV se guardaba como `participation.csv`).

## Consecuencias
- Si la descarga falla (403/422), el navegador guarda el JSON de error como `.csv`; se mitiga en la interfaz.
- El efecto «efectivo» de la matrícula depende del reconciliador periódico.
- Queda sin probar la cláusula `materials.canEdit` con un rol personalizado.

Spec: `docs/superpowers/specs/2026-10-12-foro-academico-diseno.md` (§5, §9, §14). Plan: `docs/superpowers/plans/2026-10-12-foro-academico.md`.
Relacionado: [[0042-motor-del-foro-por-espacio-y-actividad]], [[0043-responde-primero-filtro-de-lectura]], [[0041-moderacion-posterior]]
