import type { NativeVideoControl } from '@/components/ui/native-video';
import type { PostView, SpaceInfo, TopicSummary, TopicView } from '@/lib/community/types';
import type { VideoSpace } from '@/lib/video-comments/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import es from '../../../../../../../../messages/es.json';
import en from '../../../../../../../../messages/en.json';
import { post, space, topic, topicView } from '../../community/fixtures';
import { VideoCommentsPanel } from './panel';

type Call = { url: string; method: string; body?: any };
let calls: Call[];
let vs: VideoSpace | 'notfound';
let info: SpaceInfo;
let items: TopicSummary[];
/** Segunda página (cursor): lista o `'error'`. */
let nextPage: TopicSummary[] | 'error' | null;
let listError: boolean;
let threads: Record<string, TopicView>;
let postGate: Promise<void> | null;

const problem = (status: number) => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code: 'X' }), { status, headers: { 'content-type': 'application/problem+json' } });
const comment = (id: string, videoSecond: number, over: Partial<TopicSummary> = {}) => topic({ id, title: `Minuto ${videoSecond}`, videoSecond, excerpt: `Texto ${id}`, replyCount: 0, category: 'GENERAL', ...over });
const control = (over: Partial<NativeVideoControl> = {}) => ({ currentTime: vi.fn(() => 222.7), seek: vi.fn(), pause: vi.fn(), ...over }) satisfies NativeVideoControl;
const renderPanel = (c: NativeVideoControl = control()) => ({ c, ...render(<VideoCommentsPanel courseId="c1" itemId="i1" control={c} />) });

beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; vs = { spaceId: 'v1', durationSeconds: 600, writable: true }; info = space({ spaceId: 'v1', kind: 'VIDEO' as never });
  items = []; nextPage = null; listError = false; threads = {}; postGate = null;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (url.endsWith('/forum/video/by-item/i1')) return vs === 'notfound' ? problem(404) : Response.json(vs);
    if (url.endsWith('/forum/spaces/v1/space')) return Response.json(info);
    if (method === 'GET' && /\/forum\/spaces\/v1\/topics(\?|$)/.test(url)) {
      if (url.includes('cursor=')) return nextPage === 'error' ? problem(500) : Response.json({ items: nextPage ?? [], nextCursor: null });
      if (listError) return problem(500);
      return Response.json({ items, nextCursor: nextPage ? 'c2' : null });
    }
    if (method === 'POST' && url.endsWith('/forum/spaces/v1/topics')) {
      await postGate;
      const created = comment('new1', calls.at(-1)!.body.videoSecond, { excerpt: calls.at(-1)!.body.body });
      items = [...items, created].sort((a, b) => a.videoSecond! - b.videoSecond!);
      return Response.json({ topic: created, posts: [], nextCursor: null }, { status: 201 });
    }
    const t = /\/forum\/spaces\/v1\/topics\/([^/?]+)(\?|$)/.exec(url);
    if (method === 'GET' && t) return Response.json(threads[t[1]!] ?? topicView([post()], { topic: comment(t[1]!, 0) }));
    if (url.endsWith('/posts') || url.endsWith('/report') || url.endsWith('/reaction')) return Response.json(post({ id: 'rN' }), { status: 201 });
    return Response.json({});
  });
});

const minutes = () => screen.getAllByRole('button', { name: /^Ir al minuto/ }).map((b) => b.getAttribute('aria-label') ?? b.textContent);

describe('VideoCommentsPanel', () => {
  it('hasAStaticButtonAndNoTimer: playback time never re-renders the panel', async () => {
    items = [comment('a', 10)];
    const { c } = renderPanel();
    await screen.findByRole('button', { name: 'Comentar en este momento' });
    await screen.findByRole('button', { name: 'Ir al minuto 0:10' });
    vi.useFakeTimers();
    try {
      (c.currentTime as ReturnType<typeof vi.fn>).mockClear();
      expect(vi.getTimerCount()).toBe(0);
      await vi.advanceTimersByTimeAsync(10_000);
      expect(c.currentTime).not.toHaveBeenCalled();
      expect(vi.getTimerCount()).toBe(0);
    } finally { vi.useRealTimers(); }
  });

  it('commentButtonTakesTheCurrentSecondAndPauses', async () => {
    const { c } = renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Comentar en este momento' }));
    expect(c.pause).toHaveBeenCalledTimes(1);
    expect(await screen.findByRole('heading', { name: 'Comentar en 3:42' })).toBeInTheDocument();
    // Con el formulario abierto el botón de abrirlo desaparece.
    expect(screen.queryByRole('button', { name: 'Comentar en este momento' })).not.toBeInTheDocument();
  });

  it('submitCreatesTheCommentAtThatSecond', async () => {
    const { c } = renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Comentar en este momento' }));
    // El instante queda fijado al abrir el formulario aunque el vídeo siga avanzando.
    (c.currentTime as ReturnType<typeof vi.fn>).mockReturnValue(300);
    await userEvent.type(await screen.findByRole('textbox', { name: 'Tu comentario' }), 'Qué buen punto');
    await userEvent.click(screen.getByRole('button', { name: 'Publicar comentario' }));
    await waitFor(() => expect(calls.find((x) => x.method === 'POST')?.body).toEqual({ body: 'Qué buen punto', videoSecond: 222 }));
    // El formulario se cierra, el foco vuelve al botón y el comentario aparece en su minuto.
    expect(await screen.findByText('Qué buen punto')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Ir al minuto 3:42' })).toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: 'Tu comentario' })).not.toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Comentar en este momento' })).toHaveFocus());
  });

  it('doubleSubmitIsBlocked', async () => {
    let release!: () => void;
    postGate = new Promise<void>((r) => { release = r; });
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Comentar en este momento' }));
    await userEvent.type(await screen.findByRole('textbox', { name: 'Tu comentario' }), 'Una vez');
    const send = screen.getByRole('button', { name: 'Publicar comentario' });
    await userEvent.dblClick(send);
    release();
    await waitFor(() => expect(screen.queryByRole('textbox', { name: 'Tu comentario' })).not.toBeInTheDocument());
    expect(calls.filter((x) => x.method === 'POST')).toHaveLength(1);
  });

  it('validatesTheBodyBeforeSending', async () => {
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Comentar en este momento' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Publicar comentario' }));
    expect(screen.getByText('Escribe un mensaje.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('textbox', { name: 'Tu comentario' }));
    await userEvent.paste('Mira ![x](/a.png)');
    await userEvent.click(screen.getByRole('button', { name: 'Publicar comentario' }));
    expect(await screen.findByText('Las imágenes van como adjuntos, no dentro del texto.')).toBeInTheDocument();
    expect(calls.some((x) => x.method === 'POST')).toBe(false);
  });

  it('showsTheServerErrorAndKeepsTheDraft', async () => {
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Comentar en este momento' }));
    await userEvent.type(await screen.findByRole('textbox', { name: 'Tu comentario' }), 'Borrador');
    vi.mocked(globalThis.fetch).mockImplementation(async () => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 409, code: 'FORUM_READ_ONLY' }), { status: 409, headers: { 'content-type': 'application/problem+json' } }));
    await userEvent.click(screen.getByRole('button', { name: 'Publicar comentario' }));
    expect(await screen.findByText(es.community.errors.FORUM_READ_ONLY)).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Tu comentario' })).toHaveValue('Borrador');
    expect(screen.getByRole('button', { name: 'Publicar comentario' })).toBeEnabled();
  });

  it('cancelClosesTheFormAndReturnsFocus', async () => {
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Comentar en este momento' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Comentar en este momento' })).toHaveFocus());
  });

  it('clickingAMinuteSeeksAndPlays', async () => {
    items = [comment('t1', 75)];
    const { c } = renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ir al minuto 1:15' }));
    expect(c.seek).toHaveBeenCalledWith(75, true);
  });

  it('listIsOrderedByMinute', async () => {
    // El orden lo fija el servidor; un comentario oculto sin título conserva su minuto (sale de videoSecond, no del título).
    items = [comment('a', 10), comment('b', 30, { title: null, excerpt: null, hidden: true }), comment('c', 75), comment('d', 3725)];
    renderPanel();
    await screen.findByRole('button', { name: 'Ir al minuto 0:10' });
    expect(minutes()).toEqual(['Ir al minuto 0:10', 'Ir al minuto 0:30', 'Ir al minuto 1:15', 'Ir al minuto 1:02:05']);
    expect(screen.getByText(es.community.wall.moderatedExcerpt)).toBeInTheDocument();
  });

  it('loadsMoreCommentsKeepingTheOrder', async () => {
    items = [comment('a', 10)]; nextPage = [comment('b', 20)];
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver más comentarios' }));
    await screen.findByRole('button', { name: 'Ir al minuto 0:20' });
    expect(minutes()).toEqual(['Ir al minuto 0:10', 'Ir al minuto 0:20']);
    expect(screen.queryByRole('button', { name: 'Ver más comentarios' })).not.toBeInTheDocument();
  });

  it('emptyState', async () => {
    renderPanel();
    expect(await screen.findByText('Aún no hay comentarios')).toBeInTheDocument();
  });

  it('showsASkeletonWhileLoading', async () => {
    renderPanel();
    expect(await screen.findByRole('status', { name: 'Cargando comentarios' })).toBeInTheDocument();
  });

  it('errorWithoutDataShowsRetry', async () => {
    listError = true;
    renderPanel();
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('No se pudieron cargar los comentarios.');
    expect(screen.queryByText('Aún no hay comentarios')).not.toBeInTheDocument();
    listError = false; items = [comment('a', 10)];
    await userEvent.click(within(alert).getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByRole('button', { name: 'Ir al minuto 0:10' })).toBeInTheDocument();
  });

  it('errorWithDataKeepsTheComments', async () => {
    items = [comment('a', 10)]; nextPage = 'error';
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver más comentarios' }));
    expect(await screen.findByText(/Lo que ya cargaste se conserva/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Ir al minuto 0:10' })).toBeInTheDocument();
    expect(screen.getByText('Texto a')).toBeInTheDocument();
    expect(screen.queryByText('No se pudieron cargar los comentarios.')).not.toBeInTheDocument();
  });

  it('readOnlyHidesTheFormButKeepsTheList', async () => {
    vs = { spaceId: 'v1', durationSeconds: 600, writable: false }; info = space({ spaceId: 'v1', writable: false });
    items = [comment('a', 10)];
    renderPanel();
    expect(await screen.findByRole('button', { name: 'Ir al minuto 0:10' })).toBeInTheDocument();
    expect(screen.getByText(es.videoComments.readOnly)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^Comentar en/ })).not.toBeInTheDocument();
  });

  it('en un curso de solo lectura el aviso y la caja de respuesta dicen que el periodo está cerrado, no que el curso terminó', async () => {
    vs = { spaceId: 'v1', durationSeconds: 600, writable: false }; info = space({ spaceId: 'v1', writable: false, courseReadOnly: true });
    items = [comment('t1', 75)];
    threads.t1 = topicView([post({ id: 'p0', body: 'Cuerpo' })], { topic: comment('t1', 75) });
    renderPanel();
    expect(await screen.findByText('Periodo cerrado: este curso es de solo lectura')).toBeInTheDocument();
    expect(screen.queryByText(es.videoComments.readOnly)).toBeNull();
    expect(screen.queryByRole('button', { name: /^Comentar en/ })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Ver comentario (comentario en 1:15)' }));
    expect(await screen.findByText('Cuerpo')).toBeInTheDocument();
    expect(screen.getAllByText('Periodo cerrado: este curso es de solo lectura')).toHaveLength(2);
    expect(screen.queryByText(es.videoComments.readOnly)).toBeNull();
  });

  it('aReadOnlyThreadKeepsReactionsAndRepliesOff and the toggle is neutral', async () => {
    vs = { spaceId: 'v1', durationSeconds: 600, writable: false }; info = space({ spaceId: 'v1', writable: false });
    items = [comment('t1', 75)];
    threads.t1 = topicView([post({ id: 'p0', body: 'Cuerpo' })], { topic: comment('t1', 75) });
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver comentario (comentario en 1:15)' }));
    expect(await screen.findByText('Cuerpo')).toBeInTheDocument();
    const reactions = screen.getByRole('group', { name: 'Reacciones' });
    for (const b of within(reactions).getAllByRole('button')) expect(b).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Reportar' })).not.toBeInTheDocument();
    // Sin «Responder» ni editor: solo el aviso.
    expect(screen.queryByRole('button', { name: 'Responder' })).not.toBeInTheDocument();
    expect(screen.queryByRole('textbox', { name: 'Responder' })).not.toBeInTheDocument();
    expect(screen.getByText(es.videoComments.readOnly, { selector: 'p' })).toBeInTheDocument();
  });

  it('hidesTheCommentButtonWithoutPermissionToPost', async () => {
    info = space({ spaceId: 'v1', canPost: false });
    items = [comment('a', 10)];
    renderPanel();
    await screen.findByRole('button', { name: 'Ir al minuto 0:10' });
    expect(screen.queryByRole('button', { name: /^Comentar en/ })).not.toBeInTheDocument();
  });

  it('renders nothing while the space is unknown or when it is a 404', async () => {
    vs = 'notfound';
    const { container } = renderPanel();
    await waitFor(() => expect(calls.some((x) => x.url.endsWith('/video/by-item/i1'))).toBe(true));
    await waitFor(() => expect(container).toBeEmptyDOMElement());
    expect(calls.some((x) => x.url.includes('/topics'))).toBe(false);
  });

  it('repliesAndReactionsReuseForumComponents', async () => {
    items = [comment('t1', 75, { replyCount: 2 })];
    threads.t1 = topicView([
      post({ id: 'p0', body: 'Cuerpo del comentario', canEdit: false }),
      post({ id: 'r1', parentId: 'p0', depth: 1, author: { id: 'u2', name: 'Luis Gómez' }, body: 'Respuesta de Luis' }),
    ], { topic: comment('t1', 75, { replyCount: 2 }) });
    renderPanel();
    const toggle = await screen.findByRole('button', { name: '2 respuestas (comentario en 1:15)' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(await screen.findByText('Cuerpo del comentario')).toBeInTheDocument();
    expect(screen.getByText('Respuesta de Luis')).toBeInTheDocument();
    // Reacciones, reporte y respuesta: los componentes del foro.
    expect(screen.getAllByRole('group', { name: 'Reacciones' }).length).toBeGreaterThan(0);
    expect(screen.getAllByRole('button', { name: 'Reportar' }).length).toBeGreaterThan(0);
    expect(screen.getByRole('button', { name: /^Responder a Luis Gómez/ })).toBeInTheDocument();
    // Un espacio de vídeo no admite adjuntos ni fijar.
    expect(screen.queryByRole('button', { name: /Adjuntar archivo/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Fijar/ })).not.toBeInTheDocument();
    // Responder al comentario va al tema del espacio.
    await userEvent.click(screen.getByRole('button', { name: 'Responder' }));
    await userEvent.type(await screen.findByRole('textbox', { name: 'Responder' }), 'Gracias');
    await userEvent.click(screen.getByRole('button', { name: 'Comentar' }));
    await waitFor(() => expect(calls.find((x) => x.method === 'POST' && x.url.endsWith('/spaces/v1/topics/t1/posts'))?.body).toEqual({ parentId: 'p0', body: 'Gracias', attachmentIds: [] }));
  });

  it('expandingAThreadDoesNotLoadTheEditor / replyBoxLoadsOnlyAfterClickingReply', async () => {
    items = [comment('t1', 75)];
    threads.t1 = topicView([post({ id: 'p0', body: 'Cuerpo' })], { topic: comment('t1', 75) });
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver comentario (comentario en 1:15)' }));
    expect(await screen.findByText('Cuerpo')).toBeInTheDocument();
    const reply = await screen.findByRole('button', { name: 'Responder' });
    // Ni caja de respuesta ni editor hasta pulsar «Responder».
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Comentar' })).not.toBeInTheDocument();
    await userEvent.click(reply);
    const box = await screen.findByRole('textbox', { name: 'Responder' });
    await waitFor(() => expect(box).toHaveFocus());
    expect(screen.queryByRole('button', { name: /Adjuntar archivo/ })).not.toBeInTheDocument();
    // Cancelar devuelve el foco al botón.
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Responder' })).toHaveFocus());
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });

  it('afterSendingAReplyFocusReturnsToTheReplyButton', async () => {
    items = [comment('t1', 75)];
    threads.t1 = topicView([post({ id: 'p0', body: 'Cuerpo' })], { topic: comment('t1', 75) });
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver comentario (comentario en 1:15)' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Responder' }));
    await userEvent.type(await screen.findByRole('textbox', { name: 'Responder' }), 'Hola');
    await userEvent.click(screen.getByRole('button', { name: 'Comentar' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Responder' })).toHaveFocus());
  });

  it('moderatorsCanHideACommentFromTheThread', async () => {
    info = space({ spaceId: 'v1', canModerate: true });
    items = [comment('t1', 75)];
    threads.t1 = topicView([post({ id: 'p0', body: 'Cuerpo' })], { topic: comment('t1', 75) });
    renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver comentario (comentario en 1:15)' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Ocultar' }));
    await waitFor(() => expect(calls.some((x) => x.method === 'POST' && x.url.endsWith('/spaces/v1/posts/p0/hide'))).toBe(true));
    expect(screen.queryByRole('button', { name: /Fijar/ })).not.toBeInTheDocument();
  });

  it('formHeadingIsOneLevelBelowThePanelHeading', async () => {
    const { container } = renderPanel();
    expect(await screen.findByRole('heading', { level: 4, name: 'Comentarios del vídeo' })).toBeInTheDocument();
    await userEvent.click(await screen.findByRole('button', { name: 'Comentar en este momento' }));
    expect(await screen.findByRole('heading', { level: 5, name: 'Comentar en 3:42' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('hasNoAxeViolations', async () => {
    items = [comment('t1', 75, { replyCount: 1 }), comment('t2', 90)];
    threads.t1 = topicView([post({ id: 'p0', body: 'Cuerpo' }), post({ id: 'r1', parentId: 'p0', depth: 1, body: 'Resp' })], { topic: comment('t1', 75) });
    const { container } = renderPanel();
    await userEvent.click(await screen.findByRole('button', { name: '1 respuesta (comentario en 1:15)' }));
    await screen.findByText('Resp');
    await userEvent.click(screen.getByRole('button', { name: 'Comentar en este momento' }));
    await screen.findByRole('textbox', { name: 'Tu comentario' });
    await expectNoA11yViolations(container);
  });
});

describe('videoComments messages', () => {
  const flat = (o: Record<string, unknown>) => Object.keys(o).sort();
  it('keeps es and en in parity, with the same ICU arguments', () => {
    expect(flat(en.videoComments)).toEqual(flat(es.videoComments));
    const args = (s: string) => ['count', 'time'].filter((a) => s.includes(`{${a}`));
    for (const k of Object.keys(es.videoComments) as (keyof typeof es.videoComments)[]) expect(args(en.videoComments[k]), k).toEqual(args(es.videoComments[k]));
  });
});
