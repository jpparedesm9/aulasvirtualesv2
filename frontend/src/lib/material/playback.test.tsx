import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { isPlaybackFresh, playbackKey, usePlayback } from './playback';

function Player({ itemId }: { itemId: string }) {
  const { data } = usePlayback(itemId);
  return isPlaybackFresh(data) ? <iframe title="reproductor" src={data!.embedUrl} /> : <p>cargando</p>;
}

const at = (ms: number) => new Date(Date.now() + ms).toISOString();
const client = () => new QueryClient({ defaultOptions: { queries: { retry: false } } });

describe('usePlayback', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('never mounts the player with an expired signed URL', async () => {
    const qc = client();
    qc.setQueryData(playbackKey('i1'), { embedUrl: 'https://player.mediadelivery.net/embed/1/g?token=viejo&expires=1', expiresAt: at(-1_000) });
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () =>
      Response.json({ embedUrl: 'https://player.mediadelivery.net/embed/1/g?token=nuevo&expires=2', expiresAt: at(900_000) }));
    render(<QueryClientProvider client={qc}><Player itemId="i1" /></QueryClientProvider>);
    expect(screen.queryByTitle('reproductor')).toBeNull();
    expect(await screen.findByTitle('reproductor')).toHaveAttribute('src', expect.stringContaining('token=nuevo'));
    expect(fetch).toHaveBeenCalledWith('/bff/tenant/items/i1/playback', expect.anything());
  });

  it('reuses a URL that is still fresh', () => {
    const qc = client();
    qc.setQueryData(playbackKey('i1'), { embedUrl: 'https://player.mediadelivery.net/embed/1/g?token=vigente&expires=3', expiresAt: at(600_000) });
    const fetch = vi.spyOn(globalThis, 'fetch');
    render(<QueryClientProvider client={qc}><Player itemId="i1" /></QueryClientProvider>);
    expect(screen.getByTitle('reproductor')).toHaveAttribute('src', expect.stringContaining('token=vigente'));
    expect(fetch).not.toHaveBeenCalled();
  });

  it('keeps a one-minute margin and treats YouTube URLs as never expiring', () => {
    expect(isPlaybackFresh(undefined)).toBe(false);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: at(30_000) })).toBe(false);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: at(120_000) })).toBe(true);
    expect(isPlaybackFresh({ embedUrl: 'x', expiresAt: null })).toBe(true);
  });
});
