import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ContentTab } from './content-tab';

const nav = vi.hoisted(() => ({ query: '' }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(nav.query),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { status: 'PUBLISHED', publishAt: '2026-01-01T00:00:00Z', visibleToStudents: true, file: null, link: null, video: null } as const;
const studentMaterial = { courseId: 'c1', canEdit: false, sections: [{ id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true,
  items: [{ ...base, id: 'l1', sectionId: 's1', kind: 'LINK', title: 'Álgebra en línea', position: 0, link: { url: 'https://example.org/a' } }] }] };
function mockLinked(calls: string[]) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (url.endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
    return Response.json(url.includes('view=student') ? studentMaterial : material);
  });
}

const material = { courseId: 'c1', canEdit: true, sections: [] };

describe('ContentTab — enlace al minuto', () => {
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; });
  afterEach(() => { nav.query = ''; });

  it('editorWithValidLinkLandsOnThePreviewedItem', async () => {
    nav.query = 'item=l1&t=30';
    mockLinked([]);
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByRole('heading', { name: 'Álgebra en línea' })).toBeInTheDocument();
    expect(screen.getByRole('switch', { name: 'Ver como estudiante' })).toBeChecked();
    // Salir de la vista previa funciona como siempre.
    await userEvent.click(screen.getByRole('switch', { name: 'Ver como estudiante' }));
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
  });

  it('editorWithAnS3VideoLinkShowsTheCommentsPanelInThePreview', async () => {
    nav.query = 'item=v1&t=30';
    const s3 = { ...base, id: 'v1', sectionId: 's1', kind: 'VIDEO', title: 'Clase S3', position: 0,
      video: { videoId: 'm1', provider: 'S3', externalId: 'k', status: 'READY', durationSeconds: 600, thumbnailUrl: null, embedUrl: null } };
    const withVideo = { courseId: 'c1', canEdit: false, sections: [{ ...studentMaterial.sections[0]!, items: [s3] }] };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      if (url.includes('view=student')) return Response.json(withVideo);
      if (url.endsWith('/playback')) return Response.json({ type: 'file', url: 'https://s3.test/c.mp4?sig', embedUrl: null, expiresAt: null });
      if (url.endsWith('/forum/video/by-item/v1')) return Response.json({ spaceId: 'sp1', durationSeconds: 600, writable: true });
      if (url.endsWith('/forum/spaces/sp1/space')) return Response.json({ courseId: 'c1', spaceId: 'sp1', kind: 'VIDEO', writable: true, reopened: false, canPost: true, canAnnounce: false, canModerate: true, canReopen: false });
      if (url.includes('/forum/spaces/sp1/topics')) return Response.json({ items: [], nextCursor: null });
      return Response.json(material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByRole('heading', { name: 'Comentarios del vídeo' })).toBeInTheDocument();
    expect(screen.getByRole('switch', { name: 'Ver como estudiante' })).toBeChecked();
    expect(await screen.findByRole('button', { name: 'Comentar en este momento' })).toBeInTheDocument();
  });

  it('editorFollowingALinkSeesASkeletonInsteadOfAFlashOfTheEditor', async () => {
    nav.query = 'item=l1&t=30';
    let release!: () => void;
    const gate = new Promise<void>((r) => { release = r; });
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      calls.push(url);
      if (url.endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      if (url.includes('view=student')) { await gate; return Response.json(studentMaterial); }
      return Response.json(material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByRole('status', { name: 'Cargando…' })).toBeInTheDocument();
    // mientras la vista de estudiante no resuelve, ni se monta el editor ni se pide su material
    expect(screen.queryByText('Este curso aún no tiene contenido')).toBeNull();
    expect(calls.some((c) => c.endsWith('/material'))).toBe(false);
    release();
    expect(await screen.findByRole('heading', { name: 'Álgebra en línea' })).toBeInTheDocument();
    expect(screen.queryByRole('status', { name: 'Cargando…' })).toBeNull();
  });

  it('editorFallsBackToTheEditorWhenTheStudentViewFails', async () => {
    nav.query = 'item=l1';
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      if (url.includes('view=student')) return new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'X' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
      return Response.json(material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByText('Este curso aún no tiene contenido', {}, { timeout: 8000 })).toBeInTheDocument();
    expect(screen.queryByRole('status', { name: 'Cargando…' })).toBeNull();
  }, 15000);

  it('aLaterLinkTakesAnEditorWhoTurnedThePreviewOffBackToThePreview', async () => {
    nav.query = 'item=l1';
    const two = { ...studentMaterial, sections: [{ ...studentMaterial.sections[0]!, items: [...studentMaterial.sections[0]!.items,
      { ...base, id: 'l2', sectionId: 's1', kind: 'LINK', title: 'Geometría en línea', position: 1, link: { url: 'https://example.org/g' } }] }] };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      return Response.json(url.includes('view=student') ? two : material);
    });
    const view = render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByRole('heading', { name: 'Álgebra en línea' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('switch', { name: 'Ver como estudiante' }));
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    // un enlace distinto (otro ítem) vuelve a llevarlo a la vista previa
    nav.query = 'item=l2';
    view.rerender(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByRole('heading', { name: 'Geometría en línea' })).toBeInTheDocument();
    expect(screen.getByRole('switch', { name: 'Ver como estudiante' })).toBeChecked();
  });

  it('editorWithUnknownItemKeepsTheEditor', async () => {
    nav.query = 'item=nope';
    mockLinked([]);
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    expect(screen.getByRole('switch', { name: 'Ver como estudiante' })).not.toBeChecked();
  });

  it('editorWithoutParamsKeepsTheEditor', async () => {
    const calls: string[] = [];
    mockLinked(calls);
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    expect(calls.some((c) => c.includes('view=student'))).toBe(false);
  });

  it('studentBehaviorUnchanged', async () => {
    nav.query = 'item=l1';
    const calls: string[] = [];
    mockLinked(calls);
    render(<ContentTab courseId="c1" canEdit={false} />);
    expect(await screen.findByRole('heading', { name: 'Álgebra en línea' })).toBeInTheDocument();
    expect(screen.queryByRole('switch', { name: 'Ver como estudiante' })).toBeNull();
  });
});

describe('ContentTab', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('students get the viewer only', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { calls.push(String(input)); return Response.json(material); });
    render(<ContentTab courseId="c1" canEdit={false} />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    expect(screen.queryByRole('switch', { name: 'Ver como estudiante' })).toBeNull();
    expect(calls).toContain('/bff/tenant/courses/c1/material?view=student');
  });

  it('editors switch between the editor and the student preview', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      calls.push(String(input));
      if (String(input).endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      return Response.json(material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('switch', { name: 'Ver como estudiante' }));
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    await waitFor(() => expect(calls).toContain('/bff/tenant/courses/c1/material?view=student'));
  });

  it('puts an h2 above the h3 headings of the editor and viewer', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(material));
    render(<ContentTab courseId="c1" canEdit={false} />);
    await screen.findByText('Todavía no hay contenido');
    expect(screen.getByRole('heading', { level: 2, name: 'Contenido' })).toBeInTheDocument();
  });
});
