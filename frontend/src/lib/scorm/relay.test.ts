import { createRelay, isToAula } from './relay';
import type { ToAula, ToPlayer } from './protocol';

const ORIGIN = 'https://contenido.test';

/** Un `iframe` de jsdom: su `contentWindow` es la ventana de la contenedora (`event.source`). */
function frameWindow(): Window {
  const iframe = document.createElement('iframe');
  document.body.appendChild(iframe);
  return iframe.contentWindow!;
}

function post(data: unknown, { origin = ORIGIN, source }: { origin?: string; source: Window | null }) {
  window.dispatchEvent(new MessageEvent('message', { data, origin, source }));
}

const init: ToPlayer = { type: 'init', version: '1.2', mode: 'NORMAL', sco: { id: 's1', launchPath: 'index.html' }, cmi: {}, seq: 0 };

afterEach(() => { document.body.innerHTML = ''; });

describe('createRelay', () => {
  it('ignoresMessagesNotFromThePlayerWindowOrOrigin', () => {
    const player = frameWindow();
    const other = frameWindow();
    const onMessage = vi.fn();
    const relay = createRelay({ win: window, frame: () => player, contentOrigin: ORIGIN, onMessage });
    const commit: ToAula = { type: 'commit', scoId: 's1', seq: 1, changes: { 'cmi.core.lesson_status': 'completed' } };
    post(commit, { origin: 'https://otro.test', source: player });     // otro origen, misma ventana
    post(commit, { source: other });                                 // mismo origen, otra ventana (otro iframe)
    post(commit, { source: window });                                // la propia página
    post(commit, { source: null });
    expect(onMessage).not.toHaveBeenCalled();
    post(commit, { source: player });
    expect(onMessage).toHaveBeenCalledExactlyOnceWith(commit);
    relay.dispose();
    post(commit, { source: player });
    expect(onMessage).toHaveBeenCalledOnce();
  });

  it('ignoresEverythingWithoutAFrame', () => {
    const onMessage = vi.fn();
    createRelay({ win: window, frame: () => null, contentOrigin: ORIGIN, onMessage }).send(init);
    post({ type: 'ready' }, { source: null });
    expect(onMessage).not.toHaveBeenCalled();
  });

  it('postsToTheContentOriginOnly', () => {
    const player = frameWindow();
    const spy = vi.spyOn(player, 'postMessage').mockImplementation(() => undefined);
    const relay = createRelay({ win: window, frame: () => player, contentOrigin: ORIGIN, onMessage: vi.fn() });
    relay.send(init);
    expect(spy).toHaveBeenCalledExactlyOnceWith(init, ORIGIN);
  });

  it('dropsMalformedMessages', () => {
    const player = frameWindow();
    const onMessage = vi.fn();
    createRelay({ win: window, frame: () => player, contentOrigin: ORIGIN, onMessage });
    const bad: unknown[] = [
      null, 'ready', 42, [], {}, { type: 'hola' },
      { type: 'commit', scoId: 's1', seq: 1 },                                  // sin cambios
      { type: 'commit', scoId: 1, seq: 1, changes: {} },                        // scoId no es texto
      { type: 'commit', scoId: 's1', seq: 0, changes: {} },                     // seq < 1
      { type: 'commit', scoId: 's1', seq: 1.5, changes: {} },
      { type: 'commit', scoId: 's1', seq: '2', changes: {} },
      { type: 'terminate', scoId: 's1', seq: 2, changes: { a: 1 } },            // valor no es texto
      { type: 'terminate', scoId: 's1', seq: 2, changes: ['a'] },
      { type: 'error', code: 'boom' },
    ];
    for (const data of bad) post(data, { source: player });
    expect(onMessage).not.toHaveBeenCalled();
    for (const data of bad) expect(isToAula(data)).toBe(false);
    for (const ok of [{ type: 'ready' }, { type: 'error', code: 'load' }, { type: 'error', code: 'missing' }, { type: 'terminate', scoId: 's1', seq: 3, changes: {} }]) post(ok, { source: player });
    expect(onMessage).toHaveBeenCalledTimes(4);
  });
});
