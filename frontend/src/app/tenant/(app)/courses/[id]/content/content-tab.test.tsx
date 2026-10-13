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
