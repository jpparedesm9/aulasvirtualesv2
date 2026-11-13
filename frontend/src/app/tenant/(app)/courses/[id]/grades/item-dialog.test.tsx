import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { problem, tree } from './fixtures';
import { ItemDialog } from './item-dialog';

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
const show = (mode: { create: string } | { edit: string }, onDone = vi.fn()) => ({ onDone, ...render(<ItemDialog courseId="c1" mode={mode} open onOpenChange={vi.fn()} onDone={onDone} />) });

describe('ItemDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('crea un ítem manual con el máximo en decimales del idioma; bajo «Porcentajes» entra sin porcentaje', async () => {
    mockApi();
    const { onDone } = show({ create: 'b1' });
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo ítem en «Trimestre 1»' });
    expect(within(dialog).getByText(/Entra con 0 % \(sin porcentaje\)/)).toBeInTheDocument();
    expect(within(dialog).getByText(/Nace oculto para los estudiantes/)).toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText('Nombre'), 'Lección oral');
    await userEvent.type(within(dialog).getByLabelText('Puntos máximos'), '12,5');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'POST', url: '/bff/tenant/courses/c1/gradebook/structure/items', body: { categoryId: 'b1', source: 'MANUAL', name: 'Lección oral', maxPoints: 12.5 } });
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('crea un ítem cualitativo con una etiqueta por línea', async () => {
    mockApi();
    show({ create: 'k1' });
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo ítem en «Formativa»' });
    await userEvent.click(within(dialog).getByRole('radio', { name: /Cualitativo/ }));
    expect(within(dialog).queryByLabelText('Puntos máximos')).not.toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText('Nombre'), 'Comportamiento');
    await userEvent.type(within(dialog).getByLabelText('Etiquetas'), 'A{Enter}B{Enter} {Enter}C');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ categoryId: 'k1', source: 'QUALITATIVE', name: 'Comportamiento', labels: ['A', 'B', 'C'] });
  });

  it('valida el máximo y las etiquetas antes de mandar', async () => {
    mockApi();
    show({ create: 'k1' });
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo ítem en «Formativa»' });
    await userEvent.type(within(dialog).getByLabelText('Nombre'), 'Examen 2');
    await userEvent.type(within(dialog).getByLabelText('Puntos máximos'), '1500');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(within(dialog).getByLabelText('Puntos máximos')).toHaveAccessibleDescription(/Entre 0,01 y 1000, con hasta 2 decimales/);
    await userEvent.click(within(dialog).getByRole('radio', { name: /Cualitativo/ }));
    await userEvent.type(within(dialog).getByLabelText('Etiquetas'), 'Solo una');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(within(dialog).getByLabelText('Etiquetas')).toHaveAccessibleDescription(/Entre 2 y 10 etiquetas/);
    expect(writes()).toHaveLength(0);
  });

  it('edita un ítem y muestra cada 422 en su campo', async () => {
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'maxPoints', reason: 'below_existing_grades' }] }));
    show({ edit: 'm1' });
    const dialog = await screen.findByRole('dialog', { name: 'Editar «Examen»' });
    expect(within(dialog).queryByRole('radio')).not.toBeInTheDocument();
    const max = within(dialog).getByLabelText('Puntos máximos');
    expect(max).toHaveValue('10');
    await userEvent.clear(max);
    await userEvent.type(max, '5');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/gradebook/structure/items/m1', body: { name: 'Examen', maxPoints: 5 } });
    await waitFor(() => expect(max).toHaveAccessibleDescription(/Hay notas por encima de ese máximo/));
  });

  it('una etiqueta en uso no se puede quitar (422 en el campo)', async () => {
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'labels', reason: 'label_in_use' }] }));
    show({ edit: 'q1' });
    const dialog = await screen.findByRole('dialog', { name: 'Editar «Actitud»' });
    const labels = within(dialog).getByLabelText('Etiquetas');
    expect(labels).toHaveValue('A\nB\nC');
    await userEvent.clear(labels);
    await userEvent.type(labels, 'A{Enter}B');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(labels).toHaveAccessibleDescription(/Alguna etiqueta que quitas ya está puesta/));
  });

  it('no tiene violaciones de axe', async () => {
    mockApi();
    show({ create: 'b1' });
    await screen.findByRole('dialog', { name: 'Nuevo ítem en «Trimestre 1»' });
    await expectNoA11yViolations(document.body);
  });
});
