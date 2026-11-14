import { Scorm12API, Scorm2004API } from 'scorm-again';
import { isToPlayer, type LoadMessage, type ToAula } from './protocol';

/**
 * La contenedora (`/player/<token>`): expone la API SCORM de `scorm-again` (`API` en 1.2, `API_1484_11` en 2004) y abre el módulo en un
 * `iframe` hijo del mismo origen de contenido (`/p/<token>/<launchPath>`), que la encuentra subiendo por `window.parent`. No habla con
 * ningún servidor: lo que el módulo guarda viaja al aula por `postMessage` (protocolo en `protocol.ts`).
 */
export interface BridgeHost {
  /** La ventana de la contenedora: `location`, `document`, las globales de la API y los eventos `message`. */
  window: Window;
  /** El aula: el único `event.source` aceptado (`window.parent`). */
  parent: MessageEventSource | null;
  /** `parent.postMessage(message, targetOrigin)`. */
  post(message: ToAula, targetOrigin: string): void;
}

export interface Bridge {
  /** El origen del aula, firmado en el token. */
  origin: string;
  stop(): void;
}

/** Cada 30 s se envía un `commit` si hubo cambios desde el último envío. */
export const AUTOSAVE_MS = 30_000;

const ORIGIN = /^https?:\/\/[a-z0-9.-]+(:[0-9]{1,5})?$/;

type ScormApi = Scorm12API | Scorm2004API;

/** El origen del aula del token del último segmento (`…/player/<token>`), o `null` si la ruta no tiene esa forma. */
export function originFromPath(pathname: string): string | null {
  const m = /\/player\/([A-Za-z0-9._-]+)$/.exec(pathname);
  if (!m) return null;
  const parts = m[1]!.split('.');
  if (parts.length !== 7 || parts[0] !== 'v1') return null;
  try {
    const b64 = parts[4]!.replace(/-/g, '+').replace(/_/g, '/');
    const bin = atob(b64 + '='.repeat((4 - (b64.length % 4)) % 4));
    const origin = new TextDecoder('utf-8', { fatal: true }).decode(Uint8Array.from(bin, (c) => c.charCodeAt(0)));
    return ORIGIN.test(origin) ? origin : null;
  } catch {
    return null;
  }
}

/** Un módulo abierto: su API, sus cambios pendientes y su secuencia. */
class Session {
  readonly changes: Record<string, string> = {};
  private seq: number;
  private timer: ReturnType<typeof setInterval> | undefined;
  private closed = false;

  constructor(
    api: ScormApi,
    private readonly msg: LoadMessage,
    private readonly send: (m: ToAula) => void,
  ) {
    this.seq = msg.seq;
    const v12 = msg.version === '1.2';
    api.on(v12 ? 'LMSSetValue.cmi.*' : 'SetValue.cmi.*', (element: string, value: string) => {
      // scorm-again avisa también de los SetValue rechazados: solo viaja lo que el runtime aceptó.
      if (this.closed || !this.saves || String(api.lastErrorCode) !== '0') return;
      this.changes[element] = value;
    });
    api.on(v12 ? 'LMSCommit' : 'Commit', () => this.flush());
    api.on(v12 ? 'LMSFinish' : 'Terminate', () => this.terminate());
    if (this.saves) this.timer = setInterval(() => this.flush(), AUTOSAVE_MS);
  }

  /** Solo `NORMAL` guarda: en `REVIEW` y `PREVIEW` no viaja ningún `commit` y `terminate` va vacío. */
  private get saves(): boolean { return this.msg.mode === 'NORMAL'; }

  /** `commit` con lo pendiente (solo en `NORMAL` y si hay algo). */
  flush(): void {
    if (this.closed || !this.saves || Object.keys(this.changes).length === 0) return;
    this.send({ type: 'commit', scoId: this.msg.sco.id, seq: ++this.seq, changes: this.take() });
  }

  private terminate(): void {
    if (this.closed) return;
    this.stopTimer();
    this.send({ type: 'terminate', scoId: this.msg.sco.id, seq: ++this.seq, changes: this.saves ? this.take() : {} });
  }

  private take(): Record<string, string> {
    const out = { ...this.changes };
    for (const k of Object.keys(this.changes)) delete this.changes[k];
    return out;
  }

  private stopTimer(): void {
    if (this.timer !== undefined) clearInterval(this.timer);
    this.timer = undefined;
  }

  /** A partir de aquí, nada de este módulo viaja (también un `LMSFinish` tardío al descargar su `iframe`). */
  close(): void {
    this.stopTimer();
    this.closed = true;
  }
}

export function startBridge(host: BridgeHost): Bridge | null {
  const win = host.window;
  const origin = originFromPath(win.location.pathname);
  if (!origin) return null;
  const send = (m: ToAula) => host.post(m, origin);
  const globals = win as unknown as Record<string, unknown>;
  let session: Session | null = null;
  let frame: HTMLIFrameElement | null = null;

  /**
   * `/…/player/<token>` → `/…/p/<token>/` + `launchPath`, o `null` si `launchPath` es absoluto (esquema, `/`, `\`; como
   * `LaunchPaths.isAbsolute`) o el resultado sale de esa carpeta.
   */
  function moduleUrl(launchPath: string): string | null {
    if (!launchPath || /^[A-Za-z][A-Za-z0-9+.-]*:/.test(launchPath) || launchPath.startsWith('/') || launchPath.includes('\\')) return null;
    const path = win.location.pathname;
    const at = path.lastIndexOf('/player/');
    const base = `${path.slice(0, at)}/p/${path.slice(at + '/player/'.length)}/`;
    try {
      const url = new URL(base + launchPath, win.location.origin);
      return url.origin === win.location.origin && url.pathname.startsWith(base) && url.pathname.length > base.length ? url.href : null;
    } catch {
      return null;
    }
  }

  function unload(flushFirst: boolean): void {
    const old = session;
    session = null;
    if (old && !flushFirst) old.close();
    // Quitar el iframe dispara su `unload`: un módulo suele guardar ahí (SetValue + LMSFinish) contra la API vieja, aún publicada.
    frame?.remove();
    frame = null;
    if (old && flushFirst) {
      old.flush();
      old.close();
    }
    delete globals.API;
    delete globals.API_1484_11;
  }

  function load(msg: LoadMessage): void {
    // `navigate` guarda antes lo pendiente del módulo anterior; `init` empieza de cero (el aula manda el estado del servidor).
    unload(msg.type === 'navigate');
    const src = moduleUrl(msg.sco.launchPath);
    if (!src) {
      send({ type: 'error', code: 'load' });
      return;
    }
    let api: ScormApi;
    try {
      // Sin URL de commit: scorm-again no habla con ningún servidor y Commit/Terminate responden «true» al módulo.
      const settings = { autocommit: false, lmsCommitUrl: false as const };
      api = msg.version === '1.2' ? new Scorm12API(settings) : new Scorm2004API(settings);
      api.loadFromFlattenedJSON(msg.cmi, '');
    } catch {
      send({ type: 'error', code: 'api' });
      return;
    }
    session = new Session(api, msg, send);
    globals[msg.version === '1.2' ? 'API' : 'API_1484_11'] = api;
    frame = win.document.createElement('iframe');
    frame.title = 'Contenido';
    frame.setAttribute('allow', 'fullscreen; autoplay');
    frame.addEventListener('error', () => send({ type: 'error', code: 'load' }));
    frame.src = src;
    win.document.body.appendChild(frame);
  }

  function onMessage(event: MessageEvent): void {
    if (event.origin !== origin || event.source !== host.parent) return;
    if (isToPlayer(event.data)) load(event.data);
  }

  win.addEventListener('message', onMessage);
  send({ type: 'ready' });

  return {
    origin,
    stop() {
      win.removeEventListener('message', onMessage);
      unload(false);
    },
  };
}
