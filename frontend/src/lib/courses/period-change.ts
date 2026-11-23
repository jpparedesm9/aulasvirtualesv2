/**
 * File: courses/period-change.ts
 *
 * Period part of a course PATCH, shared by every form that edits a course.
 */

/**
 * Function: periodChange
 *
 * Builds the period fields of a course update. The period only travels when it changed: resending a closed period the course already had
 * would answer `PERIOD_CLOSED`.
 *
 * Parameters:
 *
 *    current - Id of the course's current period, or null when it has none.
 *    next    - Id picked in the form; empty means "no period".
 *
 * Returns:
 *
 *    `{}` when unchanged, `{ periodId }` to assign one, `{ clearPeriod: true }` to remove it.
 */
export const periodChange = (current: string | null, next: string): { periodId?: string; clearPeriod?: true } =>
  next === (current ?? '') ? {} : next ? { periodId: next } : { clearPeriod: true };
