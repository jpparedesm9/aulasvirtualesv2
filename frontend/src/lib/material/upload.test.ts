import { UnsupportedFileTypeError } from './errors';
import { putWithProgress, uploadMaterialFile } from './upload';

class FakeXhr {
  static last: FakeXhr | null = null;
  static status = 200;
  static hang = false;
  static afterLoad: (() => void) | null = null;
  upload: { onprogress: ((e: { lengthComputable: boolean; loaded: number; total: number }) => void) | null } = { onprogress: null };
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onabort: (() => void) | null = null;
  status = 0;
  method = '';
  url = '';
  headers: Record<string, string> = {};
  body: unknown = null;
  open(method: string, url: string) { this.method = method; this.url = url; }
  setRequestHeader(k: string, v: string) { this.headers[k] = v; }
  send(body: unknown) {
    this.body = body;
    FakeXhr.last = this;
    if (FakeXhr.hang) return;
    queueMicrotask(() => { this.upload.onprogress?.({ lengthComputable: true, loaded: 5, total: 10 }); this.status = FakeXhr.status; this.onload?.(); FakeXhr.afterLoad?.(); });
  }
  abort() { this.onabort?.(); }
}

describe('material upload', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.stubGlobal('XMLHttpRequest', FakeXhr); FakeXhr.status = 200; FakeXhr.hang = false; FakeXhr.afterLoad = null; });
  afterEach(() => vi.unstubAllGlobals());

  it('PUTs straight to storage with every signed header and reports progress', async () => {
    const progress: number[] = [];
    await putWithProgress('https://s3.test/put', { 'Content-Type': 'application/pdf', 'If-None-Match': '*' }, new Blob(['x']), (p) => progress.push(p));
    expect(FakeXhr.last!.method).toBe('PUT');
    expect(FakeXhr.last!.headers).toEqual({ 'Content-Type': 'application/pdf', 'If-None-Match': '*' });
    expect(progress).toEqual([50]);
  });

  it('rejects when storage answers with an error', async () => {
    FakeXhr.status = 403;
    await expect(putWithProgress('https://s3.test/put', {}, new Blob(['x']))).rejects.toThrow('403');
  });

  describe('stalled transfers', () => {
    beforeEach(() => { vi.useFakeTimers(); FakeXhr.hang = true; });
    afterEach(() => vi.useRealTimers());

    it('fails with a stall error when no bytes move for the whole window', async () => {
      const pending = putWithProgress('https://s3.test/put', {}, new Blob(['x']), undefined, undefined, 60_000);
      const caught = pending.catch((e: Error) => e);
      await vi.advanceTimersByTimeAsync(59_999);
      expect(FakeXhr.last).not.toBeNull();
      await vi.advanceTimersByTimeAsync(1);
      expect(String(await caught)).toContain('stalled');
    });

    it('keeps waiting while progress keeps arriving, and stalls only after the last one', async () => {
      const pending = putWithProgress('https://s3.test/put', {}, new Blob(['x']), undefined, undefined, 60_000);
      const caught = pending.then(() => 'ok', (e: Error) => e.message);
      await vi.advanceTimersByTimeAsync(50_000);
      FakeXhr.last!.upload.onprogress?.({ lengthComputable: true, loaded: 1, total: 10 });
      await vi.advanceTimersByTimeAsync(50_000);                     // 100 s en total pero solo 50 s desde el último avance
      FakeXhr.last!.upload.onprogress?.({ lengthComputable: true, loaded: 2, total: 10 });
      await vi.advanceTimersByTimeAsync(59_999);
      let settled = false;
      void caught.then(() => { settled = true; });
      await Promise.resolve();
      expect(settled).toBe(false);
      await vi.advanceTimersByTimeAsync(1);
      expect(await caught).toContain('stalled');
    });

    it('a user abort is still an abort, not a stall, and stops the timer', async () => {
      const ctrl = new AbortController();
      const pending = putWithProgress('https://s3.test/put', {}, new Blob(['x']), undefined, ctrl.signal, 60_000);
      const caught = pending.catch((e: DOMException) => e.name);
      ctrl.abort();
      expect(await caught).toBe('AbortError');
      await vi.advanceTimersByTimeAsync(120_000);                    // no queda ningún temporizador vivo que rechace de nuevo
    });
  });

  it('aborts the transfer when the signal fires', async () => {
    FakeXhr.hang = true;
    const ctrl = new AbortController();
    const pending = putWithProgress('https://s3.test/put', {}, new Blob(['x']), undefined, ctrl.signal);
    ctrl.abort();
    await expect(pending).rejects.toMatchObject({ name: 'AbortError' });
  });

  it('does not start when the signal is already aborted', async () => {
    FakeXhr.last = null;
    const ctrl = new AbortController();
    ctrl.abort();
    await expect(putWithProgress('https://s3.test/put', {}, new Blob(['x']), undefined, ctrl.signal)).rejects.toMatchObject({ name: 'AbortError' });
    expect(FakeXhr.last).toBeNull();
  });

  it('asks for a ticket, uploads and creates the FILE item titled after the file', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (url.endsWith('/material/uploads')) return Response.json({ assetId: 'as1', uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'application/pdf' }, expiresAt: '2026-01-01T00:00:00Z' });
      return Response.json({ id: 'i1', kind: 'FILE', title: 'Guía 1' }, { status: 201 });
    });
    const progress: number[] = [];
    const file = new File(['%PDF'], 'Guía_1.pdf', { type: '' });
    const created = await uploadMaterialFile({ courseId: 'c1', sectionId: 's1', file, onProgress: (p) => progress.push(p) });
    expect(created.id).toBe('i1');
    expect(calls[0]).toEqual({ url: '/bff/tenant/courses/c1/material/uploads', body: { filename: 'Guía_1.pdf', contentType: 'application/pdf', sizeBytes: 4 } });
    expect(calls[1]).toEqual({ url: '/bff/tenant/sections/s1/items', body: { kind: 'FILE', assetId: 'as1', title: 'Guía 1' } });
    expect(progress.at(-1)).toBe(100);
  });

  it('creates the FILE item in the given block', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (url.endsWith('/material/uploads')) return Response.json({ assetId: 'as1', uploadUrl: 'https://s3.test/put', headers: {}, expiresAt: '2026-01-01T00:00:00Z' });
      return Response.json({ id: 'i1', kind: 'FILE', title: 'Rúbrica' }, { status: 201 });
    });
    await uploadMaterialFile({ courseId: 'c1', sectionId: 's1', file: new File(['%PDF'], 'Rúbrica.pdf', { type: '' }), block: 'ASSESSMENT' });
    expect(calls[1]).toEqual({ url: '/bff/tenant/sections/s1/items', body: { kind: 'FILE', assetId: 'as1', title: 'Rúbrica', block: 'ASSESSMENT' } });
  });

  it('does not ask for a ticket when the file type is not allowed', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    await expect(uploadMaterialFile({ courseId: 'c1', sectionId: 's1', file: new File(['x'], 'raro.xyz', { type: '' }) })).rejects.toBeInstanceOf(UnsupportedFileTypeError);
    expect(spy).not.toHaveBeenCalled();
  });

  it('does not create the item when it is cancelled right as the transfer ends', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      calls.push(String(input));
      return Response.json({ assetId: 'as1', uploadUrl: 'https://s3.test/put', headers: {}, expiresAt: '2026-01-01T00:00:00Z' });
    });
    const ctrl = new AbortController();
    // La transferencia termina bien y la cancelación llega justo después, antes de crear el ítem.
    FakeXhr.afterLoad = () => ctrl.abort();
    await expect(uploadMaterialFile({ courseId: 'c1', sectionId: 's1', file: new File(['%PDF'], 'a.pdf', { type: 'application/pdf' }), signal: ctrl.signal }))
      .rejects.toMatchObject({ name: 'AbortError' });
    expect(calls).toEqual(['/bff/tenant/courses/c1/material/uploads']);
  });

  it('removes its abort listener once the transfer is over', async () => {
    const ctrl = new AbortController();
    const remove = vi.spyOn(ctrl.signal, 'removeEventListener');
    await putWithProgress('https://s3.test/put', {}, new Blob(['x']), undefined, ctrl.signal);
    expect(remove).toHaveBeenCalledWith('abort', expect.any(Function));
  });
});
