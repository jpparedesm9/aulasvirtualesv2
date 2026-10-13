import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ClassroomView } from './classroom-view';

const nav = vi.hoisted(() => ({ query: '' }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/courses/c1/learn',
  useSearchParams: () => new URLSearchParams(nav.query),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, video: null } as const;
const link = (id: string, title: string, position: number): MaterialItemDto => ({ ...base, id, kind: 'LINK', title, position, link: { url: 'https://example.org/' + id } });
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: 'Lo esencial.', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Primero', 0), link('b', 'Segundo', 1), link('c', 'Tercero', 2)] },
] };
const progress = (over: object = {}) => ({ tracked: true, course: { done: 1, total: 3, percent: 33 },
  sections: [{ sectionId: 's1', counts: { done: 1, total: 3, percent: 33 } }],
  items: [{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: false, position: 20 }], ...over });

function mockApi(opts: { material?: CourseMaterialDto; progress?: object | 'error' } = {}) {
  const calls: string[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push(`${init?.method ?? 'GET'} ${url}`);
    if (url.includes('/material?view=student')) return Response.json(opts.material ?? material);
    if (url.endsWith('/progress')) return opts.progress === 'error' ? new Response('{}', { status: 500 }) : Response.json(opts.progress ?? progress());
    if (url.includes('/complete')) return Response.json({ itemId: 'x', completed: true, position: 0 });
    return Response.json({});
  });
  return calls;
}

describe('ClassroomView', () => {
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; });

  it('abre en el ítem «Continuar» y muestra el progreso del curso', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    expect(screen.getByRole('progressbar', { name: /Progreso del curso/ })).toHaveAttribute('aria-valuenow', '33');
  });

  it('?item abre ese ítem y uno desconocido cae a «Continuar»', async () => {
    nav.query = 'item=c';
    mockApi();
    const { unmount } = render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Tercero', level: 2 })).toBeInTheDocument();
    unmount();
    nav.query = 'item=zzz';
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
  });

  it('cambia de ítem con Siguiente/Anterior sin recargar', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    expect(await screen.findByRole('heading', { name: 'Tercero', level: 2 })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Siguiente/ })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: /Anterior/ }));
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
  });

  it('sin contenido publicado muestra el estado vacío', async () => {
    mockApi({ material: { ...material, sections: [] } });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
  });

  it('si falla el progreso el aula funciona sin barra', async () => {
    mockApi({ progress: 'error' });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Primero', level: 2 })).toBeInTheDocument();
    expect(screen.queryByRole('progressbar')).toBeNull();
  });

  it('la vista previa muestra el banner y no registra nada', async () => {
    nav.query = 'preview=1';
    const calls = mockApi({ progress: progress({ tracked: false, items: [] }) });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByText(/Vista previa/)).toBeInTheDocument();
    await waitFor(() => expect(calls.some((c) => c.includes('/material?view=student'))).toBe(true));
    expect(calls.filter((c) => c.startsWith('PUT') || c.includes('/complete'))).toEqual([]);
  });

  it('el progreso llega después del material: no se muestra el primer ítem antes del correcto', async () => {
    let release: () => void = () => undefined;
    const gate = new Promise<void>((r) => { release = r; });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json(material);
      if (url.endsWith('/progress')) { await gate; return Response.json(progress()); }
      return Response.json({});
    });
    const { container } = render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await waitFor(() => expect(container.querySelector('[aria-busy="true"]')).not.toBeNull());
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByRole('heading', { name: 'Primero', level: 2 })).toBeNull();
    release();
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Primero', level: 2 })).toBeNull();
  });

  it('al completarse el ítem abierto no avanza solo al siguiente', async () => {
    let completed = false;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/material?view=student')) return Response.json(material);
      if (url.endsWith('/progress')) {
        return Response.json(completed
          ? progress({ items: [{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: true, position: 0 }] })
          : progress({ items: [{ itemId: 'a', completed: true, position: 0 }] }));
      }
      if (url.includes('/complete')) { completed = true; return Response.json({ itemId: 'b', completed: true, position: 0 }); }
      return Response.json({});
    });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    await waitFor(() => expect(completed).toBe(true));
    await new Promise((r) => setTimeout(r, 100));
    expect(screen.getByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Tercero', level: 2 })).toBeNull();
  });
});
