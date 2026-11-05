import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { within } from '@testing-library/react';
import { ContentTab } from './content-tab';

const nav = vi.hoisted(() => ({ query: '', push: vi.fn(), replace: vi.fn() }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: nav.push, replace: nav.replace, refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => '/',
  useSearchParams: () => new URLSearchParams(nav.query),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { status: 'PUBLISHED', publishAt: '2026-01-01T00:00:00Z', visibleToStudents: true, file: null, link: null, video: null, block: 'RESOURCES' } as const;
const studentMaterial = { courseId: 'c1', canEdit: false, sections: [{ id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true,
  items: [{ ...base, id: 'l1', sectionId: 's1', kind: 'LINK', title: 'Álgebra en línea', position: 0, link: { url: 'https://example.org/a' } }] }] };
const material = { courseId: 'c1', canEdit: true, sections: [] };
const quota = { fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 };
const calendar = { events: [], deadlines: [], meetingsEnabled: false };

/** Respuestas comunes: cuota del editor, calendario vacío y progreso sin seguimiento; el material lo decide cada prueba. */
function common(url: string): Response | null {
  if (url.endsWith('/quota')) return Response.json(quota);
  if (url.includes('tenant/calendar?')) return Response.json(calendar);
  if (url.endsWith('/progress')) return Response.json({ tracked: false, course: { done: 0, total: 0, percent: 0 }, sections: [], items: [] });
  return null;
}
function mockMaterial(student: unknown, editor: unknown, calls: string[] = []) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    return common(url) ?? Response.json(url.includes('view=student') ? student : editor);
  });
  return calls;
}
const mockLinked = (calls: string[] = []) => mockMaterial(studentMaterial, material, calls);
const tabFor = (canEdit: boolean) => <ContentTab courseId="c1" canEdit={canEdit} timezone="America/Guayaquil" />;

describe('ContentTab — enlace al minuto', () => {
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; nav.push.mockClear(); nav.replace.mockClear(); });
  afterEach(() => { nav.query = ''; });

  it('editorWithValidLinkIsSentToTheClassroomPreviewKeepingTheSecond', async () => {
    nav.query = 'item=l1&t=30';
    mockLinked();
    render(tabFor(true));
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l1&t=30&preview=1'));
    expect(nav.replace).toHaveBeenCalledTimes(1);
    // Mientras llega al aula no se muestra ni el editor ni la rejilla.
    expect(screen.queryByText('Este curso aún no tiene contenido')).toBeNull();
    expect(screen.queryByRole('heading', { name: 'Mis unidades de estudio' })).toBeNull();
  });

  it('editorWithALinkWithoutTimeIsSentWithoutT', async () => {
    nav.query = 'item=l1';
    mockLinked();
    render(tabFor(true));
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l1&preview=1'));
  });

  it('editorFollowingALinkSeesASkeletonInsteadOfAFlashOfTheEditor', async () => {
    nav.query = 'item=l1&t=30&edit=1';
    let release!: () => void;
    const gate = new Promise<void>((r) => { release = r; });
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      calls.push(url);
      if (url.includes('view=student')) { await gate; return Response.json(studentMaterial); }
      return common(url) ?? Response.json(material);
    });
    render(tabFor(true));
    expect(await screen.findByRole('status', { name: 'Cargando…' })).toBeInTheDocument();
    // mientras la vista de estudiante no resuelve, ni se monta el editor ni se pide su material ni se navega
    expect(screen.queryByText('Este curso aún no tiene contenido')).toBeNull();
    expect(calls.some((c) => c.endsWith('/material'))).toBe(false);
    expect(nav.replace).not.toHaveBeenCalled();
    release();
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l1&t=30&preview=1'));
    expect(screen.queryByText('Este curso aún no tiene contenido')).toBeNull();
  });

  it('editorFallsBackToTheEditorWhenTheStudentViewFails', async () => {
    nav.query = 'item=l1&edit=1';
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('view=student')) return new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'X' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
      return common(url) ?? Response.json(material);
    });
    render(tabFor(true));
    expect(await screen.findByText('Este curso aún no tiene contenido', {}, { timeout: 8000 })).toBeInTheDocument();
    expect(screen.queryByRole('status', { name: 'Cargando…' })).toBeNull();
    expect(nav.replace).not.toHaveBeenCalled();
  }, 15000);

  it('aDifferentLinkedItemIsSentToItsOwnClassroomPreview', async () => {
    nav.query = 'item=l1';
    const two = { ...studentMaterial, sections: [{ ...studentMaterial.sections[0]!, items: [...studentMaterial.sections[0]!.items,
      { ...base, id: 'l2', sectionId: 's1', kind: 'LINK', title: 'Geometría en línea', position: 1, link: { url: 'https://example.org/g' } }] }] };
    mockMaterial(two, material);
    const view = render(tabFor(true));
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l1&preview=1'));
    nav.query = 'item=l2';
    view.rerender(tabFor(true));
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l2&preview=1'));
  });

  it('editorWithUnknownItemKeepsTheEditor', async () => {
    nav.query = 'item=nope&edit=1';
    mockLinked();
    render(tabFor(true));
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    expect(screen.getByRole('switch', { name: 'Ver como estudiante' })).not.toBeChecked();
  });

  it('editorWithUnknownItemAndNoEditSeesTheGrid', async () => {
    nav.query = 'item=nope';
    mockLinked();
    render(tabFor(true));
    expect(await screen.findByRole('button', { name: 'Editar contenido' })).toBeInTheDocument();
    expect(nav.replace).not.toHaveBeenCalled();
  });

  it('studentSeesTheGridWithoutTheSwitchNorRedirects', async () => {
    nav.query = 'item=l1';
    mockLinked();
    render(tabFor(false));
    expect(await screen.findByRole('link', { name: /Unidad 1/ })).toHaveAttribute('href', '/courses/c1/units/s1');
    expect(screen.queryByRole('switch', { name: 'Ver como estudiante' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Editar contenido' })).toBeNull();
    expect(nav.replace).not.toHaveBeenCalled();
  });
});

describe('ContentTab', () => {
  const switchName = { name: 'Ver como estudiante' };
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; nav.push.mockClear(); });
  afterEach(() => { nav.query = ''; window.history.replaceState(null, '', '/'); });

  it('students get the grid only', async () => {
    const calls = mockMaterial(material, material);
    render(tabFor(false));
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 2, name: 'Mis unidades de estudio' })).toBeInTheDocument();
    expect(screen.queryByRole('switch', switchName)).toBeNull();
    expect(calls).toContain('/bff/tenant/courses/c1/material?view=student');
  });

  it('editors without ?edit see the editor grid with «Editar contenido», which opens the editor and writes edit=1', async () => {
    window.history.replaceState(null, '', '/courses/c1?tab=content');
    const calls = mockMaterial(studentMaterial, { ...studentMaterial, canEdit: true });
    render(tabFor(true));
    expect(await screen.findByRole('link', { name: /Unidad 1/ })).toHaveAttribute('href', '/courses/c1/units/s1');
    expect(calls).toContain('/bff/tenant/courses/c1/material');
    expect(calls.some((c) => c.includes('view=student'))).toBe(false);
    expect(screen.queryByRole('switch', switchName)).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Editar contenido' }));
    expect(await screen.findByRole('button', { name: 'Plegar todo' })).toBeInTheDocument();
    const url = new URL(window.location.href);
    expect(url.searchParams.get('edit')).toBe('1');
    expect(url.searchParams.get('tab')).toBe('content');
  });

  it('«Ver unidades» next to the switch leaves the editor, removes edit from the address and shows the grid again', async () => {
    nav.query = 'edit=1';
    window.history.replaceState(null, '', '/courses/c1?tab=content&edit=1');
    mockMaterial(studentMaterial, { ...studentMaterial, canEdit: true });
    render(tabFor(true));
    await screen.findByRole('button', { name: 'Plegar todo' });
    const back = screen.getByRole('button', { name: 'Ver unidades' });
    const bar = screen.getByRole('switch', switchName).closest('div.justify-between') as HTMLElement;
    expect(within(bar).getByRole('button', { name: 'Ver unidades' })).toBe(back);
    await userEvent.click(back);
    expect(await screen.findByRole('button', { name: 'Editar contenido' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Plegar todo' })).toBeNull();
    const url = new URL(window.location.href);
    expect(url.searchParams.has('edit')).toBe(false);
    expect(url.searchParams.get('tab')).toBe('content');
  });

  it('?edit=1 opens the editor', async () => {
    nav.query = 'edit=1';
    const calls = mockMaterial(material, material);
    render(tabFor(true));
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    expect(calls.some((c) => c.includes('view=student'))).toBe(false);
  });

  it('?edit=1 is ignored for someone who cannot edit', async () => {
    nav.query = 'edit=1';
    mockMaterial(material, material);
    render(tabFor(false));
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    expect(screen.queryByText('Este curso aún no tiene contenido')).toBeNull();
  });

  it('the «Ver como estudiante» switch shows the student grid', async () => {
    nav.query = 'edit=1';
    const calls = mockMaterial(studentMaterial, material);
    render(tabFor(true));
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('switch', switchName));
    expect(await screen.findByRole('heading', { level: 2, name: 'Mis unidades de estudio' })).toBeInTheDocument();
    // Vista previa: la tarjeta abre la unidad como la vería el estudiante.
    expect(await screen.findByRole('link', { name: /Unidad 1/ })).toHaveAttribute('href', '/courses/c1/units/s1?preview=1');
    expect(screen.queryByRole('button', { name: 'Editar contenido' })).toBeNull();
    await waitFor(() => expect(calls).toContain('/bff/tenant/courses/c1/material?view=student'));
  });

  it('keeps a single preview switch, in the editor toolbar, for empty courses too', async () => {
    nav.query = 'edit=1';
    mockMaterial(material, material);
    render(tabFor(true));
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
  });

  it('puts the single switch in the editor toolbar next to the fold controls when the course has content', async () => {
    nav.query = 'edit=1';
    mockMaterial(studentMaterial, { ...studentMaterial, canEdit: true });
    render(tabFor(true));
    await screen.findByRole('button', { name: 'Plegar todo' });
    const sw = screen.getByRole('switch', switchName);
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
    const bar = sw.closest('div.justify-between') as HTMLElement;
    expect(within(bar).getByRole('button', { name: 'Plegar todo' })).toBeInTheDocument();
  });

  it('keeps the switch exactly once in preview mode, with the editor toolbar gone', async () => {
    nav.query = 'edit=1';
    mockMaterial(studentMaterial, { ...studentMaterial, canEdit: true });
    render(tabFor(true));
    await userEvent.click(await screen.findByRole('switch', switchName));
    expect(await screen.findByRole('link', { name: /Unidad 1/ })).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
    expect(screen.getByRole('switch', switchName)).toBeChecked();
    expect(screen.queryByRole('button', { name: 'Plegar todo' })).toBeNull();
    await userEvent.click(screen.getByRole('switch', switchName));
    expect(await screen.findByRole('button', { name: 'Plegar todo' })).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
  });

  it('puts an h2 above the h3 headings of the editor', async () => {
    nav.query = 'edit=1';
    mockMaterial(material, material);
    render(tabFor(true));
    await screen.findByText('Este curso aún no tiene contenido');
    expect(screen.getByRole('heading', { level: 2, name: 'Unidades' })).toBeInTheDocument();
  });

  it('returns focus to the single switch after toggling the preview, in both directions', async () => {
    nav.query = 'edit=1';
    mockMaterial(studentMaterial, { ...studentMaterial, canEdit: true });
    render(tabFor(true));
    await userEvent.click(await screen.findByRole('switch', switchName));
    expect(await screen.findByRole('link', { name: /Unidad 1/ })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('switch', switchName)).toHaveFocus());
    await userEvent.keyboard(' ');
    expect(await screen.findByRole('button', { name: 'Plegar todo' })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('switch', switchName)).toHaveFocus());
    expect(screen.getByRole('switch', switchName)).not.toBeChecked();
  });

  it('keeps one switch while the editor loads', async () => {
    nav.query = 'edit=1';
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => new Promise<Response>(() => {}));
    render(tabFor(true));
    // El editor perezoso y su carga aún no han resuelto; no debe haber nunca más de un interruptor.
    expect(screen.queryAllByRole('switch', switchName).length).toBeLessThanOrEqual(1);
    expect(await screen.findByRole('switch', switchName)).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
  });

  it('keeps one switch while a linked item resolves in the editor', async () => {
    nav.query = 'item=l1&edit=1';
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('view=student')) return new Promise<Response>(() => {});
      return common(url) ?? Response.json(material);
    });
    render(tabFor(true));
    expect(await screen.findByRole('status', { name: 'Cargando…' })).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
  });
});
