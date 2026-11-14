import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { problem, structure } from './fixtures';
import { CloseBlockDialog } from './close-block-dialog';

const calls: Array<{ url: string; method: string; body: unknown }> = [];
type Custom = (url: string, method: string) => Response | undefined;
function mockApi(preview: unknown, custom: Custom = () => undefined) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = String(init?.method ?? 'GET');
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    const res = custom(url, method);
    if (res) return res;
    if (url.endsWith('/close-preview')) return Response.json(preview);
    if (url.endsWith('/structure')) return Response.json(structure);
    return Response.json({ categoryId: 'root', status: 'CLOSED', version: 8, snapshots: 2, missedCells: 1, pinnedTasks: 0 });
  });
}
const clean = { categoryId: 'root', students: 2, zeroCells: [{ userId: 'u2', name: 'Beto Ríos', ref: 'm1', item: 'Examen' }], ungraded: [], weights: [], unweighted: [], open: [] };
const openQuiz = { activityItemId: 'z1', title: 'Prueba 1', until: '2030-05-20T15:00:00Z' };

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

  it('lista los cuestionarios todavía abiertos con su fecha y no deja cerrar', async () => {
    mockApi({ ...clean, zeroCells: [], open: [openQuiz] });
    render(<CloseBlockDialog courseId="c1" category={null} mode="close" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByRole('list', { name: 'Actividades todavía abiertas' })).toHaveTextContent('Prueba 1 — abierta hasta el 20 de mayo de 2030 a las 15:00');
    expect(within(dialog).getByRole('button', { name: 'Cerrar notas del curso' })).toBeDisabled();
    await expectNoA11yViolations(dialog);
  });

  it('el 409 GRADEBOOK_OPEN_ACTIVITIES muestra la lista `open` del servidor', async () => {
    mockApi(clean, (url, method) => (url.endsWith('/gradebook/close') && method === 'POST'
      ? problem(409, { code: 'GRADEBOOK_OPEN_ACTIVITIES', open: [openQuiz], ungraded: [], weights: [] }) : undefined));
    render(<CloseBlockDialog courseId="c1" category={null} mode="close" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    const dialog = await screen.findByRole('dialog');
    await within(dialog).findByRole('list', { name: 'Contarán 0 al cerrar' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar notas del curso' }));
    expect(await within(dialog).findByText('No se pudo cerrar: resuelve lo siguiente y vuelve a intentarlo.')).toBeInTheDocument();
    expect(within(dialog).getByRole('list', { name: 'Actividades todavía abiertas' })).toHaveTextContent('Prueba 1 — abierta hasta el 20 de mayo de 2030 a las 15:00');
    expect(within(dialog).getByRole('button', { name: 'Cerrar notas del curso' })).toBeDisabled();
  });

  it('un 409 de versión relee la estructura y el reintento va sobre la versión nueva', async () => {
    let reads = 0;
    let closes = 0;
    mockApi(clean, (url, method) => {
      if (url.endsWith('/structure')) { reads += 1; return Response.json(reads === 1 ? structure : { root: { ...structure.root, version: 11 } }); }
      if (url.endsWith('/gradebook/close') && method === 'POST') { closes += 1; return closes === 1 ? problem(409, { code: 'GRADEBOOK_CONFLICT' }) : undefined; }
      return undefined;
    });
    const onDone = vi.fn();
    render(<CloseBlockDialog courseId="c1" category={null} mode="close" open onOpenChange={vi.fn()} onDone={onDone} />);
    const dialog = await screen.findByRole('dialog');
    await within(dialog).findByRole('list', { name: 'Contarán 0 al cerrar' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar notas del curso' }));
    expect(await within(dialog).findByText(/Las notas del curso cambiaron mientras tanto/)).toBeInTheDocument();
    await waitFor(() => expect(reads).toBe(2));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar notas del curso' }));
    await waitFor(() => expect(calls.filter((c) => c.url.endsWith('/gradebook/close')).map((c) => c.body)).toEqual([{ version: 7 }, { version: 11 }]));
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('reabrir un bloque tras un 409 usa un mensaje del bloque y la versión nueva', async () => {
    let reads = 0;
    let reopens = 0;
    mockApi(clean, (url, method) => {
      if (url.endsWith('/structure')) { reads += 1; return Response.json(reads === 1 ? structure : { root: { ...structure.root, categories: [structure.root.categories[0], { ...structure.root.categories[1], version: 12 }] } }); }
      if (url.endsWith('/blocks/b2/reopen') && method === 'POST') { reopens += 1; return reopens === 1 ? problem(409, { code: 'GRADEBOOK_CONFLICT' }) : undefined; }
      return undefined;
    });
    const b2 = { id: 'b2', parentId: 'root', depth: 1, kind: 'BLOCK' as const, name: 'Trimestre 2', method: 'SUM' as const, weight: 50, weightsSum: null, status: 'CLOSED' as const };
    render(<CloseBlockDialog courseId="c1" category={b2} mode="reopen" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    const dialog = await screen.findByRole('dialog', { name: 'Reabrir «Trimestre 2»' });
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Corrección');
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Reabrir' })).toBeEnabled());
    await userEvent.click(within(dialog).getByRole('button', { name: 'Reabrir' }));
    expect(await within(dialog).findByText(/«Trimestre 2» cambió mientras tanto/)).toBeInTheDocument();
    await waitFor(() => expect(reads).toBe(2));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Reabrir' }));
    await waitFor(() => expect(calls.filter((c) => c.url.endsWith('/blocks/b2/reopen')).map((c) => c.body)).toEqual([{ reason: 'Corrección', version: 5 }, { reason: 'Corrección', version: 12 }]));
  });

  it('sin la versión (la estructura no se pudo leer) no deja cerrar ni reabrir', async () => {
    mockApi(clean, (url) => (url.endsWith('/structure') ? problem(500, { code: 'INTERNAL_ERROR' }) : undefined));
    const { unmount } = render(<CloseBlockDialog courseId="c1" category={null} mode="close" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    const dialog = await screen.findByRole('dialog');
    await within(dialog).findByRole('list', { name: 'Contarán 0 al cerrar' });
    expect(await within(dialog).findByText('No se pudo completar. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Cerrar notas del curso' })).toBeDisabled();
    unmount();
    render(<CloseBlockDialog courseId="c1" category={null} mode="reopen" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    const again = await screen.findByRole('dialog');
    await within(again).findByText('No se pudo completar. Inténtalo de nuevo.');
    expect(within(again).getByRole('button', { name: 'Reabrir' })).toBeDisabled();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('reabrir muestra «demasiado largo» si el servidor lo dice', async () => {
    mockApi(clean, (url) => (url.endsWith('/gradebook/reopen') ? problem(422, { code: 'VALIDATION', errors: [{ field: 'reason', reason: 'too_long' }] }) : undefined));
    render(<CloseBlockDialog courseId="c1" category={null} mode="reopen" open onOpenChange={vi.fn()} onDone={vi.fn()} />);
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'x');
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Reabrir' })).toBeEnabled());
    await userEvent.click(within(dialog).getByRole('button', { name: 'Reabrir' }));
    expect(await within(dialog).findByText('El motivo admite hasta 500 caracteres.')).toBeInTheDocument();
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
