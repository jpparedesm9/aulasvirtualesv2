import type { MaterialItemDto } from '@/lib/api/types';
import { fireEvent, renderWithProviders as render, screen } from '@/test/render';
import { ItemThumb } from './item-thumb';

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null, video: null } as const;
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

  it('archivos y enlaces solo llevan icono, sin duración', () => {
    const file: MaterialItemDto = { ...base, id: 'f1', kind: 'FILE', title: 'Guía', file: { assetId: 'a', filename: 'g.pdf', contentType: 'application/pdf', sizeBytes: 10 } };
    const { container } = render(<ItemThumb item={file} />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.textContent).toBe('');
  });
});
