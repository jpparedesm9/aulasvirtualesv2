import { QueryClient } from '@tanstack/react-query';
import { scormKey } from '@/lib/scorm/hooks';
import type { LaunchView } from '@/lib/scorm/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem, type Call } from '../../questions/fixtures';
import { BASE, commitUrl, CONTENT_ORIGIN, launchView, PLAYER_URL, singleScoLaunch } from './fixtures';
import { PlayerView } from './player-view';

const TITLE = 'Seguridad laboral';
const NOW = Date.now();
const SANDBOX = 'allow-scripts allow-same-origin allow-forms allow-popups allow-modals';
const STALE = 'Este contenido avanzó en otra ventana; se cargó el avance más reciente.';

type Handler = (method: string, url: string, body: unknown) => Response | Promise<Response> | undefined;

/** `POST /launch` responde `launch`; el resto, lo que diga `handler` (por defecto 200 `{}`). */
function server(launch: LaunchView | (() => Response) = launchView(), handler: Handler = () => undefined): Call[] {
  // `mockFetch` acepta también una promesa (su `fetch` simulado es asíncrono): así se prueban envíos lentos o sin red.
  const route: Handler = (method, url, body) => {
    if (method === 'POST' && url === `${BASE}/launch`) return typeof launch === 'function' ? launch() : Response.json(launch);
    return handler(method, url, body);
  };
  return mockFetch(route as Parameters<typeof mockFetch>[0]);
}

const view = (props: Partial<Parameters<typeof PlayerView>[0]> = {}) => <PlayerView courseId="c1" itemId="i1" title={TITLE} {...props} />;

/** El iframe de la contenedora y lo que el aula le manda (`postMessage`). */
async function player() {
  const iframe = await screen.findByTitle<HTMLIFrameElement>(TITLE);
  const posted = vi.spyOn(iframe.contentWindow!, 'postMessage').mockImplementation(() => undefined);
  return { iframe, posted, win: iframe.contentWindow! };
}

/** Un mensaje de la contenedora (`event.source` = su ventana). */
function fromPlayer(win: Window, data: unknown, origin = CONTENT_ORIGIN) {
  act(() => { window.dispatchEvent(new MessageEvent('message', { data, origin, source: win })); });
}

type Posted = { type: string; sco?: { id: string }; cmi?: Record<string, string>; seq?: number };
const sent = (posted: { mock: { calls: unknown[][] } }): Posted[] => posted.mock.calls.map((c) => c[0] as Posted);
const puts = (calls: Call[]) => calls.filter((c) => c.method === 'PUT');

function matchMedia(matches: boolean) {
  window.matchMedia = vi.fn((query: string) => ({
    matches, media: query, onchange: null, addEventListener: vi.fn(), removeEventListener: vi.fn(), addListener: vi.fn(), removeListener: vi.fn(), dispatchEvent: vi.fn(),
  })) as unknown as typeof window.matchMedia;
}

function deferred() {
  let resolve!: (r: Response) => void;
  const promise = new Promise<Response>((res) => { resolve = res; });
  return { promise, resolve };
}

beforeEach(() => { localStorage.clear(); matchMedia(false); window.history.replaceState(null, '', '/courses/c1/scorm/i1'); });
afterEach(() => {
  vi.restoreAllMocks();
  delete (window as { matchMedia?: unknown }).matchMedia;
  delete (HTMLElement.prototype as { requestFullscreen?: unknown }).requestFullscreen;
});

describe('PlayerView', () => {
  it('sendsInitWithTheLaunchCmiAfterReady', async () => {
    const calls = server();
    render(view());
    const { iframe, posted, win } = await player();
    expect(iframe).toHaveAttribute('src', PLAYER_URL);
    expect(calls.find((c) => c.url === `${BASE}/launch`)).toMatchObject({ method: 'POST', body: {} });
    expect(posted).not.toHaveBeenCalled();                     // nada antes de `ready`
    fromPlayer(win, { type: 'ready' });
    expect(posted).toHaveBeenCalledExactlyOnceWith({
      type: 'init', version: '1.2', mode: 'NORMAL', sco: { id: 'n1', launchPath: 'intro/index.html' }, seq: 3,
      cmi: launchView().scos.n1!.cmi,
    }, CONTENT_ORIGIN);
  });

  it('askForANewAttemptWhenTheUrlSaysSoAndThenDropsItFromTheUrl', async () => {
    window.history.replaceState(null, '', '/courses/c1/scorm/i1?newAttempt=1&preview=1');
    const calls = server();
    render(view({ newAttempt: true }));
    await player();
    expect(calls.find((c) => c.url === `${BASE}/launch`)?.body).toEqual({ newAttempt: true });
    // Recargar o volver a esta entrada del historial ya no pide otro intento.
    expect(window.location.pathname).toBe('/courses/c1/scorm/i1');
    expect(window.location.search).toBe('?preview=1');
  });

  it('aRemountAfterASuccessfulNewAttemptLaunchResumes', async () => {
    window.history.replaceState(null, '', '/courses/c1/scorm/i1?newAttempt=1');
    const calls = server();
    const first = render(view({ newAttempt: true }));
    await player();
    first.unmount();
    // La página puede reaparecer con las props viejas (`newAttempt`), pero la URL ya no lo pide.
    render(view({ newAttempt: true }));
    await waitFor(() => expect(calls.filter((c) => c.url === `${BASE}/launch`)).toHaveLength(2));
    expect(calls.filter((c) => c.url === `${BASE}/launch`).map((c) => c.body)).toEqual([{ newAttempt: true }, {}]);
  });

  it('retryWithAnExpiredTokenRelaunchesWithoutANewAttempt', async () => {
    window.history.replaceState(null, '', '/courses/c1/scorm/i1?newAttempt=1');
    const calls = server(launchView({ expiresAt: '2000-01-01T00:00:00Z' }));
    render(view({ newAttempt: true, readyTimeoutMs: 30 }));
    await player();
    expect(await screen.findByText('El contenido no se pudo cargar.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    await waitFor(() => expect(calls.filter((c) => c.url === `${BASE}/launch`)).toHaveLength(2));
    expect(calls.filter((c) => c.url === `${BASE}/launch`).map((c) => c.body)).toEqual([{ newAttempt: true }, {}]);
  });

  it('aFailedNewAttemptLaunchStillAsksForItOnRetry', async () => {
    window.history.replaceState(null, '', '/courses/c1/scorm/i1?newAttempt=1');
    let first = true;
    const calls = server(() => {
      if (first) { first = false; return problem(409, { code: 'SCORM_NOT_READY' }); }
      return Response.json(launchView());
    });
    render(view({ newAttempt: true }));
    await userEvent.click(await screen.findByRole('button', { name: 'Reintentar' }));
    await player();
    expect(calls.filter((c) => c.url === `${BASE}/launch`).map((c) => c.body)).toEqual([{ newAttempt: true }, { newAttempt: true }]);
    expect(window.location.search).toBe('');
  });

  it.each([
    ['*', PLAYER_URL],
    ['null', PLAYER_URL],
    ['https://otro.test', PLAYER_URL],
    [CONTENT_ORIGIN, 'javascript:alert(1)'],
  ])('anUntrustedContentOriginIsNotMounted (%s, %s)', async (contentOrigin, playerUrl) => {
    const calls = server(launchView({ contentOrigin, playerUrl }));
    const listen = vi.spyOn(window, 'addEventListener');
    render(view());
    expect(await screen.findByText('El contenido no se pudo cargar.')).toBeInTheDocument();
    expect(screen.queryByTitle(TITLE)).toBeNull();
    expect(listen.mock.calls.filter(([type]) => type === 'message')).toEqual([]);   // sin relevo
    expect(puts(calls)).toEqual([]);
  });

  it('savesEachCommitAndTerminateOfTheAttempt', async () => {
    const calls = server();
    render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 4, changes: { 'cmi.core.lesson_location': 'p3' } });
    fromPlayer(win, { type: 'terminate', scoId: 'n1', seq: 5, changes: { 'cmi.core.session_time': '00:01:00' } });
    await waitFor(() => expect(puts(calls)).toHaveLength(2));
    expect(puts(calls)).toEqual([
      { method: 'PUT', url: commitUrl('n1'), body: { seq: 4, changes: { 'cmi.core.lesson_location': 'p3' }, terminate: false } },
      // Llegó mientras el primero estaba en vuelo: sale al terminar este, con lo no confirmado fusionado y el `seq` más nuevo.
      { method: 'PUT', url: commitUrl('n1'), body: { seq: 5, changes: { 'cmi.core.lesson_location': 'p3', 'cmi.core.session_time': '00:01:00' }, terminate: true } },
    ]);
    await waitFor(() => expect(localStorage.getItem('scorm:a1:n1')).toBeNull());
  });

  it('ignoresCommitsOfAModuleThatIsNotInThePackage', async () => {
    const calls = server();
    render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'otro-paquete', seq: 9, changes: { 'cmi.core.score.raw': '100' } });
    fromPlayer(win, { type: 'commit', scoId: 'g1', seq: 1, changes: { 'cmi.core.score.raw': '100' } });   // un recurso sin seguimiento
    await new Promise((r) => setTimeout(r, 20));
    expect(puts(calls)).toEqual([]);
    expect(Object.keys(localStorage)).toEqual([]);
  });

  it('pendingCopyIsSentBeforeInitOnTheNextVisit', async () => {
    // Visita anterior: la pestaña se cerró con un `suspend_data` de más de 60 KiB (sin `keepalive`); quedó la copia local.
    const big = 'x'.repeat(70_000);
    localStorage.setItem('scorm:a1:n1', JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 4, changes: { 'cmi.suspend_data': big }, terminate: true, at: NOW }));
    const fresh = launchView({ scos: { ...launchView().scos, n1: { seq: 4, status: 'IN_PROGRESS', cmi: { 'cmi.core.entry': 'resume', 'cmi.suspend_data': big } } } });
    const calls = server(fresh);
    render(view());
    const { posted, win } = await player();
    const order = calls.map((c) => `${c.method} ${c.url}`);
    expect(order.indexOf(`PUT ${commitUrl('n1')}`)).toBeGreaterThanOrEqual(0);
    expect(order.indexOf(`PUT ${commitUrl('n1')}`)).toBeLessThan(order.indexOf(`POST ${BASE}/launch`));
    expect(puts(calls)[0]!.body).toEqual({ seq: 4, changes: { 'cmi.suspend_data': big }, terminate: true });
    expect(localStorage.getItem('scorm:a1:n1')).toBeNull();
    fromPlayer(win, { type: 'ready' });
    // El lanzamiento ya trae lo que se acaba de guardar: el módulo retoma con ello.
    expect(sent(posted)[0]).toMatchObject({ type: 'init', sco: { id: 'n1' }, seq: 4, cmi: { 'cmi.suspend_data': big } });
  });

  it('aCopyThatCouldNotBeSentIsMergedIntoTheInitAndSentLater', async () => {
    localStorage.setItem('scorm:a1:n1', JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 5, changes: { 'cmi.core.lesson_location': 'p7' }, terminate: false, at: NOW }));
    let online = false;
    const calls = server(launchView(), (method) => (method === 'PUT' && !online ? Promise.reject(new TypeError('Failed to fetch')) : undefined));
    render(view());
    const { posted, win } = await player();
    expect(localStorage.getItem('scorm:a1:n1')).not.toBeNull();
    fromPlayer(win, { type: 'ready' });
    expect(sent(posted)[0]).toMatchObject({ type: 'init', seq: 5, cmi: { 'cmi.core.lesson_location': 'p7', 'cmi.core.entry': 'resume' } });
    online = true;
    act(() => { window.dispatchEvent(new Event('online')); });
    await waitFor(() => expect(localStorage.getItem('scorm:a1:n1')).toBeNull(), { timeout: 3_000 });
    expect(puts(calls).at(-1)!.body).toEqual({ seq: 5, changes: { 'cmi.core.lesson_location': 'p7' }, terminate: false });
  });

  it('staleCommitReloadsTheModuleWithServerStateAndWarns', async () => {
    const serverCmi = { 'cmi.core.entry': 'resume', 'cmi.core.lesson_location': 'p9', 'cmi.suspend_data': 'de-la-otra-ventana' };
    const calls = server(launchView(), (method) => (method === 'PUT' ? problem(409, { code: 'SCORM_STALE_COMMIT', seq: 8, cmi: serverCmi }) : undefined));
    render(view());
    const { posted, win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 4, changes: { 'cmi.core.lesson_location': 'p3' } });
    expect(await screen.findByText(STALE)).toBeInTheDocument();
    // Se recarga el mismo módulo con el estado del servidor (`init`: la contenedora descarta lo pendiente, que ya perdió).
    expect(sent(posted).at(-1)).toEqual({ type: 'init', version: '1.2', mode: 'NORMAL', sco: { id: 'n1', launchPath: 'intro/index.html' }, cmi: serverCmi, seq: 8 });
    expect(localStorage.getItem('scorm:a1:n1')).toBeNull();
    expect(puts(calls)).toHaveLength(1);
  });

  it('closedAttemptStopsSavingAndSaysWhy', async () => {
    const calls = server(launchView(), (method) => (method === 'PUT' ? problem(409, { code: 'SCORM_NOT_OPEN' }) : undefined));
    render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 4, changes: { a: '1' } });
    expect(await screen.findByText('Esta actividad no está abierta en este momento.')).toBeInTheDocument();
    expect(screen.getByText('Ya no se guarda el avance en esta pantalla.')).toBeInTheDocument();
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 5, changes: { a: '2' } });
    await new Promise((r) => setTimeout(r, 20));
    expect(puts(calls)).toHaveLength(1);
    expect(localStorage.getItem('scorm:a1:n1')).toBeNull();
  });

  it('tocHiddenWithASingleModule', async () => {
    server(singleScoLaunch());
    render(view());
    await player();
    expect(screen.queryByRole('navigation', { name: 'Índice del contenido' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Índice' })).toBeNull();
  });

  it('tocShowsStatusWithText', async () => {
    server();
    render(view());
    const { win } = await player();
    const toc = screen.getByRole('navigation', { name: 'Índice del contenido' });
    const intro = within(toc).getByRole('button', { name: /Introducción/ });
    expect(intro).toHaveTextContent('En curso');
    expect(intro).toHaveAttribute('aria-current', 'true');
    expect(within(toc).getByRole('button', { name: /Evaluación/ })).toHaveTextContent('Sin empezar');
    expect(within(toc).getByText('Unidad 1')).toBeInTheDocument();                                      // carpeta: solo título
    expect(within(toc).getByRole('button', { name: 'Glosario' })).toBeInTheDocument();                  // recurso: sin estado
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 4, changes: { 'cmi.core.lesson_status': 'completed' } });
    await waitFor(() => expect(within(toc).getByRole('button', { name: /Introducción/ })).toHaveTextContent('Completado'));
  });

  it('tocStartsFoldedAboveTheContentOnSmallScreens', async () => {
    matchMedia(true);
    server();
    const { unmount } = render(view());
    const { iframe } = await player();
    const toggle = screen.getByRole('button', { name: 'Índice' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('button', { name: /Introducción/ })).toBeNull();
    const nav = screen.getByRole('navigation', { name: 'Índice del contenido' });
    expect(nav.compareDocumentPosition(iframe) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();       // arriba del contenido
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('button', { name: /Introducción/ })).toBeInTheDocument();
    unmount();

    matchMedia(false);
    render(view());
    await player();
    expect(screen.getByRole('button', { name: 'Índice' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('navigateFlushesThenNavigates', async () => {
    const slow = deferred();
    const calls = server(launchView(), (method) => (method === 'PUT' ? slow.promise.then(() => Response.json({ seq: 4, attemptFinished: false })) : undefined));
    render(view());
    const { posted, win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 4, changes: { 'cmi.core.lesson_location': 'p4' } });
    await userEvent.click(screen.getByRole('button', { name: /Evaluación/ }));
    expect(sent(posted).map((m) => m.type)).toEqual(['init']);   // espera a que se guarde lo pendiente
    expect(puts(calls)).toHaveLength(1);
    await act(async () => { slow.resolve(Response.json({ seq: 4, attemptFinished: false })); });
    await waitFor(() => expect(sent(posted).map((m) => m.type)).toEqual(['init', 'navigate']));
    expect(sent(posted)[1]).toEqual({
      type: 'navigate', version: '1.2', mode: 'NORMAL', sco: { id: 'n2', launchPath: 'quiz/index.html?modo=final' }, seq: 0, cmi: launchView().scos.n2!.cmi,
    });
    expect(screen.getByRole('button', { name: /Evaluación/ })).toHaveAttribute('aria-current', 'true');

    // Volver al primero: con lo que guardó en esta visita (no el CMI viejo del lanzamiento).
    fromPlayer(win, { type: 'terminate', scoId: 'n1', seq: 5, changes: { 'cmi.core.exit': 'suspend', 'cmi.core.session_time': '00:02:00' } });
    await userEvent.click(screen.getByRole('button', { name: /Introducción/ }));
    await waitFor(() => expect(sent(posted)).toHaveLength(3));
    const back = sent(posted)[2]!;
    expect(back).toMatchObject({ type: 'navigate', sco: { id: 'n1' }, seq: 5, cmi: { 'cmi.core.lesson_location': 'p4', 'cmi.core.exit': 'suspend', 'cmi.core.entry': 'resume' } });
    expect(back.cmi).not.toHaveProperty('cmi.core.session_time');   // de solo escritura: no vuelve al módulo
  });

  it.each([
    ['REVIEW', launchView({ mode: 'REVIEW' }), 'Modo revisión: no se guarda el avance'],
    ['PREVIEW', launchView({ mode: 'PREVIEW', attemptId: undefined, attemptNumber: undefined }), 'Vista previa: no se guarda nada'],
  ])('reviewAndPreviewSayNothingIsSaved (%s)', async (_mode, launch, notice) => {
    const calls = server(launch);
    render(view());
    const { posted, win } = await player();
    expect(screen.getByText(notice)).toBeInTheDocument();
    fromPlayer(win, { type: 'ready' });
    expect(sent(posted)[0]).toMatchObject({ type: 'init', mode: launch.mode });
    fromPlayer(win, { type: 'terminate', scoId: 'n1', seq: 4, changes: {} });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 5, changes: { a: '1' } });
    await new Promise((r) => setTimeout(r, 20));
    expect(puts(calls)).toEqual([]);
    expect(Object.keys(localStorage)).toEqual([]);
  });

  it('finishedAttemptClearsLocalCopies', async () => {
    // Una copia que no se pudo enviar (sin red) de un intento que, al lanzar, resulta terminado (se abre en revisión).
    localStorage.setItem('scorm:a1:n1', JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 9, changes: { a: '1' }, terminate: false, at: NOW }));
    localStorage.setItem('scorm:a2:n1', JSON.stringify({ courseId: 'c1', itemId: 'otro', seq: 1, changes: { a: '1' }, terminate: false, at: NOW }));
    server(launchView({ mode: 'REVIEW' }), (method) => (method === 'PUT' ? Promise.reject(new TypeError('Failed to fetch')) : undefined));
    render(view());
    await player();
    await waitFor(() => expect(localStorage.getItem('scorm:a1:n1')).toBeNull());
    expect(localStorage.getItem('scorm:a2:n1')).not.toBeNull();
  });

  it('iframeSandboxIsExact', async () => {
    server();
    render(view());
    const { iframe } = await player();
    expect(iframe.getAttribute('sandbox')).toBe(SANDBOX);
    expect(iframe).toHaveAttribute('title', TITLE);
    expect(iframe.getAttribute('allow')).toContain('fullscreen');
    expect(screen.getByRole('heading', { level: 1, name: TITLE })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Volver al aula' })).toHaveAttribute('href', '/courses/c1/learn?item=i1');
  });

  it('fullscreenButton', async () => {
    const requestFullscreen = vi.fn().mockResolvedValue(undefined);
    (HTMLElement.prototype as { requestFullscreen?: unknown }).requestFullscreen = requestFullscreen;
    server();
    render(view());
    const { iframe } = await player();
    await userEvent.click(await screen.findByRole('button', { name: 'Pantalla completa' }));
    expect(requestFullscreen).toHaveBeenCalledOnce();
    const target = requestFullscreen.mock.contexts[0] as HTMLElement;
    expect(target).not.toBe(iframe);
    expect(target.contains(iframe)).toBe(true);
  });

  it('loadFailureShowsANoticeWithRetry', async () => {
    server();
    render(view({ readyTimeoutMs: 30 }));
    await player();
    expect(await screen.findByText('El contenido no se pudo cargar.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(screen.queryByText('El contenido no se pudo cargar.')).toBeNull();
    const again = await player();           // un iframe nuevo
    fromPlayer(again.win, { type: 'ready' });
    expect(sent(again.posted)[0]).toMatchObject({ type: 'init', sco: { id: 'n1' } });
    expect(screen.queryByText('El contenido no se pudo cargar.')).toBeNull();
  });

  it('aLoadErrorFromTheContainerShowsTheNoticeToo', async () => {
    server();
    render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'error', code: 'load' });
    expect(await screen.findByText('El contenido no se pudo cargar.')).toBeInTheDocument();
  });

  it('aMissingLaunchFileSaysSoInsteadOfABlankPage', async () => {
    server();
    render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'error', code: 'missing' });
    expect(await screen.findByText('Falta el archivo de inicio de este módulo.')).toBeInTheDocument();
    expect(screen.getByText('El paquete no trae el archivo con el que empieza este módulo. Avisa a tu docente.')).toBeInTheDocument();
    expect(screen.queryByText('El contenido no se pudo cargar.')).toBeNull();
  });

  it('theSmallScreenNoticeOnlySuggestsFullscreenWhereItExists', async () => {
    matchMedia(true);
    server();
    const { unmount } = render(view());
    await player();
    expect(screen.getByText(/prueba con el teléfono en horizontal/)).toBeInTheDocument();       // como en iPhone: sin API
    expect(screen.queryByRole('button', { name: 'Pantalla completa' })).toBeNull();
    unmount();
    (HTMLElement.prototype as { requestFullscreen?: unknown }).requestFullscreen = vi.fn();
    render(view());
    await player();
    expect(screen.getByText(/prueba en pantalla completa/)).toBeInTheDocument();
  });

  it('aFailedLaunchSaysWhyAndOffersRetry', async () => {
    server(() => problem(409, { code: 'SCORM_NO_ATTEMPTS_LEFT' }));
    render(view({ newAttempt: true }));
    expect(await screen.findByText('No te quedan intentos en esta actividad.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Volver al aula' })).toBeInTheDocument();
    expect(screen.queryByTitle(TITLE)).toBeNull();
  });

  it('leavingTheActivityKeepsListeningForTheLastCommit', async () => {
    // Al salir por la SPA, React quita el iframe y la contenedora manda su último `commit`/`terminate` en su `pagehide`.
    const calls = server();
    const { unmount } = render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    unmount();
    fromPlayer(win, { type: 'terminate', scoId: 'n1', seq: 4, changes: { 'cmi.core.session_time': '00:05:00' } });
    expect(localStorage.getItem('scorm:a1:n1')).not.toBeNull();   // escrito en el acto, antes de la red
    await waitFor(() => expect(puts(calls)).toHaveLength(1));
    expect(puts(calls)[0]!.body).toEqual({ seq: 4, changes: { 'cmi.core.session_time': '00:05:00' }, terminate: true });
  });

  it('theAulaIsReadAgainOnceTheLateTerminateIsSaved', async () => {
    const late = deferred();
    const calls = server(launchView(), (method) => (method === 'PUT' ? late.promise : undefined));
    const invalidate = vi.spyOn(QueryClient.prototype, 'invalidateQueries');
    const { unmount } = render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    unmount();
    invalidate.mockClear();                                  // la relectura del desmontaje ya pasó, antes del último guardado
    fromPlayer(win, { type: 'terminate', scoId: 'n1', seq: 4, changes: { 'cmi.core.session_time': '00:05:00' } });
    await waitFor(() => expect(puts(calls)).toHaveLength(1));
    expect(invalidate).not.toHaveBeenCalled();
    late.resolve(Response.json({ seq: 4, attemptFinished: true }));
    await waitFor(() => expect(invalidate).toHaveBeenCalledWith({ queryKey: scormKey('c1', 'i1') }));
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['course-progress', 'c1'] });
  });

  it('anEndedSessionAsksToSignInInsteadOfSayingOffline', async () => {
    server(launchView(), (method) => (method === 'PUT' ? problem(401, { code: 'UNAUTHENTICATED' }) : undefined));
    render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 4, changes: { 'cmi.core.lesson_location': 'p3' } });
    expect(await screen.findByText('Tu sesión terminó; vuelve a iniciar sesión para guardar el avance.')).toBeInTheDocument();
    expect(screen.queryByText('Sin conexión: tu avance se guardará cuando vuelva la red.')).toBeNull();
    expect(localStorage.getItem('scorm:a1:n1')).not.toBeNull();   // se conserva para cuando vuelva a entrar
  });

  it('aLostEnrollmentSaysSoAndIsNotRetried', async () => {
    const calls = server(launchView(), (method) => (method === 'PUT' ? problem(403, { code: 'FORBIDDEN' }) : undefined));
    render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 9, changes: { 'cmi.core.lesson_location': 'sin-matricula' } });
    expect(await screen.findByText(/Ya no tienes acceso a esta actividad/)).toBeInTheDocument();
    expect(screen.queryByText('Tu sesión terminó; vuelve a iniciar sesión para guardar el avance.')).toBeNull();
    await new Promise((r) => setTimeout(r, 1_200));                // sin reintento (con 401 o sin red saldría otro a 1 s)
    // Solo los envíos de esta prueba (el autoguardado de la anterior sigue reintentando su 401 durante el margen de escucha).
    const mine = calls.filter((c) => c.method === 'PUT' && (c.body as { seq?: number } | null)?.seq === 9);
    expect(mine).toHaveLength(1);
  });

  it('closingTheTabSendsWhatIsPendingWithKeepalive', async () => {
    const calls = server(launchView(), (method) => (method === 'PUT' ? new Promise<Response>(() => undefined) : undefined));
    render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    fromPlayer(win, { type: 'commit', scoId: 'n1', seq: 4, changes: { 'cmi.suspend_data': 'abc' } });
    const fetchSpy = vi.mocked(globalThis.fetch);
    fetchSpy.mockClear();
    act(() => { window.dispatchEvent(new Event('pagehide')); });
    expect(fetchSpy).toHaveBeenCalledWith(commitUrl('n1'), expect.objectContaining({
      method: 'PUT', keepalive: true, body: JSON.stringify({ seq: 4, changes: { 'cmi.suspend_data': 'abc' }, terminate: false }),
    }));
    expect(puts(calls).length).toBeGreaterThan(0);
  });

  it('aNewerTabOfTheSameAttemptTurnsThisOneReadOnly', async () => {
    const calls = server();
    render(view());
    const first = await player();
    fromPlayer(first.win, { type: 'ready' });
    render(view());                                         // otra pestaña (otra instancia) abre el mismo intento
    expect(await screen.findByText('Este contenido se abrió en otra ventana; aquí ya no se guarda el avance.')).toBeInTheDocument();
    fromPlayer(first.win, { type: 'commit', scoId: 'n1', seq: 4, changes: { a: '1' } });
    await new Promise((r) => setTimeout(r, 20));
    expect(puts(calls)).toEqual([]);
    expect(screen.getAllByText('Este contenido se abrió en otra ventana; aquí ya no se guarda el avance.')).toHaveLength(1);   // la nueva no
  });

  it('axe', async () => {
    server();
    const { container } = render(view());
    const { win } = await player();
    fromPlayer(win, { type: 'ready' });
    await expectNoA11yViolations(container, { iframes: false });
  });
});
