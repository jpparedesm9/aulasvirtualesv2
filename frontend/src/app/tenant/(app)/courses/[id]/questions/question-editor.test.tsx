import type { QuestionDto, QuestionType } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { category, mockFetch, problem, question, type Call } from './fixtures';
import { QuestionEditorDialog, type EditorTarget } from './question-editor';

const BASE = '/bff/tenant/courses/c1/question-bank';

function api(current: QuestionDto = question(), save: () => Response = () => Response.json(question({ id: 'q9' }), { status: 201 })): Call[] {
  return mockFetch((method, url) => {
    if (url === `${BASE}/categories`) return Response.json([category(), category({ id: 'k2', name: 'Unidad 1', position: 1 })]);
    if (method === 'GET' && url === `${BASE}/questions/${current.id}`) return Response.json(current);
    if (method === 'POST' && url === `${BASE}/questions`) return save();
    if (method === 'PUT') return save();
    return undefined;
  });
}

function show(target: EditorTarget, onSaved = vi.fn()) {
  render(<QuestionEditorDialog courseId="c1" open onOpenChange={vi.fn()} target={target} onSaved={onSaved} />);
  return { onSaved };
}
const create = (type: QuestionType) => show({ create: type, categoryId: 'k1' });

/** Nombre y enunciado comunes; devuelve el diálogo. */
async function fillBasics(name = 'Capital', text = '¿Cuál es la capital?') {
  const dialog = await screen.findByRole('dialog');
  await userEvent.type(within(dialog).getByLabelText('Nombre'), name);
  await userEvent.type(within(dialog).getByLabelText('Enunciado'), text);
  return dialog;
}
const saved = async (calls: Call[]) => {
  await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url === `${BASE}/questions`)).toBe(true));
  return calls.find((c) => c.method === 'POST' && c.url === `${BASE}/questions`)!.body as Record<string, unknown>;
};
const id = expect.any(String);

describe('QuestionEditorDialog: cada tipo crea su data', () => {
  afterEach(() => vi.restoreAllMocks());

  it('opción única: la primera opción vale 100 % y viajan todos los campos (también los booleanos)', async () => {
    const calls = api();
    const { onSaved } = create('SINGLE_CHOICE');
    const dialog = await fillBasics();
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 1'), 'Quito');
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 2'), 'Guayaquil');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(await saved(calls)).toEqual({
      type: 'SINGLE_CHOICE', categoryId: 'k1', name: 'Capital', textMd: '¿Cuál es la capital?', images: [], defaultPoints: 1, generalFeedbackMd: null,
      data: { type: 'choice', shuffle: true, options: [{ id, text: 'Quito', fraction: 1, feedbackMd: null }, { id, text: 'Guayaquil', fraction: 0, feedbackMd: null }] },
    });
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
  });

  it('opción múltiple: reparto de 50 % y una opción añadida, sin barajar', async () => {
    const calls = api();
    create('MULTI_CHOICE');
    const dialog = await fillBasics('Primos', 'Marca los primos');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir opción' }));
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 1'), '2');
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 2'), '3');
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 3'), '4');
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Puntuación de la opción 3' }));
    await userEvent.click(await screen.findByRole('option', { name: '-100 %' }));
    await userEvent.type(within(dialog).getByLabelText('Retroalimentación de la opción 3'), 'No es primo');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Barajar las opciones en cada intento' }));
    await userEvent.clear(within(dialog).getByLabelText('Puntaje por defecto'));
    await userEvent.type(within(dialog).getByLabelText('Puntaje por defecto'), '2,5');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    const body = await saved(calls);
    expect(body.defaultPoints).toBe(2.5);
    expect(body.data).toEqual({ type: 'choice', shuffle: false, options: [
      { id, text: '2', fraction: 0.5, feedbackMd: null }, { id, text: '3', fraction: 0.5, feedbackMd: null }, { id, text: '4', fraction: -1, feedbackMd: 'No es primo' },
    ] });
    const ids = (body.data as { options: { id: string }[] }).options.map((o) => o.id);
    expect(new Set(ids).size).toBe(3);
  });

  it('verdadero o falso: exige elegir la respuesta y envía `correct`', async () => {
    const calls = api();
    create('TRUE_FALSE');
    const dialog = await fillBasics('Tierra', 'La Tierra es plana');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(await within(dialog).findByText('Elige la respuesta correcta.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
    // El error queda unido al grupo (lo anuncia el lector de pantalla) y el foco va a la primera opción.
    const group = within(dialog).getByRole('radiogroup', { name: 'Respuesta correcta' });
    expect(group).toHaveAttribute('aria-invalid', 'true');
    expect(group).toHaveAccessibleDescription('Elige la respuesta correcta.');
    await waitFor(() => expect(within(dialog).getByRole('radio', { name: 'Verdadero' })).toHaveFocus());
    await userEvent.click(within(dialog).getByRole('radio', { name: 'Falso' }));
    expect(group).not.toHaveAttribute('aria-invalid');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect((await saved(calls)).data).toEqual({ type: 'trueFalse', correct: false, feedbackTrueMd: null, feedbackFalseMd: null });
  });

  it('el aviso de subida es una región viva montada desde el principio y vacía', async () => {
    api();
    create('ESSAY');
    const dialog = await screen.findByRole('dialog');
    const live = within(dialog).getAllByRole('status').filter((el) => el.textContent === '' || /Subiendo/.test(el.textContent ?? ''));
    expect(live.length).toBeGreaterThan(0);
    expect(live.every((el) => el.textContent === '')).toBe(true);
  });

  it('respuesta corta: respuestas aceptadas y las dos opciones de comparación', async () => {
    const calls = api();
    create('SHORT_ANSWER');
    const dialog = await fillBasics();
    await userEvent.type(within(dialog).getByLabelText('Texto de la respuesta 1'), 'Quito');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: 'Ignorar las tildes' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect((await saved(calls)).data).toEqual({ type: 'shortAnswer', answers: [{ text: 'Quito', fraction: 1, feedbackMd: null }], caseSensitive: false, ignoreAccents: true });
  });

  it('numérica: valor con coma decimal y margen de error', async () => {
    const calls = api();
    create('NUMERICAL');
    const dialog = await fillBasics('Pi', '¿Cuánto vale pi?');
    await userEvent.type(within(dialog).getByLabelText('Valor de la respuesta 1'), '3,14');
    await userEvent.type(within(dialog).getByLabelText('Margen de error (±) de la respuesta 1'), '0.01');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect((await saved(calls)).data).toEqual({ type: 'numerical', answers: [{ value: 3.14, tolerance: 0.01, fraction: 1, feedbackMd: null }] });
  });

  it('emparejar: pares con id propio y respuestas de relleno', async () => {
    const calls = api();
    create('MATCHING');
    const dialog = await fillBasics('Capitales', 'Empareja cada país con su capital');
    await userEvent.type(within(dialog).getByLabelText('Pregunta del par 1'), 'Ecuador');
    await userEvent.type(within(dialog).getByLabelText('Respuesta del par 1'), 'Quito');
    await userEvent.type(within(dialog).getByLabelText('Pregunta del par 2'), 'Perú');
    await userEvent.type(within(dialog).getByLabelText('Respuesta del par 2'), 'Lima');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir respuesta de relleno' }));
    await userEvent.type(within(dialog).getByLabelText('Respuesta de relleno 1'), 'Bogotá');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect((await saved(calls)).data).toEqual({ type: 'matching', pairs: [{ id, prompt: 'Ecuador', answer: 'Quito' }, { id, prompt: 'Perú', answer: 'Lima' }], distractors: ['Bogotá'] });
  });

  it('ordenar: los elementos viajan en el orden correcto que deja el docente', async () => {
    const calls = api();
    create('ORDERING');
    const dialog = await fillBasics('Números', 'Ordena de menor a mayor');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir elemento' }));
    await userEvent.type(within(dialog).getByLabelText('Elemento 1'), 'Dos');
    await userEvent.type(within(dialog).getByLabelText('Elemento 2'), 'Uno');
    await userEvent.type(within(dialog).getByLabelText('Elemento 3'), 'Tres');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Bajar el elemento 1' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect((await saved(calls)).data).toEqual({ type: 'ordering', items: [{ id, text: 'Uno' }, { id, text: 'Dos' }, { id, text: 'Tres' }] });
  });

  it('ensayo: límites de palabras e información para quien califica', async () => {
    const calls = api();
    create('ESSAY');
    const dialog = await fillBasics('Reflexión', 'Escribe sobre la independencia');
    await userEvent.type(within(dialog).getByLabelText('Mínimo de palabras'), '10');
    await userEvent.type(within(dialog).getByLabelText('Máximo de palabras'), '200');
    await userEvent.type(within(dialog).getByLabelText('Información para quien califica'), 'Rúbrica');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect((await saved(calls)).data).toEqual({ type: 'essay', minWords: 10, maxWords: 200, graderInfoMd: 'Rúbrica' });
  });

  it('descripción: sin puntaje ni respuesta', async () => {
    const calls = api();
    create('DESCRIPTION');
    const dialog = await fillBasics('Instrucciones', 'Lee con atención');
    expect(within(dialog).queryByLabelText('Puntaje por defecto')).toBeNull();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    const body = await saved(calls);
    expect(body).toMatchObject({ type: 'DESCRIPTION', defaultPoints: 0, data: { type: 'description' } });
  });
});

describe('QuestionEditorDialog: validación y avisos', () => {
  afterEach(() => vi.restoreAllMocks());

  it('opción única sin ninguna opción al 100 %: lo dice y no envía nada', async () => {
    const calls = api();
    create('SINGLE_CHOICE');
    const dialog = await fillBasics();
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 1'), 'Quito');
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 2'), 'Guayaquil');
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Puntuación de la opción 1' }));
    await userEvent.click(await screen.findByRole('option', { name: '50 %' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(await within(dialog).findByText('Una opción debe valer 100 %.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('los campos vacíos se marcan antes de enviar', async () => {
    const calls = api();
    create('SINGLE_CHOICE');
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(within(dialog).getByLabelText('Nombre')).toHaveAttribute('aria-invalid', 'true'));
    expect(within(dialog).getByLabelText('Nombre')).toHaveFocus();
    expect(within(dialog).getByLabelText('Texto de la opción 1')).toHaveAttribute('aria-invalid', 'true');
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('un 422 del servidor se muestra en su campo (la opción 2)', async () => {
    api(question(), () => problem(422, { code: 'VALIDATION', errors: [{ field: 'data.options[1].text', reason: 'length' }] }));
    create('SINGLE_CHOICE');
    const dialog = await fillBasics();
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 1'), 'Quito');
    await userEvent.type(within(dialog).getByLabelText('Texto de la opción 2'), 'Guayaquil');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    const option = within(dialog).getByLabelText('Texto de la opción 2');
    await waitFor(() => expect(option).toHaveAttribute('aria-invalid', 'true'));
    expect(option).toHaveAccessibleDescription('Entre 1 y 1000 caracteres.');
  });

  it('con intentos en cuestionarios avisa y ofrece «Guardar como pregunta nueva», que conserva los ids', async () => {
    const used = question({ usedInQuizzesWithAttempts: [{ itemId: 'i1', title: 'Parcial 1' }, { itemId: 'i2', title: 'Final' }] });
    const calls = api(used, () => Response.json(question({ id: 'q2' }), { status: 201 }));
    const { onSaved } = show({ edit: 'q1' });
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText(/La usan cuestionarios con intentos: Parcial 1, Final\./)).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Nombre')).toHaveValue('Capital de Ecuador');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar como pregunta nueva' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
    const put = calls.find((c) => c.method === 'PUT')!;
    expect(put.url).toBe(`${BASE}/questions/q1?asNew=true`);
    expect((put.body as { data: { options: { id: string }[] } }).data.options.map((o) => o.id)).toEqual(['a1', 'a2']);
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
  });

  it('sin intentos no hay aviso y «Guardar» edita la misma pregunta', async () => {
    const calls = api(question(), () => Response.json(question()));
    show({ edit: 'q1' });
    const dialog = await screen.findByRole('dialog');
    await within(dialog).findByDisplayValue('Capital de Ecuador');
    expect(within(dialog).queryByRole('button', { name: 'Guardar como pregunta nueva' })).toBeNull();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT' && c.url === `${BASE}/questions/q1`)).toBe(true));
  });

  it('la vista previa del enunciado pinta el Markdown', async () => {
    api();
    create('ESSAY');
    const dialog = await fillBasics('Ensayo', 'Explica **por qué**');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vista previa del enunciado' }));
    expect(within(dialog).getByText('por qué').tagName).toBe('STRONG');
  });

  it('no tiene violaciones de axe (alta y edición con aviso)', async () => {
    api(question({ usedInQuizzesWithAttempts: [{ itemId: 'i1', title: 'Parcial 1' }] }));
    show({ edit: 'q1' });
    await screen.findByDisplayValue('Capital de Ecuador');
    await expectNoA11yViolations(document.body);
  });
});
