import type { CourseMaterialDto, MaterialSectionDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ContentEditor } from './content-editor';

const nav = vi.hoisted(() => ({ query: '' }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(nav.query),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

type Call = { url: string; method: string; body?: unknown };
const section = (id: string, title: string, position: number): MaterialSectionDto => ({
  id, title, summary: '', position, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [],
});

function mockApi(material: CourseMaterialDto, calls: Call[], options: { failMove?: boolean; failFirstLoad?: boolean; failReload?: boolean; moveGate?: Promise<void>; failPublication?: boolean } = {}) {
  let loads = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) {
      loads += 1;
      if ((options.failFirstLoad && loads === 1) || (options.failReload && loads > 1)) return Response.json({ title: 'Error' }, { status: 500 });
      return Response.json(material);
    }
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 100, maxFileBytes: 10 });
    if (method === 'POST' && url.endsWith('/move') && options.moveGate) await options.moveGate;
    if (method === 'POST' && url.endsWith('/move') && options.failMove) return Response.json({ title: 'Conflicto', code: 'CONFLICT' }, { status: 409 });
    if (method === 'PUT' && url.endsWith('/publication') && options.failPublication) return Response.json({ detail: 'Datos no válidos', code: 'VALIDATION' }, { status: 422 });
    if (method === 'DELETE') return new Response(null, { status: 204 });
    return Response.json({}, { status: method === 'POST' ? 201 : 200 });
  });
}

describe('ContentEditor — secciones', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows the empty state and creates the first section', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [] }, calls);
    const { container } = render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Nueva unidad' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/courses/c1/sections', method: 'POST', body: { title: 'Unidad 1' } }));
  });

  it('renames inline, publishes from the menu and reorders with the keyboard', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0), section('s2', 'Unidad 2', 1)] }, calls);
    const { container } = render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Renombrar «Unidad 1»' }));
    const input = screen.getByRole('textbox', { name: 'Título' });
    await userEvent.clear(input);
    await userEvent.type(input, 'Bienvenida{Enter}');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1', method: 'PATCH', body: { title: 'Bienvenida' } }));

    await userEvent.click(screen.getByRole('button', { name: 'Acciones de la unidad «Unidad 2»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Publicar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s2/publication', method: 'PUT', body: { status: 'PUBLISHED', publishAt: null } }));
    expect(await screen.findByText('Publicado: ya lo ven los estudiantes')).toBeInTheDocument();

    screen.getByRole('button', { name: 'Reordenar «Unidad 2»' }).focus();
    await userEvent.keyboard(' {ArrowUp} ');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s2/move', method: 'POST', body: { position: 0 } }));
    await expectNoA11yViolations(container);
  });

  it('reorders with the move up/down buttons, no dragging needed (WCAG 2.5.7)', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0), section('s2', 'Unidad 2', 1)] }, calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Subir «Unidad 2»' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s2/move', method: 'POST', body: { position: 0 } }));
    await userEvent.click(screen.getByRole('button', { name: 'Bajar «Unidad 1»' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1/move', method: 'POST', body: { position: 1 } }));
  });

  it('reverts and tells the user when a move fails', async () => {
    const calls: Call[] = [];
    let openGate: () => void = () => undefined;
    const moveGate = new Promise<void>((r) => { openGate = r; });
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0), section('s2', 'Unidad 2', 1)] }, calls, { failMove: true, moveGate });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Subir «Unidad 2»' }));
    // el orden optimista se ve antes de que el servidor responda; después se revierte al del servidor
    await waitFor(() => expect(screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual(['Unidad 2', 'Unidad 1']));
    openGate();
    expect(await screen.findByText('Otro cambio se cruzó con el tuyo. Vuelve a intentarlo.')).toBeInTheDocument();
    await waitFor(() => {
      const titles = screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent);
      expect(titles).toEqual(['Unidad 1', 'Unidad 2']);
    });
  });

  it('schedules only in the future', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0)] }, calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de la unidad «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Programar publicación…' }));
    const dialog = await screen.findByRole('dialog', { name: 'Programar publicación' });
    const when = screen.getByLabelText(/Fecha y hora/);
    fireEvent.change(when, { target: { value: '2001-01-01T10:00' } });
    await userEvent.click(screen.getByRole('button', { name: 'Programar' }));
    expect(await screen.findByText('Elige una fecha y hora futuras.')).toBeInTheDocument();
    fireEvent.change(when, { target: { value: '2099-01-01T10:00' } });
    await userEvent.click(screen.getByRole('button', { name: 'Programar' }));
    await waitFor(() => expect(calls.find((c) => c.url === '/bff/tenant/sections/s1/publication')?.body).toMatchObject({ status: 'SCHEDULED' }));
    await waitFor(() => expect(dialog).not.toBeInTheDocument());
  });

  it('warns that draft items stay hidden when their section is published', async () => {
    const calls: Call[] = [];
    const draft = (id: string, title: string, position: number) => ({
      id, sectionId: 's1', kind: 'LINK' as const, block: 'RESOURCES' as const, title, position, status: 'DRAFT' as const, publishAt: null, visibleToStudents: false, file: null, link: { url: 'https://example.org/x' }, video: null,
    });
    mockApi({ courseId: 'c1', canEdit: true, sections: [{ ...section('s1', 'Unidad 1', 0), items: [draft('i1', 'Uno', 0), draft('i2', 'Dos', 1)] }] }, calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de la unidad «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Publicar' }));
    expect(await screen.findByText('Unidad publicada. Sus 2 ítems siguen en borrador y no se verán hasta que los publiques')).toBeInTheDocument();
    expect(screen.queryByText('Publicado: ya lo ven los estudiantes')).toBeNull();
  });

  it('maps a VALIDATION error to the future-date message only when scheduling', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0)] }, calls, { failPublication: true });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de la unidad «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Publicar' }));
    expect(await screen.findByText('Datos no válidos')).toBeInTheDocument();
    expect(screen.queryByText('Elige una fecha y hora futuras.')).toBeNull();

    await userEvent.click(screen.getByRole('button', { name: 'Acciones de la unidad «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Programar publicación…' }));
    fireEvent.change(screen.getByLabelText(/Fecha y hora/), { target: { value: '2099-01-01T10:00' } });
    await userEvent.click(screen.getByRole('button', { name: 'Programar' }));
    expect(await screen.findByText('Elige una fecha y hora futuras.')).toBeInTheDocument();
  });

  it('deletes a section after confirming', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0)] }, calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de la unidad «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1', method: 'DELETE', body: undefined }));
  });

  it('offers a retry when loading fails', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0)] }, calls, { failFirstLoad: true });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('No se pudo cargar el contenido.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByRole('heading', { name: 'Unidad 1' })).toBeInTheDocument();
  });

  it('hides every editing control when the backend says the user cannot edit', async () => {
    const calls: Call[] = [];
    mockApi({ courseId: 'c1', canEdit: false, sections: [section('s1', 'Unidad 1', 0)] }, calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByRole('heading', { name: 'Unidad 1' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Nueva unidad' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Acciones de la unidad/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Renombrar/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Reordenar/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Subir|Bajar/ })).not.toBeInTheDocument();
  });

  it('shows the student empty state without any call to action when the user cannot edit', async () => {
    mockApi({ courseId: 'c1', canEdit: false, sections: [] }, []);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Nueva unidad' })).not.toBeInTheDocument();
  });

  it('announces loading with a skeleton status', async () => {
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0)] }, []);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(screen.getByRole('status', { name: 'Cargando…' })).toBeInTheDocument();
    expect(await screen.findByRole('heading', { name: 'Unidad 1' })).toBeInTheDocument();
  });

  it('keeps the editor and shows a non-destructive warning when a refetch fails with cached data', async () => {
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0), section('s2', 'Unidad 2', 1)] }, [], { failReload: true });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Subir «Unidad 2»' }));
    expect(await screen.findByText('No se pudo actualizar el contenido. Mostramos la última versión cargada.')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Unidad 1' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Nueva unidad' })).toBeInTheDocument();
  });
});

describe('ContentEditor — plegado', () => {
  beforeEach(() => { vi.restoreAllMocks(); window.localStorage.clear(); nav.query = ''; });

  it('unfolds and scrolls to the unit named by ?unit=', async () => {
    window.localStorage.setItem('aulas:editor:collapsed:c1', JSON.stringify(['s1', 's2']));
    const scrolled: string[] = [];
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (this: HTMLElement) { scrolled.push(this.id); });
    nav.query = 'unit=s2';
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0), section('s2', 'Unidad 2', 1)] }, []);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await waitFor(() => expect(screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 2»' })).toHaveAttribute('aria-expanded', 'true'));
    expect(screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 1»' })).toHaveAttribute('aria-expanded', 'false');
    expect(scrolled).toEqual(['unit-s2']);
    // Solo una vez: plegarla de nuevo no la vuelve a desplegar.
    await userEvent.click(screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 2»' }));
    expect(screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 2»' })).toHaveAttribute('aria-expanded', 'false');
    expect(scrolled).toEqual(['unit-s2']);
  });

  it('collapses all, expands all and remembers the fold', async () => {
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0), section('s2', 'Unidad 2', 1)] }, []);
    const view = render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('2 unidades · 0 elementos')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Plegar todo' }));
    for (const name of ['Mostrar u ocultar la unidad «Unidad 1»', 'Mostrar u ocultar la unidad «Unidad 2»']) {
      expect(screen.getByRole('button', { name })).toHaveAttribute('aria-expanded', 'false');
    }
    view.unmount();
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 1»' })).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(screen.getByRole('button', { name: 'Desplegar todo' }));
    expect(screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 1»' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('unfolds a folded section when an item is moved into it and keeps the row menu focusable', async () => {
    const it1 = { id: 'i1', sectionId: 's1', kind: 'LINK', block: 'RESOURCES', title: 'Bibliografía', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: { url: 'https://example.org/x' }, video: null } as MaterialSectionDto['items'][number];
    mockApi({ courseId: 'c1', canEdit: true, sections: [{ ...section('s1', 'Unidad 1', 0), items: [it1] }, section('s2', 'Unidad 2', 1)] }, []);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const toggle2 = await screen.findByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 2»' });
    await userEvent.click(toggle2);
    expect(toggle2).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(screen.getByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Mover a la unidad «Unidad 2»' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 2»' })).toHaveAttribute('aria-expanded', 'true'));
    expect(window.localStorage.getItem('aulas:editor:collapsed:c1')).toBeNull();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Acciones de «Bibliografía»' })).toHaveFocus());
  });

  it('unfolds a folded section when something is added to it', async () => {
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0)] }, []);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const toggle = await screen.findByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 1»' });
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(screen.getByRole('button', { name: 'Agregar a «Unidad 1»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Enlace o vídeo de YouTube' }));
    // el diálogo abierto oculta el resto al árbol accesible: se consulta con `hidden`
    expect(screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 1»', hidden: true })).toHaveAttribute('aria-expanded', 'true');
  });

  it('renders the trailing control while loading and when loading fails', async () => {
    mockApi({ courseId: 'c1', canEdit: true, sections: [] }, [], { failFirstLoad: true });
    render(<ContentEditor courseId="c1" timezone="UTC" trailing={<span>extra</span>} />);
    expect(screen.getByRole('status', { name: 'Cargando…' })).toBeInTheDocument();
    expect(screen.getByText('extra')).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: 'Reintentar' }, { timeout: 8000 })).toBeInTheDocument();
    expect(screen.getByText('extra')).toBeInTheDocument();
  }, 15000);

  it('renders the trailing control in every state', async () => {
    mockApi({ courseId: 'c1', canEdit: true, sections: [] }, []);
    render(<ContentEditor courseId="c1" timezone="UTC" trailing={<span>extra</span>} />);
    expect(await screen.findByText('extra')).toBeInTheDocument();
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    expect(screen.getByText('extra')).toBeInTheDocument();
  });
});
