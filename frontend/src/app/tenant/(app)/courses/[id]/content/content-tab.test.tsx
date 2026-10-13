import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { within } from '@testing-library/react';
import { ContentTab } from './content-tab';

const nav = vi.hoisted(() => ({ query: '', push: vi.fn(), replace: vi.fn() }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: nav.push, replace: nav.replace, refresh: vi.fn(), back: vi.fn() }),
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
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; nav.push.mockClear(); nav.replace.mockClear(); });
  afterEach(() => { nav.query = ''; });

  it('editorWithValidLinkIsSentToTheClassroomPreviewKeepingTheSecond', async () => {
    nav.query = 'item=l1&t=30';
    mockLinked([]);
    render(<ContentTab courseId="c1" canEdit />);
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l1&t=30&preview=1'));
    expect(nav.replace).toHaveBeenCalledTimes(1);
    // Mientras llega al aula no se muestra el editor.
    expect(screen.queryByText('Este curso aún no tiene contenido')).toBeNull();
  });

  it('editorWithALinkWithoutTimeIsSentWithoutT', async () => {
    nav.query = 'item=l1';
    mockLinked([]);
    render(<ContentTab courseId="c1" canEdit />);
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l1&preview=1'));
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
    // mientras la vista de estudiante no resuelve, ni se monta el editor ni se pide su material ni se navega
    expect(screen.queryByText('Este curso aún no tiene contenido')).toBeNull();
    expect(calls.some((c) => c.endsWith('/material'))).toBe(false);
    expect(nav.replace).not.toHaveBeenCalled();
    release();
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l1&t=30&preview=1'));
    expect(screen.queryByText('Este curso aún no tiene contenido')).toBeNull();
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
    expect(nav.replace).not.toHaveBeenCalled();
  }, 15000);

  it('aDifferentLinkedItemIsSentToItsOwnClassroomPreview', async () => {
    nav.query = 'item=l1';
    const two = { ...studentMaterial, sections: [{ ...studentMaterial.sections[0]!, items: [...studentMaterial.sections[0]!.items,
      { ...base, id: 'l2', sectionId: 's1', kind: 'LINK', title: 'Geometría en línea', position: 1, link: { url: 'https://example.org/g' } }] }] };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      return Response.json(url.includes('view=student') ? two : material);
    });
    const view = render(<ContentTab courseId="c1" canEdit />);
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l1&preview=1'));
    nav.query = 'item=l2';
    view.rerender(<ContentTab courseId="c1" canEdit />);
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith('/courses/c1/learn?item=l2&preview=1'));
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

  it('studentSeesTheCourseHomeWithoutTheSwitchNorRedirects', async () => {
    nav.query = 'item=l1';
    const calls: string[] = [];
    mockLinked(calls);
    render(<ContentTab courseId="c1" canEdit={false} />);
    expect(await screen.findByRole('button', { name: /Álgebra en línea/ })).toBeInTheDocument();
    expect(screen.queryByRole('switch', { name: 'Ver como estudiante' })).toBeNull();
    expect(nav.replace).not.toHaveBeenCalled();
  });
});

describe('ContentTab', () => {
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; nav.push.mockClear(); });

  it('students get the course home only', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { calls.push(String(input)); return Response.json(material); });
    render(<ContentTab courseId="c1" canEdit={false} />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    expect(screen.queryByRole('switch', { name: 'Ver como estudiante' })).toBeNull();
    expect(calls).toContain('/bff/tenant/courses/c1/material?view=student');
  });

  it('editors switch between the editor and the student preview (items open the classroom with preview=1)', async () => {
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

  it('the editor preview opens items in the classroom keeping preview=1', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      return Response.json(url.includes('view=student') ? studentMaterial : material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    await userEvent.click(await screen.findByRole('switch', { name: 'Ver como estudiante' }));
    await userEvent.click(await screen.findByRole('button', { name: /Álgebra en línea/ }));
    expect(nav.push).toHaveBeenCalledWith('/courses/c1/learn?item=l1&preview=1');
  });

  const quota = { fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 };
  const switchName = { name: 'Ver como estudiante' };

  it('keeps a single preview switch, in the editor toolbar, for empty courses too', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/quota')) return Response.json(quota);
      return Response.json(material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
  });

  it('puts the single switch in the editor toolbar next to the fold controls when the course has content', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/quota')) return Response.json(quota);
      return Response.json({ ...studentMaterial, canEdit: true });
    });
    render(<ContentTab courseId="c1" canEdit />);
    await screen.findByRole('button', { name: 'Plegar todo' });
    const sw = screen.getByRole('switch', switchName);
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
    const bar = sw.closest('div.justify-between') as HTMLElement;
    expect(within(bar).getByRole('button', { name: 'Plegar todo' })).toBeInTheDocument();
  });

  it('keeps the switch exactly once in preview mode, with the editor toolbar gone', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/quota')) return Response.json(quota);
      return Response.json(url.includes('view=student') ? studentMaterial : { ...studentMaterial, canEdit: true });
    });
    render(<ContentTab courseId="c1" canEdit />);
    await userEvent.click(await screen.findByRole('switch', switchName));
    expect(await screen.findByRole('button', { name: /Álgebra en línea/ })).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
    expect(screen.getByRole('switch', switchName)).toBeChecked();
    expect(screen.queryByRole('button', { name: 'Plegar todo' })).toBeNull();
    await userEvent.click(screen.getByRole('switch', switchName));
    expect(await screen.findByRole('button', { name: 'Plegar todo' })).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
  });

  it('puts an h2 above the h3 headings of the editor and course home', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(material));
    render(<ContentTab courseId="c1" canEdit={false} />);
    await screen.findByText('Todavía no hay contenido');
    expect(screen.getByRole('heading', { level: 2, name: 'Contenido' })).toBeInTheDocument();
  });

  it('returns focus to the single switch after toggling the preview, in both directions', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/quota')) return Response.json(quota);
      return Response.json(url.includes('view=student') ? studentMaterial : { ...studentMaterial, canEdit: true });
    });
    render(<ContentTab courseId="c1" canEdit />);
    await userEvent.click(await screen.findByRole('switch', switchName));
    expect(await screen.findByRole('button', { name: /Álgebra en línea/ })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('switch', switchName)).toHaveFocus());
    await userEvent.keyboard(' ');
    expect(await screen.findByRole('button', { name: 'Plegar todo' })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('switch', switchName)).toHaveFocus());
    expect(screen.getByRole('switch', switchName)).not.toBeChecked();
  });

  it('keeps one switch while the editor loads', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => new Promise<Response>(() => {}));
    render(<ContentTab courseId="c1" canEdit />);
    // El editor perezoso y su carga aún no han resuelto; no debe haber nunca más de un interruptor.
    expect(screen.queryAllByRole('switch', switchName).length).toBeLessThanOrEqual(1);
    expect(await screen.findByRole('switch', switchName)).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
  });

  it('keeps one switch while a linked item resolves', async () => {
    nav.query = 'item=l1';
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('view=student')) return new Promise<Response>(() => {});
      return Response.json(url.endsWith('/quota') ? quota : material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByRole('status', { name: 'Cargando…' })).toBeInTheDocument();
    expect(screen.getAllByRole('switch', switchName)).toHaveLength(1);
  });
});
