/**
 * File: gradebook/types.ts
 *
 * Contratos del libro de calificaciones (backend `gradebook/internal/web`). Los decimales llegan como números JSON (BigDecimal).
 */

/**
 * Interface: Grade
 *
 * Una nota en la escala del curso. `value`: ya a 2 decimales; nulo = sin nota (nunca 0). `passed`: alcanza la mínima (nulo sin nota).
 */
export interface Grade { ratio: number | null; value: number | null; label: string | null; passed: boolean | null; definitive: boolean; pending: number }

export interface Totals { official: Grade; preview: Grade }

export type CategoryKind = 'ROOT' | 'BLOCK' | 'CATEGORY';
export type CategoryStatus = 'OPEN' | 'CLOSED';

/**
 * Interface: GridCategory
 *
 * `weight`: porcentaje bajo un padre PERCENT (nulo si no); `weightsSum`: suma de los de sus hijos (solo PERCENT).
 */
export interface GridCategory {
  id: string; parentId: string | null; depth: number; kind: CategoryKind; name: string; method: 'SUM' | 'PERCENT';
  weight: number | null; weightsSum: number | null; status: CategoryStatus;
}

export type ItemSource = 'ACTIVITY' | 'MANUAL' | 'QUALITATIVE';

/**
 * Type: ActivityKind
 *
 * El tipo de una actividad con nota (columna `ACTIVITY`); nulo en los ítems del libro.
 */
export type ActivityKind = 'ASSIGNMENT' | 'QUIZ' | 'SCORM';

/**
 * Interface: GridColumn
 *
 * `ref`: la actividad o la fila del ítem (clave de las celdas de cada fila). `itemId`: la fila del ítem (nula en una actividad sin fila);
 * `activityItemId`: la actividad (tarea, cuestionario o paquete SCORM, según `kind`). `live`: solo actividades, visible para los estudiantes.
 * `addedAfterClose`: actividad que llegó por su fecha a un bloque ya cerrado; no cuenta en él hasta reabrirlo y volver a cerrarlo
 * (Ruling 24). `marksVisible=false`: los estudiantes aún no ven sus notas (un cuestionario con «nota después del cierre», hasta su cierre
 * general): la columna no entra en «Mis notas» ni en la nota oficial; el docente la ve igual.
 */
export interface GridColumn {
  ref: string; itemId: string | null; activityItemId: string | null; source: ItemSource; name: string; categoryId: string;
  maxPoints: number | null; labels: string[] | null; weight: number | null; published: boolean; live: boolean | null; virtual: boolean;
  addedAfterClose: boolean; kind: ActivityKind | null; marksVisible: boolean;
}

/**
 * Interface: GridWarning
 *
 * `weights_must_sum_100` es un error; `unweighted` solo informa (Ruling 28).
 */
export interface GridWarning { categoryId: string; reason: 'weights_must_sum_100' | 'unweighted' | string; sum: number | null }

export type CellState = 'PENDING' | 'SUBMITTED' | 'GRADED' | 'MISSED' | 'EXEMPT';

/**
 * Interface: GridCell
 *
 * `closed`: el valor es el de la foto del bloque cerrado; `changedAfterClose`: la nota viva ya no es la de la foto; `version`: la de la fila del libro.
 */
export interface GridCell {
  state: CellState; points: number | null; label: string | null; exemptReason: string | null; closed: boolean; maxAtClose: number | null;
  changedAfterClose: boolean; version: number | null;
}

export type Enrolment = 'ACTIVE' | 'SUSPENDED' | 'EXPIRED';

export interface GridRow {
  userId: string; name: string; enrolment: Enrolment; cells: Record<string, GridCell>; categories: Record<string, Totals>;
  official: Grade; preview: Grade; ungradedSubmissions: number;
}

/**
 * Interface: GridView
 *
 * La cuadrícula del libro de un curso, paginada por filas (estudiantes).
 */
export interface GridView {
  scale: number; passing: number; categories: GridCategory[]; columns: GridColumn[]; warnings: GridWarning[]; rows: GridRow[];
  page: number; size: number; totalRows: number;
}

export interface GridFilter { group: string | null; q: string; page: number }

/**
 * Interface: CellTarget
 *
 * Celda que se escribe: la fila del ítem (manual o cualitativo) o la tarea (solo para exonerar).
 */
export interface CellTarget { itemId?: string; activityItemId?: string; userId: string }

export interface GradeInput extends CellTarget { points?: number | null; label?: string | null; version: number }
export interface ExemptInput extends CellTarget { exempt: boolean; reason?: string; version: number }

/**
 * Interface: CellValue
 *
 * Respuesta de una escritura de celda y `current` de un 409 GRADEBOOK_CONFLICT.
 */
export interface CellValue { ref: string; userId: string; points: number | null; label: string | null; exempt: boolean; reason: string | null; version: number }

/** `state`: solo en los cambios de un cierre o reapertura (MISSED = cerrada sin entrega, vale 0). */
export interface HistoryValue { points: number | null; label: string | null; exempt: boolean; reason: string | null; state?: CellState }
export type HistorySource = 'GRID' | 'IMPORT' | 'CLOSE' | 'REOPEN' | 'EXEMPT' | 'ACTIVITY' | 'SYSTEM';
export interface HistoryEntry { id: string; at: string; source: HistorySource; reason: string | null; actorId: string | null; actorName: string | null; before: HistoryValue | null; after: HistoryValue | null }

export interface ZeroCell { userId: string; name: string; ref: string; item: string }
export interface Ungraded { userId: string; name: string; activityItemId: string; title: string }
/** Actividad todavía abierta para alguien hasta `until` (p. ej. un cuestionario antes de su cierre): impide cerrar. */
export interface OpenActivity { activityItemId: string; title: string; until: string }
export interface WeightProblem { categoryId: string; name: string; sum: number | null }

/**
 * Interface: ClosePreview
 *
 * `weights`, `open` y `ungraded` impiden cerrar; `unweighted` solo avisa.
 */
export interface ClosePreview {
  categoryId: string | null; students: number; zeroCells: ZeroCell[]; ungraded: Ungraded[]; weights: WeightProblem[]; unweighted: WeightProblem[]; open: OpenActivity[];
}
export interface CloseResult { categoryId: string | null; status: CategoryStatus; version: number; snapshots: number; missedCells: number; pinnedTasks: number }

export type Method = 'SUM' | 'PERCENT';

/**
 * Interface: StructureItem
 *
 * Un ítem de la estructura. `id`: la fila del ítem (nula en una tarea que aún no la tiene: su lugar sale de su fecha, `virtual`);
 * `activityItemId`: la tarea. `weight`: porcentaje bajo un padre PERCENT (nulo si no, y en los cualitativos); `unweighted`: 0 % por
 * asignar («sin porcentaje»). `live`: solo tareas, visible para estudiantes.
 */
export interface StructureItem {
  id: string | null; source: ItemSource; activityItemId: string | null; name: string; maxPoints: number | null; labels: string[] | null;
  weight: number | null; unweighted: boolean; published: boolean; virtual: boolean; live: boolean | null; position: number | null;
  /** El tipo de la actividad (nulo en los ítems del libro). */ kind: ActivityKind | null;
}

/**
 * Interface: StructureCategory
 *
 * Una categoría (la raíz, un bloque o una categoría). `weight`: su porcentaje bajo un padre PERCENT; `weightsSum`: la suma de los de sus
 * hijos (solo PERCENT); `locked`: rama de una plantilla fija de la institución; `version`: va en toda escritura (Ruling 14). Fechas ISO.
 */
export interface StructureCategory {
  id: string; kind: CategoryKind; name: string; method: Method; weight: number | null; unweighted: boolean; weightsSum: number | null;
  position: number; startsOn: string | null; endsOn: string | null; templateBlockId: string | null; locked: boolean; status: CategoryStatus;
  version: number; categories: StructureCategory[]; items: StructureItem[];
}
export interface StructureView { root: StructureCategory }

/** Un porcentaje de un hijo de un padre PERCENT: la categoría, la fila del ítem o, para una tarea sin fila, la tarea. */
export interface WeightInput { id: string; weight: number }

export interface CategoryInput { parentId: string | null; kind: 'BLOCK' | 'CATEGORY'; name: string; method: Method; startsOn: string | null; endsOn: string | null }
export interface CategoryUpdate { name: string; method: Method; startsOn: string | null; endsOn: string | null; weights?: WeightInput[]; version: number }
export interface CategoryMove { parentId: string; version: number; sourceWeights?: WeightInput[] }
export interface ItemInput { categoryId: string; source: 'MANUAL' | 'QUALITATIVE'; name: string; maxPoints?: number; labels?: string[] }
export interface ItemUpdate { name: string; maxPoints?: number; labels?: string[] }
export interface ItemMove { categoryId: string; sourceWeights?: WeightInput[] }
/** Cuerpo de los borrados: la versión de la categoría y el reparto nuevo del padre si el borrado lo deja sin sumar 100. */
export interface Leave { version?: number; weights?: WeightInput[] }

/**
 * Interface: CourseSettings
 *
 * Escala y nota mínima del curso: `scale`/`passing` son las del curso (nulo = hereda); `effective*` lo que rige; `institution*` lo que se
 * hereda; `version`: la de la raíz del libro.
 */
export interface CourseSettings {
  scale: number | null; passing: number | null; effectiveScale: number; effectivePassing: number; institutionScale: number; institutionPassing: number;
  courseMayOverride: boolean; version: number;
}
export interface CourseSettingsInput { scale: number | null; passing: number | null; version: number }

export type ExportView = 'official' | 'full';

export interface ImportWarning { position: number; column: string; reason: string }
export interface ImportCell { itemId: string; column: string; value: string; outcome: 'CHANGE' | 'SAME' | 'ERROR' | 'SKIPPED'; problem: string | null }
export interface ImportRow { line: number; person: string | null; userId: string | null; name: string | null; outcome: 'ERROR' | 'CHANGES' | 'UNCHANGED'; problems: string[]; cells: ImportCell[] }
export interface ImportResult { applied: boolean; warnings: ImportWarning[]; rows: ImportRow[]; summary: { rows: number; errorRows: number; changedRows: number; changedCells: number } }

/**
 * Interface: MyItem
 *
 * «Mis notas»: un ítem publicado (o, dentro de un bloque cerrado, visible al cerrar; Ruling 29). `weight`: su porcentaje bajo un padre
 * PERCENT; `effectiveWeight`: lo que vale de verdad en su padre tras repartir lo que aún no cuenta (en %, nulo dentro de un bloque cerrado);
 * `state`: PENDING, SUBMITTED (por calificar), GRADED, MISSED (cerrada sin entrega: vale 0) o EXEMPT; `feedback`: comentario de la tarea.
 */
export interface MyItem {
  ref: string; source: ItemSource; name: string; maxPoints: number | null; labels: string[] | null; weight: number | null; effectiveWeight: number | null;
  state: CellState; points: number | null; label: string | null; exemptReason: string | null; feedback: string | null; closed: boolean;
  /** El tipo de la actividad (nulo en los ítems del libro). */ kind: ActivityKind | null;
}

/** Una categoría de «Mis notas»: `effectiveWeight` en su padre (en %; el de la foto dentro de un bloque cerrado); `total` nulo si no hay cálculo. */
export interface MyCategory {
  id: string; kind: CategoryKind; name: string; method: Method; weight: number | null; effectiveWeight: number | null; closed: boolean;
  total: Grade | null; categories: MyCategory[]; items: MyItem[];
}

/**
 * Interface: MyGrades
 *
 * «Mis notas» de un curso: la nota oficial (solo lo publicado) en la escala efectiva del curso.
 */
export interface MyGrades {
  courseId: string; shortName: string; fullName: string; scale: number; passing: number; official: Grade; ungradedSubmissions: number; root: MyCategory;
}

/** Un curso de la lista «Mis notas» (todos los cursos en los que la persona es estudiante). */
export interface MyCourseGrade { courseId: string; shortName: string; fullName: string; scale: number; passing: number; official: Grade; ungradedSubmissions: number }

/** Equivalencia cualitativa: rango cerrado de 2 decimales (Ruling 6). */
export interface Band { from: number; to: number; label: string }

/** Esquema de calificación de la institución. */
export interface GradingScheme { scale: number; passing: number; courseMayOverride: boolean; bands: Band[] }
/** `passing` nulo = la de la escala (7 o 70). */
export interface GradingSchemeInput { scale: number; passing: number | null; courseMayOverride: boolean; bands: Band[] }

/** Un nodo de la plantilla: `id` estable (lo usa el cierre por periodo); nulo en uno nuevo (el servidor lo asigna). Fechas ISO. */
export interface TemplateNode {
  id: string | null; kind: 'BLOCK' | 'CATEGORY'; name: string; method: Method; weight: number; startsOn: string | null; endsOn: string | null; children: TemplateNode[];
}
/** `editable`: los docentes pueden cambiar la estructura de la plantilla (si no, solo añadir ítems). */
export interface GradingTemplate { editable: boolean; nodes: TemplateNode[] }

/**
 * Interface: BlockedCourse
 *
 * Un curso que no se pudo cerrar: `code` GRADEBOOK_UNGRADED_SUBMISSIONS, GRADEBOOK_WEIGHTS_INCOMPLETE, GRADEBOOK_OPEN_ACTIVITIES, otro del
 * dominio o INTERNAL_ERROR.
 */
export interface BlockedCourse { courseId: string; code: string; ungraded: Ungraded[]; weights: WeightProblem[]; open: OpenActivity[] }
export interface CourseRef { id: string; shortName: string; fullName: string }
/**
 * Interface: PeriodCloseResult
 *
 * Informe del cierre de un bloque en todos los cursos de un periodo; `courses` nombra a cada curso del periodo.
 */
export interface PeriodCloseResult { closed: string[]; alreadyClosed: string[]; missingBlock: string[]; blocked: BlockedCourse[]; courses: CourseRef[] }
