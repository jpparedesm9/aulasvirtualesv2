import { isApiError } from '@/lib/api/problem';

/**
 * File: gradebook/errors.ts
 *
 * Classification of the gradebook errors and translation into message keys under `gradebook`.
 */

/**
 * Interface: FieldProblem
 *
 * A gradebook validation error: `errors:[{field, reason, …}]` (e.g. `max` in `above_max`).
 */
export interface FieldProblem { field: string; reason: string; max?: number; sum?: number }

/**
 * Function: problemOf
 *
 * The problem properties (RFC 9457) sent by the domain: `current`, `ungraded`, `weights`, `reason`, `errors`…
 */
export function problemOf(e: unknown): Record<string, unknown> | null {
  return isApiError(e) && e.problem ? (e.problem as unknown as Record<string, unknown>) : null;
}

/**
 * Function: fieldProblems
 *
 * The field errors of a 422 (`errors[]`); it discards those that carry no `reason` as text.
 */
export function fieldProblems(e: unknown): FieldProblem[] {
  const errors = problemOf(e)?.errors;
  return Array.isArray(errors) ? (errors as FieldProblem[]).filter((x) => x && typeof x.reason === 'string') : [];
}

const KNOWN = new Set([
  'GRADEBOOK_CONFLICT', 'GRADEBOOK_BLOCK_CLOSED', 'GRADEBOOK_BLOCK_OPEN', 'GRADEBOOK_UNGRADED_SUBMISSIONS', 'GRADEBOOK_WEIGHTS_INCOMPLETE', 'GRADEBOOK_TEMPLATE_LOCKED',
  'GRADEBOOK_TEMPLATE_NOT_APPLICABLE', 'GRADEBOOK_CATEGORY_IN_USE', 'GRADEBOOK_OVERRIDE_FORBIDDEN', 'GRADEBOOK_OPEN_ACTIVITIES', 'COURSE_READ_ONLY', 'FORBIDDEN', 'NOT_FOUND', 'VALIDATION',
]);
const FILE_REASONS = new Set(['too-large', 'no-header', 'too-many-rows', 'not-utf8', 'no-person-column', 'too-many-columns', 'no-valid-rows']);

/**
 * Function: errorKey
 *
 * Message key under `gradebook` (`errors.*`, or `fileErrors.*` for an unreadable file); `errors.generic` if unknown.
 */
export function errorKey(e: unknown): string {
  if (!isApiError(e)) return 'errors.generic';
  if (e.code === 'IMPORT_FILE_INVALID') {
    const reason = problemOf(e)?.reason;
    return typeof reason === 'string' && FILE_REASONS.has(reason) ? `fileErrors.${reason}` : 'fileErrors.invalid';
  }
  return KNOWN.has(e.code) ? `errors.${e.code}` : 'errors.generic';
}

/**
 * Constant: CELL_REASONS
 *
 * Reasons for a cell with its own message (`gradebook.cellErrors.*`); the rest are shown as `invalid`.
 */
const CELL_REASONS = new Set(['network', 'not_a_number', 'too_many_decimals', 'negative', 'above_max', 'not_a_label', 'not_allowed', 'activity_read_only', 'not_gradable']);
/**
 * Function: cellErrorKey
 *
 * Message key of a cell according to the reason (`cellErrors.<reason>`; `invalid` if unknown).
 */
export const cellErrorKey = (reason: string) => `cellErrors.${CELL_REASONS.has(reason) ? reason : 'invalid'}`;

/**
 * Function: isTransient
 *
 * A network or server (5xx) failure: what was typed is not lost, it can be retried.
 */
export const isTransient = (e: unknown) => !isApiError(e) || e.status >= 500;

/**
 * Function: isFinal
 *
 * Errors after which a write makes no sense to repeat as-is (the cell can no longer be written): closed block, read-only
 * course, no permission or nonexistent.
 */
const FINAL = new Set(['GRADEBOOK_BLOCK_CLOSED', 'COURSE_READ_ONLY', 'FORBIDDEN', 'NOT_FOUND']);
export const isFinal = (e: unknown) => isApiError(e) && FINAL.has(e.code);

/**
 * Function: structureErrorKey
 *
 * Reasons of a 422 on the structure or the settings with their own message (`gradebook.structure.fieldErrors.*`); the rest, `invalid`.
 */
const STRUCTURE_REASONS = new Set([
  'required', 'overlaps_block', 'before_start', 'not_allowed', 'sum_has_categories', 'block_only_under_root', 'too_deep', 'cycle', 'below_existing_grades',
  'label_in_use', 'invalid_count', 'duplicate', 'weights_must_sum_100', 'missing_child', 'not_a_child', 'not_percent', 'root_not_movable', 'root_not_deletable', 'empty', 'out_of_scale',
  'activity_read_only', 'activity_always_published', 'percent_without_children', 'too_many',
]);
export const structureErrorKey = (reason: string) => `structure.fieldErrors.${STRUCTURE_REASONS.has(reason) ? reason : 'invalid'}`;

/**
 * Function: baseField
 *
 * The field of an error without its index: `labels[2]` → `labels`, `weights[0].weight` → `weights`.
 */
export const baseField = (field: string) => field.replace(/\[.*$/, '');

/**
 * Function: problemsByField
 *
 * The errors of a 422 by field (without index): the first of each field.
 */
export function problemsByField(e: unknown): Record<string, FieldProblem> {
  const out: Record<string, FieldProblem> = {};
  for (const p of fieldProblems(e)) {
    const k = baseField(String(p.field ?? ''));
    if (!(k in out)) out[k] = p;
  }
  return out;
}

/**
 * Constant: STALE
 *
 * Reasons of a 422 that mean the tree changed underneath: after showing them the structure is read again.
 */
export const STALE = new Set(['missing_child', 'not_a_child', 'not_percent']);

/**
 * Function: isConflict
 *
 * A version conflict: someone else changed the category (Ruling 14).
 */
export const isConflict = (e: unknown) => isApiError(e) && e.code === 'GRADEBOOK_CONFLICT';
