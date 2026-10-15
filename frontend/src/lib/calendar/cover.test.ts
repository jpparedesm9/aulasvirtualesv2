import { COVER_MAX_BYTES, checkCover, uploadEventCover } from './cover';

describe('checkCover', () => {
  it('accepts JPG, PNG, WebP and AVIF up to 5 MB', () => {
    for (const type of ['image/jpeg', 'image/png', 'image/webp', 'image/avif']) expect(checkCover({ type, size: COVER_MAX_BYTES })).toBeNull();
  });
  it('rejects other types, empty files and files over 5 MB', () => {
    expect(checkCover({ type: 'image/svg+xml', size: 10 })).toBe('type');
    expect(checkCover({ type: 'image/gif', size: 10 })).toBe('type');
    expect(checkCover({ type: 'image/png', size: 0 })).toBe('size');
    expect(checkCover({ type: 'image/png', size: COVER_MAX_BYTES + 1 })).toBe('size');
  });
});

describe('uploadEventCover', () => {
  afterEach(() => vi.restoreAllMocks());

  it('asks for a ticket for the institution, PUTs with the ticket headers and completes', async () => {
    const calls: { url: string; method: string; body?: unknown; headers?: HeadersInit }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, method: init?.method ?? 'GET', body: typeof init?.body === 'string' ? JSON.parse(init.body) : init?.body, headers: init?.headers });
      if (url === '/bff/tenant/events/cover') return Response.json({ assetId: 'a b', uploadUrl: 'https://s3/put', headers: { 'Content-Type': 'image/webp', 'If-None-Match': '*' }, expiresAt: 'x' }, { status: 201 });
      if (url === 'https://s3/put') return new Response(null, { status: 200 });
      return Response.json({ id: 'a b', status: 'READY' });
    });
    const file = new File(['img'], 'p.webp', { type: 'image/webp' });
    await expect(uploadEventCover(file, null)).resolves.toEqual({ assetId: 'a b' });
    expect(calls[0]).toMatchObject({ method: 'POST', body: { courseId: null, filename: 'p.webp', contentType: 'image/webp', sizeBytes: 3 } });
    expect(calls[1]).toMatchObject({ method: 'PUT', url: 'https://s3/put', body: file, headers: { 'Content-Type': 'image/webp', 'If-None-Match': '*' } });
    expect(calls[2]).toMatchObject({ method: 'POST', url: '/bff/tenant/events/cover/a%20b/complete' });
  });

  it('fails without completing when the PUT is rejected', async () => {
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      urls.push(String(input));
      if (String(input) === '/bff/tenant/events/cover') return Response.json({ assetId: 'a1', uploadUrl: 'https://s3/put', headers: {}, expiresAt: 'x' }, { status: 201 });
      return new Response(null, { status: 403 });
    });
    await expect(uploadEventCover(new File(['img'], 'p.png', { type: 'image/png' }), 'c1')).rejects.toThrow('upload failed: 403');
    expect(urls).toEqual(['/bff/tenant/events/cover', 'https://s3/put']);
  });
});
