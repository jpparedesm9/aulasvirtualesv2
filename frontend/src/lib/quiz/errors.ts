import { isApiError } from '@/lib/api/problem';
import { UnsupportedFileTypeError } from '@/lib/material/unsupported-file-type';
import { formatBytes } from '@/lib/utils/datetime';

type T = (key: string, values?: Record<string, string | number>) => string;

/**
 * File: quiz/errors.ts
 *
 * Translation of the quiz and question-bank errors into `quiz.errors.*` message keys.
 */

/**
 * Interface: FieldProblem
 *
 * An error from a 422 `VALIDATION`: the field with its path (`data.options[2].text`) and the reason (`length`, `needs-full-credit`, `notEmpty`…).
 */
export interface FieldProblem { field: string; reason: string }

const problemOf = (e: unknown): Record<string, unknown> | null => (isApiError(e) && e.problem ? (e.problem as unknown as Record<string, unknown>) : null);

/**
 * Function: fieldProblems
 *
 * The field errors of a 422 (`errors[]` of the problem); it discards those that do not carry `field` and `reason` as text.
 */
export function fieldProblems(e: unknown): FieldProblem[] {
  const errors = problemOf(e)?.errors;
  return Array.isArray(errors) ? (errors as FieldProblem[]).filter((x) => x && typeof x.field === 'string' && typeof x.reason === 'string') : [];
}

const CODES = new Set([
  'QUIZ_NOT_OPEN', 'QUIZ_NO_ATTEMPTS_LEFT', 'QUIZ_PASSWORD', 'QUIZ_ATTEMPT_CLOSED', 'QUIZ_STALE_ANSWER', 'QUIZ_STRUCTURE_LOCKED', 'QUIZ_NOT_ENOUGH_QUESTIONS',
  'QUIZ_REGRADE_INCOMPATIBLE', 'COURSE_READ_ONLY', 'ASSET_INVALID', 'QUOTA_EXCEEDED', 'FORBIDDEN', 'NOT_FOUND', 'CONFLICT', 'VALIDATION',
]);
/** Reasons for an unreadable import file (backend `ImportReport.fileInvalid`). */
const FILE_REASONS = new Set(['upload-too-large', 'too-many-questions', 'invalid-xml', 'too-complex', 'quiz-not-utf8', 'no-questions']);

/** The codes whose text depends on the screen: in the bank they talk about questions; in the quiz, about the quiz. */
const QUIZ_WORDED = new Set(['FORBIDDEN', 'NOT_FOUND']);

/**
 * Function: quizErrorMessage
 *
 * Translates a quiz or bank error (keys of `quiz.errors.*`, mirror of the backend's `error.quiz.*`); an unknown code
 * falls back to the generic message: the raw server text is never shown. With `context='quiz'`, 403 and 404 use `quiz.errors.quiz.*`.
 *
 * Parameters:
 *
 *    e       - The caught error.
 *    t       - Translation function of the `quiz.errors` namespace.
 *    context - `bank` (default) or `quiz`.
 */
export function quizErrorMessage(e: unknown, t: T, context: 'bank' | 'quiz' = 'bank'): string {
  if (e instanceof UnsupportedFileTypeError) return t('imageType');
  if (!isApiError(e)) return t('generic');
  const reason = problemOf(e)?.reason;
  if (e.code === 'IMPORT_FILE_INVALID') return t(`importFile.${typeof reason === 'string' && FILE_REASONS.has(reason) ? reason : 'invalid'}`);
  if (e.code === 'CONFLICT' && reason === 'expired') return t('importExpired');
  if (e.code === 'UPLOAD_TOO_LARGE') {
    const max = problemOf(e)?.maxBytes;
    return typeof max === 'number' ? t('UPLOAD_TOO_LARGE', { max: formatBytes(max) }) : t('UPLOAD_TOO_LARGE_GENERIC');
  }
  if (e.code === 'RATE_LIMITED' || e.status === 429) {
    // The key's brake (person and quiz) or the per-IP ceiling: with the wait in seconds if it arrived (body or `Retry-After`).
    const seconds = problemOf(e)?.retryAfterSeconds;
    return typeof seconds === 'number' && seconds > 0 ? t('RATE_LIMITED_WAIT', { seconds }) : t('RATE_LIMITED');
  }
  if (context === 'quiz' && QUIZ_WORDED.has(e.code)) return t(`quiz.${e.code}`);
  return CODES.has(e.code) ? t(e.code) : t('generic');
}

/**
 * Constant: MAX
 *
 * Length limits per field (backend `BankService`, `QuestionDataValidator`).
 */
const MAX = { name: 255, textMd: 20_000, markdown: 5000, text: 1000, category: 100 } as const;
const SIZED = new Set(['options', 'answers', 'pairs', 'distractors', 'items', 'images']);
const RANGED = new Set(['defaultPoints', 'fraction', 'minWords', 'maxWords']);
const SIMPLE: Record<string, string> = {
  required: 'required', duplicate: 'duplicate', 'positive-sum': 'positiveSum', magnitude: 'magnitude', negative: 'negative', 'above-max': 'aboveMax',
  taken: 'taken', notEmpty: 'notEmpty', inUse: 'inUse', immutable: 'immutable', sameCourse: 'sameCourse', tooMany: 'tooMany',
};

/** The last segment of the path without its index: `data.options[2].text` → `text`; `data.options` → `options`. */
const leafOf = (field: string) => field.split('.').pop()!.replace(/\[\d+\]$/, '');

/**
 * Function: fieldErrorMessage
 *
 * The message of a field error (keys `quiz.errors.fields.*`). Reasons arrive in camelCase and kebab-case; the length depends on the
 * field (`context="category"`: a category's name, up to 100). An unknown reason is shown as `invalid`.
 */
export function fieldErrorMessage({ field, reason }: FieldProblem, t: T, context: 'question' | 'category' = 'question'): string {
  const leaf = leafOf(field);
  switch (reason) {
    case 'length':
      if (context === 'category') return t('fields.lengthBetween', { max: MAX.category });
      if (field === 'name') return t('fields.lengthBetween', { max: MAX.name });
      if (field === 'textMd') return t('fields.lengthBetween', { max: MAX.textMd });
      if (leaf.endsWith('Md')) return t('fields.lengthMax', { max: MAX.markdown });
      return t('fields.lengthBetween', { max: MAX.text });
    case 'needs-full-credit': return t(leaf === 'answers' ? 'fields.needsFullCreditAnswer' : 'fields.needsFullCredit');
    case 'size': return SIZED.has(leaf) ? t(`fields.size.${leaf}`) : t('fields.invalid');
    case 'range': return RANGED.has(leaf) ? t(`fields.range.${leaf === 'maxWords' ? 'minWords' : leaf}`) : t('fields.invalid');
    case 'required': return t(field === 'data.correct' ? 'fields.correctRequired' : 'fields.required');
    default: return reason in SIMPLE ? t(`fields.${SIMPLE[reason]}`) : t('fields.invalid');
  }
}
