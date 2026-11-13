import type { GradingScheme } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SchemeForm } from './scheme-form';

interface Call { method: string; url: string; body: unknown }
const calls: Call[] = [];
function mockApi(write: (c: Call) => Response = (c) => Response.json(c.body)) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const call = { method: String(init?.method ?? 'GET'), url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    return call.method === 'GET' ? Response.json(scheme()) : write(call);
  });
}
const puts = () => calls.filter((c) => c.method === 'PUT');
const problem = (status: number, body: Record<string, unknown>) => new Response(JSON.stringify({ status, ...body }), { status, headers: { 'content-type': 'application/problem+json' } });

const scheme = (over: Partial<GradingScheme> = {}): GradingScheme => ({
  scale: 10, passing: 7, courseMayOverride: true, bands: [{ from: 0, to: 6.99, label: 'Bajo' }, { from: 7, to: 10, label: 'Alto' }], ...over,
});
const show = (initial: GradingScheme = scheme()) => render(<SchemeForm initial={initial} />);
const band = (n: number) => screen.getByRole('group', { name: `Rango ${n}` });
const setField = async (scope: HTMLElement, label: string, value: string) => {
  const input = within(scope).getByLabelText(label);
  await userEvent.clear(input);
  if (value) await userEvent.type(input, value);
};
const save = () => userEvent.click(screen.getByRole('button', { name: 'Guardar el esquema' }));

describe('SchemeForm', () => {
  afterEach(() => vi.restoreAllMocks());

  it('muestra el esquema guardado y manda el reemplazo completo', async () => {
    mockApi();
    const { container } = show();
    expect(screen.getByLabelText('Escala')).toHaveValue('10');
    expect(screen.getByLabelText('Nota mínima para aprobar')).toHaveValue('7');
    expect(screen.getByRole('switch', { name: 'Cada curso puede cambiar su escala y su nota mínima' })).toBeChecked();
    expect(within(band(1)).getByLabelText('Hasta')).toHaveValue('6,99');
    expect(within(band(2)).getByLabelText('Etiqueta')).toHaveValue('Alto');
    await expectNoA11yViolations(container);

    await setField(document.body, 'Nota mínima para aprobar', '6,5');
    await userEvent.click(screen.getByRole('switch', { name: 'Cada curso puede cambiar su escala y su nota mínima' }));
    await save();
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]).toEqual({ method: 'PUT', url: '/bff/tenant/grading/scheme', body: {
      scale: 10, passing: 6.5, courseMayOverride: false, bands: [{ from: 0, to: 6.99, label: 'Bajo' }, { from: 7, to: 10, label: 'Alto' }],
    } });
    expect(await screen.findByText('Esquema guardado.')).toBeInTheDocument();
  });

  it('nota mínima vacía = la de la escala; fuera de la escala no se manda', async () => {
    mockApi();
    show(scheme({ bands: [] }));
    const passing = screen.getByLabelText('Nota mínima para aprobar');
    expect(passing).toHaveAccessibleDescription('Vacía: 7,00 (la de la escala de 10).');
    await setField(document.body, 'Nota mínima para aprobar', '11');
    await save();
    expect(passing).toHaveAccessibleDescription(/Mayor que 0 y como mucho 10, con hasta 2 decimales./);
    expect(puts()).toHaveLength(0);
    await setField(document.body, 'Nota mínima para aprobar', '');
    await save();
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]?.body).toMatchObject({ scale: 10, passing: null, bands: [] });
  });

  it('rangos que se solapan: error en el campo y no se manda', async () => {
    mockApi();
    show();
    await setField(band(2), 'Desde', '6');
    await save();
    expect(within(band(2)).getByLabelText('Desde')).toHaveAccessibleDescription('Se solapa con el anterior: este rango debe empezar en 7,00.');
    expect(screen.getByText('Revisa los datos marcados.')).toBeInTheDocument();
    expect(puts()).toHaveLength(0);
  });

  it('rangos con un hueco: error en el campo y no se manda', async () => {
    mockApi();
    show();
    await setField(band(1), 'Hasta', '5');
    await save();
    expect(within(band(2)).getByLabelText('Desde')).toHaveAccessibleDescription('Queda un hueco: este rango debe empezar en 5,01.');
    expect(puts()).toHaveLength(0);
  });

  it('cubren toda la escala: empiezan en 0 y acaban en la escala (también al cambiar de escala)', async () => {
    mockApi();
    show();
    await setField(band(1), 'Desde', '1');
    await userEvent.selectOptions(screen.getByLabelText('Escala'), '100');
    await save();
    expect(within(band(1)).getByLabelText('Desde')).toHaveAccessibleDescription('El primer rango empieza en 0.');
    expect(within(band(2)).getByLabelText('Hasta')).toHaveAccessibleDescription('El último rango acaba en 100.');
    expect(puts()).toHaveLength(0);
  });

  it('añadir un rango lo empieza una centésima después del último y quitarlo vuelve a cuadrar', async () => {
    mockApi();
    show(scheme({ bands: [{ from: 0, to: 10, label: 'Todo' }] }));
    await setField(band(1), 'Hasta', '4,99');
    await userEvent.click(screen.getByRole('button', { name: 'Añadir rango' }));
    expect(within(band(2)).getByLabelText('Desde')).toHaveValue('5');
    expect(within(band(2)).getByLabelText('Hasta')).toHaveValue('10');
    await setField(band(2), 'Etiqueta', 'Alto');
    await save();
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]?.body).toMatchObject({ bands: [{ from: 0, to: 4.99, label: 'Todo' }, { from: 5, to: 10, label: 'Alto' }] });
    await userEvent.click(screen.getByRole('button', { name: 'Quitar el rango 2' }));
    expect(screen.queryByRole('group', { name: 'Rango 2' })).not.toBeInTheDocument();
  });

  it('el 422 del servidor (hueco o solape) se muestra en su campo', async () => {
    mockApi(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'bands[1].from', reason: 'gap_or_overlap' }] }));
    show();
    await save();
    await waitFor(() => expect(within(band(2)).getByLabelText('Desde')).toHaveAccessibleDescription('Debe empezar una centésima después de donde acaba el anterior.'));
  });
});
