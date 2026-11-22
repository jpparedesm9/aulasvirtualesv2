import { isApiError } from '@/lib/api/problem';
import { freshEntry } from './browser-storage';
import type { AnswerInput, QuizResponse } from './types';

export {
  browserStorage, clearAllQuizStorage, clearAttemptStorage, pruneQuizStorage, QUIZ_STORAGE_MAX_AGE_MS, type EnumerableStorage,
} from './browser-storage';

/**
 * File: quiz/autosave.ts
 *
 * Autosave of an attempt (spec frente E delivery 2 §7, «Responder»). No React or DOM: `send`, `storage` and the timers are
 * injected, so it is tested with fake timers.
 *
 * - Each question waits `delayMs` (800 ms) after the last change and goes out on its own, with its next `seq`; a question never has two
 *   sends in flight: a change during a send goes out when it finishes. Retrying the same send repeats its `seq` (it does not raise it): this way a late
 *   retry never beats a later change.
 * - What is unconfirmed is stored in `storage` (`quiz:<attemptId>:<position>`): without a network (or 5xx, 429) it is retried with growing wait
 *   (1 s, 2 s, 4 s… up to 30 s) or right away with `retryNow()` (when the connection returns); on reload, `restore()` recovers it and `retryNow()`
 *   resends it. With the session down (401, 403) it is kept and retrying continues (state `auth`); with another rejection (404…) it is kept
 *   without retrying on its own (`error`). It is only deleted on confirmation, on a conflict, on a 422 (the answer is not valid) or on closing.
 * - `dispose()` shuts it down completely (no timers or retries): what is unconfirmed stays in `storage` for the next instance.
 * - 409 `QUIZ_STALE_ANSWER` (another tab saved a higher `seq`): the server wins. Its answer and its `seq` are adopted and
 *   `conflict` is emitted; it is never silently overwritten. If the server has the same answer (the send had arrived), it counts as saved.
 * - 409 `QUIZ_ATTEMPT_CLOSED` or `COURSE_READ_ONLY`: the attempt no longer admits changes. The queue and `storage` are emptied and `closed` is emitted.
 * - Privacy (shared school computers): each entry carries the time it was written (`at`); `restore()` ignores and deletes those older than
 *   24 h (and those without a time), and `pruneQuizStorage` sweeps those of all attempts. The screen deletes those of an attempt that is no longer
 *   in progress (`clearAttemptStorage`) and logout all of them (`clearAllQuizStorage`). Nothing is deleted on entering: with the session
 *   down in the middle of the exam (`auth`) what is unconfirmed must survive signing in again.
 */

/**
 * Type: AutosaveStatus
 *
 * Save status of a question: `pending` (change waiting), `saving`, `saved`, `unsaved` (no network or server error, it is
 * retried), `auth` (session down or no permission, it is kept and retried) and `error` (rejection that is not retried on its own).
 */
export type AutosaveStatus = 'pending' | 'saving' | 'saved' | 'unsaved' | 'auth' | 'error';
/**
 * Type: ClosedCode
 *
 * Error codes with which the server indicates that the attempt no longer admits changes.
 */
export type ClosedCode = 'QUIZ_ATTEMPT_CLOSED' | 'COURSE_READ_ONLY';
/**
 * Type: AutosaveEvent
 *
 * Autosave events: a question's status change, a conflict (the server's answer and `seq` win) or the attempt closing.
 */
export type AutosaveEvent =
  | { type: 'status'; position: number; status: AutosaveStatus }
  | { type: 'conflict'; position: number; response: QuizResponse | null; seq: number }
  | { type: 'closed'; code: ClosedCode };

export type AutosaveStorage = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;
export interface AutosaveTimers { setTimeout: (fn: () => void, ms: number) => unknown; clearTimeout: (id: unknown) => void }

/**
 * Interface: AutosaveOptions
 *
 * Dependencies of <createAutosave>, all injectable so it can be tested without React or DOM.
 */
export interface AutosaveOptions {
  attemptId: string;
  send: (position: number, body: AnswerInput) => Promise<unknown>;
  /** `localStorage`; null (or if it fails, e.g. in private browsing) stores nothing in the browser. */
  storage?: AutosaveStorage | null;
  /** The `seq` the server has for each question (the attempt view). */
  seqs: Record<number, number>;
  delayMs?: number;
  timers?: AutosaveTimers;
  /** Clock (ms) for the time of each entry; `Date.now` by default. */
  now?: () => number;
}

/**
 * Interface: Autosave
 *
 * Autosave instance of an attempt.
 */
export interface Autosave {
  change: (position: number, response: QuizResponse | null) => void;
  /** Sends right now what was waiting and resolves when nothing remains in flight (whatever fails stays «sin guardar»). */
  flush: () => Promise<void>;
  /** Retries right now what was left unsaved (when the connection returns). */
  retryNow: () => void;
  /**
   * What was left in the browser from a previous visit and the server does not have, to show it. It sends nothing (it serves when preparing the
   * initial state): it stays «sin confirmar» and goes out with `retryNow()`.
   */
  restore: () => Record<number, QuizResponse | null>;
  /** Questions with changes not yet confirmed. */
  pending: () => number[];
  on: (listener: (event: AutosaveEvent) => void) => () => void;
  dispose: () => void;
}

/**
 * Constant: MAX_RETRY_MS
 *
 * Cap of the wait between retries (1 s, 2 s, 4 s… up to 30 s).
 */
const MAX_RETRY_MS = 30_000;
/** The environment's, read on every call (so the tests' fake timers also work). */
const globalTimers: AutosaveTimers = {
  setTimeout: (fn, ms) => globalThis.setTimeout(fn, ms),
  clearTimeout: (id) => globalThis.clearTimeout(id as ReturnType<typeof setTimeout>),
};
const CLOSED: ReadonlySet<string> = new Set<ClosedCode>(['QUIZ_ATTEMPT_CLOSED', 'COURSE_READ_ONLY']);

/**
 * Interface: Slot
 *
 * Internal state of a question: its `seq`, the change not yet sent (`draft`), the last unconfirmed send (`unconfirmed`), its
 * timer and the send in flight.
 */
interface Slot {
  /** Last `seq` used or seen on the server. */
  seq: number;
  /** The last change, if not yet sent. */
  draft?: { response: QuizResponse | null };
  /** The last send, if not confirmed (to retry with the same `seq`; without `seq` if it has not gone out yet). */
  unconfirmed?: { response: QuizResponse | null; seq?: number };
  timer?: unknown;
  inflight?: Promise<void>;
  retries: number;
}

/**
 * Function: sameResponse
 *
 * Structural equality of two responses (JSON with keys in the same order as the server sends them is not guaranteed).
 */
export function sameResponse(a: QuizResponse | null | undefined, b: QuizResponse | null | undefined): boolean {
  return JSON.stringify(normalize(a ?? null)) === JSON.stringify(normalize(b ?? null));
}

function normalize(r: QuizResponse | null): unknown {
  if (!r) return null;
  switch (r.type) {
    case 'chosen': return { type: r.type, optionIds: [...r.optionIds].sort() };
    case 'matched': return { type: r.type, pairs: Object.entries(r.pairIdToAnswer).sort(([a], [b]) => a.localeCompare(b)) };
    default: return r;
  }
}

/**
 * Function: transient
 *
 * The server did not respond (network down, 5xx, 429): it is retried.
 */
const transient = (e: unknown) => !isApiError(e) || e.status >= 500 || e.status === 0 || e.status === 429;
/**
 * Function: auth
 *
 * Session down or no permission (e.g. it expired in the middle of the exam): it is kept and retried after signing in again.
 */
const auth = (e: unknown) => isApiError(e) && (e.status === 401 || e.status === 403);

/**
 * Function: createAutosave
 *
 * Creates the autosave of an attempt: it groups each question's changes, sends them with an increasing `seq`, stores what is unconfirmed in
 * the browser and retries. The complete rules (409 conflicts, attempt closing, privacy of what is stored) are in the header
 * of this file.
 *
 * Parameters:
 *
 *    options - <AutosaveOptions>: attempt, send function, storage, the server's `seq` per question and, optionally, delay
 *              (800 ms), timers and clock.
 *
 * Returns:
 *
 *    An <Autosave> with `change`, `flush`, `retryNow`, `restore`, `pending`, `on` and `dispose`.
 */
export function createAutosave({ attemptId, send, storage = null, seqs, delayMs = 800, timers = globalTimers, now = Date.now }: AutosaveOptions): Autosave {
  const slots = new Map<number, Slot>();
  const listeners = new Set<(e: AutosaveEvent) => void>();
  let closed = false;
  let disposed = false;

  const key = (position: number) => `quiz:${attemptId}:${position}`;
  const emit = (e: AutosaveEvent) => listeners.forEach((l) => l(e));
  const status = (position: number, s: AutosaveStatus) => emit({ type: 'status', position, status: s });
  const slot = (position: number): Slot => {
    let s = slots.get(position);
    if (!s) slots.set(position, (s = { seq: seqs[position] ?? 0, retries: 0 }));
    return s;
  };
  const clearTimer = (s: Slot) => {
    if (s.timer !== undefined) timers.clearTimeout(s.timer);
    s.timer = undefined;
  };
  const store = (position: number, value: { response: QuizResponse | null; seq?: number }) => {
    try { storage?.setItem(key(position), JSON.stringify({ ...value, at: now() })); } catch { /* sin espacio o sin permiso: solo queda en memoria */ }
  };
  const forget = (position: number) => {
    try { storage?.removeItem(key(position)); } catch { /* ídem */ }
  };

  function close(code: ClosedCode) {
    if (closed) return;
    closed = true;
    for (const [position, s] of slots) {
      clearTimer(s);
      s.draft = undefined;
      s.unconfirmed = undefined;
      forget(position);
    }
    emit({ type: 'closed', code });
  }

  function sendNow(position: number) {
    const s = slot(position);
    clearTimer(s);
    if (closed || disposed || s.inflight) return;
    let body: AnswerInput;
    if (s.draft) {
      body = { response: s.draft.response, seq: ++s.seq };
      s.draft = undefined;
    } else if (s.unconfirmed) {
      // Retry of the same send: the same `seq` (if the first one arrived, the server answers 409 with the same thing and it counts as saved).
      body = { response: s.unconfirmed.response, seq: s.unconfirmed.seq ?? ++s.seq };
      s.seq = Math.max(s.seq, body.seq);
    } else return;
    s.unconfirmed = { response: body.response, seq: body.seq };
    store(position, body);
    status(position, 'saving');
    s.inflight = send(position, body).then(
      () => {
        s.retries = 0;
        s.unconfirmed = undefined;
        if (!s.draft) { forget(position); status(position, 'saved'); }
      },
      (e: unknown) => {
        if (closed) return;
        if (isApiError(e) && CLOSED.has(e.code)) { close(e.code as ClosedCode); return; }
        if (isApiError(e) && e.code === 'QUIZ_STALE_ANSWER') {
          const p = (e.problem ?? {}) as { response?: QuizResponse | null; seq?: number };
          s.seq = Math.max(s.seq, typeof p.seq === 'number' ? p.seq : s.seq);
          s.unconfirmed = undefined;
          s.retries = 0;
          if (sameResponse(p.response, body.response)) {
            if (!s.draft) { forget(position); status(position, 'saved'); }
            return;
          }
          // The server wins: a change made in the meantime is also discarded (it was made without knowing about the other).
          clearTimer(s);
          s.draft = undefined;
          forget(position);
          emit({ type: 'conflict', position, response: p.response ?? null, seq: s.seq });
          status(position, 'saved');
          return;
        }
        if (transient(e) || auth(e)) {
          status(position, auth(e) ? 'auth' : 'unsaved');
          if (!s.draft && !disposed) s.timer = timers.setTimeout(() => sendNow(position), Math.min(MAX_RETRY_MS, 1000 * 2 ** s.retries++));
          return;
        }
        if (isApiError(e) && e.status === 422) {
          // The answer is not valid (it should not happen: the screen only sends valid shapes): retrying it is useless.
          s.unconfirmed = undefined;
          if (!s.draft) { forget(position); status(position, 'error'); }
          return;
        }
        // Another rejection (404…): it is not retried on its own, but the only copy of the answer is kept (it goes out with `retryNow`).
        if (!s.draft) status(position, 'error');
      },
    ).finally(() => {
      s.inflight = undefined;
      if (!closed && !disposed && s.draft && s.timer === undefined) sendNow(position);
    });
  }

  return {
    change(position, response) {
      if (closed || disposed) return;
      const s = slot(position);
      s.draft = { response };
      store(position, { response });
      clearTimer(s);
      status(position, 'pending');
      s.timer = timers.setTimeout(() => sendNow(position), delayMs);
    },

    async flush() {
      for (const [position, s] of slots) if (s.draft || (s.unconfirmed && !s.inflight)) sendNow(position);
      // A change made during a send goes out when it finishes: it waits until nothing remains in flight.
      let inflight = [...slots.values()].map((s) => s.inflight).filter(Boolean);
      while (inflight.length) {
        await Promise.all(inflight);
        inflight = [...slots.values()].map((s) => s.inflight).filter(Boolean);
      }
    },

    retryNow() {
      for (const [position, s] of slots) {
        if (s.unconfirmed && !s.inflight && !s.draft) { s.retries = 0; sendNow(position); }
      }
    },

    restore() {
      const out: Record<number, QuizResponse | null> = {};
      if (!storage) return out;
      for (const [p, serverSeq] of Object.entries(seqs)) {
        const position = Number(p);
        let raw: string | null = null;
        try { raw = storage.getItem(key(position)); } catch { raw = null; }
        if (raw == null) continue;
        const saved = freshEntry(raw, now());
        // Old (more than 24 h), without a time or unreadable: it is not recovered and is deleted.
        if (!saved) { forget(position); continue; }
        // With a `seq` the server has already reached, its content is equal or newer (this send arrived, or another tab wrote later).
        if (typeof saved.seq === 'number' && saved.seq <= serverSeq) { forget(position); continue; }
        out[position] = saved.response;
        slot(position).unconfirmed = { response: saved.response, seq: saved.seq };
      }
      return out;
    },

    pending: () => [...slots].filter(([, s]) => s.draft || s.unconfirmed).map(([position]) => position),

    on(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },

    dispose() {
      disposed = true;
      for (const s of slots.values()) clearTimer(s);
      listeners.clear();
    },
  };
}
