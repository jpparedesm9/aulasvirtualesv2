import { ApiError } from '@/lib/api/problem';
import {
  clearAllQuizStorage, clearAttemptStorage, createAutosave, pruneQuizStorage, QUIZ_STORAGE_MAX_AGE_MS, type AutosaveEvent, type AutosaveStorage,
  type EnumerableStorage,
} from './autosave';
import type { AnswerInput, QuizResponse } from './types';

const chosen = (...optionIds: string[]): QuizResponse => ({ type: 'chosen', optionIds });

function memoryStorage(initial: Record<string, string> = {}): AutosaveStorage & EnumerableStorage & { data: Map<string, string> } {
  const data = new Map(Object.entries(initial));
  return {
    data,
    getItem: (k) => data.get(k) ?? null,
    setItem: (k, v) => { data.set(k, v); },
    removeItem: (k) => { data.delete(k); },
    key: (i) => [...data.keys()][i] ?? null,
    get length() { return data.size; },
  };
}
/** Una entrada como la escribe el autoguardado (con su hora). */
const entry = (value: Record<string, unknown>, at = Date.now()) => JSON.stringify({ ...value, at });

const conflict = (status: number, code: string, extra: Record<string, unknown> = {}) =>
  new ApiError(status, code, '', {}, { status, code, ...extra } as never);
const offline = () => new TypeError('Failed to fetch');

/** `send` simulado: cada llamada se resuelve con lo que diga `reply` (por defecto, 204). */
function sender(reply: (position: number, body: AnswerInput, n: number) => Promise<unknown> = () => Promise.resolve()) {
  const calls: Array<{ position: number; body: AnswerInput }> = [];
  const send = vi.fn((position: number, body: AnswerInput) => {
    calls.push({ position, body });
    return reply(position, body, calls.length);
  });
  return { send, calls };
}

function setup(opts: { seqs?: Record<number, number>; storage?: ReturnType<typeof memoryStorage>; reply?: Parameters<typeof sender>[0] } = {}) {
  const storage = opts.storage ?? memoryStorage();
  const { send, calls } = sender(opts.reply);
  const events: AutosaveEvent[] = [];
  const autosave = createAutosave({ attemptId: 'at1', send, storage, seqs: opts.seqs ?? { 1: 3, 2: 0 } });
  autosave.on((e) => events.push(e));
  return { autosave, send, calls, storage, events };
}

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

describe('createAutosave', () => {
  it('espera 800 ms por pregunta: los cambios seguidos se mandan una sola vez, con el último valor', async () => {
    const { autosave, calls } = setup();
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(500);
    autosave.change(1, chosen('b'));
    autosave.change(2, { type: 'text', value: 'hola' });
    await vi.advanceTimersByTimeAsync(799);
    expect(calls).toEqual([]);
    await vi.advanceTimersByTimeAsync(1);
    expect(calls).toEqual([{ position: 1, body: { response: chosen('b'), seq: 4 } }, { position: 2, body: { response: { type: 'text', value: 'hola' }, seq: 1 } }]);
  });

  it('incrementa el seq de cada pregunta en cada envío y avisa «guardado»', async () => {
    const { autosave, calls, events } = setup();
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(800);
    autosave.change(1, null);
    await vi.advanceTimersByTimeAsync(800);
    expect(calls.map((c) => c.body)).toEqual([{ response: chosen('a'), seq: 4 }, { response: null, seq: 5 }]);
    expect(events.filter((e) => e.type === 'status').map((e) => (e as { status: string }).status)).toEqual(['pending', 'saving', 'saved', 'pending', 'saving', 'saved']);
    expect(autosave.pending()).toEqual([]);
  });

  it('un cambio durante un envío espera a que termine y sale con el seq siguiente', async () => {
    let release!: () => void;
    const { autosave, calls } = setup({ reply: (_p, _b, n) => (n === 1 ? new Promise<void>((r) => { release = r; }) : Promise.resolve()) });
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(800);
    autosave.change(1, chosen('b'));
    await vi.advanceTimersByTimeAsync(800);
    expect(calls).toHaveLength(1);
    release();
    await vi.advanceTimersByTimeAsync(0);
    expect(calls.map((c) => c.body.seq)).toEqual([4, 5]);
    expect(calls[1]!.body.response).toEqual(chosen('b'));
  });

  it('sin red: guarda lo no confirmado en localStorage, reintenta con espera creciente y lo borra al confirmarse', async () => {
    let online = false;
    const { autosave, calls, storage, events } = setup({ reply: () => (online ? Promise.resolve() : Promise.reject(offline())) });
    autosave.change(1, chosen('a'));
    expect(JSON.parse(storage.data.get('quiz:at1:1')!)).toMatchObject({ response: chosen('a') });
    await vi.advanceTimersByTimeAsync(800);
    expect(calls).toHaveLength(1);
    expect(events.at(-1)).toEqual({ type: 'status', position: 1, status: 'unsaved' });
    expect(JSON.parse(storage.data.get('quiz:at1:1')!)).toMatchObject({ response: chosen('a'), seq: 4 });
    await vi.advanceTimersByTimeAsync(1000);
    expect(calls).toHaveLength(2);
    await vi.advanceTimersByTimeAsync(1999);
    expect(calls).toHaveLength(2);
    await vi.advanceTimersByTimeAsync(1);
    expect(calls).toHaveLength(3);
    // Al volver la conexión no espera al próximo reintento.
    online = true;
    autosave.retryNow();
    await vi.advanceTimersByTimeAsync(0);
    expect(calls).toHaveLength(4);
    expect(calls.at(-1)!.body.response).toEqual(chosen('a'));
    // Cada reintento repite el mismo envío con el mismo seq: no lo sube.
    expect(calls.map((c) => c.body.seq)).toEqual([4, 4, 4, 4]);
    expect(storage.data.has('quiz:at1:1')).toBe(false);
    expect(events.at(-1)).toEqual({ type: 'status', position: 1, status: 'saved' });
    expect(autosave.pending()).toEqual([]);
  });

  it('al recargar, recupera (y con retryNow reenvía) lo que quedó en localStorage si el servidor no lo tiene y descarta lo que ya superó', async () => {
    const storage = memoryStorage({
      'quiz:at1:1': entry({ response: chosen('b'), seq: 4 }),
      'quiz:at1:2': entry({ response: { type: 'text', value: 'viejo' }, seq: 2 }),
      'quiz:otro:1': entry({ response: chosen('z') }),
    });
    const { autosave, calls } = setup({ storage, seqs: { 1: 3, 2: 2 } });
    expect(autosave.restore()).toEqual({ 1: chosen('b') });
    expect(storage.data.has('quiz:at1:2')).toBe(false);
    expect(storage.data.has('quiz:otro:1')).toBe(true);
    await vi.advanceTimersByTimeAsync(0);
    expect(calls).toEqual([]);
    autosave.retryNow();
    await vi.advanceTimersByTimeAsync(0);
    expect(calls).toEqual([{ position: 1, body: { response: chosen('b'), seq: 4 } }]);
  });

  it('conflicto (otra pestaña guardó un seq mayor): adopta la respuesta del servidor, avisa y sigue desde su seq', async () => {
    const { autosave, calls, storage, events } = setup({
      reply: (_p, _b, n) => (n === 1 ? Promise.reject(conflict(409, 'QUIZ_STALE_ANSWER', { response: chosen('c'), seq: 9 })) : Promise.resolve()),
    });
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(800);
    expect(events).toContainEqual({ type: 'conflict', position: 1, response: chosen('c'), seq: 9 });
    expect(storage.data.has('quiz:at1:1')).toBe(false);
    autosave.change(1, chosen('d'));
    await vi.advanceTimersByTimeAsync(800);
    expect(calls.at(-1)!.body).toEqual({ response: chosen('d'), seq: 10 });
  });

  it('un 409 de seq viejo con la misma respuesta (el envío ya había llegado) cuenta como guardado, sin conflicto', async () => {
    const { autosave, events } = setup({ reply: () => Promise.reject(conflict(409, 'QUIZ_STALE_ANSWER', { response: chosen('a'), seq: 4 })) });
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(800);
    expect(events.some((e) => e.type === 'conflict')).toBe(false);
    expect(events.at(-1)).toEqual({ type: 'status', position: 1, status: 'saved' });
  });

  it.each(['QUIZ_ATTEMPT_CLOSED', 'COURSE_READ_ONLY'])('%s: vacía la cola (y localStorage), avisa «closed» y no manda nada más', async (code) => {
    let online = false;
    const { autosave, calls, storage, events } = setup({
      reply: () => (online ? Promise.reject(conflict(409, code)) : Promise.reject(offline())),
    });
    autosave.change(1, chosen('a'));
    autosave.change(2, { type: 'text', value: 'x' });
    await vi.advanceTimersByTimeAsync(800);
    expect(storage.data.size).toBe(2);
    online = true;
    autosave.retryNow();
    await vi.advanceTimersByTimeAsync(0);
    expect(events.filter((e) => e.type === 'closed')).toEqual([{ type: 'closed', code }]);
    expect(storage.data.size).toBe(0);
    expect(autosave.pending()).toEqual([]);
    const sent = calls.length;
    autosave.change(1, chosen('b'));
    autosave.retryNow();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(calls).toHaveLength(sent);
    expect(storage.data.size).toBe(0);
  });

  it('flush manda ya lo que esperaba y se resuelve cuando todo terminó', async () => {
    const { autosave, calls } = setup();
    autosave.change(1, chosen('a'));
    await autosave.flush();
    expect(calls).toHaveLength(1);
    expect(autosave.pending()).toEqual([]);
  });

  it('un cambio después de un envío fallido sale con el seq siguiente (el reintento viejo nunca le gana)', async () => {
    let online = false;
    const { autosave, calls } = setup({ reply: () => (online ? Promise.resolve() : Promise.reject(offline())) });
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(800);
    await vi.advanceTimersByTimeAsync(1000);
    online = true;
    autosave.change(1, chosen('b'));
    await vi.advanceTimersByTimeAsync(800);
    expect(calls.map((c) => [c.body.response, c.body.seq])).toEqual([[chosen('a'), 4], [chosen('a'), 4], [chosen('b'), 5]]);
    await vi.advanceTimersByTimeAsync(60_000);
    expect(calls).toHaveLength(3);
  });

  it('dispose: deja de reintentar (también lo que estaba en vuelo) y conserva lo no confirmado para la próxima instancia', async () => {
    let fail!: (e: unknown) => void;
    const storage = memoryStorage();
    const { autosave, calls } = setup({ storage, reply: (_p, _b, n) => (n === 1 ? new Promise((_r, rej) => { fail = rej; }) : Promise.reject(offline())) });
    autosave.change(1, chosen('a'));
    autosave.change(2, { type: 'text', value: 'x' });
    await vi.advanceTimersByTimeAsync(800);
    expect(calls).toHaveLength(2);
    autosave.dispose();
    fail(offline());
    await vi.advanceTimersByTimeAsync(60_000);
    expect(calls).toHaveLength(2);
    autosave.change(1, chosen('z'));
    autosave.retryNow();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(calls).toHaveLength(2);
    expect(JSON.parse(storage.data.get('quiz:at1:1')!)).toMatchObject({ response: chosen('a'), seq: 4 });
    // La pantalla siguiente lo recupera y lo manda ella (con su seq; el servidor sigue en 3).
    const next = setup({ storage, seqs: { 1: 3, 2: 0 } });
    expect(next.autosave.restore()).toEqual({ 1: chosen('a'), 2: { type: 'text', value: 'x' } });
    next.autosave.retryNow();
    await vi.advanceTimersByTimeAsync(0);
    expect(next.calls.map((c) => [c.position, c.body.seq])).toEqual([[1, 4], [2, 1]]);
  });

  it.each([401, 403])('%i (sesión caída): conserva la respuesta en el navegador, avisa «auth» y la manda al volver a entrar', async (status) => {
    let signedIn = false;
    const { autosave, calls, storage, events } = setup({ reply: () => (signedIn ? Promise.resolve() : Promise.reject(conflict(status, status === 401 ? 'UNAUTHORIZED' : 'FORBIDDEN'))) });
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(800);
    expect(events.at(-1)).toEqual({ type: 'status', position: 1, status: 'auth' });
    expect(JSON.parse(storage.data.get('quiz:at1:1')!)).toMatchObject({ response: chosen('a'), seq: 4 });
    expect(autosave.pending()).toEqual([1]);
    signedIn = true;
    await vi.advanceTimersByTimeAsync(1000);
    expect(calls.map((c) => c.body.seq)).toEqual([4, 4]);
    expect(storage.data.size).toBe(0);
    expect(events.at(-1)).toEqual({ type: 'status', position: 1, status: 'saved' });
  });

  it('404 u otro rechazo: avisa «error», no reintenta solo y conserva la única copia (sale con retryNow)', async () => {
    let found = false;
    const { autosave, calls, storage, events } = setup({ reply: () => (found ? Promise.resolve() : Promise.reject(conflict(404, 'NOT_FOUND'))) });
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(800);
    expect(events.at(-1)).toEqual({ type: 'status', position: 1, status: 'error' });
    await vi.advanceTimersByTimeAsync(60_000);
    expect(calls).toHaveLength(1);
    expect(storage.data.has('quiz:at1:1')).toBe(true);
    found = true;
    autosave.retryNow();
    await vi.advanceTimersByTimeAsync(0);
    expect(calls.map((c) => c.body.seq)).toEqual([4, 4]);
    expect(storage.data.size).toBe(0);
  });

  it('un 422 (respuesta inválida) se avisa, se descarta y no se reintenta', async () => {
    const { autosave, calls, storage, events } = setup({ reply: () => Promise.reject(conflict(422, 'VALIDATION')) });
    autosave.change(1, chosen('a'));
    await vi.advanceTimersByTimeAsync(800);
    expect(events.at(-1)).toMatchObject({ type: 'status', position: 1, status: 'error' });
    await vi.advanceTimersByTimeAsync(60_000);
    expect(calls).toHaveLength(1);
    expect(storage.data.size).toBe(0);
  });
});

describe('lo que queda en el navegador (privacidad en equipos compartidos)', () => {
  it('cada entrada lleva la hora en que se escribió', () => {
    const { autosave, storage } = setup();
    autosave.change(1, chosen('a'));
    expect(JSON.parse(storage.data.get('quiz:at1:1')!)).toEqual({ response: chosen('a'), at: Date.now() });
  });

  it('restore() ignora y borra lo de más de 24 h y lo que no tiene hora; recupera lo reciente', () => {
    const now = Date.now();
    const storage = memoryStorage({
      'quiz:at1:1': entry({ response: chosen('b'), seq: 4 }, now - QUIZ_STORAGE_MAX_AGE_MS - 1),
      'quiz:at1:2': JSON.stringify({ response: chosen('x'), seq: 1 }),
      'quiz:at1:3': entry({ response: chosen('c'), seq: 1 }, now - QUIZ_STORAGE_MAX_AGE_MS + 60_000),
    });
    const { autosave } = setup({ storage, seqs: { 1: 3, 2: 0, 3: 0 } });
    expect(autosave.restore()).toEqual({ 3: chosen('c') });
    expect(storage.data.has('quiz:at1:1')).toBe(false);
    expect(storage.data.has('quiz:at1:2')).toBe(false);
    expect(storage.data.has('quiz:at1:3')).toBe(true);
  });

  it('pruneQuizStorage borra las entradas viejas, sin hora o ilegibles de todos los intentos y deja las recientes y las ajenas', () => {
    const now = Date.now();
    const storage = memoryStorage({
      'quiz:a:1': entry({ response: null }, now - QUIZ_STORAGE_MAX_AGE_MS - 1),
      'quiz:b:2': entry({ response: null }, now - 1000),
      'quiz:c:1': JSON.stringify({ response: null }),
      'quiz:d:1': '{no',
      'nav-open': '{}',
    });
    pruneQuizStorage(storage, now);
    expect([...storage.data.keys()].sort()).toEqual(['nav-open', 'quiz:b:2']);
  });

  it('clearAttemptStorage borra solo las del intento; clearAllQuizStorage, todas las de cuestionarios', () => {
    const storage = memoryStorage({ 'quiz:at1:1': entry({ response: null }), 'quiz:at1:12': entry({ response: null }), 'quiz:at10:1': entry({ response: null }), other: 'x' });
    clearAttemptStorage(storage, 'at1');
    expect([...storage.data.keys()].sort()).toEqual(['other', 'quiz:at10:1']);
    clearAllQuizStorage(storage);
    expect([...storage.data.keys()]).toEqual(['other']);
    expect(() => clearAllQuizStorage(null)).not.toThrow();
  });
});
