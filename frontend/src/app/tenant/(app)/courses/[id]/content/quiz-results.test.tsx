import type { GroupDto } from '@/lib/groups/types';
import type { ResultPage } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { attempt, essay, q } from '../quizzes/[itemId]/attempt/[attemptId]/fixtures';
import { mockFetch } from '../questions/fixtures';
import { quiz, resultRow, stat } from './quiz-fixtures';
import { QuizResults } from './quiz-results';

const BASE = '/bff/tenant/courses/c1/quizzes/z1/results';
const group = (id: string, name: string): GroupDto => ({ id, name, idNumber: null, description: '', students: 3, teachers: 1 });

function api(pages: (url: URL) => ResultPage, groups: GroupDto[] = []) {
  return mockFetch((method, raw) => {
    const url = new URL(raw, 'http://x');
    if (method === 'GET' && url.pathname === `${BASE}/attempts`) return Response.json(pages(url));
    if (method === 'GET' && url.pathname === `${BASE}/attempts/at1`) {
      return Response.json(attempt({ state: 'GRADED', submittedAt: '2030-05-10T15:25:00Z', grade: 8.5, maxPoints: 10, pages: [[1, 2]],
        questions: [q({ response: { type: 'chosen', optionIds: ['o1'] }, outcome: 'correct', points: 2 }), essay({ position: 2, response: { type: 'text', value: 'Con luz.' } })] }));
    }
    if (method === 'GET' && url.pathname === `${BASE}/stats`) return Response.json([stat()]);
    if (method === 'GET' && url.pathname === '/bff/tenant/courses/c1/groups') return Response.json(groups);
    return undefined;
  });
}
const attemptCalls = (calls: { method: string; url: string }[]) => calls.filter((c) => c.method === 'GET' && new URL(c.url, 'http://x').pathname === `${BASE}/attempts`).map((c) => c.url);

describe('QuizResults', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('lista los intentos con su estado, inicio, duración y nota', async () => {
    api(() => ({ items: [resultRow(), resultRow({ attemptId: 'at2', userId: 'u2', name: 'Beto Ríos', number: 2, state: 'NEEDS_GRADING', durationSeconds: 4500, grade: null })], nextCursor: null }));
    const { container } = render(<QuizResults courseId="c1" quiz={quiz()} />);
    const table = await screen.findByRole('table', { name: 'Intentos del cuestionario' });
    const ana = within(table).getByRole('row', { name: /Ana Pérez/ });
    expect(ana).toHaveTextContent('Calificado');
    expect(ana).toHaveTextContent('25 min');
    expect(ana).toHaveTextContent('8,5 de 10');
    const beto = within(table).getByRole('row', { name: /Beto Ríos/ });
    expect(beto).toHaveTextContent('Por calificar');
    expect(beto).toHaveTextContent('1 h 15 min');
    expect(screen.getByRole('status')).toHaveTextContent('2 intentos');
    expectStackedLabels(table);
    await expectNoA11yViolations(container);
  });

  it('filtra por estado y por paralelo, y el CSV lleva el paralelo elegido', async () => {
    const calls = api(() => ({ items: [resultRow()], nextCursor: null }), [group('g1', 'Paralelo A')]);
    render(<QuizResults courseId="c1" quiz={quiz()} />);
    await screen.findByRole('table', { name: 'Intentos del cuestionario' });
    await userEvent.click(screen.getByRole('button', { name: 'Por calificar' }));
    await waitFor(() => expect(attemptCalls(calls).at(-1)).toBe(`${BASE}/attempts?state=NEEDS_GRADING`));
    expect(screen.getByRole('button', { name: 'Por calificar' })).toHaveAttribute('aria-pressed', 'true');

    await userEvent.click(await screen.findByRole('combobox', { name: 'Paralelo' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Paralelo A' }));
    await waitFor(() => expect(attemptCalls(calls).at(-1)).toBe(`${BASE}/attempts?group=g1&state=NEEDS_GRADING`));
    expect(screen.getByRole('link', { name: /Exportar CSV/ })).toHaveAttribute('href', `${BASE}/export.csv?group=g1`);

    await userEvent.click(screen.getByRole('button', { name: 'Todos' }));
    await waitFor(() => expect(attemptCalls(calls).at(-1)).toBe(`${BASE}/attempts?group=g1`));
  });

  it('pagina con el cursor de la página anterior', async () => {
    const calls = api((url) => (url.searchParams.get('cursor') === 'n1'
      ? { items: [resultRow({ attemptId: 'at3', userId: 'u3', name: 'Carla Sosa' })], nextCursor: null }
      : { items: [resultRow()], nextCursor: 'n1' }));
    render(<QuizResults courseId="c1" quiz={quiz()} />);
    const table = await screen.findByRole('table', { name: 'Intentos del cuestionario' });
    await userEvent.click(screen.getByRole('button', { name: 'Ver más intentos' }));
    expect(await within(table).findByRole('row', { name: /Carla Sosa/ })).toBeInTheDocument();
    expect(within(table).getByRole('row', { name: /Ana Pérez/ })).toBeInTheDocument();
    expect(attemptCalls(calls)).toEqual([`${BASE}/attempts`, `${BASE}/attempts?cursor=n1`]);
    expect(screen.queryByRole('button', { name: 'Ver más intentos' })).toBeNull();
  });

  it('sin intentos lo dice; con filtros, que nada coincide', async () => {
    api(() => ({ items: [], nextCursor: null }));
    render(<QuizResults courseId="c1" quiz={quiz()} />);
    expect(await screen.findByText('Aún no hay intentos.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'En curso' }));
    expect(await screen.findByText('Ningún intento coincide con los filtros.')).toBeInTheDocument();
  });

  it('cada intento se abre con su revisión completa y el foco vuelve a su botón', async () => {
    api(() => ({ items: [resultRow()], nextCursor: null }));
    render(<QuizResults courseId="c1" quiz={quiz()} />);
    const open = await screen.findByRole('button', { name: 'Ver el intento 1 de Ana Pérez' });
    await userEvent.click(open);
    const dialog = await screen.findByRole('dialog', { name: 'Intento 1 de Ana Pérez' });
    expect(await within(dialog).findByRole('region', { name: /^Pregunta 1/ })).toHaveTextContent('Su elección');
    expect(within(dialog).getByRole('region', { name: /^Pregunta 2/ })).toHaveTextContent('Con luz.');
    expect(within(dialog).getByText('8,5 de 10')).toBeInTheDocument();
    await expectNoA11yViolations(dialog);
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(open).toHaveFocus();
  });

  it('quien no califica no ve el informe', async () => {
    const calls = api(() => ({ items: [], nextCursor: null }));
    render(<QuizResults courseId="c1" quiz={quiz({ canGrade: false })} />);
    expect(await screen.findByText('Solo quien califica ve los intentos y las estadísticas de este cuestionario.')).toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('/results/'))).toBe(false);
  });
});
