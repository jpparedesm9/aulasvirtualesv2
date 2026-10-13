import { assignmentApi } from './api';
import { uploadSubmissionFile } from './upload';

const file = (name: string, type: string) => new File(['x'], name, { type });

describe('uploadSubmissionFile', () => {
  afterEach(() => vi.restoreAllMocks());

  it('runs ticket, PUT with progress and complete against the assignment', async () => {
    const calls: string[] = [];
    vi.spyOn(assignmentApi, 'requestUpload').mockImplementation(async (c, i, b) => { calls.push(`ticket:${c}:${i}:${b.contentType}`); return { assetId: 'a1', uploadUrl: 'https://s3/put', headers: {}, expiresAt: 'x' }; });
    vi.spyOn(assignmentApi, 'completeUpload').mockImplementation(async (c, i, id) => { calls.push(`complete:${c}:${i}:${id}`); return { assetId: id, filename: 'a.pdf', contentType: 'application/pdf', sizeBytes: 1 }; });
    const put = vi.fn(async (_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void) => { calls.push('put'); onProgress?.(50); });
    const progress: number[] = [];
    const done = await uploadSubmissionFile('c1', 'i1', file('a.pdf', 'application/pdf'), { onProgress: (p) => progress.push(p), put });
    expect(calls).toEqual(['ticket:c1:i1:application/pdf', 'put', 'complete:c1:i1:a1']);
    expect(done.assetId).toBe('a1');
    expect(progress).toEqual([0, 50, 100]);
  });

  it('does not complete when the PUT fails', async () => {
    vi.spyOn(assignmentApi, 'requestUpload').mockResolvedValue({ assetId: 'a1', uploadUrl: 'u', headers: {}, expiresAt: 'x' });
    const complete = vi.spyOn(assignmentApi, 'completeUpload');
    await expect(uploadSubmissionFile('c1', 'i1', file('a.pdf', 'application/pdf'), { put: async () => { throw new Error('boom'); } })).rejects.toThrow('boom');
    expect(complete).not.toHaveBeenCalled();
  });

  it('refuses SVG before asking for a ticket', async () => {
    const ticket = vi.spyOn(assignmentApi, 'requestUpload');
    await expect(uploadSubmissionFile('c1', 'i1', file('a.svg', 'image/svg+xml'))).rejects.toThrow();
    expect(ticket).not.toHaveBeenCalled();
  });
});
