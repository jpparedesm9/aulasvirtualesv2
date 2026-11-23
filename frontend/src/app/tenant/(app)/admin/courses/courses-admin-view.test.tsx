import type { CategoryDto, CourseDto, PageResponse } from '@/lib/api/types';
import type { PeriodDto } from '@/lib/periods/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { expectStackedLabels } from '@/test/stacked-table';
import { CoursesAdminView } from './courses-admin-view';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const course = (over: Partial<CourseDto>): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT101', fullName: 'Matemática 101', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });
const page = (content: CourseDto[]): PageResponse<CourseDto> => ({ content, totalElements: content.length, page: 0, size: 25 });
const cats: CategoryDto[] = [{ id: 'k1', parentId: null, name: 'Ciencias', idNumber: null, description: '', visible: true, sortOrder: 0 }];
const period = (over: Partial<PeriodDto>): PeriodDto => ({ id: 'p1', name: '2026-1', code: null, startsOn: null, endsOn: null, status: 'ACTIVE', courseCount: null, ...over });
const periods: PeriodDto[] = [period({}), period({ id: 'p0', name: '2025-2', status: 'CLOSED' })];

const initial = page([
  course({ categoryId: 'k1', periodId: 'p1' }),
  course({ id: 'c2', shortName: 'LIT1', fullName: 'Literatura', visible: false }),
  course({ id: 'c3', shortName: 'OLD', fullName: 'Curso viejo', periodId: 'p0', readOnly: true }),
]);

/**
 * Answers the periods with their list, unfiltered requests (no query, category or status; every period) with `unfiltered` and the rest
 * with a single "Filtrado" course; returns the URLs asked for.
 */
function stubFetch(unfiltered: PageResponse<CourseDto> = initial) {
  const urls: string[] = [];
  const filtered = page([course({ id: 'c9', shortName: 'FIL', fullName: 'Filtrado' })]);
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => {
    const u = String(url);
    urls.push(u);
    if (u.includes('/periods')) return Response.json(periods);
    return Response.json(/[?&](query|categoryId|status)=/.test(u) || !u.includes('period=all') ? filtered : unfiltered);
  });
  return urls;
}
const courseUrls = (urls: string[]) => urls.filter((u) => u.includes('tenant/courses'));
const last = (urls: string[]) => courseUrls(urls).at(-1) ?? '';
const view = (over: Partial<Parameters<typeof CoursesAdminView>[0]> = {}) =>
  render(<CoursesAdminView initial={initial} categories={cats} periods={periods} canCreate canDelete {...over} />);

describe('CoursesAdminView', () => {
  beforeEach(() => { vi.restoreAllMocks(); stubFetch(); });

  it('paints one row per course with name, code, category, period and status badge', () => {
    view();
    const [r0, r1, r2, ...rest] = screen.getAllByRole('row').slice(1) as [HTMLElement, HTMLElement, HTMLElement];
    expect(rest).toHaveLength(0);
    expect(screen.getByRole('link', { name: 'Matemática 101' })).toHaveAttribute('href', '/courses/c1');
    expect(within(r0).getByText('MAT101')).toBeInTheDocument();
    expect(within(r0).getByText('Ciencias')).toBeInTheDocument();
    expect(within(r0).getByText('2026-1')).toBeInTheDocument();
    expect(within(r0).getByText('Visible')).toBeInTheDocument();
    expect(within(r1).getByText('Oculto')).toBeInTheDocument();
    expect(within(r1).getAllByText('—')).toHaveLength(2);
    expect(within(r2).getByText('Solo lectura')).toBeInTheDocument();
    expectStackedLabels(screen.getByRole('table'));
  });

  it('read-only rows also show whether they are visible or hidden, to agree with the status filter', () => {
    view({ initial: page([
      course({ id: 'r1', shortName: 'RO1', fullName: 'Cerrado oculto', visible: false, readOnly: true }),
      course({ id: 'r2', shortName: 'RO2', fullName: 'Cerrado visible', visible: true, readOnly: true }),
    ]) });
    const hidden = screen.getByRole('link', { name: 'Cerrado oculto' }).closest('tr') as HTMLElement;
    const visible = screen.getByRole('link', { name: 'Cerrado visible' }).closest('tr') as HTMLElement;
    expect(within(hidden).getByText('Oculto')).toBeInTheDocument();
    expect(within(hidden).getByText('Solo lectura')).toBeInTheDocument();
    expect(within(visible).getByText('Visible')).toBeInTheDocument();
    expect(within(visible).getByText('Solo lectura')).toBeInTheDocument();
  });

  it('starts with every period (period=all) and always asks for hidden courses', async () => {
    const urls = stubFetch();
    view({ initial: page([]) });
    await userEvent.type(screen.getByRole('textbox', { name: 'Buscar por nombre o código…' }), 'a');
    await waitFor(() => expect(last(urls)).toContain('query=a'));
    expect(last(urls)).toContain('period=all');
    expect(last(urls)).toContain('includeHidden=true');
    expect(last(urls)).not.toContain('status=');
  });

  it('typing in the search asks for query= and goes back to page 0', async () => {
    const sixty = { ...initial, totalElements: 60 };
    const urls = stubFetch(sixty);
    view({ initial: sixty });
    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    await waitFor(() => expect(last(urls)).toContain('page=1'));
    await userEvent.type(screen.getByRole('textbox', { name: 'Buscar por nombre o código…' }), 'fil');
    await waitFor(() => expect(last(urls)).toContain('query=fil'));
    expect(last(urls)).toContain('page=0');
    expect(await screen.findByRole('link', { name: 'Filtrado' })).toBeInTheDocument();
  });

  it('choosing the hidden status asks for status=hidden', async () => {
    const urls = stubFetch();
    view();
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Ocultos' }));
    await waitFor(() => expect(last(urls)).toContain('status=hidden'));
    expect(await screen.findByRole('link', { name: 'Filtrado' })).toBeInTheDocument();
  });

  it('«Limpiar filtros» only shows with a filter on and restores the unfiltered request', async () => {
    const urls = stubFetch();
    view();
    expect(screen.queryByRole('button', { name: 'Limpiar filtros' })).toBeNull();
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Solo lectura' }));
    await waitFor(() => expect(last(urls)).toContain('status=readonly'));
    await userEvent.click(screen.getByRole('button', { name: 'Limpiar filtros' }));
    expect(screen.queryByRole('button', { name: 'Limpiar filtros' })).toBeNull();
    expect(screen.getByRole('combobox', { name: 'Estado' })).toHaveTextContent('Todos los estados');
    expect(await screen.findByRole('link', { name: 'Literatura' })).toBeInTheDocument();
    const after = courseUrls(urls).slice(courseUrls(urls).findIndex((u) => u.includes('status=readonly')) + 1);
    expect(after.filter((u) => u.includes('status=') || u.includes('query=') || u.includes('categoryId='))).toEqual([]);
  });

  it('filtering by category and period sends categoryId and period', async () => {
    const urls = stubFetch();
    view();
    await userEvent.click(screen.getByRole('combobox', { name: 'Categoría' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Ciencias' }));
    await waitFor(() => expect(last(urls)).toContain('categoryId=k1'));
    await userEvent.click(screen.getByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(await screen.findByRole('option', { name: '2025-2 · Cerrado' }));
    await waitFor(() => expect(last(urls)).toContain('period=p0'));
  });

  describe('while a request is pending or failed', () => {
    /** Holds the answer to every filtered/paged request until `release` is called; unfiltered page-0 requests answer right away. */
    function holdFiltered(unfiltered: PageResponse<CourseDto>, answer: () => Response) {
      let release: () => void = () => undefined;
      const gate = new Promise<void>((resolve) => { release = resolve; });
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => {
        const u = String(url);
        if (u.includes('/periods')) return Response.json(periods);
        if (/[?&](query|categoryId|status)=|page=[1-9]/.test(u)) { await gate; return answer(); }
        return Response.json(unfiltered);
      });
      return release;
    }

    it('after typing a search it does not show the unfiltered rows nor count while the answer is pending', async () => {
      const release = holdFiltered(initial, () => Response.json(page([course({ id: 'c9', shortName: 'FIL', fullName: 'Filtrado' })])));
      view();
      expect(screen.getByText('3 cursos encontrados')).toBeInTheDocument();
      await userEvent.type(screen.getByRole('textbox', { name: 'Buscar por nombre o código…' }), 'fil');
      expect(screen.queryByRole('link', { name: 'Matemática 101' })).toBeNull();
      expect(screen.queryByText('3 cursos encontrados')).toBeNull();
      expect(screen.getByRole('region', { name: 'Cursos de la institución' })).toHaveAttribute('aria-busy', 'true');
      release();
      expect(await screen.findByRole('link', { name: 'Filtrado' })).toBeInTheDocument();
      expect(screen.getByRole('region', { name: 'Cursos de la institución' })).toHaveAttribute('aria-busy', 'false');
    });

    it('while paging it keeps the selected page and the previous rows (busy) until the answer lands', async () => {
      const sixty = { ...initial, totalElements: 60 };
      const release = holdFiltered(sixty, () => Response.json({ ...page([course({ id: 'c8', shortName: 'P2', fullName: 'Segunda página' })]), totalElements: 60, page: 1 }));
      view({ initial: sixty });
      await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
      expect(screen.getByText('26–50 de 60')).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Matemática 101' })).toBeInTheDocument();
      expect(screen.getByRole('region', { name: 'Cursos de la institución' })).toHaveAttribute('aria-busy', 'true');
      release();
      expect(await screen.findByRole('link', { name: 'Segunda página' })).toBeInTheDocument();
      expect(screen.getByText('26–50 de 60')).toBeInTheDocument();
    });

    it('a failed request shows an error alert instead of the unfiltered rows', async () => {
      const release = holdFiltered(initial, () => Response.json({ title: 'boom' }, { status: 500 }));
      view();
      await userEvent.type(screen.getByRole('textbox', { name: 'Buscar por nombre o código…' }), 'fil');
      release();
      expect(await screen.findByRole('alert')).toHaveTextContent('No se pudieron cargar los cursos.');
      expect(screen.queryByRole('link', { name: 'Matemática 101' })).toBeNull();
    });
  });

  describe('row actions', () => {
    /** Answers the periods, the courses page and the DELETEs; returns the URLs and the DELETE targets. */
    function serveActions(content: PageResponse<CourseDto>, deleteReply: () => Response = () => new Response(null, { status: 204 })) {
      const deletes: string[] = [];
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
        const u = String(url);
        if (init?.method === 'DELETE') { deletes.push(u); return deleteReply(); }
        if (u.includes('/periods')) return Response.json(periods);
        return Response.json(content);
      });
      return deletes;
    }
    const rowOf = (name: string) => screen.getByRole('link', { name }).closest('tr') as HTMLElement;

    it('every row opens the course; closed-period rows offer neither «Editar» nor «Eliminar»', async () => {
      view();
      expect(within(rowOf('Matemática 101')).getByRole('link', { name: 'Abrir Matemática 101' })).toHaveAttribute('href', '/courses/c1');
      expect(within(rowOf('Matemática 101')).getByRole('button', { name: 'Editar Matemática 101' })).toBeInTheDocument();
      const old = rowOf('Curso viejo');
      expect(within(old).getByRole('link', { name: 'Abrir Curso viejo' })).toBeInTheDocument();
      expect(within(old).queryByRole('button', { name: /^Editar/ })).toBeNull();
      expect(within(old).queryByRole('button', { name: /Más opciones/ })).toBeNull();
    });

    it('«Editar» opens the edit panel for that course', async () => {
      view();
      await userEvent.click(within(rowOf('Literatura')).getByRole('button', { name: 'Editar Literatura' }));
      const sheet = await screen.findByRole('dialog', { name: 'Editar curso' });
      expect(within(sheet).getByLabelText(/^Nombre completo/)).toHaveValue('Literatura');
    });

    it('reopening the same course after cancelling shows its original values and no leftover error', async () => {
      const conflict = () => new Response(JSON.stringify({ status: 409, code: 'CONFLICT' }), { status: 409, headers: { 'content-type': 'application/problem+json' } });
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
        if (init?.method === 'PATCH') return conflict();
        return String(url).includes('/periods') ? Response.json(periods) : Response.json(initial);
      });
      view();
      await userEvent.click(within(rowOf('Literatura')).getByRole('button', { name: 'Editar Literatura' }));
      const name = await screen.findByLabelText(/^Nombre completo/);
      await userEvent.type(name, ' borrador');
      await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
      expect(await screen.findByText('Ya existe un curso con ese código.')).toBeInTheDocument();
      await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      await userEvent.click(within(rowOf('Literatura')).getByRole('button', { name: 'Editar Literatura' }));
      expect(await screen.findByLabelText(/^Nombre completo/)).toHaveValue('Literatura');
      expect(screen.queryByText('Ya existe un curso con ese código.')).toBeNull();
    });

    it('without course:delete there is no «Eliminar» menu', () => {
      view({ canDelete: false });
      expect(screen.queryByRole('button', { name: /Más opciones/ })).toBeNull();
      expect(screen.getByRole('button', { name: 'Editar Literatura' })).toBeInTheDocument();
    });

    it('«Eliminar» asks for confirmation, then deletes the course and refreshes the list', async () => {
      const deletes = serveActions(initial);
      view();
      await userEvent.click(within(rowOf('Literatura')).getByRole('button', { name: 'Más opciones de Literatura' }));
      await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
      const dialog = await screen.findByRole('alertdialog', { name: '¿Eliminar «Literatura»?' });
      expect(deletes).toEqual([]);
      await userEvent.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
      await waitFor(() => expect(deletes).toHaveLength(1));
      expect(deletes[0]).toContain('tenant/courses/c2');
      expect(await screen.findByText('Curso eliminado')).toBeInTheDocument();
      await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    });

    it('cancelling the confirmation deletes nothing', async () => {
      const deletes = serveActions(initial);
      view();
      await userEvent.click(within(rowOf('Literatura')).getByRole('button', { name: 'Más opciones de Literatura' }));
      await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
      await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Cancelar' }));
      expect(deletes).toEqual([]);
    });

    it('deleting the only course of the last page goes back one page', async () => {
      const lonely = { ...page([course({ id: 'c7', shortName: 'UNO', fullName: 'Solo uno' })]), totalElements: 26, page: 1 };
      const urls: string[] = [];
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
        const u = String(url);
        urls.push(`${init?.method ?? 'GET'} ${u}`);
        if (init?.method === 'DELETE') return new Response(null, { status: 204 });
        if (u.includes('/periods')) return Response.json(periods);
        // After the delete the server has 25 courses left, so page 0 is the only page.
        const deleted = urls.some((x) => x.startsWith('DELETE'));
        return Response.json(u.includes('page=1') ? lonely : { ...initial, totalElements: deleted ? 25 : 26 });
      });
      view({ initial: { ...initial, totalElements: 26 } });
      await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
      await userEvent.click(await within(await screen.findByRole('link', { name: 'Solo uno' }).then((l) => l.closest('tr') as HTMLElement)).findByRole('button', { name: 'Más opciones de Solo uno' }));
      await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
      await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
      expect(await screen.findByRole('link', { name: 'Literatura' })).toBeInTheDocument();
      const afterDelete = urls.slice(urls.findIndex((u) => u.startsWith('DELETE')) + 1).filter((u) => u.includes('tenant/courses?'));
      expect(afterDelete.some((u) => u.includes('page=0'))).toBe(true);
    });

    it('a failed delete keeps the dialog open and warns', async () => {
      const problem = () => new Response(JSON.stringify({ status: 409, code: 'COURSE_READ_ONLY' }), { status: 409, headers: { 'content-type': 'application/problem+json' } });
      serveActions(initial, problem);
      view();
      await userEvent.click(within(rowOf('Literatura')).getByRole('button', { name: 'Más opciones de Literatura' }));
      await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
      await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
      expect(await screen.findByText(/solo lectura/)).toBeInTheDocument();
      expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    });
  });

  it('shows the empty state', () => {
    view({ initial: page([]) });
    expect(screen.getByText('No hay cursos que mostrar')).toBeInTheDocument();
  });

  it('has no cards/list switch', () => {
    view();
    expect(screen.queryByRole('button', { name: 'Tarjetas' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Lista' })).toBeNull();
  });

  it('only offers creating a course with course:create', () => {
    const { rerender } = view({ canCreate: false });
    expect(screen.queryByRole('button', { name: 'Nuevo curso' })).toBeNull();
    rerender(<CoursesAdminView initial={initial} categories={cats} periods={periods} canCreate canDelete />);
    expect(screen.getByRole('button', { name: 'Nuevo curso' })).toBeInTheDocument();
  });

  it('passes axe', async () => {
    const { container } = view();
    await expectNoA11yViolations(container);
  });
});
