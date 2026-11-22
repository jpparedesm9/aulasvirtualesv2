import { isApiError } from '@/lib/api/problem';

/**
 * File: gradebook/errors.ts
 *
 * Clasificación de los errores del libro de calificaciones y traducción a claves de mensaje bajo `gradebook`.
 */

/**
 * Interface: FieldProblem
 *
 * Un error de validación del libro: `errors:[{field, reason, …}]` (p. ej. `max` en `above_max`).
 */
export interface FieldProblem { field: string; reason: string; max?: number; sum?: number }

/**
 * Function: problemOf
 *
 * Las propiedades del problema (RFC 9457) que manda el dominio: `current`, `ungraded`, `weights`, `reason`, `errors`…
 */
export function problemOf(e: unknown): Record<string, unknown> | null {
  return isApiError(e) && e.problem ? (e.problem as unknown as Record<string, unknown>) : null;
}

/**
 * Function: fieldProblems
 *
 * Los errores de campo de un 422 (`errors[]`); descarta los que no traen `reason` como texto.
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
 * Clave del mensaje bajo `gradebook` (`errors.*`, o `fileErrors.*` para un archivo ilegible); `errors.generic` si no se conoce.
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
 * Motivos de una celda con mensaje propio (`gradebook.cellErrors.*`); el resto se muestra como `invalid`.
 */
const CELL_REASONS = new Set(['network', 'not_a_number', 'too_many_decimals', 'negative', 'above_max', 'not_a_label', 'not_allowed', 'activity_read_only', 'not_gradable']);
/**
 * Function: cellErrorKey
 *
 * Clave del mensaje de una celda según el motivo (`cellErrors.<motivo>`; `invalid` si no se conoce).
 */
export const cellErrorKey = (reason: string) => `cellErrors.${CELL_REASONS.has(reason) ? reason : 'invalid'}`;

/**
 * Function: isTransient
 *
 * Un fallo de red o del servidor (5xx): lo escrito no se pierde, se puede volver a intentar.
 */
export const isTransient = (e: unknown) => !isApiError(e) || e.status >= 500;

/**
 * Function: isFinal
 *
 * Errores tras los que una escritura no tiene sentido repetirla tal cual (la celda ya no se puede escribir): bloque cerrado, curso de solo
 * lectura, sin permiso o inexistente.
 */
const FINAL = new Set(['GRADEBOOK_BLOCK_CLOSED', 'COURSE_READ_ONLY', 'FORBIDDEN', 'NOT_FOUND']);
export const isFinal = (e: unknown) => isApiError(e) && FINAL.has(e.code);

/**
 * Function: structureErrorKey
 *
 * Motivos de un 422 de la estructura o de los ajustes con mensaje propio (`gradebook.structure.fieldErrors.*`); el resto, `invalid`.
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
 * El campo de un error sin su índice: `labels[2]` → `labels`, `weights[0].weight` → `weights`.
 */
export const baseField = (field: string) => field.replace(/\[.*$/, '');

/**
 * Function: problemsByField
 *
 * Los errores de un 422 por campo (sin índice): el primero de cada campo.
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
 * Motivos de un 422 que significan que el árbol cambió por debajo: tras mostrarlos se vuelve a leer la estructura.
 */
export const STALE = new Set(['missing_child', 'not_a_child', 'not_percent']);

/**
 * Function: isConflict
 *
 * Un conflicto de versión: otra persona cambió la categoría (Ruling 14).
 */
export const isConflict = (e: unknown) => isApiError(e) && e.code === 'GRADEBOOK_CONFLICT';
