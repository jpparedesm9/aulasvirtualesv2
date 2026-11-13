import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { problem, tree } from './fixtures';
import { DeleteDialog, MoveDialog, type NodeRef } from './leave-dialogs';

interface Call { method: string; url: string; body: unknown }
const calls: Call[] = [];
function mockApi(write: (c: Call) => Response = () => Response.json(tree())) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const call = { method: String(init?.method ?? 'GET'), url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    return call.method === 'GET' ? Response.json(tree()) : write(call);
  });
}
const writes = () => calls.filter((c) => c.method !== 'GET');
const move = (target: NodeRef, onDone = vi.fn()) => ({ onDone, ...render(<MoveDialog courseId="c1" target={target} open onOpenChange={vi.fn()} onDone={onDone} />) });
const remove = (target: NodeRef, onDone = vi.fn()) => ({ onDone, ...render(<DeleteDialog courseId="c1" target={target} open onOpenChange={vi.fn()} onDone={onDone} />) });

describe('MoveDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('mover un hijo con porcentaje pide el reparto nuevo del origen y lo manda', async () => {
    mockApi();
    const { onDone } = move({ type: 'category', id: 'k1' });
    const dialog = await screen.findByRole('dialog', { name: 'Mover «Formativa»' });
    const destination = within(dialog).getByLabelText('Mover a');
    // solo destinos válidos: «Porcentajes», abiertos y sin pasar de dos niveles (no el padre actual ni «Trimestre 2», cerrado y de suma)
    expect(within(destination).getAllByRole('option').map((o) => o.textContent)).toEqual(['Matemática (raíz)']);
    expect(within(dialog).getByText('«Trimestre 1» debe seguir sumando 100 %: reparte de nuevo sus porcentajes.')).toBeInTheDocument();
    const rest = within(dialog).getByLabelText('Sumativa');
    expect(rest).toHaveValue('30');
    expect(within(dialog).getByRole('status')).toHaveTextContent('Los porcentajes suman 30 %: deben sumar 100 %.');
    const submit = within(dialog).getByRole('button', { name: 'Mover' });
    expect(submit).toBeDisabled();
    await userEvent.clear(rest);
    await userEvent.type(rest, '100');
    expect(submit).toBeEnabled();
    await userEvent.click(submit);
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/gradebook/structure/categories/k1/move', body: { parentId: 'root', version: 2, sourceWeights: [{ id: 'k2', weight: 100 }] } });
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('un ítem sin porcentaje se mueve sin pedir nada más (una tarea sin fila, por su id de tarea)', async () => {
    mockApi();
    move({ type: 'item', key: 'a1' });
    const dialog = await screen.findByRole('dialog', { name: 'Mover «Ensayo»' });
    const destination = within(dialog).getByLabelText('Mover a');
    expect(within(destination).getAllByRole('option').map((o) => o.textContent)).toEqual(['Matemática (raíz)', 'Trimestre 1', 'Trimestre 1 › Sumativa']);
    expect(within(dialog).queryByRole('status')).not.toBeInTheDocument();
    await userEvent.selectOptions(destination, 'k2');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Mover' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/gradebook/structure/items/a1/move', body: { categoryId: 'k2' } });
  });

  it('un 422 del servidor con la suma se muestra', async () => {
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'weights', reason: 'weights_must_sum_100', sum: 30 }] }));
    move({ type: 'category', id: 'k1' });
    const dialog = await screen.findByRole('dialog', { name: 'Mover «Formativa»' });
    const rest = within(dialog).getByLabelText('Sumativa');
    await userEvent.clear(rest);
    await userEvent.type(rest, '100');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Mover' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Los porcentajes suman 30 %: deben sumar 100 %.');
  });

  it('no tiene violaciones de axe', async () => {
    mockApi();
    move({ type: 'category', id: 'k1' });
    await screen.findByRole('dialog', { name: 'Mover «Formativa»' });
    await expectNoA11yViolations(document.body);
  });
});

describe('DeleteDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('borrar una categoría con porcentaje manda su versión y el reparto nuevo', async () => {
    mockApi();
    const { onDone } = remove({ type: 'category', id: 'k2' });
    const dialog = await screen.findByRole('dialog', { name: 'Eliminar «Sumativa»' });
    const rest = within(dialog).getByLabelText('Formativa');
    await userEvent.clear(rest);
    await userEvent.type(rest, '100');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'DELETE', url: '/bff/tenant/courses/c1/gradebook/structure/categories/k2', body: { version: 3, weights: [{ id: 'k1', weight: 100 }] } });
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('borrar un ítem manual avisa de que se van sus notas', async () => {
    mockApi();
    remove({ type: 'item', key: 'm1' });
    const dialog = await screen.findByRole('dialog', { name: 'Eliminar «Examen»' });
    expect(within(dialog).getByText(/Se borran sus notas/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'DELETE', url: '/bff/tenant/courses/c1/gradebook/structure/items/m1', body: {} });
  });

  it('una categoría con notas o fotos de cierre no se borra: se explica', async () => {
    mockApi(() => problem(409, { code: 'GRADEBOOK_CATEGORY_IN_USE' }));
    remove({ type: 'category', id: 'k1' });
    const dialog = await screen.findByRole('dialog', { name: 'Eliminar «Formativa»' });
    const rest = within(dialog).getByLabelText('Sumativa');
    await userEvent.clear(rest);
    await userEvent.type(rest, '100');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Tiene notas o la foto de un cierre: no se puede borrar.');
  });

  it('no tiene violaciones de axe', async () => {
    mockApi();
    remove({ type: 'category', id: 'k2' });
    await screen.findByRole('dialog', { name: 'Eliminar «Sumativa»' });
    await expectNoA11yViolations(document.body);
  });
});
