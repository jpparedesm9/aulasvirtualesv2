---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, evaluacion, rubricas, penalizaciones, informes-notas, import-export]
---

# Moodle 5.0 — Calificación avanzada (rúbricas/guías), penalizaciones, informes e import/export

Parte de [[moodle-00-mapa]]. Complementa [[moodle-libro-calificaciones]]; los consumidores son [[moodle-tareas]], [[moodle-otras-actividades-evaluativas]] (foro, workshop) y [[moodle-cuestionario]] (calificación manual).

## 1. Métodos avanzados de calificación (`grade/grading/`)

Es un **subsistema de plugins `gradingform_*`** que sustituye el campo numérico simple de una actividad por un formulario estructurado. Gestor central: `grading_manager` (`grade/grading/lib.php:95`), que expone `get_active_controller()` y construye `gradingform_{metodo}_controller` por reflexión de nombre.

Plugins en 5.0: `grade/grading/form/rubric` (rúbrica) y `grade/grading/form/guide` (guía de evaluación / *marking guide*). Plantillas de la UI Mustache en `grade/grading/form/*/templates`.

### Tablas comunes (`lib/db/install.xml`)

| Tabla | Rol |
|---|---|
| `grading_areas` | Un "área evaluable" = `(contextid, component, areaname)` UNIQUE; ej. `(ctx del assign, 'mod_assign', 'submissions')`. Campo `activemethod` (`rubric`, `guide`, NULL = nota simple). |
| `grading_definitions` | Definición del formulario por `(areaid, method)` UNIQUE: `name`, `status` (borrador/listo), `copiedfromid` (plantilla compartida), `options` (JSON de ajustes), `timecopied`. |
| `grading_instances` | **Una evaluación concreta** de un `itemid` (p. ej. `assign_grades.id`) por un `raterid`: `rawgrade` calculado, `status`, `feedback`. |

### Rúbrica (`gradingform_rubric_*`)

- `gradingform_rubric_criteria(definitionid, sortorder, description)`; `gradingform_rubric_levels(criterionid, score, definition)`; `gradingform_rubric_fillings(instanceid, criterionid, levelid, remark)` UNIQUE(`instanceid`,`criterionid`).
- Cálculo (`gradingform_rubric_instance::get_grade()`, `grade/grading/form/rubric/lib.php:902`): suma de `score` de los niveles elegidos y reescalado al rango de la actividad. Con `lockzeropoints=1`: `max(mingrade, curscore/maxscore*maxgrade)`; si no: `(curscore-minscore)/(maxscore-minscore)*(maxgrade-mingrade)+mingrade`.
- Opciones JSON (`get_default_options`): `sortlevelsasc`, `lockzeropoints`, `alwaysshowdefinition`, `showdescriptionteacher/student`, `showscoreteacher/student`, `enableremarks`, `showremarksstudent`.

### Guía de evaluación (`gradingform_guide_*`)

- `gradingform_guide_criteria(definitionid, sortorder, shortname, description, descriptionmarkers, maxscore)`; `gradingform_guide_comments` (comentarios frecuentes reutilizables); `gradingform_guide_fillings(instanceid, criterionid, remark, score)`.
- Nota = suma de `score` por criterio (con tope `maxscore`) reescalada igual que la rúbrica.

### Flujo

1. Docente define el formulario (`grade/grading/manage.php`, `edit.php` del plugin) o lo elige de una plantilla (`pick.php`, `copiedfromid`).
2. Al calificar, el módulo pide `component_gradeitem::get_advanced_grading_instance()`; el widget produce `grading_instances` + `fillings`.
3. `instance->get_grade()` -> el módulo guarda esa cifra como `rawgrade` y la publica con `grade_update` (ver [[moodle-libro-calificaciones]] §6).
4. Backup/restore específico (`grade/grading/form/*/backup`) y privacidad (`classes/privacy`).

> [!tip] Reutilización
> Las rúbricas son **por área, no globales**: se comparten copiando `grading_definitions` (con `copiedfromid`). `FEATURE_ADVANCED_GRADING` lo declaran assign, forum y (workshop usa sus propios `workshopform_*`).

## 2. Penalizaciones por entrega tardía (NUEVO en 5.0: `gradepenalty`)

Subsistema `grade/classes/penalty_*.php` + plugin `grade/penalty/duedate` (tipo de plugin `gradepenalty`, `lib/classes/plugininfo/gradepenalty.php`).

- Activación global por módulo: `get_config('core','gradepenalty_enabledmodules')` (lista CSV) filtrada por `plugin_supports('mod',$m,FEATURE_GRADE_HAS_PENALTY)`; hoy solo **assign** (`mod/assign/lib.php:385`). Cada `assign` tiene la columna `gradepenalty`.
- `penalty_manager::apply_grade_penalty_to_user($userid,$gradeitem,$submissiondate,$duedate,$previewonly)` (`grade/classes/penalty_manager.php`): construye `penalty_container`; **no aplica** si la nota es <= grademin, si está `overridden` o `locked`; invoca el `penalty_calculator` de cada plugin activo (`\gradepenalty_<x>\penalty_calculator::calculate_penalty`), luego `update_raw_grade(..., 'gradepenalty')` con la nota post-penalización y `update_deducted_mark()` -> `grade_grades.deductedmark`.
- Plugin `duedate`: tabla `gradepenalty_duedate_rule(contextid, sortorder, overdueby, penalty)`; reglas jerárquicas **módulo -> curso -> sistema** (la primera cadena con reglas gana; `find_effective_penalty_rules()`). `overdueby` en segundos de retraso, `penalty` en % del máximo; devuelve la primera regla con `diff <= overdueby`, y la última si se excede.
- En assign: `assign_grades.penalty` (porcentaje aplicado) y `mod/assign/classes/penalty/helper.php`, `penalty_recalculator.php` (opción "recalcular penalización" en la edición del assign, `locallib.php:1632`). La UI muestra `penalty_indicator` junto a la nota.
- La nota bruta del docente se conserva (`assign_grades.grade`), el libro recibe la neta.

> [!warning] Ojo con el modelo
> Moodle sobrescribe `rawgrade` con la nota penalizada y guarda `deductedmark`; para reconstruir la bruta hay que sumar. En la nueva plataforma conviene **guardar ambas** (`raw_before_penalty`, `penalty_amount`, `penalty_rule_id`).

## 3. Informes del libro (`grade/report/*`, plugins `gradereport_*`)

| Informe | Para quién | Contenido | Notas técnicas |
|---|---|---|---|
| `grader` | Docente | Matriz participantes x ítems, edición en línea, ocultar/bloquear/anular, "ver como", columnas colapsables | `grade/report/grader/lib.php` (`grade_report_grader`), carga todo por SQL único; preferencias `grade_report_*` en `user_preferences` |
| `user` | Estudiante/docente | Desglose de un usuario: nota, rango, porcentaje, ranking, feedback, aportación al total (`aggregationweight`) | respeta `hidden`, `showtotalsifcontainhidden` |
| `overview` | Estudiante | Notas en todos los cursos | `regrade_all_courses_if_needed()` |
| `singleview` | Docente | Edición masiva por ítem o por usuario (override, exclude, feedback) con "bulk insert" | `classes/local/screen/{grade,user}.php`, UI `classes/local/ui/*` |
| `history` | Auditor | Auditoría desde `grade_grades_history`, filtros por usuario/ítem/fechas/grader | `classes/output/tablelog.php` |
| `outcomes` | Docente | Resumen por outcome | |
| `summary` | Docente | Resumen agregado | `grade/report/summary` |
| `mygrades.php` | Estudiante | Entrada a "Mis calificaciones" | |

Gradebook "setup" (`grade/edit/tree/index.php`) edita estructura: categorías, ítems manuales, pesos, cálculo (`calculation.php`), mover/ordenar; `grade/edit/letter` (letras), `grade/edit/scale`, `grade/edit/outcome`, `grade/edit/settings`.

## 4. Exportación (`gradeexport_*`) e importación (`gradeimport_*`)

- **Export**: `grade/export/{ods,txt,xls,xml}`; base `grade_export` en `grade/export/lib.php` + `grade_export_form.php`. Opciones: ítems, grupo, formato de nota (real/porcentaje/letra), incluir feedback, separador. Marca `grade_grades.exported` con el timestamp. Existe `keymanager.php` (claves/URL para exportar sin sesión).
- **Import**: `grade/import/csv` (mapeo de columnas a ítems, creación de ítems nuevos, identificación por id/email/username/idnumber), `grade/import/direct` (pegar texto), `grade/import/xml` (formato Moodle). Staging en `grade_import_values` y `grade_import_newitem` con `importcode`; paso previo de verificación; luego `grade_import_commit()` en `grade/import/lib.php`, que usa `grade_item::update_final_grade()` con `source='import'`. Los ítems nuevos creados al importar se guardan como `itemtype='manual'`; el estado de las instancias de rúbrica usa `gradingform_instance::INSTANCE_STATUS_ACTIVE/NEEDUPDATE` (una edición de la rúbrica marca las evaluaciones existentes como `NEEDUPDATE`).

## 5. Permisos (resumen, `lib/db/access.php`)

`moodle/grade:view`, `viewall`, `viewhidden`, `edit`, `manage`, `hide`, `lock`, `unlock`, `export`, `import`, `manageletters`, `manageoutcomes`, `managegradingforms`, `managesharedforms` y `sharegradingforms` (rúbricas compartidas), más `gradereport/*:view`. Muestra del RBAC por contexto de Moodle.

## Lecciones para la nueva plataforma

- **Replicar** el modelo `grading_areas -> grading_definitions -> grading_instances -> fillings` pero con tablas genéricas: `rubric(id, owner_scope, name, options jsonb)`, `rubric_criterion`, `rubric_level(score)`, `rubric_assessment(rater_id, target_type, target_id, computed_grade)`, `rubric_assessment_item(criterion_id, level_id, remark)`. Un único tipo "rúbrica con niveles" cubre guía y rúbrica si se admite `level_id NULL` + `score` libre.
- **Replicar** el reescalado de rúbrica a rango de nota (`lockzeropoints` como opción) y la opción de **comentarios frecuentes** (`guide_comments`) para productividad docente.
- **Replicar** penalización por entrega tardía como **política configurable jerárquica** (sistema/curso/actividad) con `overdue_seconds -> percent`, guardando `penalty_amount` y regla aplicada; recalcular al cambiar regla; excluir notas anuladas/bloqueadas.
- **Evitar** sobrescribir la nota bruta: separar `raw_grade`, `penalty`, `final`. Evitar la dependencia de tipos de plugin PHP; en Spring usar estrategias `PenaltyPolicy` registradas por `@Component`.
- **Mapeo**: informes grader/user/singleview son consultas por (curso, ítems, usuarios) -> endpoints REST paginados + vistas Next.js con tabla virtualizada; singleview = formulario masivo con `PATCH /grades/bulk`.
- **Auditoría**: implementar `grade_history` como tabla append-only llenada por trigger o `@EntityListeners` (action, source, actor, valores antes/después) en vez de tablas espejo columna a columna.
- **Import/Export**: CSV con vista previa/validación y `import_batch` persistido (equivalente a `importcode`); export con marca `exported_at`.

## Rutas clave en el código

- `grade/grading/lib.php` (`grading_manager`), `grade/grading/manage.php`, `grade/grading/pick.php`.
- `grade/grading/form/rubric/lib.php`, `grade/grading/form/guide/lib.php`, `*/db/install.xml`.
- `grade/classes/penalty_manager.php`, `penalty_container.php`, `penalty_calculator.php`, `penalty_recalculator.php`.
- `grade/penalty/duedate/classes/penalty_calculator.php`, `penalty_rule.php`, `db/install.xml`.
- `mod/assign/classes/penalty/helper.php`, `mod/assign/locallib.php` (indicador y recalculo).
- `grade/report/{grader,user,overview,singleview,history,outcomes,summary}/`.
- `grade/export/*`, `grade/import/*`, `grade/import/lib.php`.
- `lib/classes/plugininfo/{gradeexport,gradeimport,gradereport,gradepenalty}.php`.
