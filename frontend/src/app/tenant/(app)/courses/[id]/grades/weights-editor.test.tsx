import type { StructureView } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { problem, tree } from './fixtures';
import { WeightsEditor } from './weights-editor';

interface Call { method: string; url: string; body: unknown }
const calls: Call[] = [];
function mockApi(view: StructureView = tree(), write: (c: Call) => Response = () => Response.json(view)) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const call = { method: String(init?.method ?? 'GET'), url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    return call.method === 'GET' ? Response.json(view) : write(call);
  });
}
const show = (parentId = 'b1', onDone = vi.fn()) => ({ onDone, ...render(<WeightsEditor courseId="c1" parentId={parentId} open onOpenChange={vi.fn()} onDone={onDone} />) });
const writes = () => calls.filter((c) => c.method !== 'GET');

describe('WeightsEditor', () => {
  afterEach(() => vi.restoreAllMocks());

  it('la suma en vivo impide guardar si no es exactamente 100,00', async () => {
    mockApi();
    show();
    const dialog = await screen.findByRole('dialog', { name: 'Porcentajes de «Trimestre 1»' });
    const formativa = within(dialog).getByLabelText('Formativa');
    expect(formativa).toHaveValue('70');
    expect(within(dialog).getByLabelText('Sumativa')).toHaveValue('30');
    // los cualitativos no reparten porcentaje
    expect(within(dialog).queryByLabelText('Actitud')).not.toBeInTheDocument();
    expect(within(dialog).getByRole('status')).toHaveTextContent('Los porcentajes suman 100 %');
    const save = within(dialog).getByRole('button', { name: 'Guardar porcentajes' });
    expect(save).toBeEnabled();

    await userEvent.clear(formativa);
    await userEvent.type(formativa, '60');
    expect(within(dialog).getByRole('status')).toHaveTextContent('Los porcentajes suman 90 %: deben sumar 100 %.');
    expect(save).toBeDisabled();
    await userEvent.click(save);
    expect(writes()).toHaveLength(0);
  });

  it('acepta la coma decimal con hasta 2 decimales y manda el reparto exacto', async () => {
    mockApi();
    const { onDone } = show();
    const dialog = await screen.findByRole('dialog', { name: 'Porcentajes de «Trimestre 1»' });
    const formativa = within(dialog).getByLabelText('Formativa');
    const sumativa = within(dialog).getByLabelText('Sumativa');
    await userEvent.clear(formativa);
    await userEvent.type(formativa, '66,667');
    expect(within(dialog).getByText('Usa como mucho 2 decimales.')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Guardar porcentajes' })).toBeDisabled();
    await userEvent.clear(formativa);
    await userEvent.type(formativa, '66,67');
    await userEvent.clear(sumativa);
    await userEvent.type(sumativa, '33.33');
    expect(within(dialog).getByRole('status')).toHaveTextContent('Los porcentajes suman 100 %');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar porcentajes' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/gradebook/structure/weights', body: { parentId: 'b1', weights: [{ id: 'k1', weight: 66.67 }, { id: 'k2', weight: 33.33 }] } });
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('las tareas al 0 % salen «sin porcentaje» y no se mandan', async () => {
    mockApi();
    show('root');
    const dialog = await screen.findByRole('dialog', { name: 'Porcentajes de «Matemática»' });
    const task = within(dialog).getByLabelText('Proyecto final');
    expect(task).toHaveValue('0');
    expect(within(dialog).getByText('Tarea · sin porcentaje')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar porcentajes' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ parentId: 'root', weights: [{ id: 'b1', weight: 60 }, { id: 'b2', weight: 40 }] });
  });

  it('una tarea con fila y porcentaje puede volver a 0: se manda con 0', async () => {
    const view = tree();
    view.root.items = [{ ...view.root.items[0]!, id: 'r3', virtual: false, weight: 30, unweighted: false }];
    view.root.categories[0]!.weight = 40;
    view.root.categories[1]!.weight = 30;
    mockApi(view);
    show('root');
    const dialog = await screen.findByRole('dialog', { name: 'Porcentajes de «Matemática»' });
    const task = within(dialog).getByLabelText('Proyecto final');
    expect(task).toHaveValue('30');
    await userEvent.clear(task);
    await userEvent.type(task, '0');
    // no se presenta como «sin porcentaje» (no se omite): solo «Tarea»
    expect(task).toHaveAccessibleDescription('Tarea');
    const t1 = within(dialog).getByLabelText('Trimestre 1');
    await userEvent.clear(t1);
    await userEvent.type(t1, '70');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar porcentajes' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ parentId: 'root', weights: [{ id: 'b1', weight: 70 }, { id: 'b2', weight: 30 }, { id: 'r3', weight: 0 }] });
  });

  it('con una plantilla fija los porcentajes de sus bloques no se pueden cambiar', async () => {
    mockApi(tree({ locked: true }));
    show('root');
    const dialog = await screen.findByRole('dialog', { name: 'Porcentajes de «Matemática»' });
    expect(within(dialog).getByLabelText('Trimestre 1')).toBeDisabled();
    expect(within(dialog).getByText('Fijado por la plantilla de la institución.')).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Trimestre 2')).toBeEnabled();
  });

  it('muestra el 422 del servidor con la suma', async () => {
    mockApi(tree(), () => problem(422, { code: 'VALIDATION', errors: [{ field: 'weights', reason: 'weights_must_sum_100', sum: 95 }] }));
    show();
    const dialog = await screen.findByRole('dialog', { name: 'Porcentajes de «Trimestre 1»' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar porcentajes' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Los porcentajes suman 95 %: deben sumar 100 %.');
  });

  it('no tiene violaciones de axe', async () => {
    mockApi();
    show();
    await screen.findByRole('dialog', { name: 'Porcentajes de «Trimestre 1»' });
    await expectNoA11yViolations(document.body);
  });
});
