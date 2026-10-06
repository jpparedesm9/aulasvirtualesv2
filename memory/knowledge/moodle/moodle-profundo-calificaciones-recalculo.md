---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, profundo, calificaciones, recalculo, grafo-dependencias, formulas, grade_update]
---

# Moodle 5.0 (profundo) — Recálculo del libro, grafo de dependencias, fórmulas y contrato `grade_update()`

Profundiza [[moodle-libro-calificaciones]] §5-§8. Los algoritmos de agregación que se ejecutan dentro del recálculo están en [[moodle-profundo-calificaciones-agregacion]]; los escenarios numéricos en [[moodle-profundo-calificaciones-casos-dorados]]. Tareas asíncronas/eventos: [[moodle-eventos-hooks-tareas-cache]]. Rendimiento general: [[moodle-rendimiento-cache-modinfo-reuso]].

> [!abstract] Idea central
> El libro **no** recalcula en cada escritura. Marca `grade_items.needsupdate=1` ("sucio") y un lector (informe, API, tarea) llama `grade_regrade_final_grades()`, que procesa los ítems sucios en **orden topológico** repitiendo pasadas hasta que todos sean "finales". Solo la escritura de una nota de actividad usa un **camino rápido por usuario** (inline, síncrono). En 5.0 el regrade de curso completo puede delegarse a una **tarea adhoc** con progreso persistente.

## 1. El flag `needsupdate` y quién lo pone

| Disparador | Código | Qué marca |
|---|---|---|
| Insertar un `grade_item` | `grade_item::insert()` → `force_regrading()` (`grade_item.php:568`) | el ítem + el ítem `course` del curso |
| Actualizar un ítem con cambios "relevantes" | `update()` (`:304`) → `qualifies_for_regrading()` (`:346`): cambia `calculation`, `categoryid`, `gradetype`, `scaleid`, `outcomeid`, `locktime`, `grademin/max`, `multfactor/plusfactor`, `aggregationcoef/2`, `weightoverride`, o se desbloquea | ítem + curso |
| Actualizar categoría que cambia `aggregation`, `keephigh`, `droplow`, `aggregateonlygraded`, `aggregateoutcomes` | `grade_category::update()` (`grade_category.php:239`) + `qualifies_for_regrading()` (`:434`) | ítem total de la categoría + curso |
| Mover un ítem de categoría | `grade_item::set_parent()` (`grade_item.php:1575`) | ítem + curso |
| Escritura de nota que falla a medias | `update_raw_grade/update_final_grade` → `force_regrading()` | ítem + curso |
| Nota con `locktime` ya vencido | idem (no se actualiza, se fuerza regrade) | ítem + curso |
| Nueva configuración forzada de categorías | `grade_category::updated_forced_settings()` (`grade_category.php:2710`): `UPDATE grade_items SET needsupdate=1 WHERE itemtype IN ('course','category')` | todos los totales del **sitio** |
| Ajustes de sitio `grade_includescalesinaggregation` (`admin_setting_regradingcheckbox`), `grade_minmaxtouse` | `grade_force_site_regrading()` (`gradelib.php:1069`, `adminlib.php:6055,6118`): `UPDATE grade_items SET needsupdate=1` (sin WHERE) | **todo** el sitio |
| Ajustes del curso del libro (`grade/edit/settings/index.php:71`), restauración, reset de curso | `grade_force_full_regrading($courseid)` (`gradelib.php:1061`) | todos los ítems del curso |

`force_regrading()` (`grade_item.php:1029`) hace un único `UPDATE ... WHERE (itemtype='course' OR id=?) AND courseid=?`. Comentario del código: *"categories and calculated items are always regraded"* — por eso la raíz `course` es el **flag barato** "este curso tiene algo pendiente"; las categorías y calculados se marcan en memoria durante el regrade (`gradelib.php:1245`).

> [!note] Responsabilidad del llamador
> Cambiar `excluded`, `overridden`→0, o `locktime` en una celda **no** marca nada por sí mismo; las pantallas llaman explícitamente `force_regrading()` (`grade/edit/tree/grade.php:256-264`, `singleview/.../exclude.php:144`). En la nueva plataforma el caso de uso debe encolar el recálculo.

## 2. `grade_regrade_final_grades()` paso a paso (`lib/gradelib.php:1162`)

```text
grade_regrade_final_grades(courseid, userid=null, updated_item=null, progress=null, async=false):
    course_item = fetch_course_item(courseid)
    si userid:                                    # CAMINO RÁPIDO (una nota de un alumno)
        si course_item.needsupdate: updated_item.force_regrading(); return error "no se puede regrado rápido"
    si no:                                        # CURSO COMPLETO
        si !course_item.needsupdate: return true  # nada que hacer (barato)
        si async:                                 # 5.0
            si caché de petición ya lo encoló: return true
            task = regrade_final_grades::create(courseid)
            id = queue_adhoc_task(task, checkforexisting=true) ; task.initialise_stored_progress()
            return true                           # el trabajo real lo hará cron
    # --- pre-proceso ---
    por cada categoría del curso, de MAYOR depth a menor:   cat.pre_regrade_final_grades()   # auto_update_weights + auto_update_max
    items = grade_item::fetch_all(course)
    por cada item:
        si item == updated_item o es curso o es categoría o is_calculated():  item.needsupdate = 1 (en memoria)
        si item.needsupdate: depends_on[item] = item.depends_on() ; total++
    # --- bucle topológico por relajación ---
    finalids = []; updatedids = []; failed = 0
    mientras |finalids| < |items|:
        count = 0
        por cada gid (orden de id):
            si gid ∈ finalids: continuar
            si !items[gid].needsupdate: finalids += gid; continuar         # limpio → final
            si algún d ∈ depends_on[gid] no está en finalids: continuar    # espera a sus dependencias
            si updated_item definido y gid != updated_item.id y updated_item.id ∉ depends_on[gid]:
                si ningún d ∈ depends_on[gid] está en updatedids:          # no depende (ni transitivamente) del ítem cambiado
                    count++; finalids += gid; continuar                    # lo damos por final sin recalcular
            r = items[gid].regrade_final_grades(userid, progress)          # ver §3
            si r === true:
                si !userid: items[gid].regrading_finished()   # UPDATE needsupdate=0 (sin historial)
                            items[gid].check_locktime()
                sino:       items[gid].needsupdate = 0 (solo memoria)
                count++; finalids += gid; updatedids += gid
            sino:  items[gid].force_regrading(); errors[gid] = r
        si count == 0: failed++ ; sino failed = 0
        si failed > 1:                                  # dos pasadas sin progreso ⇒ ciclo o dependencia imposible
            por cada gid ∉ finalids: force_regrading(); si tiene calculation: errors[gid] = "Error en el cálculo del ítem X"
            break
    si no hay errores y !userid: grade_grade::check_locktime_all(ids)   # bloqueo por fecha de celdas
    return errors vacío ? true : errors
```

### 2.1 Propiedades que importan

- **Orden topológico implícito** (Kahn por relajación): no calcula un orden previo; reintenta ítems cuyas dependencias no son finales. Coste **peor caso** = `profundidad_del_grafo` pasadas × `N` ítems × `in_array` lineales ⇒ `O(P·N²)` en CPU PHP, antes de contar SQL. (El bucle de progreso añade otro `O(N)` por ítem.)
- **Detección de ciclos en tiempo de ejecución, no al guardar.** `validate_formula()` solo descarta la **auto-referencia** (`array_diff($useditems, [$this->id])`, `grade_item.php:2449`) y comprueba existencia en el mismo curso; un ciclo A↔B se guarda y se descubre en el regrade con `failed > 1`, mensaje `errorcalculationbroken` (`gradelib.php:1364`). Los formularios de categoría también reconocen en comentarios que no verifican ciclos de padres (`category_form.php:317`).
- **Dependencias** (`depends_on()`, `grade_item.php:1703`):

| Tipo de ítem | `depends_on()` |
|---|---|
| Bloqueado (y no es categoría) | vacío (se considera final) |
| Calculado (`calculation` con `##giN##`) | `preg_match_all('/##gi(\d+)##/')` únicos — **ignora la categoría** |
| Categoría/curso (no calculado) | ítems con `categoryid = cat.id` **+** ítems total de subcategorías (`gc.parent = cat.id`), solo `gradetype VALUE` (y `SCALE` si `grade_includescalesinaggregation`), sin outcomes si `enableoutcomes && !aggregateoutcomes` |
| Ítem no `VALUE/SCALE` | vacío |
| Ítem de actividad/manual | `load_item_category()` falso o sin cálculo ⇒ vacío (hoja) |

  Importante: un **ítem calculado dentro de una categoría** es hijo de ella (la categoría depende de él) pero él depende solo de lo que cite su fórmula. Una **categoría puede estar calculada** (fórmula en su ítem total): entonces no se agrega, se calcula.
- **Camino rápido por usuario** (`userid` + `updated_item`): solo se recalculan el ítem cambiado, y los que lo tienen como dependencia directa o dependen de algún ítem ya actualizado (`updatedids`); el SQL de `generate_grades`/`compute`/`regrade_final_grades` se limita a `AND userid=?`. No pone `needsupdate=0` en BD ni ejecuta `check_locktime`. Si algo falla, `grade_item::update_raw_grade` marca `force_regrading()` y el siguiente lector hace el regrade completo.
- Si `course_item.needsupdate` ya es 1, **no se intenta nada inline**: se difiere (`update_raw_grade` l.2153-2160). Es decir, mientras exista cualquier "sucio", las notas nuevas se guardan pero los totales quedan obsoletos hasta el siguiente regrade completo; los informes de alumno muestran error si el ítem tiene `needsupdate`.

## 3. Qué hace `grade_item::regrade_final_grades()` según el tipo (`grade_item.php:812`)

| Orden de evaluación | Condición | Acción |
|---|---|---|
| 1 | `is_locked()` | no-op (también si hay una actividad "pending deletion") |
| 2 | `is_calculated()` | `compute($userid)` (§5) — si falla: `"Could not calculate grades for grade item"` |
| 3 | `is_outcome_item()` | no-op (valores ya finales) |
| 4 | `is_category_item()` / `is_course_item()` | `$category->generate_grades($userid, $progress)` — agregación, ver [[moodle-profundo-calificaciones-agregacion]] |
| 5 | `is_manual_item()` | no-op (solo `finalgrade`) |
| 6 | `!is_raw_used()` | no-op |
| 7 | actividad normal | por cada celda **no** `locked` ni `overridden`: `finalgrade = adjust_raw_grade(rawgrade, rawgrademin, rawgrademax)`; si cambia (5 decimales) → `update('system')` + evento `user_graded` |

`adjust_raw_grade` (`grade_item.php:906`): `VALUE` → si `grademax<grademin` null; si `max==min` devuelve `grademax`; reescala `raw` de `[rawmin,rawmax]` a `[grademin,grademax]` (omitido si el módulo tiene `<mod>_rescale_activity_grades`); luego `*multfactor + plusfactor` y `bounded_grade`. `SCALE` → `grademax<0` null; `==0` devuelve 0; reescala solo si cambió el rango; `bounded_grade`. `TEXT/NONE` → null.

## 4. Camino de escritura de una nota de actividad (qué pasa en `grade_update`)

```text
update_raw_grade(userid, rawgrade, source, feedback, ...):
    si !is_raw_used (manual/categoría/calculado) o gradetype NONE o item.is_locked → return false
    grade = celda existente o nueva ; si grade.is_locked → false
    si locktime vencido → force_regrading ; false
    grade.rawgrademin/max/scaleid = los del ítem (rango vigente AHORA)
    si rawgrade !== false: grade.rawgrade = rawgrade       # false = no cambiar, null = "sin calificar"
    feedback '' → null ; si feedback !== false y !overridden → set feedback
    si !locked y !overridden: finalgrade = adjust_raw_grade(raw, min, max)
    # fechas: timecreated = datesubmitted ; timemodified = dategraded ?? (si cambió nota/feedback: now) ?? previo
    si nota o feedback cambió → deductedmark = 0 (5.0, penalizaciones)
    insert/update ; evento user_graded si cambió finalgrade
    si no cambió nada → return (sin regrade)
    si !item.needsupdate y !course_item.needsupdate:
         ok = grade_regrade_final_grades(courseid, userid, este_item)   # camino rápido INLINE
         si !ok: este_item.force_regrading()
```

> [!warning] Coste oculto
> Cada `grade_update()` con cambios provoca, **dentro de la misma petición**, el recálculo en cadena de ese alumno (ítem → categorías → curso) incluyendo `pre_regrade_final_grades()` de todas las categorías y `fetch_all` de ítems y categorías. Importaciones masivas usan `$isbulkupdate=true` (solo suprime acciones de completion) y las tareas de módulo suelen publicar en lote; aun así es `O(usuarios × (consultas por categoría))`. En la nueva plataforma, preferir **encolar un evento "celda cambiada" y coalescer** por `(curso, usuario)`.

## 5. Calculadas: `grade_item::compute()` y fórmulas

### 5.1 Representación

- UI: `=[[idnumber_a]] + average([[b]], [[c]])`. Se guarda **normalizado**: `[[idnumber]]` → `##gi<id>##` (`normalize_formula`, `grade_item.php:1347`: `str_replace` por cada ítem del curso). Se muestra desnormalizado (`denormalize_formula`, l.1320) solo para ítems con `idnumber`. Ventaja citada en el código (l.1271): `depends_on()` no necesita cargar el curso, y renombrar un `idnumber` no rompe fórmulas ya normalizadas. Fórmula con `[[` residual en `compute()` ⇒ ítem faltante ⇒ `false` (error de regrade).
- `is_calculated()` renormaliza on-demand si encuentra `[[` (p.ej. tras restaurar un backup).
- `idnumber` único por curso entre ítems y `course_modules` (`grade_verify_idnumber`, `gradelib.php:1025`).

### 5.2 `compute($userid=null)` (`grade_item.php:2187`)

```text
si !is_calculated → false ; si locked → true
asegurar que existe grade_grade del propio ítem para usuarios con alguna nota del curso (INSERT 'system')
useditems = depends_on()
formula = calculation con ##(giN)## → giN ; si contiene '[[' → return false
this.formula = new calc_formula(formula)                        # parsea a notación postfija UNA vez
rs = grade_grades WHERE itemid IN (useditems + este) [AND userid] ORDER BY userid
por cada usuario: params['gi<id>'] = finalgrade ; use_formula(user, params, useditems, oldgrade)
```

`use_formula` (`grade_item.php:2296`):

```text
allinputsnull = true
por gi en useditems: si falta o null → params[gi] = 0 ; si no → (float) y (si gi != este) allinputsnull = false
quitar params[gi_propio]
si el ítem tiene celda: rawgrademin/max := item.grademin/max (marca 'rawminandmaxchanged'); si no, crea con esos rangos
si celda locked u overridden → return true
si allinputsnull:    finalgrade = null
sino: resultado = formula.evaluate(params)
      si resultado === false: finalgrade = null  (y la función devuelve false ⇒ error de regrade)
      sino: finalgrade = bounded_grade(resultado)           # clamp [grademin, grademax] del ítem calculado
UPDATE si cambió finalgrade (5 decimales) o cambió el rango ; evento user_graded
```

> [!important] Semántica "hoja de cálculo"
> Una entrada `null` vale **0** salvo que **todas** sean null (entonces el resultado es null). No hay `aggregateonlygraded` en fórmulas: no se puede distinguir "0" de "vacío" dentro de la fórmula.

### 5.3 Motor seguro `calc_formula` / `EvalMath` (`lib/mathslib.php`, `lib/evalmath/evalmath.class.php`)

| Aspecto | Comportamiento |
|---|---|
| Gramática | debe empezar por `=`; infija → postfija (shunting-yard `nfx()`, l.206), evalúa con pila (`pfx()`, l.398) |
| Operadores | `+ - * / ^ %`, unario `-`, comparación `> < == <= >=` (devuelven 0/1) |
| Funciones nativas (`$fb`, 1 argumento) | `sin cos tan` (+ hiperbólicas y `arc*`/`a*`), `sqrt abs ln log exp floor ceil` |
| Funciones "calc" (`$fc`) | `average max min sum` (n-arias), `mod power round(1-2) pi rand_int rand_float ifthenelse(3) cond_and cond_or` + alias `if`, `and`, `or` |
| Variables | `[a-z][a-z0-9_]*`, insensibles a mayúsculas; las inyectadas son `gi<id>` |
| Seguridad | **lista blanca**: solo nombres en `$fb`/`$fc` o funciones definidas; los de `$fb` se ejecutan con `eval()` pero el nombre ya fue validado (por eso el comentario "perfectly safe eval()", l.414); sin acceso a PHP arbitrario, sin asignaciones (en `calc_formula` no se llama `evaluate()` de asignación); número de argumentos validado en parseo; `suppress_errors=true` |
| Errores | división por cero → `false` ("divisionbyzero"); variable indefinida; nº de argumentos incorrecto; `pfx` devuelve `false` → `evaluate()` false |
| Determinismo | `rand_*` usan `md5(seed)` fija por ejecución (no aleatorio real) |

`validate_formula()` (l.2425) en el formulario: exige `=` inicial, comprueba que todos los `##giN##` existen **en el mismo curso**, y **evalúa la fórmula con `grademax` de cada ítem** como entrada de prueba; `false` ⇒ "error de cálculo desconocido". No detecta ciclos de varios ítems.

## 6. Ejecución asíncrona (5.0, MDL-81714) y UX

- Tarea: `\core_course\task\regrade_final_grades` (`course/classes/task/regrade_final_grades.php`), `adhoc_task` + `stored_progress_task_trait`; `custom_data={courseid}`; `execute()` → `start_stored_progress()`, `get_course()` (si el curso fue borrado, sale), `grade_regrade_final_grades($course->id, progress: ...)` y registra errores por ítem en el log.
- Encolado: `queue_adhoc_task($task, checkforexisting=true)` ⇒ **dedupe** por clase+componente+customdata (solo tareas ASAP); más una **caché de petición** (`core/grade_regrade_final_grades`) para no encolar dos veces en la misma petición.
- Quién usa `async: true`: reset de curso (`lib/moodlelib.php:5365`), restauración (`backup/moodle2/restore_stepslib.php:496`), alta/edición de actividad desde la UI cuando `grade_needs_regrade_progress_bar()` (`course/modlib.php:408`), informe resumen de cursos del alumno (`grade/report/overview/lib.php:140`, cursos distintos al actual).
- Quién usa el wrapper `grade_regrade_final_grades_if_required($course)` (`gradelib.php:414`): informes grader, user, singleview, outcomes, árbol de configuración. Regla: si `needsupdate` es 0 → nada; si hay **> 100 `grade_grades`** (`grade_needs_regrade_progress_bar`, comentario "100 grade_grades ≈ 0,5 s") → encola async y redirige a la página con `core\output\task_indicator`; si no → recálculo síncrono en la petición.
- Los lectores programáticos (`grade_get_grades`, `grade/querylib.php`, web services `user.php:164`) siguen llamando **síncronamente** a `grade_regrade_final_grades($courseid)`: *"This function can be VERY costly"* (`gradelib.php:438`).

> [!tip] Estado visible al usuario
> Mientras la tarea no termina, los ítems siguen con `needsupdate=1` y la UI de alumno muestra el error del ítem; el grader muestra el indicador de tarea. La nueva plataforma debería exponer un `GET /courses/{id}/gradebook/status` (`{stale: bool, progress: 0..1}`) y servir la última nota consistente con marca "recalculando".

## 7. Costes (orden de magnitud, derivados del código)

| Operación | Coste dominante |
|---|---|
| Camino rápido por `grade_update` | `fetch_all` de **todas** las categorías e ítems del curso + `pre_regrade_final_grades` por categoría (cacheadas por request; `auto_update_*` hacen UPDATE solo si cambian) + por categoría en la cadena: 1 query de hijos + 1 recordset de celdas del usuario + `aggregate_grades` (1 SELECT, hasta `n` INSERT, `set_usedinaggregation`: 1 SELECT + ≤ 4 UPDATE) |
| Regrade completo | `Σ_categorías (n_alumnos × (2 lecturas + ≤ 6 escrituras))` + `Σ_calculados (n_alumnos)` + `Σ_ítems_actividad` si `needsupdate` (O(celdas)); eventos `user_graded` (completion, availability) por celda cambiada |
| Peor caso de grafo | `O(P·N²)` CPU por pasadas; `N` suele ser <500 |
| Forzado de sitio (`grade_force_site_regrading`) | **todos** los cursos quedan sucios y se regradean perezosamente al abrir su informe o por lectura (no hay barrido central) |

Umbral operativo de Moodle: ~200 celdas/s (100 celdas ≈ 0,5 s). Un curso de 5.000 alumnos × 30 ítems ≈ 150.000 celdas ≈ 12 min en un regrade completo (estimación a partir del comentario del propio código).

## 8. Contrato `grade_update()` (`lib/gradelib.php:64`)

```php
int grade_update(string $source, int $courseid, string $itemtype, ?string $itemmodule,
                 int $iteminstance, int $itemnumber,
                 mixed $grades = null, mixed $itemdetails = null, bool $isbulkupdate = false)
```

### 8.1 Identidad y retorno

Clave natural del ítem: `(courseid, itemtype, itemmodule, iteminstance, itemnumber)`.

| Retorno | Valor | Cuándo |
|---|---|---|
| `GRADE_UPDATE_OK` | 0 | éxito, o nada que hacer (sin grades, gradetype NONE, item ya borrado) |
| `GRADE_UPDATE_FAILED` | 1 | `courseid`/`itemtype` nulos; arreglo `grades` sin índices válidos; algún `update_raw_grade` devolvió false (celda bloqueada, etc.) |
| `GRADE_UPDATE_MULTIPLE` | 2 | más de un `grade_item` con esa clave |
| `GRADE_UPDATE_ITEM_LOCKED` | 4 | el ítem está bloqueado (`is_locked()`): no se aplican **ni** detalles **ni** notas |

### 8.2 `itemdetails` (array/objeto)

| Clave | Tipo | Notas |
|---|---|---|
| `itemname`, `idnumber` | string | |
| `gradetype` | 0 NONE / 1 VALUE / 2 SCALE / 3 TEXT | **NONE en alta ⇒ no se crea el ítem** y retorna OK. Si el ítem existe y se pasa NONE, queda sin calificar |
| `grademax`, `grademin` | float | si `scaleid` presente (truthy) en el alta, se **ignoran** (la escala fija `1..N`). Comparación con `grade_floats_different` (5 decimales) |
| `scaleid` | int | |
| `multfactor`, `plusfactor` | float | factores post-reescalado (`adjust_raw_grade`) |
| `hidden` | 0/1/timestamp | visibilidad del ítem; para actividades con `FEATURE_CONTROLS_GRADE_VISIBILITY` la fija el módulo |
| `deleted` | bool | si truthy: borra el ítem (y sus notas) y retorna OK |
| `reset` | bool | borra **todas** las notas, incluso bloqueadas (`delete_all_grades('reset')`), retorna OK |
| otras claves | — | **ignoradas** (lista blanca en l.69) |

Cambios en el ítem existente (`update()`) pasan por `qualifies_for_regrading()` y por ello marcan `needsupdate`.

### 8.3 `grades` (nota o mapa `userid => nota`)

Aceptado: un objeto/array con `userid` o un arreglo de ellos con **la clave igual al `userid`** (si no coincide: "Incorrect grade array index", se ignora esa nota).

| Campo | Semántica |
|---|---|
| `userid` | obligatorio |
| `rawgrade` | **clave ausente = no cambiar**; `null` = "sin calificar"; número = nota en el rango actual del ítem |
| `feedback`, `feedbackformat`, `feedbackfiles` | `''` = sin comentario (null); ausente = no cambiar; ignorado si la celda está `overridden` |
| `datesubmitted` | → `grade_grades.timecreated` (fecha de entrega) |
| `dategraded` | → `grade_grades.timemodified` (fecha de calificación); si ausente y cambia nota/feedback ⇒ `now`; si no hay nota ni feedback ⇒ `null` |
| `usermodified` | calificador (default `$USER->id`) |

Optimización: con `1 ≤ count < 200` carga solo esas filas `grade_grades` (`IN`); si no, todas las del ítem.

Efectos laterales: `grade_grades_history` (por `source`), evento `user_graded`, `completion_info::inform_grade_changed`, `availability_grade` (invalida caché), regrade rápido de ese usuario (§4).

### 8.4 Quién puede llamarla

Solo ítems **no** manuales/categoría/curso (`is_raw_used()`: externo, no calculado, no outcome). Los módulos la encapsulan en `<mod>_grade_item_update()` / `<mod>_update_grades()` (ver [[moodle-libro-calificaciones]] §6, [[moodle-tareas]], [[moodle-cuestionario]]).

## 9. Matriz de decisión rápida (qué recalcula qué)

| Evento | ¿Inline? | ¿Marca sucio? | ¿Quién recalcula? |
|---|---|---|---|
| Nota de actividad cambia (curso limpio) | sí, solo ese usuario | no | camino rápido |
| Nota de actividad cambia (curso sucio) | no | ya está | próximo regrade completo |
| Se crea/borra/mueve un ítem | no | sí | próximo lector / tarea |
| Edita fórmula | no | sí | idem |
| Cambia `droplow`, método de agregación, pesos | no | sí | idem |
| Override manual de un total | `update_final_grade` → camino rápido | no | camino rápido (padres) |
| Se excluye una nota | no | sí (llamador) | idem |
| Cambio de ajuste de sitio | no | sí, **todo el sitio** | cada curso al abrirse |

## Lecciones para la nueva plataforma

- **Modelo de dependencias explícito**: tabla `grade_item_dependency(item_id, depends_on_item_id)` mantenida al guardar (fórmulas + jerarquía), y **orden topológico precalculado** (Kahn) en el servicio; **rechazar ciclos al guardar** (422) en vez de descubrirlos en el regrade. Con ltree/`WITH RECURSIVE` se obtiene el cierre transitivo para invalidación selectiva.
- **Invalidación granular** `(course_id, user_id, item_id)` en lugar del flag `needsupdate` por curso: tabla `regrade_queue` con `UNIQUE(course_id, user_id)` (coalescencia) y worker que procesa solo el subgrafo afectado ("camino rápido" siempre, asíncrono). Reservar el recálculo completo a cambios de **configuración** (pesos, método, fórmula) por curso, encolado.
- **No recalcular dentro de la transacción de la nota**: publicar la nota (`grade_entry`), emitir evento transaccional (`outbox`) y recalcular después; exponer `stale: true` hasta que termine. Para SLAs de UI, calcular totales de **un alumno** síncronamente solo si el subgrafo es pequeño (`<N` ítems), como hace el camino rápido de Moodle.
- **Evaluador de fórmulas**: usar un parser con lista blanca (p. ej. ANTLR/Parboiled o `exp4j`) con exactamente el conjunto de funciones de EvalMath (`average, max, min, sum, round, mod, power, if, and, or, sqrt, abs, ln, log, exp, floor, ceil, trig`). Sin `eval`, sin reflexión, con límite de longitud/profundidad y de tiempo. Reproducir la semántica **null→0 salvo todos null** y el clamp `[grademin, grademax]`.
- **Referencias por id estable**, no por `idnumber`: guardar la fórmula AST con `item_id`s y renderizar el texto con `idnumber`; permitir renombrar sin romper (Moodle lo consigue con `##giN##`).
- **Idempotencia y concurrencia**: dos regrades del mismo curso no deben pisarse (Moodle lo mitiga con `queue_adhoc_task(..., checkforexisting)` + caché de petición). Usar `SELECT ... FOR UPDATE SKIP LOCKED` sobre la cola o *advisory locks* por `course_id`.
- **Cambios de configuración global** (equivalente a `grade_force_site_regrading`): encolar por curso con backoff/limitador; no marcar "sucio" todo el sitio sin cola, o una prueba de carga/migración congelará los informes.
- **API de publicación de notas**: copiar el contrato de `grade_update()`: clave natural, `rawgrade` ausente vs `null`, `dategraded/datesubmitted`, `locked` ⇒ rechazo con código, `reset/deleted`, lista blanca de campos de definición, y códigos de retorno tipados (enum).
- **Observabilidad**: métricas de duración por `(curso, nº celdas)`, cola de regrades y errores por ítem (equivalente al array `errors[gid]`).

## Rutas clave en el código

Base: `/tmp/.../scratchpad/src/moodle/`.

| Tema | Archivo:línea |
|---|---|
| Regrade completo/rápido | `lib/gradelib.php:1162` `grade_regrade_final_grades`; bucle `:1265-1369`; preproceso categorías `:1223-1236` |
| Wrappers y umbral async | `lib/gradelib.php:371` `grade_needs_regrade_final_grades`; `:383` `grade_needs_regrade_progress_bar` (>100 celdas); `:414` `grade_regrade_final_grades_if_required` |
| Forzar | `lib/gradelib.php:1061` full; `:1069` site; `lib/grade/grade_category.php:2710` `updated_forced_settings`; `lib/grade/grade_item.php:1029` `force_regrading` |
| Tarea asíncrona | `course/classes/task/regrade_final_grades.php` (`create`, `execute`); `lib/classes/task/manager.php:244` `queue_adhoc_task`; `grade/report/grader/index.php:128-136` (indicador) |
| Usos de `async: true` | `lib/moodlelib.php:5365`; `backup/moodle2/restore_stepslib.php:496`; `course/modlib.php:408`; `grade/report/overview/lib.php:140` |
| Dependencias | `lib/grade/grade_item.php:1703` `depends_on` |
| Despacho por tipo | `lib/grade/grade_item.php:812` `regrade_final_grades`; `:906` `adjust_raw_grade` |
| Fórmulas | `lib/grade/grade_item.php:2187` `compute`; `:2296` `use_formula`; `:2425` `validate_formula`; `:1320/1347` (de)normalize; `:1266` `is_calculated` |
| Motor | `lib/mathslib.php:28-143` `calc_formula`; `lib/evalmath/evalmath.class.php:107-120` funciones, `:206` `nfx`, `:398` `pfx`, `:447` división por 0 |
| Escritura de nota | `lib/gradelib.php:64` `grade_update`; `lib/grade/grade_item.php:2000` `update_raw_grade`; `:1842` `update_final_grade` |
| Cuándo pide regrade | `lib/grade/grade_item.php:304,346,568,1575` |
| Quién llama a force por celda | `grade/edit/tree/grade.php:251-264`; `grade/report/singleview/classes/local/ui/exclude.php:144` |
| Novedades 5.0 | `grade/UPGRADING.md:18-24` (MDL-81714) |
