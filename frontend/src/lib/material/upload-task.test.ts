import type { VideoServiceVideoUploadTicket } from '@/lib/api/types';
import { createVideoUploadTask, type UploadState, type UploadTask } from './upload-task';

/**
 * File: upload-task.test.ts
 *
 * Lifecycle of an upload task that does not depend on the destination (creation, cancel, retry, polling). The video service ticket is
 * the fixture because it goes through every state. The specifics of each destination live in `upload-task-s3.test.ts` and
 * `upload-task-video-service.test.ts`.
 */

const { put } = vi.hoisted(() => ({ put: vi.fn() }));
vi.mock('./upload', () => ({ putWithProgress: put }));

const SIGNED = 'https://bucket.example.test/put/obj?X-Amz-Signature=secret';
const ticket = (itemId = 'i1', expiresInMs = 3_600_000): VideoServiceVideoUploadTicket => ({
  provider: 'VIDEO_SERVICE', itemId, videoId: `v-${itemId}`, uploadUrl: SIGNED, headers: { 'Content-Type': 'video/mp4' },
  expiresAt: new Date(Date.now() + expiresInMs).toISOString(),
});
const itemView = (status: string, id = 'i1') => ({ id, video: { videoId: `v-${id}`, provider: 'VIDEO_SERVICE', externalId: 'vid_1', status, durationSeconds: null, thumbnailUrl: null, embedUrl: null } });
const material = (status: string, id = 'i1') => ({ sections: [{ id: 's1', items: [itemView(status, id)] }] });

type Call = { url: string; method: string; body: unknown };
function mockFetch(route: (url: string, method: string) => Response | Promise<Response> | undefined): Call[] {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return (await route(url, method)) ?? new Response(null, { status: 204 });
  });
  return calls;
}
/** Happy path: ticket, «complete» in PROCESSING and the material answered by `poll`. */
const service = (poll: () => Response | Promise<Response> = () => Response.json(material('PROCESSING'))) => mockFetch((url, method) => (
  url.endsWith('/material/video-uploads') ? Response.json(ticket(), { status: 201 })
    : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING'))
      : method === 'GET' && url.endsWith('/material') ? poll() : undefined));
const problem = (status: number, code: string) => Response.json({ status, code, detail: code }, { status, headers: { 'content-type': 'application/problem+json' } });
function track(task: UploadTask) {
  const seen: UploadState[] = [task.state];
  task.subscribe((t) => { if (seen.at(-1) !== t.state) seen.push(t.state); });
  return seen;
}
const start = (block?: 'LIVE') => createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: new File(['x'.repeat(10)], 'Clase_1.mp4', { type: 'video/mp4' }), block });
const settle = () => vi.advanceTimersByTimeAsync(20);
const creations = (calls: Call[]) => calls.filter((c) => c.url.endsWith('/material/video-uploads'));
const deletes = (calls: Call[]) => calls.filter((c) => c.method === 'DELETE');
const gets = (calls: Call[]) => calls.filter((c) => c.method === 'GET');
const pendingPut = () => put.mockImplementation(() => new Promise<void>(() => {}));

describe('createVideoUploadTask — lifecycle', () => {
  beforeEach(() => { vi.restoreAllMocks(); put.mockReset(); put.mockResolvedValue(undefined); vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] }); });
  afterEach(() => vi.useRealTimers());

  it('creates the video in the given block', async () => {
    pendingPut();
    const calls = service();
    start('LIVE');
    await settle();
    expect(creations(calls)[0]!.body).toEqual({ sectionId: 's1', title: 'Clase 1', filename: 'Clase_1.mp4', sizeBytes: 10, contentType: 'video/mp4', block: 'LIVE' });
  });

  it('fails with the API code when the video cannot be created, and retry starts from scratch', async () => {
    let n = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? (++n === 1 ? problem(409, 'MEDIA_NOT_CONFIGURED') : Response.json(ticket(), { status: 201 }))
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING')) : undefined));
    const task = start();
    await settle();
    expect(task.state).toBe('failed');
    expect(task.error).toBe('MEDIA_NOT_CONFIGURED');
    expect(task.itemId).toBeNull();
    expect(put).not.toHaveBeenCalled();
    task.retry();
    await settle();
    expect(task.state).toBe('processing');
    expect(creations(calls)).toHaveLength(2);
    expect(deletes(calls)).toHaveLength(0);
  });

  it('fails with PROCESSING_FAILED when polling finds the video FAILED', async () => {
    service(() => Response.json(material('FAILED')));
    const task = start();
    await settle();
    await vi.advanceTimersByTimeAsync(5_000);
    expect(task.state).toBe('failed');
    expect(task.error).toBe('PROCESSING_FAILED');
  });

  it('cancelled before starting, it never asks for a ticket', async () => {
    const calls = service();
    const task = start();
    task.cancel();
    await settle();
    expect(task.state).toBe('canceled');
    expect(calls).toHaveLength(0);
    expect(put).not.toHaveBeenCalled();
  });

  it('cancelled while the item is being created, it deletes the orphan item', async () => {
    let answer: (r: Response) => void = () => undefined;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? new Promise<Response>((r) => { answer = r; }) : undefined));
    const task = start();
    await settle();
    task.cancel();
    answer(Response.json(ticket(), { status: 201 }));
    await settle();
    expect(task.state).toBe('canceled');
    expect(put).not.toHaveBeenCalled();
    expect(deletes(calls).map((c) => c.url)).toEqual(['/bff/tenant/items/i1']);
  });

  it('cancel while the ticket is being renewed never starts the PUT and deletes the item', async () => {
    let answer: (r: Response) => void = () => undefined;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket('i1', 1_000), { status: 201 })
      : url.endsWith('/video-upload/renew') ? new Promise<Response>((r) => { answer = r; }) : undefined));
    const task = start();
    await settle();
    task.cancel();
    answer(Response.json(ticket()));
    await settle();
    expect(task.state).toBe('canceled');
    expect(put).not.toHaveBeenCalled();
    expect(deletes(calls)).toHaveLength(1);
  });

  it.each([[403, 'FORBIDDEN'], [404, 'NOT_FOUND'], [409, 'CONFLICT']])('a renewal answered %i fails with its code, and retry uploads again', async (status, code) => {
    let n = 0;
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(++n === 1 ? ticket('i1', 1_000) : ticket('i2'), { status: 201 })
      : url.endsWith('/video-upload/renew') ? problem(status, code)
        : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING', 'i2')) : undefined));
    const task = start();
    await settle();
    expect(task.state).toBe('failed');
    expect(task.error).toBe(code);
    expect(put).not.toHaveBeenCalled();
    task.retry();
    await settle();
    expect(task.state).toBe('processing');
    expect(task.itemId).toBe('i2');
  });

  it('a poll answered after cancel does not change the state', async () => {
    let answer: (r: Response) => void = () => undefined;
    const calls = service(() => new Promise<Response>((r) => { answer = r; }));
    const task = start();
    const seen = track(task);
    await settle();
    await vi.advanceTimersByTimeAsync(5_000);
    task.cancel();
    answer(Response.json(material('READY')));
    await settle();
    expect(task.state).toBe('canceled');
    expect(seen).not.toContain('done');
    await vi.advanceTimersByTimeAsync(60_000);
    expect(gets(calls)).toHaveLength(1);
  });

  it('a double retry behaves as a single one', async () => {
    put.mockRejectedValueOnce(new Error('upload failed: 403'));
    let n = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(ticket(++n === 1 ? 'i1' : 'i2'), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json(itemView('PROCESSING', 'i2')) : undefined));
    const task = start();
    await settle();
    expect(task.state).toBe('failed');
    task.retry();
    task.retry();
    await settle();
    expect(creations(calls)).toHaveLength(2);
    expect(deletes(calls)).toHaveLength(1);
    expect(put).toHaveBeenCalledTimes(2);
  });

  it('discarding a failed upload deletes the item and never exposes the signed URL', async () => {
    put.mockRejectedValue(new Error(`upload failed: ${SIGNED}`));
    const log = vi.spyOn(console, 'error');
    const calls = service();
    const task = start();
    await settle();
    expect(task.state).toBe('failed');
    expect(task.error).toBe('UPLOAD_FAILED');
    expect(JSON.stringify(task)).not.toContain('X-Amz');
    task.cancel();
    await settle();
    expect(task.state).toBe('canceled');
    expect(deletes(calls).map((c) => c.url)).toEqual(['/bff/tenant/items/i1']);
    expect(log).not.toHaveBeenCalled();
  });

  it('stops notifying a listener once it unsubscribes', async () => {
    pendingPut();
    service();
    const task = start();
    const listener = vi.fn();
    const off = task.subscribe(listener);
    await settle();
    expect(listener).toHaveBeenCalled();
    listener.mockClear();
    off();
    task.cancel();
    expect(listener).not.toHaveBeenCalled();
  });

  it('stops polling after 2 hours with PROCESSING_TIMEOUT, still in processing', async () => {
    const calls = service();
    const task = start();
    await settle();
    await vi.advanceTimersByTimeAsync(2 * 60 * 60 * 1000 + 30_000);
    expect(task.state).toBe('processing');
    expect(task.error).toBe('PROCESSING_TIMEOUT');
    const polled = gets(calls).length;
    await vi.advanceTimersByTimeAsync(60_000);
    expect(gets(calls)).toHaveLength(polled);
  });

  it('gives up after 5 failed polls in a row', async () => {
    const calls = service(() => problem(500, 'INTERNAL'));
    const task = start();
    await settle();
    await vi.advanceTimersByTimeAsync(120_000);
    expect(task.error).toBe('PROCESSING_TIMEOUT');
    expect(gets(calls)).toHaveLength(5);
  });

  it('moves to canceled if the item disappears while processing', async () => {
    const calls = service(() => Response.json({ sections: [{ id: 's1', items: [] }] }));
    const task = start();
    await settle();
    await vi.advanceTimersByTimeAsync(5_000);
    expect(task.state).toBe('canceled');
    expect(deletes(calls)).toHaveLength(0);
  });
});
