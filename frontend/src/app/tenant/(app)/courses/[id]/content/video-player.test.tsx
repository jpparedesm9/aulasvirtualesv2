import type { MaterialItemDto } from '@/lib/api/types';
import { fireEvent, renderWithProviders as render, screen, waitFor } from '@/test/render';
import { ItemContent } from './item-content';
import { VideoPlayer } from './video-player';

let calls: string[];
let space404: boolean;
let playback: Record<string, unknown>;
let progressResponse: () => Response | Promise<Response>;
const problem = (status: number) => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code: 'X' }), { status, headers: { 'content-type': 'application/problem+json' } });

beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; space404 = false;
  progressResponse = () => Response.json({});
  playback = { type: 'file', url: 'https://s3.test/clase.mp4?sig', embedUrl: null, expiresAt: null };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input); calls.push(url);
    if (url.endsWith('/playback')) return Response.json(playback);
    if (url.endsWith('/progress')) return progressResponse();
    if (url.includes('/forum/video/by-item/')) return space404 ? problem(404) : Response.json({ spaceId: 'v1', durationSeconds: 600, writable: true });
    if (url.endsWith('/forum/spaces/v1/space')) return Response.json({ courseId: 'c1', spaceId: 'v1', kind: 'VIDEO', writable: true, reopened: false, canPost: true, canAnnounce: false, canModerate: false, canReopen: false });
    if (url.includes('/forum/spaces/v1/topics')) return Response.json({ items: [], nextCursor: null });
    return Response.json({});
  });
});

const item = (provider: 'S3' | 'BUNNY' | 'YOUTUBE'): MaterialItemDto => ({ id: 'i1', sectionId: 's1', kind: 'VIDEO', title: 'Clase', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null,
  video: { videoId: 'm1', provider, externalId: 'x', status: 'READY', durationSeconds: 600, thumbnailUrl: null, embedUrl: provider === 'YOUTUBE' ? 'https://www.youtube-nocookie.com/embed/abc' : null } });
const viewer = (provider: 'S3' | 'BUNNY' | 'YOUTUBE') => render(<ItemContent courseId="c1" item={item(provider)} />);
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

describe('VideoPlayer — reanudación', () => {
  const progressWith = (items: Array<{ itemId: string; completed: boolean; position: number }>) => () =>
    Response.json({ tracked: true, course: { done: 0, total: 1, percent: 0 }, sections: [], items });
  const video = () => screen.findByLabelText('Vídeo: Clase') as Promise<HTMLVideoElement>;
  /** El `loadedmetadata` del <video> fija la posición inicial una sola vez. */
  const loaded = (el: HTMLVideoElement) => { fireEvent.loadedMetadata(el); return el.currentTime; };

  it('esperaElProgresoAntesDeMontarElReproductorYReanudaEnLaPosicionGuardada', async () => {
    let release!: () => void;
    const gate = new Promise<void>((r) => { release = r; });
    progressResponse = async () => { await gate; return progressWith([{ itemId: 'i1', completed: false, position: 300 }])(); };
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" durationSeconds={600} />);
    // Con el progreso pendiente, ni siquiera existe el <video> (el `start` llegaría tarde al primer loadedmetadata).
    await waitFor(() => expect(calls.some((u) => u.endsWith('/playback'))).toBe(true));
    expect(screen.queryByLabelText('Vídeo: Clase')).not.toBeInTheDocument();
    release();
    expect(loaded(await video())).toBe(300);
  });

  it('unProgresoFallidoNoBloqueaLaReproduccion', async () => {
    progressResponse = () => problem(500);
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" />);
    expect(loaded(await video())).toBe(0);
  });

  it('sinCursoNoEsperaNingunProgreso', async () => {
    render(<VideoPlayer itemId="i1" title="Clase" status="READY" />);
    await video();
    expect(calls.some((u) => u.endsWith('/progress'))).toBe(false);
  });

  it('noReanudaAlFinal: posicion a menos de 5 s de la duracion o ya completado', async () => {
    progressResponse = progressWith([{ itemId: 'i1', completed: false, position: 596 }]);
    const a = render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" durationSeconds={600} />);
    expect(loaded(await video())).toBe(0);
    a.unmount();
    progressResponse = progressWith([{ itemId: 'i1', completed: true, position: 590 }]);
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" />);
    expect(loaded(await video())).toBe(0);
  });

  it('unInitialTimeExplicitoGanaSobreLaReanudacionAutomatica', async () => {
    progressResponse = progressWith([{ itemId: 'i1', completed: true, position: 590 }]);
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" initialTime={42} />);
    expect(loaded(await video())).toBe(42);
  });
});

describe('VideoPlayer — informe de reproducción', () => {
  it('sendsOnePlaybackReportWithKeepalive', async () => {
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" />);
    const video = (await screen.findByLabelText('Vídeo: Clase')) as HTMLVideoElement;
    fireEvent.play(video);
    fireEvent.playing(video);
    fireEvent.ended(video);
    await waitFor(() => expect(calls.some((u) => u.endsWith('/items/i1/playback/report'))).toBe(true));
    const sent = vi.mocked(fetch).mock.calls.filter((c) => String(c[0]).endsWith('/items/i1/playback/report'));
    expect(sent).toHaveLength(1);
    const init = sent[0]![1] as RequestInit;
    expect(init.method).toBe('POST');
    expect(init.keepalive).toBe(true);
    const body = JSON.parse(String(init.body)) as { startupMs: number; stalls: number; playedSeconds: number };
    // `startupMs` es reloj real entre `play` y `playing` (0 o 1 ms bajo carga): se acota, no se fija.
    expect(body.startupMs).toBeGreaterThanOrEqual(0);
    expect(body.startupMs).toBeLessThan(1000);
    expect(body).toMatchObject({ stalls: 0, playedSeconds: 0 });
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });
});
