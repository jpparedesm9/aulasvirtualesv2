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
  /**
   * Para sondear con `HEAD` el archivo de inicio de cada módulo (si falta, el `iframe` quedaría en blanco: su evento `error` no salta con
   * un 404). Sin él no se sondea.
   */
  fetch?: (url: string, init: RequestInit) => Promise<Response>;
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

type ApiMethod = (...args: string[]) => string;

/**
 * Un módulo abierto: su API, sus cambios pendientes y su secuencia.
 *
 * Los métodos que el módulo llama (`LMSSetValue`/`SetValue`, `LMSCommit`/`Commit`, `LMSFinish`/`Terminate`) se envuelven y todo se envía
 * **en el acto**, sin esperar promesas:
 * - un cambio cuenta solo si la llamada devolvió `"true"`. Los avisos `on(...)` de scorm-again no sirven: en 1.2 `lastErrorCode` no se
 *   limpia antes de avisar, así que tras cualquier error previo se perderían cambios válidos;
 * - scorm-again avisa de `Commit`/`Terminate` tras un `await`: al cerrar la página o quitar el `iframe` esas tareas ya no corren y se
 *   perdería lo último (a menudo `session_time`, `exit` o `suspend_data`).
 */
class Session {
  private readonly changes: Record<string, string> = {};
  private seq: number;
  private timer: ReturnType<typeof setInterval> | undefined;
  private closed = false;
  private finished = false;

  constructor(
    private readonly api: ScormApi,
    private readonly msg: LoadMessage,
    private readonly send: (m: ToAula) => void,
  ) {
    this.seq = msg.seq;
    const v12 = msg.version === '1.2';
    this.wrap(v12 ? 'LMSSetValue' : 'SetValue', (call, element, value) => {
      const result = call();
      if (result === 'true' && this.saves && !this.closed) this.changes[element!] = String(value);
      return result;
    });
    this.wrap(v12 ? 'LMSCommit' : 'Commit', (call) => {
      const accepted = api.isInitialized();
      const result = call();
      if (accepted) this.flush();
      return result;
    });
    this.wrap(v12 ? 'LMSFinish' : 'Terminate', (call) => {
      const accepted = api.isInitialized();
      const result = call();
      if (accepted) this.terminate();
      return result;
    });
    if (this.saves) this.timer = setInterval(() => this.flush(), AUTOSAVE_MS);
  }

  private wrap(name: string, around: (call: () => string, ...args: string[]) => string): void {
    const target = this.api as unknown as Record<string, ApiMethod>;
    const original = target[name]!;
    target[name] = (...args: string[]) => around(() => original.apply(this.api, args), ...args);
  }

  /** Solo `NORMAL` guarda: en `REVIEW` y `PREVIEW` no viaja ningún `commit` y `terminate` va vacío. */
  private get saves(): boolean { return this.msg.mode === 'NORMAL'; }

  /** `commit` con lo pendiente (solo en `NORMAL`, si hay algo y si el módulo no terminó: tras terminar ya no hay cambios). */
  flush(): void {
    if (this.closed || this.finished || !this.saves || Object.keys(this.changes).length === 0) return;
    this.send({ type: 'commit', scoId: this.msg.sco.id, seq: ++this.seq, changes: this.take() });
  }

  private terminate(): void {
    if (this.closed || this.finished) return;
    this.finished = true;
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

  /** A partir de aquí, nada de este módulo viaja. */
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
    // Quitar el iframe puede disparar su `pagehide`/`unload`: un módulo suele guardar ahí (SetValue + LMSFinish) contra la API vieja,
    // aún publicada. Como todo se envía en el acto, su `terminate` sale durante `remove()`; lo que quede pendiente (si no terminó), justo
    // después, como `commit`.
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
    probe(src, frame);
  }

  /**
   * El archivo de inicio, con `HEAD` (mismo origen: el token va en la ruta): si responde 404, el módulo no está en el paquete y el aula
   * lo dice en vez de dejar la página en blanco. Solo cuenta si ese módulo sigue abierto; un fallo de red o cualquier otra respuesta no
   * dice nada (el aviso de carga del aula sigue cubriendo la contenedora que no responde).
   */
  function probe(src: string, opened: HTMLIFrameElement): void {
    if (!host.fetch) return;
    let pending: Promise<Response>;
    try {
      pending = host.fetch(src, { method: 'HEAD', credentials: 'same-origin', cache: 'no-store' });
    } catch {
      return;
    }
    pending.then((r) => { if (r.status === 404 && frame === opened) send({ type: 'error', code: 'missing' }); }, () => undefined);
  }

  function onMessage(event: MessageEvent): void {
    if (event.origin !== origin || event.source !== host.parent) return;
    if (isToPlayer(event.data)) load(event.data);
  }

  // Al cerrar la contenedora (pestaña, navegación del aula): lo pendiente sale ya, sin esperar nada. Si el módulo terminó, su
  // `terminate` ya salió y no queda nada.
  function onPageHide(): void {
    session?.flush();
  }

  // Al pasar a segundo plano (en el móvil, cambiar de aplicación solo dispara esto y la pestaña puede descartarse sin `pagehide`):
  // lo pendiente sale ya, en vez de esperar al autoguardado de 30 s.
  function onVisibilityChange(): void {
    if (win.document.visibilityState === 'hidden') session?.flush();
  }

  win.addEventListener('message', onMessage);
  win.addEventListener('pagehide', onPageHide);
  win.document.addEventListener('visibilitychange', onVisibilityChange);
  send({ type: 'ready' });

  return {
    origin,
    stop() {
      win.removeEventListener('message', onMessage);
      win.removeEventListener('pagehide', onPageHide);
      win.document.removeEventListener('visibilitychange', onVisibilityChange);
      unload(false);
    },
  };
}
