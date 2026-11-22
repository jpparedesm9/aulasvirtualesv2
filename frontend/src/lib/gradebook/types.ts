/**
 * File: gradebook/types.ts
 *
 * Gradebook contracts (backend `gradebook/internal/web`). Decimals arrive as JSON numbers (BigDecimal).
 */

/**
 * Interface: Grade
 *
 * A grade on the course scale. `value`: already at 2 decimals; null = no grade (never 0). `passed`: reaches the minimum (null without a grade).
 */
export interface Grade { ratio: number | null; value: number | null; label: string | null; passed: boolean | null; definitive: boolean; pending: number }

export interface Totals { official: Grade; preview: Grade }

export type CategoryKind = 'ROOT' | 'BLOCK' | 'CATEGORY';
export type CategoryStatus = 'OPEN' | 'CLOSED';

/**
 * Interface: GridCategory
 *
 * `weight`: percentage under a PERCENT parent (null if not); `weightsSum`: sum of its children's (PERCENT only).
 */
export interface GridCategory {
  id: string; parentId: string | null; depth: number; kind: CategoryKind; name: string; method: 'SUM' | 'PERCENT';
  weight: number | null; weightsSum: number | null; status: CategoryStatus;
}

export type ItemSource = 'ACTIVITY' | 'MANUAL' | 'QUALITATIVE';

/**
 * Type: ActivityKind
 *
 * The kind of a graded activity (`ACTIVITY` column); null on gradebook items.
 */
export type ActivityKind = 'ASSIGNMENT' | 'QUIZ' | 'SCORM';

/**
 * Interface: GridColumn
 *
 * `ref`: the activity or the item's row (key of the cells of each row). `itemId`: the item's row (null on an activity without a row);
 * `activityItemId`: the activity (task, quiz or SCORM package, according to `kind`). `live`: activities only, visible to students.
 * `addedAfterClose`: activity that reached an already closed block by its date; it does not count in it until it is reopened and closed again
 * (Ruling 24). `marksVisible=false`: students do not yet see their grades (a quiz with «nota después del cierre», until its overall
 * close): the column does not enter «Mis notas» or the official grade; the teacher sees it anyway.
 */
export interface GridColumn {
  ref: string; itemId: string | null; activityItemId: string | null; source: ItemSource; name: string; categoryId: string;
  maxPoints: number | null; labels: string[] | null; weight: number | null; published: boolean; live: boolean | null; virtual: boolean;
  addedAfterClose: boolean; kind: ActivityKind | null; marksVisible: boolean;
}

/**
 * Interface: GridWarning
 *
 * `weights_must_sum_100` is an error; `unweighted` only informs (Ruling 28).
 */
export interface GridWarning { categoryId: string; reason: 'weights_must_sum_100' | 'unweighted' | string; sum: number | null }

export type CellState = 'PENDING' | 'SUBMITTED' | 'GRADED' | 'MISSED' | 'EXEMPT';

/**
 * Interface: GridCell
 *
 * `closed`: the value is that of the closed block's snapshot; `changedAfterClose`: the live grade is no longer the snapshot's; `version`: the gradebook row's.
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
 * The gradebook grid of a course, paginated by rows (students).
 */
export interface GridView {
  scale: number; passing: number; categories: GridCategory[]; columns: GridColumn[]; warnings: GridWarning[]; rows: GridRow[];
  page: number; size: number; totalRows: number;
}

export interface GridFilter { group: string | null; q: string; page: number }

/**
 * Interface: CellTarget
 *
 * Cell being written: the item's row (manual or qualitative) or the task (only to exempt).
 */
export interface CellTarget { itemId?: string; activityItemId?: string; userId: string }

export interface GradeInput extends CellTarget { points?: number | null; label?: string | null; version: number }
export interface ExemptInput extends CellTarget { exempt: boolean; reason?: string; version: number }

/**
 * Interface: CellValue
 *
 * Response of a cell write and `current` of a 409 GRADEBOOK_CONFLICT.
 */
export interface CellValue { ref: string; userId: string; points: number | null; label: string | null; exempt: boolean; reason: string | null; version: number }

/** `state`: only in the changes of a close or reopening (MISSED = closed without submission, worth 0). */
export interface HistoryValue { points: number | null; label: string | null; exempt: boolean; reason: string | null; state?: CellState }
export type HistorySource = 'GRID' | 'IMPORT' | 'CLOSE' | 'REOPEN' | 'EXEMPT' | 'ACTIVITY' | 'SYSTEM';
export interface HistoryEntry { id: string; at: string; source: HistorySource; reason: string | null; actorId: string | null; actorName: string | null; before: HistoryValue | null; after: HistoryValue | null }

export interface ZeroCell { userId: string; name: string; ref: string; item: string }
export interface Ungraded { userId: string; name: string; activityItemId: string; title: string }
/** Activity still open for someone until `until` (e.g. a quiz before its close): it prevents closing. */
export interface OpenActivity { activityItemId: string; title: string; until: string }
export interface WeightProblem { categoryId: string; name: string; sum: number | null }

/**
 * Interface: ClosePreview
 *
 * `weights`, `open` and `ungraded` prevent closing; `unweighted` only warns.
 */
export interface ClosePreview {
  categoryId: string | null; students: number; zeroCells: ZeroCell[]; ungraded: Ungraded[]; weights: WeightProblem[]; unweighted: WeightProblem[]; open: OpenActivity[];
}
export interface CloseResult { categoryId: string | null; status: CategoryStatus; version: number; snapshots: number; missedCells: number; pinnedTasks: number }

export type Method = 'SUM' | 'PERCENT';

/**
 * Interface: StructureItem
 *
 * An item of the structure. `id`: the item's row (null on a task that does not have one yet: its place comes from its date, `virtual`);
 * `activityItemId`: the task. `weight`: percentage under a PERCENT parent (null if not, and on qualitative ones); `unweighted`: 0 % pending
 * assignment («sin porcentaje»). `live`: tasks only, visible to students.
 */
export interface StructureItem {
  id: string | null; source: ItemSource; activityItemId: string | null; name: string; maxPoints: number | null; labels: string[] | null;
  weight: number | null; unweighted: boolean; published: boolean; virtual: boolean; live: boolean | null; position: number | null;
  /** The kind of the activity (null on gradebook items). */ kind: ActivityKind | null;
}

/**
 * Interface: StructureCategory
 *
 * A category (the root, a block or a category). `weight`: its percentage under a PERCENT parent; `weightsSum`: the sum of its
 * children's (PERCENT only); `locked`: branch of a fixed institution template; `version`: goes in every write (Ruling 14). ISO dates.
 */
export interface StructureCategory {
  id: string; kind: CategoryKind; name: string; method: Method; weight: number | null; unweighted: boolean; weightsSum: number | null;
  position: number; startsOn: string | null; endsOn: string | null; templateBlockId: string | null; locked: boolean; status: CategoryStatus;
  version: number; categories: StructureCategory[]; items: StructureItem[];
}
export interface StructureView { root: StructureCategory }

/** A percentage of a child of a PERCENT parent: the category, the item's row or, for a task without a row, the task. */
export interface WeightInput { id: string; weight: number }

export interface CategoryInput { parentId: string | null; kind: 'BLOCK' | 'CATEGORY'; name: string; method: Method; startsOn: string | null; endsOn: string | null }
export interface CategoryUpdate { name: string; method: Method; startsOn: string | null; endsOn: string | null; weights?: WeightInput[]; version: number }
export interface CategoryMove { parentId: string; version: number; sourceWeights?: WeightInput[] }
export interface ItemInput { categoryId: string; source: 'MANUAL' | 'QUALITATIVE'; name: string; maxPoints?: number; labels?: string[] }
export interface ItemUpdate { name: string; maxPoints?: number; labels?: string[] }
export interface ItemMove { categoryId: string; sourceWeights?: WeightInput[] }
/** Body of the deletions: the category's version and the parent's new distribution if the deletion leaves it not adding up to 100. */
export interface Leave { version?: number; weights?: WeightInput[] }

/**
 * Interface: CourseSettings
 *
 * Course scale and minimum grade: `scale`/`passing` are the course's (null = inherits); `effective*` what governs; `institution*` what is
 * inherited; `version`: the gradebook root's.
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
 * «Mis notas»: a published item (or, inside a closed block, visible at close; Ruling 29). `weight`: its percentage under a PERCENT
 * parent; `effectiveWeight`: what it is really worth in its parent after distributing what does not yet count (in %, null inside a closed block);
 * `state`: PENDING, SUBMITTED (to be graded), GRADED, MISSED (closed without submission: worth 0) or EXEMPT; `feedback`: comment on the task.
 */
export interface MyItem {
  ref: string; source: ItemSource; name: string; maxPoints: number | null; labels: string[] | null; weight: number | null; effectiveWeight: number | null;
  state: CellState; points: number | null; label: string | null; exemptReason: string | null; feedback: string | null; closed: boolean;
  /** The kind of the activity (null on gradebook items). */ kind: ActivityKind | null;
}

/** A «Mis notas» category: `effectiveWeight` in its parent (in %; the snapshot's inside a closed block); `total` null if there is no calculation. */
export interface MyCategory {
  id: string; kind: CategoryKind; name: string; method: Method; weight: number | null; effectiveWeight: number | null; closed: boolean;
  total: Grade | null; categories: MyCategory[]; items: MyItem[];
}

/**
 * Interface: MyGrades
 *
 * «Mis notas» of a course: the official grade (only what is published) on the course's effective scale.
 */
export interface MyGrades {
  courseId: string; shortName: string; fullName: string; scale: number; passing: number; official: Grade; ungradedSubmissions: number; root: MyCategory;
}

/** A course in the «Mis notas» list (all the courses where the person is a student). */
export interface MyCourseGrade { courseId: string; shortName: string; fullName: string; scale: number; passing: number; official: Grade; ungradedSubmissions: number }

/** Qualitative equivalence: closed range of 2 decimals (Ruling 6). */
export interface Band { from: number; to: number; label: string }

/** The institution's grading scheme. */
export interface GradingScheme { scale: number; passing: number; courseMayOverride: boolean; bands: Band[] }
/** `passing` null = the scale's (7 or 70). */
export interface GradingSchemeInput { scale: number; passing: number | null; courseMayOverride: boolean; bands: Band[] }

/** A template node: stable `id` (used by the period close); null on a new one (the server assigns it). ISO dates. */
export interface TemplateNode {
  id: string | null; kind: 'BLOCK' | 'CATEGORY'; name: string; method: Method; weight: number; startsOn: string | null; endsOn: string | null; children: TemplateNode[];
}
/** `editable`: teachers can change the template's structure (if not, only add items). */
export interface GradingTemplate { editable: boolean; nodes: TemplateNode[] }

/**
 * Interface: BlockedCourse
 *
 * A course that could not be closed: `code` GRADEBOOK_UNGRADED_SUBMISSIONS, GRADEBOOK_WEIGHTS_INCOMPLETE, GRADEBOOK_OPEN_ACTIVITIES, another from the
 * domain or INTERNAL_ERROR.
 */
export interface BlockedCourse { courseId: string; code: string; ungraded: Ungraded[]; weights: WeightProblem[]; open: OpenActivity[] }
export interface CourseRef { id: string; shortName: string; fullName: string }
/**
 * Interface: PeriodCloseResult
 *
 * Report of the close of a block across all the courses of a period; `courses` names each course of the period.
 */
export interface PeriodCloseResult { closed: string[]; alreadyClosed: string[]; missingBlock: string[]; blocked: BlockedCourse[]; courses: CourseRef[] }
