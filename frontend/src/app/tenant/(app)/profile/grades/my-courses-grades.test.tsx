import type { Grade, MyCourseGrade } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, within } from '@/test/render';
import { MyCoursesGrades } from './my-courses-grades';

const g = (value: number | null, over: Partial<Grade> = {}): Grade => ({ ratio: value, value, label: null, passed: value === null ? null : value >= 7, definitive: false, pending: 0, ...over });
const course = (id: string, fullName: string, official: Grade, over: Partial<MyCourseGrade> = {}): MyCourseGrade =>
  ({ courseId: id, shortName: id.toUpperCase(), fullName, scale: 10, passing: 7, official, ungradedSubmissions: 0, ...over });

const list: MyCourseGrade[] = [
  course('c1', 'Matemática', g(8.25, { label: 'Bueno', pending: 2 })),
  course('c2', 'Historia', g(null)),
  course('c3', 'Química', g(55, { definitive: true, passed: false }), { scale: 100, passing: 70 }),
];

function mockApi(data: MyCourseGrade[] | Response) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async () => (data instanceof Response ? data : Response.json(data)));
}
const row = (name: string) => screen.getByRole('row', { name: new RegExp(name) });

describe('MyCoursesGrades («Mis notas» de todos los cursos)', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lista cada curso con su nota oficial y enlaza a sus notas', async () => {
    mockApi(list);
    const { container } = render(<MyCoursesGrades />);
    await screen.findByRole('table');
    const math = row('Matemática');
    expect(within(math).getByRole('link', { name: 'Matemática' })).toHaveAttribute('href', '/courses/c1/grades');
    expect(math).toHaveTextContent('8,25 sobre 10');
    expect(math).toHaveTextContent('Nota al día');
    expect(math).toHaveTextContent('2 pendientes');
    expect(math).toHaveTextContent('Alcanza la nota mínima');
    expect(math).toHaveTextContent('Equivalencia: Bueno');
    const chem = row('Química');
    expect(chem).toHaveTextContent('55,00 sobre 100');
    expect(chem).toHaveTextContent('Nota definitiva');
    expect(chem).toHaveTextContent('No alcanza la nota mínima');
    await expectNoA11yViolations(container);
  });

  it('un curso «sin nota» muestra —, nunca 0', async () => {
    mockApi(list);
    render(<MyCoursesGrades />);
    await screen.findByRole('table');
    const history = row('Historia');
    expect(history).toHaveTextContent('—');
    expect(history).toHaveTextContent('Sin nota');
    expect(history).not.toHaveTextContent('0,00');
    expect(history).not.toHaveTextContent(/Alcanza|No alcanza/);
  });

  it('cada celda lleva la etiqueta de su columna (tabla apilada a 320 px)', async () => {
    mockApi(list);
    render(<MyCoursesGrades />);
    await screen.findByRole('table');
    expectStackedLabels();
  });

  it('sin cursos lo dice', async () => {
    mockApi([]);
    render(<MyCoursesGrades />);
    expect(await screen.findByText('Aún no estás matriculado como estudiante en ningún curso.')).toBeInTheDocument();
  });

  it('si no se pueden leer ofrece reintentar', async () => {
    mockApi(new Response(JSON.stringify({ status: 500, code: 'INTERNAL_ERROR' }), { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    render(<MyCoursesGrades />);
    expect(await screen.findByText('No se pudieron cargar tus notas.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });
});
