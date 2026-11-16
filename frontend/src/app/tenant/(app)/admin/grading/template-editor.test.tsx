import type { GradingTemplate, TemplateNode } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { MAX_SIBLINGS, TemplateEditor } from './template-editor';

interface Call { method: string; url: string; body: unknown }
const calls: Call[] = [];
/** Por defecto el servidor devuelve lo guardado y da id a los nodos nuevos. */
const withIds = (nodes: TemplateNode[], n = { i: 0 }): TemplateNode[] => nodes.map((x) => ({ ...x, id: x.id ?? `nuevo-${++n.i}`, children: withIds(x.children, n) }));
function mockApi(write: (c: Call) => Response = (c) => { const b = c.body as GradingTemplate; return Response.json({ ...b, nodes: withIds(b.nodes) }); }) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const call = { method: String(init?.method ?? 'GET'), url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    return call.method === 'GET' ? Response.json(template()) : write(call);
  });
}
const puts = () => calls.filter((c) => c.method === 'PUT');
const problem = (status: number, body: Record<string, unknown>) => new Response(JSON.stringify({ status, ...body }), { status, headers: { 'content-type': 'application/problem+json' } });

const node = (over: Partial<TemplateNode> & Pick<TemplateNode, 'name'>): TemplateNode =>
  ({ id: null, kind: 'CATEGORY', method: 'SUM', weight: 0, startsOn: null, endsOn: null, children: [], ...over });
const template = (over: Partial<GradingTemplate> = {}): GradingTemplate => ({
  editable: true,
  nodes: [
    node({ id: 't1', kind: 'BLOCK', name: 'Trimestre 1', method: 'PERCENT', weight: 50, startsOn: '2026-01-01', endsOn: '2026-06-30', children: [
      node({ id: 'f1', name: 'Formativa', weight: 70 }), node({ id: 's1', name: 'Sumativa', weight: 30 }),
    ] }),
    node({ id: 't2', kind: 'BLOCK', name: 'Trimestre 2', weight: 50, startsOn: '2026-07-01', endsOn: '2026-12-31' }),
  ],
  ...over,
});
const show = (initial: GradingTemplate = template()) => render(<TemplateEditor initial={initial} />);
const group = (name: string) => screen.getByRole('group', { name });
const t1 = () => group('Bloque de evaluación: Trimestre 1');
const t2 = () => group('Bloque de evaluación: Trimestre 2');
const field = (scope: HTMLElement, label: string) => within(scope).getAllByLabelText(label)[0]!;
const setField = async (scope: HTMLElement, label: string, value: string) => {
  const input = field(scope, label);
  await userEvent.clear(input);
  if (value) await userEvent.type(input, value);
};
const save = () => userEvent.click(screen.getByRole('button', { name: 'Guardar la plantilla' }));

describe('TemplateEditor', () => {
  afterEach(() => vi.restoreAllMocks());

  it('muestra cada bloque con su identificador estable, sus fechas y sus categorías', async () => {
    mockApi();
    const { container } = show();
    expect(t1()).toHaveTextContent('Identificador t1');
    expect(t2()).toHaveTextContent('Identificador t2');
    expect(field(t1(), 'Desde')).toHaveValue('2026-01-01');
    expect(group('Categoría: Formativa')).toHaveTextContent('Identificador f1');
    expect(screen.getByRole('switch', { name: 'Los docentes pueden cambiar la estructura de la plantilla' })).toBeChecked();
    await expectNoA11yViolations(container);
  });

  it('suma en vivo de cada nivel: con ≠ 100 avisa y no se manda; con 100 manda los ids, pesos y fechas', async () => {
    mockApi();
    show();
    expect(screen.getAllByText('Los porcentajes suman 100 %')).toHaveLength(2);
    await setField(t2(), 'Porcentaje', '40');
    expect(screen.getByText('Los porcentajes suman 90 %: deben sumar 100 %.')).toBeInTheDocument();
    await save();
    expect(screen.getByText('Revisa los datos marcados.')).toBeInTheDocument();
    expect(puts()).toHaveLength(0);

    await setField(t1(), 'Porcentaje', '60');
    expect(screen.getAllByText('Los porcentajes suman 100 %')).toHaveLength(2);
    await save();
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]).toEqual({ method: 'PUT', url: '/bff/tenant/grading/template', body: { editable: true, nodes: [
      { id: 't1', kind: 'BLOCK', name: 'Trimestre 1', method: 'PERCENT', weight: 60, startsOn: '2026-01-01', endsOn: '2026-06-30', children: [
        { id: 'f1', kind: 'CATEGORY', name: 'Formativa', method: 'SUM', weight: 70, startsOn: null, endsOn: null, children: [] },
        { id: 's1', kind: 'CATEGORY', name: 'Sumativa', method: 'SUM', weight: 30, startsOn: null, endsOn: null, children: [] },
      ] },
      { id: 't2', kind: 'BLOCK', name: 'Trimestre 2', method: 'SUM', weight: 40, startsOn: '2026-07-01', endsOn: '2026-12-31', children: [] },
    ] } });
    expect(await screen.findByText('Plantilla guardada.')).toBeInTheDocument();
  });

  it('las categorías de un bloque con porcentajes también suman 100', async () => {
    mockApi();
    show();
    await setField(group('Categoría: Sumativa'), 'Porcentaje', '20');
    expect(within(t1()).getByText('Los porcentajes suman 90 %: deben sumar 100 %.')).toBeInTheDocument();
    await save();
    expect(puts()).toHaveLength(0);
  });

  it('un bloque nuevo recibe su identificador al guardar', async () => {
    mockApi();
    show(template({ nodes: [] }));
    expect(screen.getByText('Sin plantilla: cada curso empieza sumando los puntos de sus tareas.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Añadir bloque' }));
    const fresh = group('Bloque de evaluación: sin nombre (n.º 1)');
    expect(fresh).toHaveTextContent('Nuevo: el identificador se asigna al guardar.');
    await setField(fresh, 'Nombre', 'Trimestre 1');
    await setField(t1(), 'Porcentaje', '100');
    await save();
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]?.body).toMatchObject({ nodes: [{ id: null, kind: 'BLOCK', name: 'Trimestre 1', weight: 100 }] });
    await waitFor(() => expect(t1()).toHaveTextContent('Identificador nuevo-1'));
  });

  it('los bloques hermanos no se cruzan en fechas (en el navegador y el 422 overlaps_block del servidor)', async () => {
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'nodes[1].startsOn', reason: 'overlaps_block' }] }));
    show();
    await setField(t2(), 'Desde', '2026-06-15');
    await save();
    const overlap = 'Las fechas se cruzan con las de otro bloque: cada tarea debe caer en un solo bloque.';
    expect(field(t2(), 'Desde')).toHaveAccessibleDescription(overlap);
    expect(puts()).toHaveLength(0);
    // válido aquí, pero el servidor responde con el solape (otra pestaña cambió las fechas): el error va a su campo
    await setField(t2(), 'Desde', '2026-07-01');
    await save();
    await waitFor(() => expect(field(t2(), 'Desde')).toHaveAccessibleDescription(overlap));
    expect(puts()).toHaveLength(1);
  });

  it('una suma de puntos no puede tener categorías y el nombre es obligatorio', async () => {
    mockApi();
    show();
    await userEvent.selectOptions(field(t1(), 'Método'), 'SUM');
    await setField(t2(), 'Nombre', '');
    await save();
    expect(t1()).toHaveTextContent('Una suma de puntos solo puede tener ítems: mueve o borra antes sus categorías.');
    expect(field(group('Bloque de evaluación: sin nombre (n.º 2)'), 'Nombre')).toHaveAccessibleDescription('Escribe un nombre de hasta 100 caracteres.');
    expect(puts()).toHaveLength(0);
  });

  it('un nodo con porcentajes necesita categorías (en el navegador y el 422 percent_without_children del servidor)', async () => {
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'nodes[1].children', reason: 'percent_without_children' }] }));
    show();
    await userEvent.selectOptions(field(t2(), 'Método'), 'PERCENT');
    await save();
    const rule = 'Con porcentajes hace falta al menos una categoría dentro (si no, sus tareas quedarían al 0 %): añade una o usa la suma de puntos.';
    expect(t2()).toHaveTextContent(rule);
    expect(screen.getByText('Revisa los datos marcados.')).toBeInTheDocument();
    expect(puts()).toHaveLength(0);
    // válido aquí, pero el servidor lo rechaza igual (otra pestaña): el motivo se muestra bajo su nodo
    await userEvent.selectOptions(field(t2(), 'Método'), 'SUM');
    await save();
    await waitFor(() => expect(t2()).toHaveTextContent(rule));
    expect(puts()).toHaveLength(1);
  });

  it('estructura fija: manda editable false', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('switch', { name: 'Los docentes pueden cambiar la estructura de la plantilla' }));
    await save();
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]?.body).toMatchObject({ editable: false });
  });

  it('quitar un bloque y añadir una categoría dentro de otro', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar Trimestre 2' }));
    expect(screen.queryByRole('group', { name: 'Bloque de evaluación: Trimestre 2' })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Añadir categoría en Trimestre 1' }));
    expect(within(t1()).getByRole('group', { name: 'Categoría: sin nombre (n.º 1.3)' })).toBeInTheDocument();
  });

  it('varios sin nombre tienen nombres accesibles distintos (nada de «Quitar sin nombre» repetido)', async () => {
    mockApi();
    show(template({ nodes: [] }));
    await userEvent.click(screen.getByRole('button', { name: 'Añadir bloque' }));
    await userEvent.click(screen.getByRole('button', { name: 'Añadir categoría' }));
    expect(screen.getByRole('button', { name: 'Quitar sin nombre (n.º 1)' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Quitar sin nombre (n.º 2)' })).toBeInTheDocument();
    const names = screen.getAllByRole('button', { name: /^Quitar/ }).map((b) => b.getAttribute('aria-label') ?? b.textContent);
    expect(new Set(names).size).toBe(names.length);
  });

  it('como mucho 20 por nivel: los botones de añadir se deshabilitan con un aviso, y un 422 too_many tiene texto', async () => {
    const twenty = Array.from({ length: MAX_SIBLINGS }, (_, i) => node({ id: `c${i}`, name: `C${i + 1}`, weight: 5 }));
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'nodes', reason: 'too_many' }] }));
    show(template({ nodes: twenty }));
    expect(screen.getByRole('button', { name: 'Añadir bloque' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Añadir categoría' })).toBeDisabled();
    expect(screen.getByText('Como mucho 20 en cada nivel.')).toBeInTheDocument();
    await save();
    expect(await screen.findByText('Como mucho 20 en cada nivel: quita alguno.')).toBeInTheDocument();
  });

  it('más de 20 en un nivel (llegados así del servidor) no se manda', async () => {
    const many = Array.from({ length: MAX_SIBLINGS + 1 }, (_, i) => node({ id: `c${i}`, name: `C${i + 1}`, weight: i === 0 ? 100 : 0 }));
    mockApi();
    show(template({ nodes: many }));
    await save();
    expect(await screen.findByText('Como mucho 20 en cada nivel: quita alguno.')).toBeInTheDocument();
    expect(puts()).toHaveLength(0);
  });
});
