import type { SiteContent } from '@/lib/site/types';
import { saveDraftOnExit } from './home-api';

const small: SiteContent = { schemaVersion: 1, blocks: [{ id: 'b1', type: 'richText', props: { markdown: { es: 'hola' } } }] };
const big: SiteContent = { schemaVersion: 1, blocks: [{ id: 'b1', type: 'richText', props: { markdown: { es: 'x'.repeat(70_000) } } }] };
const problem = (status: number, code: string) => Response.json({ status, code }, { status, headers: { 'content-type': 'application/problem+json' } });

describe('saveDraftOnExit', () => {
  afterEach(() => vi.restoreAllMocks());

  it('sends a small body with keepalive through the BFF client', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ draftVersion: 2 }));
    saveDraftOnExit(small, 3);
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    const [url, init] = fetchMock.mock.calls[0]!;
    expect(url).toBe('/bff/tenant/site/home/draft');
    expect(init).toMatchObject({ method: 'PUT', keepalive: true });
    expect(JSON.parse(init!.body as string)).toEqual({ expectedVersion: 3, content: small });
  });

  it('sends a body over the keepalive limit (64 KiB) without keepalive, so the browser does not reject it', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ draftVersion: 2 }));
    saveDraftOnExit(big, 3);
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    expect(fetchMock.mock.calls[0]![1]!.keepalive).toBeFalsy();
    expect(JSON.parse(fetchMock.mock.calls[0]![1]!.body as string).content).toEqual(big);
  });

  it('refreshes an expired session and retries instead of failing silently', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      calls.push(url);
      if (url.endsWith('/bff/auth/refresh')) return new Response(null, { status: 204 });
      return calls.filter((c) => c.endsWith('/draft')).length === 1 ? problem(401, 'TOKEN_INVALID') : Response.json({ draftVersion: 2 });
    });
    saveDraftOnExit(small, 3);
    await vi.waitFor(() => expect(calls.filter((c) => c.endsWith('/draft'))).toHaveLength(2));
    expect(calls).toContain('/bff/auth/refresh');
  });

  it('never throws or rejects loudly', async () => {
    vi.spyOn(globalThis, 'fetch').mockRejectedValue(new TypeError('down'));
    expect(() => saveDraftOnExit(small, 1)).not.toThrow();
    await Promise.resolve();
  });
});
