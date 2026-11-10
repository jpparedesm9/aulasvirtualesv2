import type { MaterialItemDto } from '@/lib/api/types';
import { act, fireEvent, waitFor, renderWithProviders as render, screen } from '@/test/render';
import { VideoPostersProvider } from '@/lib/material/posters';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { DataSaverProvider } from '@/components/app/data-saver';
import { ItemThumb } from './item-thumb';

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, block: 'RESOURCES', file: null, link: null, video: null } as const;
const video = (thumbnailUrl: string | null, durationSeconds: number | null): MaterialItemDto => ({ ...base, id: 'v1', kind: 'VIDEO', title: 'Clase',
  video: { videoId: 'mv1', provider: 'BUNNY', externalId: 'x', status: 'READY', durationSeconds, thumbnailUrl, embedUrl: null } });

describe('ItemThumb', () => {
  it('muestra la miniatura https y la duración', () => {
    const { container } = render(<ItemThumb item={video('https://i.ytimg.com/vi/x/hqdefault.jpg', 75)} />);
    const img = container.querySelector('img')!;
    expect(img).toHaveAttribute('src', 'https://i.ytimg.com/vi/x/hqdefault.jpg');
    expect(img).toHaveAttribute('alt', '');
    expect(img).toHaveAttribute('loading', 'lazy');
    expect(screen.getByText('1:15')).toBeInTheDocument();
  });

  it('sin URL usa el marcador con la duración', () => {
    const { container } = render(<ItemThumb item={video(null, 600)} />);
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('10:00')).toBeInTheDocument();
  });

  it('una URL no https no se pinta', () => {
    const { container } = render(<ItemThumb item={video('http://insecure.example/x.jpg', null)} />);
    expect(container.querySelector('img')).toBeNull();
  });

  it('si la imagen falla cae al marcador', () => {
    const { container } = render(<ItemThumb item={video('https://i.ytimg.com/vi/x/hqdefault.jpg', 90)} />);
    fireEvent.error(container.querySelector('img')!);
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('1:30')).toBeInTheDocument();
  });

  it('si falla la miniatura de YouTube/Bunny no se piden pósters nuevos', () => {
    const qc = new QueryClient();
    const invalidate = vi.spyOn(qc, 'invalidateQueries').mockResolvedValue();
    const { container } = render(<QueryClientProvider client={qc}><VideoPostersProvider courseId="c1" material={undefined}><ItemThumb item={video('https://i.ytimg.com/vi/x/hq.jpg', 90)} /></VideoPostersProvider></QueryClientProvider>);
    fireEvent.error(container.querySelector('img')!);
    expect(invalidate).not.toHaveBeenCalled();
  });

  it('archivos y enlaces solo llevan icono, sin duración', () => {
    const file: MaterialItemDto = { ...base, id: 'f1', kind: 'FILE', title: 'Guía', file: { assetId: 'a', filename: 'g.pdf', contentType: 'application/pdf', sizeBytes: 10 } };
    const { container } = render(<ItemThumb item={file} />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.textContent).toBe('');
  });

  describe('póster del servicio de vídeo', () => {
    const service = (): MaterialItemDto => ({ ...video(null, 60), video: { ...video(null, 60).video!, provider: 'VIDEO_SERVICE' } });
    const withPosters = (ui: React.ReactElement, qc = new QueryClient()) => {
      qc.setQueryData(['video-posters', 'c1'], { posters: { v1: 'https://cdn.example/p.jpg' } });
      const mat = { sections: [{ id: 's1', items: [service()] }] } as never;
      return render(<QueryClientProvider client={qc}><VideoPostersProvider courseId="c1" material={mat}>{ui}</VideoPostersProvider></QueryClientProvider>);
    };

    it('usa el póster del contexto si no hay thumbnailUrl', () => {
      const { container } = withPosters(<ItemThumb item={service()} />);
      expect(container.querySelector('img')).toHaveAttribute('src', 'https://cdn.example/p.jpg');
    });

    it('thumbnailUrl gana al póster', () => {
      const item = { ...service(), video: { ...service().video!, thumbnailUrl: 'https://i.ytimg.com/vi/x/hq.jpg' } };
      const { container } = withPosters(<ItemThumb item={item} />);
      expect(container.querySelector('img')).toHaveAttribute('src', 'https://i.ytimg.com/vi/x/hq.jpg');
    });

    it('sin proveedor y sin póster queda el icono', () => {
      const { container } = render(<ItemThumb item={service()} />);
      expect(container.querySelector('img')).toBeNull();
    });

    it('un error invalida los pósters una sola vez y deja el icono', () => {
      const qc = new QueryClient();
      const invalidate = vi.spyOn(qc, 'invalidateQueries').mockResolvedValue();
      const { container } = withPosters(<ItemThumb item={service()} />, qc);
      fireEvent.error(container.querySelector('img')!);
      expect(container.querySelector('img')).toBeNull();
      expect(invalidate).toHaveBeenCalledTimes(1);
      expect(invalidate).toHaveBeenCalledWith({ queryKey: ['video-posters', 'c1'] });
    });

    it('con un póster nuevo tras el error se reintenta, pero no se invalida otra vez', async () => {
      const qc = new QueryClient();
      const invalidate = vi.spyOn(qc, 'invalidateQueries').mockResolvedValue();
      const { container } = withPosters(<ItemThumb item={service()} />, qc);
      fireEvent.error(container.querySelector('img')!);
      act(() => { qc.setQueryData(['video-posters', 'c1'], { posters: { v1: 'https://cdn.example/p2.jpg' } }); });
      await waitFor(() => expect(container.querySelector('img')).toHaveAttribute('src', 'https://cdn.example/p2.jpg'));
      fireEvent.error(container.querySelector('img')!);
      expect(container.querySelector('img')).toBeNull();
      expect(invalidate).toHaveBeenCalledTimes(1);
    });
  });
});

describe('ItemThumb con ahorro de datos', () => {
  const saver = (ui: React.ReactElement) => render(<DataSaverProvider initial={{ pref: 'on', active: true }}>{ui}</DataSaverProvider>);
  it('con ahorro de datos la miniatura es el icono y no hay <img>', () => {
    const { container } = saver(<ItemThumb item={video('https://i.ytimg.com/vi/x/hqdefault.jpg', 75)} />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('svg')).not.toBeNull();
    expect(screen.getByText('1:15')).toBeInTheDocument();
  });
  it('con ahorro de datos no se piden los pósters firmados', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ posters: {} }));
    const mat = { sections: [{ id: 's1', items: [{ ...video(null, 60), video: { ...video(null, 60).video!, provider: 'VIDEO_SERVICE' } }] }] } as never;
    saver(<VideoPostersProvider courseId="c1" material={mat}><span /></VideoPostersProvider>);
    await new Promise((r) => setTimeout(r, 30));
    expect(fetch).not.toHaveBeenCalled();
    fetch.mockRestore();
  });
});
