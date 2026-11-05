import type { VideoUploadTicket } from '@/lib/api/types';
import { BUNNY_TUS_ENDPOINT, createVideoUploadTask, TUS_RETRY_DELAYS, videoContentType, type UploadState, type UploadTask } from './upload-task';

const { FakeUpload } = vi.hoisted(() => {
  class FakeUpload {
    static instances: FakeUpload[] = [];
    static mode: 'hold' | 'succeed' | 'fail401' = 'hold';
    url: string | null = null;
    started = 0;
    aborted: boolean[] = [];
    constructor(public file: File, public options: Record<string, any>) { FakeUpload.instances.push(this); }
    start() {
      this.started++;
      queueMicrotask(() => {
        this.options.onProgress?.(5, 10);
        if (FakeUpload.mode === 'succeed') this.options.onSuccess?.();
        if (FakeUpload.mode === 'fail401') this.options.onError?.(Object.assign(new Error('tus: 401'), { originalResponse: { getStatus: () => 401 } }));
      });
    }
    abort(terminate?: boolean) { this.aborted.push(Boolean(terminate)); return Promise.resolve(); }
  }
  return { FakeUpload };
});
vi.mock('tus-js-client', () => ({ Upload: FakeUpload }));

const EXPIRE = Math.floor(Date.now() / 1000) + 86_400;
const ticket = (over: Partial<VideoUploadTicket> = {}): VideoUploadTicket => ({
  itemId: 'i1', videoId: 'g-1', libraryId: '12345', endpoint: 'https://video.bunnycdn.com/tusupload', signature: 'sig-1', expire: EXPIRE, collectionId: 'col-1', ...over,
});
const material = (status: string) => ({ courseId: 'c1', canEdit: true, sections: [{ id: 's1', title: 'S', summary: '', position: 0, status: 'DRAFT', publishAt: null,
  visibleToStudents: false, items: [{ id: 'i1', sectionId: 's1', kind: 'VIDEO', title: 'Clase 1', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false,
    file: null, link: null, video: { videoId: 'v1', provider: 'BUNNY', externalId: 'g-1', status, durationSeconds: null, thumbnailUrl: null, embedUrl: null } }] }] });

type Call = { url: string; method: string; body: unknown };
function mockFetch(route: (url: string, method: string) => Response | undefined): Call[] {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return route(url, method) ?? new Response(null, { status: 204 });
  });
  return calls;
}
const problem = (status: number, code: string) => Response.json({ status, code, detail: code }, { status, headers: { 'content-type': 'application/problem+json' } });
function track(task: UploadTask) {
  const seen: UploadState[] = [task.state];
  task.subscribe((t) => { if (seen.at(-1) !== t.state) seen.push(t.state); });
  return seen;
}
const video = (name = 'Clase_1.mp4', type = '') => new File(['x'.repeat(10)], name, { type });

describe('createVideoUploadTask', () => {
  beforeEach(() => { vi.restoreAllMocks(); FakeUpload.instances = []; FakeUpload.mode = 'hold'; });
  afterEach(() => vi.useRealTimers());

  it('asks for the ticket, uploads with the signed headers and ends when the video is ready', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    FakeUpload.mode = 'succeed';
    let reads = 0;
    const calls = mockFetch((url, method) => {
      if (url.endsWith('/material/video-uploads')) return Response.json(ticket(), { status: 201 });
      if (method === 'GET' && url.endsWith('/material')) return Response.json(material(++reads < 2 ? 'PROCESSING' : 'READY'));
      return undefined;
    });
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    const seen = track(task);
    await vi.waitFor(() => expect(task.state).toBe('processing'));
    expect(calls[0]).toEqual({ url: '/bff/tenant/courses/c1/material/video-uploads', method: 'POST',
      body: { sectionId: 's1', title: 'Clase 1', filename: 'Clase_1.mp4', sizeBytes: 10, contentType: 'video/mp4' } });
    const up = FakeUpload.instances.at(-1)!;
    expect(up.options.endpoint).toBe('https://video.bunnycdn.com/tusupload');
    expect(up.options.retryDelays).toEqual(TUS_RETRY_DELAYS);
    expect(up.options.headers).toEqual({ AuthorizationSignature: 'sig-1', AuthorizationExpire: String(EXPIRE), VideoId: 'g-1', LibraryId: '12345' });
    expect(up.options.metadata).toEqual({ filetype: 'video/mp4', title: 'Clase 1', collection: 'col-1' });
    expect(task.itemId).toBe('i1');
    await vi.advanceTimersByTimeAsync(5_000);
    await vi.advanceTimersByTimeAsync(5_000);
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(seen).toEqual(['queued', 'uploading', 'processing', 'done']);
    expect(task.progress).toBe(1);
  });

  it('creates the video in the given block', async () => {
    const calls = mockFetch((url) => (url.endsWith('/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video('a.mp4', 'video/mp4'), block: 'LIVE' });
    await vi.waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toEqual({ sectionId: 's1', title: 'a', filename: 'a.mp4', sizeBytes: 10, contentType: 'video/mp4', block: 'LIVE' });
    task.cancel();
  });

  it('pauses, resumes and cancels (deleting the item)', async () => {
    const calls = mockFetch((url) => (url.endsWith('/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video('a.mp4', 'video/mp4') });
    await vi.waitFor(() => expect(task.progress).toBe(0.5));
    const up = FakeUpload.instances.at(-1)!;
    task.pause();
    expect(task.state).toBe('paused');
    expect(up.aborted).toEqual([false]);
    task.resume();
    await vi.waitFor(() => expect(up.started).toBe(2));
    expect(task.state).toBe('uploading');
    task.cancel();
    expect(task.state).toBe('canceled');
    expect(up.aborted).toEqual([false, true]);
    await vi.waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined }));
  });

  it('asks for a fresh signature when resuming after it expired', async () => {
    const calls = mockFetch((url) => {
      if (url.endsWith('/video-uploads')) return Response.json(ticket({ expire: Math.floor(Date.now() / 1000) + 330 }), { status: 201 });
      if (url.endsWith('/video-upload/renew')) return Response.json(ticket({ signature: 'sig-2' }));
      return undefined;
    });
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('uploading'));
    expect(calls.some((c) => c.url.endsWith('/video-upload/renew'))).toBe(false);   // al empezar la firma aún valía
    task.pause();
    const real = Date.now.bind(Date);
    vi.spyOn(Date, 'now').mockImplementation(() => real() + 60_000);              // pasa 1 min: quedan < 300 s de firma
    task.resume();
    const up = FakeUpload.instances.at(-1)!;
    await vi.waitFor(() => expect(up.options.headers.AuthorizationSignature).toBe('sig-2'));
    expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/video-upload/renew', method: 'POST', body: undefined });
    expect(up.started).toBe(2);
  });

  it('fails with the API code and retries from scratch', async () => {
    let first = true;
    const calls = mockFetch((url) => {
      if (!url.endsWith('/video-uploads')) return undefined;
      if (first) { first = false; return problem(409, 'MEDIA_NOT_CONFIGURED'); }
      return Response.json(ticket(), { status: 201 });
    });
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('MEDIA_NOT_CONFIGURED');
    expect(FakeUpload.instances).toHaveLength(0);                                  // tus-js-client ni se cargó
    task.retry();
    await vi.waitFor(() => expect(task.state).toBe('uploading'));
    expect(calls.filter((c) => c.url.endsWith('/video-uploads'))).toHaveLength(2);
  });

  it('never retries what Bunny rejects with 401/403 and reports a processing failure', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    FakeUpload.mode = 'fail401';
    mockFetch((url) => (url.endsWith('/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
    const rejected = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(rejected.state).toBe('failed'));
    expect(rejected.error).toBe('UPLOAD_FAILED');
    const up = FakeUpload.instances.at(-1)!;
    const status = (s: number) => Object.assign(new Error('x'), { originalResponse: { getStatus: () => s } });
    expect(up.options.onShouldRetry(status(403))).toBe(false);
    expect(up.options.onShouldRetry(status(500))).toBe(true);

    vi.restoreAllMocks();
    FakeUpload.mode = 'succeed';
    mockFetch((url, method) => {
      if (url.endsWith('/video-uploads')) return Response.json(ticket(), { status: 201 });
      if (method === 'GET' && url.endsWith('/material')) return Response.json(material('FAILED'));
      return undefined;
    });
    const broken = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(broken.state).toBe('processing'));
    await vi.advanceTimersByTimeAsync(5_000);
    await vi.waitFor(() => expect(broken.state).toBe('failed'));
    expect(broken.error).toBe('PROCESSING_FAILED');
  });

  it('retry after PROCESSING_FAILED keeps the old item until the new ticket arrives, even if creating it fails', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    FakeUpload.mode = 'succeed';
    let posts = 0;
    const calls = mockFetch((url, method) => {
      if (url.endsWith('/video-uploads')) {
        posts++;
        if (posts === 2) return problem(502, 'MEDIA_PROVIDER_ERROR');
        return Response.json(ticket({ itemId: posts === 1 ? 'i1' : 'i2' }), { status: 201 });
      }
      if (method === 'GET' && url.endsWith('/material')) return Response.json(material('FAILED'));
      return undefined;
    });
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('processing'));
    await vi.advanceTimersByTimeAsync(5_000);
    await vi.waitFor(() => expect(task.error).toBe('PROCESSING_FAILED'));

    task.retry();                                                                    // el POST devuelve 502
    await vi.waitFor(() => expect(task.error).toBe('MEDIA_PROVIDER_ERROR'));
    expect(task.state).toBe('failed');
    expect(task.itemId).toBe('i1');                                                  // la fila sigue, con su error
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);                    // el ítem viejo NO se borró

    FakeUpload.mode = 'hold';
    task.retry();                                                                    // segundo intento: ahora sí hay ticket
    await vi.waitFor(() => expect(task.state).toBe('uploading'));
    expect(task.itemId).toBe('i2');
    await vi.waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined }));
    expect(calls.filter((c) => c.url.endsWith('/video-uploads'))).toHaveLength(3);
  });

  describe('concurrencia y limpieza', () => {
    const okTicket = (url: string) => {
      if (url.endsWith('/video-uploads')) return Response.json(ticket(), { status: 201 });
      if (url.endsWith('/video-upload/renew')) return Response.json(ticket({ signature: 'sig-2' }));
      return undefined;
    };
    const fake = () => vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const settle = () => vi.advanceTimersByTimeAsync(20);

    it('cancelled before it starts never asks for a ticket', async () => {
      fake();
      const calls = mockFetch(okTicket);
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      task.cancel();
      await settle();
      expect(task.state).toBe('canceled');
      expect(calls).toEqual([]);
      expect(FakeUpload.instances).toHaveLength(0);
    });

    /** Empieza con una firma que aún vale (quedan 330 s), pausa y adelanta el reloj 1 min: reanudar pide otra firma. */
    async function pausedNearExpiry() {
      let release!: (r: Response) => void;
      const calls = mockFetch((url) => {
        if (url.endsWith('/video-uploads')) return Response.json(ticket({ expire: Math.floor(Date.now() / 1000) + 330 }), { status: 201 });
        return undefined;
      });
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('uploading'));
      const up = FakeUpload.instances.at(-1)!;
      task.pause();
      const real = Date.now.bind(Date);
      vi.spyOn(Date, 'now').mockImplementation(() => real() + 60_000);
      vi.mocked(globalThis.fetch).mockImplementationOnce(async (input, init) => {
        calls.push({ url: String(input), method: init?.method ?? 'GET', body: undefined });
        return new Promise<Response>((r) => { release = r; });                     // la renovación queda en vuelo
      });
      return { task, up, calls, release: (r: Response) => release(r) };
    }

    it('a pause while the signature is being renewed wins over the resume', async () => {
      fake();
      const { task, up, calls, release } = await pausedNearExpiry();
      task.resume();
      await vi.waitFor(() => expect(calls.some((c) => c.url.endsWith('/video-upload/renew'))).toBe(true));
      task.pause();
      release(Response.json(ticket({ signature: 'sig-2' })));
      await settle();
      expect(task.state).toBe('paused');
      expect(up.started).toBe(1);
      task.cancel();
    });

    it('a cancel while the signature is being renewed never restarts the upload', async () => {
      fake();
      const { task, up, calls, release } = await pausedNearExpiry();
      task.resume();
      await vi.waitFor(() => expect(calls.some((c) => c.url.endsWith('/video-upload/renew'))).toBe(true));
      task.cancel();
      release(Response.json(ticket({ signature: 'sig-2' })));
      await vi.waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined }));
      await settle();
      expect(task.state).toBe('canceled');
      expect(up.started).toBe(1);
      expect(up.aborted.at(-1)).toBe(true);
    });

    it('cancelling while processing stops polling and keeps the uploaded video (no DELETE)', async () => {
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
      FakeUpload.mode = 'succeed';
      const calls = mockFetch((url, method) => {
        if (url.endsWith('/video-uploads')) return Response.json(ticket(), { status: 201 });
        if (method === 'GET' && url.endsWith('/material')) return Response.json(material('PROCESSING'));
        return undefined;
      });
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('processing'));
      task.cancel();
      expect(task.state).toBe('canceled');
      await vi.advanceTimersByTimeAsync(60_000);
      expect(calls.filter((c) => c.method === 'GET')).toHaveLength(0);
      expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    });

    it('a poll answered after a cancel does not change the state', async () => {
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
      FakeUpload.mode = 'succeed';
      let release!: (r: Response) => void;
      mockFetch((url) => (url.endsWith('/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('processing'));
      vi.mocked(globalThis.fetch).mockImplementationOnce(async () => new Promise<Response>((r) => { release = r; }));
      await vi.advanceTimersByTimeAsync(5_000);                                      // consulta en vuelo
      task.cancel();
      release(Response.json(material('READY')));
      await vi.advanceTimersByTimeAsync(0);
      expect(task.state).toBe('canceled');
    });

    it('ignores callbacks of a tus upload that was replaced by a retry, and a success after a cancel', async () => {
      fake();
      FakeUpload.mode = 'fail401';
      const calls = mockFetch(okTicket);
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('failed'));
      const old = FakeUpload.instances.at(-1)!;
      FakeUpload.mode = 'hold';
      task.retry();
      task.retry();                                                                  // doble clic: un solo reintento
      await vi.waitFor(() => expect(task.state).toBe('uploading'));
      expect(FakeUpload.instances).toHaveLength(2);
      old.options.onError(new Error('tarde'));
      old.options.onSuccess();
      old.options.onProgress(9, 10);
      expect(task.state).toBe('uploading');
      expect(task.progress).toBe(0.5);

      const current = FakeUpload.instances.at(-1)!;
      task.cancel();
      current.options.onSuccess();
      await settle();
      expect(task.state).toBe('canceled');
      expect(calls.filter((c) => c.method === 'GET')).toHaveLength(0);
    });

    it('discarding a failed upload deletes its item; errors are codes without the signature', async () => {
      FakeUpload.mode = 'fail401';
      const calls = mockFetch(okTicket);
      const log = vi.spyOn(console, 'error').mockImplementation(() => undefined);
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('failed'));
      expect(task.error).toBe('UPLOAD_FAILED');
      expect(JSON.stringify(task)).not.toContain('sig-1');
      task.cancel();
      expect(task.state).toBe('canceled');
      await vi.waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined }));
      expect(log).not.toHaveBeenCalled();
    });

    it('unsubscribed listeners are not called again', async () => {
      mockFetch(okTicket);
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      const listener = vi.fn();
      const off = task.subscribe(listener);
      await vi.waitFor(() => expect(task.state).toBe('uploading'));
      const before = listener.mock.calls.length;
      expect(before).toBeGreaterThan(0);
      off();
      task.pause();
      expect(listener).toHaveBeenCalledTimes(before);
      task.cancel();
    });
  });

  describe('contrato del fix 1', () => {
    const fake = () => vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const statusErr = (s: number) => Object.assign(new Error('tus'), { originalResponse: { getStatus: () => s } });
    const route = (renew: () => Response) => (url: string) => {
      if (url.endsWith('/video-uploads')) return Response.json(ticket(), { status: 201 });
      if (url.endsWith('/video-upload/renew')) return renew();
      return undefined;
    };

    it('only uploads to the Bunny TUS endpoint: another endpoint fails without sending the signature', async () => {
      expect(BUNNY_TUS_ENDPOINT).toBe('https://video.bunnycdn.com/tusupload');
      mockFetch((url) => (url.endsWith('/video-uploads') ? Response.json(ticket({ endpoint: 'https://evil.example/tus' }), { status: 201 }) : undefined));
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('failed'));
      expect(task.error).toBe('UPLOAD_FAILED');
      expect(FakeUpload.instances).toHaveLength(0);
    });

    it('lets tus retry only network errors, 5xx, 409 and 423', async () => {
      mockFetch(route(() => Response.json(ticket())));
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('uploading'));
      const should = FakeUpload.instances.at(-1)!.options.onShouldRetry as (e: Error) => boolean;
      for (const s of [400, 401, 403, 404, 413]) expect(should(statusErr(s)), String(s)).toBe(false);
      for (const s of [0, 409, 423, 500, 503]) expect(should(statusErr(s)), String(s)).toBe(true);
      expect(should(new Error('red'))).toBe(true);
      task.cancel();
    });

    it('a retry after a failure resumes the same tus upload when Bunny already has part of it', async () => {
      const calls = mockFetch(route(() => Response.json(ticket({ signature: 'sig-2' }))));
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('uploading'));
      const up = FakeUpload.instances.at(-1)!;
      up.url = 'https://video.bunnycdn.com/tusupload/abc';
      up.options.onError(statusErr(500));
      expect(task.state).toBe('failed');
      task.retry();
      await vi.waitFor(() => expect(up.started).toBe(2));
      expect(FakeUpload.instances).toHaveLength(1);
      expect(task.state).toBe('uploading');
      expect(up.options.headers.AuthorizationSignature).toBe('sig-1');               // la firma aún vale: sin renovar
      expect(calls.some((c) => c.url.endsWith('/video-upload/renew'))).toBe(false);
      task.cancel();
    });

    it('a retry after Bunny rejected the signature (401/403) asks for a new one', async () => {
      FakeUpload.mode = 'fail401';
      const calls = mockFetch(route(() => Response.json(ticket({ signature: 'sig-2' }))));
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('failed'));
      FakeUpload.mode = 'hold';
      task.retry();
      await vi.waitFor(() => expect(task.state).toBe('uploading'));
      expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/video-upload/renew', method: 'POST', body: undefined });
      expect(FakeUpload.instances.at(-1)!.options.headers.AuthorizationSignature).toBe('sig-2');
      task.cancel();
    });

    it.each([[403, 'FORBIDDEN'], [404, 'NOT_FOUND'], [409, 'CONFLICT']])('a renewal answered %i fails with %s and a retry renews again', async (status, code) => {
      let renewals = 0;
      const calls = mockFetch((url) => {
        if (url.endsWith('/video-uploads')) return Response.json(ticket({ expire: Math.floor(Date.now() / 1000) + 330 }), { status: 201 });
        if (url.endsWith('/video-upload/renew')) return ++renewals === 1 ? problem(status, code) : Response.json(ticket({ signature: 'sig-2' }));
        return undefined;
      });
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('uploading'));
      task.pause();
      const real = Date.now.bind(Date);
      vi.spyOn(Date, 'now').mockImplementation(() => real() + 60_000);
      task.resume();
      await vi.waitFor(() => expect(task.state).toBe('failed'));
      expect(task.error).toBe(code);
      task.retry();
      await vi.waitFor(() => expect(task.state).toBe('uploading'));
      expect(calls.filter((c) => c.url.endsWith('/video-upload/renew'))).toHaveLength(2);
      expect(FakeUpload.instances.at(-1)!.options.headers.AuthorizationSignature).toBe('sig-2');
      task.cancel();
    });

    it('after 2 h of processing it stops polling and signals PROCESSING_TIMEOUT', async () => {
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
      FakeUpload.mode = 'succeed';
      const calls = mockFetch((url, method) => {
        if (url.endsWith('/video-uploads')) return Response.json(ticket(), { status: 201 });
        if (method === 'GET' && url.endsWith('/material')) return Response.json(material('PROCESSING'));
        return undefined;
      });
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('processing'));
      expect(task.error).toBeUndefined();
      await vi.advanceTimersByTimeAsync(2 * 60 * 60 * 1000 + 60_000);
      expect(task.state).toBe('processing');
      expect(task.error).toBe('PROCESSING_TIMEOUT');
      const polls = calls.filter((c) => c.method === 'GET').length;
      await vi.advanceTimersByTimeAsync(10 * 60 * 1000);
      expect(calls.filter((c) => c.method === 'GET')).toHaveLength(polls);
      task.cancel();                                                                 // descartar de la bandeja: no borra nada
      expect(task.state).toBe('canceled');
      expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    });

    it('stops polling with PROCESSING_TIMEOUT after 5 failed checks in a row', async () => {
      fake();
      FakeUpload.mode = 'succeed';
      const calls = mockFetch((url, method) => {
        if (url.endsWith('/video-uploads')) return Response.json(ticket(), { status: 201 });
        if (method === 'GET' && url.endsWith('/material')) return problem(503, 'UNAVAILABLE');
        return undefined;
      });
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('processing'));
      await vi.advanceTimersByTimeAsync(10 * 60 * 1000);
      expect(calls.filter((c) => c.method === 'GET')).toHaveLength(5);
      expect(task.state).toBe('processing');
      expect(task.error).toBe('PROCESSING_TIMEOUT');
    });

    it('ends as canceled when the item disappears while processing', async () => {
      fake();
      FakeUpload.mode = 'succeed';
      const empty = { courseId: 'c1', canEdit: true, sections: [] };
      mockFetch((url, method) => {
        if (url.endsWith('/video-uploads')) return Response.json(ticket(), { status: 201 });
        if (method === 'GET' && url.endsWith('/material')) return Response.json(empty);
        return undefined;
      });
      const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
      await vi.waitFor(() => expect(task.state).toBe('processing'));
      await vi.advanceTimersByTimeAsync(5_000);
      expect(task.state).toBe('canceled');
    });
  });

  it('derives a video content type from the extension when the browser gives none', () => {
    expect(videoContentType({ name: 'clase.MOV', type: '' })).toBe('video/quicktime');
    expect(videoContentType({ name: 'clase.mkv', type: 'application/octet-stream' })).toBe('video/x-matroska');
    expect(videoContentType({ name: 'x.bin', type: 'video/webm' })).toBe('video/webm');
  });
});
