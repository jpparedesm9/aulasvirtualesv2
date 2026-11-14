import { UnsupportedFileTypeError } from '@/lib/material/unsupported-file-type';
import { scormApi } from './api';
import { packageProblem, uploadScormPackage } from './upload';

const file = (name: string, type: string, content = 'x') => new File([content], name, { type });

describe('uploadScormPackage', () => {
  afterEach(() => vi.restoreAllMocks());

  it('uploadsThroughTheTicketAndCompletes', async () => {
    const calls: string[] = [];
    vi.spyOn(scormApi, 'requestUpload').mockImplementation(async (c, i, b) => { calls.push(`ticket:${c}:${i}:${b.contentType}:${b.sizeBytes}`); return { assetId: 'a1', uploadUrl: 'https://s3/put', headers: {}, expiresAt: 'x' }; });
    const pkg = { id: 'p1', status: 'PROCESSING' } as never;
    vi.spyOn(scormApi, 'completeUpload').mockImplementation(async (c, i, id) => { calls.push(`complete:${c}:${i}:${id}`); return pkg; });
    const put = vi.fn(async (_u: string, _h: Record<string, string>, _b: Blob, onProgress?: (p: number) => void) => { calls.push('put'); onProgress?.(50); onProgress?.(100); });
    const progress: number[] = [];
    const done = await uploadScormPackage('c1', 'i1', file('curso.zip', 'application/zip'), { onProgress: (p) => progress.push(p), put });
    expect(calls).toEqual(['ticket:c1:i1:application/zip:1', 'put', 'complete:c1:i1:a1']);
    expect(done).toBe(pkg);
    expect(progress).toEqual([0, 50, 99, 100]);
  });

  it('un .zip sin tipo del navegador se reconoce por la extensión', async () => {
    const ticket = vi.spyOn(scormApi, 'requestUpload').mockResolvedValue({ assetId: 'a1', uploadUrl: 'u', headers: {}, expiresAt: 'x' });
    vi.spyOn(scormApi, 'completeUpload').mockResolvedValue({} as never);
    await uploadScormPackage('c1', 'i1', file('curso.zip', ''), { put: async () => {} });
    expect(ticket).toHaveBeenCalledWith('c1', 'i1', expect.objectContaining({ contentType: 'application/zip' }));
  });

  it('rejectsNonZip', async () => {
    const ticket = vi.spyOn(scormApi, 'requestUpload');
    await expect(uploadScormPackage('c1', 'i1', file('a.pdf', 'application/pdf'))).rejects.toBeInstanceOf(UnsupportedFileTypeError);
    await expect(uploadScormPackage('c1', 'i1', file('a.rar', 'application/vnd.rar'))).rejects.toBeInstanceOf(UnsupportedFileTypeError);
    expect(ticket).not.toHaveBeenCalled();
  });

  it('no cierra si el PUT falla ni si se cancela justo al terminarlo', async () => {
    vi.spyOn(scormApi, 'requestUpload').mockResolvedValue({ assetId: 'a1', uploadUrl: 'u', headers: {}, expiresAt: 'x' });
    const complete = vi.spyOn(scormApi, 'completeUpload');
    await expect(uploadScormPackage('c1', 'i1', file('a.zip', 'application/zip'), { put: async () => { throw new Error('boom'); } })).rejects.toThrow('boom');
    const controller = new AbortController();
    await expect(uploadScormPackage('c1', 'i1', file('a.zip', 'application/zip'), { signal: controller.signal, put: async () => { controller.abort(); } })).rejects.toMatchObject({ name: 'AbortError' });
    expect(complete).not.toHaveBeenCalled();
  });
});

describe('packageProblem', () => {
  it('comprueba el tipo y el máximo de la institución', () => {
    expect(packageProblem(file('a.zip', 'application/zip'), 10)).toBeNull();
    expect(packageProblem(file('a.zip', 'application/x-zip-compressed'))).toBeNull();
    expect(packageProblem(file('a.pdf', 'application/pdf'), 10)).toBe('type');
    expect(packageProblem(file('a.zip', 'application/zip', 'x'.repeat(11)), 10)).toBe('size');
  });
});
