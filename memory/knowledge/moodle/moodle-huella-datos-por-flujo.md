---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, datos, flujos, verificacion, evaluacion]
---

# Huella de datos por flujo (observada en Moodle 5.0.11)

> [!info] Método
> Se ejecutó cada flujo (UI con Playwright o API PHP) en una instalación real y se consultó PostgreSQL justo después. Contexto en [[moodle-laboratorio-ejecucion-real]]. Complementa el modelo teórico de [[moodle-modelo-datos-catalogo]] y [[moodle-evaluacion-modelo-postgresql]].

## 1. Matrícula manual de un usuario
Acción: `enrol_plugin::enrol_user()` (4 usuarios: 1 docente, 3 estudiantes).
| Tabla | Efecto |
|---|---|
| `mdl_user` | alta del usuario (`mnethostid` NOT NULL: obligatorio) |
| `mdl_user_enrolments` | 1 fila por matrícula, ligada a `enrol` (método manual) |
| `mdl_role_assignments` | 1 fila con `component=''` e `itemid=0` (observado): `enrol_manual` tiene `roles_protected()=false`, así que la asignación **no** lleva dueño; sólo los plugins con `roles_protected()=true` (cohort, meta…) escriben `component='enrol_x'` + `itemid=enrol.id` |
| `mdl_context` | contexto USER por usuario |
| `mdl_logstore_standard_log` | `user_enrolment_created`, `role_assigned`, `user_password_updated` |
| `mdl_notifications` / `mdl_task_adhoc` | mensaje de bienvenida + `send_login_notifications` (adhoc) |
Evidencia: 6 `user_enrolment_created`, 6 `role_assigned`, 6 `email_failed`. Ver [[moodle-matricula-enrol]].

## 2. Crear un cuestionario (formulario `modedit.php`)
Resultado en una sola petición:
- `mdl_quiz` (id 1) **+** `mdl_course_modules` (id 6, `module=17`, `instance=1`, `section=2`) → el patrón polimórfico sin FK.
- `mdl_context` nivel 70 (módulo) para el cm.
- `mdl_grade_items` (`itemtype=mod`, `itemmodule=quiz`, `grademax=10`) → **el gradebook se crea junto con la actividad**.
- `mdl_task_adhoc`: `mod_qbank\task\transfer_question_categories` y `quiz_statistics\task\recalculate`.
- Eventos: `course_module_created`, `grade_item_created`.
Ver [[moodle-curso-modelo-datos-y-formatos]], [[moodle-cuestionario]].

## 3. Añadir preguntas al cuestionario
Dos preguntas (verdadero/falso y opción múltiple) → modelo versionado real:
```
question_bank_entries (1,2)  ── identidad, categoría
   └─ question_versions (entryid, version=1, status='ready', questionid)
        └─ question (1,2)        ── contenido (qtype truefalse / multichoice)
quiz_slots (slot 1,2; page 1,2)
   └─ question_references (component='mod_quiz', questionarea='slot', itemid=slotid,
                           questionbankentryid, version=NULL)   -- NULL = "Always latest"
```
La UI lo confirma: el selector de versión muestra **"Always latest"** por pregunta (`71-docente-quiz-editar.jpg`). Con intentos existentes el editor bloquea añadir/quitar preguntas ("You cannot add or remove questions because this quiz has attempts"). Ver [[moodle-banco-preguntas]].

## 4. Intento del estudiante (log de pasos)
Estudiante responde pregunta 1 (True), deja la 2 en blanco y envía.
| `question_attempt_steps` | qa | seq | state | fraction | datos (`step_data`) |
|---|---|---|---|---|---|
| 1 | 1 | 0 | `todo` | | |
| 2 | 2 | 0 | `todo` | | `_order=3,4,5` (orden barajado persistido) |
| 3 | 1 | 1 | `complete` | | `answer=1` |
| 4 | 1 | 2 | `gradedright` | 1.0 | `-finish=1` |
| 5 | 2 | 1 | `gaveup` | | `-finish=1` |
- `question_attempts`: `behaviour=deferredfeedback`, `rightanswer` guardada por intento (`True`, `PHP`), `maxmark=1`.
- `quiz_attempts`: `state=finished`, `sumgrades=1.0` (de 2.0).
- Observaciones: el **barajado** se persiste como paso 0 (`_order`), los comandos de sistema llevan prefijo `-` (`-finish`), y cada acción es un paso **append-only**: la nota actual es el último paso. Ver [[moodle-motor-preguntas]].

## 5. Publicación al libro de calificaciones
Tras terminar el intento (misma petición):
| `grade_items` | `grade_grades` (user 7) |
|---|---|
| id 3 `mod/quiz` grademax 10 | `rawgrade=5.0`, `finalgrade=5.0` |
| id 1 `course` grademax 110 | `finalgrade=5.0` (agregado de curso, recalculado) |
| id 2 `mod/assign` grademax 100 | fila vacía creada (sin nota) |
- Conversión: `sumgrades 1/2 → 5.0 de 10` (50 %), mostrada como `Grade 5.00 out of 10.00 (50%)`.
- `needsupdate=0` en todos: el recálculo se hizo inline. Total de curso = 110 (suma natural de 10 + 100). Ver [[moodle-libro-calificaciones]].

## 6. Foro: publicar un mensaje
`forum_discussions` (+1) y `forum_posts` (+1, con `discussion` FK lógica), evento `mod_forum\event\assessable_uploaded`. El foro generado por el generador ya traía discusión y respuesta (`Discussion 1`, `Forum post subject 1`). Ver [[moodle-mod-forum]].

## 7. Huella de logging
Tras ~120 acciones: **119 filas en `logstore_standard_log`** (vistas de dashboard 15, login 9, course_viewed 7, …). Cada lectura de página **también** escribe en el log → es la tabla que más crece (ver [[moodle-operacion-despliegue]]). Sesiones: `dbsessions=0` y sin `session_handler_class` → el contenido de sesión va a **ficheros** (`moodledata/sessions`, 10 ficheros), y además hay 10 filas en `mdl_sessions` (registro de sesiones para administración).

## Lecciones para la nueva plataforma
- Crear el **ítem de calificación junto con la actividad** (misma transacción) y aceptar filas vacías en el libro para estudiantes sin nota.
- Intento = pasos append-only con datos clave/valor por paso; persistir barajados y respuesta correcta **por intento** (sobrevive a ediciones).
- Referenciar preguntas por `(entrada, versión|null)`: `NULL` = última publicada; fijar versión sólo tras el primer intento.
- Bloquear cambios estructurales del cuestionario cuando existan intentos (regla de dominio, no sólo de UI).
- No escribir logs de lectura en la BD transaccional; separar el flujo de auditoría (eventos de escritura) del de analítica.
- La matrícula no debe depender del envío síncrono de correo.

## Rutas clave en el código
`mod/quiz/locallib.php` (`quiz_add_quiz_question`), `question/engine/questionattempt.php`, `question/behaviour/deferredfeedback/`, `lib/gradelib.php` (`grade_update`), `mod/quiz/lib.php` (`quiz_grade_item_update`), `course/modlib.php` (`add_moduleinfo`), `lib/enrollib.php` (`enrol_user`).
