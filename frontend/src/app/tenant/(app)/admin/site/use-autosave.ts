'use client';
import { useEffect, useMemo, useRef, useState } from 'react';
import { isApiError } from '@/lib/api/problem';
import type { SiteContent } from '@/lib/site/types';

export type AutosaveStatus = 'saved' | 'saving' | 'pending' | 'invalid' | 'error' | 'conflict' | 'offline';

/** Espera tras el último cambio antes de guardar. */
export const AUTOSAVE_DELAY_MS = 1500;
/** Reintentos automáticos tras un fallo de red o un 5xx; después el estado se queda en «error» hasta pulsar «Reintentar». */
export const RETRY_BACKOFF_MS = [2000, 5000, 15000] as const;

export interface AutosaveOptions {
  content: SiteContent;
  initialVersion: number;
  /** El documento entero pasa el esquema: un documento inválido nunca se envía (se evitan los 422 y no se pisa el último borrador bueno). */
  valid: boolean;
  /** `PUT …/draft`; devuelve la nueva versión del borrador. */
  save: (content: SiteContent, expectedVersion: number) => Promise<{ draftVersion: number }>;
  /** Estado actual del servidor (`GET …/home`): decide si un 409 tras un fallo ambiguo es un conflicto real o el eco del propio guardado. */
  verify?: () => Promise<{ draft: SiteContent; draftVersion: number }>;
  /** Contenido que el servidor tiene ya como borrador al montar (por defecto `content`). Si difiere de `content` (portada de ejemplo inicial) se guarda como cualquier edición. */
  savedContent?: SiteContent;
  /** Mejor esfuerzo al desmontar con cambios sin guardar (navegación dentro de la app): envía sin esperar (`keepalive`). */
  saveOnExit?: (content: SiteContent, expectedVersion: number) => void;
}

const canon = (v: unknown): unknown => Array.isArray(v) ? v.map(canon)
  : v && typeof v === 'object' ? Object.fromEntries(Object.entries(v).filter(([, x]) => x != null).sort(([a], [b]) => (a < b ? -1 : 1)).map(([k, x]) => [k, canon(x)])) : v;
/** Igualdad estructural de documentos JSON: ignora el orden de las claves y las claves nulas o ausentes (el servidor normaliza el contenido). */
export const canonicalJson = (v: unknown): string => JSON.stringify(canon(v));
export const sameJson = (a: unknown, b: unknown): boolean => a === b || canonicalJson(a) === canonicalJson(b);

export interface Autosave {
  status: AutosaveStatus;
  /** Versión del borrador que conoce el servidor. */
  version: number;
  /** Detalle del servidor si el último guardado fue rechazado (p. ej. un 422). */
  message: string | null;
  /** Guarda ya lo pendiente; resuelve (con el contenido guardado) cuando todo está guardado y rechaza si el documento es inválido, hay conflicto o el guardado falla. */
  flush: () => Promise<SiteContent>;
  /** Espera a que acabe el guardado en vuelo sin iniciar otro (antes de descartar o recargar). */
  settle: () => Promise<void>;
  /** Última versión del borrador que conoce el servidor (se lee al enviar, no en el render): es el `expectedVersion` de publicar, descartar y restaurar. */
  currentVersion: () => number;
  /** Otra sesión cambió el borrador (un 409 `VERSION_CONFLICT` de publicar, descartar o restaurar): pasa al mismo estado de conflicto que un guardado rechazado. */
  markConflict: () => void;
  /** Tras `settle`, si la acción siguiente falla: vuelve a permitir el autoguardado. */
  resume: () => void;
  /** Hay contenido local que el servidor no tiene (se consulta al pulsar, no en el render). */
  hasUnsaved: () => boolean;
  /** «Salir y descartar»: al desmontar no se envía nada ni el navegador avisa al salir. `abandon(false)` o editar de nuevo lo anulan. */
  abandon: (on?: boolean) => void;
  retry: () => void;
  /** Adopta el contenido del servidor como punto de partida (recarga, descartar): no se vuelve a guardar. */
  reset: (content: SiteContent, version: number) => void;
  /** «Sobrescribir»: sigue guardando el contenido local sobre la versión actual del servidor. */
  resolveConflict: (version: number) => void;
}

interface Core {
  content: SiteContent; valid: boolean; save: AutosaveOptions['save'];
  version: number; saved: SiteContent; conflict: boolean; retries: number; epoch: number;
  timer: ReturnType<typeof setTimeout> | null; inflight: Promise<boolean> | null;
  verify?: AutosaveOptions['verify']; saveOnExit?: AutosaveOptions['saveOnExit'];
  /** Contenido del último intento que falló sin saberse si el servidor lo aplicó (red o 5xx). */
  ambiguous: SiteContent | null; hold: boolean; left: boolean;
  /** Envío diferido al desmontar (`leave`), cancelable si el montaje vuelve de inmediato. */
  leaveTimer?: ReturnType<typeof setTimeout>;
}

const offlineNow = () => typeof navigator !== 'undefined' && navigator.onLine === false;

export function useAutosave({ content, savedContent = content, initialVersion, valid, save, verify, saveOnExit }: AutosaveOptions): Autosave {
  const [status, setStatusState] = useState<AutosaveStatus>('saved');
  const [message, setMessage] = useState<string | null>(null);
  const [version, setVersion] = useState(initialVersion);
  const core = useRef<Core>({ content, valid, save, version: initialVersion, saved: savedContent, conflict: false, retries: 0, epoch: 0, timer: null, inflight: null, verify, saveOnExit, ambiguous: null, hold: false, left: false });

  const controls = useMemo(() => {
    const st = core.current;
    const setStatus = (next: AutosaveStatus, detail: string | null = null) => { setStatusState(next); setMessage(detail); };
    const clearTimer = () => { if (st.timer) { clearTimeout(st.timer); st.timer = null; } };
    const schedule = (ms: number) => { clearTimer(); st.timer = setTimeout(() => { st.timer = null; attempt(); }, ms); };

    function attempt() {
      if (st.conflict || st.inflight || st.hold) return; // si hay uno en vuelo, al terminar se reevalúa
      if (st.content === st.saved) { setStatus('saved'); return; }
      if (!st.valid) { setStatus('invalid'); return; }
      void start();
    }

    /** Devuelve true si el fallo resultó ser un guardado que el servidor ya había aplicado (se da por guardado). */
    async function failed(e: unknown, sent: SiteContent, epoch: number): Promise<boolean> {
      if (isApiError(e) && e.status === 409 && e.code === 'VERSION_CONFLICT') {
        // Tras un fallo ambiguo (red o 5xx) el servidor pudo aplicar el guardado: el reintento con la versión vieja da 409 contra uno mismo.
        if (st.ambiguous && st.verify) {
          try {
            const current = await st.verify();
            if (st.epoch !== epoch) return false;
            const echo = [sent, st.ambiguous].find((c) => sameJson(current.draft, c));
            if (echo) {
              st.version = current.draftVersion;
              st.saved = echo;
              st.retries = 0;
              st.ambiguous = null;
              setVersion(current.draftVersion);
              return true;
            }
          } catch { /* sin poder comprobarlo se trata como conflicto: es lo seguro */ }
        }
        st.conflict = true; clearTimer(); setStatus('conflict');
        return false;
      }
      const detail = isApiError(e) ? e.message || null : null;
      // Un rechazo del servidor (4xx) no mejora reintentando; un fallo de red o un 5xx sí.
      if (isApiError(e) && e.status < 500) { setStatus('error', detail); return false; }
      st.ambiguous = sent;
      setStatus(offlineNow() ? 'offline' : 'error', detail);
      const wait = RETRY_BACKOFF_MS[st.retries];
      if (wait !== undefined) { st.retries += 1; schedule(wait); }
      return false;
    }

    function finished() {
      if (st.content === st.saved) { setStatus('saved'); return; }
      if (!st.valid) { setStatus('invalid'); return; }
      if (st.timer) setStatus('pending'); // el antirrebote de lo escrito mientras se guardaba sigue en marcha
      else attempt();
    }

    function start(): Promise<boolean> {
      const sent = st.content;
      const epoch = st.epoch;
      setStatus('saving');
      const run = (async () => {
        try {
          const res = await st.save(sent, st.version);
          if (st.epoch !== epoch) return true; // el contenido del servidor se adoptó mientras tanto (reset): este resultado ya no cuenta
          st.version = res.draftVersion;
          st.saved = sent;
          st.retries = 0;
          st.ambiguous = null;
          setVersion(res.draftVersion);
          return true;
        } catch (e) {
          return st.epoch === epoch && (await failed(e, sent, epoch));
        }
      })().then((ok) => {
        if (st.epoch === epoch) { st.inflight = null; if (ok) finished(); }
        return ok;
      });
      st.inflight = run;
      return run;
    }

    return {
      clearTimer, schedule, attempt, setStatus,
      async flush() {
        clearTimer();
        for (;;) {
          if (st.conflict) throw new Error('conflict');
          if (st.inflight) { await st.inflight; continue; }
          if (st.content === st.saved) return st.saved;
          if (!st.valid) throw new Error('invalid');
          if (!(await start())) throw new Error(st.conflict ? 'conflict' : 'error');
        }
      },
      async settle() { st.hold = true; clearTimer(); if (st.inflight) await st.inflight; },
      resume() { st.hold = false; attempt(); },
      hasUnsaved: () => st.content !== st.saved,
      currentVersion: () => st.version,
      markConflict() { st.conflict = true; clearTimer(); setStatus('conflict'); },
      abandon(on = true) { st.left = on; },
      /**
       * Al desmontar: último intento de no perder lo escrito (no hay nada que esperar ni reintentar). Con un guardado en vuelo no se envía
       * nada: la petición sigue su curso aunque el componente se desmonte y, al terminar, `finished()` envía lo más nuevo con la versión
       * que devuelva el servidor (enviar ahora usaría una versión vieja y daría un 409 contra uno mismo).
       */
      leave() {
        if (st.left || !st.saveOnExit || st.content === st.saved || !st.valid || st.conflict || st.inflight) return;
        st.left = true;
        st.saveOnExit(st.content, st.version);
      },
      retry() { st.retries = 0; clearTimer(); attempt(); },
      reset(next: SiteContent, nextVersion: number) {
        clearTimer();
        st.epoch += 1;
        st.inflight = null;
        st.saved = next;
        st.version = nextVersion;
        st.conflict = false;
        st.hold = false;
        st.ambiguous = null;
        st.retries = 0;
        setVersion(nextVersion);
        // Si el contenido local ya difiere del nuevo punto de partida (se escribió mientras tanto) sigue pendiente; si no, queda guardado.
        if (st.content === next) setStatus('saved');
        else if (!st.valid) setStatus('invalid');
        else { setStatus('pending'); schedule(AUTOSAVE_DELAY_MS); }
      },
      resolveConflict(nextVersion: number) {
        st.conflict = false;
        st.ambiguous = null;
        st.version = nextVersion;
        st.retries = 0;
        setVersion(nextVersion);
        setStatus('pending');
        schedule(0);
      },
    };
  }, []);

  // Los valores vigentes viajan por la referencia: los temporizadores y `flush` nunca leen un render viejo.
  useEffect(() => { Object.assign(core.current, { content, valid, save, verify, saveOnExit }); });

  const lastContent = useRef(content);
  useEffect(() => {
    const st = core.current;
    // Solo una edición real anula el abandono: un cambio de validez con el mismo contenido no lo hace.
    const edited = lastContent.current !== content;
    lastContent.current = content;
    if (st.conflict) return;
    if (content === st.saved) { controls.clearTimer(); if (!st.inflight) controls.setStatus('saved'); return; }
    st.retries = 0;
    if (edited) st.left = false; // se editó de nuevo: lo que se eligió descartar ya no es lo que hay
    if (!valid) { controls.clearTimer(); if (!st.inflight) controls.setStatus('invalid'); return; }
    if (!st.inflight) controls.setStatus('pending');
    controls.schedule(AUTOSAVE_DELAY_MS);
  }, [content, valid, controls]);

  // `leave` va diferido un tick: en desarrollo StrictMode desmonta y vuelve a montar al instante, y enviar entonces (con el borrador de ejemplo aún sin guardar)
  // se cruzaba con el autoguardado y daba un 409 contra uno mismo. Al volver a montar, el efecto de arriba cancela el envío pendiente.
  useEffect(() => { const st = core.current; clearTimeout(st.leaveTimer); return () => { controls.clearTimer(); st.leaveTimer = setTimeout(controls.leave, 0); }; }, [controls]);

  // Al volver la conexión se reintenta enseguida; mientras haya cambios sin guardar (todo estado salvo «saved») el navegador avisa al salir.
  const unsaved = status !== 'saved';
  useEffect(() => {
    const onOnline = () => { const st = core.current; if (!st.conflict && st.content !== st.saved && !st.inflight) controls.retry(); };
    const warn = (e: BeforeUnloadEvent) => { if (core.current.left) return; e.preventDefault(); e.returnValue = ''; };
    window.addEventListener('online', onOnline);
    if (unsaved) window.addEventListener('beforeunload', warn);
    return () => { window.removeEventListener('online', onOnline); window.removeEventListener('beforeunload', warn); };
  }, [controls, unsaved]);

  return { status, version, message, currentVersion: controls.currentVersion, markConflict: controls.markConflict, flush: controls.flush, settle: controls.settle, resume: controls.resume, hasUnsaved: controls.hasUnsaved, abandon: controls.abandon, retry: controls.retry, reset: controls.reset, resolveConflict: controls.resolveConflict };
}
