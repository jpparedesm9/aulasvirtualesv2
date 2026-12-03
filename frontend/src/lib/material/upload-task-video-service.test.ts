import type { VideoServiceVideoUploadTicket } from '@/lib/api/types';
import { createVideoUploadTask, videoContentType, type UploadState, type UploadTask } from './upload-task';
import { UploadNetworkError, UploadRejectedError } from './upload-errors';

const { put } = vi.hoisted(() => ({ put: vi.fn() }));
vi.mock('./upload', () => ({ putWithProgress: put }));
vi.mock('tus-js-client', () => ({ Upload: class { constructor() { throw new Error('TUS no se usa con el servicio de vídeo'); } } }));

const SIGNED = 'https://bucket.example.test/put/obj?X-Amz-Signature=secreto';
const ticket = (opts: { itemId?: string; url?: string; expiresInMs?: number; type?: string } = {}): VideoServiceVideoUploadTicket => ({
  provider: 'VIDEO_SERVICE', itemId: opts.itemId ?? 'i1', videoId: `v-${opts.itemId ?? 'i1'}`, uploadUrl: opts.url ?? SIGNED,
  headers: { 'Content-Type': opts.type ?? 'video/mp4' }, expiresAt: new Date(Date.now() + (opts.expiresInMs ?? 3_600_000)).toISOString(),
});
const itemView = (status: string, id = 'i1') => ({ id, video: { videoId: `v-${id}`, provider: 'VIDEO_SERVICE', externalId: 'vid_1', status, durationSeconds: null, thumbnailUrl: null, embedUrl: null } });
const material = (status: string, id = 'i1') => ({ sections: [{ id: 's1', items: [itemView(status, id)] }] });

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
const video = (name = 'Clase_1.mp4', type = 'video/mp4') => new File(['x'.repeat(10)], name, { type });
const settle = () => vi.advanceTimersByTimeAsync(20);
const completes = (calls: Call[]) => calls.filter((c) => c.url.endsWith('/video-upload/complete'));

describe('createVideoUploadTask — VIDEO_SERVICE', () => {
  beforeEach(() => { vi.restoreAllMocks(); put.mockReset(); vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] }); });
  afterEach(() => vi.useRealTimers());

  it('states queued→uploading→processing→done', async () => {
    put.mockImplementation(async (_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void) => { onProgress?.(50); });
    let gets = 0;
    const calls = mockFetch((url, method) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING'))
        : method === 'GET' && url.endsWith('/material') ? Response.json(material(++gets >= 2 ? 'READY' : 'PROCESSING')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    const seen = track(task);
    await settle();
    expect(task.state).toBe('processing');
    expect(task.resumable).toBe(false);
    await vi.advanceTimersByTimeAsync(5_000);
    expect(task.state).toBe('processing');
    await vi.advanceTimersByTimeAsync(5_000);
    expect(task.state).toBe('done');
    expect(seen).toEqual(['queued', 'uploading', 'processing', 'done']);
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual(['POST /bff/tenant/courses/c1/material/video-uploads', 'POST /bff/tenant/items/i1/video-upload/complete',
      'GET /bff/tenant/courses/c1/material', 'GET /bff/tenant/courses/c1/material']);
  });

  it('renewsBeforePutWhenExpiring', async () => {
    put.mockResolvedValue(undefined);
    const renewed = 'https://bucket.example.test/put/obj?X-Amz-Signature=nueva';
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket({ expiresInMs: 60_000 }), { status: 201 })
      : url.endsWith('/video-upload/renew') ? Response.json(ticket({ url: renewed }))
        : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('processing');
    expect(put).toHaveBeenCalledTimes(1);
    expect(put.mock.calls[0]![0]).toBe(renewed);
    const order = calls.map((c) => `${c.method} ${c.url}`);
    expect(order.slice(0, 3)).toEqual(['POST /bff/tenant/courses/c1/material/video-uploads', 'POST /bff/tenant/items/i1/video-upload/renew', 'POST /bff/tenant/items/i1/video-upload/complete']);
  });

  it('does not renew when the ticket has more than 5 minutes left', async () => {
    put.mockResolvedValue(undefined);
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket({ expiresInMs: 600_000 }), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('processing');
    expect(calls.some((c) => c.url.endsWith('/video-upload/renew'))).toBe(false);
  });

  it('a renewal refused as expired fails with its code and uploads nothing', async () => {
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket({ expiresInMs: 1_000 }), { status: 201 })
      : url.endsWith('/video-upload/renew') ? problem(410, 'VIDEO_UPLOAD_EXPIRED') : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('failed');
    expect(task.error).toBe('VIDEO_UPLOAD_EXPIRED');
    expect(put).not.toHaveBeenCalled();
  });

  it('completeRetriesOn409ThenProcessing', async () => {
    put.mockResolvedValue(undefined);
    const calls = mockFetch((url, method) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? problem(409, 'VIDEO_UPLOAD_NOT_VISIBLE')
        : method === 'GET' && url.endsWith('/material') ? Response.json(material('PROCESSING')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(completes(calls)).toHaveLength(1);
    expect(task.state).toBe('uploading');
    for (let i = 0; i < 4; i++) await vi.advanceTimersByTimeAsync(3_000);
    expect(completes(calls)).toHaveLength(5);
    expect(task.state).toBe('uploading');
    await vi.advanceTimersByTimeAsync(3_000);
    expect(completes(calls)).toHaveLength(6);                       // 1 intento + 5 reintentos, 3 s entre cada uno
    expect(task.state).toBe('processing');                          // el cron del servicio completará y llegará el webhook
    expect(task.error).toBeUndefined();
    await vi.advanceTimersByTimeAsync(30_000);
    expect(completes(calls)).toHaveLength(6);                       // no se insiste más: solo se sondea el material
    expect(calls.some((c) => c.method === 'GET' && c.url.endsWith('/material'))).toBe(true);
  });

  it('a 409 that clears on a later attempt goes on to processing', async () => {
    put.mockResolvedValue(undefined);
    let n = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? (++n <= 2 ? problem(409, 'VIDEO_UPLOAD_NOT_VISIBLE') : Response.json(itemView('PROCESSING'))) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    await vi.advanceTimersByTimeAsync(3_000);
    await vi.advanceTimersByTimeAsync(3_000);
    expect(task.state).toBe('processing');
    expect(completes(calls)).toHaveLength(3);
  });

  it('fails with PROCESSING_FAILED when complete answers 200 with video.status FAILED', async () => {
    put.mockResolvedValue(undefined);
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('FAILED')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('failed');
    expect(task.error).toBe('PROCESSING_FAILED');
    await vi.advanceTimersByTimeAsync(10_000);
    expect(calls.some((c) => c.method === 'GET')).toBe(false);      // sin sondeo
  });

  it('putSendsExactHeaders', async () => {
    put.mockResolvedValue(undefined);
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket({ type: 'video/quicktime' }), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video('Clase.MOV', 'video/QuickTime'), durationSeconds: 754 });
    await settle();
    expect(put).toHaveBeenCalledWith(SIGNED, { 'Content-Type': 'video/quicktime' }, task.file, expect.any(Function), expect.any(AbortSignal), expect.any(Function));
    expect(Object.keys(put.mock.calls[0]![1] as object)).toEqual(['Content-Type']);
    expect(calls[0]!.body).toEqual({ sectionId: 's1', title: 'Clase', filename: 'Clase.MOV', sizeBytes: 10, contentType: 'video/quicktime', durationSeconds: 754 });
    expect(completes(calls)[0]!.body).toEqual({ durationSeconds: 754 });
  });

  it('jsonStringifyHidesUploadUrl', async () => {
    put.mockImplementation(() => new Promise<void>(() => {}));
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('uploading');
    const json = JSON.stringify(task);
    expect(json).not.toContain('bucket.example.test');
    expect(json).not.toContain('X-Amz');
    expect(json).not.toContain('Content-Type');
  });

  it('cancelDeletesItem', async () => {
    put.mockImplementation((_u: string, _h: Record<string, string>, _b: Blob, _p?: (n: number) => void, signal?: AbortSignal) =>
      new Promise<void>((_resolve, reject) => { signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError'))); }));
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('uploading');
    task.cancel();
    expect(task.state).toBe('canceled');
    expect((put.mock.calls[0]![4] as AbortSignal).aborted).toBe(true);
    await settle();
    expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined });
    expect(completes(calls)).toHaveLength(0);
  });

  it('cancel while processing only stops following it and deletes nothing', async () => {
    put.mockResolvedValue(undefined);
    const calls = mockFetch((url, method) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING'))
        : method === 'GET' ? Response.json(material('PROCESSING')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('processing');
    task.cancel();
    await settle();
    expect(task.state).toBe('canceled');
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
  });

  it('a lost answer after the PUT is verified with complete: the object is there, so it goes on to processing', async () => {
    put.mockRejectedValue(new UploadNetworkError());
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    const seen = track(task);
    await settle();
    expect(task.state).toBe('processing');
    expect(task.error).toBeUndefined();
    expect(seen).not.toContain('failed');
    expect(completes(calls)).toHaveLength(1);
  });

  it('a network error whose object never reached the bucket fails with UPLOAD_FAILED, and retry uploads again', async () => {
    put.mockRejectedValueOnce(new UploadNetworkError()).mockResolvedValueOnce(undefined);
    let tickets = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket({ itemId: ++tickets === 1 ? 'i1' : 'i2' }), { status: 201 })
      : url.endsWith('/items/i1/video-upload/complete') ? problem(409, 'VIDEO_UPLOAD_NOT_VISIBLE')
        : url.endsWith('/items/i2/video-upload/complete') ? Response.json(itemView('PROCESSING', 'i2')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    for (let i = 0; i < 3; i++) await vi.advanceTimersByTimeAsync(3_000);
    expect(task.state).toBe('failed');
    expect(task.error).toBe('UPLOAD_FAILED');
    expect(completes(calls).length).toBeGreaterThanOrEqual(2);       // verificó antes de mostrar el error
    task.retry();
    await settle();
    expect(task.state).toBe('processing');
    expect(task.itemId).toBe('i2');
    expect(put).toHaveBeenCalledTimes(2);
  });

  it('a refusal from storage fails at once, without asking complete', async () => {
    put.mockRejectedValue(new UploadRejectedError(403));
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('failed');
    expect(task.error).toBe('UPLOAD_FAILED');
    expect(completes(calls)).toHaveLength(0);
  });

  it('offline when the PUT breaks: it keeps uploading state until the connection returns, then verifies', async () => {
    put.mockRejectedValue(new UploadNetworkError());
    const online = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('uploading');
    expect(task.error).toBe('WAITING_CONNECTION');
    expect(completes(calls)).toHaveLength(0);
    online.mockReturnValue(true);
    window.dispatchEvent(new Event('online'));
    await settle();
    expect(task.state).toBe('processing');
    expect(task.error).toBeUndefined();
    expect(completes(calls)).toHaveLength(1);
  });

  it('progress reaches 1 once every byte is sent, before the answer', async () => {
    let progressAtAnswer = -1;
    let taskRef: UploadTask | null = null;
    put.mockImplementation(async (_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void, _s?: AbortSignal, onSent?: () => void) => {
      onProgress?.(100);
      onSent?.();
      progressAtAnswer = taskRef!.progress;
    });
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING')) : undefined));
    taskRef = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(progressAtAnswer).toBe(1);
  });

  it('retry after a failed PUT deletes the item and starts again', async () => {
    put.mockRejectedValueOnce(new Error('upload failed: 403')).mockResolvedValueOnce(undefined);
    let tickets = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket({ itemId: ++tickets === 1 ? 'i1' : 'i2' }), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING', 'i2')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.state).toBe('failed');
    expect(task.error).toBe('UPLOAD_FAILED');
    task.retry();
    await settle();
    expect(task.state).toBe('processing');
    expect(task.itemId).toBe('i2');
    const order = calls.map((c) => `${c.method} ${c.url}`);
    expect(order.indexOf('DELETE /bff/tenant/items/i1')).toBeGreaterThan(-1);
    expect(order.indexOf('DELETE /bff/tenant/items/i1')).toBeLessThan(order.lastIndexOf('POST /bff/tenant/courses/c1/material/video-uploads'));
  });

  it('retry after PROCESSING_FAILED uploads again into a new item', async () => {
    put.mockResolvedValue(undefined);
    let tickets = 0;
    let n = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket({ itemId: ++tickets === 1 ? 'i1' : 'i2' }), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(++n === 1 ? itemView('FAILED') : itemView('PROCESSING', 'i2')) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await settle();
    expect(task.error).toBe('PROCESSING_FAILED');
    task.retry();
    await settle();
    expect(task.state).toBe('processing');
    expect(put).toHaveBeenCalledTimes(2);
    expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined });
  });
});

describe('videoContentType', () => {
  it.each([
    ['a.mp4', '', 'video/mp4'], ['a.M4V', '', 'video/x-m4v'], ['a.mov', '', 'video/quicktime'], ['a.webm', '', 'video/webm'],
    ['a.mkv', '', 'video/x-matroska'], ['a.avi', '', 'video/x-msvideo'], ['a.wmv', '', 'video/x-ms-wmv'], ['a.mpg', '', 'video/mpeg'],
    ['a.mpeg', '', 'video/mpeg'], ['a.ts', '', 'video/mp2t'], ['a.3gp', '', 'video/3gpp'], ['a.raro', '', 'video/mp4'],
    ['a.mov', 'Video/QuickTime', 'video/quicktime'],
  ])('%s (%s) → %s', (name, type, expected) => {
    expect(videoContentType({ name, type })).toBe(expected);
  });
});
