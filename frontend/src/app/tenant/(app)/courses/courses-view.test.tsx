import type { CategoryDto, CourseDto, MyCourse, PageResponse } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { CoursesView } from './courses-view';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const course = (over: Partial<CourseDto>): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT101', fullName: 'Matemática 101', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });
const page = (content: CourseDto[]): PageResponse<CourseDto> => ({ content, totalElements: content.length, page: 0, size: 24 });
const cats: CategoryDto[] = [{ id: 'k1', parentId: null, name: 'Ciencias', idNumber: null, description: '', visible: true, sortOrder: 0 }];
const mine: MyCourse[] = [{ course: { id: 'c1', categoryId: null, shortName: 'MAT101', fullName: 'Matemática 101', summary: '', visible: true, startAt: null, endAt: null, periodId: null, readOnly: false }, roles: ['student'], endsAt: null }];

describe('CoursesView', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page([]))); });

  it('is ONE list: my courses first, each course once with its role, and a switch to the whole catalogue', async () => {
    const catalogue = page([course({}), course({ id: 'c2', shortName: 'LIT1', fullName: 'Literatura', visible: false })]);
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(catalogue));
    const { container } = render(<CoursesView initial={catalogue} categories={cats} mine={mine} canCreate={false} />);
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
    render(<CoursesView initial={page([])} categories={cats} mine={two} canCreate={false} />);
    await userEvent.type(screen.getByRole('textbox', { name: 'Buscar cursos' }), 'matematica');
    expect(screen.getAllByRole('link')).toHaveLength(1);
    expect(screen.getByRole('link', { name: /Matemática 101/ })).toBeInTheDocument();
    await userEvent.clear(screen.getByRole('textbox', { name: 'Buscar cursos' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Buscar cursos' }), 'zzz');
    expect(screen.getByText('No hay cursos que mostrar')).toBeInTheDocument();
  });

  it('without courses of my own there is no switch and the list is the catalogue', () => {
    render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} />);
    expect(screen.queryByRole('group', { name: 'Mostrar' })).toBeNull();
    expect(screen.getByRole('link', { name: /Matemática 101/ })).toBeInTheDocument();
    expect(screen.getByText('Abrir curso')).toBeInTheDocument();
  });

  it('only offers creating a course with course:create', () => {
    const { rerender } = render(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate={false} />);
    expect(screen.queryByRole('button', { name: 'Nuevo curso' })).toBeNull();
    rerender(<CoursesView initial={page([course({})])} categories={[]} mine={[]} canCreate />);
    expect(screen.getByRole('button', { name: 'Nuevo curso' })).toBeInTheDocument();
  });

  it('shows the empty state', () => {
    render(<CoursesView initial={page([])} categories={[]} mine={[]} canCreate={false} />);
    expect(screen.getByText('No hay cursos que mostrar')).toBeInTheDocument();
  });
});
