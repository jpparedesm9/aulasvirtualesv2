import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { structure } from './fixtures';
import { CloseBlockDialog } from './close-block-dialog';

const calls: Array<{ url: string; method: string; body: unknown }> = [];
function mockApi(preview: unknown) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push({ url, method: String(init?.method ?? 'GET'), body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (url.endsWith('/close-preview')) return Response.json(preview);
    if (url.endsWith('/structure')) return Response.json(structure);
    return Response.json({ categoryId: 'root', status: 'CLOSED', version: 8, snapshots: 2, missedCells: 1, pinnedTasks: 0 });
  });
}
const clean = { categoryId: 'root', students: 2, zeroCells: [{ userId: 'u2', name: 'Beto Ríos', ref: 'm1', item: 'Examen' }], ungraded: [], weights: [], unweighted: [] };

describe('CloseBlockDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('cierra las notas del curso con la versión de la raíz', async () => {
    mockApi(clean);
    const onDone = vi.fn();
    render(<CloseBlockDialog courseId="c1" category={null} mode="close" open onOpenChange={vi.fn()} onDone={onDone} />);
    const dialog = await screen.findByRole('dialog', { name: 'Cerrar las notas del curso' });
    expect(await within(dialog).findByRole('list', { name: 'Contarán 0 al cerrar' })).toHaveTextContent('Beto Ríos — Examen');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar notas del curso' }));
    await waitFor(() => expect(calls.find((c) => c.url.endsWith('/gradebook/close'))?.body).toEqual({ version: 7 }));
    expect(calls.some((c) => c.url.endsWith('/gradebook/close-preview'))).toBe(true);
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('los porcentajes incompletos de la vista previa impiden cerrar', async () => {
    mockApi({ ...clean, zeroCells: [], weights: [{ categoryId: 'b1', name: 'Trimestre 1', sum: 90 }] });
    render(<CloseBlockDialog courseId="c1" category={null} mode="close" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByRole('list', { name: 'Porcentajes que no suman 100 %' })).toHaveTextContent('Trimestre 1: 90 %');
    expect(within(dialog).getByRole('button', { name: 'Cerrar notas del curso' })).toBeDisabled();
  });

  it('no tiene violaciones de axe (cerrar y reabrir)', async () => {
    mockApi(clean);
    const { unmount } = render(<CloseBlockDialog courseId="c1" category={null} mode="close" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    await screen.findByRole('list', { name: 'Contarán 0 al cerrar' });
    await expectNoA11yViolations(document.body);
    unmount();
    render(<CloseBlockDialog courseId="c1" category={null} mode="reopen" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    await screen.findByRole('dialog', { name: 'Reabrir las notas del curso' });
    await expectNoA11yViolations(document.body);
  });
});
