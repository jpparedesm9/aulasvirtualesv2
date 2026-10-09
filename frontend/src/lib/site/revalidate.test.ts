import { revalidateSite } from './revalidate';

describe('revalidateSite', () => {
  afterEach(() => vi.restoreAllMocks());

  it('POSTs to the BFF revalidation route with the session cookie', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    await revalidateSite();
    expect(fetchMock).toHaveBeenCalledWith('/bff/revalidate', { method: 'POST', credentials: 'same-origin' });
  });
  it('swallows network errors and non-2xx answers with a warning', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    vi.spyOn(globalThis, 'fetch').mockRejectedValueOnce(new TypeError('down'));
    await expect(revalidateSite()).resolves.toBeUndefined();
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(new Response(null, { status: 401 }));
    await expect(revalidateSite()).resolves.toBeUndefined();
    expect(warn).toHaveBeenCalledTimes(2);
  });
});
