import type { MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, waitFor } from '@/test/render';
import { ItemViewer } from './item-viewer';
import { VideoPlayer } from './video-player';

let calls: string[];
let space404: boolean;
let playback: Record<string, unknown>;
const problem = (status: number) => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code: 'X' }), { status, headers: { 'content-type': 'application/problem+json' } });

beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; space404 = false;
  playback = { type: 'file', url: 'https://s3.test/clase.mp4?sig', embedUrl: null, expiresAt: null };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input); calls.push(url);
    if (url.endsWith('/playback')) return Response.json(playback);
    if (url.includes('/forum/video/by-item/')) return space404 ? problem(404) : Response.json({ spaceId: 'v1', durationSeconds: 600, writable: true });
    if (url.endsWith('/forum/spaces/v1/space')) return Response.json({ courseId: 'c1', spaceId: 'v1', kind: 'VIDEO', writable: true, reopened: false, canPost: true, canAnnounce: false, canModerate: false, canReopen: false });
    if (url.includes('/forum/spaces/v1/topics')) return Response.json({ items: [], nextCursor: null });
    return Response.json({});
  });
});

const item = (provider: 'S3' | 'BUNNY' | 'YOUTUBE'): MaterialItemDto => ({ id: 'i1', sectionId: 's1', kind: 'VIDEO', title: 'Clase', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null,
  video: { videoId: 'm1', provider, externalId: 'x', status: 'READY', durationSeconds: 600, thumbnailUrl: null, embedUrl: provider === 'YOUTUBE' ? 'https://www.youtube-nocookie.com/embed/abc' : null } });
const section = { id: 's1', title: 'Unidad', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [] } as const;
const viewer = (provider: 'S3' | 'BUNNY' | 'YOUTUBE') => render(<ItemViewer courseId="c1" entry={{ item: item(provider), section: section as never }} position={1} total={1} onBack={() => {}} />);
const byItem = () => calls.filter((u) => u.includes('/forum/video/by-item/'));

describe('VideoPlayer — panel de comentarios', () => {
  it('mountsThePanelUnderAnS3Player', async () => {
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" />);
    expect(await screen.findByRole('heading', { name: 'Comentarios del vídeo' })).toBeInTheDocument();
    expect(await screen.findByLabelText('Vídeo: Clase')).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: /^Comentar en/ })).toBeInTheDocument();
  });

  it('panelNotShownForYoutubeBunnyOrWhenSpaceIs404', async () => {
    // YouTube: ni siquiera usa el reproductor alojado.
    const yt = viewer('YOUTUBE');
    expect(await screen.findByTitle('Vídeo: Clase')).toBeInTheDocument();
    expect(byItem()).toHaveLength(0);
    yt.unmount();
    // Bunny (iframe firmado): sin control, sin panel y sin consulta.
    playback = { type: 'iframe', url: null, embedUrl: 'https://iframe.mediadelivery.net/embed/1/x?token=t', expiresAt: new Date(Date.now() + 3_600_000).toISOString() };
    const bunny = viewer('BUNNY');
    expect(await screen.findByTitle('Vídeo: Clase')).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Comentarios del vídeo' })).not.toBeInTheDocument();
    expect(byItem()).toHaveLength(0);
    bunny.unmount();
    // S3 pero el servidor responde 404: no se pinta nada del panel.
    playback = { type: 'file', url: 'https://s3.test/clase.mp4?sig', embedUrl: null, expiresAt: null };
    space404 = true;
    viewer('S3');
    expect(await screen.findByLabelText('Vídeo: Clase')).toBeInTheDocument();
    await waitFor(() => expect(byItem()).toHaveLength(1));
    expect(screen.queryByRole('heading', { name: 'Comentarios del vídeo' })).not.toBeInTheDocument();
  });

  it('doesNotMountThePanelWithoutACourse (editor preview dialog)', async () => {
    render(<VideoPlayer itemId="i1" title="Clase" status="READY" />);
    expect(await screen.findByLabelText('Vídeo: Clase')).toBeInTheDocument();
    expect(byItem()).toHaveLength(0);
  });
});
