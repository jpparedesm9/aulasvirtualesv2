import type { ImportResult } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { problem } from './fixtures';
import { GradebookImportDialog } from './import-dialog';

const preview: ImportResult = {
  applied: false,
  warnings: [{ position: 4, column: 'Total', reason: 'total_column' }],
  rows: [
    { line: 2, person: 'ana', userId: 'u1', name: 'Ana Pérez', outcome: 'CHANGES', problems: [], cells: [{ itemId: 'm1', column: 'Examen', value: '8.50', outcome: 'CHANGE', problem: null }] },
    { line: 3, person: 'zoe', userId: null, name: null, outcome: 'ERROR', problems: ['person_not_found'], cells: [{ itemId: 'm1', column: 'Examen', value: '9.00', outcome: 'SKIPPED', problem: null }] },
    { line: 5, person: null, userId: null, name: null, outcome: 'ERROR', problems: ['parse_error'], cells: [] },
    { line: 4, person: 'beto', userId: 'u2', name: 'Beto Ríos', outcome: 'ERROR', problems: [], cells: [{ itemId: 'm1', column: 'Examen', value: '12', outcome: 'ERROR', problem: 'above_max' }] },
  ],
  summary: { rows: 3, errorRows: 2, changedRows: 1, changedCells: 1 },
};

const calls: Array<{ url: string; type: string | null; body: unknown }> = [];
function mockApi(previewRes: () => Response = () => Response.json(preview)) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push({ url, type: new Headers(init?.headers).get('content-type'), body: init?.body });
    if (url.endsWith('/import/preview')) return previewRes();
    if (url.endsWith('/import')) return Response.json({ ...preview, applied: true });
    return Response.json({});
  });
}

const file = () => new File(['usuario;Examen\nana;8,5\n'], 'notas.csv', { type: 'text/csv' });
const show = (onDone = vi.fn()) => ({ onDone, ...render(<GradebookImportDialog courseId="c1" open onOpenChange={vi.fn()} onDone={onDone} />) });

describe('GradebookImportDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('la vista previa muestra los errores de cada fila antes de aplicar', async () => {
    mockApi();
    show();
    const dialog = await screen.findByRole('dialog', { name: 'Importar notas' });
    expect(within(dialog).getByRole('button', { name: 'Importar' })).toBeDisabled();
    await userEvent.upload(within(dialog).getByLabelText('Archivo CSV'), file());
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vista previa' }));
    const table = await within(dialog).findByRole('table', { name: 'Filas del archivo' });
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/import/preview', type: 'text/csv' });
    expect(within(dialog).getByText('3 filas · 2 con errores · 1 con cambios (1 notas)')).toBeInTheDocument();
    expect(within(dialog).getByText('Columna 4 «Total»: es un total calculado; no se importa.')).toBeInTheDocument();
    const rows = within(table).getAllByRole('row');
    expect(rows[2]).toHaveTextContent('zoe');
    expect(rows[2]).toHaveTextContent('No es estudiante del curso o no la ves.');
    expect(rows[3]).toHaveTextContent('La fila no se pudo leer (unas comillas sin cerrar).');
    expect(rows[4]).toHaveTextContent('Examen: «12» supera el máximo.');
    // nada se aplicó todavía
    expect(calls.some((c) => c.url.endsWith('/gradebook/import'))).toBe(false);
  });

  it('aplica las filas válidas y avisa a la cuadrícula', async () => {
    mockApi();
    const { onDone } = show();
    const dialog = await screen.findByRole('dialog');
    await userEvent.upload(within(dialog).getByLabelText('Archivo CSV'), file());
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vista previa' }));
    await within(dialog).findByRole('table');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Importar' }));
    await waitFor(() => expect(onDone).toHaveBeenCalled());
    expect(calls.at(-1)).toMatchObject({ url: '/bff/tenant/courses/c1/gradebook/import', type: 'text/csv' });
  });

  it('un archivo ilegible muestra el motivo', async () => {
    mockApi(() => problem(422, { code: 'IMPORT_FILE_INVALID', reason: 'no-person-column' }));
    show();
    const dialog = await screen.findByRole('dialog');
    await userEvent.upload(within(dialog).getByLabelText('Archivo CSV'), file());
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vista previa' }));
    expect(await within(dialog).findByText('Falta una columna «usuario» o «correo».')).toBeInTheDocument();
  });

  it('no tiene violaciones de axe con la vista previa', async () => {
    mockApi();
    show();
    const dialog = await screen.findByRole('dialog');
    await userEvent.upload(within(dialog).getByLabelText('Archivo CSV'), file());
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vista previa' }));
    await within(dialog).findByRole('table');
    await expectNoA11yViolations(document.body);
  });
});
