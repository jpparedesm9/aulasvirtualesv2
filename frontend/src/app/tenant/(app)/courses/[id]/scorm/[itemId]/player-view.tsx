'use client';
import { useQueryClient } from '@tanstack/react-query';
import { ChevronLeft, Maximize, Minimize } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useCallback, useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react';
import { Alert, Button, Link, Skeleton } from '@/components/ui';
import { learnHref } from '@/lib/material/classroom';
import { browserStorage } from '@/lib/quiz/browser-storage';
import { scormApi, scormCommitUrl } from '@/lib/scorm/api';
import { createScormAutosave, sendStoredScormCopies, type ClosedCode, type SaveStatus } from '@/lib/scorm/autosave';
import { clearAttemptScormStorage, pruneScormStorage } from '@/lib/scorm/browser-storage';
import { mergeCmi, scoStatus } from '@/lib/scorm/cmi';
import { scormErrorMessage } from '@/lib/scorm/errors';
import { scormKey, useScormLaunch } from '@/lib/scorm/hooks';
import type { ToAula, ToPlayer } from '@/lib/scorm/protocol';
import { createRelay, type Relay } from '@/lib/scorm/relay';
import type { LaunchView, ScoStatus } from '@/lib/scorm/types';
import { SmallScreenNotice, useSmallScreen } from './small-screen-notice';
import { Toc } from './toc';

/** Exacto (Global Constraints): el «same-origin» es el del dominio de contenido, distinto del de la aplicación. */
const SANDBOX = 'allow-scripts allow-same-origin allow-forms allow-popups allow-modals';
/** Sin `ready` en este tiempo, el contenido no cargó (el `error` del iframe no salta con un 404/403 de la contenedora). */
const READY_TIMEOUT_MS = 20_000;
/**
 * Cuánto sigue escuchando el aula tras dejar la pantalla. Al salir por la SPA, React quita el iframe y la contenedora manda su último
 * `commit`/`terminate` en su `pagehide`, durante el retiro; el mensaje llega después del desmontaje.
 */
const LEAVE_GRACE_MS = 10_000;
const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const STATUS_KEYS = new Set(['cmi.core.lesson_status', 'cmi.completion_status', 'cmi.success_status']);

export interface PlayerViewProps {
  courseId: string;
  itemId: string;
  /** El título de la actividad (encabezado y `title` del iframe); nulo si no se pudo leer. */
  title: string | null;
  /**
   * `?newAttempt=1`: pide un intento nuevo tras terminar el último. Vale una sola vez: tras el primer lanzamiento que sale bien se quita de la
   * URL y los lanzamientos siguientes de la pantalla piden retomar (si no, recargar o «Reintentar» abrirían otro intento más).
   */
  newAttempt?: boolean;
  readyTimeoutMs?: number;
}

/**
 * El reproductor SCORM en el aula (spec frente E entrega 3 §6), ruta propia a pantalla completa.
 *
 * En cada montaje: (1) envía las copias locales pendientes de esta actividad (un 409 las descarta), (2) `POST /launch`, (3) monta la
 * contenedora del origen de contenido y, al recibir `ready`, le manda `init` con el CMI y el `seq` del lanzamiento. Cada `commit` o
 * `terminate` de la contenedora va al autoguardado por secuencia (copia en `localStorage` antes de la red).
 */
export function PlayerView({ courseId, itemId, title, newAttempt = false, readyTimeoutMs = READY_TIMEOUT_MS }: PlayerViewProps) {
  const t = useTranslations('scorm.player');
  const te = useTranslations('scorm.errors');
  const tc = useTranslations('common');
  const qc = useQueryClient();
  const heading = title ?? t('untitled');
  // Antes de cada lanzamiento: se barren las copias de más de 24 h y se envían las de esta actividad (de cualquier intento).
  const prepare = useCallback(async () => {
    const storage = browserStorage();
    pruneScormStorage(storage);
    await sendStoredScormCopies({ storage, courseId, itemId, send: (attemptId, scoId, body) => scormApi.commit(courseId, itemId, attemptId, scoId, body) });
  }, [courseId, itemId]);
  // «Nuevo intento» solo si la URL aún lo pide (al volver atrás, la página puede reaparecer con las props viejas pero la URL ya limpia) y
  // solo hasta el primer lanzamiento que sale bien.
  const newAttemptPending = useRef(newAttempt);
  const launch = useScormLaunch(courseId, itemId, {
    prepare,
    newAttempt: () => newAttemptPending.current && urlAsksForNewAttempt(),
    launched: () => {
      newAttemptPending.current = false;
      dropNewAttemptFromUrl();
    },
  });
  // Al volver al aula, su vista de la actividad y el avance del curso se leen de nuevo (intentos, nota, completado).
  useEffect(() => () => {
    void qc.invalidateQueries({ queryKey: scormKey(courseId, itemId) });
    void qc.invalidateQueries({ queryKey: ['course-progress', courseId] });
  }, [qc, courseId, itemId]);

  if (launch.isPending || !launch.isFetchedAfterMount || (launch.isFetching && !launch.data)) {
    return (
      <Shell courseId={courseId} itemId={itemId} title={heading}>
        <div className="grid flex-1 gap-4 p-4 sm:p-6" aria-busy="true"><Skeleton className="h-full min-h-[60dvh] w-full" /><span className="sr-only">{t('loading')}</span></div>
      </Shell>
    );
  }
  if (launch.isError || !launch.data) {
    return (
      <Shell courseId={courseId} itemId={itemId} title={heading}>
        <div className="p-4 sm:p-6">
          <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void launch.refetch()}>{tc('retry')}</Button>}>{scormErrorMessage(launch.error, te)}</Alert>
        </div>
      </Shell>
    );
  }
  return <Player key={launch.dataUpdatedAt} courseId={courseId} itemId={itemId} title={heading} launch={launch.data} readyTimeoutMs={readyTimeoutMs} onRelaunch={() => void launch.refetch()} />;
}

const urlAsksForNewAttempt = () => typeof window !== 'undefined' && new URLSearchParams(window.location.search).get('newAttempt') === '1';

/** Quita `newAttempt` de la URL conservando lo demás; `history.replaceState` se integra con el router de Next (sin pedir la página de nuevo). */
function dropNewAttemptFromUrl() {
  if (typeof window === 'undefined' || !urlAsksForNewAttempt()) return;
  const url = new URL(window.location.href);
  url.searchParams.delete('newAttempt');
  window.history.replaceState(null, '', `${url.pathname}${url.search}${url.hash}`);
}

/**
 * El origen de contenido del lanzamiento, si es fiable: un origen `http(s)` real (nunca `*` ni `null`) e igual al de `playerUrl`. Con él se
 * filtran los mensajes y se envían (`targetOrigin`); si no cuadra, no se monta la contenedora.
 */
function trustedContentOrigin(launch: LaunchView): string | null {
  try {
    const player = new URL(launch.playerUrl);
    if (player.protocol !== 'https:' && player.protocol !== 'http:') return null;
    return player.origin !== 'null' && player.origin === launch.contentOrigin ? player.origin : null;
  } catch {
    return null;
  }
}

function Shell({ courseId, itemId, title, actions, children }: { courseId: string; itemId: string; title: string; actions?: ReactNode; children: ReactNode }) {
  const t = useTranslations('scorm.player');
  return (
    <div className="flex min-h-dvh flex-col bg-bg-app">
      <header className="flex flex-wrap items-center gap-4 border-b border-border-subtle bg-bg-surface px-4 py-3 sm:px-6">
        <Link href={learnHref(courseId, { item: itemId })} className="inline-flex min-h-6 items-center gap-2 text-sm text-fg-link hover:underline focus-visible:focus-ring">
          <ChevronLeft {...ICON} className="size-icon shrink-0" />{t('back')}
        </Link>
        <span aria-hidden className="h-5 w-px bg-border-subtle" />
        <h1 className="min-w-0 flex-1 truncate text-base font-semibold tracking-tight text-fg-primary">{title}</h1>
        {actions}
      </header>
      {children}
    </div>
  );
}

type ReadOnly = { reason: 'otherTab' } | { reason: 'closed'; code: ClosedCode };
/** `missing`: la contenedora avisó de que el archivo de inicio del módulo no está en el paquete. */
type LoadState = 'loading' | 'ready' | 'failed' | 'missing';

const noSubscribe = () => () => undefined;
const fullscreenSupported = () => typeof HTMLElement !== 'undefined' && typeof HTMLElement.prototype.requestFullscreen === 'function' && document.fullscreenEnabled !== false;
const onFullscreenChange = (cb: () => void) => {
  document.addEventListener('fullscreenchange', cb);
  return () => document.removeEventListener('fullscreenchange', cb);
};

interface PlayerProps { courseId: string; itemId: string; title: string; launch: LaunchView; readyTimeoutMs: number; onRelaunch: () => void }

function Player({ courseId, itemId, title, launch, readyTimeoutMs, onRelaunch }: PlayerProps) {
  const t = useTranslations('scorm.player');
  const te = useTranslations('scorm.errors');
  const tc = useTranslations('common');
  const qc = useQueryClient();
  const small = useSmallScreen();
  const { version, mode, attemptId } = launch;
  const contentOrigin = trustedContentOrigin(launch);

  // Lo que el aula sabe de cada módulo en esta visita (CMI y `seq`: el lanzamiento más lo guardado después) y el autoguardado, que
  // recoge lo que quedó en el navegador de este intento y no se pudo enviar antes del lanzamiento (sin red): se fusiona sobre el CMI.
  const [initial] = useState(() => {
    const cmi: Record<string, Record<string, string>> = {};
    const seq: Record<string, number> = {};
    for (const [id, s] of Object.entries(launch.scos)) { cmi[id] = s.cmi; seq[id] = s.seq; }
    if (mode !== 'NORMAL' || !attemptId) return { cmi, seq, autosave: null };
    const autosave = createScormAutosave({
      attemptId, courseId, itemId, storage: browserStorage(), keepalive: scormCommitUrl(courseId, itemId, attemptId), seqs: { ...seq },
      send: (scoId, body) => scormApi.commit(courseId, itemId, attemptId, scoId, body),
    });
    for (const [id, copy] of Object.entries(autosave.restore())) {
      if (!cmi[id]) continue;
      cmi[id] = mergeCmi(version, cmi[id], copy.changes);
      seq[id] = Math.max(seq[id] ?? 0, copy.seq);
    }
    return { cmi, seq, autosave };
  });
  const autosave = initial.autosave;
  /** Se actualiza con cada `commit` y con cada 409 de secuencia vieja (fuera del render). */
  const known = useRef({ cmi: initial.cmi, seq: initial.seq });

  const [statuses, setStatuses] = useState<Record<string, ScoStatus>>(() => Object.fromEntries(Object.entries(launch.scos).map(([id, s]) => [id, s.status])));
  const [current, setCurrent] = useState<string | null>(launch.startScoId);
  const [load, setLoad] = useState<LoadState>(launch.startScoId && contentOrigin ? 'loading' : 'failed');
  const [frameKey, setFrameKey] = useState(0);
  const [stale, setStale] = useState(false);
  const [readOnly, setReadOnly] = useState<ReadOnly | null>(null);
  const [saveStates, setSaveStates] = useState<Record<string, SaveStatus>>({});
  const currentRef = useRef(current);
  const readyRef = useRef(false);
  const readOnlyRef = useRef(false);
  const busyRef = useRef(false);
  const mountedRef = useRef(false);
  /** La ventana del iframe; no se borra al quitarlo (sus últimos mensajes llegan después). */
  const frameWin = useRef<Window | null>(null);
  const relayRef = useRef<Relay | null>(null);
  const stage = useRef<HTMLDivElement>(null);

  const nodeOf = (id: string) => launch.toc.find((n) => n.id === id);
  const loadSco = (type: ToPlayer['type'], scoId: string) => {
    const { cmi, seq } = known.current;
    relayRef.current?.send({ type, version, mode, sco: { id: scoId, launchPath: nodeOf(scoId)?.launchPath ?? '' }, cmi: cmi[scoId] ?? {}, seq: seq[scoId] ?? 0 });
  };
  /**
   * Tras salir, el último `terminate` del módulo llega y se guarda después del desmontaje (y de la relectura de `PlayerView`): cuando ese
   * guardado tardío termina, el aula vuelve a leer la actividad y el avance (si no, seguiría con «Continuar» y sin la nota).
   */
  const refreshAula = () => {
    void qc.invalidateQueries({ queryKey: scormKey(courseId, itemId) });
    void qc.invalidateQueries({ queryKey: ['course-progress', courseId] });
  };
  const goReadOnly = (r: ReadOnly) => {
    readOnlyRef.current = true;
    if (mountedRef.current) setReadOnly(r);
  };

  /** Un mensaje de la contenedora. Tras desmontar solo cuentan `commit`/`terminate` (se guardan; no hay pantalla que actualizar). */
  const onMessage = (m: ToAula, mounted: boolean) => {
    if (m.type === 'ready') {
      if (!mounted) return;
      readyRef.current = true;
      setLoad(currentRef.current ? 'ready' : 'failed');
      if (currentRef.current) loadSco('init', currentRef.current);
      return;
    }
    if (m.type === 'error') {
      if (mounted) setLoad(m.code === 'missing' ? 'missing' : 'failed');
      return;
    }
    // Solo los módulos con seguimiento de este paquete (un `scoId` ajeno se ignora) y solo mientras se guarda.
    if (!autosave || readOnlyRef.current || !launch.scos[m.scoId]) return;
    autosave.commit(m.scoId, m.seq, m.changes, m.type === 'terminate');
    if (!mounted) void autosave.flushPending().finally(refreshAula);
    const { cmi, seq } = known.current;
    if (m.seq <= (seq[m.scoId] ?? 0)) return;
    seq[m.scoId] = m.seq;
    const merged = (cmi[m.scoId] = mergeCmi(version, cmi[m.scoId] ?? {}, m.changes));
    if (!mounted) return;
    const reported = Object.keys(m.changes).some((k) => STATUS_KEYS.has(k));
    setStatuses((s) => ({ ...s, [m.scoId]: reported ? scoStatus(version, merged) : s[m.scoId] === 'NOT_STARTED' || !s[m.scoId] ? 'IN_PROGRESS' : s[m.scoId]! }));
  };
  const onMessageRef = useRef(onMessage);
  useEffect(() => { onMessageRef.current = onMessage; });

  // El relevo con la contenedora. Al desmontar sigue escuchando un rato (ver LEAVE_GRACE_MS). En desarrollo (StrictMode) se monta dos
  // veces: solo el último relevo atiende (`generation`), así un `commit` nunca se guarda dos veces.
  const generation = useRef(0);
  useEffect(() => {
    mountedRef.current = true;
    if (!contentOrigin) return () => { mountedRef.current = false; };
    const id = ++generation.current;
    let mounted = true;
    const relay = createRelay({
      win: window, frame: () => frameWin.current, contentOrigin,
      onMessage: (m) => { if (generation.current === id) onMessageRef.current(m, mounted); },
    });
    relayRef.current = relay;
    return () => {
      mounted = false;
      mountedRef.current = false;
      setTimeout(() => relay.dispose(), LEAVE_GRACE_MS);
    };
  }, [contentOrigin]);

  // Intento terminado, revisión o vista previa: no se guarda nada y lo que quedara en el navegador de ese intento sobra.
  useEffect(() => {
    if (mode !== 'NORMAL' && attemptId) clearAttemptScormStorage(browserStorage(), attemptId);
  }, [mode, attemptId]);

  // El autoguardado: eventos, red, pestaña oculta y cierre de la pestaña. Al desmontar, los oyentes de la ventana se quitan ya (si no, en
  // desarrollo el doble montaje de StrictMode mandaría dos `keepalive`); el autoguardado sigue guardando lo que llegue durante el margen de
  // escucha (ya escrito en `localStorage`) y después se envía lo que quede y se apaga.
  const autosaveMounts = useRef(0);
  useEffect(() => {
    if (!autosave) return;
    const off = autosave.on((e) => {
      if (e.type === 'status') setSaveStates((s) => ({ ...s, [e.scoId]: e.status }));
      else if (e.type === 'closed') goReadOnly({ reason: 'closed', code: e.code });
      else if (!readOnlyRef.current) {
        // Gana el servidor: se adopta su estado y, si es el módulo abierto, se recarga con él (`init`: la contenedora descarta lo suyo).
        // Carrera estrecha y aceptada: un `commit` de la sesión vieja ya en camino, con un `seq` mayor que el del servidor, que llegue antes
        // de que la contenedora procese este `init` se acepta y se guarda (el protocolo no distingue sesiones); el siguiente de la sesión
        // nueva recibirá entonces otro 409 y se recargará otra vez, sin pisar en silencio lo de la otra ventana.
        known.current.cmi[e.scoId] = e.cmi;
        known.current.seq[e.scoId] = e.seq;
        setStatuses((s) => ({ ...s, [e.scoId]: scoStatus(version, e.cmi) }));
        if (e.scoId === currentRef.current && readyRef.current) {
          loadSco('init', e.scoId);
          setStale(true);
        }
      }
    });
    autosaveMounts.current += 1;
    autosave.retryNow();
    const online = () => autosave.retryNow();
    const hidden = () => { if (document.visibilityState === 'hidden') void autosave.flushPending(); };
    const pagehide = () => autosave.pagehide();
    window.addEventListener('online', online);
    window.addEventListener('pagehide', pagehide);
    document.addEventListener('visibilitychange', hidden);
    return () => {
      off();
      autosaveMounts.current -= 1;
      window.removeEventListener('online', online);
      window.removeEventListener('pagehide', pagehide);
      document.removeEventListener('visibilitychange', hidden);
      setTimeout(() => {
        if (autosaveMounts.current === 0) {
          void autosave.flushPending().finally(() => {
            if (autosaveMounts.current !== 0) return;
            autosave.dispose();
            refreshAula();
          });
        }
      }, LEAVE_GRACE_MS);
    };
    // `goReadOnly`, `loadSco` y `version` no cambian en la vida de la pantalla (la pantalla se vuelve a montar con cada lanzamiento).
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [autosave]);

  // Una pestaña por intento: la más nueva avisa al abrirlo; la anterior guarda lo pendiente y pasa a solo lectura (si siguiera, su
  // `terminate` volvería a sumar el tiempo de sesión que el lanzamiento de la nueva ya pasó al total).
  useEffect(() => {
    if (!attemptId || typeof BroadcastChannel !== 'function') return;
    const channel = new BroadcastChannel(`scorm:${attemptId}`);
    const tab = `${Date.now()}-${Math.random()}`;
    channel.onmessage = (e: MessageEvent) => {
      const data = e.data as { type?: unknown; tab?: unknown } | null;
      if (data?.type !== 'opened' || data.tab === tab || !autosave || readOnlyRef.current) return;
      void autosave.flushPending();
      goReadOnly({ reason: 'otherTab' });
    };
    channel.postMessage({ type: 'opened', tab });
    return () => channel.close();
  }, [attemptId, autosave]);

  // Sin `ready` a tiempo, aviso de carga con «Reintentar».
  useEffect(() => {
    if (load !== 'loading') return;
    const timer = setTimeout(() => setLoad((l) => (l === 'loading' ? 'failed' : l)), readyTimeoutMs);
    return () => clearTimeout(timer);
  }, [load, frameKey, readyTimeoutMs]);

  const retry = () => {
    // Con el token vencido (6 h) o un origen que no cuadra hay que lanzar de nuevo (retomando, nunca otro intento); si no, basta con
    // recargar la contenedora.
    if (!contentOrigin || Date.parse(launch.expiresAt) <= Date.now()) { onRelaunch(); return; }
    readyRef.current = false;
    setLoad('loading');
    setFrameKey((k) => k + 1);
  };

  // Elegir un módulo: primero se guarda lo pendiente; después `navigate` (la contenedora cierra el anterior, que envía su `terminate`).
  const select = async (scoId: string) => {
    if (busyRef.current || scoId === currentRef.current) return;
    busyRef.current = true;
    try { await autosave?.flushPending(); } finally { busyRef.current = false; }
    if (!mountedRef.current) return;
    currentRef.current = scoId;
    setCurrent(scoId);
    setStale(false);
    if (readyRef.current) {
      setLoad('ready');
      loadSco('navigate', scoId);
    }
  };

  const canFullscreen = useSyncExternalStore(noSubscribe, fullscreenSupported, () => false);
  const fullscreen = useSyncExternalStore(onFullscreenChange, () => document.fullscreenElement != null, () => false);
  const toggleFullscreen = () => {
    if (document.fullscreenElement) void document.exitFullscreen?.().catch(() => undefined);
    else void stage.current?.requestFullscreen?.().catch(() => undefined);
  };

  const launchable = launch.toc.filter((n) => n.launchPath != null);
  const unsaved = Object.values(saveStates).includes('unsaved');
  const expired = Object.values(saveStates).includes('expired');
  const forbidden = Object.values(saveStates).includes('forbidden');
  const notice = readOnly ? null : forbidden ? t('forbidden') : expired ? t('sessionExpired') : unsaved ? t('offline') : null;
  const saveFailed = Object.values(saveStates).includes('error');

  return (
    <Shell courseId={courseId} itemId={itemId} title={title} actions={canFullscreen ? (
      <Button variant="secondary" size="sm" leading={fullscreen ? <Minimize {...ICON} /> : <Maximize {...ICON} />} onClick={toggleFullscreen}>
        {fullscreen ? t('exitFullscreen') : t('fullscreen')}
      </Button>
    ) : null}>
      <div className="grid">
        {mode === 'REVIEW' ? <p role="status" className="bg-status-warning-soft px-4 py-2 text-sm text-fg-primary sm:px-6">{t('review')}</p> : null}
        {mode === 'PREVIEW' ? <p role="status" className="bg-status-warning-soft px-4 py-2 text-sm text-fg-primary sm:px-6">{t('preview')}</p> : null}
        {readOnly?.reason === 'otherTab' ? <Alert tone="warning" className="rounded-none">{t('otherTab')}</Alert> : null}
        {readOnly?.reason === 'closed' ? <Alert tone="warning" className="rounded-none" title={te(readOnly.code)}>{t('readOnly')}</Alert> : null}
        {stale ? <Alert tone="info" className="rounded-none" onDismiss={() => setStale(false)} dismissLabel={tc('close')}>{te('SCORM_STALE_COMMIT')}</Alert> : null}
        {!readOnly && saveFailed ? <Alert tone="warning" className="rounded-none">{t('saveError')}</Alert> : null}
        <p role="status" className={notice ? 'bg-status-info-soft px-4 py-2 text-sm text-status-info-fg sm:px-6' : 'sr-only'}>{notice ?? ''}</p>
      </div>
      <SmallScreenNotice canFullscreen={canFullscreen} />
      <div className="flex min-h-0 flex-1 flex-col md:flex-row">
        {launchable.length > 1 ? <Toc nodes={launch.toc} statuses={statuses} current={current} onSelect={(id) => void select(id)} small={small} /> : null}
        <main id="main" className="flex min-h-[70dvh] flex-1 flex-col">
          {load === 'failed' ? (
            <div className="p-4 sm:p-6">
              <Alert tone="danger" title={t('loadFailed')} action={<Button variant="secondary" size="sm" onClick={retry}>{tc('retry')}</Button>}>{t('loadFailedDetail')}</Alert>
            </div>
          ) : null}
          {load === 'missing' ? (
            <div className="p-4 sm:p-6"><Alert tone="danger" title={t('missingFile')}>{t('missingFileDetail')}</Alert></div>
          ) : null}
          {load === 'loading' ? <p role="status" className="sr-only">{t('loading')}</p> : null}
          <div ref={stage} className="relative flex-1 bg-white">
            {contentOrigin ? (
              <iframe key={frameKey} src={launch.playerUrl} title={title} sandbox={SANDBOX} allow="fullscreen; autoplay" allowFullScreen
                ref={(el) => { if (el) frameWin.current = el.contentWindow; }}
                className="absolute inset-0 h-full w-full border-0" />
            ) : null}
          </div>
        </main>
      </div>
    </Shell>
  );
}
