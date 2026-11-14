import type { StructureDto } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { category, mockFetch, problem, question, summary } from '../questions/fixtures';
import { quiz, slot, structure } from './quiz-fixtures';
import { QuizStructureEditor } from './quiz-structure-editor';

const STRUCTURE = '/bff/tenant/courses/c1/quizzes/z1/structure';

function api(initial: StructureDto, put: () => Response = () => Response.json(structure())) {
  return mockFetch((method, url) => {
    if (url === STRUCTURE) return method === 'PUT' ? put() : Response.json(initial);
    if (url.endsWith('/question-bank/categories')) return Response.json([category({ id: 'k1', name: 'General', questionCount: 2 }), category({ id: 'k2', name: 'Unidad 2', questionCount: 5, position: 1 })]);
    if (url.includes('/question-bank/questions')) return Response.json({ nextCursor: null, items: [
      summary({ id: 'q1', name: 'Capital de Ecuador', defaultPoints: 1 }),
      summary({ id: 'q2', name: 'Lee el texto', type: 'DESCRIPTION', defaultPoints: 0 }),
      summary({ id: 'q3', name: 'Ríos de Ecuador', type: 'MULTI_CHOICE', defaultPoints: 2 }),
    ] });
    return undefined;
  });
}
const putBody = (calls: ReturnType<typeof api>) => calls.find((c) => c.method === 'PUT')?.body;

describe('QuizStructureEditor', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('añade del banco y al azar, y guarda la lista entera', async () => {
    const calls = api(structure());
    const { container } = render(<QuizStructureEditor courseId="c1" quiz={quiz()} onGoToResults={() => undefined} />);
    expect(await screen.findByText(/Aún no hay preguntas/)).toBeInTheDocument();
    await expectNoA11yViolations(container);

    const fromBank = screen.getByRole('button', { name: 'Añadir del banco' });
    await userEvent.click(fromBank);
    const pick = await screen.findByRole('dialog', { name: 'Añadir del banco' });
    await userEvent.click(await within(pick).findByRole('checkbox', { name: /Capital de Ecuador/ }));
    await userEvent.click(within(pick).getByRole('checkbox', { name: /Lee el texto/ }));
    await expectNoA11yViolations(pick);
    await userEvent.click(within(pick).getByRole('button', { name: 'Añadir 2 preguntas' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(fromBank).toHaveFocus();
    // La descripción no puntúa: sin campo de puntos.
    expect(screen.getByLabelText('Puntos de la pregunta 1')).toHaveValue('1');
    expect(screen.queryByLabelText('Puntos de la pregunta 2')).toBeNull();

    // Una pregunta que ya está no se puede volver a añadir.
    await userEvent.click(fromBank);
    const again = await screen.findByRole('dialog', { name: 'Añadir del banco' });
    expect(await within(again).findByRole('checkbox', { name: /Capital de Ecuador/ })).toBeDisabled();
    await userEvent.click(within(again).getByRole('button', { name: 'Cancelar' }));

    await userEvent.click(screen.getByRole('button', { name: 'Añadir al azar' }));
    const random = await screen.findByRole('dialog', { name: 'Añadir al azar' });
    await userEvent.click(within(random).getByRole('combobox', { name: /^Categoría/ }));
    await userEvent.click(await screen.findByRole('option', { name: /Unidad 2/ }));
    await userEvent.clear(within(random).getByLabelText(/^Cuántas/));
    await userEvent.type(within(random).getByLabelText(/^Cuántas/), '2');
    await userEvent.clear(within(random).getByLabelText(/^Puntos de cada una/));
    await userEvent.type(within(random).getByLabelText(/^Puntos de cada una/), '2,5');
    await expectNoA11yViolations(random);
    await userEvent.click(within(random).getByRole('button', { name: 'Añadir' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getAllByText('Al azar de «Unidad 2»')).toHaveLength(2);
    expect(screen.getByText('Hay cambios sin guardar.')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Guardar preguntas' }));
    await waitFor(() => expect(putBody(calls)).toBeDefined());
    expect(putBody(calls)).toEqual([
      { questionId: 'q1', points: 1, page: 1 },
      { questionId: 'q2', points: 0, page: 1 },
      { randomCategoryId: 'k2', points: 2.5, page: 1 },
      { randomCategoryId: 'k2', points: 2.5, page: 1 },
    ]);
    expect(await screen.findByText('Preguntas guardadas.')).toBeInTheDocument();
  });

  it('«Crear pregunta» la guarda en el banco y la añade al cuestionario', async () => {
    const calls = mockFetch((method, url) => {
      if (url === STRUCTURE) return Response.json(structure());
      if (url.endsWith('/question-bank/categories')) return Response.json([category()]);
      if (method === 'POST' && url.endsWith('/question-bank/questions')) {
        return Response.json(question({ id: 'q9', type: 'DESCRIPTION', name: 'Instrucciones', defaultPoints: 0, data: { type: 'description' } }), { status: 201 });
      }
      return undefined;
    });
    render(<QuizStructureEditor courseId="c1" quiz={quiz()} onGoToResults={() => undefined} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Crear pregunta' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Descripción' }));
    const editor = await screen.findByRole('dialog');
    await userEvent.type(within(editor).getByLabelText('Nombre'), 'Instrucciones');
    await userEvent.type(within(editor).getByLabelText('Enunciado'), 'Lee con atención');
    await userEvent.click(within(editor).getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Instrucciones')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/question-bank/questions'))).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar preguntas' }));
    await waitFor(() => expect(putBody(calls)).toEqual([{ questionId: 'q9', points: 0, page: 1 }]));
  });

  it('los saltos de página agrupan las preguntas y viajan como `page`', async () => {
    const calls = api(structure({
      slots: [slot({ id: 'a', questionId: 'q1', page: 1 }), slot({ id: 'b', questionId: 'q3', questionName: 'Ríos', page: 1 }), slot({ id: 'c', questionId: null, questionName: null, questionType: null, randomCategoryId: 'k2', categoryName: 'Unidad 2', page: 2 })],
      totalPoints: 3,
    }));
    render(<QuizStructureEditor courseId="c1" quiz={quiz({ paging: 'MANUAL' })} onGoToResults={() => undefined} />);
    expect(await screen.findByRole('heading', { name: 'Página 1' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Página 2' })).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: 'Nueva página antes de la pregunta 3' })).toBeChecked();
    // La primera nunca abre página.
    expect(screen.queryByRole('checkbox', { name: 'Nueva página antes de la pregunta 1' })).toBeNull();

    await userEvent.click(screen.getByRole('checkbox', { name: 'Nueva página antes de la pregunta 2' }));
    expect(screen.getByRole('heading', { name: 'Página 3' })).toBeInTheDocument();
    // Subir la tercera la deja segunda, con su salto.
    await userEvent.click(screen.getByRole('button', { name: 'Subir la pregunta 3' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar preguntas' }));
    await waitFor(() => expect(putBody(calls)).toBeDefined());
    expect(putBody(calls)).toEqual([
      { questionId: 'q1', points: 1, page: 1 },
      { randomCategoryId: 'k2', points: 1, page: 2 },
      { questionId: 'q3', points: 1, page: 3 },
    ]);
  });

  it('suma los puntos al escribir y marca los que no valen', async () => {
    const calls = api(structure({ slots: [slot({ id: 'a', points: 1 }), slot({ id: 'b', questionId: 'q3', questionName: 'Ríos', points: 2.5 })], totalPoints: 3.5 }));
    render(<QuizStructureEditor courseId="c1" quiz={quiz()} onGoToResults={() => undefined} />);
    expect(await screen.findByText('2 preguntas · 3,5 puntos')).toBeInTheDocument();
    const second = screen.getByLabelText('Puntos de la pregunta 2');
    await userEvent.clear(second);
    await userEvent.type(second, '4,25');
    expect(screen.getByText('2 preguntas · 5,25 puntos')).toBeInTheDocument();
    await userEvent.clear(second);
    await userEvent.type(second, '101');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar preguntas' }));
    await waitFor(() => expect(second).toHaveFocus());
    expect(second).toBeInvalid();
    expect(second).toHaveAccessibleDescription(/Mayor que 0 y hasta 100/);
    expect(putBody(calls)).toBeUndefined();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar la pregunta 2' }));
    expect(screen.getByText('1 pregunta · 1 punto')).toBeInTheDocument();
  });

  it('avisa de las categorías con pocas preguntas', async () => {
    api(structure({
      slots: [slot({ questionId: null, questionName: null, questionType: null, randomCategoryId: 'k2', categoryName: 'Unidad 2' })], totalPoints: 1,
      shortCategories: [{ categoryId: 'k2', name: 'Unidad 2', needed: 3, available: 2 }],
    }));
    render(<QuizStructureEditor courseId="c1" quiz={quiz()} onGoToResults={() => undefined} />);
    expect(await screen.findByText(/Faltan preguntas en «Unidad 2»: hay 2 y el cuestionario pide 3/)).toBeInTheDocument();
  });

  it('bloqueada: explica por qué, enlaza a «Recalificar» y no deja cambiar nada', async () => {
    const onGoToResults = vi.fn();
    api(structure({ slots: [slot()], totalPoints: 1, structureLocked: true }));
    const { container } = render(<QuizStructureEditor courseId="c1" quiz={quiz({ structureLocked: true, attemptsCount: 4 })} onGoToResults={onGoToResults} />);
    expect(await screen.findByText(/La estructura está bloqueada: ya hay 4 intentos/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Añadir del banco' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Guardar preguntas' })).toBeNull();
    expect(screen.queryByLabelText('Puntos de la pregunta 1')).toBeNull();
    expect(screen.getByText('Capital de Ecuador')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Ir a «Recalificar»' }));
    expect(onGoToResults).toHaveBeenCalled();
    await expectNoA11yViolations(container);
  });

  it('una pregunta que el servidor ya no acepta se marca en su casilla con «quítala» y el foco va a «Quitar»', async () => {
    const calls = api(structure({ slots: [slot({ id: 'a' }), slot({ id: 'b', questionId: 'q3', questionName: 'Ríos', archived: true })], totalPoints: 2 }),
      () => problem(422, { code: 'VALIDATION', errors: [{ field: 'slots[1].questionId', reason: 'invalid' }] }));
    render(<QuizStructureEditor courseId="c1" quiz={quiz()} onGoToResults={() => undefined} />);
    await userEvent.clear(await screen.findByLabelText('Puntos de la pregunta 1'));
    await userEvent.type(screen.getByLabelText('Puntos de la pregunta 1'), '2');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar preguntas' }));
    const remove = screen.getByRole('button', { name: 'Quitar la pregunta 2' });
    await waitFor(() => expect(remove).toHaveFocus());
    expect(remove).toHaveAccessibleDescription('Esta pregunta ya no está disponible: quítala.');
    expect(screen.getAllByRole('alert').some((a) => a.textContent === 'Quita las preguntas que ya no están disponibles.')).toBe(true);
    await userEvent.click(remove);
    expect(screen.queryByText('Esta pregunta ya no está disponible: quítala.')).toBeNull();
    expect(putBody(calls)).toBeDefined();
  });

  it('si llega el primer intento mientras se edita, el 409 lo explica', async () => {
    api(structure({ slots: [slot()], totalPoints: 1 }), () => problem(409, { code: 'QUIZ_STRUCTURE_LOCKED' }));
    render(<QuizStructureEditor courseId="c1" quiz={quiz()} onGoToResults={() => undefined} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Quitar la pregunta 1' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar preguntas' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('El cuestionario ya tiene intentos: su estructura no se puede cambiar.');
  });
});
