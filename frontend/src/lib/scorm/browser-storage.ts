/**
 * File: scorm/browser-storage.ts
 *
 * What the SCORM player's autosave leaves in the browser (`scorm:<attemptId>:<scoId>`, see `autosave.ts`) and how it is deleted.
 * Separate module with no dependencies: the shell's logout (all routes) imports it without dragging in the autosave.
 *
 * Each copy carries `courseId` and `itemId` (so those of an activity are found before the attempt is known, to send them before
 * launch), the `seq` of the last `commit`, the changes merged since the last confirmed save, whether there was a `terminate` and the time.
 */

/**
 * Type: EnumerableStorage
 *
 * What is needed to walk all the keys (`localStorage`).
 */
export type EnumerableStorage = Pick<Storage, 'getItem' | 'removeItem' | 'key' | 'length'>;

/**
 * Interface: ScormCopy
 *
 * Local copy of a module's unconfirmed `commit`.
 */
export interface ScormCopy { courseId: string; itemId: string; seq: number; changes: Record<string, string>; terminate: boolean; at: number }

/**
 * Constant: SCORM_STORAGE_MAX_AGE_MS
 *
 * How long an unconfirmed copy may stay in the browser (shared computers): 24 h.
 */
export const SCORM_STORAGE_MAX_AGE_MS = 24 * 60 * 60 * 1000;
const PREFIX = 'scorm:';

/**
 * Function: scormStorageKey
 *
 * Key of a module's copy within an attempt: `scorm:<attemptId>:<scoId>`.
 */
export const scormStorageKey = (attemptId: string, scoId: string) => `${PREFIX}${attemptId}:${scoId}`;

const isChanges = (v: unknown): v is Record<string, string> =>
  typeof v === 'object' && v !== null && !Array.isArray(v) && Object.values(v as Record<string, unknown>).every((x) => typeof x === 'string');

/**
 * Function: freshCopy
 *
 * A valid copy written less than 24 h ago (those without a time or unreadable count as old).
 */
export function freshCopy(raw: string | null, now: number): ScormCopy | null {
  let c: Partial<ScormCopy> | null;
  try { c = JSON.parse(raw ?? 'null'); } catch { return null; }
  if (!c || typeof c !== 'object') return null;
  if (typeof c.courseId !== 'string' || typeof c.itemId !== 'string' || typeof c.seq !== 'number' || !Number.isSafeInteger(c.seq) || c.seq < 1) return null;
  if (!isChanges(c.changes) || typeof c.at !== 'number' || Math.abs(now - c.at) > SCORM_STORAGE_MAX_AGE_MS) return null;
  return { courseId: c.courseId, itemId: c.itemId, seq: c.seq, changes: c.changes, terminate: c.terminate === true, at: c.at };
}

/** The keys that start with `prefix` (they are copied before deleting: deleting changes the indexes). */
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
 * Function: readScormCopies
 *
 * The fresh copies that satisfy `match`, with their attempt and their module (from the key).
 */
export function readScormCopies(storage: EnumerableStorage | null | undefined, now: number, match: (c: ScormCopy, attemptId: string) => boolean): { attemptId: string; scoId: string; copy: ScormCopy }[] {
  if (!storage) return [];
  const out: { attemptId: string; scoId: string; copy: ScormCopy }[] = [];
  try {
    for (const key of keysWith(storage, PREFIX)) {
      const [attemptId, scoId] = key.slice(PREFIX.length).split(':');
      const copy = freshCopy(storage.getItem(key), now);
      if (attemptId && scoId && copy && match(copy, attemptId)) out.push({ attemptId, scoId, copy });
    }
  } catch { /* ídem */ }
  return out;
}

/** Deletes an attempt's copies (finished, opened in review or in preview). */
export function clearAttemptScormStorage(storage: EnumerableStorage | null | undefined, attemptId: string) {
  removeAll(storage, `${PREFIX}${attemptId}:`);
}

/** Deletes the copies of all attempts (on logout). */
export function clearAllScormStorage(storage: EnumerableStorage | null | undefined) {
  removeAll(storage, PREFIX);
}

/** Deletes the copies older than 24 h (or unreadable, or without a time) of all attempts. */
export function pruneScormStorage(storage: EnumerableStorage | null | undefined, now: number = Date.now()) {
  removeAll(storage, PREFIX, (k) => freshCopy(storage!.getItem(k), now) != null);
}
