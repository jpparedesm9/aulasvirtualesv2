---
tipo: conocimiento
estado: vigente
fecha: 2026-10-06
tags: [moodle, moodle5, validacion, calificaciones]
---

# Moodle 5.0.11 — Validación empírica de los casos dorados del libro de calificaciones

Ejecución **real** (API PHP de Moodle sobre la instancia de laboratorio, ver [[moodle-laboratorio-ejecucion-real]]) de los casos de [[moodle-profundo-calificaciones-casos-dorados]], cuyos resultados se habían calculado solo leyendo código ([[moodle-profundo-calificaciones-agregacion]], [[moodle-profundo-calificaciones-recalculo]]). Modelo de datos: [[moodle-libro-calificaciones]], [[moodle-evaluacion-modelo-postgresql]].

> [!summary] Resultado
> - **102 subcasos** del documento original ejecutados (45 GC + 8 R + 10 F + 9 D + 10 V + 13 U + 7 G), con **317 comprobaciones** individuales (nota total, `rawgrademax`, pesos, estados, retornos de API).
> - **96 de 102 subcasos coinciden con el valor esperado original**; **6 divergen** (GC-14b, GC-15a, GC-15b, F-09, F-10, V-05) y se explican en el código (sección 3). Los 5 casos de confianza B (GC-11, GC-13c, GC-21a/b, GC-22, GC-24) **quedan verificados sin cambios**.
> - Todos los **valores numéricos de nota** del bloque de agregación coinciden a 1e-5; las discrepancias son de **configuración por defecto**, de **estado reportado** (`aggregationstatus`) y de **contrato de funciones auxiliares**.
> - No ejecutados (4): U-14, V-06 (lógica de informe con permisos), G-07 (orden de pasadas, requiere instrumentar), G-09 (cambia un ajuste global del sitio, prohibido en el laboratorio).

## 1. Método

| Aspecto | Detalle |
|---|---|
| Instancia | Moodle 5.0.11 (Build 20261005), PostgreSQL, PHP 8.3 CLI; `debug=DEVELOPER` |
| Curso | `LIVE_grades_gold` (propio) + usuario `gvstudent1`; no se tocó el curso 2 ni otros usuarios (salvo leer el id de `load1` para U-07) |
| Script | script `memory/attachments/moodle-lab/validacion-calificaciones.php` (una tabla de casos; ~9 s en total) |
| Por caso | `reset_course()` borra ítems/categorías/letras propios → `build($spec)` crea categorías (`grade_category::insert/set_parent`), ítems manuales (`grade_item::insert`), notas (`update_final_grade`) → `grade_force_full_regrading` + `grade_regrade_final_grades` → lee `mdl_grade_grades` (`finalgrade`, `rawgrademax`, `aggregationweight`, `aggregationstatus`) |
| Ítems de módulo (R, U) | `grade_update('mod/quiz', …)` con `iteminstance` ficticio (9100+) — Moodle no valida que exista el módulo (solo emite avisos `debugging` de contexto) |
| Fórmulas | `grade_item::set_calculation()` con `idnumber` en A/B/C |
| Visibilidad | `grade_grade::get_hiding_affected()` + la misma lógica de `grade_report::blank_hidden_total_and_adjust_bounds` (`grade/report/lib.php:512-640`) reimplementada en el script, modos `showtotalsifcontainhidden` 0/1/2 |
| Display | `grade_format_gradevalue()` con letras de sitio por defecto y letras de curso insertadas y retiradas |

> [!note] Cómo leer las tablas
> **Esperado** = valor de la nota original *tras* la corrección cuando hubo divergencia (la columna *Nota* indica el valor original erróneo). **Observado** = lectura directa de la BD o del retorno de la función. Todas las filas son **observado en la instancia**; las explicaciones de la sección 3 son **leídas en código**.

## 2. Resultados por caso (resumen)

| Bloque | Casos | OK | Divergencias |
|---|---|---|---|
| Media / ponderada / extra (GC-01..11) | 14 subcasos | 14 | 0 |
| Mediana/mín/máx/moda (GC-12, GC-13) | 7 | 7 | 0 |
| Drop/keep (GC-14..17b) | 9 | 6 | GC-14b, GC-15a, GC-15b |
| Natural (GC-18..25) | 12 | 12 | 0 |
| Excluidos, jerarquía (GC-26, GC-27) | 3 | 3 | 0 |
| Raw→final (R-01..R-08) | 8 | 8 | 0 (R-07 con precondición, ver 3.5) |
| Fórmulas (F-01..F-10) | 10 | 8 | F-09, F-10 |
| Display (D-01..D-09) | 9 | 9 | 0 |
| Visibilidad (V-01..V-07) | 10 | 9 | V-05 |
| `grade_update` (U-01..U-13) | 13 | 13 | 0 (U-06/U-07 con precondición, ver 3.6) |
| Grafo/recálculo (G-01..G-08) | 7 | 7 | 0 |
| **Total** | **102** | **96** | **6** |

(La fila GC-01..11 cuenta GC-01, 02a, 02b, 03, 04, 05, 06, 07, 08, 09a, 09b, 10a, 10b, 11.)

> [!success] Casos de confianza B verificados
> GC-11 (peso del extra recortado **0.075**, nota 100), GC-13c (moda sin repetidos = el mayor, 90, peso 1 solo al ítem .9), GC-21a (57.71429/80; pesos .5, 1/7, 5/14), GC-21b (23.35714/30; `aggregationcoef2` **reescritos en BD** a .57143/.42857), GC-22 (Sub = 8 con `rawgrademax` 10; curso 48/60), GC-24 (escala 1..5 cuenta max 5: 11/15). Todos coinciden exactamente.

## 3. Discrepancias y explicación (según el código)

### 3.1 GC-14b / GC-14c — `keephigh` está **forzado a 0** en la instalación por defecto (valor original 90, observado 70)

- **Observado**: con `keephigh=2` guardado vía API, el total es **70** (media de los 4 ítems); ningún ítem queda `dropped`. Con el flag desactivado **solo en memoria del proceso** (`$CFG->grade_keephigh_flag = 0`) el resultado es **90** y A, B pasan a `dropped` — el algoritmo original era correcto.
- **Causa**: `admin/settings/grades.php:147-148` registra `grade_keephigh` con `forced => true` (valor 0) y la BD tiene `grade_keephigh=0, grade_keephigh_flag=1`. `grade_category::apply_forced_settings()` (`grade_category.php:2684`) se llama no solo al guardar sino **al calcular** (`grade_item.php:1736`, dentro de `depends_on()`), de modo que aunque la fila `grade_categories.keephigh` valga 2 el cálculo la ignora.
- **GC-14c** (droplow y keephigh a la vez ⇒ keephigh=0) se cumple (`grade_category.php:256-261`) y además keephigh ya es 0 por el forzado.
- **Lección**: *keep highest* es una opción **deshabilitada por defecto** en Moodle 5.0 (solo droplow está operativo en la UI). No es necesario implementarla en el MVP.

### 3.2 GC-15a / GC-15b — estado del ítem con empate descartado es `unknown`, no `dropped`

- **Observado**: A 5/10 (.5), B 10/20 (.5), C 9/10: se descarta **B** (mayor `grademax`, como decía el original; totales 70 y 70 correctos), pero la fila de B queda con `aggregationstatus='unknown'`, `aggregationweight=0`; A `used` peso .5.
- **Causa**: `grade_category.php:752` calcula los descartados con `array_diff($allvalues, $grade_values)`, que compara **valores** y no claves. Como A (.5) sigue en `$grade_values`, B (.5) se considera "no descartado". Es un **defecto latente de Moodle**; el efecto es solo visual (el alumno no ve "dropped" en B) y no cambia la nota.
- **Lección**: en la nueva plataforma reportar `dropped` por **clave de ítem**, no por valor. Congelar el test con el estado correcto (`dropped`) y documentar que Moodle devuelve `unknown` en empates.

### 3.3 F-09 / F-10 — `validate_formula()` devuelve un **string**, no `false`

- **Observado**: `validate_formula('=[[F]]+1')` (autorreferencia) y `validate_formula('=[[inexistente]]')` devuelven ambos el string **`"Invalid formula"`** (`errorcalculationunknown`, `grade_item.php:2492`); devuelven `true` si es válida. Los originales esperaban "variable no definida" y `false`.
- **Causa**: tras `normalize_formula` el marcador `[[inexistente]]` queda sin sustituir y `calc_formula::evaluate()` devuelve `false` (parseo/variable), que `validate_formula` traduce al string genérico; la autorreferencia se quita de `$useditems` pero el parámetro no se define y se llega al mismo punto.
- **Lección**: el contrato es "`true` o mensaje de error". Un `if (validate_formula(...))` en PHP trata el string como verdadero: error clásico a evitar (Java: `Optional<String> error`).

### 3.4 V-05 — `grade_item::set_hidden(0)` **no** vuelve a mostrar el total de la categoría

- **Observado**: con categoría oculta (su ítem total `hidden=1`) y un ítem hijo oculto, `A->set_hidden(0)` y `A->set_hidden(0, true)` dejan el total de la categoría en `hidden=1`. Solo `Cat->set_hidden(0, true)` (con cascada) lo limpia.
- **Causa**: `grade_item::set_hidden` (`grade_item.php:750-770`) llama a `grade_category::set_hidden($hidden, false)` (`grade_category.php:2621`); sin cascada solo se opera sobre el propio objeto categoría (que no tiene columna `hidden`; la visibilidad vive en el ítem total) y se sube recursivamente al padre sin tocar ningún ítem. La rama "MDL-21367" es en la práctica un no-op para el total.
- **Lección**: no replicar esta regla; en la nueva plataforma la visibilidad del total debe ser una propiedad explícita con la regla "mostrar un hijo ⇒ mostrar sus ancestros" aplicada de forma consistente (o decidir conscientemente que no existe).

### 3.5 R-07 — precondición de `rescale_grades_keep_percentage`

- Reescalar `raw=8` de 0..10 a 0..20 da **16** solo si el ítem **ya** tiene `grademax=20` antes de llamar a la función (así lo hace la UI de edición). Llamarla con el ítem aún en 0..10 acota a 10 (`adjust_raw_grade`/`bounded_grade`). El rechazo con `newrange ≤ 1` se confirma (retorna `false`).

### 3.6 U-06 / U-07 — el bloqueo se **programa** si hay `needsupdate`

- `grade_item::set_locked(1)` con el ítem sucio (`needsupdate=1`) **no** pone `locked`; fija `locktime = ahora−1` y devuelve `true` (`grade_item.php:655-667`); el bloqueo efectivo ocurre al terminar el regrade (G-04 verificado: `locked=0, locktime>0` → tras regrade `is_locked()` verdadero). `grade_grade::set_locked` se comporta igual. Por eso los tests U-06/U-07 deben ejecutar un regrade antes de bloquear. Con ello: `ITEM_LOCKED=4`, y `GRADE_UPDATE_FAILED=1` con celda bloqueada intacta y la otra celda aplicada, tal como decía el original.

### 3.7 Precisiones que no cambian el esperado original

| Caso | Precisión observada |
|---|---|
| GC-19a | rango de usuario 60, pero el **ítem** total mantiene `grademax=80` (B sin nota cuenta en el ítem) |
| GC-22 | ítem total del curso `grademax=70` (10+10+50: B cuenta en el ítem), rango de usuario 60; Sub: nota 8, `rawgrademax=10` |
| GC-26b | ítem total `grademax=80` aunque B esté excluida; rango de usuario 60 |
| GC-26a | el estado de un ítem excluido es `dropped` (no existe `excluded` en `aggregationstatus`) |
| F-08 | mensaje exacto: `Error in the calculation of grade item X.` (uno por ítem del ciclo), ambos `needsupdate=1` |
| G-01 | `update_final_grade` **no** marca `needsupdate`; el regrade incremental `grade_regrade_final_grades($cid,$uid,$item)` actualiza A→Cat1→Curso y **no escribe** Cat2 (`timemodified` intacto) |
| G-02 | con el ítem curso en `needsupdate=1` el camino rápido devuelve `['Can not do fast regrading after updating of raw grades']` (`gradelib.php:1180`), el total no se actualiza y un regrade completo posterior lo corrige |
| G-05/G-06 | `needsupdate=0`+async ⇒ `true` sin tarea; dos llamadas con `needsupdate=1`+async ⇒ **1** tarea ad-hoc `regrade_final_grades`; ambas retornan `true` |
| G-08 | cambiar la agregación de una categoría marca como sucios categoría **y** curso (`1/1`), no los ítems manuales |

## 4. Hallazgos más importantes

1. **Todo el núcleo numérico es correcto**: las 45 variantes GC reproducen exactamente la nota (a 1e-5) y los pesos reportados, incluidos los casos B (extra recortado 0.075, normalización destructiva de overrides, rango por usuario en natural anidado, escala en natural). Los casos dorados pueden congelarse como oráculo.
2. **`keephigh` está forzado a 0 por defecto** y la configuración forzada se aplica **en cada cálculo** (no solo al guardar): una fila con `keephigh=2` se ignora silenciosamente.
3. **`aggregationstatus='dropped'` se pierde en empates de valor** (`array_diff` por valor): ítems descartados con la misma nota que uno conservado quedan `unknown`; la nota es correcta.
4. **`validate_formula` devuelve `true` o un string** (nunca `false`): trampa de truthiness; mensaje único "Invalid formula" para autorreferencia y variable inexistente.
5. **`set_hidden(0)` de un ítem no destapa el total de su categoría** (código "MDL-21367" ineficaz); y los bloqueos se **difieren** hasta el fin del regrade cuando el ítem está sucio.

## 5. Tabla completa de resultados (317 comprobaciones)

Generada por el script. Esperado = valor corregido; las columnas *Nota* recuerdan el original cuando difiere.

### Agregación (GC)

| Caso | Comprobación | Esperado | Observado | Res. | Nota |
|---|---|---|---|---|---|
| GC-01 | total | 71.66667 | 71.66667 | OK |  |
| GC-01 | peso A | 0.33333 | 0.33333 | OK |  |
| GC-01 | peso B | 0.33333 | 0.33333 | OK |  |
| GC-01 | peso C | 0.33333 | 0.33333 | OK |  |
| GC-01 | estado A | used | used | OK |  |
| GC-01 | estado B | used | used | OK |  |
| GC-01 | estado C | used | used | OK |  |
| GC-02a | total | 70 | 70 | OK |  |
| GC-02a | peso A | 0.5 | 0.5 | OK |  |
| GC-02a | peso B | 0 | 0 | OK |  |
| GC-02a | peso C | 0.5 | 0.5 | OK |  |
| GC-02a | estado B | novalue | novalue | OK |  |
| GC-02b | total | 46.66667 | 46.66667 | OK |  |
| GC-02b | peso B | 0.33333 | 0.33333 | OK |  |
| GC-02b | estado B | used | used | OK |  |
| GC-03(only=1) | total | null | null | OK |  |
| GC-03(only=0) | total | null | null | OK |  |
| GC-04 | total | 75 | 75 | OK |  |
| GC-05 | total | 45 | 45 | OK |  |
| GC-06 | total | 78 | 78 | OK |  |
| GC-06 | peso A | 0.6 | 0.6 | OK |  |
| GC-06 | peso B | 0.4 | 0.4 | OK |  |
| GC-06 | peso C | 0 | 0 | OK |  |
| GC-07 | total | null | null | OK |  |
| GC-08 | total | 66.25 | 66.25 | OK |  |
| GC-08 | peso A | 0.125 | 0.125 | OK |  |
| GC-08 | peso B | 0.25 | 0.25 | OK |  |
| GC-08 | peso C | 0.625 | 0.625 | OK |  |
| GC-09a | total | 93.33333 | 93.33333 | OK |  |
| GC-09a | peso E | 0.33333 | 0.33333 | OK |  |
| GC-09a | estado E | extra | extra | OK |  |
| GC-09b | total | 100 | 100 | OK |  |
| GC-09b | peso E | 0 | 0 | OK |  |
| GC-10a | total | 85 | 85 | OK |  |
| GC-10a | peso A | 0.5 | 0.5 | OK |  |
| GC-10a | peso B | 0.5 | 0.5 | OK |  |
| GC-10a | peso E | 0.5 | 0.5 | OK |  |
| GC-10b | total | 72.5 | 72.5 | OK |  |
| GC-11 | total | 100 | 100 | OK |  |
| GC-11 | peso A | 0.5 | 0.5 | OK |  |
| GC-11 | peso B | 0.5 | 0.5 | OK |  |
| GC-11 | peso E | 0.075 | 0.075 | OK |  |
| GC-12a | total | 70 | 70 | OK |  |
| GC-12a | peso A | 0 | 0 | OK |  |
| GC-12a | peso B | 0.5 | 0.5 | OK |  |
| GC-12a | peso C | 0.5 | 0.5 | OK |  |
| GC-12a | peso D | 0 | 0 | OK |  |
| GC-12b | total | 60 | 60 | OK |  |
| GC-12b | peso A | 0 | 0 | OK |  |
| GC-12b | peso B | 1 | 1 | OK |  |
| GC-12b | peso C | 0 | 0 | OK |  |
| GC-12c | total | 40 | 40 | OK |  |
| GC-12c | peso A | 1 | 1 | OK |  |
| GC-12c | peso B | 0 | 0 | OK |  |
| GC-12c | peso C | 0 | 0 | OK |  |
| GC-12c | peso D | 0 | 0 | OK |  |
| GC-12d | total | 100 | 100 | OK |  |
| GC-12d | peso A | 0 | 0 | OK |  |
| GC-12d | peso D | 1 | 1 | OK |  |
| GC-13a | total | 80 | 80 | OK |  |
| GC-13a | peso A | 0.5 | 0.5 | OK |  |
| GC-13a | peso B | 0.5 | 0.5 | OK |  |
| GC-13a | peso C | 0 | 0 | OK |  |
| GC-13b | total | 80 | 80 | OK |  |
| GC-13b | peso A | 0 | 0 | OK |  |
| GC-13b | peso B | 0 | 0 | OK |  |
| GC-13b | peso C | 0.5 | 0.5 | OK |  |
| GC-13b | peso D | 0.5 | 0.5 | OK |  |
| GC-13c | total | 90 | 90 | OK |  |
| GC-13c | peso A | 0 | 0 | OK |  |
| GC-13c | peso B | 0 | 0 | OK |  |
| GC-13c | peso C | 1 | 1 | OK |  |
| GC-14a | total | 80 | 80 | OK |  |
| GC-14a | peso A | 0 | 0 | OK |  |
| GC-14a | estado A | dropped | dropped | OK |  |
| GC-14b(default) | total | 70 | 70 | OK | config por defecto 5.0: grade_keephigh forzado=0 => keephigh IGNORADO (valor esperado original 90) |
| GC-14b(default) | estado A | used | used | OK |  |
| GC-14b(default) | estado B | used | used | OK |  |
| GC-14b(default) | estado C | used | used | OK |  |
| GC-14b(default) | estado D | used | used | OK |  |
| GC-14b-noforce | total | 90 | 90 | OK | keephigh=2 con el flag forzado desactivado SOLO en memoria ($CFG, no persistido) |
| GC-14b-noforce | estado A | dropped | dropped | OK |  |
| GC-14b-noforce | estado B | dropped | dropped | OK |  |
| GC-14b-noforce | estado C | used | used | OK |  |
| GC-14b-noforce | estado D | used | used | OK |  |
| GC-14c | total | 80 | 80 | OK |  |
| GC-14c | keephigh tras guardar | 0 | 0 | OK |  |
| GC-15a | total | 70 | 70 | OK |  |
| GC-15a | peso B | 0 | 0 | OK |  |
| GC-15a | estado A | used | used | OK |  |
| GC-15a | estado B | unknown | unknown | OK |  |
| GC-15a | estado C | used | used | OK |  |
| GC-15b | total | 70 | 70 | OK |  |
| GC-15b | peso B | 0 | 0 | OK |  |
| GC-15b | estado A | used | used | OK |  |
| GC-15b | estado B | unknown | unknown | OK |  |
| GC-15b | estado C | used | used | OK |  |
| GC-16a | total | 75 | 75 | OK |  |
| GC-16a | estado B | dropped | dropped | OK |  |
| GC-16b | total | 100 | 100 | OK |  |
| GC-16b | estado B | novalue | novalue | OK |  |
| GC-16b | estado C | dropped | dropped | OK |  |
| GC-17 | total | 70 | 70 | OK |  |
| GC-17 | estado A | dropped | dropped | OK |  |
| GC-17 | estado E | extra | extra | OK |  |
| GC-17b | total | null | null | OK |  |
| GC-18 | total | 53 | 53 | OK |  |
| GC-18 | rawgrademax(usuario) | 80 | 80 | OK |  |
| GC-18 | item grademax | 80 | 80 | OK | (solo informativo si difiere) |
| GC-18 | peso A | 0.125 | 0.125 | OK |  |
| GC-18 | peso B | 0.25 | 0.25 | OK |  |
| GC-18 | peso C | 0.625 | 0.625 | OK |  |
| GC-19a | total | 38 | 38 | OK |  |
| GC-19a | rawgrademax(usuario) | 60 | 60 | OK |  |
| GC-19a | item grademax | 80 | 80 | OK |  |
| GC-19b | total | 38 | 38 | OK |  |
| GC-19b | rawgrademax(usuario) | 80 | 80 | OK |  |
| GC-19b | item grademax | 80 | 80 | OK | (solo informativo si difiere) |
| GC-20a | total | 16 | 16 | OK |  |
| GC-20a | rawgrademax(usuario) | 20 | 20 | OK |  |
| GC-20a | item grademax | 20 | 20 | OK | (solo informativo si difiere) |
| GC-20b | total | 19 | 19 | OK |  |
| GC-20b | rawgrademax(usuario) | 40 | 40 | OK |  |
| GC-20b | item grademax | 40 | 40 | OK | (solo informativo si difiere) |
| GC-21a | total | 57.71429 | 57.71429 | OK |  |
| GC-21a | rawgrademax(usuario) | 80 | 80 | OK |  |
| GC-21a | item grademax | 80 | 80 | OK | (solo informativo si difiere) |
| GC-21a | peso A | 0.5 | 0.5 | OK |  |
| GC-21a | peso B | 0.14286 | 0.14286 | OK |  |
| GC-21a | peso C | 0.35714 | 0.35714 | OK |  |
| GC-21b | total | 23.35714 | 23.35715 | OK |  |
| GC-21b | rawgrademax(usuario) | 30 | 30 | OK |  |
| GC-21b | item grademax | 30 | 30 | OK | (solo informativo si difiere) |
| GC-21b | peso A | 0.57143 | 0.57143 | OK |  |
| GC-21b | peso B | 0.42857 | 0.42857 | OK |  |
| GC-21b | peso C | 0 | 0 | OK |  |
| GC-21b | aggregationcoef2 persistido A | 0.57143 | 0.57143 | OK |  |
| GC-21b | aggregationcoef2 persistido B | 0.42857 | 0.42857 | OK |  |
| GC-22 | total | 48 | 48 | OK |  |
| GC-22 | rawgrademax(usuario) | 60 | 60 | OK |  |
| GC-22 | item grademax | 70 | 70 | OK |  |
| GC-22 | nota Sub | 8 | 8 | OK |  |
| GC-22 | rawgrademax Sub | 10 | 10 | OK |  |
| GC-23a | total | 26 | 26 | OK |  |
| GC-23a | rawgrademax(usuario) | 30 | 30 | OK |  |
| GC-23a | item grademax | 30 | 30 | OK | (solo informativo si difiere) |
| GC-23a | peso E | 0.33333 | 0.33333 | OK |  |
| GC-23b | total | 30 | 30 | OK |  |
| GC-23b | rawgrademax(usuario) | 30 | 30 | OK |  |
| GC-23b | item grademax | 30 | 30 | OK | (solo informativo si difiere) |
| GC-23b | peso E | 0 | 0 | OK |  |
| GC-24 | total | 11 | 11 | OK |  |
| GC-24 | rawgrademax(usuario) | 15 | 15 | OK |  |
| GC-24 | item grademax | 15 | 15 | OK | (solo informativo si difiere) |
| GC-25 | total | 117.5 | 117.5 | OK |  |
| GC-25 | rawgrademax(usuario) | 150 | 150 | OK |  |
| GC-25 | item grademax | 150 | 150 | OK | (solo informativo si difiere) |
| GC-25 | nota Cat1 | 77.5 | 77.5 | OK |  |
| GC-26a | total | 70 | 70 | OK |  |
| GC-26a | estado B | dropped | dropped | OK |  |
| GC-26b | total | 38 | 38 | OK |  |
| GC-26b | rawgrademax(usuario) | 60 | 60 | OK |  |
| GC-26b | item grademax | 80 | 80 | OK |  |
| GC-27 | total | 78.33333 | 78.33333 | OK |  |
| GC-27 | nota Cat1 | 77.5 | 77.5 | OK |  |

### Fórmulas (F)

| Caso | Comprobación | Esperado | Observado | Res. | Nota |
|---|---|---|---|---|---|
| F-01a | F final | 40 | 40 | OK |  |
| F-01b | F final | null | null | OK |  |
| F-02 | F final | 100 | 100 | OK |  |
| F-03 | F final | 30 | 30 | OK |  |
| F-04a(B=0) | F final | null | null | OK |  |
| F-04a(B=0) | errores regrade | Could not calculate grades for grade item | Could not calculate grades for grade item | OK | texto del error contiene "Could not calculate" |
| F-04b(B=null) | F final | null | null | OK |  |
| F-05a | F final | 100 | 100 | OK |  |
| F-05b | F final | 0 | 0 | OK |  |
| F-06 | F final | 2.7 | 2.7 | OK |  |
| F-07 | F final | 5 | 5 | OK |  |
| F-08/G-03 | set_calculation X (devuelve) | true | true | OK |  |
| F-08/G-03 | set_calculation Y (devuelve) | true | true | OK |  |
| F-08/G-03 | regrade devuelve array de errores | true | true | OK |  |
| F-08/G-03 | errores incluyen X e Y | true | true | OK | n.º errores=2 |
| F-08/G-03 | needsupdate X | 1 | 1 | OK |  |
| F-08/G-03 | final X | null | null | OK |  |
| F-08/G-03 | needsupdate Y | 1 | 1 | OK |  |
| F-08/G-03 | final Y | null | null | OK |  |
| F-08/G-03 | mensaje | Error in the calculation of grade item | Error in the calculation of grade item | OK | mensaje real: Error in the calculation of grade item X. |
| F-09 | validate_formula(auto-ref) | Invalid formula | Invalid formula | OK | devuelve el string errorcalculationunknown (no hay variable indefinida explicita); esperado original: variable no definida |
| F-10 | validate_formula(inexistente) | Invalid formula | Invalid formula | OK | esperado original: false |

### Raw → final (R)

| Caso | Comprobación | Esperado | Observado | Res. | Nota |
|---|---|---|---|---|---|
| R-01 | final | 8 | 8 | OK |  |
| R-02 | final tras 0..10 -> 0..20 + regrade | 16 | 16 | OK |  |
| R-03 | final (mult .5, plus 2) | 10 | 10 | OK |  |
| R-04 | final (mult 2) acotado | 20 | 20 | OK |  |
| R-05 | final con grademin=grademax=5 | 5 | 5 | OK |  |
| R-05b | final con grademax<grademin | null | null | OK |  |
| R-06 | raw 3.6 | 4 | 4 | OK |  |
| R-06 | raw 2.4 | 2 | 2 | OK |  |
| R-06 | raw 2.5 | 3 | 3 | OK |  |
| R-06 | raw 7 | 5 | 5 | OK |  |
| R-06 | raw 0.2 | 1 | 1 | OK |  |
| R-07 | rescale 0..10->0..20 (raw 8) | 16 | 16 | OK |  |
| R-07 | 0..100 -> 0..1 rechazado (newrange<=1) | false | false | OK |  |
| R-08 | previo: final override=9, overridden>0 | 9/1 | 9/1 | OK |  |
| R-08 | rawgrade tras nuevo envio | 5 | 5 | OK |  |
| R-08 | finalgrade sigue 9 | 9 | 9 | OK |  |

### Contrato grade_update (U)

| Caso | Comprobación | Esperado | Observado | Res. | Nota |
|---|---|---|---|---|---|
| U-01 | retorno grade_update crear ítem | 0 | 0 | OK |  |
| U-01 | raw/rawmin/rawmax | 8/0/10 | 8/0/10 | OK |  |
| U-01 | ítem marca needsupdate=1 (ítem sucio) | 1 | 1 | OK |  |
| U-02 | repetir sin cambios: sin historial nuevo | 0 | 0 | OK |  |
| U-02 | timemodified sin cambio | 1791303984 | 1791303984 | OK |  |
| U-02 | retorno | 0 | 0 | OK |  |
| U-03 | rawgrade intacto | 7 | 7 | OK |  |
| U-03 | feedback | ok | ok | OK |  |
| U-04 | finalgrade null | null | null | OK |  |
| U-04 | timemodified null | null | null | OK |  |
| U-05 | retorno | 0 | 0 | OK |  |
| U-05 | ítem no creado | false | false | OK |  |
| U-06 | set_locked ok tras regrade | true | true | OK |  |
| U-06 | retorno (ITEM_LOCKED=4) | 4 | 4 | OK |  |
| U-06 | nota no cambia | 5 | 5 | OK |  |
| U-07 | retorno (GRADE_UPDATE_FAILED=1) | 1 | 1 | OK |  |
| U-07 | la otra celda sí se aplica | 4 | 4 | OK |  |
| U-07 | celda bloqueada intacta | 5 | 5 | OK |  |
| U-08 | índice != userid: retorno | 1 | 1 | OK |  |
| U-09 | grademax/min | 5/1 | 5/1 | OK |  |
| U-10 | retorno | 0 | 0 | OK |  |
| U-10 | ítem borrado | false | false | OK |  |
| U-10 | borrar inexistente: retorno | 0 | 0 | OK |  |
| U-11 | retorno | 0 | 0 | OK |  |
| U-11 | celdas restantes | 0 | 0 | OK |  |
| U-12 | retorno (MULTIPLE=2) | 2 | 2 | OK |  |
| U-13 | timemodified=dategraded / timecreated=datesubmitted | 1700000000/1700000100 | 1700000000/1700000100 | OK |  |

### Visualización (D)

| Caso | Comprobación | Esperado | Observado | Res. | Nota |
|---|---|---|---|---|---|
| D-01 | REAL dec=2 | 71.67 | 71.67 | OK |  |
| D-01 | REAL dec=1 | 71.7 | 71.7 | OK |  |
| D-01 | REAL dec=0 | 72 | 72 | OK |  |
| D-02 | PERCENTAGE 53/80 | 66.25 % | 66.25 % | OK |  |
| D-02 | PERCENTAGE dec=0 | 66 % | 66 % | OK |  |
| D-02 | PERCENTAGE min==max | (vacío) | (vacío) | OK |  |
| D-03 | PERCENTAGE 60 en 20..100 | 50.00 % | 50.00 % | OK |  |
| D-04 | LETTER 100% | A | A | OK |  |
| D-04 | LETTER 93% | A | A | OK |  |
| D-04 | LETTER 92.99999% | A- | A- | OK |  |
| D-04 | LETTER 90% | A- | A- | OK |  |
| D-04 | LETTER 89.99999% | B+ | B+ | OK |  |
| D-04 | LETTER 87% | B+ | B+ | OK |  |
| D-04 | LETTER 83% | B | B | OK |  |
| D-04 | LETTER 80% | B- | B- | OK |  |
| D-04 | LETTER 77% | C+ | C+ | OK |  |
| D-04 | LETTER 73% | C | C | OK |  |
| D-04 | LETTER 70% | C- | C- | OK |  |
| D-04 | LETTER 67% | D+ | D+ | OK |  |
| D-04 | LETTER 60% | D | D | OK |  |
| D-04 | LETTER 59.99999% | F | F | OK |  |
| D-04 | LETTER 0% | F | F | OK |  |
| D-05 | REAL_LETTER 17.5/20 | 17.50 (B+) | 17.50 (B+) | OK |  |
| D-05 | LETTER_PERCENTAGE | B+ (87.50 %) | B+ (87.50 %) | OK |  |
| D-06 | null | - | - | OK |  |
| D-06 | TEXT | (vacío) | (vacío) | OK |  |
| D-06 | NONE | (vacío) | (vacío) | OK |  |
| D-07 | REAL 2 | Parcial | Parcial | OK |  |
| D-07 | REAL 3.4 | Cumple | Cumple | OK |  |
| D-07 | PERCENTAGE 2 | 50.00 % | 50.00 % | OK |  |
| D-08 | LETTER 69.9% | Aprobado | Aprobado | OK |  |
| D-08 | LETTER 95% | Sobresaliente | Sobresaliente | OK |  |
| D-09 | grademax de usuario | 60 | 60 | OK |  |
| D-09 | porcentaje con max usuario | 63.33333 | 63.33333 | OK |  |
| D-09 | LETTER con rango de usuario | D | D | OK |  |
| D-09 | REAL item (max 80) | 38.00 | 38.00 | OK |  |

### Visibilidad (V)

| Caso | Comprobación | Esperado | Observado | Res. | Nota |
|---|---|---|---|---|---|
| V-01a | total alumno (=0) | null | null | OK |  |
| V-01b | total recalculado sin A (=1) | 67.5 | 67.5 | OK |  |
| V-01b | estado A en vista | dropped | dropped | OK |  |
| V-01b | peso B en vista | 0.5 | 0.5 | OK |  |
| V-01b | peso C en vista | 0.5 | 0.5 | OK |  |
| V-01c | total real (=2) | 71.66667 | 71.66667 | OK |  |
| V-01d | profesor: valor almacenado | 71.66667 | 71.66667 | OK |  |
| V-02a | total (=1) | 45 | 45 | OK |  |
| V-02a | max (=1) | 70 | 70 | OK |  |
| V-02a | peso B | 0.28571 | 0.28571 | OK |  |
| V-02a | peso C | 0.71429 | 0.71429 | OK |  |
| V-02a | estado A | dropped | dropped | OK |  |
| V-02b | total (=0) | null | null | OK |  |
| V-03 | is_hidden() con T futuro | true | true | OK |  |
| V-03 | is_hidden() con T pasado (sin guardar) | false | false | OK |  |
| V-03 | is_hiddenuntil() | true | true | OK |  |
| V-03 | is_hiddenuntil() con 1 | false | false | OK |  |
| V-04 | item=1 celda=0 | 1 | 1 | OK |  |
| V-04 | item=0 celda=1791304986 | 1791304986 | 1791304986 | OK |  |
| V-04 | item=1791304986 celda=1791308986 | 1791308986 | 1791308986 | OK |  |
| V-04 | item=1791308986 celda=1791304986 | 1791308986 | 1791308986 | OK |  |
| V-04 | item=1791304986 celda=1 | 1 | 1 | OK |  |
| V-04 | item=0 celda=1 | 1 | 1 | OK |  |
| V-04 | item=0 celda=0 | 0 | 0 | OK |  |
| V-05 | previo: cat oculta | 1 | 1 | OK |  |
| V-05 | tras A->set_hidden(0): ítem total de la cat sigue oculto (esperado original: visible) | 1 | 1 | OK | grade_category::set_hidden(0,false) solo toca el objeto categoria, sin cascada no limpia su ítem |
| V-05 | A->set_hidden(0,true) tampoco | 1 | 1 | OK |  |
| V-05 | Cat->set_hidden(0,true) si limpia el total de la categoria | 0 | 0 | OK |  |
| V-07 | F almacenado incluye A (8+6) | 14 | 14 | OK |  |
| V-07 | F en unknowngrades | true | true | OK | en altered=false |

### Recálculo y grafo (G)

| Caso | Comprobación | Esperado | Observado | Res. | Nota |
|---|---|---|---|---|---|
| G-01 | total inicial | 17 | 17 | OK |  |
| G-01 | regrade incremental devuelve true | true | true | OK |  |
| G-01 | total tras A=9 | 21 | 21 | OK |  |
| G-01 | Cat1 tras A=9 | 14 | 14 | OK |  |
| G-01 | Cat2 intacta | 7 | 7 | OK |  |
| G-01 | needsupdate antes del regrade (update_final_grade no marca) | {"course":0,"category":0,"A":0,"B":0,"C":0} | {"course":0,"category":0,"A":0,"B":0,"C":0} | OK | informativo |
| G-01 | ningún ítem queda con needsupdate | 0 | 0 | OK |  |
| G-01 | timemodified Cat2 sin escritura | 1791303986 | 1791303986 | OK |  |
| G-02 | devuelve error (no true) | true | true | OK | mensajes=["Can not do fast regrading after updating of raw grades"] |
| G-02 | total NO actualizado (sigue 10) | 10 | 10 | OK |  |
| G-02 | ítem curso needsupdate=1 | 1 | 1 | OK |  |
| G-02 | regrade completo posterior lo arregla | 14 | 14 | OK |  |
| G-04 | total inicial | 80 | 80 | OK |  |
| G-04 | set_locked con needsupdate=1: locked=0 y locktime programado | 0/1 | 0/1 | OK | esperado original: n/a (se bloquea tras el regrade) |
| G-04 | tras regrade: A locked | true | true | OK |  |
| G-04 | depends_on() de A bloqueado (no categoría) | 0 | 0 | OK |  |
| G-05 | needsupdate=0 + async: retorna true | true | true | OK |  |
| G-05 | no encola tarea | 0 | 0 | OK |  |
| G-06 | dos llamadas needsupdate=1 async: tareas encoladas | 1 | 1 | OK | ret1=true ret2=true |
| G-08 | cambio de método marca categoría+curso (needsupdate) | 1/1 | 1/1 | OK |  |
| G-08 | ítems manuales no marcados | 0 | 0 | OK |  |

## Lecciones para la nueva plataforma

- Los 27 GC pueden usarse **tal cual** como oráculo de la estrategia de agregación (salvo GC-14b: dejar `keephigh` fuera del alcance o parametrizarlo como "deshabilitado por defecto"). Convertir el script `validacion-calificaciones.php` en un generador de fixtures JSON (`items → esperado`) para JUnit evita recalcular a mano.
- Distinguir **valor de nota** (contrato estable) de **estado informativo** (`dropped/unknown/used`): Moodle tiene inconsistencias en estados (empates, excluidos reportados como `dropped`) que no conviene copiar; fijar la nota y definir estados propios y consistentes.
- Aplicar la **configuración forzada del sitio en el cálculo**, no solo en la edición (o no ofrecer ajustes forzados): en Moodle la fila de BD puede contradecir al cálculo (keephigh).
- Las validaciones devuelven **resultado tipado** (`Result<Formula, Error>`), nunca `string|true`.
- Programar el bloqueo de ítems sucios (`locktime`) es un detalle de concurrencia con el regrade; en la nueva plataforma hacerlo atómico con el cálculo o rechazar el bloqueo hasta que el ítem esté al día.
- Probar los tres caminos de cálculo con el **mismo** fixture: completo, incremental (G-01) y asíncrono (G-05/G-06). Verificado: el incremental no toca categorías no afectadas y se niega a operar con el ítem curso sucio (G-02).
- Reproducible en minutos (~9 s para 317 comprobaciones): integrar una réplica de este script en la CI del nuevo servicio como prueba de contraste cuando se actualice Moodle de referencia.

## Rutas clave en el código

Base: `/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/src/moodle/`.

| Tema | Archivo:línea |
|---|---|
| `keephigh` forzado (ajuste) | `admin/settings/grades.php:147-148`; `lib/grade/grade_category.php:2684` (`apply_forced_settings`); aplicado al calcular en `lib/grade/grade_item.php:1736` |
| `array_diff` por valor (dropped) | `lib/grade/grade_category.php:752-755`; escritura de estados `:847-990` |
| `apply_limit_rules` | `lib/grade/grade_category.php:1781-1870` |
| `validate_formula` | `lib/grade/grade_item.php:2425-2495` |
| `set_hidden` ítem / categoría | `lib/grade/grade_item.php:750-770`; `lib/grade/grade_category.php:2621-2655` |
| `set_locked` (bloqueo diferido) | `lib/grade/grade_item.php:655-667`; `lib/grade/grade_grade.php:538` |
| `rescale_grades_keep_percentage` | `lib/grade/grade_item.php:980-1022` |
| Camino rápido de regrade | `lib/gradelib.php:1162-1381` (mensaje en `:1180`) |
| `get_hiding_affected` / vista alumno | `lib/grade/grade_grade.php:806-1036`; `grade/report/lib.php:512-640` |
| Script de validación | `memory/attachments/moodle-lab/validacion-calificaciones.php` |
