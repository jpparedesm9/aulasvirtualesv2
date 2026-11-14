import type { GroupDto } from '@/lib/groups/types';
import type { PersonDetail, PersonPage } from '@/lib/scorm/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { activity, person } from './scorm-fixtures';
import { ScormResults } from './scorm-results';

const BASE = '/bff/tenant/courses/c1/scorm/s9/results';
const group = (id: string, name: string): GroupDto => ({ id, name, idNumber: null, description: '', students: 3, teachers: 1 });
const detail: PersonDetail = { attempts: [{ number: 1, packageVersion: '1.2', startedAt: '2030-05-10T15:00:00Z', lastActivityAt: '2030-05-10T15:25:00Z', finished: true, grade: 8.5,
  scos: [{ title: 'Introducción', status: 'COMPLETED', score: 0.85, totalSeconds: 600 }, { title: 'Examen', status: 'FAILED', score: null, totalSeconds: 75 }] }] };

function api(pages: (url: URL) => PersonPage, groups: GroupDto[] = [], del: () => Response = () => Response.json({ deleted: 2 })) {
  return mockFetch((method, raw) => {
    const url = new URL(raw, 'http://x');
    if (method === 'GET' && url.pathname === `${BASE}/people`) return Response.json(pages(url));
    if (method === 'GET' && url.pathname === `${BASE}/people/u1`) return Response.json(detail);
    if (method === 'DELETE' && url.pathname === `${BASE}/people/u1/attempts`) return del();
    if (method === 'GET' && url.pathname === '/bff/tenant/courses/c1/groups') return Response.json(groups);
    return undefined;
  });
}
const peopleCalls = (calls: { method: string; url: string }[]) => calls.filter((c) => c.method === 'GET' && new URL(c.url, 'http://x').pathname === `${BASE}/people`).map((c) => c.url);

describe('ScormResults', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('lista las personas con su estado, intentos, nota y tiempo', async () => {
    api(() => ({ items: [person(), person({ userId: 'u2', name: 'Beto Ríos', state: 'NOT_STARTED', attempts: 0, grade: null, totalSeconds: 0, lastActivityAt: null, groups: [] }),
      person({ userId: 'u3', name: 'Carla Sosa', state: 'IN_PROGRESS', grade: null, totalSeconds: 4500 })], nextCursor: null }));
    const { container } = render(<ScormResults courseId="c1" activity={activity()} />);
    const table = await screen.findByRole('table', { name: 'Resultados de la actividad SCORM' });
    const ana = within(table).getByRole('row', { name: /Ana Pérez/ });
    expect(ana).toHaveTextContent('Terminado');
    expect(ana).toHaveTextContent('8,5 de 10');
    expect(ana).toHaveTextContent('25 min');
    expect(ana).toHaveTextContent('Paralelo A');
    expect(within(table).getByRole('row', { name: /Beto Ríos/ })).toHaveTextContent('Sin empezar');
    expect(within(table).getByRole('row', { name: /Carla Sosa/ })).toHaveTextContent('1 h 15 min');
    expect(screen.getByRole('status')).toHaveTextContent('3 personas');
    expectStackedLabels(table);
    await expectNoA11yViolations(container);
  });

  it('filtra por estado y por paralelo, y el CSV lleva el paralelo elegido', async () => {
    const calls = api(() => ({ items: [person()], nextCursor: null }), [group('g1', 'Paralelo A')]);
    render(<ScormResults courseId="c1" activity={activity()} />);
    await screen.findByRole('table', { name: 'Resultados de la actividad SCORM' });
    await userEvent.click(screen.getByRole('button', { name: 'En curso' }));
    await waitFor(() => expect(peopleCalls(calls).at(-1)).toBe(`${BASE}/people?state=IN_PROGRESS`));
    expect(screen.getByRole('button', { name: 'En curso' })).toHaveAttribute('aria-pressed', 'true');

    await userEvent.click(await screen.findByRole('combobox', { name: 'Paralelo' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Paralelo A' }));
    await waitFor(() => expect(peopleCalls(calls).at(-1)).toBe(`${BASE}/people?group=g1&state=IN_PROGRESS`));
    expect(screen.getByRole('link', { name: /Exportar CSV/ })).toHaveAttribute('href', `${BASE}/export.csv?group=g1`);

    await userEvent.click(screen.getByRole('button', { name: 'Todos' }));
    await waitFor(() => expect(peopleCalls(calls).at(-1)).toBe(`${BASE}/people?group=g1`));
  });

  it('el enlace CSV sin paralelo no lleva parámetros y va por el BFF', async () => {
    api(() => ({ items: [person()], nextCursor: null }));
    render(<ScormResults courseId="c1" activity={activity()} />);
    await screen.findByRole('table', { name: 'Resultados de la actividad SCORM' });
    expect(screen.getByRole('link', { name: /Exportar CSV/ })).toHaveAttribute('href', `${BASE}/export.csv`);
  });

  it('pagina con el cursor de la página anterior', async () => {
    const calls = api((url) => (url.searchParams.get('cursor') === 'n1'
      ? { items: [person({ userId: 'u3', name: 'Carla Sosa' })], nextCursor: null }
      : { items: [person()], nextCursor: 'n1' }));
    render(<ScormResults courseId="c1" activity={activity()} />);
    const table = await screen.findByRole('table', { name: 'Resultados de la actividad SCORM' });
    await userEvent.click(screen.getByRole('button', { name: 'Ver más personas' }));
    expect(await within(table).findByRole('row', { name: /Carla Sosa/ })).toBeInTheDocument();
    expect(within(table).getByRole('row', { name: /Ana Pérez/ })).toBeInTheDocument();
    expect(peopleCalls(calls)).toEqual([`${BASE}/people`, `${BASE}/people?cursor=n1`]);
    expect(screen.queryByRole('button', { name: 'Ver más personas' })).toBeNull();
  });

  it('sin personas lo dice; con filtros, que nadie coincide', async () => {
    api(() => ({ items: [], nextCursor: null }));
    render(<ScormResults courseId="c1" activity={activity()} />);
    expect(await screen.findByText('Aún no hay estudiantes.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Terminados' }));
    expect(await screen.findByText('Nadie coincide con los filtros.')).toBeInTheDocument();
  });

  it('el detalle abre los intentos de la persona por módulo y el foco vuelve a su botón', async () => {
    api(() => ({ items: [person()], nextCursor: null }));
    render(<ScormResults courseId="c1" activity={activity()} />);
    const open = await screen.findByRole('button', { name: 'Ver los intentos de Ana Pérez' });
    await userEvent.click(open);
    const dialog = await screen.findByRole('dialog', { name: 'Intentos de Ana Pérez' });
    expect(await within(dialog).findByText('Introducción')).toBeInTheDocument();
    expect(within(dialog).getByText('Completado')).toBeInTheDocument();
    expect(within(dialog).getByText('85 %')).toBeInTheDocument();
    expect(within(dialog).getByText('Reprobado')).toBeInTheDocument();
    expect(within(dialog).getByText('SCORM 1.2')).toBeInTheDocument();
    expect(within(dialog).getByText('8,5 de 10')).toBeInTheDocument();
    await expectNoA11yViolations(dialog);
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(open).toHaveFocus();
  });

  it('borrar intentos pide confirmación con el nombre y «Esto no se puede deshacer»; confirmar borra y refresca', async () => {
    let people = [person()];
    const calls = api(() => ({ items: people, nextCursor: null }));
    render(<ScormResults courseId="c1" activity={activity()} />);
    await screen.findByRole('table', { name: 'Resultados de la actividad SCORM' });
    await userEvent.click(screen.getByRole('button', { name: 'Borrar los intentos de Ana Pérez' }));
    const confirm = await screen.findByRole('alertdialog', { name: '¿Borrar los intentos de Ana Pérez?' });
    expect(confirm).toHaveTextContent('Esto no se puede deshacer');
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    people = [person({ state: 'NOT_STARTED', attempts: 0, grade: null, totalSeconds: 0, lastActivityAt: null })];
    await userEvent.click(within(confirm).getByRole('button', { name: 'Borrar intentos' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'DELETE')?.url).toBe(`${BASE}/people/u1/attempts`));
    expect(await screen.findByText('Se borraron 2 intentos.')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(screen.getByRole('row', { name: /Ana Pérez/ })).toHaveTextContent('Sin empezar'));
    // Sin intentos ya no hay nada que borrar.
    expect(screen.queryByRole('button', { name: 'Borrar los intentos de Ana Pérez' })).toBeNull();
  });

  it('Cancelar no borra nada; un error del servidor deja abierto el aviso y lo traduce', async () => {
    const calls = api(() => ({ items: [person()], nextCursor: null }), [], () => problem(409, { code: 'COURSE_READ_ONLY' }));
    render(<ScormResults courseId="c1" activity={activity()} />);
    await screen.findByRole('table', { name: 'Resultados de la actividad SCORM' });
    await userEvent.click(screen.getByRole('button', { name: 'Borrar los intentos de Ana Pérez' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    await userEvent.click(screen.getByRole('button', { name: 'Borrar los intentos de Ana Pérez' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Borrar intentos' }));
    expect(await screen.findByText(/El periodo de este curso está cerrado/)).toBeInTheDocument();
  });

  it('sin course:update o en solo lectura no se ofrece borrar; sin calificar no se ve el informe', async () => {
    const calls = api(() => ({ items: [person()], nextCursor: null }));
    const first = render(<ScormResults courseId="c1" activity={activity({ canEdit: false })} />);
    await screen.findByRole('table', { name: 'Resultados de la actividad SCORM' });
    expect(screen.queryByRole('button', { name: /Borrar los intentos/ })).toBeNull();
    first.unmount();
    const second = render(<ScormResults courseId="c1" activity={activity({ readOnly: true })} />);
    await screen.findByRole('table', { name: 'Resultados de la actividad SCORM' });
    expect(screen.queryByRole('button', { name: /Borrar los intentos/ })).toBeNull();
    second.unmount();
    calls.length = 0;
    render(<ScormResults courseId="c1" activity={activity({ canGrade: false })} />);
    expect(await screen.findByText('Solo quien califica ve los resultados de esta actividad.')).toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('/results/'))).toBe(false);
  });

  it('un error al cargar ofrece reintentar', async () => {
    mockFetch((_m, url) => (url.includes('/people') ? problem(500, { code: 'INTERNAL' }) : undefined));
    render(<ScormResults courseId="c1" activity={activity()} />);
    expect(await screen.findByText('No se pudieron cargar los resultados.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });
});
