import { isApiError } from '@/lib/api/problem';
import { readScormCopies, scormStorageKey, type ScormCopy } from './browser-storage';
import type { CommitBody } from './types';

export type { CommitBody } from './types';

/**
 * File: scorm/autosave.ts
 *
 * Autoguardado de un intento SCORM por secuencia (spec frente E entrega 3 §6), como el de los cuestionarios (`lib/quiz/autosave.ts`). Sin
 * React ni DOM: `send`, `storage`, el reloj y los temporizadores se inyectan.
 *
 * - Cada `commit`/`terminate` de la contenedora se escribe **en el acto** en `storage` (`scorm:<attemptId>:<scoId>`, con los cambios
 *   fusionados desde el último guardado confirmado) y solo después sale a la red: así sobrevive a quitar el iframe, a cerrar la pestaña o
 *   a quedarse sin red. La copia se borra al confirmarse, solo si su `seq` no es mayor que el confirmado: otra instancia del mismo intento
 *   (salir y volver a entrar durante el margen de escucha) puede haber escrito ya una más nueva en la misma clave.
 * - Un módulo nunca tiene dos envíos en vuelo: lo que llega durante uno se fusiona y sale al terminar, con el `seq` más nuevo (el servidor
 *   solo exige que crezca). Un `seq` igual o menor que el último visto se ignora (un mensaje repetido nunca se envía dos veces).
 * - Sin red (o 5xx, 429), y con la sesión caída (401), se reintenta con espera creciente (1 s, 2 s, 4 s… hasta 30 s) o ya con
 *   `retryNow()` (al volver la red). El estado es `unsaved` sin red y `expired` con la sesión caída (el aviso pide iniciar sesión).
 * - 403 (la persona ya no puede rendir la actividad, p. ej. perdió la matrícula): no se reintenta; el estado es `forbidden` y la copia
 *   queda (en la próxima visita se envía antes del lanzamiento y, si vuelve a dar 403, se descarta).
 * - 409 `SCORM_STALE_COMMIT` (otra pestaña u otro equipo guardó un `seq` mayor): gana el servidor. Se descarta lo pendiente de ese módulo
 *   (también su copia local, hasta el mayor `seq` entre lo enviado y lo pendiente) y se emite `stale` con su `{seq, cmi}` para recargarlo;
 *   nunca se pisa en silencio.
 * - 409 `SCORM_NOT_OPEN`, `COURSE_READ_ONLY` o `SCORM_ATTEMPT_FINISHED`: el intento ya no admite cambios. Se vacía la cola y `storage`
 *   y se emite `closed`.
 * - `pagehide()` (la pestaña se cierra): lo no confirmado sale con `fetch(…, {keepalive: true})` **solo si el cuerpo no pasa de 60 KiB**
 *   (los navegadores cortan `keepalive` en 64 KiB); si no, la copia queda y se envía antes del lanzamiento en la próxima visita
 *   (<sendStoredScormCopies>).
 */

/**
 * Type: SaveStatus
 *
 * Estado de guardado de un módulo: `unsaved` sin red, `expired` con la sesión caída, `forbidden` sin permiso y `error` en otro rechazo.
 */
export type SaveStatus = 'saving' | 'saved' | 'unsaved' | 'expired' | 'forbidden' | 'error';
/**
 * Type: ClosedCode
 *
 * Códigos con los que el servidor indica que el intento ya no admite cambios.
 */
export type ClosedCode = 'SCORM_NOT_OPEN' | 'COURSE_READ_ONLY' | 'SCORM_ATTEMPT_FINISHED';
/**
 * Type: ScormAutosaveEvent
 *
 * Eventos del autoguardado: estado de un módulo, `stale` (gana el servidor, con su `seq` y su CMI para recargar el módulo) y `closed`.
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
 * Dependencias de <createScormAutosave>, todas inyectables.
 */
export interface ScormAutosaveOptions {
  attemptId: string;
  courseId: string;
  itemId: string;
  send: (scoId: string, body: CommitBody) => Promise<unknown>;
  /** `localStorage`; nulo (o si falla, p. ej. en navegación privada) solo queda en memoria. */
  storage?: AutosaveStorage | null;
  /** URL del `PUT` sin el módulo (`/bff/…/attempts/{attemptId}/scos`), para `keepalive` al cerrar la pestaña. */
  keepalive: string;
  /** El `seq` que el servidor tiene de cada módulo (el lanzamiento). */
  seqs?: Record<string, number>;
  now?: () => number;
  timers?: AutosaveTimers;
  /** `fetch` para `keepalive`; por defecto el global, leído en cada llamada. */
  fetch?: typeof fetch;
}

/**
 * Interface: ScormAutosave
 *
 * Instancia de autoguardado de un intento SCORM.
 */
export interface ScormAutosave {
  commit(scoId: string, seq: number, changes: Record<string, string>, terminate: boolean): void;
  /**
   * Lo que quedó en `storage` de este intento y el servidor no tiene (su `seq` es mayor): queda pendiente (sale con `retryNow()`) y se
   * devuelve para fusionarlo sobre el CMI del lanzamiento. Las que el servidor ya alcanzó, o viejas, se borran.
   */
  restore(): Record<string, { seq: number; changes: Record<string, string> }>;
  /** Manda ya lo pendiente y espera a que no quede nada en vuelo (lo que falle queda pendiente). */
  flushPending(): Promise<void>;
  retryNow(): void;
  pagehide(): void;
  on(listener: (e: ScormAutosaveEvent) => void): () => void;
  /** Apaga temporizadores y oyentes; lo no confirmado sigue en `storage` para la próxima visita. */
  dispose(): void;
}

/**
 * Constant: KEEPALIVE_MAX_BYTES
 *
 * Tope del cuerpo de un `fetch` con `keepalive` (los navegadores cortan en 64 KiB por documento; se deja margen).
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
 * La sesión cayó (401): se conserva y se reintenta, pero el aviso no es «sin conexión».
 */
const sessionLost = (e: unknown) => isApiError(e) && e.status === 401;
/**
 * Function: forbidden
 *
 * Sin permiso (403: p. ej. ya no está matriculada): reintentar no sirve.
 */
const forbidden = (e: unknown) => isApiError(e) && e.status === 403;
/**
 * Function: retriable
 *
 * El servidor no respondió (red caída, 5xx, 429) o la sesión cayó (401): se conserva y se reintenta.
 */
const retriable = (e: unknown) => !isApiError(e) || e.status >= 500 || e.status === 0 || e.status === 429 || sessionLost(e);
/**
 * Function: storedSeq
 *
 * El `seq` de una copia guardada (cero si no hay o no se lee: se puede borrar).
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
 * El cuerpo exacto que viaja (mismo orden de claves en el `PUT` normal y en el de `keepalive`).
 */
const bodyOf = (p: CommitBody): CommitBody => ({ seq: p.seq, changes: p.changes, terminate: p.terminate });

/**
 * Interface: Slot
 *
 * Estado interno de un módulo: último `seq` visto, lo pendiente (fusionado), el envío en vuelo, su temporizador y los reintentos.
 */
interface Slot {
  /** Último `seq` visto (del servidor, de un `commit` o de un 409). */
  seq: number;
  /** Lo no confirmado, fusionado (incluye lo que esté en vuelo). */
  pending?: CommitBody;
  inflight?: Promise<void>;
  timer?: unknown;
  retries: number;
}

/**
 * Function: createScormAutosave
 *
 * Crea el autoguardado de un intento SCORM. Cada `commit` se escribe en el acto en el navegador y después sale a la red; las reglas
 * (fusión, un envío en vuelo por módulo, reintentos, conflictos 409, cierre y `keepalive`) están en el encabezado de este archivo.
 *
 * Parameters:
 *
 *    options - <ScormAutosaveOptions>.
 *
 * Returns:
 *
 *    Un <ScormAutosave> con `commit`, `restore`, `flushPending`, `retryNow`, `pagehide`, `on` y `dispose`.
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
   * Borra la copia del módulo. Con `upTo`, solo si su `seq` no pasa de ahí: tras salir y volver a entrar durante el margen de escucha, dos
   * instancias del mismo intento comparten la clave y la respuesta de la vieja no debe borrar lo que la nueva acaba de escribir.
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
        // Si llegó otro `commit` mientras tanto, lo pendiente (que ya incluye esto) sale al terminar.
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
          // Gana el servidor: también se descarta lo que llegó mientras tanto (se hizo sin saber del otro). El módulo se recarga desde
          // ese `seq`, así que el siguiente válido es `seq + 1` aunque aquí se hubiera visto uno mayor. Carrera estrecha y aceptada: un
          // `commit` de la sesión vieja con `seq` > `seq` del servidor que llegue antes de que la contenedora reciba el `init` también se
          // acepta (el protocolo no distingue sesiones); el siguiente de la sesión nueva recibirá otro 409 y recargará de nuevo.
          // La copia local puede ser ya la de lo pendiente (llegó otro `commit` mientras este iba en vuelo): se borra hasta ese `seq`, o
          // sobreviviría y se reenviaría en la próxima visita (si otra ventana ganó con ese mismo `seq`, el servidor la aceptaría).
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
        // 404 (intento o módulo borrado) o 422 (el cuerpo no vale: reintentarlo no sirve). La copia se conserva: en la próxima visita
        // se envía antes del lanzamiento y, si vuelve a fallar así, se descarta.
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
        // También lo que está en vuelo: al descargarse la página, el navegador corta los `fetch` normales.
        const body = JSON.stringify(bodyOf(s.pending));
        if (new Blob([body]).size > KEEPALIVE_MAX_BYTES) continue;   // la copia local queda para la próxima visita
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
 * Antes de lanzar (R7): envía las copias que quedaron en el navegador de esta actividad (de cualquier intento), cada una con su `seq`.
 * Confirmada o con un 409 (el servidor tiene algo igual o más nuevo, o el intento ya no admite cambios), un 403, un 404 o un 422 (no se
 * podrá guardar nunca), la copia se borra; sin red o con la sesión caída queda y el autoguardado del intento la recoge tras el lanzamiento.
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
