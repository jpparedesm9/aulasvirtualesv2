import type { MaterialItemDto } from '@/lib/api/types';
import { DataSaverProvider } from '@/components/app/data-saver';
import type { DataSaverInitial } from '@/lib/data-saver/mode';
import { act, fireEvent, renderWithProviders as render, screen, waitFor } from '@/test/render';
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

const item = (provider: 'S3' | 'BUNNY' | 'YOUTUBE'): MaterialItemDto => ({ id: 'i1', sectionId: 's1', kind: 'VIDEO', block: 'RESOURCES', title: 'Clase', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null,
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

describe('VideoPlayer — servicio de vídeo', () => {
  const ORIGIN = 'https://video.test';
  const EMBED1 = `${ORIGIN}/embed/vid_1?t=prj_1.100.aa&progress=5`;
  const vsPlayback = (n: number) => ({ type: 'iframe', protocol: 'video-service', url: null, embedUrl: n === 1 ? EMBED1 : `${ORIGIN}/embed/vid_1?t=prj_1.${n}00.bb&progress=5`,
    base: `${ORIGIN}/p/prj_1/${n}00/sig${n}/vid_1`, playerOrigin: ORIGIN, expiresAt: new Date(Date.now() + 7_200_000).toISOString() });
  const frame = () => screen.findByTitle('Vídeo: Clase') as Promise<HTMLIFrameElement>;
  const playbackCalls = () => calls.filter((u) => u.endsWith('/playback'));
  beforeEach(() => { playback = vsPlayback(1); });

  it('rendersIframeWithStartParam', async () => {
    progressResponse = () => Response.json({ tracked: true, course: { done: 0, total: 1, percent: 0 }, sections: [], items: [{ itemId: 'i1', completed: false, position: 300 }] });
    const a = render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="VIDEO_SERVICE" durationSeconds={600} />);
    const el = await frame();
    expect(el.getAttribute('src')).toBe(`${EMBED1}&start=300`);
    expect(el.getAttribute('allow')).toBe('fullscreen; autoplay');
    a.unmount();
    // Cerca del final no se reanuda: sin `start`.
    progressResponse = () => Response.json({ tracked: true, course: { done: 0, total: 1, percent: 0 }, sections: [], items: [{ itemId: 'i1', completed: false, position: 597 }] });
    const b = render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="VIDEO_SERVICE" durationSeconds={600} />);
    expect((await frame()).getAttribute('src')).toBe(EMBED1);
    b.unmount();
    // Un `?t=` explícito (initialTime) gana.
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="VIDEO_SERVICE" initialTime={42} />);
    expect((await frame()).getAttribute('src')).toBe(`${EMBED1}&start=42`);
  });

  it('rendersIframeWhileProcessingForVideoServiceOnly', async () => {
    const a = render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="PROCESSING" provider="VIDEO_SERVICE" />);
    expect(await frame()).toBeInTheDocument();
    expect(screen.getByText(/Puedes verlo ya/)).toBeInTheDocument();
    a.unmount();
    // S3 en PROCESSING: solo el aviso, sin pedir la reproducción.
    calls = [];
    playback = { type: 'file', url: 'https://s3.test/clase.mp4?sig', embedUrl: null, expiresAt: null };
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="PROCESSING" provider="S3" />);
    expect(await screen.findByText('El vídeo se está procesando. Estará disponible en unos minutos.')).toBeInTheDocument();
    await new Promise((r) => setTimeout(r, 20));
    expect(screen.queryByTitle('Vídeo: Clase')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('Vídeo: Clase')).not.toBeInTheDocument();
    expect(playbackCalls()).toHaveLength(0);
  });

  it('onTokenExpiredReloadsAndPostsSetSource', async () => {
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="VIDEO_SERVICE" />);
    const el = await frame();
    const post = vi.spyOn(el.contentWindow!, 'postMessage').mockImplementation(() => {});
    playback = vsPlayback(2);
    window.dispatchEvent(new MessageEvent('message', { origin: ORIGIN, source: el.contentWindow, data: { source: 'vp-player', name: 'tokenexpired', detail: { currentTime: 61.5 } } }));
    await waitFor(() => expect(post).toHaveBeenCalledWith({ source: 'vp-host', name: 'setSource', base: `${ORIGIN}/p/prj_1/200/sig2/vid_1`, startAt: 61.5 }, ORIGIN));
    expect(playbackCalls()).toHaveLength(2);
    // El iframe no se recarga: mismo elemento y mismo `src`.
    expect(await frame()).toBe(el);
    expect(el.getAttribute('src')).toBe(EMBED1);
    expect(post.mock.calls.every((c) => (c[1] as unknown) === ORIGIN)).toBe(true);
  });

  it('showsCommentsPanelForVideoServiceOnlyWhenReady', async () => {
    const a = render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="PROCESSING" provider="VIDEO_SERVICE" />);
    await frame();
    await new Promise((r) => setTimeout(r, 20));
    expect(byItem()).toHaveLength(0);
    a.unmount();
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="VIDEO_SERVICE" />);
    expect(await screen.findByRole('heading', { name: 'Comentarios del vídeo' })).toBeInTheDocument();
    const el = await frame();
    // El control del panel habla con el iframe: comentar ancla en el último timeupdate y pausa por postMessage al origen de entrega.
    const post = vi.spyOn(el.contentWindow!, 'postMessage').mockImplementation(() => {});
    window.dispatchEvent(new MessageEvent('message', { origin: ORIGIN, source: el.contentWindow, data: { source: 'vp-player', name: 'timeupdate', detail: { currentTime: 125, duration: 600 } } }));
    fireEvent.click(await screen.findByRole('button', { name: 'Comentar en este momento' }));
    expect(await screen.findByRole('heading', { name: 'Comentar en 2:05' })).toBeInTheDocument();
    expect(post).toHaveBeenCalledWith({ source: 'vp-host', name: 'pause' }, ORIGIN);
  });
});

describe('VideoPlayer — mini reproductor', () => {
  const ORIGIN = 'https://video.test';
  let ioCb: (e: unknown[]) => void;
  beforeEach(() => {
    HTMLElement.prototype.scrollIntoView = vi.fn();
    globalThis.IntersectionObserver = class { constructor(c: typeof ioCb) { ioCb = c; } observe() {} disconnect() {} unobserve() {} } as never;
    playback = { type: 'iframe', protocol: 'video-service', url: null, embedUrl: `${ORIGIN}/embed/vid_1?t=a`, base: `${ORIGIN}/p/x/vid_1`, playerOrigin: ORIGIN, expiresAt: new Date(Date.now() + 7_200_000).toISOString() };
  });

  it('aTickMarksTheVideoStartedSoItDocksWithoutRemountingTheFrame', async () => {
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="VIDEO_SERVICE" />);
    const el = await screen.findByTitle('Vídeo: Clase');
    act(() => ioCb([{ isIntersecting: false, boundingClientRect: { top: -300 } }]));
    expect(screen.queryByRole('button', { name: 'Volver al vídeo' })).not.toBeInTheDocument();
    act(() => { window.dispatchEvent(new MessageEvent('message', { origin: ORIGIN, source: (el as HTMLIFrameElement).contentWindow, data: { source: 'vp-player', name: 'timeupdate', detail: { currentTime: 3, duration: 600 } } })); });
    expect(await screen.findByRole('button', { name: 'Volver al vídeo' })).toBeInTheDocument();
    expect(screen.getByTitle('Vídeo: Clase')).toBe(el);
  });
});

describe('VideoPlayer — panel de conocimiento', () => {
  const ORIGIN = 'https://video.test';
  const knowledgeDoc = { videoId: 'm1', arev: 1, language: 'es', outputLanguage: 'es', durationSec: 600, summary: { oneLine: 'Una frase.', paragraph: 'Párrafo.', detailed: '' },
    chapters: [{ index: 0, title: 'Arranque', startSec: 0, endSec: 90, summary: '', keyPoints: [], frameRefs: [] }, { index: 1, title: 'Cierre', startSec: 90, endSec: 600, summary: '', keyPoints: [], frameRefs: [] }],
    concepts: [], highlights: [], questions: [], transcript: { segments: [] }, hasMarkdown: true };
  const knowledgeCalls = () => calls.filter((u) => u.endsWith('/knowledge'));
  beforeEach(() => {
    const base = (globalThis.fetch as unknown as { getMockImplementation: () => (i: RequestInfo | URL) => Promise<Response> }).getMockImplementation();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/tenant/items/i1/knowledge')) { calls.push(String(input)); return Response.json(knowledgeDoc); }
      return base(input);
    });
  });

  it('mountsUnderAVideoServicePlayerWithTheIframeControl', async () => {
    playback = { type: 'iframe', protocol: 'video-service', url: null, embedUrl: `${ORIGIN}/embed/vid_1?t=a&progress=5`, base: `${ORIGIN}/p/x/vid_1`, playerOrigin: ORIGIN, expiresAt: new Date(Date.now() + 7_200_000).toISOString() };
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="VIDEO_SERVICE" hasKnowledge />);
    expect(await screen.findByText('Una frase.')).toBeInTheDocument();
    const el = await screen.findByTitle('Vídeo: Clase') as HTMLIFrameElement;
    const post = vi.spyOn(el.contentWindow!, 'postMessage').mockImplementation(() => {});
    fireEvent.mouseDown(screen.getByRole('tab', { name: 'Capítulos' }));
    fireEvent.click(await screen.findByRole('button', { name: /Cierre/ }));
    expect(post).toHaveBeenCalledWith(expect.objectContaining({ source: 'vp-host', name: 'seek', time: 90 }), ORIGIN);
  });

  it('mountsUnderAnS3PlayerOnlyWithKnowledge', async () => {
    const a = render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="S3" hasKnowledge={false} />);
    expect(await screen.findByLabelText('Vídeo: Clase')).toBeInTheDocument();
    await new Promise((r) => setTimeout(r, 20));
    expect(knowledgeCalls()).toHaveLength(0);
    a.unmount();
    render(<VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" provider="S3" hasKnowledge />);
    expect(await screen.findByText('Una frase.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Descargar Markdown' })).not.toBeInTheDocument();
  });

  it('itemContentThreadsHasKnowledgeAndCanEdit', async () => {
    const it1: MaterialItemDto = { ...item('S3'), video: { ...item('S3').video!, hasKnowledge: true } };
    render(<ItemContent courseId="c1" item={it1} canEdit />);
    expect(await screen.findByRole('button', { name: 'Descargar Markdown' })).toBeInTheDocument();
  });
});

describe('VideoPlayer — transcribir bajo demanda', () => {
  const ORIGIN = 'https://video.test';
  const vs = (analysisStatus: 'none' | 'running', hasKnowledge = false): MaterialItemDto => ({ ...item('S3'), video: { ...item('S3').video!, provider: 'VIDEO_SERVICE', hasKnowledge, analysisStatus } });
  beforeEach(() => { playback = { type: 'iframe', protocol: 'video-service', url: null, embedUrl: `${ORIGIN}/embed/vid_1?t=a&progress=5`, base: `${ORIGIN}/p/x/vid_1`, playerOrigin: ORIGIN, expiresAt: new Date(Date.now() + 7_200_000).toISOString() }; });

  it('offersTranscribeToEditorsWhenThereIsNoKnowledgePanel', async () => {
    render(<ItemContent courseId="c1" item={vs('none')} canEdit />);
    expect(await screen.findByRole('button', { name: 'Transcribir' })).toBeInTheDocument();
  });

  it('showsTranscribingBadgeWhileRunning', async () => {
    render(<ItemContent courseId="c1" item={vs('running')} canEdit />);
    expect(await screen.findByText('Transcribiendo…')).toBeInTheDocument();
  });

  it('neverShowsItToStudents', async () => {
    render(<ItemContent courseId="c1" item={vs('none')} />);
    await screen.findByTitle('Vídeo: Clase');
    expect(screen.queryByRole('button', { name: 'Transcribir' })).not.toBeInTheDocument();
  });
});


describe('VideoPlayer — ahorro de datos', () => {
  const ORIGIN = 'https://video.test';
  const saver = (initial: DataSaverInitial, child = <VideoPlayer courseId="c1" itemId="i1" title="Clase" status="READY" />) => <DataSaverProvider initial={initial}>{child}</DataSaverProvider>;
  const ON: DataSaverInitial = { pref: 'on', active: true };
  const OFF: DataSaverInitial = { pref: 'off', active: false };
  const serviceVideo = () => { playback = { type: 'iframe', protocol: 'video-service', url: null, embedUrl: `${ORIGIN}/embed/vid_1?t=a`, base: `${ORIGIN}/p/x/vid_1`, playerOrigin: ORIGIN, expiresAt: new Date(Date.now() + 7_200_000).toISOString() }; };

  it('con ahorro de datos el iframe del servicio de vídeo espera al clic', async () => {
    serviceVideo();
    render(saver(ON));
    const load = await screen.findByRole('button', { name: 'Cargar vídeo' });
    expect(document.querySelector('iframe')).toBeNull();
    fireEvent.click(load);
    expect(document.querySelector('iframe')).not.toBeNull();
  });

  it('con ahorro de datos el iframe de Bunny espera al clic', async () => {
    playback = { type: 'iframe', url: null, embedUrl: 'https://iframe.mediadelivery.net/embed/1/x?token=t', expiresAt: new Date(Date.now() + 3_600_000).toISOString() };
    render(saver(ON));
    fireEvent.click(await screen.findByRole('button', { name: 'Cargar vídeo' }));
    expect(await screen.findByTitle('Vídeo: Clase')).toBeInTheDocument();
  });

  it('con ahorro de datos el YouTube de un ítem espera al clic', async () => {
    render(saver(ON, <ItemContent courseId="c1" item={item('YOUTUBE')} />));
    expect(document.querySelector('iframe')).toBeNull();
    fireEvent.click(await screen.findByRole('button', { name: 'Cargar vídeo' }));
    expect(document.querySelector('iframe')).not.toBeNull();
  });

  it('con ahorro de datos el vídeo nativo lleva preload="none"', async () => {
    render(saver(ON));
    expect(await screen.findByLabelText('Vídeo: Clase')).toHaveAttribute('preload', 'none');
  });

  it('sin ahorro de datos todo sigue igual: preload="metadata" e iframe inmediato', async () => {
    const native = render(saver(OFF));
    expect(await screen.findByLabelText('Vídeo: Clase')).toHaveAttribute('preload', 'metadata');
    native.unmount();
    serviceVideo();
    render(saver(OFF));
    expect(await screen.findByTitle('Vídeo: Clase')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cargar vídeo' })).not.toBeInTheDocument();
  });

  it('activar el modo con el vídeo ya montado no lo desmonta', async () => {
    const { rerender } = render(saver(OFF));
    const inicial = await screen.findByLabelText('Vídeo: Clase');
    rerender(saver(ON));
    expect(screen.getByLabelText('Vídeo: Clase')).toBe(inicial);
  });

  it('activar el modo con el iframe ya cargado no lo desmonta', async () => {
    serviceVideo();
    const { rerender } = render(saver(OFF));
    const inicial = await screen.findByTitle('Vídeo: Clase');
    rerender(saver(ON));
    expect(screen.getByTitle('Vídeo: Clase')).toBe(inicial);
  });
});
