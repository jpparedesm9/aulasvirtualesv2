import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, render, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import type { CourseMaterialDto } from '@/lib/api/types';
import { hasReadyServiceVideo, usePosters, useVideoPosters, VideoPostersProvider } from './posters';

const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={new QueryClient()}>{children}</QueryClientProvider>;
const mat = (provider: string, status: string): CourseMaterialDto => ({ sections: [{ id: 's', items: [{ id: 'v', video: { provider, status } }] }] }) as unknown as CourseMaterialDto;

afterEach(() => vi.restoreAllMocks());

describe('useVideoPosters', () => {
  it('no pide nada si está deshabilitado', () => {
    const fetch = vi.spyOn(globalThis, 'fetch');
    const { result } = renderHook(() => useVideoPosters('c1', false), { wrapper });
    expect(result.current).toEqual({});
    expect(fetch).not.toHaveBeenCalled();
  });
  it('devuelve el mapa itemId → URL', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ posters: { v: 'https://cdn.example/p.jpg' } }));
    const { result } = renderHook(() => useVideoPosters('c1', true), { wrapper });
    await waitFor(() => expect(result.current).toEqual({ v: 'https://cdn.example/p.jpg' }));
    expect(String(fetch.mock.calls[0]![0])).toContain('tenant/courses/c1/material/video-posters');
  });
});

describe('hasReadyServiceVideo', () => {
  it('solo cuenta vídeos del servicio en READY', () => {
    expect(hasReadyServiceVideo(mat('VIDEO_SERVICE', 'READY'))).toBe(true);
    expect(hasReadyServiceVideo(mat('VIDEO_SERVICE', 'PROCESSING'))).toBe(false);
    expect(hasReadyServiceVideo(mat('YOUTUBE', 'READY'))).toBe(false);
    expect(hasReadyServiceVideo(undefined)).toBe(false);
  });
});

describe('VideoPostersProvider: conjunto de vídeos listos', () => {
  const two = (second: boolean) => ({ sections: [{ id: 's', items: [
    { id: 'v', video: { provider: 'VIDEO_SERVICE', status: 'READY' } },
    { id: 'w', video: { provider: 'VIDEO_SERVICE', status: second ? 'READY' : 'PROCESSING' } }] }] }) as unknown as CourseMaterialDto;
  const tree = (material: CourseMaterialDto, qc: QueryClient) => <QueryClientProvider client={qc}><VideoPostersProvider courseId="c1" material={material}><span /></VideoPostersProvider></QueryClientProvider>;
  it('si crece el conjunto de ids READY se refrescan los pósters una vez; si no cambia, nada', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ posters: {} }));
    const qc = new QueryClient();
    const { rerender } = render(tree(two(false), qc));
    await waitFor(() => expect(fetch).toHaveBeenCalledTimes(1));
    rerender(tree({ ...two(false) }, qc));
    await new Promise((r) => setTimeout(r, 30));
    expect(fetch).toHaveBeenCalledTimes(1);
    rerender(tree(two(true), qc));
    await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));
    rerender(tree(two(true), qc));
    await new Promise((r) => setTimeout(r, 30));
    expect(fetch).toHaveBeenCalledTimes(2);
  });
});

describe('refreshPosters', () => {
  it('una ráfaga de fallos provoca una sola petición nueva', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ posters: {} }));
    let refresh = () => {};
    const Probe = () => { refresh = usePosters().refreshPosters; return null; };
    render(<QueryClientProvider client={new QueryClient()}><VideoPostersProvider courseId="c1" material={mat('VIDEO_SERVICE', 'READY')}><Probe /></VideoPostersProvider></QueryClientProvider>);
    await waitFor(() => expect(fetch).toHaveBeenCalledTimes(1));
    act(() => { refresh(); refresh(); refresh(); });
    await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));
    await new Promise((r) => setTimeout(r, 50));
    expect(fetch).toHaveBeenCalledTimes(2);
  });
});
