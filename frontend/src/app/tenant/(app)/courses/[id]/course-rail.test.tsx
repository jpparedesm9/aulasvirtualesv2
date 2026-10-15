import type { CourseDto, CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { CourseRail } from './course-rail';

const course: CourseDto = { id: 'c1', categoryId: 'cat1', shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: 'Álgebra y funciones.', visible: true, startAt: '2026-10-01T00:00:00Z', endAt: null };
const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, video: null } as const;
const link = (id: string, title: string): MaterialItemDto => ({ ...base, id, kind: 'LINK', title, link: { url: 'https://example.org/' + id } });
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Primero'), link('b', 'Segundo')] },
] };

function mockApi(progress: unknown = { tracked: true, course: { done: 1, total: 2, percent: 50 }, sections: [], items: [{ itemId: 'a', completed: true, position: 0 }] }) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.includes('/material?view=student')) return Response.json(material);
    if (url.endsWith('/progress')) return Response.json(progress);
    return Response.json({});
  });
}

describe('CourseRail', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows the course card: short name, category, summary and dates', async () => {
    mockApi();
    render(<CourseRail course={course} categoryName="Ciencias" myRoles={['student']} canUpdate={false} />);
    expect(screen.getByRole('complementary', { name: 'Sobre el curso' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 2, name: 'MAT' })).toBeInTheDocument();
    expect(screen.getByText('Ciencias')).toBeInTheDocument();
    expect(screen.getByText('Álgebra y funciones.')).toBeInTheDocument();
    expect(screen.getByText('1 oct 2026')).toBeInTheDocument();
    expect(await screen.findByText('student')).toBeInTheDocument();
  });

  it('shows the student progress and continues in the classroom at the first pending item', async () => {
    mockApi();
    render(<CourseRail course={course} categoryName={null} myRoles={['student']} canUpdate={false} />);
    expect(await screen.findByRole('link', { name: 'Continuar en el aula' })).toHaveAttribute('href', '/courses/c1/learn?item=b');
    expect(screen.getByRole('progressbar', { name: 'Tu progreso' })).toHaveAttribute('aria-valuenow', '50');
  });

  it('offers the editor the classroom in preview, without a progress bar', async () => {
    mockApi({ tracked: false, course: { done: 0, total: 0, percent: 0 }, sections: [], items: [] });
    render(<CourseRail course={course} categoryName={null} myRoles={[]} canUpdate />);
    expect(await screen.findByRole('link', { name: 'Abrir el aula' })).toHaveAttribute('href', '/courses/c1/learn?item=a&preview=1');
    expect(screen.queryByRole('progressbar')).toBeNull();
  });

  it('asks nothing of the server for an outsider and shows no classroom link', () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    render(<CourseRail course={course} categoryName={null} myRoles={[]} canUpdate={false} />);
    expect(fetchSpy).not.toHaveBeenCalled();
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.getByText('Álgebra y funciones.')).toBeInTheDocument();
  });
});
