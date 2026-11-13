/** Contratos del libro de calificaciones (backend `gradebook/internal/web`). Los decimales llegan como números JSON (BigDecimal). */

/** Una nota en la escala del curso. `value`: ya a 2 decimales; nulo = sin nota (nunca 0). `passed`: alcanza la mínima (nulo sin nota). */
export interface Grade { ratio: number | null; value: number | null; label: string | null; passed: boolean | null; definitive: boolean; pending: number }

export interface Totals { official: Grade; preview: Grade }

export type CategoryKind = 'ROOT' | 'BLOCK' | 'CATEGORY';
export type CategoryStatus = 'OPEN' | 'CLOSED';

/** `weight`: porcentaje bajo un padre PERCENT (nulo si no); `weightsSum`: suma de los de sus hijos (solo PERCENT). */
export interface GridCategory {
  id: string; parentId: string | null; depth: number; kind: CategoryKind; name: string; method: 'SUM' | 'PERCENT';
  weight: number | null; weightsSum: number | null; status: CategoryStatus;
}

export type ItemSource = 'ACTIVITY' | 'MANUAL' | 'QUALITATIVE';

/**
 * `ref`: la tarea o la fila del ítem (clave de las celdas de cada fila). `itemId`: la fila del ítem (nula en una tarea sin fila);
 * `activityItemId`: la tarea. `live`: solo tareas, visible para los estudiantes. `addedAfterClose`: tarea que llegó por su fecha a un
 * bloque ya cerrado; no cuenta en él hasta reabrirlo y volver a cerrarlo (Ruling 24).
 */
export interface GridColumn {
  ref: string; itemId: string | null; activityItemId: string | null; source: ItemSource; name: string; categoryId: string;
  maxPoints: number | null; labels: string[] | null; weight: number | null; published: boolean; live: boolean | null; virtual: boolean;
  addedAfterClose: boolean;
}

/** `weights_must_sum_100` es un error; `unweighted` solo informa (Ruling 28). */
export interface GridWarning { categoryId: string; reason: 'weights_must_sum_100' | 'unweighted' | string; sum: number | null }

export type CellState = 'PENDING' | 'SUBMITTED' | 'GRADED' | 'MISSED' | 'EXEMPT';

/** `closed`: el valor es el de la foto del bloque cerrado; `changedAfterClose`: la nota viva ya no es la de la foto; `version`: la de la fila del libro. */
export interface GridCell {
  state: CellState; points: number | null; label: string | null; exemptReason: string | null; closed: boolean; maxAtClose: number | null;
  changedAfterClose: boolean; version: number | null;
}

export type Enrolment = 'ACTIVE' | 'SUSPENDED' | 'EXPIRED';

export interface GridRow {
  userId: string; name: string; enrolment: Enrolment; cells: Record<string, GridCell>; categories: Record<string, Totals>;
  official: Grade; preview: Grade; ungradedSubmissions: number;
}

export interface GridView {
  scale: number; passing: number; categories: GridCategory[]; columns: GridColumn[]; warnings: GridWarning[]; rows: GridRow[];
  page: number; size: number; totalRows: number;
}

export interface GridFilter { group: string | null; q: string; page: number }

/** Celda que se escribe: la fila del ítem (manual o cualitativo) o la tarea (solo para exonerar). */
export interface CellTarget { itemId?: string; activityItemId?: string; userId: string }

export interface GradeInput extends CellTarget { points?: number | null; label?: string | null; version: number }
export interface ExemptInput extends CellTarget { exempt: boolean; reason?: string; version: number }

/** Respuesta de una escritura de celda y `current` de un 409 GRADEBOOK_CONFLICT. */
export interface CellValue { ref: string; userId: string; points: number | null; label: string | null; exempt: boolean; reason: string | null; version: number }

/** `state`: solo en los cambios de un cierre o reapertura (MISSED = cerrada sin entrega, vale 0). */
export interface HistoryValue { points: number | null; label: string | null; exempt: boolean; reason: string | null; state?: CellState }
export type HistorySource = 'GRID' | 'IMPORT' | 'CLOSE' | 'REOPEN' | 'EXEMPT' | 'ACTIVITY' | 'SYSTEM';
export interface HistoryEntry { id: string; at: string; source: HistorySource; reason: string | null; actorId: string | null; actorName: string | null; before: HistoryValue | null; after: HistoryValue | null }

export interface ZeroCell { userId: string; name: string; ref: string; item: string }
export interface Ungraded { userId: string; name: string; activityItemId: string; title: string }
export interface WeightProblem { categoryId: string; name: string; sum: number | null }

/** `weights` y `ungraded` impiden cerrar; `unweighted` solo avisa. */
export interface ClosePreview { categoryId: string | null; students: number; zeroCells: ZeroCell[]; ungraded: Ungraded[]; weights: WeightProblem[]; unweighted: WeightProblem[] }
export interface CloseResult { categoryId: string | null; status: CategoryStatus; version: number; snapshots: number; missedCells: number; pinnedTasks: number }

/** Lo mínimo de la estructura que necesita la cuadrícula: la versión de cada categoría para cerrar y reabrir. */
export interface StructureCategory { id: string; kind: CategoryKind; version: number; categories: StructureCategory[] }
export interface StructureView { root: StructureCategory }

export type ExportView = 'official' | 'full';

export interface ImportWarning { position: number; column: string; reason: string }
export interface ImportCell { itemId: string; column: string; value: string; outcome: 'CHANGE' | 'SAME' | 'ERROR' | 'SKIPPED'; problem: string | null }
export interface ImportRow { line: number; person: string | null; userId: string | null; name: string | null; outcome: 'ERROR' | 'CHANGES' | 'UNCHANGED'; problems: string[]; cells: ImportCell[] }
export interface ImportResult { applied: boolean; warnings: ImportWarning[]; rows: ImportRow[]; summary: { rows: number; errorRows: number; changedRows: number; changedCells: number } }
