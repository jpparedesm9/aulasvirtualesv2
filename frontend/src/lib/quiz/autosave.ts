import { isApiError } from '@/lib/api/problem';
import { freshEntry } from './browser-storage';
import type { AnswerInput, QuizResponse } from './types';

export {
  browserStorage, clearAllQuizStorage, clearAttemptStorage, pruneQuizStorage, QUIZ_STORAGE_MAX_AGE_MS, type EnumerableStorage,
} from './browser-storage';

/**
 * File: quiz/autosave.ts
 *
 * Autoguardado de un intento (spec frente E entrega 2 §7, «Responder»). Sin React ni DOM: `send`, `storage` y los temporizadores se
 * inyectan, así que se prueba con temporizadores falsos.
 *
 * - Cada pregunta espera `delayMs` (800 ms) tras el último cambio y sale sola, con su `seq` siguiente; una pregunta nunca tiene dos
 *   envíos en vuelo: un cambio durante el envío sale al terminar este. Reintentar el mismo envío repite su `seq` (no lo sube): así un
 *   reintento tardío nunca gana a un cambio posterior.
 * - Lo no confirmado se guarda en `storage` (`quiz:<attemptId>:<position>`): sin red (o 5xx, 429) se reintenta con espera creciente
 *   (1 s, 2 s, 4 s… hasta 30 s) o ya con `retryNow()` (al volver la conexión); al recargar, `restore()` lo recupera y `retryNow()` lo
 *   reenvía. Con la sesión caída (401, 403) se conserva y se sigue reintentando (estado `auth`); con otro rechazo (404…) se conserva
 *   sin reintentar solo (`error`). Solo se borra al confirmarse, en un conflicto, con un 422 (la respuesta no vale) o al cerrarse.
 * - `dispose()` lo apaga del todo (ni temporizadores ni reintentos): lo no confirmado sigue en `storage` para la próxima instancia.
 * - 409 `QUIZ_STALE_ANSWER` (otra pestaña guardó un `seq` mayor): gana el servidor. Se adopta su respuesta y su `seq` y se emite
 *   `conflict`; nunca se pisa en silencio. Si el servidor tiene la misma respuesta (el envío había llegado), cuenta como guardado.
 * - 409 `QUIZ_ATTEMPT_CLOSED` o `COURSE_READ_ONLY`: el intento ya no admite cambios. Se vacía la cola y `storage` y se emite `closed`.
 * - Privacidad (equipos compartidos del colegio): cada entrada lleva la hora en que se escribió (`at`); `restore()` ignora y borra las de
 *   más de 24 h (y las sin hora), y `pruneQuizStorage` barre las de todos los intentos. La pantalla borra las de un intento que ya no
 *   está en curso (`clearAttemptStorage`) y el cierre de sesión todas (`clearAllQuizStorage`). Al entrar no se borra nada: con la sesión
 *   caída a mitad del examen (`auth`) lo no confirmado debe sobrevivir a volver a entrar.
 */

/**
 * Type: AutosaveStatus
 *
 * Estado de guardado de una pregunta: `pending` (cambio en espera), `saving`, `saved`, `unsaved` (sin red o error del servidor, se
 * reintenta), `auth` (sesión caída o sin permiso, se conserva y se reintenta) y `error` (rechazo que no se reintenta solo).
 */
export type AutosaveStatus = 'pending' | 'saving' | 'saved' | 'unsaved' | 'auth' | 'error';
/**
 * Type: ClosedCode
 *
 * Códigos de error con los que el servidor indica que el intento ya no admite cambios.
 */
export type ClosedCode = 'QUIZ_ATTEMPT_CLOSED' | 'COURSE_READ_ONLY';
/**
 * Type: AutosaveEvent
 *
 * Eventos del autoguardado: cambio de estado de una pregunta, conflicto (gana la respuesta y el `seq` del servidor) o cierre del intento.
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
 * Dependencias de <createAutosave>, todas inyectables para poder probarlo sin React ni DOM.
 */
export interface AutosaveOptions {
  attemptId: string;
  send: (position: number, body: AnswerInput) => Promise<unknown>;
  /** `localStorage`; nulo (o si falla, p. ej. en navegación privada) no guarda nada en el navegador. */
  storage?: AutosaveStorage | null;
  /** El `seq` que el servidor tiene de cada pregunta (la vista del intento). */
  seqs: Record<number, number>;
  delayMs?: number;
  timers?: AutosaveTimers;
  /** Reloj (ms) para la hora de cada entrada; por defecto `Date.now`. */
  now?: () => number;
}

/**
 * Interface: Autosave
 *
 * Instancia de autoguardado de un intento.
 */
export interface Autosave {
  change: (position: number, response: QuizResponse | null) => void;
  /** Manda ya lo que esperaba y se resuelve cuando no queda nada en vuelo (lo que falle queda «sin guardar»). */
  flush: () => Promise<void>;
  /** Reintenta ya lo que quedó sin guardar (al volver la conexión). */
  retryNow: () => void;
  /**
   * Lo que quedó en el navegador de una visita anterior y el servidor no tiene, para mostrarlo. No manda nada (sirve al preparar el
   * estado inicial): queda «sin confirmar» y sale con `retryNow()`.
   */
  restore: () => Record<number, QuizResponse | null>;
  /** Preguntas con cambios aún no confirmados. */
  pending: () => number[];
  on: (listener: (event: AutosaveEvent) => void) => () => void;
  dispose: () => void;
}

/**
 * Constant: MAX_RETRY_MS
 *
 * Tope de la espera entre reintentos (1 s, 2 s, 4 s… hasta 30 s).
 */
const MAX_RETRY_MS = 30_000;
/** Los del entorno, leídos en cada llamada (así los temporizadores falsos de las pruebas también valen). */
const globalTimers: AutosaveTimers = {
  setTimeout: (fn, ms) => globalThis.setTimeout(fn, ms),
  clearTimeout: (id) => globalThis.clearTimeout(id as ReturnType<typeof setTimeout>),
};
const CLOSED: ReadonlySet<string> = new Set<ClosedCode>(['QUIZ_ATTEMPT_CLOSED', 'COURSE_READ_ONLY']);

/**
 * Interface: Slot
 *
 * Estado interno de una pregunta: su `seq`, el cambio aún no enviado (`draft`), el último envío sin confirmar (`unconfirmed`), su
 * temporizador y el envío en vuelo.
 */
interface Slot {
  /** Último `seq` usado o visto en el servidor. */
  seq: number;
  /** El último cambio, si aún no se mandó. */
  draft?: { response: QuizResponse | null };
  /** El último envío, si no se confirmó (para reintentar con el mismo `seq`; sin `seq` si aún no salió). */
  unconfirmed?: { response: QuizResponse | null; seq?: number };
  timer?: unknown;
  inflight?: Promise<void>;
  retries: number;
}

/**
 * Function: sameResponse
 *
 * Igualdad estructural de dos respuestas (JSON con las claves en el mismo orden que las manda el servidor no está garantizado).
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
 * El servidor no respondió (red caída, 5xx, 429): se reintenta.
 */
const transient = (e: unknown) => !isApiError(e) || e.status >= 500 || e.status === 0 || e.status === 429;
/**
 * Function: auth
 *
 * Sesión caída o sin permiso (p. ej. expiró a mitad del examen): se conserva y se reintenta tras volver a entrar.
 */
const auth = (e: unknown) => isApiError(e) && (e.status === 401 || e.status === 403);

/**
 * Function: createAutosave
 *
 * Crea el autoguardado de un intento: agrupa los cambios de cada pregunta, los manda con un `seq` creciente, guarda lo no confirmado en
 * el navegador y reintenta. Las reglas completas (conflictos 409, cierre del intento, privacidad de lo guardado) están en el encabezado
 * de este archivo.
 *
 * Parameters:
 *
 *    options - <AutosaveOptions>: intento, función de envío, almacenamiento, `seq` del servidor por pregunta y, opcionalmente, retardo
 *              (800 ms), temporizadores y reloj.
 *
 * Returns:
 *
 *    Un <Autosave> con `change`, `flush`, `retryNow`, `restore`, `pending`, `on` y `dispose`.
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
      // Reintento del mismo envío: el mismo `seq` (si el primero llegó, el servidor responde 409 con lo mismo y cuenta como guardado).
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
          // Gana el servidor: también se descarta un cambio hecho mientras tanto (se hizo sin saber del otro).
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
          // La respuesta no vale (no debería pasar: la pantalla solo manda formas válidas): reintentarla no sirve.
          s.unconfirmed = undefined;
          if (!s.draft) { forget(position); status(position, 'error'); }
          return;
        }
        // Otro rechazo (404…): no se reintenta solo, pero la única copia de la respuesta se conserva (sale con `retryNow`).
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
      // Un cambio hecho durante un envío sale al terminar este: se espera hasta que no quede nada en vuelo.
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
        // Vieja (más de 24 h), sin hora o ilegible: no se recupera y se borra.
        if (!saved) { forget(position); continue; }
        // Con un `seq` que el servidor ya alcanzó, lo suyo es igual o más nuevo (este envío llegó, u otra pestaña escribió después).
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
