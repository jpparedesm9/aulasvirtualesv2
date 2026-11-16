import type { ImportPreview } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { category, mockFetch, problem, type Call } from './fixtures';
import { ImportDialog } from './import-dialog';

const BASE = '/bff/tenant/courses/c1/question-bank';

const preview: ImportPreview = {
  token: 't1', format: 'XML', total: 6, byType: { SINGLE_CHOICE: 2, TRUE_FALSE: 1, ESSAY: 1 }, categories: ['Unidad 1 / Fracciones'],
  skipped: [{ index: 5, name: 'Calculada', reason: 'unsupportedType:calculated' }, { index: 6, name: null, reason: 'empty' }],
  simplified: [{ index: 2, name: 'Con imagen' }],
};

function api(previewRes: () => Response = () => Response.json(preview), confirmRes: () => Response = () => Response.json({ imported: 4, categoriesCreated: 1 })): Call[] {
  return mockFetch((method, url) => {
    if (url === `${BASE}/categories`) return Response.json([category()]);
    if (url === `${BASE}/import/preview`) return previewRes();
    if (url === `${BASE}/import/confirm`) return confirmRes();
    return undefined;
  });
}

const file = () => new File(['<quiz></quiz>'], 'banco.xml', { type: 'text/xml' });
function show() {
  const onDone = vi.fn();
  const onOpenChange = vi.fn();
  render(<ImportDialog courseId="c1" open onOpenChange={onOpenChange} onDone={onDone} />);
  return { onDone, onOpenChange };
}
async function previewFile() {
  const dialog = await screen.findByRole('dialog', { name: 'Importar preguntas' });
  expect(within(dialog).getByRole('button', { name: 'Vista previa' })).toBeDisabled();
  await userEvent.upload(within(dialog).getByLabelText('Archivo (Moodle XML o GIFT)'), file());
  await userEvent.click(within(dialog).getByRole('button', { name: 'Vista previa' }));
  return dialog;
}

describe('ImportDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('la vista previa muestra los recuentos por tipo, las omitidas con su motivo y las simplificadas; luego se confirma', async () => {
    const calls = api();
    const { onDone, onOpenChange } = show();
    const dialog = await previewFile();
    expect(await within(dialog).findByText('Moodle XML: se importarán 4 preguntas de un total de 6 en el archivo.')).toBeInTheDocument();
    const preview = calls.find((c) => c.url === `${BASE}/import/preview`)!;
    expect(preview.method).toBe('POST');
    expect((preview.body as FormData).get('file')).toBeInstanceOf(File);

    const byType = within(dialog).getByRole('list', { name: 'Por tipo' });
    expect(within(byType).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Opción única: 2', 'Verdadero o falso: 1', 'Ensayo: 1']);
    expect(within(within(dialog).getByRole('list', { name: 'Categorías que se crearán' })).getByText('Unidad 1 / Fracciones')).toBeInTheDocument();
    const skipped = within(dialog).getByRole('list', { name: 'Se omiten (2)' });
    expect(within(skipped).getAllByRole('listitem').map((li) => li.textContent)).toEqual([
      'Pregunta 5 «Calculada»: el tipo «calculated» no existe en la plataforma.',
      'Pregunta 6: está vacía.',
    ]);
    const simplified = within(dialog).getByRole('list', { name: 'Se importan simplificadas (1)' });
    expect(within(simplified).getByText('Pregunta 2 «Con imagen»')).toBeInTheDocument();
    // nada se importó todavía
    expect(calls.some((c) => c.url.endsWith('/import/confirm'))).toBe(false);

    await userEvent.click(within(dialog).getByRole('button', { name: 'Importar 4 preguntas' }));
    await waitFor(() => expect(onDone).toHaveBeenCalled());
    expect(calls.find((c) => c.url === `${BASE}/import/confirm`)).toMatchObject({ method: 'POST', body: { token: 't1', targetCategoryId: null } });
    expect(onOpenChange).toHaveBeenCalledWith(false);
    expect(await screen.findByText('Se importaron 4 preguntas y 1 categoría nueva.')).toBeInTheDocument();
  });

  it('un archivo que no se puede leer muestra el motivo', async () => {
    api(() => problem(422, { code: 'IMPORT_FILE_INVALID', reason: 'invalid-xml' }));
    show();
    const dialog = await previewFile();
    expect(await within(dialog).findByText('No es un archivo Moodle XML válido.')).toBeInTheDocument();
  });

  it('una vista previa caducada pide repetirla', async () => {
    api(undefined, () => problem(409, { code: 'CONFLICT', reason: 'expired' }));
    const { onDone } = show();
    const dialog = await previewFile();
    await userEvent.click(await within(dialog).findByRole('button', { name: 'Importar 4 preguntas' }));
    expect(await within(dialog).findByText('La vista previa ya no sirve (dura 15 minutos y se usa una sola vez): vuelve a pedirla.')).toBeInTheDocument();
    expect(within(dialog).queryByRole('button', { name: 'Importar 4 preguntas' })).toBeNull();
    expect(onDone).not.toHaveBeenCalled();
  });

  it('sin nada que importar no se puede confirmar', async () => {
    api(() => Response.json({ ...preview, total: 1, byType: {}, categories: [], skipped: [{ index: 1, name: 'X', reason: 'invalid:data.options' }], simplified: [] }));
    show();
    const dialog = await previewFile();
    expect(await within(dialog).findByText('Pregunta 1 «X»: sus respuestas no son válidas.')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Importar 0 preguntas' })).toBeDisabled();
  });

  it('la región viva del resumen ya está montada (vacía) antes de la vista previa y solo cambia su texto', async () => {
    api();
    show();
    const dialog = await screen.findByRole('dialog', { name: 'Importar preguntas' });
    const live = within(dialog).getByRole('status');
    expect(live).toBeEmptyDOMElement();
    await userEvent.upload(within(dialog).getByLabelText('Archivo (Moodle XML o GIFT)'), file());
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vista previa' }));
    await waitFor(() => expect(live).toHaveTextContent('Moodle XML: se importarán 4 preguntas de un total de 6 en el archivo.'));
    expect(within(dialog).getByRole('status')).toBe(live);
  });

  it.each([
    [1, 0, 'Se importó 1 pregunta y ninguna categoría nueva.'],
    [1, 1, 'Se importó 1 pregunta y 1 categoría nueva.'],
    [2, 2, 'Se importaron 2 preguntas y 2 categorías nuevas.'],
  ])('el aviso final concuerda en número (%i preguntas, %i categorías)', async (imported, categoriesCreated, text) => {
    api(undefined, () => Response.json({ imported, categoriesCreated }));
    show();
    const dialog = await previewFile();
    await userEvent.click(await within(dialog).findByRole('button', { name: 'Importar 4 preguntas' }));
    expect(await screen.findByText(text)).toBeInTheDocument();
  });

  it('el resumen de la vista previa concuerda en singular', async () => {
    api(() => Response.json({ ...preview, total: 3, byType: { ESSAY: 1 }, skipped: [], simplified: [] }));
    show();
    const dialog = await previewFile();
    expect(await within(dialog).findByText('Moodle XML: se importará 1 pregunta de un total de 3 en el archivo.')).toBeInTheDocument();
  });

  it('un motivo desconocido no muestra el código interno', async () => {
    api(() => Response.json({ ...preview, total: 2, byType: {}, categories: [], simplified: [], skipped: [
      { index: 1, name: 'A', reason: 'codigoRaro:xyz' }, { index: 2, name: 'B', reason: 'invalid:categoryId' },
    ] }));
    show();
    const dialog = await previewFile();
    expect(await within(dialog).findByText('Pregunta 1 «A»: no se puede importar.')).toBeInTheDocument();
    expect(within(dialog).getByText('Pregunta 2 «B»: no se puede importar.')).toBeInTheDocument();
    expect(dialog.textContent).not.toMatch(/codigoRaro|xyz|categoryId/);
  });

  it('cada motivo de omisión conocido tiene su mensaje', async () => {
    const reasons = ['empty', 'unsupportedType:calculated', 'invalid:name', 'invalid:textMd', 'invalid:generalFeedbackMd', 'invalid:defaultPoints', 'invalid:data.options'];
    api(() => Response.json({ ...preview, total: 7, byType: {}, categories: [], simplified: [], skipped: reasons.map((reason, i) => ({ index: i + 1, name: null, reason })) }));
    show();
    const dialog = await previewFile();
    const list = await within(dialog).findByRole('list', { name: 'Se omiten (7)' });
    const lines = within(list).getAllByRole('listitem').map((li) => li.textContent);
    expect(lines).toEqual([
      'Pregunta 1: está vacía.',
      'Pregunta 2: el tipo «calculated» no existe en la plataforma.',
      'Pregunta 3: su nombre no es válido.',
      'Pregunta 4: su enunciado no es válido.',
      'Pregunta 5: su retroalimentación es demasiado larga.',
      'Pregunta 6: su puntaje no es válido.',
      'Pregunta 7: sus respuestas no son válidas.',
    ]);
    expect(lines.join(' ')).not.toMatch(/invalid:|unsupportedType/);
  });

  it('no tiene violaciones de axe con la vista previa', async () => {
    api();
    show();
    const dialog = await previewFile();
    await within(dialog).findByRole('list', { name: 'Por tipo' });
    await expectNoA11yViolations(document.body);
  });
});
