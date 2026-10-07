import type { CategoryDto, CourseDto, MyCourse, PageResponse } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { CoursesView } from './courses-view';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const course = (over: Partial<CourseDto>): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT101', fullName: 'Matemática 101', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, ...over });
const page = (content: CourseDto[]): PageResponse<CourseDto> => ({ content, totalElements: content.length, page: 0, size: 24 });
const cats: CategoryDto[] = [{ id: 'k1', parentId: null, name: 'Ciencias', idNumber: null, description: '', visible: true, sortOrder: 0 }];
const mine: MyCourse[] = [{ course: { id: 'c1', categoryId: null, shortName: 'MAT101', fullName: 'Matemática 101', summary: '', visible: true, startAt: null, endAt: null }, roles: ['student'], endsAt: null }];

describe('CoursesView', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page([]))); });

  it('lists my courses and the catalogue with links to each course', async () => {
    const { container } = render(<CoursesView initial={page([course({}), course({ id: 'c2', shortName: 'LIT1', fullName: 'Literatura', visible: false })])} categories={cats} mine={mine} canCreate={false} />);
    expect(screen.getByRole('heading', { name: 'Mis cursos' })).toBeInTheDocument();
    expect(screen.getAllByRole('link', { name: /Matemática 101/ })[0]).toHaveAttribute('href', '/courses/c1');
    expect(screen.getByRole('link', { name: /Literatura/ })).toHaveAttribute('href', '/courses/c2');
    expect(screen.getByText('Oculto')).toBeInTheDocument();
    await expectNoA11yViolations(container);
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
