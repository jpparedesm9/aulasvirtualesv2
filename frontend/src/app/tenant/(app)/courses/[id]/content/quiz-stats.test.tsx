import type { QuestionStat } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { quiz, stat } from './quiz-fixtures';
import { QuizStats } from './quiz-stats';

const STATS = '/bff/tenant/courses/c1/quizzes/z1/results/stats';
const essay = stat({ position: 1, questionId: 'q9', name: 'Independencia', type: 'ESSAY', answered: 4, meanFraction: null, options: undefined });

function api(stats: QuestionStat[] | Response) {
  return mockFetch((method, url) => (method === 'GET' && url === STATS ? (stats instanceof Response ? stats : Response.json(stats)) : undefined));
}

describe('QuizStats', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('el acierto medio por pregunta y, en opción múltiple, cuántos eligieron cada opción', async () => {
    api([stat(), essay]);
    const { container } = render(<QuizStats courseId="c1" quiz={quiz()} onGrade={vi.fn()} onRegrade={vi.fn()} />);
    const table = await screen.findByRole('table', { name: 'Acierto por pregunta' });
    const capital = within(table).getByRole('row', { name: /Capital de Ecuador/ });
    expect(capital).toHaveTextContent('Opción única');
    expect(capital).toHaveTextContent('12');
    expect(capital).toHaveTextContent('75 %');
    expect(within(capital).getByRole('list', { name: 'Elecciones en «Capital de Ecuador»' })).toHaveTextContent('Quito: 9');
    expect(within(capital).getByRole('list', { name: 'Elecciones en «Capital de Ecuador»' })).toHaveTextContent('Guayaquil: 3');
    const ind = within(table).getByRole('row', { name: /Independencia/ });
    expect(ind).toHaveTextContent('Sin calcular');
    expectStackedLabels(table);
    await expectNoA11yViolations(container);
  });

  it('«Calificar» y «Recalificar» abren la pregunta; el ensayo no se recalifica', async () => {
    api([stat(), essay]);
    const onGrade = vi.fn();
    const onRegrade = vi.fn();
    render(<QuizStats courseId="c1" quiz={quiz()} onGrade={onGrade} onRegrade={onRegrade} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Calificar «Capital de Ecuador»' }));
    // La pregunta, no la posición: con casillas al azar sale en posiciones distintas.
    expect(onGrade).toHaveBeenCalledWith(stat());
    await userEvent.click(screen.getByRole('button', { name: 'Recalificar «Capital de Ecuador»' }));
    expect(onRegrade).toHaveBeenCalledWith(stat());
    expect(screen.getByRole('button', { name: 'Calificar «Independencia»' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Recalificar «Independencia»' })).toBeNull();
  });

  it('sin `course:update` o en solo lectura no hay «Recalificar»', async () => {
    api([stat()]);
    const { unmount } = render(<QuizStats courseId="c1" quiz={quiz({ canEdit: false })} onGrade={vi.fn()} onRegrade={vi.fn()} />);
    await screen.findByRole('button', { name: 'Calificar «Capital de Ecuador»' });
    expect(screen.queryByRole('button', { name: /^Recalificar/ })).toBeNull();
    unmount();
    render(<QuizStats courseId="c1" quiz={quiz({ readOnly: true })} onGrade={vi.fn()} onRegrade={vi.fn()} />);
    await screen.findByRole('table', { name: 'Acierto por pregunta' });
    expect(screen.queryByRole('button', { name: /^Recalificar/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Calificar/ })).toBeNull();
  });

  it('sin respuestas enviadas lo dice; un fallo ofrece reintentar', async () => {
    api([]);
    const { unmount } = render(<QuizStats courseId="c1" quiz={quiz()} onGrade={vi.fn()} onRegrade={vi.fn()} />);
    expect(await screen.findByText('Aún no hay respuestas enviadas.')).toBeInTheDocument();
    unmount();
    vi.restoreAllMocks();
    api(problem(500, { code: 'INTERNAL_ERROR' }));
    render(<QuizStats courseId="c1" quiz={quiz()} onGrade={vi.fn()} onRegrade={vi.fn()} />);
    expect(await screen.findByText('No se pudieron cargar las estadísticas.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });
});
