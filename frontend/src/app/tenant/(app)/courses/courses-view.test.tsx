import type { CategoryDto, CourseDto, MyCourse, PageResponse } from '@/lib/api/types';
import type { PeriodDto } from '@/lib/periods/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CoursesView } from './courses-view';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const course = (over: Partial<CourseDto>): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT101', fullName: 'Matemática 101', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });
const page = (content: CourseDto[]): PageResponse<CourseDto> => ({ content, totalElements: content.length, page: 0, size: 24 });
const cats: CategoryDto[] = [{ id: 'k1', parentId: null, name: 'Ciencias', idNumber: null, description: '', visible: true, sortOrder: 0 }];
const mine: MyCourse[] = [{ course: { id: 'c1', categoryId: null, shortName: 'MAT101', fullName: 'Matemática 101', summary: '', visible: true, startAt: null, endAt: null, periodId: null, readOnly: false }, roles: ['student'], endsAt: null }];

const period = (over: Partial<PeriodDto>): PeriodDto => ({ id: 'p1', name: '2026-1', code: null, startsOn: null, endsOn: null, status: 'ACTIVE', courseCount: null, ...over });
const periods: PeriodDto[] = [period({}), period({ id: 'p0', name: '2025-2', status: 'CLOSED' })];
const closedMine: MyCourse = { course: { id: 'c7', categoryId: null, shortName: 'OLD', fullName: 'Curso viejo', summary: '', visible: true, startAt: null, endAt: null, periodId: 'p0', readOnly: true }, roles: ['student'], endsAt: null };

/** Responde a los periodos con su lista y al resto con el catálogo dado; devuelve las URLs pedidas. */
function stubFetch(catalogue: PageResponse<CourseDto> = page([])) {
  const urls: string[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => { urls.push(String(url)); return Response.json(String(url).includes('/periods') ? periods : catalogue); });
  return urls;
}
const courseUrls = (urls: string[]) => urls.filter((u) => u.includes('tenant/courses'));

describe('CoursesView', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => Response.json(String(url).includes('/periods') ? [] : page([]))); });

  it('is ONE list: my courses first, each course once with its role, and a switch to the whole catalogue', async () => {
    const catalogue = page([course({}), course({ id: 'c2', shortName: 'LIT1', fullName: 'Literatura', visible: false })]);
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(catalogue));
    const { container } = render(<CoursesView initial={catalogue} categories={cats} mine={mine} canCreate={false} periods={[]} />);
    // Solo «Mis cursos»: ni el catálogo ni un segundo encabezado repiten la lista.
    expect(screen.getAllByRole('link', { name: /Matemática 101/ })).toHaveLength(1);
    expect(screen.getByRole('link', { name: /Matemática 101/ })).toHaveAttribute('href', '/courses/c1');
    expect(screen.getByText('student')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /Literatura/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'Mis cursos (1)' })).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(screen.getByRole('button', { name: 'Todos los cursos' }));
    expect(screen.getByRole('button', { name: 'Todos los cursos' })).toHaveAttribute('aria-pressed', 'true');
    // En el catálogo el curso propio sigue una sola vez y lleva su rol; los demás, «Abrir curso» u «Oculto».
    expect(screen.getAllByRole('link', { name: /Matemática 101/ })).toHaveLength(1);
    expect(screen.getByRole('link', { name: /Literatura/ })).toHaveAttribute('href', '/courses/c2');
    expect(screen.getByText('student')).toBeInTheDocument();
    expect(screen.getByText('Oculto')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('searches my courses in place, ignoring case and accents', async () => {
    const two: MyCourse[] = [...mine, { course: { id: 'c9', categoryId: 'k1', shortName: 'FIS', fullName: 'Física', summary: '', visible: true, startAt: null, endAt: null, periodId: null, readOnly: false }, roles: ['teacher'], endsAt: null }];
    render(<CoursesView initial={page([])} categories={cats} mine={two} canCreate={false} periods={[]} />);
    await userEvent.type(screen.getByRole('textbox', { name: 'Buscar cursos' }), 'matematica');
    expect(screen.getAllByRole('link')).toHaveLength(1);
    expect(screen.getByRole('link', { name: /Matemática 101/ })).toBeInTheDocument();
    await userEvent.clear(screen.getByRole('textbox', { name: 'Buscar cursos' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Buscar cursos' }), 'zzz');
    expect(screen.getByText('No hay cursos que mostrar')).toBeInTheDocument();
  });

  describe('mineOnly (course managers)', () => {
    it('lists only my courses: no catalogue switch, no catalogue request, title «Mis cursos»', async () => {
      const urls = stubFetch(page([course({ id: 'c2', shortName: 'LIT1', fullName: 'Literatura' })]));
      render(<CoursesView initial={page([course({ id: 'c2', shortName: 'LIT1', fullName: 'Literatura' })])} categories={cats} mine={mine} canCreate={false} periods={periods} mineOnly />);
      expect(screen.getByRole('heading', { level: 1, name: 'Mis cursos' })).toBeInTheDocument();
      expect(screen.getByRole('link', { name: /Matemática 101/ })).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: /Literatura/ })).toBeNull();
      expect(screen.queryByRole('button', { name: 'Todos los cursos' })).toBeNull();
      expect(screen.queryByRole('button', { name: /Mis cursos \(/ })).toBeNull();
      expect(screen.queryByRole('combobox', { name: 'Periodo' })).toBeNull();
      await userEvent.type(screen.getByRole('textbox', { name: 'Buscar cursos' }), 'mat');
      expect(courseUrls(urls)).toHaveLength(0);
    });

    it('without enrolments says so instead of falling back to the catalogue', () => {
      render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} periods={[]} mineOnly />);
      expect(screen.getByText('Todavía no estás matriculado en ningún curso.')).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: /Matemática 101/ })).toBeNull();
    });
  });

  it('without courses of my own there is no switch and the list is the catalogue', () => {
    render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} periods={[]} />);
    expect(screen.queryByRole('group', { name: 'Mostrar' })).toBeNull();
    expect(screen.getByRole('link', { name: /Matemática 101/ })).toBeInTheDocument();
    expect(screen.getByText('Abrir curso')).toBeInTheDocument();
  });

  it('only offers creating a course with course:create', () => {
    const { rerender } = render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} periods={[]} />);
    expect(screen.queryByRole('button', { name: 'Nuevo curso' })).toBeNull();
    rerender(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate periods={[]} />);
    expect(screen.getByRole('button', { name: 'Nuevo curso' })).toBeInTheDocument();
  });

  it('shows the empty state', () => {
    render(<CoursesView initial={page([])} categories={[]} mine={[]} canCreate={false} periods={[]} />);
    expect(screen.getByText('No hay cursos que mostrar')).toBeInTheDocument();
  });

  describe('periodos', () => {
    const allScope = () => userEvent.click(screen.getByRole('button', { name: 'Todos los cursos' }));

    it('sin periodos en la institución no hay selector de periodo', () => {
      render(<CoursesView initial={page([course({})])} categories={cats} mine={[]} canCreate={false} periods={[]} />);
      expect(screen.queryByRole('combobox', { name: 'Periodo' })).toBeNull();
    });

    it('el valor por defecto usa la lista del servidor y no envía period', async () => {
      const urls = stubFetch();
      render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} periods={periods} />);
      expect(screen.getByRole('combobox', { name: 'Periodo' })).toHaveTextContent('Periodos activos');
      expect(screen.getByRole('link', { name: /Matemática 101/ })).toBeInTheDocument();
      expect(courseUrls(urls).filter((u) => u.includes('period='))).toEqual([]);
    });

    it('elegir «Todos los periodos» pide period=all; «Sin periodo», period=none; un periodo, su id', async () => {
      const urls = stubFetch(page([course({ id: 'c5', fullName: 'Curso del filtro' })]));
      render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} periods={periods} />);
      for (const [name, expected] of [['Todos los periodos', 'period=all'], ['Sin periodo', 'period=none'], ['2025-2 · Cerrado', 'period=p0']] as const) {
        await userEvent.click(screen.getByRole('combobox', { name: 'Periodo' }));
        await userEvent.click(await screen.findByRole('option', { name }));
        expect(await screen.findByRole('link', { name: /Curso del filtro/ })).toBeInTheDocument();
        expect(courseUrls(urls).some((u) => u.includes(expected))).toBe(true);
      }
    });

    it('volver al valor por defecto quita period de la petición', async () => {
      const urls = stubFetch(page([course({ id: 'c5', fullName: 'Curso del filtro' })]));
      render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} periods={periods} />);
      await userEvent.click(screen.getByRole('combobox', { name: 'Periodo' }));
      await userEvent.click(await screen.findByRole('option', { name: 'Todos los periodos' }));
      await waitFor(() => expect(courseUrls(urls).some((u) => u.includes('period=all'))).toBe(true));
      urls.length = 0;
      await userEvent.click(screen.getByRole('combobox', { name: 'Periodo' }));
      await userEvent.click(await screen.findByRole('option', { name: 'Periodos activos' }));
      await screen.findByRole('link', { name: /Matemática 101|Curso del filtro/ });
      expect(courseUrls(urls).filter((u) => u.includes('period='))).toEqual([]);
    });

    it('«Mis cursos» manda los de solo lectura a «Anteriores», debajo de los demás', () => {
      render(<CoursesView initial={page([])} categories={[]} mine={[...mine, closedMine]} canCreate={false} periods={periods} />);
      const previous = screen.getByRole('region', { name: 'Anteriores' });
      expect(previous).toHaveTextContent('Curso viejo');
      expect(previous).not.toHaveTextContent('Matemática 101');
      expect(screen.getByRole('link', { name: /Matemática 101/ }).compareDocumentPosition(screen.getByRole('link', { name: /Curso viejo/ })) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    });

    it('la sección «Anteriores» de «Mis cursos» pasa axe', async () => {
      const { container } = render(<CoursesView initial={page([])} categories={[]} mine={[...mine, closedMine]} canCreate={false} periods={periods} />);
      screen.getByRole('region', { name: 'Anteriores' });
      await expectNoA11yViolations(container);
    });

    it('el selector de periodo pasa axe, cerrado y abierto', async () => {
      stubFetch();
      const { container } = render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} periods={periods} />);
      const select = screen.getByRole('combobox', { name: 'Periodo' });
      await expectNoA11yViolations(container);
      await userEvent.click(select);
      await screen.findByRole('option', { name: 'Todos los periodos' });
      // la lista abierta va en un portal fuera de la vista: se audita ella (en el cuerpo de la prueba no hay regiones de página)
      await expectNoA11yViolations(screen.getByRole('listbox'));
    });

    it('sin cursos de solo lectura no hay sección «Anteriores»', () => {
      render(<CoursesView initial={page([])} categories={[]} mine={mine} canCreate={false} periods={periods} />);
      expect(screen.queryByRole('region', { name: 'Anteriores' })).toBeNull();
      expect(screen.queryByText('Anteriores')).toBeNull();
    });

    it('en «Todos» el selector aparece y en «Mis cursos» no', async () => {
      stubFetch();
      render(<CoursesView initial={page([])} categories={[]} mine={mine} canCreate={false} periods={periods} />);
      expect(screen.queryByRole('combobox', { name: 'Periodo' })).toBeNull();
      await allScope();
      expect(screen.getByRole('combobox', { name: 'Periodo' })).toBeInTheDocument();
    });
  });
});
