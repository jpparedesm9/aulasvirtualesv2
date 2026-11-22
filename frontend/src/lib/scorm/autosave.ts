import { isApiError } from '@/lib/api/problem';
import { readScormCopies, scormStorageKey, type ScormCopy } from './browser-storage';
import type { CommitBody } from './types';

export type { CommitBody } from './types';

/**
 * File: scorm/autosave.ts
 *
 * Sequenced autosave of a SCORM attempt (spec frente E delivery 3 §6), like the quizzes' (`lib/quiz/autosave.ts`). No
 * React or DOM: `send`, `storage`, the clock and the timers are injected.
 *
 * - Each `commit`/`terminate` from the container is written **immediately** to `storage` (`scorm:<attemptId>:<scoId>`, with the changes
 *   merged since the last confirmed save) and only then goes out to the network: this way it survives removing the iframe, closing the tab or
 *   losing the network. The copy is deleted on confirmation, only if its `seq` is not greater than the confirmed one: another instance of the same attempt
 *   (leaving and re-entering during the listening margin) may already have written a newer one under the same key.
 * - A module never has two sends in flight: what arrives during one is merged and goes out when it finishes, with the newest `seq` (the server
 *   only requires that it grow). A `seq` equal to or lower than the last one seen is ignored (a repeated message is never sent twice).
 * - Without a network (or 5xx, 429), and with the session down (401), it is retried with growing wait (1 s, 2 s, 4 s… up to 30 s) or right away with
 *   `retryNow()` (when the network returns). The state is `unsaved` without a network and `expired` with the session down (the notice asks to sign in).
 * - 403 (the person can no longer take the activity, e.g. lost the enrollment): it is not retried; the state is `forbidden` and the copy
 *   stays (on the next visit it is sent before launch and, if it gives 403 again, it is discarded).
 * - 409 `SCORM_STALE_COMMIT` (another tab or another device saved a higher `seq`): the server wins. What is pending for that module is discarded
 *   (also its local copy, up to the highest `seq` between what was sent and what is pending) and `stale` is emitted with its `{seq, cmi}` so it can be reloaded;
 *   it is never silently overwritten.
 * - 409 `SCORM_NOT_OPEN`, `COURSE_READ_ONLY` or `SCORM_ATTEMPT_FINISHED`: the attempt no longer admits changes. The queue and `storage` are emptied
 *   and `closed` is emitted.
 * - `pagehide()` (the tab closes): what is unconfirmed goes out with `fetch(…, {keepalive: true})` **only if the body does not exceed 60 KiB**
 *   (browsers cut `keepalive` at 64 KiB); otherwise the copy stays and is sent before launch on the next visit
 *   (<sendStoredScormCopies>).
 */

/**
 * Type: SaveStatus
 *
 * Save status of a module: `unsaved` without a network, `expired` with the session down, `forbidden` without permission and `error` on another rejection.
 */
export type SaveStatus = 'saving' | 'saved' | 'unsaved' | 'expired' | 'forbidden' | 'error';
/**
 * Type: ClosedCode
 *
 * Codes with which the server indicates that the attempt no longer admits changes.
 */
export type ClosedCode = 'SCORM_NOT_OPEN' | 'COURSE_READ_ONLY' | 'SCORM_ATTEMPT_FINISHED';
/**
 * Type: ScormAutosaveEvent
 *
 * Autosave events: a module's status, `stale` (the server wins, with its `seq` and its CMI to reload the module) and `closed`.
 */
export type ScormAutosaveEvent =
  | { type: 'status'; scoId: string; status: SaveStatus }
  | { type: 'stale'; scoId: string; seq: number; cmi: Record<string, string> }
  | { type: 'closed'; code: ClosedCode };

export type AutosaveStorage = Pick<Storage, 'getItem' | 'setItem' | 'removeItem' | 'key' | 'length'>;
export interface AutosaveTimers { setTimeout: (fn: () => void, ms: number) => unknown; clearTimeout: (id: unknown) => void }

/**
 * Interface: ScormAutosaveOptions
 *
 * Dependencies of <createScormAutosave>, all injectable.
 */
export interface ScormAutosaveOptions {
  attemptId: string;
  courseId: string;
  itemId: string;
  send: (scoId: string, body: CommitBody) => Promise<unknown>;
  /** `localStorage`; null (or if it fails, e.g. in private browsing) it stays in memory only. */
  storage?: AutosaveStorage | null;
  /** URL of the `PUT` without the module (`/bff/…/attempts/{attemptId}/scos`), for `keepalive` when the tab closes. */
  keepalive: string;
  /** The `seq` the server has for each module (the launch). */
  seqs?: Record<string, number>;
  now?: () => number;
  timers?: AutosaveTimers;
  /** `fetch` for `keepalive`; the global one by default, read on every call. */
  fetch?: typeof fetch;
}

/**
 * Interface: ScormAutosave
 *
 * Autosave instance of a SCORM attempt.
 */
export interface ScormAutosave {
  commit(scoId: string, seq: number, changes: Record<string, string>, terminate: boolean): void;
  /**
   * What was left in `storage` for this attempt and the server does not have (its `seq` is greater): it stays pending (it goes out with `retryNow()`) and is
   * returned to be merged over the launch CMI. Those the server already reached, or old ones, are deleted.
   */
  restore(): Record<string, { seq: number; changes: Record<string, string> }>;
  /** Sends what is pending right now and waits until nothing remains in flight (whatever fails stays pending). */
  flushPending(): Promise<void>;
  retryNow(): void;
  pagehide(): void;
  on(listener: (e: ScormAutosaveEvent) => void): () => void;
  /** Shuts down timers and listeners; what is unconfirmed stays in `storage` for the next visit. */
  dispose(): void;
}

/**
 * Constant: KEEPALIVE_MAX_BYTES
 *
 * Cap on the body of a `fetch` with `keepalive` (browsers cut at 64 KiB per document; a margin is left).
 */
export const KEEPALIVE_MAX_BYTES = 61_440;
const MAX_RETRY_MS = 30_000;
const CLOSED: ReadonlySet<string> = new Set<ClosedCode>(['SCORM_NOT_OPEN', 'COURSE_READ_ONLY', 'SCORM_ATTEMPT_FINISHED']);
const globalTimers: AutosaveTimers = {
  setTimeout: (fn, ms) => globalThis.setTimeout(fn, ms),
  clearTimeout: (id) => globalThis.clearTimeout(id as ReturnType<typeof setTimeout>),
};

/**
 * Function: sessionLost
 *
 * The session dropped (401): it is kept and retried, but the notice is not «sin conexión».
 */
const sessionLost = (e: unknown) => isApiError(e) && e.status === 401;
/**
 * Function: forbidden
 *
 * No permission (403: e.g. no longer enrolled): retrying is useless.
 */
const forbidden = (e: unknown) => isApiError(e) && e.status === 403;
/**
 * Function: retriable
 *
 * The server did not respond (network down, 5xx, 429) or the session dropped (401): it is kept and retried.
 */
const retriable = (e: unknown) => !isApiError(e) || e.status >= 500 || e.status === 0 || e.status === 429 || sessionLost(e);
/**
 * Function: storedSeq
 *
 * The `seq` of a stored copy (zero if there is none or it cannot be read: it can be deleted).
 */
function storedSeq(raw: string | null): number {
  try {
    const seq = (JSON.parse(raw ?? 'null') as { seq?: unknown } | null)?.seq;
    return typeof seq === 'number' ? seq : 0;
  } catch {
    return 0;
  }
}
/**
 * Function: bodyOf
 *
 * The exact body that travels (same key order in the normal `PUT` and in the `keepalive` one).
 */
const bodyOf = (p: CommitBody): CommitBody => ({ seq: p.seq, changes: p.changes, terminate: p.terminate });

/**
 * Interface: Slot
 *
 * Internal state of a module: last `seq` seen, what is pending (merged), the send in flight, its timer and the retries.
 */
interface Slot {
  /** Last `seq` seen (from the server, from a `commit` or from a 409). */
  seq: number;
  /** What is unconfirmed, merged (includes what is in flight). */
  pending?: CommitBody;
  inflight?: Promise<void>;
  timer?: unknown;
  retries: number;
}

/**
 * Function: createScormAutosave
 *
 * Creates the autosave of a SCORM attempt. Each `commit` is written immediately in the browser and then goes out to the network; the rules
 * (merge, one send in flight per module, retries, 409 conflicts, closing and `keepalive`) are in the header of this file.
 *
 * Parameters:
 *
 *    options - <ScormAutosaveOptions>.
 *
 * Returns:
 *
 *    A <ScormAutosave> with `commit`, `restore`, `flushPending`, `retryNow`, `pagehide`, `on` and `dispose`.
 */
export function createScormAutosave(options: ScormAutosaveOptions): ScormAutosave {
  const { attemptId, courseId, itemId, send, storage = null, keepalive, seqs = {}, now = Date.now, timers = globalTimers } = options;
  const slots = new Map<string, Slot>();
  const listeners = new Set<(e: ScormAutosaveEvent) => void>();
  let closed = false;
  let disposed = false;

  const emit = (e: ScormAutosaveEvent) => listeners.forEach((l) => l(e));
  const status = (scoId: string, s: SaveStatus) => emit({ type: 'status', scoId, status: s });
  const slot = (scoId: string): Slot => {
    let s = slots.get(scoId);
    if (!s) slots.set(scoId, (s = { seq: seqs[scoId] ?? 0, retries: 0 }));
    return s;
  };
  const clearTimer = (s: Slot) => {
    if (s.timer !== undefined) timers.clearTimeout(s.timer);
    s.timer = undefined;
  };
  const store = (scoId: string, p: CommitBody) => {
    const copy: ScormCopy = { courseId, itemId, seq: p.seq, changes: p.changes, terminate: p.terminate, at: now() };
    try { storage?.setItem(scormStorageKey(attemptId, scoId), JSON.stringify(copy)); } catch { /* sin espacio o sin permiso: solo en memoria */ }
  };
  /**
   * Deletes the module's copy. With `upTo`, only if its `seq` does not exceed it: after leaving and re-entering during the listening margin, two
   * instances of the same attempt share the key and the old one's response must not delete what the new one just wrote.
   */
  const forget = (scoId: string, upTo?: number) => {
    try {
      const key = scormStorageKey(attemptId, scoId);
      if (upTo !== undefined && storedSeq(storage?.getItem(key) ?? null) > upTo) return;
      storage?.removeItem(key);
    } catch { /* ídem */ }
  };

  function close(code: ClosedCode) {
    if (closed) return;
    closed = true;
    for (const [scoId, s] of slots) {
      clearTimer(s);
      s.pending = undefined;
      forget(scoId);
    }
    emit({ type: 'closed', code });
  }

  function sendNow(scoId: string) {
    const s = slot(scoId);
    clearTimer(s);
    if (closed || disposed || s.inflight || !s.pending) return;
    const body = bodyOf(s.pending);
    status(scoId, 'saving');
    s.inflight = send(scoId, body).then(
      () => {
        s.retries = 0;
        // If another `commit` arrived in the meantime, what is pending (which already includes this) goes out when it finishes.
        if (s.pending && s.pending.seq === body.seq) {
          s.pending = undefined;
          forget(scoId, body.seq);
          status(scoId, 'saved');
        }
      },
      (e: unknown) => {
        if (closed) return;
        if (isApiError(e) && CLOSED.has(e.code)) { close(e.code as ClosedCode); return; }
        if (isApiError(e) && e.code === 'SCORM_STALE_COMMIT') {
          const p = (e.problem ?? {}) as unknown as { seq?: unknown; cmi?: unknown };
          const seq = typeof p.seq === 'number' ? p.seq : s.seq;
          const cmi = typeof p.cmi === 'object' && p.cmi !== null ? (p.cmi as Record<string, string>) : {};
          // The server wins: what arrived in the meantime is also discarded (it was made without knowing about the other). The module is reloaded from
          // that `seq`, so the next valid one is `seq + 1` even if a higher one had been seen here. Narrow and accepted race: a
          // `commit` from the old session with `seq` > the server's `seq` that arrives before the container receives the `init` is also
          // accepted (the protocol does not tell sessions apart); the next one from the new session will receive another 409 and reload again.
          // The local copy may already be the pending one (another `commit` arrived while this one was in flight): it is deleted up to that `seq`, or
          // it would survive and be resent on the next visit (if another window won with that same `seq`, the server would accept it).
          const upTo = Math.max(body.seq, s.pending?.seq ?? 0);
          s.seq = seq;
          s.pending = undefined;
          s.retries = 0;
          forget(scoId, upTo);
          emit({ type: 'stale', scoId, seq, cmi });
          return;
        }
        if (forbidden(e)) { status(scoId, 'forbidden'); return; }
        if (retriable(e)) {
          status(scoId, sessionLost(e) ? 'expired' : 'unsaved');
          if (!disposed) s.timer = timers.setTimeout(() => sendNow(scoId), Math.min(MAX_RETRY_MS, 1000 * 2 ** s.retries++));
          return;
        }
        // 404 (attempt or module deleted) or 422 (the body is not valid: retrying is useless). The copy is kept: on the next visit
        // it is sent before launch and, if it fails the same way again, it is discarded.
        status(scoId, 'error');
      },
    ).finally(() => {
      s.inflight = undefined;
      if (!closed && !disposed && s.pending && s.pending.seq !== body.seq && s.timer === undefined) sendNow(scoId);
    });
  }

  return {
    commit(scoId, seq, changes, terminate) {
      if (closed || disposed) return;
      const s = slot(scoId);
      if (seq <= s.seq) return;
      s.seq = seq;
      const prev = s.pending;
      s.pending = { seq, changes: { ...prev?.changes, ...changes }, terminate: Boolean(prev?.terminate) || terminate };
      store(scoId, s.pending);
      s.retries = 0;
      if (!s.inflight) sendNow(scoId);
    },

    restore() {
      const out: Record<string, { seq: number; changes: Record<string, string> }> = {};
      for (const { scoId, copy } of readScormCopies(storage, now(), (_c, a) => a === attemptId)) {
        const s = slot(scoId);
        if (copy.seq <= s.seq) { forget(scoId); continue; }
        s.seq = copy.seq;
        s.pending = { seq: copy.seq, changes: copy.changes, terminate: copy.terminate };
        out[scoId] = { seq: copy.seq, changes: copy.changes };
      }
      return out;
    },

    async flushPending() {
      for (const [scoId, s] of slots) if (s.pending && !s.inflight) sendNow(scoId);
      let inflight = [...slots.values()].map((s) => s.inflight).filter(Boolean);
      while (inflight.length) {
        await Promise.all(inflight);
        inflight = [...slots.values()].map((s) => s.inflight).filter(Boolean);
      }
    },

    retryNow() {
      for (const [scoId, s] of slots) if (s.pending && !s.inflight) { s.retries = 0; sendNow(scoId); }
    },

    pagehide() {
      if (closed) return;
      const doFetch = options.fetch ?? globalThis.fetch;
      for (const [scoId, s] of slots) {
        if (!s.pending) continue;
        // Also what is in flight: when the page unloads, the browser cuts normal `fetch` calls.
        const body = JSON.stringify(bodyOf(s.pending));
        if (new Blob([body]).size > KEEPALIVE_MAX_BYTES) continue;   // the local copy stays for the next visit
        try {
          void doFetch(`${keepalive}/${encodeURIComponent(scoId)}`, {
            method: 'PUT', keepalive: true, credentials: 'same-origin', body,
            headers: { 'content-type': 'application/json', accept: 'application/json, application/problem+json' },
          }).catch(() => undefined);
        } catch { /* el navegador rechazó el envío (cupo de keepalive): la copia queda */ }
      }
    },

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

/**
 * Function: sendStoredScormCopies
 *
 * Before launching (R7): sends the copies left in the browser for this activity (of any attempt), each with its `seq`.
 * Confirmed or with a 409 (the server has something equal or newer, or the attempt no longer admits changes), a 403, a 404 or a 422 (it
 * will never be savable), the copy is deleted; without a network or with the session down it stays and the attempt's autosave picks it up after launch.
 */
export async function sendStoredScormCopies({ storage, courseId, itemId, send, now = Date.now }: {
  storage: AutosaveStorage | null;
  courseId: string;
  itemId: string;
  send: (attemptId: string, scoId: string, body: CommitBody) => Promise<unknown>;
  now?: () => number;
}): Promise<void> {
  const copies = readScormCopies(storage, now(), (c) => c.courseId === courseId && c.itemId === itemId);
  await Promise.all(copies.map(async ({ attemptId, scoId, copy }) => {
    try {
      await send(attemptId, scoId, bodyOf(copy));
    } catch (e) {
      if (retriable(e)) return;
    }
    try { storage?.removeItem(scormStorageKey(attemptId, scoId)); } catch { /* sin permiso */ }
  }));
}
