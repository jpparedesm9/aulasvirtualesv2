import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { MaterialViewer } from './material-viewer';

const nav = vi.hoisted(() => ({ query: '' }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(nav.query),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { status: 'PUBLISHED', publishAt: '2026-01-01T00:00:00Z', visibleToStudents: true, file: null, link: null, video: null } as const;
const video: MaterialItemDto = { ...base, id: 'v1', sectionId: 's1', kind: 'VIDEO', title: 'Clase grabada', position: 0,
  video: { videoId: 'mv1', provider: 'YOUTUBE', externalId: 'dQw4w9WgXcQ', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ' } };
const pdf: MaterialItemDto = { ...base, id: 'f1', sectionId: 's1', kind: 'FILE', title: 'Guía', position: 1,
  file: { assetId: 'a1', filename: 'guia.pdf', contentType: 'application/pdf', sizeBytes: 2048 } };
const link: MaterialItemDto = { ...base, id: 'l1', sectionId: 's2', kind: 'LINK', title: 'Álgebra en línea', position: 0, link: { url: 'https://example.org/algebra' } };
const forumItem: MaterialItemDto = { ...base, id: 'fo1', sectionId: 's2', kind: 'FORUM', title: 'Debate semanal', position: 1 };
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: 'Lo esencial.', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [video, pdf] },
  { id: 's2', title: 'Unidad 2', summary: '', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link, forumItem] },
] };

function mockApi(calls: string[]) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (url.includes('/material?view=student')) return Response.json(material);
    if (url.includes('disposition=inline')) return Response.json({ url: 'https://s3.test/guia.pdf?inline' });
    if (url.includes('disposition=attachment')) return Response.json({ url: 'https://s3.test/guia.pdf?attachment' });
    return Response.json({});
  });
}

const s3video: MaterialItemDto = { ...video, id: 'v2', title: 'Clase S3', position: 2,
  video: { videoId: 'mv2', provider: 'S3', externalId: 'k', status: 'READY', durationSeconds: 600, thumbnailUrl: null, embedUrl: null } };
const withS3: CourseMaterialDto = { ...material, sections: [{ ...material.sections[0]!, items: [video, pdf, s3video] }, material.sections[1]!] };
function mockWithS3() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.includes('/material?view=student')) return Response.json(withS3);
    if (url.includes('/items/v2/playback')) return Response.json({ type: 'file', url: 'https://s3.test/clase.mp4?sig', embedUrl: null, expiresAt: null });
    return Response.json({});
  });
}

describe('MaterialViewer — enlace al minuto', () => {
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; });
  afterEach(() => { nav.query = ''; });

  it('opensTheItemFromTheQuery', async () => {
    nav.query = 'item=v2&t=222';
    mockWithS3();
    render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByRole('heading', { name: 'Clase S3' })).toBeInTheDocument();
    const el = (await screen.findByLabelText('Vídeo: Clase S3')) as HTMLVideoElement;
    expect(el.currentTime).toBe(0);
    fireEvent.loadedMetadata(el);
    expect(el.currentTime).toBe(222);
    // Volver a la lista no reabre el ítem.
    await userEvent.click(screen.getByRole('button', { name: /Volver/ }));
    expect(await screen.findByRole('button', { name: 'Unidad 1' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Clase S3' })).toBeNull();
  });

  it('invalidTimeIsIgnored', async () => {
    nav.query = 'item=v2&t=-5';
    mockWithS3();
    render(<MaterialViewer courseId="c1" />);
    const el = (await screen.findByLabelText('Vídeo: Clase S3')) as HTMLVideoElement;
    fireEvent.loadedMetadata(el);
    expect(el.currentTime).toBe(0);
  });

  it('unknownItemIsIgnored', async () => {
    nav.query = 'item=nope&t=30';
    mockWithS3();
    render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Unidad 1' })).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
    expect(screen.queryByRole('article')).toBeNull();
  });
});

describe('MaterialViewer', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('studentSeesForumItemOnlyWhenPublished', async () => {
    // El servidor solo entrega al estudiante lo publicado: el foro en borrador no llega en la respuesta.
    const draftForum: MaterialItemDto = { ...forumItem, id: 'fo2', title: 'Foro en borrador', status: 'DRAFT', visibleToStudents: false };
    const published = material;
    const withoutDrafts = { ...published, sections: published.sections.map((s) => ({ ...s, items: s.items.filter((i) => i.id !== draftForum.id) })) };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => Response.json(String(input).includes('/material?view=student') ? withoutDrafts : {}));
    const { container } = render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Debate semanal/ }));
    expect(screen.queryByRole('button', { name: /Foro en borrador/ })).toBeNull();
    expect(screen.getByRole('link', { name: /Ir al foro/ })).toHaveAttribute('href', '/courses/c1/community/activities/fo1');
    await expectNoA11yViolations(container);
  });

  it('lists published sections and filters by title ignoring accents', async () => {
    const calls: string[] = [];
    mockApi(calls);
    const { container } = render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Unidad 1' })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByText('Lo esencial.')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }), 'algebra');
    expect(screen.getByRole('button', { name: /Álgebra en línea/ })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Clase grabada/ })).toBeNull();
    await userEvent.clear(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }));
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar en el contenido' }), 'zzz');
    expect(screen.getByText('Nada coincide con «zzz»')).toBeInTheDocument();
  });

  it('opens items with previous/next: YouTube without cookies, PDF inline, downloads signed', async () => {
    const calls: string[] = [];
    mockApi(calls);
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    const { container } = render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase grabada/ }));
    expect(screen.getByRole('heading', { name: 'Clase grabada' })).toHaveFocus();
    const article = screen.getByRole('article');
    expect(article.className).toContain('animate-in');
    expect(article.className).toContain('motion-reduce:animate-none');
    expect(screen.getByTitle('Vídeo: Clase grabada')).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
    expect(screen.getByText('1 de 4')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Anterior' })).toBeDisabled();
    await expectNoA11yViolations(container, { iframes: false });

    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(await screen.findByTitle('Documento: Guía')).toHaveAttribute('src', 'https://s3.test/guia.pdf?inline');
    await userEvent.click(screen.getByRole('button', { name: 'Descargar' }));
    await waitFor(() => expect(click).toHaveBeenCalled());
    expect(calls.some((u) => u.endsWith('/bff/tenant/items/f1/file?disposition=attachment'))).toBe(true);

    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    const open = screen.getByRole('link', { name: /Abrir enlace/ });
    expect(open).toHaveAttribute('href', 'https://example.org/algebra');
    expect(open).toHaveAttribute('rel', 'noopener noreferrer');
    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(screen.getByRole('link', { name: 'Ir al foro' })).toHaveAttribute('href', '/courses/c1/community/activities/fo1');
    expect(screen.getByRole('button', { name: 'Siguiente' })).toBeDisabled();

    await userEvent.click(screen.getByRole('button', { name: 'Volver al contenido' }));
    await waitFor(() => expect(screen.getByRole('button', { name: /Debate semanal/ })).toHaveFocus());
  });

  it('shows a friendly empty state', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ courseId: 'c1', canEdit: false, sections: [] }));
    render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
  });

  it('does not render an iframe for an embed URL outside youtube-nocookie', async () => {
    const evil = { ...material, sections: [{ ...material.sections[0]!, items: [{ ...video, video: { ...video.video!, embedUrl: 'https://evil.example/embed/x' } }] }] };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(evil));
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase grabada/ }));
    expect(screen.queryByTitle('Vídeo: Clase grabada')).toBeNull();
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
  });

  it('shows an alert when the signed inline URL fails to load', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json({ ...material, sections: [{ ...material.sections[0]!, items: [pdf] }] });
      return Response.json({ message: 'boom' }, { status: 500 });
    });
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Guía/ }));
    expect(await screen.findByText(/No se pudo cargar la vista previa/)).toBeInTheDocument();
    expect(screen.queryByTitle('Documento: Guía')).toBeNull();
  });

  it('keeps showing the cached list when a background refetch fails', async () => {
    let fail = false;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).includes('/material?view=student')) return fail ? Response.json({ message: 'boom' }, { status: 500 }) : Response.json(material);
      return Response.json({});
    });
    render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Unidad 1' })).toBeInTheDocument();
    fail = true;
    await act(async () => { window.dispatchEvent(new Event('visibilitychange')); });
    await waitFor(() => expect((globalThis.fetch as ReturnType<typeof vi.fn>).mock.calls.filter((c: unknown[]) => String(c[0]).includes('/material?view=student')).length).toBeGreaterThan(1));
    expect(screen.getByRole('button', { name: 'Unidad 1' })).toBeInTheDocument();
    expect(screen.queryByText(/No se pudo cargar/)).toBeNull();
  });

  describe('URL firmada inline caducada', () => {
    const mp3: MaterialItemDto = { ...pdf, id: 'f4', title: 'Pódcast', file: { ...pdf.file!, filename: 'p.mp3', contentType: 'audio/mpeg' } };
    let serial = 0;
    const openWithRotatingUrls = async (item: MaterialItemDto, name: RegExp) => {
      serial = 0;
      const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
        const url = String(input);
        if (url.includes('/material?view=student')) return Response.json({ ...material, sections: [{ ...material.sections[0]!, items: [item] }] });
        if (url.includes('disposition=inline')) return Response.json({ url: `https://s3.test/f?v=${++serial}` });
        return Response.json({});
      });
      render(<MaterialViewer courseId="c1" />);
      await userEvent.click(await screen.findByRole('button', { name }));
      return spy;
    };
    const inlineCalls = (spy: { mock: { calls: unknown[][] } }) => spy.mock.calls.filter((c) => String(c[0]).includes('disposition=inline')).length;

    it('re-pide la URL del audio al fallar, conserva la posición y reanuda si sonaba', async () => {
      const spy = await openWithRotatingUrls(mp3, /Pódcast/);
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
      const spy = await openWithRotatingUrls(pdf, /Guía/);
      const frame = await screen.findByTitle('Documento: Guía');
      expect(frame).toHaveAttribute('src', 'https://s3.test/f?v=1');
      fireEvent.error(frame);
      await waitFor(() => expect(screen.getByTitle('Documento: Guía')).toHaveAttribute('src', 'https://s3.test/f?v=2'));
      fireEvent.error(screen.getByTitle('Documento: Guía'));
      await new Promise((r) => setTimeout(r, 50));
      expect(inlineCalls(spy)).toBe(2);
    });
  });

  const openItem = async (items: MaterialItemDto[], name: RegExp) => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json({ ...material, sections: [{ ...material.sections[0]!, items }] });
      if (url.includes('disposition=inline')) return Response.json({ url: 'https://s3.test/f?inline' });
      return Response.json({});
    });
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name }));
  };

  it('embeds YouTube with strict-origin-when-cross-origin (no-referrer causes YouTube error 153)', async () => {
    await openItem([video], /Clase grabada/);
    expect(screen.getByTitle('Vídeo: Clase grabada')).toHaveAttribute('referrerpolicy', 'strict-origin-when-cross-origin');
  });

  it('sandboxes the plain-text frame', async () => {
    const txt: MaterialItemDto = { ...pdf, id: 'f2', title: 'Notas', file: { ...pdf.file!, filename: 'n.txt', contentType: 'text/plain' } };
    await openItem([txt], /Notas/);
    expect(await screen.findByTitle('Documento: Notas')).toHaveAttribute('sandbox', '');
  });

  it('does not sandbox the PDF (the native viewer needs it)', async () => {
    await openItem([pdf], /Guía/);
    expect(await screen.findByTitle('Documento: Guía')).not.toHaveAttribute('sandbox');
  });

  it('never frames an SVG', async () => {
    const svg: MaterialItemDto = { ...pdf, id: 'f3', title: 'Dibujo', file: { ...pdf.file!, filename: 'd.svg', contentType: 'image/svg+xml' } };
    await openItem([svg], /Dibujo/);
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
    expect(document.querySelector('iframe, img, object, embed')).toBeNull();
  });

  it('renders the external link only for http(s) URLs', async () => {
    const bad: MaterialItemDto = { ...link, link: { url: 'javascript:alert(1)' } };
    await openItem([bad], /Álgebra en línea/);
    expect(screen.queryByRole('link', { name: /Abrir enlace/ })).toBeNull();
    expect(screen.getByText(/no se puede mostrar aquí/)).toBeInTheDocument();
  });
});

describe('MaterialViewer — Bunny', () => {
  beforeEach(() => vi.restoreAllMocks());

  const bunny = (status: string): MaterialItemDto => ({ ...base, id: 'b1', sectionId: 's1', kind: 'VIDEO', title: 'Clase Bunny', position: 0,
    video: { videoId: 'mv2', provider: 'BUNNY', externalId: 'g-1', status: status as never, durationSeconds: 75, thumbnailUrl: null, embedUrl: null } });
  const course = (item: MaterialItemDto): CourseMaterialDto => ({ courseId: 'c1', canEdit: false, sections: [
    { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [item] }] });

  it('plays Bunny videos with a freshly signed URL and the right iframe permissions', async () => {
    const signed = 'https://player.mediadelivery.net/embed/12345/g-1?token=abc&expires=9';
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      calls.push(String(input));
      if (String(input).endsWith('/playback')) return Response.json({ embedUrl: signed, expiresAt: new Date(Date.now() + 900_000).toISOString() });
      return Response.json(course(bunny('READY')));
    });
    const { container } = render(<MaterialViewer courseId="c1" />);
    expect(await screen.findByText('1:15')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /Clase Bunny/ }));
    const frame = await screen.findByTitle('Vídeo: Clase Bunny');
    expect(frame).toHaveAttribute('src', signed);
    expect(frame.getAttribute('allow')).toContain('encrypted-media');
    expect(calls).toContain('/bff/tenant/items/b1/playback');
    await expectNoA11yViolations(container, { iframes: false });
  });

  it('explains the wait while the video is still processing', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(course(bunny('PROCESSING'))));
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase Bunny/ }));
    expect(await screen.findByText(/El vídeo se está procesando/)).toBeInTheDocument();
    expect(fetch.mock.calls.some(([u]) => String(u).endsWith('/playback'))).toBe(false);
  });

  it('says the video failed without asking for a playback URL', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(course(bunny('FAILED'))));
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase Bunny/ }));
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
      return Response.json(course(bunny('READY')));
    });
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase Bunny/ }));
    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.queryByTitle('Vídeo: Clase Bunny')).toBeNull();
  });

  it('never mounts the player with an embed URL that is not https', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/playback')) return Response.json({ embedUrl: 'javascript:alert(1)', expiresAt: new Date(Date.now() + 900_000).toISOString() });
      return Response.json(course(bunny('READY')));
    });
    render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase Bunny/ }));
    await waitFor(() => expect(screen.getByText('No se pudo cargar el reproductor. Vuelve a intentarlo.')).toBeInTheDocument());
    expect(screen.queryByTitle('Vídeo: Clase Bunny')).toBeNull();
  });
});

describe('MaterialViewer — S3', () => {
  beforeEach(() => vi.restoreAllMocks());

  const s3: MaterialItemDto = { ...base, id: 'm1', sectionId: 's1', kind: 'VIDEO', title: 'Clase S3', position: 0,
    video: { videoId: 'mv3', provider: 'S3', externalId: 'a-1', status: 'READY', durationSeconds: null, thumbnailUrl: null, embedUrl: null } };
  const course: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
    { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [s3] }] };

  it('plays S3 videos natively and asks for a fresh playback URL when the video fails', async () => {
    let serial = 0;
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/playback')) {
        return Response.json({ type: 'file', embedUrl: null, url: `https://s3.test/clase.mp4?v=${++serial}`, expiresAt: new Date(Date.now() + 3_600_000).toISOString() });
      }
      // Este caso no trata de los comentarios: el ítem no tiene espacio (sin panel).
      if (String(input).includes('/forum/video/by-item/')) return new Response(JSON.stringify({ status: 404, code: 'NOT_FOUND' }), { status: 404, headers: { 'content-type': 'application/problem+json' } });
      return Response.json(course);
    });
    const { container } = render(<MaterialViewer courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Clase S3/ }));
    const video = await screen.findByLabelText('Vídeo: Clase S3');
    expect(video).toHaveAttribute('src', 'https://s3.test/clase.mp4?v=1');
    await expectNoA11yViolations(container);
    fireEvent.error(video);
    await waitFor(() => expect(screen.getByLabelText('Vídeo: Clase S3')).toHaveAttribute('src', 'https://s3.test/clase.mp4?v=2'));
    expect(fetch.mock.calls.filter(([u]) => String(u).endsWith('/playback'))).toHaveLength(2);
  });
});
