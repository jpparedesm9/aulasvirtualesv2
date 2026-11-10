import type { MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { DataSaverProvider } from '@/components/app/data-saver';
import { ItemContent } from './item-content';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, block: 'RESOURCES', file: null, video: null } as const;
const youtube: MaterialItemDto = { ...base, id: 'v1', kind: 'VIDEO', title: 'Clase grabada', link: null,
  video: { videoId: 'mv1', provider: 'YOUTUBE', externalId: 'dQw4w9WgXcQ', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ' } };
const pdf: MaterialItemDto = { ...base, id: 'f1', kind: 'FILE', title: 'Guía', link: null, file: { assetId: 'a1', filename: 'guia.pdf', contentType: 'application/pdf', sizeBytes: 2048 } };
const linkItem: MaterialItemDto = { ...base, id: 'l1', kind: 'LINK', title: 'Álgebra en línea', link: { url: 'https://example.org/algebra' } };

describe('ItemContent', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('un enlace http(s) ofrece abrirlo en otra pestaña', () => {
    const item: MaterialItemDto = { ...base, id: 'l1', kind: 'LINK', title: 'Álgebra', link: { url: 'https://example.org/algebra' } };
    render(<ItemContent courseId="c1" item={item} />);
    const open = screen.getByRole('link', { name: /Abrir enlace/i });
    expect(open).toHaveAttribute('href', 'https://example.org/algebra');
    expect(open).toHaveAttribute('rel', 'noopener noreferrer');
  });

  it('un enlace con esquema peligroso no se renderiza', () => {
    const item: MaterialItemDto = { ...base, id: 'l2', kind: 'LINK', title: 'X', link: { url: 'javascript:alert(1)' } };
    render(<ItemContent courseId="c1" item={item} />);
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
  });

  it('una actividad de foro lleva a su espacio', () => {
    const item: MaterialItemDto = { ...base, id: 'fo1', kind: 'FORUM', block: 'ACTIVITIES', title: 'Debate', link: null };
    render(<ItemContent courseId="c1" item={item} />);
    expect(screen.getByRole('link')).toHaveAttribute('href', '/courses/c1/community/activities/fo1');
  });
});

describe('ItemContent — tarea', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('un ítem ASSIGNMENT carga el panel de la tarea (diferido)', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).includes('/assignments/')
      ? Response.json({ itemId: 'as1', sectionId: 's1', title: 'Ensayo', instructions: 'Redacta el ensayo', acceptFiles: false, acceptText: true, acceptLink: false, maxFiles: 1, maxFileBytes: 1024,
        maxWords: null, openAt: null, dueAt: null, cutoffAt: null, maxPoints: 10, window: 'OPEN', canEdit: false, canGrade: false, submission: null, pendingToGrade: null })
      : Response.json({ tracked: false, course: { percent: 0 }, items: [] }));
    const item: MaterialItemDto = { ...base, id: 'as1', kind: 'ASSIGNMENT', block: 'ACTIVITIES', title: 'Ensayo', link: null };
    render(<ItemContent courseId="c1" item={item} />);
    expect(await screen.findByText('Redacta el ensayo')).toBeInTheDocument();
    expect(screen.queryByText(/no se puede mostrar aquí/)).toBeNull();
  });
});

describe('ItemContent — archivos y vídeo incrustado', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  function mockFiles(calls: string[] = []) {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      calls.push(url);
      if (url.includes('disposition=inline')) return Response.json({ url: 'https://s3.test/guia.pdf?inline' });
      if (url.includes('disposition=attachment')) return Response.json({ url: 'https://s3.test/guia.pdf?attachment' });
      return Response.json({});
    });
  }

  it('YouTube sin cookies y PDF en línea; la descarga pide una URL firmada', async () => {
    const calls: string[] = [];
    mockFiles(calls);
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    const yt = render(<ItemContent courseId="c1" item={youtube} />);
    expect(screen.getByTitle('Vídeo: Clase grabada')).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
    await expectNoA11yViolations(yt.container, { iframes: false });
    yt.unmount();

    const { container } = render(<ItemContent courseId="c1" item={pdf} />);
    expect(await screen.findByTitle('Documento: Guía')).toHaveAttribute('src', 'https://s3.test/guia.pdf?inline');
    await expectNoA11yViolations(container, { iframes: false });
    await userEvent.click(screen.getByRole('button', { name: 'Descargar' }));
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(calls.some((u) => u.endsWith('/bff/tenant/items/f1/file?disposition=attachment'))).toBe(true);
  });

  it('una imagen se muestra en línea', async () => {
    mockFiles();
    const img: MaterialItemDto = { ...pdf, id: 'f5', title: 'Diagrama', file: { ...pdf.file!, filename: 'd.png', contentType: 'image/png' } };
    render(<ItemContent courseId="c1" item={img} />);
    expect(await screen.findByAltText('Diagrama')).toHaveAttribute('src', 'https://s3.test/guia.pdf?inline');
    expect(screen.getByRole('button', { name: 'Descargar' })).toBeInTheDocument();
  });

  it('embeds YouTube with strict-origin-when-cross-origin (no-referrer causes YouTube error 153)', () => {
    render(<ItemContent courseId="c1" item={youtube} />);
    expect(screen.getByTitle('Vídeo: Clase grabada')).toHaveAttribute('referrerpolicy', 'strict-origin-when-cross-origin');
  });

  it('does not render an iframe for an embed URL outside youtube-nocookie', () => {
    const evil: MaterialItemDto = { ...youtube, video: { ...youtube.video!, embedUrl: 'https://evil.example/embed/x' } };
    render(<ItemContent courseId="c1" item={evil} />);
    expect(screen.queryByTitle('Vídeo: Clase grabada')).toBeNull();
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
  });

  it('sandboxes the plain-text frame', async () => {
    mockFiles();
    const txt: MaterialItemDto = { ...pdf, id: 'f2', title: 'Notas', file: { ...pdf.file!, filename: 'n.txt', contentType: 'text/plain' } };
    render(<ItemContent courseId="c1" item={txt} />);
    expect(await screen.findByTitle('Documento: Notas')).toHaveAttribute('sandbox', '');
  });

  it('does not sandbox the PDF (the native viewer needs it)', async () => {
    mockFiles();
    render(<ItemContent courseId="c1" item={pdf} />);
    expect(await screen.findByTitle('Documento: Guía')).not.toHaveAttribute('sandbox');
  });

  it('never frames an SVG', () => {
    mockFiles();
    const svg: MaterialItemDto = { ...pdf, id: 'f3', title: 'Dibujo', file: { ...pdf.file!, filename: 'd.svg', contentType: 'image/svg+xml' } };
    render(<ItemContent courseId="c1" item={svg} />);
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
    expect(document.querySelector('iframe, img, object, embed')).toBeNull();
  });

  it('shows an alert when the signed inline URL fails to load', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ message: 'boom' }, { status: 500 }));
    render(<ItemContent courseId="c1" item={pdf} />);
    expect(await screen.findByText(/No se pudo cargar la vista previa/)).toBeInTheDocument();
    expect(screen.queryByTitle('Documento: Guía')).toBeNull();
  });

  describe('URL firmada inline caducada', () => {
    const mp3: MaterialItemDto = { ...pdf, id: 'f4', title: 'Pódcast', file: { ...pdf.file!, filename: 'p.mp3', contentType: 'audio/mpeg' } };
    const withRotatingUrls = () => {
      let serial = 0;
      return vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
        if (String(input).includes('disposition=inline')) return Response.json({ url: `https://s3.test/f?v=${++serial}` });
        return Response.json({});
      });
    };
    const inlineCalls = (spy: { mock: { calls: unknown[][] } }) => spy.mock.calls.filter((c) => String(c[0]).includes('disposition=inline')).length;

    it('re-pide la URL del audio al fallar, conserva la posición y reanuda si sonaba', async () => {
      const spy = withRotatingUrls();
      render(<ItemContent courseId="c1" item={mp3} />);
      const audio = await waitFor(() => { const a = document.querySelector('audio'); expect(a?.getAttribute('src')).toBe('https://s3.test/f?v=1'); return a!; });
      Object.defineProperty(audio, 'currentTime', { value: 42, writable: true, configurable: true });
      Object.defineProperty(audio, 'paused', { value: false, configurable: true });
      const play = vi.spyOn(audio, 'play').mockResolvedValue(undefined);
      fireEvent.error(audio);
      await waitFor(() => expect(document.querySelector('audio')?.getAttribute('src')).toBe('https://s3.test/f?v=2'));
      fireEvent.loadedMetadata(audio);
      expect(audio.currentTime).toBe(42);
      expect(play).toHaveBeenCalled();
      expect(inlineCalls(spy)).toBe(2);
      // Un segundo fallo inmediato no dispara otro refetch (sin bucles).
      fireEvent.error(audio);
      await new Promise((r) => setTimeout(r, 50));
      expect(inlineCalls(spy)).toBe(2);
    });

    it('re-pide la URL del PDF una sola vez al fallar el marco', async () => {
      const spy = withRotatingUrls();
      render(<ItemContent courseId="c1" item={pdf} />);
      const frame = await screen.findByTitle('Documento: Guía');
      expect(frame).toHaveAttribute('src', 'https://s3.test/f?v=1');
      fireEvent.error(frame);
      await waitFor(() => expect(screen.getByTitle('Documento: Guía')).toHaveAttribute('src', 'https://s3.test/f?v=2'));
      fireEvent.error(screen.getByTitle('Documento: Guía'));
      await new Promise((r) => setTimeout(r, 50));
      expect(inlineCalls(spy)).toBe(2);
    });
  });
});

describe('ItemContent — Bunny', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  const bunny = (status: string): MaterialItemDto => ({ ...base, id: 'b1', kind: 'VIDEO', title: 'Clase Bunny', link: null,
    video: { videoId: 'mv2', provider: 'BUNNY', externalId: 'g-1', status: status as never, durationSeconds: 75, thumbnailUrl: null, embedUrl: null } });

  it('plays Bunny videos with a freshly signed URL and the right iframe permissions', async () => {
    const signed = 'https://player.mediadelivery.net/embed/12345/g-1?token=abc&expires=9';
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      calls.push(String(input));
      if (String(input).endsWith('/playback')) return Response.json({ embedUrl: signed, expiresAt: new Date(Date.now() + 900_000).toISOString() });
      return Response.json({});
    });
    const { container } = render(<ItemContent courseId="c1" item={bunny('READY')} />);
    const frame = await screen.findByTitle('Vídeo: Clase Bunny');
    expect(frame).toHaveAttribute('src', signed);
    expect(frame.getAttribute('allow')).toContain('encrypted-media');
    expect(calls).toContain('/bff/tenant/items/b1/playback');
    await expectNoA11yViolations(container, { iframes: false });
  });

  it('explains the wait while the video is still processing', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({}));
    render(<ItemContent courseId="c1" item={bunny('PROCESSING')} />);
    expect(await screen.findByText(/El vídeo se está procesando/)).toBeInTheDocument();
    expect(fetch.mock.calls.some(([u]) => String(u).endsWith('/playback'))).toBe(false);
  });

  it('says the video failed without asking for a playback URL', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({}));
    render(<ItemContent courseId="c1" item={bunny('FAILED')} />);
    expect(await screen.findByText(/No se pudo procesar el vídeo/)).toBeInTheDocument();
    expect(fetch.mock.calls.some(([u]) => String(u).endsWith('/playback'))).toBe(false);
  });

  it.each([
    [409, 'VIDEO_NOT_READY', 'El vídeo aún no está listo.'],
    [409, 'MEDIA_NOT_CONFIGURED', /La biblioteca de vídeo no está activada/],
    [404, 'NOT_FOUND', 'No se pudo cargar el reproductor. Vuelve a intentarlo.'],
  ])('shows a specific message when playback fails with %s %s and never mounts the iframe', async (status, code, message) => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/playback')) return Response.json({ status, code, detail: 'x' }, { status, headers: { 'Content-Type': 'application/problem+json' } });
      return Response.json({});
    });
    render(<ItemContent courseId="c1" item={bunny('READY')} />);
    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.queryByTitle('Vídeo: Clase Bunny')).toBeNull();
  });

  it('never mounts the player with an embed URL that is not https', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/playback')) return Response.json({ embedUrl: 'javascript:alert(1)', expiresAt: new Date(Date.now() + 900_000).toISOString() });
      return Response.json({});
    });
    render(<ItemContent courseId="c1" item={bunny('READY')} />);
    await waitFor(() => expect(screen.getByText('No se pudo cargar el reproductor. Vuelve a intentarlo.')).toBeInTheDocument());
    expect(screen.queryByTitle('Vídeo: Clase Bunny')).toBeNull();
  });
});

describe('ItemContent — S3', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  const s3: MaterialItemDto = { ...base, id: 'm1', kind: 'VIDEO', title: 'Clase S3', link: null,
    video: { videoId: 'mv3', provider: 'S3', externalId: 'a-1', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: null } };

  it('plays S3 videos natively and asks for a fresh playback URL when the video fails', async () => {
    let serial = 0;
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/playback')) {
        return Response.json({ type: 'file', embedUrl: null, url: `https://s3.test/clase.mp4?v=${++serial}`, expiresAt: new Date(Date.now() + 3_600_000).toISOString() });
      }
      // Este caso no trata de los comentarios: el ítem no tiene espacio (sin panel).
      if (String(input).includes('/forum/video/by-item/')) return new Response(JSON.stringify({ status: 404, code: 'NOT_FOUND' }), { status: 404, headers: { 'content-type': 'application/problem+json' } });
      return Response.json({});
    });
    const { container } = render(<ItemContent courseId="c1" item={s3} />);
    const video = await screen.findByLabelText('Vídeo: Clase S3');
    expect(video).toHaveAttribute('src', 'https://s3.test/clase.mp4?v=1');
    await expectNoA11yViolations(container);
    fireEvent.error(video);
    await waitFor(() => expect(screen.getByLabelText('Vídeo: Clase S3')).toHaveAttribute('src', 'https://s3.test/clase.mp4?v=2'));
    expect(fetch.mock.calls.filter(([u]) => String(u).endsWith('/playback'))).toHaveLength(2);
  });

  const mockPlayback = () => vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    if (String(input).endsWith('/playback')) return Response.json({ type: 'file', url: 'https://s3.test/clase.mp4?sig', embedUrl: null, expiresAt: null });
    if (String(input).includes('/forum/video/by-item/')) return new Response(JSON.stringify({ status: 404, code: 'NOT_FOUND' }), { status: 404, headers: { 'content-type': 'application/problem+json' } });
    return Response.json({});
  });

  it('initialTime fija la posición inicial al cargar los metadatos', async () => {
    mockPlayback();
    render(<ItemContent courseId="c1" item={s3} initialTime={222} />);
    const el = (await screen.findByLabelText('Vídeo: Clase S3')) as HTMLVideoElement;
    expect(el.currentTime).toBe(0);
    fireEvent.loadedMetadata(el);
    expect(el.currentTime).toBe(222);
  });

  it('sin initialTime el vídeo empieza en 0', async () => {
    mockPlayback();
    render(<ItemContent courseId="c1" item={s3} />);
    const el = (await screen.findByLabelText('Vídeo: Clase S3')) as HTMLVideoElement;
    fireEvent.loadedMetadata(el);
    expect(el.currentTime).toBe(0);
  });
});

describe('ItemContent — progreso', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  function mockProgress(tracked: boolean) {
    const calls: { url: string; method: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, method: init?.method ?? 'GET' });
      if (url.endsWith('/progress')) return Response.json({ tracked, course: { completed: 0, total: 2, percent: 0 }, sections: [], items: [] });
      return Response.json({ itemId: 'x', completed: false, position: 0 });
    });
    return calls;
  }
  const mutating = (calls: { url: string; method: string }[]) => calls.filter((c) => c.method !== 'GET');
  const YT = 'https://www.youtube-nocookie.com';
  const post = (source: MessageEventSource | null, origin: string, data: unknown) => {
    act(() => { window.dispatchEvent(new MessageEvent('message', { data: JSON.stringify(data), origin, source })); });
  };

  it('con progreso activo, YouTube lleva enablejsapi y solo se atiende su contentWindow', async () => {
    const calls = mockProgress(true);
    render(<ItemContent courseId="c1" item={{ ...youtube, video: { ...youtube.video!, externalId: 'abc', embedUrl: `${YT}/embed/abc` } }} />);
    const frame = (await waitFor(() => {
      const f = document.querySelector('iframe')!;
      expect(f.getAttribute('src')).toContain('enablejsapi=1');
      return f;
    })) as HTMLIFrameElement;
    // Mensaje de otra ventana: ignorado.
    post(window, YT, { event: 'infoDelivery', info: { currentTime: 1, duration: 100, playerState: 1 } });
    post(window, YT, { event: 'onStateChange', info: 2 });
    expect(mutating(calls)).toHaveLength(0);
    // Del propio iframe: tick + parada => un latido.
    post(frame.contentWindow, YT, { event: 'infoDelivery', info: { currentTime: 3, duration: 100, playerState: 1 } });
    post(frame.contentWindow, YT, { event: 'onStateChange', info: 2 });
    await waitFor(() => expect(mutating(calls).some((c) => c.method === 'PUT' && c.url.endsWith('/items/v1/progress'))).toBe(true));
  });

  it('sin progreso (quien edita) no cambia el embed ni envía nada', async () => {
    const calls = mockProgress(false);
    render(<ItemContent courseId="c1" item={{ ...youtube, video: { ...youtube.video!, externalId: 'abc', embedUrl: `${YT}/embed/abc` } }} />);
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/progress'))).toBe(true));
    const frame = document.querySelector('iframe')!;
    expect(frame.getAttribute('src')).toBe(`${YT}/embed/abc`);
    post(frame.contentWindow, YT, { event: 'infoDelivery', info: { currentTime: 3, duration: 100, playerState: 1 } });
    post(frame.contentWindow, YT, { event: 'onStateChange', info: 2 });
    expect(mutating(calls)).toHaveLength(0);
  });

  it('un enlace se marca completado al abrirlo solo cuando hay progreso', async () => {
    const calls = mockProgress(true);
    render(<ItemContent courseId="c1" item={linkItem} />);
    await waitFor(() => expect(mutating(calls).some((c) => c.method === 'POST' && c.url.endsWith('/items/l1/progress/complete'))).toBe(true));
  });

  it('un enlace no se marca completado sin progreso', async () => {
    const calls = mockProgress(false);
    render(<ItemContent courseId="c1" item={linkItem} />);
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/progress'))).toBe(true));
    await new Promise((r) => setTimeout(r, 50));
    expect(mutating(calls)).toHaveLength(0);
  });
});

describe('ItemContent — vista previa con ahorro de datos', () => {
  const saver = (item: MaterialItemDto) => render(<DataSaverProvider initial={{ pref: 'on', active: true }}><ItemContent courseId="c1" item={item} /></DataSaverProvider>);
  const mock = () => vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).includes('disposition=inline')
    ? Response.json({ url: 'https://s3.test/guia.pdf?inline' }) : Response.json({}));
  const inlineCalls = (f: ReturnType<typeof mock>) => f.mock.calls.filter(([u]) => String(u).includes('disposition=inline'));
  beforeEach(() => { vi.restoreAllMocks(); });

  it('con ahorro de datos la vista previa del PDF no pide la URL hasta «Ver»', async () => {
    const fetchPreview = mock();
    saver(pdf);
    expect(screen.getByText('guia.pdf')).toBeInTheDocument();
    expect(screen.getAllByText('2.0 KB')).toHaveLength(1); // el tamaño del recuadro (el del pie lleva «· PDF»)
    await new Promise((r) => setTimeout(r, 30));
    expect(inlineCalls(fetchPreview)).toHaveLength(0);
    await userEvent.click(screen.getByRole('button', { name: 'Ver' }));
    expect(await screen.findByTitle('Documento: Guía')).toHaveAttribute('src', 'https://s3.test/guia.pdf?inline');
    expect(inlineCalls(fetchPreview)).toHaveLength(1);
  });
  it('con ahorro de datos la imagen también espera a «Ver»', async () => {
    const fetchPreview = mock();
    saver({ ...pdf, id: 'f5', title: 'Diagrama', file: { ...pdf.file!, filename: 'd.png', contentType: 'image/png' } });
    expect(inlineCalls(fetchPreview)).toHaveLength(0);
    await userEvent.click(screen.getByRole('button', { name: 'Ver' }));
    expect(await screen.findByAltText('Diagrama')).toBeInTheDocument();
  });
  it('el audio no cambia: se pide la URL al abrir', async () => {
    const fetchPreview = mock();
    saver({ ...pdf, id: 'f4', title: 'Pódcast', file: { ...pdf.file!, filename: 'p.mp3', contentType: 'audio/mpeg' } });
    await waitFor(() => expect(inlineCalls(fetchPreview)).toHaveLength(1));
    expect(screen.queryByRole('button', { name: 'Ver' })).toBeNull();
  });
});
