import { UnsupportedFileTypeError } from '@/lib/material/unsupported-file-type';
import { bankApi } from './api';
import { uploadQuestionImage } from './upload';

const file = (name: string, type: string) => new File(['x'], name, { type });

describe('uploadQuestionImage', () => {
  afterEach(() => vi.restoreAllMocks());

  it('ticket → PUT → cierre, con progreso', async () => {
    const calls: string[] = [];
    vi.spyOn(bankApi, 'requestImageUpload').mockImplementation(async (c, b) => { calls.push(`ticket:${c}:${b.contentType}`); return { assetId: 'a1', uploadUrl: 'https://s3/put', headers: {}, expiresAt: 'x' }; });
    vi.spyOn(bankApi, 'completeImage').mockImplementation(async (c, id) => { calls.push(`complete:${c}:${id}`); return { assetId: id, url: 'https://s3/get' }; });
    const put = vi.fn(async (_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void) => { calls.push('put'); onProgress?.(50); });
    const progress: number[] = [];
    const done = await uploadQuestionImage('c1', file('a.png', 'image/png'), { onProgress: (p) => progress.push(p), put });
    expect(calls).toEqual(['ticket:c1:image/png', 'put', 'complete:c1:a1']);
    expect(done).toEqual({ assetId: 'a1', url: 'https://s3/get' });
    expect(progress).toEqual([0, 50, 100]);
  });

  it('no cierra si el PUT falla', async () => {
    vi.spyOn(bankApi, 'requestImageUpload').mockResolvedValue({ assetId: 'a1', uploadUrl: 'u', headers: {}, expiresAt: 'x' });
    const complete = vi.spyOn(bankApi, 'completeImage');
    await expect(uploadQuestionImage('c1', file('a.png', 'image/png'), { put: async () => { throw new Error('boom'); } })).rejects.toThrow('boom');
    expect(complete).not.toHaveBeenCalled();
  });

  it('rechaza SVG y lo que no es imagen antes de pedir el ticket', async () => {
    const ticket = vi.spyOn(bankApi, 'requestImageUpload');
    await expect(uploadQuestionImage('c1', file('a.svg', 'image/svg+xml'))).rejects.toBeInstanceOf(UnsupportedFileTypeError);
    await expect(uploadQuestionImage('c1', file('a.pdf', 'application/pdf'))).rejects.toBeInstanceOf(UnsupportedFileTypeError);
    expect(ticket).not.toHaveBeenCalled();
  });
});
