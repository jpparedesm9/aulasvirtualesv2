import { act, renderHook } from '@testing-library/react';
import { StrictMode } from 'react';
import { ApiError } from '@/lib/api/problem';
import type { SiteContent } from '@/lib/site/types';
import { useAutosave, type AutosaveOptions } from './use-autosave';

const doc = (title: string): SiteContent => ({ schemaVersion: 1, blocks: [{ id: 'b1', type: 'hero', props: { title: { es: title }, subtitle: { es: 'S' } } }] });
const A = doc('A');

type Props = Pick<AutosaveOptions, 'content' | 'valid'>;
function setup(save: AutosaveOptions['save'], initial: Partial<Props> = {}, extra: Pick<AutosaveOptions, 'verify' | 'saveOnExit'> = {}) {
  return renderHook((p: Props) => useAutosave({ ...p, initialVersion: 1, save, ...extra }), { initialProps: { content: A, valid: true, ...initial } });
}
const flushMicrotasks = () => act(async () => { await Promise.resolve(); });
const advance = (ms: number) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });

describe('useAutosave', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('starts saved and does not save unchanged content', async () => {
    const save = vi.fn();
    const { result } = setup(save);
    await advance(5000);
    expect(save).not.toHaveBeenCalled();
    expect(result.current.status).toBe('saved');
  });

  it('sends one PUT 1.5 s after the last change of a burst, with the expected version', async () => {
    const save = vi.fn().mockResolvedValue({ draftVersion: 2 });
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: true });
    expect(result.current.status).toBe('pending');
    await advance(1000);
    rerender({ content: doc('BC'), valid: true });
    await advance(1000);
    expect(save).not.toHaveBeenCalled();
    await advance(500);
    expect(save).toHaveBeenCalledTimes(1);
    expect(save).toHaveBeenCalledWith(doc('BC'), 1);
    expect(result.current.status).toBe('saved');
    expect(result.current.version).toBe(2);
  });

  it('never runs two saves in parallel: a change during a save is saved afterwards with the new version', async () => {
    let release!: (v: { draftVersion: number }) => void;
    const save = vi.fn()
      .mockImplementationOnce(() => new Promise((r) => { release = r; }))
      .mockResolvedValueOnce({ draftVersion: 3 });
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: true });
    await advance(1500);
    expect(result.current.status).toBe('saving');
    rerender({ content: doc('C'), valid: true });
    await advance(3000);
    expect(save).toHaveBeenCalledTimes(1);
    await act(async () => { release({ draftVersion: 2 }); });
    await advance(0);
    expect(save).toHaveBeenCalledTimes(2);
    expect(save).toHaveBeenLastCalledWith(doc('C'), 2);
    expect(result.current.version).toBe(3);
    expect(result.current.status).toBe('saved');
  });

  it('does not send an invalid document and reports it as invalid; resumes when valid again', async () => {
    const save = vi.fn().mockResolvedValue({ draftVersion: 2 });
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: false });
    expect(result.current.status).toBe('invalid');
    await advance(5000);
    expect(save).not.toHaveBeenCalled();
    rerender({ content: doc('B'), valid: true });
    expect(result.current.status).toBe('pending');
    await advance(1500);
    expect(save).toHaveBeenCalledTimes(1);
  });

  it('goes back to saved when the content returns to the saved version', async () => {
    const save = vi.fn();
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: true });
    expect(result.current.status).toBe('pending');
    rerender({ content: A, valid: true });
    expect(result.current.status).toBe('saved');
    await advance(3000);
    expect(save).not.toHaveBeenCalled();
  });

  it('retries a network error after 2 s, 5 s and 15 s, then stays in error until a manual retry', async () => {
    const save = vi.fn().mockRejectedValue(new TypeError('Failed to fetch'));
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: true });
    await advance(1500);
    expect(save).toHaveBeenCalledTimes(1);
    expect(result.current.status).toBe('error');
    await advance(1999);
    expect(save).toHaveBeenCalledTimes(1);
    await advance(1);
    expect(save).toHaveBeenCalledTimes(2);
    await advance(5000);
    expect(save).toHaveBeenCalledTimes(3);
    await advance(15000);
    expect(save).toHaveBeenCalledTimes(4);
    await advance(60000);
    expect(save).toHaveBeenCalledTimes(4);
    expect(result.current.status).toBe('error');
    save.mockResolvedValueOnce({ draftVersion: 2 });
    await act(async () => { result.current.retry(); });
    await advance(0);
    expect(save).toHaveBeenCalledTimes(5);
    expect(result.current.status).toBe('saved');
  });

  it('reports offline when the browser is offline and retries when it comes back', async () => {
    const save = vi.fn().mockRejectedValueOnce(new TypeError('Failed to fetch')).mockResolvedValue({ draftVersion: 2 });
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: true });
    await advance(1500);
    expect(result.current.status).toBe('offline');
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true);
    await act(async () => { window.dispatchEvent(new Event('online')); });
    await advance(0);
    expect(save).toHaveBeenCalledTimes(2);
    expect(result.current.status).toBe('saved');
    vi.restoreAllMocks();
  });

  it('shows the server detail of a 422 and does not retry on its own', async () => {
    const save = vi.fn().mockRejectedValue(new ApiError(422, 'VALIDATION_FAILED', 'Contenido no válido'));
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: true });
    await advance(1500);
    expect(result.current.status).toBe('error');
    expect(result.current.message).toBe('Contenido no válido');
    await advance(60000);
    expect(save).toHaveBeenCalledTimes(1);
  });

  it('a 409 VERSION_CONFLICT stops autosaving until resolved', async () => {
    const save = vi.fn().mockRejectedValueOnce(new ApiError(409, 'VERSION_CONFLICT', 'stale')).mockResolvedValue({ draftVersion: 8 });
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: true });
    await advance(1500);
    expect(result.current.status).toBe('conflict');
    rerender({ content: doc('BB'), valid: true });
    await advance(10000);
    expect(save).toHaveBeenCalledTimes(1);
    expect(result.current.status).toBe('conflict');
    // overwrite: continue with the server's version
    await act(async () => { result.current.resolveConflict(7); });
    await advance(0);
    expect(save).toHaveBeenLastCalledWith(doc('BB'), 7);
    expect(result.current.status).toBe('saved');
    expect(result.current.version).toBe(8);
  });

  it('reset adopts a server baseline without saving it', async () => {
    const save = vi.fn().mockResolvedValue({ draftVersion: 2 });
    const { result, rerender } = setup(save);
    rerender({ content: doc('B'), valid: true });
    const server = doc('S');
    act(() => result.current.reset(server, 9));
    rerender({ content: server, valid: true });
    await advance(5000);
    expect(save).not.toHaveBeenCalled();
    expect(result.current.status).toBe('saved');
    expect(result.current.version).toBe(9);
  });

  describe('flush', () => {
    it('saves immediately what is pending and resolves', async () => {
      const save = vi.fn().mockResolvedValue({ draftVersion: 2 });
      const { result, rerender } = setup(save);
      rerender({ content: doc('B'), valid: true });
      await act(async () => { await result.current.flush(); });
      expect(save).toHaveBeenCalledTimes(1);
      await advance(5000);
      expect(save).toHaveBeenCalledTimes(1);
    });
    it('waits for an in-flight save and then saves the newer content', async () => {
      let release!: (v: { draftVersion: number }) => void;
      const save = vi.fn()
        .mockImplementationOnce(() => new Promise((r) => { release = r; }))
        .mockResolvedValueOnce({ draftVersion: 3 });
      const { result, rerender } = setup(save);
      rerender({ content: doc('B'), valid: true });
      await advance(1500);
      rerender({ content: doc('C'), valid: true });
      let done = false;
      const p = result.current.flush().then(() => { done = true; });
      await flushMicrotasks();
      expect(done).toBe(false);
      await act(async () => { release({ draftVersion: 2 }); await p; });
      expect(save).toHaveBeenLastCalledWith(doc('C'), 2);
      expect(done).toBe(true);
    });
    it('resolves at once with the saved content when nothing is pending', async () => {
      const save = vi.fn();
      const { result } = setup(save);
      await expect(result.current.flush()).resolves.toBe(A);
    });
    it('rejects when the document is invalid, on conflict and on a failed save', async () => {
      const save = vi.fn().mockRejectedValue(new ApiError(409, 'VERSION_CONFLICT', 'x'));
      const { result, rerender } = setup(save);
      rerender({ content: doc('B'), valid: false });
      await expect(result.current.flush()).rejects.toThrow('invalid');
      rerender({ content: doc('B'), valid: true });
      await act(async () => { await expect(result.current.flush()).rejects.toThrow('conflict'); });
      await expect(result.current.flush()).rejects.toThrow('conflict');
    });
  });

  describe('beforeunload', () => {
    it('is registered only while there are unsaved changes', async () => {
      const add = vi.spyOn(window, 'addEventListener');
      const save = vi.fn().mockResolvedValue({ draftVersion: 2 });
      const { rerender } = setup(save);
      const unloads = () => add.mock.calls.filter(([type]) => type === 'beforeunload').length;
      expect(unloads()).toBe(0);
      rerender({ content: doc('B'), valid: true });
      expect(unloads()).toBe(1);
      const remove = vi.spyOn(window, 'removeEventListener');
      await advance(1500);
      expect(remove.mock.calls.some(([type]) => type === 'beforeunload')).toBe(true);
      add.mockRestore();
      remove.mockRestore();
    });
    it('asks the browser to confirm leaving', () => {
      const { rerender } = setup(vi.fn());
      rerender({ content: doc('B'), valid: true });
      const event = new Event('beforeunload', { cancelable: true });
      window.dispatchEvent(event);
      expect(event.defaultPrevented).toBe(true);
    });
  });

  describe('ambiguous failures', () => {
    const reordered = (title: string): SiteContent => ({ blocks: [{ props: { subtitle: { es: 'S' }, title: { es: title } }, type: 'hero', id: 'b1' }], schemaVersion: 1 });

    it('a 409 after a network failure that the server had applied is adopted, not reported as a conflict', async () => {
      const save = vi.fn().mockRejectedValueOnce(new TypeError('Failed to fetch')).mockRejectedValueOnce(new ApiError(409, 'VERSION_CONFLICT', 'stale'));
      const verify = vi.fn().mockResolvedValue({ draft: reordered('B'), draftVersion: 2 });
      const { result, rerender } = setup(save, {}, { verify });
      rerender({ content: doc('B'), valid: true });
      await advance(1500);
      expect(result.current.status).toBe('error');
      await advance(2000);
      expect(verify).toHaveBeenCalledTimes(1);
      expect(result.current.status).toBe('saved');
      expect(result.current.version).toBe(2);
      await advance(20000);
      expect(save).toHaveBeenCalledTimes(2);
    });

    it('keeps saving newer local edits after adopting the version', async () => {
      const save = vi.fn().mockRejectedValueOnce(new TypeError('x')).mockRejectedValueOnce(new ApiError(409, 'VERSION_CONFLICT', 'stale')).mockResolvedValue({ draftVersion: 3 });
      const verify = vi.fn().mockResolvedValue({ draft: reordered('B'), draftVersion: 2 });
      const { result, rerender } = setup(save, {}, { verify });
      rerender({ content: doc('B'), valid: true });
      await advance(1500);
      rerender({ content: doc('BC'), valid: true });
      await advance(1500);
      expect(save).toHaveBeenLastCalledWith(doc('BC'), 2);
      expect(result.current.status).toBe('saved');
      expect(result.current.version).toBe(3);
    });

    it('a genuinely different server draft is a conflict', async () => {
      const save = vi.fn().mockRejectedValueOnce(new TypeError('x')).mockRejectedValueOnce(new ApiError(409, 'VERSION_CONFLICT', 'stale'));
      const verify = vi.fn().mockResolvedValue({ draft: doc('Otra persona'), draftVersion: 5 });
      const { result, rerender } = setup(save, {}, { verify });
      rerender({ content: doc('B'), valid: true });
      await advance(1500 + 2000);
      expect(result.current.status).toBe('conflict');
    });

    it('a 409 without a previous ambiguous failure is a conflict at once (no lookup)', async () => {
      const save = vi.fn().mockRejectedValue(new ApiError(409, 'VERSION_CONFLICT', 'stale'));
      const verify = vi.fn();
      const { result, rerender } = setup(save, {}, { verify });
      rerender({ content: doc('B'), valid: true });
      await advance(1500);
      expect(result.current.status).toBe('conflict');
      expect(verify).not.toHaveBeenCalled();
    });
  });

  describe('leaving the page', () => {
    it('sends the latest content with the current version on unmount', async () => {
      const saveOnExit = vi.fn();
      const { rerender, unmount } = setup(vi.fn(), {}, { saveOnExit });
      rerender({ content: doc('B'), valid: true });
      unmount();
      await advance(0);
      expect(saveOnExit).toHaveBeenCalledTimes(1);
      expect(saveOnExit).toHaveBeenCalledWith(doc('B'), 1);
    });
    it('el doble montaje de StrictMode no envía el borrador de ejemplo: solo lo hace el autoguardado', async () => {
      const saveOnExit = vi.fn();
      const save = vi.fn().mockResolvedValue({ draftVersion: 2 });
      // Contenido distinto de lo guardado desde el principio (portada de ejemplo sin borrador): lo que ve el cleanup simulado de StrictMode.
      renderHook(() => useAutosave({ content: doc('B'), savedContent: A, valid: true, initialVersion: 1, save, saveOnExit }), { wrapper: StrictMode });
      await advance(0);
      expect(saveOnExit).not.toHaveBeenCalled();
      await advance(1500);
      expect(save).toHaveBeenCalledTimes(1);
      expect(save).toHaveBeenCalledWith(doc('B'), 1);
    });
    it('sends nothing when saved, invalid, in conflict, while a save is in flight or after abandon()', async () => {
      const saveOnExit = vi.fn();
      setup(vi.fn(), {}, { saveOnExit }).unmount();
      const invalid = setup(vi.fn(), {}, { saveOnExit });
      invalid.rerender({ content: doc('B'), valid: false });
      invalid.unmount();
      const conflict = setup(vi.fn().mockRejectedValue(new ApiError(409, 'VERSION_CONFLICT', 'x')), {}, { saveOnExit });
      conflict.rerender({ content: doc('B'), valid: true });
      await advance(1500);
      conflict.unmount();
      const inflight = setup(vi.fn(() => new Promise<{ draftVersion: number }>(() => {})), {}, { saveOnExit });
      inflight.rerender({ content: doc('B'), valid: true });
      await advance(1500);
      inflight.unmount();
      const abandoned = setup(vi.fn(), {}, { saveOnExit });
      abandoned.rerender({ content: doc('B'), valid: true });
      act(() => abandoned.result.current.abandon());
      abandoned.unmount();
      await advance(0);
      expect(saveOnExit).not.toHaveBeenCalled();
    });
    it('abandon survives a change of validity alone (only a real edit cancels it)', async () => {
      const saveOnExit = vi.fn();
      const { rerender, result, unmount } = setup(vi.fn(), {}, { saveOnExit });
      const B = doc('B');
      rerender({ content: B, valid: true });
      act(() => result.current.abandon());
      rerender({ content: B, valid: false });
      rerender({ content: B, valid: true });
      unmount();
      await advance(0);
      expect(saveOnExit).not.toHaveBeenCalled();
    });
    it('a real edit after abandon() cancels it', async () => {
      const saveOnExit = vi.fn();
      const { rerender, result, unmount } = setup(vi.fn(), {}, { saveOnExit });
      rerender({ content: doc('B'), valid: true });
      act(() => result.current.abandon());
      rerender({ content: doc('BC'), valid: true });
      unmount();
      await advance(0);
      expect(saveOnExit).toHaveBeenCalledWith(doc('BC'), 1);
    });
    it('hasUnsaved tells whether the local content differs from the saved one', () => {
      const { result, rerender } = setup(vi.fn());
      expect(result.current.hasUnsaved()).toBe(false);
      rerender({ content: doc('B'), valid: true });
      expect(result.current.hasUnsaved()).toBe(true);
    });
  });

  describe('settle', () => {
    it('does not start another save after the in-flight one until resumed or reset', async () => {
      let release!: (v: { draftVersion: number }) => void;
      const save = vi.fn().mockImplementationOnce(() => new Promise((r) => { release = r; })).mockResolvedValue({ draftVersion: 3 });
      const { result, rerender } = setup(save);
      rerender({ content: doc('B'), valid: true });
      await advance(1500);
      rerender({ content: doc('C'), valid: true });
      let settled = false;
      const p = result.current.settle().then(() => { settled = true; });
      await act(async () => { release({ draftVersion: 2 }); await p; });
      expect(settled).toBe(true);
      await advance(10000);
      expect(save).toHaveBeenCalledTimes(1);
      await act(async () => { result.current.resume(); });
      await advance(0);
      expect(save).toHaveBeenCalledTimes(2);
      expect(save).toHaveBeenLastCalledWith(doc('C'), 2);
    });
  });

  describe('abandon and in-flight saves', () => {
    const unload = () => { const e = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(e); return e.defaultPrevented; };

    it('abandon() silences the beforeunload warning and editing again re-arms it', () => {
      const { result, rerender } = setup(vi.fn());
      rerender({ content: doc('B'), valid: true });
      expect(unload()).toBe(true);
      act(() => result.current.abandon());
      expect(unload()).toBe(false);
      rerender({ content: doc('BC'), valid: true });
      expect(unload()).toBe(true);
    });
    it('abandon(false) cancels the abandon', async () => {
      const saveOnExit = vi.fn();
      const { result, rerender, unmount } = setup(vi.fn(), {}, { saveOnExit });
      rerender({ content: doc('B'), valid: true });
      act(() => result.current.abandon());
      act(() => result.current.abandon(false));
      expect(unload()).toBe(true);
      unmount();
      await advance(0);
      expect(saveOnExit).toHaveBeenCalledTimes(1);
    });
    it('with a save in flight nothing is sent on unmount; the newer edits go out when it resolves, with the returned version', async () => {
      let release!: (v: { draftVersion: number }) => void;
      const save = vi.fn().mockImplementationOnce(() => new Promise((r) => { release = r; })).mockResolvedValue({ draftVersion: 3 });
      const saveOnExit = vi.fn();
      const { rerender, unmount } = setup(save, {}, { saveOnExit });
      rerender({ content: doc('B'), valid: true });
      await advance(1500);
      rerender({ content: doc('C'), valid: true });
      unmount();
      expect(saveOnExit).not.toHaveBeenCalled();
      await act(async () => { release({ draftVersion: 2 }); });
      await advance(0);
      expect(save).toHaveBeenCalledTimes(2);
      expect(save).toHaveBeenLastCalledWith(doc('C'), 2);
    });
  });
});
