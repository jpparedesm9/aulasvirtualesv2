import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, render, renderHook, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { isPlaybackFresh, playbackKey, usePlayback } from './playback';

function Player({ itemId }: { itemId: string }) {
  const { data, isError } = usePlayback(itemId);
  if (isError) return <p>error</p>;
  return data ? <iframe title="reproductor" src={data.embedUrl ?? undefined} /> : <p>cargando</p>;
}

const at = (ms: number) => new Date(Date.now() + ms).toISOString();
const client = () => new QueryClient({ defaultOptions: { queries: { retry: false } } });
const url = (token: string, ms: number) => ({ embedUrl: `https://player.mediadelivery.net/embed/1/g?token=${token}&expires=1`, expiresAt: at(ms) });
const problem = (status: number, code: string) =>
  new Response(JSON.stringify({ title: code, status, code }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('usePlayback', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.useRealTimers(); });
  afterEach(() => vi.useRealTimers());

  it('never mounts the player with an expired signed URL', async () => {
    const qc = client();
    qc.setQueryData(playbackKey('i1'), url('viejo', -1_000));
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(url('nuevo', 900_000)));
    render(<QueryClientProvider client={qc}><Player itemId="i1" /></QueryClientProvider>);
    expect(screen.queryByTitle('reproductor')).toBeNull();
    expect(await screen.findByTitle('reproductor')).toHaveAttribute('src', expect.stringContaining('token=nuevo'));
    expect(fetch).toHaveBeenCalledWith('/bff/tenant/items/i1/playback', expect.anything());
  });

  it('refetches a cached URL that is inside the one-minute margin, but not one just outside it', async () => {
    const qc = client();
    qc.setQueryData(playbackKey('i1'), url('justo', 30_000));
    qc.setQueryData(playbackKey('i2'), url('vigente', 120_000));
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(url('nuevo', 900_000)));
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const near = renderHook(() => usePlayback('i1'), { wrapper });
    await waitFor(() => expect(near.result.current.data?.embedUrl).toContain('token=nuevo'));
    const far = renderHook(() => usePlayback('i2'), { wrapper });
    await waitFor(() => expect(far.result.current.data?.embedUrl).toContain('token=vigente'));
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('reuses a URL that is still fresh', () => {
    const qc = client();
    qc.setQueryData(playbackKey('i1'), url('vigente', 600_000));
    const fetch = vi.spyOn(globalThis, 'fetch');
    render(<QueryClientProvider client={qc}><Player itemId="i1" /></QueryClientProvider>);
    expect(screen.getByTitle('reproductor')).toHaveAttribute('src', expect.stringContaining('token=vigente'));
    expect(fetch).not.toHaveBeenCalled();
  });

  it('keeps the pinned URL, without unmounting or refetching, when time passes and the component re-renders', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const qc = client();
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(url('primero', 900_000)));
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result, rerender } = renderHook(() => usePlayback('i1'), { wrapper });
    await waitFor(() => expect(result.current.data?.embedUrl).toContain('token=primero'));
    const first = result.current.data;
    act(() => { vi.setSystemTime(Date.now() + 20 * 60_000); });
    rerender();
    expect(result.current.data).toBe(first);
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('reload() asks for a new URL on demand', async () => {
    const qc = client();
    let n = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(url(`t${++n}`, 900_000)));
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => usePlayback('i1'), { wrapper });
    await waitFor(() => expect(result.current.data?.embedUrl).toContain('token=t1'));
    await act(async () => { await result.current.reload(); });
    expect(result.current.data?.embedUrl).toContain('token=t2');
  });

  it.each([[404, 'NOT_FOUND'], [409, 'VIDEO_NOT_READY'], [409, 'MEDIA_NOT_CONFIGURED']])('exposes the %s %s error and no URL', async (status, code) => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(status, code));
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={client()}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => usePlayback('i1'), { wrapper });
    await waitFor(() => expect(result.current.isError).toBe(true));
    expect(result.current.data).toBeUndefined();
    expect(result.current.error).toMatchObject({ status, code });
  });

  it('never returns the old URL after a failed reload', async () => {
    const qc = client();
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(url('primero', 900_000)));
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => usePlayback('i1'), { wrapper });
    await waitFor(() => expect(result.current.data).toBeDefined());
    fetch.mockImplementation(async () => problem(409, 'VIDEO_NOT_READY'));
    await act(async () => { await result.current.reload(); });
    expect(result.current.isError).toBe(true);
    expect(result.current.data).toBeUndefined();
  });

  it('keeps a one-minute margin and treats YouTube URLs as never expiring', () => {
    expect(isPlaybackFresh(undefined)).toBe(false);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: at(30_000) })).toBe(false);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: at(120_000) })).toBe(true);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: null })).toBe(true);
  });
});
