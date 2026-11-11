import type { PeriodDto } from '@/lib/periods/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { PeriodsView } from './periods-view';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const period = (over: Partial<PeriodDto> & { id: string; name: string }): PeriodDto =>
  ({ code: null, startsOn: null, endsOn: null, status: 'PLANNED', courseCount: 0, ...over });
const planned = period({ id: 'p1', name: 'Semestre 2027-1', code: 'S271', startsOn: '2027-03-01', endsOn: '2027-07-31', status: 'PLANNED', courseCount: 2 });
const active = period({ id: 'p2', name: 'Año lectivo 2026', status: 'ACTIVE', courseCount: 3 });
const closed = period({ id: 'p3', name: 'Año lectivo 2025', status: 'CLOSED', courseCount: 5 });
const empty = period({ id: 'p4', name: 'Convocatoria vacía', status: 'PLANNED', courseCount: 0 });

let calls: { method: string; url: string; body: unknown }[];
let list: PeriodDto[];
beforeEach(() => {
  calls = []; list = [planned, active, closed, empty];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    const method = String(init?.method ?? 'GET');
    calls.push({ method, url: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET') return Response.json(list);
    if (method === 'DELETE') return new Response(null, { status: 204 });
    return Response.json({});
  });
});
afterEach(() => vi.restoreAllMocks());

const row = (name: string) => screen.getByRole('row', { name: new RegExp(name) });
const buttons = (name: string) => within(row(name)).getAllByRole('button').map((b) => b.textContent);

describe('PeriodsView', () => {
  it('lista los periodos con su estado, fechas y número de cursos', async () => {
    const { container } = render(<PeriodsView initial={list} />);
    expect(within(row('Semestre 2027-1')).getByText('S271')).toBeInTheDocument();
    expect(within(row('Semestre 2027-1')).getByText('Planificado')).toBeInTheDocument();
    expect(within(row('Año lectivo 2026')).getByText('Activo')).toBeInTheDocument();
    expect(within(row('Año lectivo 2025')).getByText('Cerrado')).toBeInTheDocument();
    expect(within(row('Año lectivo 2025')).getByText('5')).toBeInTheDocument();
    expect(row('Semestre 2027-1').textContent).toMatch(/2027/);
    expect(screen.getByRole('button', { name: 'Nuevo periodo' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    render(<PeriodsView initial={list} />);
    expectStackedLabels();
  });

  it('ofrece las acciones según el estado y Eliminar solo sin cursos', () => {
    render(<PeriodsView initial={list} />);
    expect(buttons('Semestre 2027-1')).toEqual(['Editar', 'Activar']);
    expect(buttons('Año lectivo 2026')).toEqual(['Editar', 'Cerrar']);
    expect(buttons('Año lectivo 2025')).toEqual(['Editar', 'Reabrir']);
    expect(buttons('Convocatoria vacía')).toEqual(['Editar', 'Activar', 'Eliminar']);
  });

  it('muestra el estado vacío', () => {
    render(<PeriodsView initial={[]} />);
    expect(screen.getByText('Aún no hay periodos')).toBeInTheDocument();
  });

  it('crea un periodo con sus fechas', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo periodo' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText(/Nombre/), '  Semestre 2027-2 ');
    await userEvent.type(within(dialog).getByLabelText('Código'), 'S272');
    await userEvent.type(within(dialog).getByLabelText('Inicio'), '2027-08-01');
    await userEvent.type(within(dialog).getByLabelText('Fin'), '2027-12-15');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')).toEqual({
      method: 'POST', url: '/bff/tenant/periods', body: { name: 'Semestre 2027-2', code: 'S272', startsOn: '2027-08-01', endsOn: '2027-12-15' },
    }));
  });

  it('exige el nombre y rechaza un fin anterior al inicio sin llamar al servidor', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo periodo' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(await within(dialog).findByText('Este campo es obligatorio')).toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText(/Nombre/), 'X');
    await userEvent.type(within(dialog).getByLabelText('Inicio'), '2027-08-01');
    await userEvent.type(within(dialog).getByLabelText('Fin'), '2027-07-01');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(await within(dialog).findByText('El fin no puede ser anterior al inicio.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'POST')).toBe(false);
  });

  it('el formulario limita nombre y código a lo que admite el servidor (120 y 50)', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo periodo' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByLabelText(/Nombre/)).toHaveAttribute('maxLength', '120');
    expect(within(dialog).getByLabelText(/Código/)).toHaveAttribute('maxLength', '50');
  });

  it('un nombre repetido marca el campo', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => String(init?.method ?? 'GET') === 'GET'
      ? Response.json(list)
      : Response.json({ status: 409, code: 'PERIOD_NAME_TAKEN', title: 'x' }, { status: 409, headers: { 'content-type': 'application/problem+json' } }));
    render(<PeriodsView initial={list} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo periodo' }));
    const dialog = await screen.findByRole('dialog');
    const name = within(dialog).getByLabelText(/Nombre/);
    await userEvent.type(name, 'Año lectivo 2026');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(await within(dialog).findByText('Ya existe un periodo con ese nombre.')).toBeInTheDocument();
    expect(name).toHaveAttribute('aria-invalid', 'true');
  });

  it('edita un periodo: cambia el nombre y quitar las fechas manda clearDates', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Semestre 2027-1')).getByRole('button', { name: /^Editar/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByLabelText(/Nombre/)).toHaveValue('Semestre 2027-1');
    expect(within(dialog).getByLabelText('Inicio')).toHaveValue('2027-03-01');
    await userEvent.clear(within(dialog).getByLabelText('Inicio'));
    await userEvent.clear(within(dialog).getByLabelText('Fin'));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PATCH')).toEqual({
      method: 'PATCH', url: '/bff/tenant/periods/p1', body: { name: 'Semestre 2027-1', code: 'S271', clearDates: true },
    }));
  });

  it('vaciar el código lo manda vacío para que el servidor lo borre', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Semestre 2027-1')).getByRole('button', { name: /^Editar/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.clear(within(dialog).getByLabelText('Código'));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PATCH')?.body).toEqual({ name: 'Semestre 2027-1', code: '', startsOn: '2027-03-01', endsOn: '2027-07-31' }));
  });

  it('vaciar solo una fecha borra las dos y vuelve a poner la que queda, en ese orden', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Semestre 2027-1')).getByRole('button', { name: /^Editar/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.clear(within(dialog).getByLabelText('Fin'));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls.filter((c) => c.method === 'PATCH')).toHaveLength(2));
    expect(calls.filter((c) => c.method === 'PATCH').map((c) => c.body)).toEqual([
      { name: 'Semestre 2027-1', code: 'S271', clearDates: true },
      { startsOn: '2027-03-01' },
    ]);
    expect(await screen.findByText('Periodo guardado')).toBeInTheDocument();
  });

  it('si falla la segunda llamada se muestra el error y no se dice guardado', async () => {
    let patches = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => {
      const method = String(init?.method ?? 'GET');
      if (method === 'GET') return Response.json(list);
      if (method === 'PATCH' && ++patches === 2) return Response.json({ status: 403, code: 'FORBIDDEN', title: 'x' }, { status: 403, headers: { 'content-type': 'application/problem+json' } });
      return Response.json({});
    });
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Semestre 2027-1')).getByRole('button', { name: /^Editar/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.clear(within(dialog).getByLabelText('Inicio'));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(await within(dialog).findByText('No tienes permiso para gestionar los periodos.')).toBeInTheDocument();
    expect(screen.queryByText('Periodo guardado')).toBeNull();
  });

  it('activa un periodo planificado', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Semestre 2027-1')).getByRole('button', { name: /^Activar/ }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')).toEqual({ method: 'PUT', url: '/bff/tenant/periods/p1/status', body: { status: 'ACTIVE' } }));
  });

  it('cerrar pide confirmación con el número de cursos que quedan en solo lectura', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Año lectivo 2026')).getByRole('button', { name: /^Cerrar/ }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByText(/3 cursos quedarán en solo lectura/)).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'PUT')).toBe(false);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar periodo' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')).toEqual({ method: 'PUT', url: '/bff/tenant/periods/p2/status', body: { status: 'CLOSED' } }));
  });

  it('la confirmación de cierre distingue 0 y 1 curso', async () => {
    list = [period({ id: 'a', name: 'Cero', status: 'ACTIVE', courseCount: 0 }), period({ id: 'b', name: 'Uno', status: 'ACTIVE', courseCount: 1 })];
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Cero')).getByRole('button', { name: /^Cerrar/ }));
    expect(within(await screen.findByRole('alertdialog')).getByText(/Ningún curso quedará en solo lectura/)).toBeInTheDocument();
    await userEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await userEvent.click(within(row('Uno')).getByRole('button', { name: /^Cerrar/ }));
    expect(within(await screen.findByRole('alertdialog')).getByText(/1 curso quedará en solo lectura/)).toBeInTheDocument();
  });

  it('reabre un periodo cerrado', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Año lectivo 2025')).getByRole('button', { name: /^Reabrir/ }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')).toEqual({ method: 'PUT', url: '/bff/tenant/periods/p3/status', body: { status: 'ACTIVE' } }));
  });

  it('elimina un periodo sin cursos tras confirmar', async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Convocatoria vacía')).getByRole('button', { name: /^Eliminar/ }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'DELETE')?.url).toBe('/bff/tenant/periods/p4'));
  });
});
