import type { QuizResponse } from './types';

/**
 * File: quiz/browser-storage.ts
 *
 * What the quiz autosave leaves in the browser (`quiz:<attemptId>:<position>`, see `autosave.ts`) and how it is deleted.
 * Separate module with no dependencies: the shells' logout (all routes) imports it without dragging in the autosave.
 */

/**
 * Type: EnumerableStorage
 *
 * What is needed to walk all the keys (`localStorage`).
 */
export type EnumerableStorage = Pick<Storage, 'getItem' | 'removeItem' | 'key' | 'length'>;

/**
 * Constant: QUIZ_STORAGE_MAX_AGE_MS
 *
 * How long an unconfirmed answer may stay in the browser (24 h).
 */
export const QUIZ_STORAGE_MAX_AGE_MS = 24 * 60 * 60 * 1000;
const PREFIX = 'quiz:';

/**
 * Function: freshEntry
 *
 * A stored entry: valid and written less than `QUIZ_STORAGE_MAX_AGE_MS` ago (those without a time, from before this change, count as old; a time more than 24 h in the future is not valid either).
 */
export function freshEntry(raw: string | null, now: number): { response: QuizResponse | null; seq?: number } | null {
  let saved: { response?: QuizResponse | null; seq?: number; at?: unknown } | null;
  try { saved = JSON.parse(raw ?? 'null'); } catch { return null; }
  if (!saved || typeof saved !== 'object' || !('response' in saved)) return null;
  if (typeof saved.at !== 'number' || now - saved.at > QUIZ_STORAGE_MAX_AGE_MS || saved.at - now > QUIZ_STORAGE_MAX_AGE_MS) return null;
  return { response: saved.response ?? null, seq: saved.seq };
}

/**
 * Function: keysWith
 *
 * The keys that start with `prefix` (they are copied before deleting: deleting changes the indexes).
 */
function keysWith(storage: EnumerableStorage, prefix: string): string[] {
  const out: string[] = [];
  for (let i = 0; i < storage.length; i++) {
    const k = storage.key(i);
    if (k?.startsWith(prefix)) out.push(k);
  }
  return out;
}

function removeAll(storage: EnumerableStorage | null | undefined, prefix: string, keep: (key: string) => boolean = () => false) {
  if (!storage) return;
  try {
    for (const k of keysWith(storage, prefix)) if (!keep(k)) storage.removeItem(k);
  } catch { /* sin permiso (navegación privada): no hay nada que borrar */ }
}

/**
 * Function: clearAttemptStorage
 *
 * Deletes what was left in the browser for an attempt (e.g. on seeing it already submitted).
 */
export function clearAttemptStorage(storage: EnumerableStorage | null | undefined, attemptId: string) {
  removeAll(storage, `${PREFIX}${attemptId}:`);
}

/**
 * Function: clearAllQuizStorage
 *
 * Deletes the unconfirmed answers of all attempts (on logout).
 */
export function clearAllQuizStorage(storage: EnumerableStorage | null | undefined) {
  removeAll(storage, PREFIX);
}

/**
 * Function: hasPendingQuizAnswers
 *
 * Whether recent unconfirmed answers (less than 24 h old) remain in the browser: logging out would delete them.
 */
export function hasPendingQuizAnswers(storage: EnumerableStorage | null | undefined, now: number = Date.now()): boolean {
  if (!storage) return false;
  try {
    return keysWith(storage, PREFIX).some((k) => freshEntry(storage.getItem(k), now) != null);
  } catch {
    return false;
  }
}

/**
 * Function: pruneQuizStorage
 *
 * Deletes the entries older than 24 h (or unreadable, or without a time) of all attempts.
 */
export function pruneQuizStorage(storage: EnumerableStorage | null | undefined, now: number = Date.now()) {
  removeAll(storage, PREFIX, (k) => freshEntry(storage!.getItem(k), now) != null);
}

/**
 * Function: browserStorage
 *
 * `localStorage` if it exists and can be used (in private browsing it may throw).
 */
export function browserStorage(): Storage | null {
  try {
    return typeof window !== 'undefined' && window.localStorage ? window.localStorage : null;
  } catch {
    return null;
  }
}
