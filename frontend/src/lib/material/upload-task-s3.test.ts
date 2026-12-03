import type { S3VideoUploadTicket } from '@/lib/api/types';
import { createVideoUploadTask, isDirectVideoFile, type UploadState, type UploadTask } from './upload-task';
import { UploadNetworkError } from './upload-errors';

const { put } = vi.hoisted(() => ({ put: vi.fn() }));
vi.mock('./upload', () => ({ putWithProgress: put }));
vi.mock('tus-js-client', () => ({ Upload: class { constructor() { throw new Error('TUS no se usa en el camino S3'); } } }));

const s3Ticket = (itemId = 'i1'): S3VideoUploadTicket => ({ provider: 'S3', itemId, assetId: `a-${itemId}`, uploadUrl: `https://s3.test/put/${itemId}`,
  headers: { 'Content-Type': 'video/mp4', 'If-None-Match': '*' }, expiresAt: new Date(Date.now() + 600_000).toISOString() });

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
/** PUT que solo termina al abortar (rechaza con AbortError) o cuando se llama a `finish`. */
function heldPut() {
  let finish: () => void = () => undefined;
  put.mockImplementation((_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void, signal?: AbortSignal) =>
    new Promise<void>((resolve, reject) => {
      onProgress?.(40);
      finish = resolve;
      signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')));
    }));
  return { finish: () => finish() };
}

describe('createVideoUploadTask — S3', () => {
  beforeEach(() => { vi.restoreAllMocks(); put.mockReset(); });

  it('uploads straight to S3 with the signed headers and completes without polling', async () => {
    put.mockImplementation(async (_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void) => { onProgress?.(50); });
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json({ id: 'i1' }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    const seen = track(task);
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(seen).toEqual(['queued', 'uploading', 'done']);
    expect(put).toHaveBeenCalledWith('https://s3.test/put/i1', { 'Content-Type': 'video/mp4', 'If-None-Match': '*' }, task.file, expect.any(Function), expect.any(AbortSignal), expect.any(Function));
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual(['POST /bff/tenant/courses/c1/material/video-uploads', 'POST /bff/tenant/items/i1/video-upload/complete']);
    expect(task.progress).toBe(1);
    expect(task.resumable).toBe(false);
    expect(JSON.stringify(task)).not.toContain('s3.test');                 // la URL firmada no se serializa
  });

  it('pause does nothing on S3 and cancel aborts the PUT and deletes the item', async () => {
    heldPut();
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('uploading'));
    expect(task.progress).toBeCloseTo(0.4);
    task.pause();
    expect(task.state).toBe('uploading');
    task.cancel();
    expect(task.state).toBe('canceled');
    const signal = put.mock.calls[0]![4] as AbortSignal;
    expect(signal.aborted).toBe(true);
    await vi.waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined }));
    expect(calls.some((c) => c.url.endsWith('/video-upload/complete'))).toBe(false);
  });

  it('a lost answer after the PUT is verified with complete: the object is there, so the video is done', async () => {
    put.mockRejectedValue(new UploadNetworkError());
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json({ id: 'i1' }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(calls.filter((c) => c.url.endsWith('/video-upload/complete'))).toHaveLength(1);
  });

  it('a lost answer whose object is missing fails with UPLOAD_FAILED (not the completion code)', async () => {
    put.mockRejectedValue(new UploadNetworkError());
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? problem(422, 'ASSET_INVALID') : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('UPLOAD_FAILED');
  });

  it('a failed PUT is retried with a new item and the old one is deleted', async () => {
    put.mockRejectedValueOnce(new Error('upload failed: 403')).mockResolvedValueOnce(undefined);
    let tickets = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(++tickets === 1 ? 'i1' : 'i2'), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json({ id: 'i2' }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('UPLOAD_FAILED');
    task.retry();
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(task.itemId).toBe('i2');
    expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'DELETE', body: undefined });
    expect(calls.filter((c) => c.url.endsWith('/material/video-uploads'))).toHaveLength(2);
  });

  it('retry deletes the abandoned item BEFORE asking for a new ticket so its reserved quota is free', async () => {
    put.mockRejectedValueOnce(new Error('upload failed: 500')).mockResolvedValueOnce(undefined);
    let tickets = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(++tickets === 1 ? 'i1' : 'i2'), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json({ id: 'i2' }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    task.retry();
    await vi.waitFor(() => expect(task.state).toBe('done'));
    const order = calls.map((c) => `${c.method} ${c.url}`);
    expect(order.indexOf('DELETE /bff/tenant/items/i1')).toBeGreaterThan(-1);
    expect(order.indexOf('DELETE /bff/tenant/items/i1')).toBeLessThan(order.lastIndexOf('POST /bff/tenant/courses/c1/material/video-uploads'));
  });

  it('if only the completion failed, retry repeats just the completion and does not upload the file again', async () => {
    put.mockResolvedValue(undefined);
    let completes = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? (++completes === 1 ? new Response(null, { status: 503 }) : Response.json({ id: 'i1' })) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    task.retry();
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(put).toHaveBeenCalledTimes(1);
    expect(calls.filter((c) => c.url.endsWith('/material/video-uploads'))).toHaveLength(1);
    expect(calls.filter((c) => c.url.endsWith('/video-upload/complete'))).toHaveLength(2);
    expect(task.itemId).toBe('i1');
  });

  it('if the backend says the uploaded object is invalid, retry uploads again into a new item', async () => {
    put.mockResolvedValue(undefined);
    let tickets = 0;
    let completes = 0;
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(++tickets === 1 ? 'i1' : 'i2'), { status: 201 })
      : url.endsWith('/video-upload/complete') ? (++completes === 1 ? problem(422, 'ASSET_INVALID') : Response.json({ id: 'i2' })) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('ASSET_INVALID');
    task.retry();
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(put).toHaveBeenCalledTimes(2);
    expect(calls.filter((c) => c.url.endsWith('/material/video-uploads'))).toHaveLength(2);
    expect(task.itemId).toBe('i2');
  });

  it('a rejected completion fails with its code', async () => {
    put.mockResolvedValue(undefined);
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? problem(422, 'ASSET_INVALID') : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('ASSET_INVALID');
  });

  it('surfaces VIDEO_FORMAT_UNSUPPORTED when the backend refuses the format', async () => {
    mockFetch((url) => (url.endsWith('/material/video-uploads') ? problem(422, 'VIDEO_FORMAT_UNSUPPORTED') : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video('clase.mov', 'video/quicktime') });
    await vi.waitFor(() => expect(task.state).toBe('failed'));
    expect(task.error).toBe('VIDEO_FORMAT_UNSUPPORTED');
    expect(task.itemId).toBeNull();
    expect(put).not.toHaveBeenCalled();
  });
});

describe('isDirectVideoFile', () => {
  it.each([['a.mp4', ''], ['a.MP4', 'video/mp4'], ['a.webm', ''], ['a.bin', 'video/webm']])('accepts %s (%s)', (name, type) => {
    expect(isDirectVideoFile({ name, type })).toBe(true);
  });
  it.each([['a.mov', 'video/quicktime'], ['a.mkv', ''], ['a.avi', ''], ['a.m4v', '']])('rejects %s (%s)', (name, type) => {
    expect(isDirectVideoFile({ name, type })).toBe(false);
  });

  it('sendsTheDurationWhenCompleting', async () => {
    put.mockImplementation(async () => undefined);
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json({ id: 'i1' }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video(), durationSeconds: 754 });
    await vi.waitFor(() => expect(task.state).toBe('done'));
    const complete = calls.find((c) => c.url.endsWith('/video-upload/complete'))!;
    expect(complete.body).toEqual({ durationSeconds: 754 });
  });

  it('completesWithoutBodyWhenThereIsNoDuration', async () => {
    put.mockImplementation(async () => undefined);
    const calls = mockFetch((url) => (url.endsWith('/material/video-uploads') ? Response.json(s3Ticket(), { status: 201 })
      : url.endsWith('/video-upload/complete') ? Response.json({ id: 'i1' }) : undefined));
    const task = createVideoUploadTask({ courseId: 'c1', sectionId: 's1', file: video() });
    await vi.waitFor(() => expect(task.state).toBe('done'));
    expect(calls.find((c) => c.url.endsWith('/video-upload/complete'))!.body).toBeUndefined();
  });
});
