import { uploadAsset } from './upload';

const TICKET = { assetId: 'a1', uploadUrl: 'https://s3.test/aulas/t/x/pub/2026/a1?sig=1', headers: { 'Content-Type': 'image/png', 'If-None-Match': '*' }, expiresAt: '2026-10-06T00:10:00Z' };

describe('uploadAsset', () => {
  afterEach(() => vi.restoreAllMocks());

  it('requests a ticket, PUTs with the signed headers and completes', async () => {
    const calls: { url: string; method: string; headers: Record<string, string> }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, method: init?.method ?? 'GET', headers: Object.fromEntries(new Headers(init?.headers).entries()) });
      if (url.endsWith('/bff/tenant/assets/uploads')) return Response.json(TICKET);
      if (url.startsWith('https://s3.test/')) return new Response(null, { status: 200 });
      if (url.endsWith('/bff/tenant/assets/a1/complete')) return Response.json({ id: 'a1', url: 'https://s3.test/aulas/t/x/pub/2026/a1', status: 'READY' });
      throw new Error(url);
    });
    const file = new File([new Uint8Array([1, 2, 3])], 'logo.png', { type: 'image/png' });
    const progress: number[] = [];
    const asset = await uploadAsset(file, 'PUBLIC', (p) => progress.push(p));
    expect(asset.id).toBe('a1');
    expect(calls[1]).toMatchObject({ method: 'PUT', headers: { 'content-type': 'image/png', 'if-none-match': '*' } });
    expect(progress.at(-1)).toBe(100);
  });

  it('does not complete the asset when the PUT fails', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/uploads')) return Response.json(TICKET);
      return new Response(null, { status: 403 });
    });
    const file = new File([new Uint8Array([1])], 'logo.png', { type: 'image/png' });
    await expect(uploadAsset(file, 'PUBLIC')).rejects.toThrow('upload failed: 403');
    expect(spy.mock.calls.some(([u]) => String(u).endsWith('/complete'))).toBe(false);
  });
});
