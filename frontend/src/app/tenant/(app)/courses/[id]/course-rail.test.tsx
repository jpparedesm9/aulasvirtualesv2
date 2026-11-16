import type { CourseDto, CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import type { CalendarPage } from '@/lib/calendar/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, waitFor, within } from '@/test/render';
import { deadline, event } from './calendar/fixtures';
import { CourseRail } from './course-rail';

const course: CourseDto = { id: 'c1', categoryId: 'cat1', shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: 'Álgebra y funciones.', visible: true, startAt: '2026-10-01T00:00:00Z', endAt: null, groupMode: 'NONE', periodId: null, readOnly: false };
const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, block: 'RESOURCES', file: null, video: null } as const;
const link = (id: string, title: string): MaterialItemDto => ({ ...base, id, kind: 'LINK', title, link: { url: 'https://example.org/' + id } });
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Primero'), link('b', 'Segundo')] },
] };

const upcoming: CalendarPage = {
  events: [event(), event({ id: 'e2', title: 'Taller', startsAt: '2026-11-07T15:00:00Z', endsAt: '2026-11-07T16:00:00Z' })],
  deadlines: [deadline({ title: 'Práctica 3', at: '2026-11-06T04:59:00Z' })],
  meetingsEnabled: false,
};
const nothing: CalendarPage = { events: [], deadlines: [], meetingsEnabled: false };

let mine: { id: string; name: string }[] = [];
function mockApi(progress: unknown = { tracked: true, course: { done: 1, total: 2, percent: 50 }, sections: [], items: [{ itemId: 'a', completed: true, position: 0 }] }, calendar: CalendarPage = upcoming) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.endsWith('/groups/mine')) return Response.json(mine);
    if (url.includes('/calendar/upcoming?limit=3')) return Response.json(calendar);
    if (url.includes('/material?view=student')) return Response.json(material);
    if (url.endsWith('/progress')) return Response.json(progress);
    return Response.json({});
  });
}

describe('CourseRail', () => {
  beforeEach(() => { vi.restoreAllMocks(); mine = []; });

  it('shows the course card: short name, category, summary and dates', async () => {
    mockApi();
    render(<CourseRail course={course} categoryName="Ciencias" myRoles={['student']} viewAsEditor={false} timezone="America/Guayaquil" />);
    expect(screen.getByRole('complementary', { name: 'Sobre el curso' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 2, name: 'MAT' })).toBeInTheDocument();
    expect(screen.getByText('Ciencias')).toBeInTheDocument();
    expect(screen.getByText('Álgebra y funciones.')).toBeInTheDocument();
    expect(screen.getByText('1 oct 2026')).toBeInTheDocument();
    expect(await screen.findByText('student')).toBeInTheDocument();
  });

  it('shows the student progress and continues in the classroom at the first pending item', async () => {
    mockApi();
    render(<CourseRail course={course} categoryName={null} myRoles={['student']} viewAsEditor={false} timezone="America/Guayaquil" />);
    expect(await screen.findByRole('link', { name: 'Continuar en el aula' })).toHaveAttribute('href', '/courses/c1/learn?item=b');
    expect(screen.getByRole('progressbar', { name: 'Tu progreso' })).toHaveAttribute('aria-valuenow', '50');
  });

  it('offers the editor the classroom in preview, without a progress bar', async () => {
    mockApi({ tracked: false, course: { done: 0, total: 0, percent: 0 }, sections: [], items: [] });
    render(<CourseRail course={course} categoryName={null} myRoles={[]} viewAsEditor timezone="America/Guayaquil" />);
    expect(await screen.findByRole('link', { name: 'Abrir el aula' })).toHaveAttribute('href', '/courses/c1/learn?item=a&preview=1');
    expect(screen.queryByRole('progressbar')).toBeNull();
  });

  it('asks nothing of the server for an outsider and shows no classroom link', () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    render(<CourseRail course={course} categoryName={null} myRoles={[]} viewAsEditor={false} timezone="America/Guayaquil" />);
    expect(fetchSpy).not.toHaveBeenCalled();
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.queryByRole('heading', { name: 'Próximos eventos' })).toBeNull();
    expect(screen.getByText('Álgebra y funciones.')).toBeInTheDocument();
  });

  it('marks the close of a quiz as "cierre", not "entrega"', async () => {
    mockApi(undefined, { events: [], deadlines: [deadline({ kind: 'QUIZ', itemId: 'z1', title: 'Prueba 1', at: '2026-11-06T04:59:00Z' })], meetingsEnabled: false });
    render(<CourseRail course={course} categoryName={null} myRoles={['student']} viewAsEditor={false} timezone="America/Guayaquil" />);
    await screen.findByRole('heading', { level: 2, name: 'Próximos eventos' });
    const [item] = screen.getAllByRole('listitem');
    expect(within(item!).getByText('cierre')).toBeInTheDocument();
    expect(within(item!).queryByText('entrega')).toBeNull();
  });

  it('shows the next three events and deadlines of the course and a link to the Calendario tab', async () => {
    mockApi();
    const { container } = render(<CourseRail course={course} categoryName={null} myRoles={['student']} viewAsEditor={false} timezone="America/Guayaquil" />);
    const heading = await screen.findByRole('heading', { level: 2, name: 'Próximos eventos' });
    const items = screen.getAllByRole('listitem');
    expect(items.map((li) => li.textContent)).toEqual([expect.stringContaining('Clase en vivo'), expect.stringContaining('Práctica 3'), expect.stringContaining('Taller')]);
    // Caja del día y hora en la zona del usuario: 15:00Z = 10:00 en Guayaquil; 04:59Z del 6 = jueves 5 (la entrega no lleva hora).
    expect(within(items[0]!).getByText('nov')).toBeInTheDocument();
    expect(within(items[0]!).getByText('3')).toBeInTheDocument();
    expect(within(items[0]!).getByText('10:00')).toBeInTheDocument();
    expect(items[0]!.querySelector('time')).toHaveAttribute('datetime', '2026-11-03T15:00:00Z');
    // El lector oye la fecha completa en un <time>; el mes abreviado y el número (decorativos) quedan ocultos.
    expect(within(items[0]!).getByText('martes, 3 de noviembre')).toHaveClass('sr-only');
    expect(within(items[0]!).getByText('nov')).toHaveAttribute('aria-hidden', 'true');
    expect(within(items[0]!).getByText('3')).toHaveAttribute('aria-hidden', 'true');
    expect(within(items[1]!).getByText('jueves, 5 de noviembre')).toBeInTheDocument();
    expect(within(items[1]!).getByText('5')).toBeInTheDocument();
    expect(within(items[1]!).getByText('entrega')).toBeInTheDocument();
    expect(heading.closest('section')).toHaveAttribute('aria-labelledby', heading.id);
    expect(screen.getByRole('link', { name: 'Ver calendario' })).toHaveAttribute('href', '/courses/c1?tab=calendar');
    await expectNoA11yViolations(container);
  });

  it('hides the widget when there is nothing upcoming', async () => {
    mockApi(undefined, nothing);
    render(<CourseRail course={course} categoryName={null} myRoles={['student']} viewAsEditor={false} timezone="America/Guayaquil" />);
    await screen.findByRole('link', { name: 'Continuar en el aula' });
    expect(screen.queryByRole('heading', { name: 'Próximos eventos' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Ver calendario' })).toBeNull();
  });

  it('el estudiante ve su paralelo en la cabecera del curso, junto a su rol', async () => {
    mine = [{ id: 'g1', name: 'Paralelo A' }];
    mockApi();
    const { container } = render(<CourseRail course={course} categoryName={null} myRoles={['student']} viewAsEditor={false} timezone="America/Guayaquil" />);
    expect(await screen.findByText('Paralelo A')).toBeInTheDocument();
    expect(screen.getByText('student')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('con varios paralelos los lista todos', async () => {
    mine = [{ id: 'g1', name: 'Paralelo A' }, { id: 'g2', name: 'Paralelo B' }];
    mockApi();
    render(<CourseRail course={course} categoryName={null} myRoles={['student']} viewAsEditor={false} timezone="America/Guayaquil" />);
    expect(await screen.findByText('Paralelo A · Paralelo B')).toBeInTheDocument();
  });

  it('sin paralelo no se muestra nada de paralelos', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    mockApi();
    render(<CourseRail course={course} categoryName={null} myRoles={['student']} viewAsEditor={false} timezone="America/Guayaquil" />);
    await screen.findByText('student');
    await waitFor(() => expect(fetchSpy.mock.calls.some(([u]) => String(u).endsWith('/groups/mine'))).toBe(true));
    expect(screen.queryByText(/Paralelo/)).toBeNull();
  });

  it('quien no pertenece al curso no pide sus paralelos', async () => {
    mockApi();
    render(<CourseRail course={course} categoryName={null} myRoles={[]} viewAsEditor={false} timezone="America/Guayaquil" />);
    await screen.findByRole('heading', { level: 2, name: 'MAT' });
    expect(vi.mocked(globalThis.fetch).mock.calls.some(([u]) => String(u).endsWith('/groups/mine'))).toBe(false);
  });
});
