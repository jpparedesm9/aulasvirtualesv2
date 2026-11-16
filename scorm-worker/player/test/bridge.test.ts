// @vitest-environment jsdom
// @vitest-environment-options { "url": "https://aulas-contenido.kiwikoders.com/" }
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { originFromPath, startBridge, type Bridge } from '../bridge';
import type { LoadMessage, ToAula } from '../protocol';

const AULA = 'https://acme.aulasvirtuales.cloud';
const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const TOKEN = `v1.00000000-0000-0000-0000-000000000001.00000000-0000-0000-0000-000000000002.00000000-0000-0000-0000-000000000003.${b64url(AULA)}.1760000000.${'a'.repeat(64)}`;

type Api12 = { LMSInitialize(s: string): string; LMSSetValue(k: string, v: string): string; LMSGetValue(k: string): string; LMSCommit(s: string): string; LMSFinish(s: string): string };
type Api2004 = { Initialize(s: string): string; SetValue(k: string, v: string): string; GetValue(k: string): string; Commit(s: string): string; Terminate(s: string): string };

/**
 * La ventana de jsdom de verdad: en el entorno de Vitest, `window` es el global de Node con sus propiedades copiadas, y el `parent` de
 * un `iframe` es la ventana de jsdom, no ese global.
 */
const W = (globalThis as unknown as { jsdom: { window: Window & typeof globalThis } }).jsdom.window;

let sent: Array<{ message: ToAula; origin: string }>;
let bridge: Bridge | null;

function start(path = `/player/${TOKEN}`) {
  W.history.replaceState(null, '', path);
  bridge = startBridge({ window: W, parent: W, post: (message, origin) => sent.push({ message, origin }) });
  return bridge;
}

/** Un mensaje del aula: por defecto, del origen firmado y desde `window.parent` (en jsdom, la ventana de arriba es su propio padre). */
function fromAula(data: unknown, origin = AULA, source: MessageEventSource | null = W) {
  W.dispatchEvent(new W.MessageEvent('message', { data, origin, source }));
}

function load(overrides: Partial<LoadMessage> = {}): LoadMessage {
  return { type: 'init', version: '1.2', mode: 'NORMAL', sco: { id: 'sco-1', launchPath: 'm1/index.html?x=1' }, cmi: {}, seq: 4, ...overrides };
}

function scoFrame(): HTMLIFrameElement {
  const frames = W.document.querySelectorAll('iframe');
  expect(frames).toHaveLength(1);
  return frames[0]!;
}

/** El SCO de prueba: desde el iframe hijo, busca la API subiendo por `window.parent`, como hace un paquete real. */
function scoApi<T>(name: 'API' | 'API_1484_11'): T {
  let w = scoFrame().contentWindow as (Window & Record<string, unknown>) | null;
  for (let i = 0; w && i < 10; i++) {
    if (w[name]) return w[name] as T;
    if (w.parent === w) break;
    w = w.parent as Window & Record<string, unknown>;
  }
  throw new Error(`${name} no encontrada`);
}

/** Los `commit`/`terminate` de scorm-again se procesan en microtareas. */
const flush = () => new Promise<void>((r) => queueMicrotask(r)).then(() => new Promise<void>((r) => setTimeout(r, 0)));
const messages = () => sent.map((s) => s.message);
const saves = () => messages().filter((m) => m.type === 'commit' || m.type === 'terminate');

beforeEach(() => {
  sent = [];
  bridge = null;
});

afterEach(() => {
  bridge?.stop();
  W.document.body.innerHTML = '';
  vi.useRealTimers();
});

describe('bridge', () => {
  it('readsTheAulaOriginFromTheTokenInThePath', () => {
    expect(originFromPath(`/player/${TOKEN}`)).toBe(AULA);
    expect(originFromPath(`/api/dev/scorm/player/${TOKEN}`)).toBe(AULA);
    expect(originFromPath(`/player/${TOKEN}/x`)).toBeNull();
    expect(originFromPath(`/player/v1.a.b`)).toBeNull();
    expect(originFromPath(`/player/${TOKEN.replace(b64url(AULA), b64url('javascript:alert(1)'))}`)).toBeNull();
  });

  it('scorm12SendsCommitAndFinishByPostMessage', async () => {
    start();
    expect(sent).toEqual([{ message: { type: 'ready' }, origin: AULA }]);
    fromAula(load({ cmi: { 'cmi.core.student_id': 'u-1', 'cmi.core.lesson_status': 'incomplete', 'cmi.suspend_data': 'previo' } }));

    expect(scoFrame().src).toBe(`https://aulas-contenido.kiwikoders.com/p/${TOKEN}/m1/index.html?x=1`);
    const api = scoApi<Api12>('API');
    expect(api.LMSInitialize('')).toBe('true');
    expect(api.LMSGetValue('cmi.core.student_id')).toBe('u-1');
    expect(api.LMSGetValue('cmi.suspend_data')).toBe('previo');
    expect(api.LMSSetValue('cmi.core.score.raw', '85')).toBe('true');
    expect(api.LMSSetValue('cmi.core.lesson_status', 'completed')).toBe('true');
    expect(api.LMSSetValue('cmi.core.lesson_status', 'nada-valido')).toBe('false');   // un SetValue rechazado no viaja
    expect(api.LMSCommit('')).toBe('true');
    await flush();
    expect(api.LMSSetValue('cmi.suspend_data', 'nuevo')).toBe('true');
    expect(api.LMSFinish('')).toBe('true');
    await flush();

    expect(saves()).toEqual([
      { type: 'commit', scoId: 'sco-1', seq: 5, changes: { 'cmi.core.score.raw': '85', 'cmi.core.lesson_status': 'completed' } },
      { type: 'terminate', scoId: 'sco-1', seq: 6, changes: { 'cmi.suspend_data': 'nuevo' } },
    ]);
    expect(sent.every((s) => s.origin === AULA)).toBe(true);
  });

  it('scorm2004SendsCommitAndTerminate', async () => {
    start();
    fromAula(load({ version: '2004', sco: { id: 'sco-a', launchPath: 'a/inicio.html' }, cmi: { 'cmi.learner_id': 'u-1', 'cmi.location': 'p3' }, seq: 0 }));
    expect((W as unknown as Record<string, unknown>).API).toBeUndefined();
    const api = scoApi<Api2004>('API_1484_11');
    expect(api.Initialize('')).toBe('true');
    expect(api.GetValue('cmi.location')).toBe('p3');
    expect(api.SetValue('cmi.location', 'p4')).toBe('true');
    expect(api.SetValue('cmi.score.scaled', '0.9')).toBe('true');
    expect(api.Commit('')).toBe('true');
    await flush();
    expect(api.SetValue('cmi.completion_status', 'completed')).toBe('true');
    expect(api.Terminate('')).toBe('true');
    await flush();
    expect(saves()).toEqual([
      { type: 'commit', scoId: 'sco-a', seq: 1, changes: { 'cmi.location': 'p4', 'cmi.score.scaled': '0.9' } },
      { type: 'terminate', scoId: 'sco-a', seq: 2, changes: { 'cmi.completion_status': 'completed' } },
    ]);
  });

  it('ignoresMessagesFromAnotherOrigin', () => {
    start();
    fromAula(load(), 'https://evil.example');
    fromAula(load(), 'https://otra.aulasvirtuales.cloud');
    fromAula(load(), 'https://aulas-contenido.kiwikoders.com');
    const other = W.document.createElement('iframe');
    W.document.body.appendChild(other);
    fromAula(load(), AULA, other.contentWindow);                     // origen correcto, pero no viene de window.parent
    fromAula({ ...load(), version: '3' });                            // mal formado
    fromAula({ ...load(), cmi: { 'cmi.core.lesson_status': 1 } });
    expect(W.document.querySelectorAll('iframe')).toHaveLength(1);      // solo `other`: ningún módulo abierto
    expect((W as unknown as Record<string, unknown>).API).toBeUndefined();
    expect(messages()).toEqual([{ type: 'ready' }]);
  });

  it('commitsEvery30SecondsOnlyWithChanges', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] });
    start();
    fromAula(load());
    const api = scoApi<Api12>('API');
    api.LMSInitialize('');
    vi.advanceTimersByTime(30_000);
    expect(saves()).toEqual([]);
    api.LMSSetValue('cmi.core.lesson_location', 'p2');
    vi.advanceTimersByTime(29_999);
    expect(saves()).toEqual([]);
    vi.advanceTimersByTime(1);
    expect(saves()).toEqual([{ type: 'commit', scoId: 'sco-1', seq: 5, changes: { 'cmi.core.lesson_location': 'p2' } }]);
    vi.advanceTimersByTime(60_000);
    expect(saves()).toHaveLength(1);
  });

  it('scorm12AValidSetAfterAFailedCallIsSent', () => {
    // En 1.2 scorm-again no limpia lastErrorCode antes de avisar: el puente no puede fiarse de él.
    start();
    fromAula(load());
    const api = scoApi<Api12>('API');
    api.LMSInitialize('');
    expect(api.LMSGetValue('cmi.core.bogus')).toBe('');                               // error 201/401
    expect(api.LMSSetValue('cmi.core.lesson_status', 'completed')).toBe('true');
    expect(api.LMSSetValue('cmi.core.lesson_status', 'not attempted')).toBe('false'); // rechazado
    expect(api.LMSSetValue('cmi.core.exit', 'suspend')).toBe('true');
    api.LMSCommit('');
    expect(saves()).toEqual([
      { type: 'commit', scoId: 'sco-1', seq: 5, changes: { 'cmi.core.lesson_status': 'completed', 'cmi.core.exit': 'suspend' } },
    ]);
  });

  it('scorm2004AValidSetAfterAFailedCallIsSent', () => {
    start();
    fromAula(load({ version: '2004', seq: 0 }));
    const api = scoApi<Api2004>('API_1484_11');
    api.Initialize('');
    expect(api.GetValue('cmi.bogus')).toBe('');
    expect(api.SetValue('cmi.location', 'p1')).toBe('true');
    expect(api.SetValue('cmi.completion_status', 'nada')).toBe('false');
    expect(api.SetValue('cmi.exit', 'suspend')).toBe('true');
    api.Commit('');
    expect(saves()).toEqual([{ type: 'commit', scoId: 'sco-1', seq: 1, changes: { 'cmi.location': 'p1', 'cmi.exit': 'suspend' } }]);
  });

  it('commitAndFinishAreSentWithoutWaitingForPromises', () => {
    // scorm-again avisa de Commit/Terminate tras un await: al cerrar la página esas tareas no llegan a correr.
    start();
    fromAula(load());
    const api = scoApi<Api12>('API');
    api.LMSInitialize('');
    api.LMSSetValue('cmi.core.lesson_location', 'p2');
    api.LMSCommit('');
    api.LMSSetValue('cmi.core.session_time', '0000:01:00');
    api.LMSFinish('');
    expect(saves()).toEqual([
      { type: 'commit', scoId: 'sco-1', seq: 5, changes: { 'cmi.core.lesson_location': 'p2' } },
      { type: 'terminate', scoId: 'sco-1', seq: 6, changes: { 'cmi.core.session_time': '0000:01:00' } },
    ]);
    expect(api.LMSFinish('')).toBe('true');                                          // un segundo Finish no vuelve a enviar
    api.LMSCommit('');
    expect(saves()).toHaveLength(2);
  });

  it('pageHideSendsWhatIsPendingOnce', async () => {
    start();
    fromAula(load());
    const api = scoApi<Api12>('API');
    api.LMSInitialize('');
    api.LMSSetValue('cmi.suspend_data', 'a');
    W.dispatchEvent(new W.Event('pagehide'));
    expect(saves()).toEqual([{ type: 'commit', scoId: 'sco-1', seq: 5, changes: { 'cmi.suspend_data': 'a' } }]);
    W.dispatchEvent(new W.Event('pagehide'));                                       // nada pendiente: nada más
    api.LMSSetValue('cmi.core.session_time', '0000:00:30');
    api.LMSFinish('');
    W.dispatchEvent(new W.Event('pagehide'));                                       // ya terminó: no se repite
    await flush();
    expect(saves()).toEqual([
      { type: 'commit', scoId: 'sco-1', seq: 5, changes: { 'cmi.suspend_data': 'a' } },
      { type: 'terminate', scoId: 'sco-1', seq: 6, changes: { 'cmi.core.session_time': '0000:00:30' } },
    ]);
  });

  it('goingToTheBackgroundSendsWhatIsPending', () => {
    // En el móvil, cambiar de aplicación solo dispara `visibilitychange` (y la pestaña puede descartarse sin `pagehide`).
    let state: DocumentVisibilityState = 'visible';
    Object.defineProperty(W.document, 'visibilityState', { configurable: true, get: () => state });
    try {
      start();
      fromAula(load());
      const api = scoApi<Api12>('API');
      api.LMSInitialize('');
      api.LMSSetValue('cmi.suspend_data', 'b');
      W.document.dispatchEvent(new W.Event('visibilitychange'));                     // sigue visible: nada
      expect(saves()).toEqual([]);
      state = 'hidden';
      W.document.dispatchEvent(new W.Event('visibilitychange'));
      expect(saves()).toEqual([{ type: 'commit', scoId: 'sco-1', seq: 5, changes: { 'cmi.suspend_data': 'b' } }]);
      W.document.dispatchEvent(new W.Event('visibilitychange'));                     // nada pendiente: nada más
      expect(saves()).toHaveLength(1);
      bridge?.stop();
      bridge = null;
      api.LMSSetValue('cmi.suspend_data', 'c');
      W.document.dispatchEvent(new W.Event('visibilitychange'));                     // ya parada: no escucha
      expect(saves()).toHaveLength(1);
    } finally {
      delete (W.document as unknown as Record<string, unknown>).visibilityState;
    }
  });

  it('navigateSendsTheTerminateTheOldScoWritesWhileUnloading', async () => {
    start();
    fromAula(load());
    const old = scoApi<Api12>('API');
    old.LMSInitialize('');
    old.LMSSetValue('cmi.core.lesson_location', 'p7');
    // Lo que hace un módulo en su unload al quitar el iframe (el navegador lo dispara durante remove(); jsdom no).
    const frame = scoFrame();
    const remove = frame.remove.bind(frame);
    frame.remove = () => {
      old.LMSSetValue('cmi.core.session_time', '0000:02:00');
      old.LMSFinish('');
      remove();
    };
    fromAula(load({ type: 'navigate', sco: { id: 'sco-2', launchPath: 'm2/index.html' }, cmi: {}, seq: 10 }));
    await flush();
    expect(saves()).toEqual([
      { type: 'terminate', scoId: 'sco-1', seq: 5, changes: { 'cmi.core.lesson_location': 'p7', 'cmi.core.session_time': '0000:02:00' } },
    ]);
    expect(scoApi<Api12>('API')).not.toBe(old);
  });

  it('navigateFlushesAndLoadsTheOtherSco', async () => {
    start();
    fromAula(load());
    const first = scoApi<Api12>('API');
    first.LMSInitialize('');
    first.LMSSetValue('cmi.core.lesson_location', 'p7');

    fromAula(load({ type: 'navigate', sco: { id: 'sco-2', launchPath: 'm2/index.html' }, cmi: { 'cmi.core.lesson_location': 'q1' }, seq: 10 }));
    expect(saves()).toEqual([{ type: 'commit', scoId: 'sco-1', seq: 5, changes: { 'cmi.core.lesson_location': 'p7' } }]);
    expect(scoFrame().src).toBe(`https://aulas-contenido.kiwikoders.com/p/${TOKEN}/m2/index.html`);
    const second = scoApi<Api12>('API');
    expect(second).not.toBe(first);
    second.LMSInitialize('');
    expect(second.LMSGetValue('cmi.core.lesson_location')).toBe('q1');
    second.LMSSetValue('cmi.core.lesson_location', 'q2');
    second.LMSCommit('');
    await flush();
    expect(saves().at(-1)).toEqual({ type: 'commit', scoId: 'sco-2', seq: 11, changes: { 'cmi.core.lesson_location': 'q2' } });
  });

  it('reviewDoesNotCommit', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] });
    for (const mode of ['REVIEW', 'PREVIEW'] as const) {
      sent = [];
      start();
      fromAula(load({ mode }));
      const api = scoApi<Api12>('API');
      api.LMSInitialize('');
      api.LMSSetValue('cmi.core.lesson_location', 'p2');
      api.LMSCommit('');
      vi.advanceTimersByTime(30_000);
      await flush();
      expect(saves(), mode).toEqual([]);
      api.LMSFinish('');
      await flush();
      expect(saves(), mode).toEqual([{ type: 'terminate', scoId: 'sco-1', seq: 5, changes: {} }]);
      bridge!.stop();
      W.document.body.innerHTML = '';
    }
  });

  it('servesTheModuleFromTheDevPathToo', () => {
    start(`/api/dev/scorm/player/${TOKEN}`);
    fromAula(load({ sco: { id: 'sco-1', launchPath: 'index.html' } }));
    expect(scoFrame().src).toBe(`https://aulas-contenido.kiwikoders.com/api/dev/scorm/p/${TOKEN}/index.html`);
  });

  it('aMissingLaunchFileIsReportedAfterAHeadProbe', async () => {
    const statuses: Record<string, number> = { [`/p/${TOKEN}/m1/index.html`]: 404, [`/p/${TOKEN}/m2/index.html`]: 200 };
    const fetch = vi.fn(async (url: string, init: RequestInit) => {
      expect(init.method).toBe('HEAD');
      return new Response(null, { status: statuses[new URL(url).pathname] ?? 500 });
    });
    W.history.replaceState(null, '', `/player/${TOKEN}`);
    bridge = startBridge({ window: W, parent: W, post: (message, origin) => sent.push({ message, origin }), fetch });
    fromAula(load({ sco: { id: 'sco-1', launchPath: 'm1/index.html?x=1' } }));
    await flush();
    expect(fetch).toHaveBeenCalledWith(`https://aulas-contenido.kiwikoders.com/p/${TOKEN}/m1/index.html?x=1`, expect.anything());
    expect(messages()).toEqual([{ type: 'ready' }, { type: 'error', code: 'missing' }]);

    sent = [];
    fromAula(load({ type: 'navigate', sco: { id: 'sco-2', launchPath: 'm2/index.html' } }));
    await flush();
    expect(messages()).toEqual([]);
  });

  it('aProbeForAModuleNoLongerOpenOrThatFailsSaysNothing', async () => {
    let answer!: (r: Response) => void;
    const fetch = vi.fn()
      .mockImplementationOnce(() => new Promise<Response>((r) => { answer = r; }))
      .mockImplementationOnce(() => Promise.reject(new TypeError('offline')));
    W.history.replaceState(null, '', `/player/${TOKEN}`);
    bridge = startBridge({ window: W, parent: W, post: (message, origin) => sent.push({ message, origin }), fetch });
    fromAula(load({ sco: { id: 'sco-1', launchPath: 'm1/index.html' } }));
    fromAula(load({ type: 'navigate', sco: { id: 'sco-2', launchPath: 'm2/index.html' } }));
    answer(new Response(null, { status: 404 }));
    await flush();
    expect(messages()).toEqual([{ type: 'ready' }]);
  });

  it('aLaunchPathOutsideThePackageIsALoadError', () => {
    start();
    for (const launchPath of ['https://evil.example/x.html', '//evil.example/x.html', '/x.html', '../../x.html', 'javascript:alert(1)']) {
      sent = [];
      fromAula(load({ sco: { id: 'sco-1', launchPath } }));
      expect(W.document.querySelectorAll('iframe'), launchPath).toHaveLength(0);
      expect(messages(), launchPath).toEqual([{ type: 'error', code: 'load' }]);
    }
  });

  it('generatedPlayerIsFreshForTheSources', () => {
    // esbuild es determinista: volver a empaquetar player/*.ts da exactamente el HTML versionado (si no, falta `pnpm build:player`).
    const rebuilt = execFileSync(process.execPath, [resolve('scripts/build-player.mjs'), '--stdout'], { encoding: 'utf8' });
    expect(rebuilt === readFileSync(resolve('generated/player.html'), 'utf8'), 'generated/player.html desfasado: pnpm build:player').toBe(true);
  }, 30_000);

  it('generatedPlayerMatchesTheBackendCopy', () => {
    const generated = readFileSync(resolve('generated/player.html'), 'utf8');
    const backend = readFileSync(resolve('../backend/src/main/resources/scorm/player.html'), 'utf8');
    expect(generated).toBe(backend);
    expect(generated.startsWith('<!doctype html>')).toBe(true);
    expect(generated).not.toMatch(/<script[^>]+src=/i);       // todo en línea: la contenedora no carga nada de fuera
    expect(generated).toContain('API_1484_11');
  });
});
