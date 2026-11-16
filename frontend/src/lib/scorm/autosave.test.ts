import { ApiError } from '@/lib/api/problem';
import type { Problem } from '@/lib/tenant/types';
import { createScormAutosave, KEEPALIVE_MAX_BYTES, sendStoredScormCopies, type CommitBody, type ScormAutosaveEvent } from './autosave';

const NOW = Date.parse('2030-05-10T12:00:00Z');
const URL_BASE = '/bff/tenant/courses/c1/scorm/i1/attempts/a1/scos';
const offline = () => new TypeError('Failed to fetch');
const conflict = (code: string, problem: Record<string, unknown> = {}) => new ApiError(409, code, '', {}, { code, status: 409, ...problem } as unknown as Problem);
const stored = (scoId = 's1', attemptId = 'a1') => JSON.parse(localStorage.getItem(`scorm:${attemptId}:${scoId}`) ?? 'null');

/** Una promesa que se resuelve o rechaza desde la prueba. */
function deferred<T = unknown>() {
  let resolve!: (v: T) => void;
  let reject!: (e: unknown) => void;
  const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

function setup(send: (scoId: string, body: CommitBody) => Promise<unknown>, over: { seqs?: Record<string, number> } = {}) {
  const events: ScormAutosaveEvent[] = [];
  const autosave = createScormAutosave({ attemptId: 'a1', courseId: 'c1', itemId: 'i1', send, storage: localStorage, keepalive: URL_BASE, now: () => NOW, ...over });
  autosave.on((e) => events.push(e));
  return { autosave, events };
}

beforeEach(() => localStorage.clear());
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

describe('createScormAutosave', () => {
  it('queuesInLocalStorageBeforeSending', async () => {
    const seen: unknown[] = [];
    const send = vi.fn(async () => { seen.push(stored()); return { seq: 1, attemptFinished: false }; });
    const { autosave } = setup(send);
    autosave.commit('s1', 1, { 'cmi.core.lesson_location': 'p3' }, false);
    // Escrita en el acto, antes de cualquier red: así sobrevive a quitar el iframe o a cerrar la pestaña.
    expect(stored()).toEqual({ courseId: 'c1', itemId: 'i1', seq: 1, changes: { 'cmi.core.lesson_location': 'p3' }, terminate: false, at: NOW });
    await autosave.flushPending();
    expect(send).toHaveBeenCalledExactlyOnceWith('s1', { seq: 1, changes: { 'cmi.core.lesson_location': 'p3' }, terminate: false });
    expect(seen).toEqual([{ courseId: 'c1', itemId: 'i1', seq: 1, changes: { 'cmi.core.lesson_location': 'p3' }, terminate: false, at: NOW }]);
  });

  it('clearsOnSuccess', async () => {
    const { autosave, events } = setup(vi.fn().mockResolvedValue({ seq: 1, attemptFinished: false }));
    autosave.commit('s1', 1, { 'cmi.suspend_data': 'abc' }, true);
    await autosave.flushPending();
    expect(stored()).toBeNull();
    expect(events).toContainEqual({ type: 'status', scoId: 's1', status: 'saved' });
  });

  it('aSuccessDoesNotDeleteANewerCopyWrittenByAnotherInstanceOfTheAttempt', async () => {
    // Salir y volver a entrar durante el margen de escucha: dos instancias del mismo intento comparten `scorm:a1:s1`.
    const oldSend = deferred();
    const old = setup(vi.fn(() => oldSend.promise)).autosave;
    old.commit('s1', 4, { a: 'vieja' }, true);
    const fresh = setup(vi.fn(() => new Promise(() => undefined)), { seqs: { s1: 4 } }).autosave;
    fresh.commit('s1', 5, { a: 'nueva' }, false);
    expect(stored()).toMatchObject({ seq: 5 });
    oldSend.resolve({});
    await old.flushPending();
    expect(stored(), 'la copia de la nueva sigue').toMatchObject({ seq: 5, changes: { a: 'nueva' } });
  });

  it('aStaleRejectionDoesNotDeleteANewerCopyEither', async () => {
    const oldSend = deferred();
    const old = setup(vi.fn(() => oldSend.promise)).autosave;
    old.commit('s1', 4, { a: 'vieja' }, false);
    setup(vi.fn(() => new Promise(() => undefined)), { seqs: { s1: 4 } }).autosave.commit('s1', 6, { a: 'nueva' }, false);
    oldSend.reject(conflict('SCORM_STALE_COMMIT', { seq: 5, cmi: {} }));
    await old.flushPending();
    expect(stored()).toMatchObject({ seq: 6, changes: { a: 'nueva' } });
  });

  it('aStaleRejectionDeletesTheCopyOfWhatArrivedDuringTheSend', async () => {
    // 3 en vuelo; llega 4 (su copia pisa la de 3) y el servidor responde 409 con 4 (otra ventana ganó con el mismo `seq`): la copia de 4
    // de esta instancia también es vieja; si sobreviviera, se reenviaría en la próxima visita.
    const first = deferred();
    const send = vi.fn().mockReturnValueOnce(first.promise).mockResolvedValue({});
    const { autosave, events } = setup(send);
    autosave.commit('s1', 3, { a: '3' }, false);
    autosave.commit('s1', 4, { a: '4' }, false);
    expect(stored()).toMatchObject({ seq: 4 });
    first.reject(conflict('SCORM_STALE_COMMIT', { seq: 4, cmi: { a: 'otra' } }));
    await autosave.flushPending();
    expect(events).toContainEqual({ type: 'stale', scoId: 's1', seq: 4, cmi: { a: 'otra' } });
    expect(stored()).toBeNull();
    expect(send).toHaveBeenCalledTimes(1);
  });

  it('aForbiddenSaveIsNotRetriedNorReportedAsAnEndedSession', async () => {
    vi.useFakeTimers();
    const send = vi.fn().mockRejectedValue(new ApiError(403, 'FORBIDDEN', '', {}, undefined));
    const { autosave, events } = setup(send);
    autosave.commit('s1', 1, { a: '1' }, false);
    await vi.advanceTimersByTimeAsync(0);
    expect(events).toContainEqual({ type: 'status', scoId: 's1', status: 'forbidden' });
    expect(events).not.toContainEqual({ type: 'status', scoId: 's1', status: 'expired' });
    await vi.advanceTimersByTimeAsync(60_000);
    expect(send).toHaveBeenCalledTimes(1);
    expect(stored()).toMatchObject({ seq: 1 });   // la copia queda para la próxima visita
  });

  it('aSessionThatEndedIsNotReportedAsOffline', async () => {
    vi.useFakeTimers();
    const send = vi.fn().mockRejectedValueOnce(new ApiError(401, 'UNAUTHENTICATED', '', {}, undefined)).mockResolvedValue({});
    const { autosave, events } = setup(send);
    autosave.commit('s1', 1, { a: '1' }, false);
    await vi.advanceTimersByTimeAsync(0);
    expect(events).toContainEqual({ type: 'status', scoId: 's1', status: 'expired' });
    expect(events).not.toContainEqual({ type: 'status', scoId: 's1', status: 'unsaved' });
    expect(stored()).toMatchObject({ seq: 1 });                // se conserva y se reintenta
    await vi.advanceTimersByTimeAsync(1_000);
    expect(send).toHaveBeenCalledTimes(2);
    expect(stored()).toBeNull();
  });

  it('ignoresARepeatedOrOlderSeq', async () => {
    const send = vi.fn().mockResolvedValue({});
    const { autosave } = setup(send, { seqs: { s1: 4 } });
    autosave.commit('s1', 4, { a: '1' }, false);   // el servidor ya tiene 4
    autosave.commit('s1', 5, { a: '2' }, false);
    autosave.commit('s1', 5, { a: '2' }, false);   // el mismo mensaje dos veces: un solo envío
    await autosave.flushPending();
    expect(send).toHaveBeenCalledExactlyOnceWith('s1', { seq: 5, changes: { a: '2' }, terminate: false });
  });

  it('retriesWhenOffline', async () => {
    vi.useFakeTimers();
    const send = vi.fn().mockRejectedValueOnce(offline()).mockRejectedValueOnce(offline()).mockResolvedValue({});
    const { autosave, events } = setup(send);
    autosave.commit('s1', 1, { a: '1' }, false);
    await vi.advanceTimersByTimeAsync(0);
    expect(send).toHaveBeenCalledTimes(1);
    expect(stored()).toMatchObject({ seq: 1, changes: { a: '1' } });
    expect(events).toContainEqual({ type: 'status', scoId: 's1', status: 'unsaved' });
    await vi.advanceTimersByTimeAsync(1_000);   // espera creciente: 1 s…
    expect(send).toHaveBeenCalledTimes(2);
    expect(stored()).not.toBeNull();
    autosave.retryNow();                        // …o ya, al volver la red
    await vi.advanceTimersByTimeAsync(0);
    expect(send).toHaveBeenCalledTimes(3);
    expect(send).toHaveBeenLastCalledWith('s1', { seq: 1, changes: { a: '1' }, terminate: false });
    expect(stored()).toBeNull();
    await vi.advanceTimersByTimeAsync(60_000);
    expect(send).toHaveBeenCalledTimes(3);      // nada más que reintentar
  });

  it('mergesChangesOfConsecutiveCommitsWhileOffline', async () => {
    vi.useFakeTimers();
    const first = deferred();
    const send = vi.fn().mockReturnValueOnce(first.promise).mockResolvedValue({});
    const { autosave } = setup(send);
    autosave.commit('s1', 1, { a: '1', b: 'x' }, false);
    autosave.commit('s1', 2, { b: '2' }, false);
    autosave.commit('s1', 3, { c: '3' }, true);
    expect(stored()).toEqual({ courseId: 'c1', itemId: 'i1', seq: 3, changes: { a: '1', b: '2', c: '3' }, terminate: true, at: NOW });
    expect(send).toHaveBeenCalledTimes(1);      // nunca dos envíos en vuelo del mismo módulo
    first.reject(offline());
    await vi.advanceTimersByTimeAsync(1_000);
    expect(send).toHaveBeenCalledTimes(2);
    expect(send).toHaveBeenLastCalledWith('s1', { seq: 3, changes: { a: '1', b: '2', c: '3' }, terminate: true });
    expect(stored()).toBeNull();
  });

  it('aCommitDuringASendGoesOutWhenItEnds', async () => {
    const first = deferred();
    const send = vi.fn().mockReturnValueOnce(first.promise).mockResolvedValue({});
    const { autosave } = setup(send);
    autosave.commit('s1', 1, { a: '1' }, false);
    autosave.commit('s1', 2, { b: '2' }, false);
    first.resolve({});
    await autosave.flushPending();
    expect(send).toHaveBeenCalledTimes(2);
    expect(send).toHaveBeenLastCalledWith('s1', { seq: 2, changes: { a: '1', b: '2' }, terminate: false });
    expect(stored()).toBeNull();
  });

  it('staleCommitEmitsStaleWithServerState', async () => {
    const cmi = { 'cmi.core.lesson_location': 'p9', 'cmi.core.entry': 'resume' };
    const send = vi.fn().mockRejectedValueOnce(conflict('SCORM_STALE_COMMIT', { seq: 7, cmi })).mockResolvedValue({});
    const { autosave, events } = setup(send);
    autosave.commit('s1', 3, { 'cmi.core.lesson_location': 'p2' }, false);
    await autosave.flushPending();
    expect(events).toContainEqual({ type: 'stale', scoId: 's1', seq: 7, cmi });
    expect(stored()).toBeNull();                 // gana el servidor: la copia se descarta
    autosave.commit('s1', 7, { x: '1' }, false); // el módulo recargado sigue desde 7: el siguiente es 8
    autosave.commit('s1', 8, { x: '2' }, false);
    await autosave.flushPending();
    expect(send).toHaveBeenCalledTimes(2);
    expect(send).toHaveBeenLastCalledWith('s1', { seq: 8, changes: { x: '2' }, terminate: false });
  });

  it.each(['SCORM_NOT_OPEN', 'COURSE_READ_ONLY', 'SCORM_ATTEMPT_FINISHED'])('closedCodesClearTheQueue (%s)', async (code) => {
    vi.useFakeTimers();
    const send = vi.fn().mockRejectedValueOnce(offline()).mockRejectedValueOnce(conflict(code)).mockResolvedValue({});
    const { autosave, events } = setup(send);
    autosave.commit('s1', 1, { a: '1' }, false);
    await vi.advanceTimersByTimeAsync(0);
    autosave.commit('s2', 1, { b: '1' }, false);
    await vi.advanceTimersByTimeAsync(0);
    expect(events).toContainEqual({ type: 'closed', code });
    expect(stored('s1')).toBeNull();
    expect(stored('s2')).toBeNull();
    autosave.commit('s1', 2, { a: '2' }, false);
    await vi.advanceTimersByTimeAsync(60_000);
    expect(send).toHaveBeenCalledTimes(2);       // ni reintento de s1 ni el commit posterior
    expect(stored('s1')).toBeNull();
    expect(events.filter((e) => e.type === 'closed')).toHaveLength(1);
  });

  it('largeBodySkipsKeepaliveAndKeepsTheLocalCopy', () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 200 }));
    const body = (filler: string) => JSON.stringify({ seq: 1, changes: { 'cmi.suspend_data': filler }, terminate: false });
    const empty = new Blob([body('')]).size;
    // Con «ñ» (2 bytes en UTF-8) el límite se mide en bytes, no en caracteres.
    const fits = 'ñ'.repeat(10) + 'x'.repeat(KEEPALIVE_MAX_BYTES - empty - 20);
    const tooBig = fits + 'x';
    expect(KEEPALIVE_MAX_BYTES).toBe(61_440);
    expect(new Blob([body(fits)]).size).toBe(61_440);
    expect(new Blob([body(tooBig)]).size).toBe(61_441);

    const never = () => new Promise<never>(() => undefined);
    const big = setup(vi.fn(never)).autosave;
    big.commit('s1', 1, { 'cmi.suspend_data': tooBig }, false);
    big.pagehide();
    expect(fetchSpy).not.toHaveBeenCalled();
    expect(stored()).toMatchObject({ seq: 1, changes: { 'cmi.suspend_data': tooBig } });   // se reenvía en la próxima visita

    localStorage.clear();
    const small = setup(vi.fn(never)).autosave;
    small.commit('s1', 1, { 'cmi.suspend_data': fits }, false);
    small.pagehide();
    expect(fetchSpy).toHaveBeenCalledExactlyOnceWith(`${URL_BASE}/s1`, expect.objectContaining({
      method: 'PUT', keepalive: true, credentials: 'same-origin', body: body(fits),
    }));
    expect((fetchSpy.mock.calls[0]![1]!.headers as Record<string, string>)['content-type']).toBe('application/json');
    expect(stored()).not.toBeNull();             // la copia queda hasta que un envío se confirme
  });

  it('restoreAdoptsTheCopiesTheServerDoesNotHave', async () => {
    localStorage.setItem('scorm:a1:s1', JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 5, changes: { a: '5' }, terminate: false, at: NOW }));
    localStorage.setItem('scorm:a1:s2', JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 2, changes: { b: '2' }, terminate: false, at: NOW }));
    localStorage.setItem('scorm:a2:s1', JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 9, changes: { z: '9' }, terminate: false, at: NOW }));
    const send = vi.fn().mockResolvedValue({});
    const { autosave } = setup(send, { seqs: { s1: 4, s2: 2 } });
    expect(autosave.restore()).toEqual({ s1: { seq: 5, changes: { a: '5' } } });
    expect(stored('s2')).toBeNull();             // el servidor ya llegó a 2
    expect(stored('s1', 'a2')).not.toBeNull();   // de otro intento: no es suya
    autosave.retryNow();
    await autosave.flushPending();
    expect(send).toHaveBeenCalledExactlyOnceWith('s1', { seq: 5, changes: { a: '5' }, terminate: false });
    expect(stored('s1')).toBeNull();
  });
});

describe('sendStoredScormCopies', () => {
  const put = (key: string, over: Record<string, unknown> = {}) =>
    localStorage.setItem(key, JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 2, changes: { a: '1' }, terminate: false, at: NOW, ...over }));

  it('sendsTheCopiesOfTheItemAndDiscardsTheOnesThatGetA409', async () => {
    put('scorm:a1:s1');
    put('scorm:a1:s2', { seq: 4, terminate: true });
    put('scorm:a1:s3');
    put('scorm:a1:s4');
    put('scorm:a9:s1', { itemId: 'otro' });
    const send = vi.fn(async (_attemptId: string, scoId: string) => {
      if (scoId === 's2') throw conflict('SCORM_STALE_COMMIT', { seq: 6, cmi: {} });
      if (scoId === 's3') throw offline();
      if (scoId === 's4') throw new ApiError(403, 'FORBIDDEN', '', {}, undefined);
      return {};
    });
    await sendStoredScormCopies({ storage: localStorage, courseId: 'c1', itemId: 'i1', send, now: () => NOW });
    expect(send).toHaveBeenCalledTimes(4);
    expect(stored('s4')).toBeNull();             // 403: ya no puede guardar
    expect(send).toHaveBeenCalledWith('a1', 's2', { seq: 4, changes: { a: '1' }, terminate: true });
    expect(stored('s1')).toBeNull();             // confirmada
    expect(stored('s2')).toBeNull();             // 409: el servidor tiene algo igual o más nuevo
    expect(stored('s3')).not.toBeNull();         // sin red: queda para después del lanzamiento
    expect(stored('s1', 'a9')).not.toBeNull();   // de otra actividad
  });
});
