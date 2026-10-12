import { forumApi } from './api';
import { MAX_ATTACHMENTS, MAX_ATTACHMENT_BYTES, checkAttachment, uploadForumAttachment } from './attachments';

const file = (name: string, type: string, size = 10) => { const f = new File(['x'], name, { type }); Object.defineProperty(f, 'size', { value: size }); return f; };

describe('checkAttachment', () => {
  it('accepts png jpeg webp gif pdf txt', () => {
    for (const [n, t] of [['a.png', 'image/png'], ['a.jpg', 'image/jpeg'], ['a.webp', 'image/webp'], ['a.gif', 'image/gif'], ['a.pdf', 'application/pdf'], ['a.txt', 'text/plain']] as const) {
      expect(checkAttachment(file(n, t))).toBeNull();
    }
  });
  it('rejects video, svg and unknown types', () => {
    expect(checkAttachment(file('v.mp4', 'video/mp4'))).toBe('type');
    expect(checkAttachment(file('v.svg', 'image/svg+xml'))).toBe('type');
    expect(checkAttachment(file('v.mov', ''))).toBe('type');
  });
  it('rejects files over 10 MiB and empty files', () => {
    expect(checkAttachment(file('a.pdf', 'application/pdf', MAX_ATTACHMENT_BYTES + 1))).toBe('size');
    expect(checkAttachment(file('a.pdf', 'application/pdf', MAX_ATTACHMENT_BYTES))).toBeNull();
    expect(checkAttachment(file('a.pdf', 'application/pdf', 0))).toBe('size');
  });
  it('limits to five attachments', () => { expect(MAX_ATTACHMENTS).toBe(5); });
});

describe('uploadForumAttachment', () => {
  afterEach(() => vi.restoreAllMocks());
  it('runs ticket, PUT with progress and complete, returning the asset id', async () => {
    const calls: string[] = [];
    vi.spyOn(forumApi, 'requestAttachment').mockImplementation(async (c, b) => { calls.push(`ticket:${c}:${b.contentType}`); return { assetId: 'a1', uploadUrl: 'https://s3/put', headers: { 'content-type': 'image/png' }, expiresAt: 'x' }; });
    vi.spyOn(forumApi, 'completeAttachment').mockImplementation(async (c, id) => { calls.push(`complete:${c}:${id}`); return { assetId: id, filename: 'a.png', contentType: 'image/png', sizeBytes: 10 }; });
    const put = vi.fn(async (_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void) => { calls.push('put'); onProgress?.(50); });
    const progress: number[] = [];
    const done = await uploadForumAttachment('c1', file('a.png', 'image/png'), { onProgress: (p) => progress.push(p), put });
    expect(calls).toEqual(['ticket:c1:image/png', 'put', 'complete:c1:a1']);
    expect(done.assetId).toBe('a1');
    expect(progress).toEqual([0, 50, 100]);
  });
  it('does not complete when the PUT fails', async () => {
    vi.spyOn(forumApi, 'requestAttachment').mockResolvedValue({ assetId: 'a1', uploadUrl: 'u', headers: {}, expiresAt: 'x' });
    const complete = vi.spyOn(forumApi, 'completeAttachment');
    await expect(uploadForumAttachment('c1', file('a.png', 'image/png'), { put: async () => { throw new Error('boom'); } })).rejects.toThrow('boom');
    expect(complete).not.toHaveBeenCalled();
  });
  it('refuses an invalid file before asking for a ticket', async () => {
    const ticket = vi.spyOn(forumApi, 'requestAttachment');
    await expect(uploadForumAttachment('c1', file('v.mp4', 'video/mp4'))).rejects.toThrow();
    expect(ticket).not.toHaveBeenCalled();
  });
});
