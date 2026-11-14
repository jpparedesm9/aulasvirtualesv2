import type { ToGradeRow } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { attempt } from '../quizzes/[itemId]/attempt/[attemptId]/fixtures';
import { quiz, toGrade } from './quiz-fixtures';
import { QuizGradeEssays } from './quiz-grade-essays';

const BASE = '/bff/tenant/courses/c1/quizzes/z1/results';
const ana = toGrade();
const anaTwo = toGrade({ position: 3, questionId: 'q10', questionName: 'Revolución', textMd: 'Explica la revolución.', graderInfoMd: null, response: { type: 'text', value: 'En 1895.' } });
const beto = toGrade({ attemptId: 'at2', userId: 'u2', name: 'Beto Ríos', number: 2, response: undefined });

function api(rows: ToGradeRow[], put: (body: unknown) => Response = () => Response.json(attempt({ state: 'GRADED' }))) {
  return mockFetch((method, url, body) => {
    if (method === 'GET' && url.startsWith(`${BASE}/to-grade`)) return Response.json(rows);
    if (method === 'PUT' && url.includes('/grade')) return put(body);
    return undefined;
  });
}
const renderEssays = (question: { questionId: string; name: string } | null = null) => render(<QuizGradeEssays courseId="c1" quiz={quiz()} question={question} onClose={vi.fn()} />);

describe('QuizGradeEssays', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('agrupa los ensayos pendientes por pregunta, con la guía y la respuesta de cada persona', async () => {
    const calls = api([ana, anaTwo, beto]);
    renderEssays();
    const dialog = await screen.findByRole('dialog', { name: 'Calificar ensayos' });
    const first = await within(dialog).findByRole('region', { name: 'Pregunta 3: Independencia' });
    expect(first).toHaveTextContent('Busca causas y consecuencias.');
    expect(within(first).getByRole('group', { name: 'Ana Pérez, intento 1' })).toHaveTextContent('Fue en 1822.');
    expect(within(first).getByRole('group', { name: 'Beto Ríos, intento 2' })).toHaveTextContent('Sin responder');
    expect(within(dialog).getByRole('region', { name: 'Pregunta 4: Revolución' })).toBeInTheDocument();
    expect(calls[0]?.url).toBe(`${BASE}/to-grade`);
    await expectNoA11yViolations(dialog);
  });

  it('también por intento: cada intento con sus preguntas', async () => {
    api([ana, anaTwo, beto]);
    renderEssays();
    const dialog = await screen.findByRole('dialog', { name: 'Calificar ensayos' });
    await within(dialog).findByRole('region', { name: 'Pregunta 3: Independencia' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Por intento' }));
    const anas = within(dialog).getByRole('region', { name: 'Ana Pérez, intento 1' });
    expect(within(anas).getByRole('group', { name: 'Pregunta 3: Independencia' })).toBeInTheDocument();
    expect(within(anas).getByRole('group', { name: 'Pregunta 4: Revolución' })).toBeInTheDocument();
    expect(within(dialog).getByRole('region', { name: 'Beto Ríos, intento 2' })).toBeInTheDocument();
    await expectNoA11yViolations(dialog);
  });

  it('los puntos fuera de rango no se envían', async () => {
    const calls = api([ana]);
    renderEssays();
    const card = await screen.findByRole('group', { name: 'Ana Pérez, intento 1' });
    const points = within(card).getByLabelText(/^Puntos/);
    for (const bad of ['5', '-1', '1.234', 'x']) {
      await userEvent.clear(points);
      await userEvent.type(points, bad);
      await userEvent.click(within(card).getByRole('button', { name: 'Guardar calificación' }));
      expect(points).toBeInvalid();
      expect(points).toHaveAccessibleDescription(/Escribe un número de 0 a 4, con hasta 2 decimales/);
      expect(points).toHaveFocus();
    }
    await userEvent.clear(points);
    await userEvent.click(within(card).getByRole('button', { name: 'Guardar calificación' }));
    expect(points).toBeInvalid();
    expect(calls.some((c) => c.method === 'PUT')).toBe(false);
  });

  it('el 422 del servidor se muestra en los puntos', async () => {
    api([ana], () => problem(422, { code: 'VALIDATION', errors: [{ field: 'points', reason: 'range' }] }));
    renderEssays();
    const card = await screen.findByRole('group', { name: 'Ana Pérez, intento 1' });
    await userEvent.type(within(card).getByLabelText(/^Puntos/), '3');
    await userEvent.click(within(card).getByRole('button', { name: 'Guardar calificación' }));
    await waitFor(() => expect(within(card).getByLabelText(/^Puntos/)).toBeInvalid());
    expect(within(card).getByText('Por calificar')).toBeInTheDocument();
  });

  it('el guardado pasa a calificado, con puntos y comentario', async () => {
    const calls = api([ana]);
    renderEssays();
    const card = await screen.findByRole('group', { name: 'Ana Pérez, intento 1' });
    expect(within(card).getByText('Por calificar')).toBeInTheDocument();
    await userEvent.type(within(card).getByLabelText(/^Puntos/), '3,5');
    await userEvent.type(within(card).getByLabelText(/^Comentario/), 'Faltan las consecuencias.');
    await userEvent.click(within(card).getByRole('button', { name: 'Guardar calificación' }));
    expect(await within(card).findByText('Calificada: 3,5 de 4')).toBeInTheDocument();
    expect(within(card).queryByText('Por calificar')).toBeNull();
    expect(calls.find((c) => c.method === 'PUT')).toEqual({ method: 'PUT', url: `${BASE}/attempts/at1/questions/2/grade`, body: { points: 3.5, comment: 'Faltan las consecuencias.' } });
    expect(await screen.findByText('Calificación guardada.')).toBeInTheDocument();
    // Se puede corregir: el formulario sigue con lo guardado.
    expect(within(card).getByLabelText(/^Puntos/)).toHaveValue('3,5');
  });

  it('una pregunta (desde las estadísticas): todas sus respuestas enviadas, en la posición que le tocó a cada intento', async () => {
    const capital = (over: Partial<ToGradeRow>) => toGrade({ type: 'SINGLE_CHOICE', questionId: 'q1', questionName: 'Capital', textMd: '¿Capital?', graderInfoMd: undefined,
      pointsMax: 1, manual: false, options: [{ id: 'a1', text: 'Quito' }, { id: 'a2', text: 'Guayaquil' }], ...over });
    // Casillas al azar: a Ana le salió en la posición 1 y a Beto en la 2.
    const calls = api([
      capital({ position: 0, points: 1, response: { type: 'chosen', optionIds: ['a1'] } }),
      capital({ attemptId: 'at2', userId: 'u2', name: 'Beto Ríos', number: 2, position: 1, points: 0, response: { type: 'chosen', optionIds: ['a2'] } }),
    ]);
    renderEssays({ questionId: 'q1', name: 'Capital' });
    const dialog = await screen.findByRole('dialog', { name: 'Calificar «Capital»' });
    const group = await within(dialog).findByRole('region', { name: 'Capital' });
    const ana = within(group).getByRole('group', { name: 'Ana Pérez, intento 1 (pregunta 1)' });
    expect(within(ana).getByText('Quito').closest('li')).toHaveTextContent('Su elección');
    expect(within(ana).getByText('Calificada: 1 de 1')).toBeInTheDocument();
    expect(within(ana).getByLabelText(/^Puntos/)).toHaveValue('1');
    const beto = within(group).getByRole('group', { name: 'Beto Ríos, intento 2 (pregunta 2)' });
    expect(within(beto).getByText('Guayaquil').closest('li')).toHaveTextContent('Su elección');
    expect(calls[0]?.url).toBe(`${BASE}/to-grade?questionId=q1`);
    expect(within(dialog).queryByRole('button', { name: 'Por intento' })).toBeNull();
    await expectNoA11yViolations(dialog);

    // Corregir a Beto guarda en SU posición.
    await userEvent.type(within(beto).getByLabelText(/^Puntos/), '{backspace}0,5');
    await userEvent.click(within(beto).getByRole('button', { name: 'Guardar calificación' }));
    expect(await within(beto).findByText('Calificada: 0,5 de 1')).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'PUT')?.url).toBe(`${BASE}/attempts/at2/questions/1/grade`);
  });

  it('sin ensayos por calificar lo dice', async () => {
    api([]);
    renderEssays();
    expect(await screen.findByText('No hay ensayos por calificar.')).toBeInTheDocument();
  });
});
