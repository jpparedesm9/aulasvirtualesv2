import type { StructureView } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { CategoryDialog } from './category-dialog';
import { problem, tree } from './fixtures';

interface Call { method: string; url: string; body: unknown }
const calls: Call[] = [];
let current: StructureView;
function mockApi(write: (c: Call, n: number) => Response = () => Response.json(current)) {
  calls.length = 0;
  current = tree();
  let n = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const call = { method: String(init?.method ?? 'GET'), url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    if (call.method === 'GET') return Response.json(current);
    n += 1;
    return write(call, n);
  });
}
const writes = () => calls.filter((c) => c.method !== 'GET');
const show = (mode: { create: string } | { edit: string }, onDone = vi.fn()) => ({ onDone, ...render(<CategoryDialog courseId="c1" mode={mode} open onOpenChange={vi.fn()} onDone={onDone} />) });

describe('CategoryDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('crea un bloque con fechas bajo la raíz; bajo «Porcentajes» entra sin porcentaje', async () => {
    mockApi();
    const { onDone } = show({ create: 'root' });
    const dialog = await screen.findByRole('dialog', { name: 'Nueva categoría en «Matemática»' });
    expect(within(dialog).getByText(/Entra con 0 % \(sin porcentaje\)/)).toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText('Nombre'), 'Trimestre 3');
    await userEvent.click(within(dialog).getByRole('radio', { name: /Bloque de evaluación/ }));
    await userEvent.selectOptions(within(dialog).getByLabelText('Cómo se calcula'), 'PERCENT');
    fireEvent.change(within(dialog).getByLabelText('Desde'), { target: { value: '2026-07-01' } });
    fireEvent.change(within(dialog).getByLabelText('Hasta'), { target: { value: '2026-09-30' } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({
      method: 'POST', url: '/bff/tenant/courses/c1/gradebook/structure/categories',
      body: { parentId: 'root', kind: 'BLOCK', name: 'Trimestre 3', method: 'PERCENT', startsOn: '2026-07-01', endsOn: '2026-09-30' },
    });
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('el 422 overlaps_block se muestra en el campo de la fecha', async () => {
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'startsOn', reason: 'overlaps_block' }] }));
    show({ create: 'root' });
    const dialog = await screen.findByRole('dialog', { name: 'Nueva categoría en «Matemática»' });
    await userEvent.type(within(dialog).getByLabelText('Nombre'), 'Trimestre 3');
    await userEvent.click(within(dialog).getByRole('radio', { name: /Bloque de evaluación/ }));
    fireEvent.change(within(dialog).getByLabelText('Desde'), { target: { value: '2026-03-01' } });
    fireEvent.change(within(dialog).getByLabelText('Hasta'), { target: { value: '2026-05-01' } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    const from = within(dialog).getByLabelText('Desde');
    await waitFor(() => expect(from).toHaveAttribute('aria-invalid', 'true'));
    expect(from).toHaveAccessibleDescription(/Las fechas se cruzan con las de otro bloque/);
  });

  it('el nombre vacío y las fechas al revés se avisan sin llamar al servidor', async () => {
    mockApi();
    show({ create: 'root' });
    const dialog = await screen.findByRole('dialog', { name: 'Nueva categoría en «Matemática»' });
    await userEvent.click(within(dialog).getByRole('radio', { name: /Bloque de evaluación/ }));
    fireEvent.change(within(dialog).getByLabelText('Desde'), { target: { value: '2026-05-01' } });
    fireEvent.change(within(dialog).getByLabelText('Hasta'), { target: { value: '2026-03-01' } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(within(dialog).getByLabelText('Nombre')).toHaveAccessibleDescription('Escribe un nombre de hasta 120 caracteres.');
    expect(within(dialog).getByLabelText('Hasta')).toHaveAccessibleDescription('La fecha final no puede ser anterior a la inicial.');
    expect(writes()).toHaveLength(0);
  });

  it('dentro de un bloque no se elige tipo ni fechas', async () => {
    mockApi();
    show({ create: 'b1' });
    const dialog = await screen.findByRole('dialog', { name: 'Nueva categoría en «Trimestre 1»' });
    expect(within(dialog).queryByRole('radio')).not.toBeInTheDocument();
    expect(within(dialog).queryByLabelText('Desde')).not.toBeInTheDocument();
  });

  it('editar manda la versión; un 409 vuelve a leer y el reintento va sobre la versión vigente', async () => {
    mockApi((_c, n) => {
      if (n === 1) {
        current = tree();
        current.root.categories[0]!.version = 9;      // otra persona la cambió
        return problem(409, { code: 'GRADEBOOK_CONFLICT' });
      }
      return Response.json(current);
    });
    const { onDone } = show({ edit: 'b1' });
    const dialog = await screen.findByRole('dialog', { name: 'Editar «Trimestre 1»' });
    const name = within(dialog).getByLabelText('Nombre');
    expect(name).toHaveValue('Trimestre 1');
    expect(within(dialog).getByLabelText('Desde')).toHaveValue('2026-01-01');
    await userEvent.clear(name);
    await userEvent.type(name, 'Primer trimestre');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(await within(dialog).findByText('«Trimestre 1» cambió mientras tanto: ya se cargó su estado actual. Revísalo y vuelve a intentarlo.')).toBeInTheDocument();
    expect(writes()[0]).toEqual({
      method: 'PUT', url: '/bff/tenant/courses/c1/gradebook/structure/categories/b1',
      body: { name: 'Primer trimestre', method: 'PERCENT', startsOn: '2026-01-01', endsOn: '2026-03-31', version: 4 },
    });
    expect(name).toHaveValue('Primer trimestre');      // lo escrito no se pierde
    await waitFor(() => expect(calls.filter((c) => c.method === 'GET').length).toBeGreaterThanOrEqual(2));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(2));
    expect(writes()[1]!.body).toMatchObject({ name: 'Primer trimestre', version: 9 });
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('pasar a «Porcentajes» una categoría con ítems pide el reparto en la misma petición', async () => {
    mockApi();
    show({ edit: 'k1' });
    const dialog = await screen.findByRole('dialog', { name: 'Editar «Formativa»' });
    await userEvent.selectOptions(within(dialog).getByLabelText('Cómo se calcula'), 'PERCENT');
    const exam = within(dialog).getByLabelText('Examen');
    expect(within(dialog).getByRole('status')).toHaveTextContent('Los porcentajes suman 0 %: deben sumar 100 %.');
    expect(within(dialog).getByRole('button', { name: 'Guardar' })).toBeDisabled();
    await userEvent.clear(exam);
    await userEvent.type(exam, '100');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    // la tarea se queda al 0 % «sin porcentaje»: no se manda
    expect(writes()[0]!.body).toEqual({ name: 'Formativa', method: 'PERCENT', startsOn: null, endsOn: null, version: 2, weights: [{ id: 'm1', weight: 100 }] });
  });

  it('un 422 del método se muestra en su campo', async () => {
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'method', reason: 'sum_has_categories' }] }));
    show({ edit: 'b1' });
    const dialog = await screen.findByRole('dialog', { name: 'Editar «Trimestre 1»' });
    await userEvent.selectOptions(within(dialog).getByLabelText('Cómo se calcula'), 'SUM');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(within(dialog).getByLabelText('Cómo se calcula')).toHaveAccessibleDescription(/Una suma de puntos solo puede tener ítems/));
  });

  it('no tiene violaciones de axe', async () => {
    mockApi();
    show({ edit: 'b1' });
    await screen.findByRole('dialog', { name: 'Editar «Trimestre 1»' });
    await expectNoA11yViolations(document.body);
  });
});
