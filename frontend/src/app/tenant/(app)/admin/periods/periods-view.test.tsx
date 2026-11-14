import type { GradingTemplate, PeriodCloseResult } from '@/lib/gradebook/types';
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
    expect(buttons('Año lectivo 2026')).toEqual(['Editar', 'Cerrar', 'Cerrar un bloque']);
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
    await userEvent.click(within(row('Año lectivo 2026')).getByRole('button', { name: 'Cerrar Año lectivo 2026' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByText(/3 cursos quedarán en solo lectura/)).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'PUT')).toBe(false);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar periodo' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')).toEqual({ method: 'PUT', url: '/bff/tenant/periods/p2/status', body: { status: 'CLOSED' } }));
  });

  it('la confirmación de cierre distingue 0 y 1 curso', async () => {
    list = [period({ id: 'a', name: 'Cero', status: 'ACTIVE', courseCount: 0 }), period({ id: 'b', name: 'Uno', status: 'ACTIVE', courseCount: 1 })];
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Cero')).getByRole('button', { name: 'Cerrar Cero' }));
    expect(within(await screen.findByRole('alertdialog')).getByText(/Ningún curso quedará en solo lectura/)).toBeInTheDocument();
    await userEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await userEvent.click(within(row('Uno')).getByRole('button', { name: 'Cerrar Uno' }));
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

describe('PeriodsView: cerrar un bloque en todos los cursos del periodo', () => {
  const template: GradingTemplate = { editable: true, nodes: [
    { id: 't1', kind: 'BLOCK', name: 'Trimestre 1', method: 'SUM', weight: 50, startsOn: '2026-09-01', endsOn: '2026-11-30', children: [] },
    { id: 'k1', kind: 'CATEGORY', name: 'Proyectos', method: 'SUM', weight: 0, startsOn: null, endsOn: null, children: [] },
    { id: 't2', kind: 'BLOCK', name: 'Trimestre 2', method: 'SUM', weight: 50, startsOn: '2026-12-01', endsOn: '2027-02-28', children: [] },
  ] };
  const report: PeriodCloseResult = {
    closed: ['c1'], alreadyClosed: ['c2'], missingBlock: ['c3'],
    blocked: [
      { courseId: 'c4', code: 'GRADEBOOK_UNGRADED_SUBMISSIONS', ungraded: [{ userId: 'u1', name: 'Ana Pérez', activityItemId: 'a1', title: 'Ensayo' }], weights: [], open: [] },
      { courseId: 'c5', code: 'GRADEBOOK_WEIGHTS_INCOMPLETE', ungraded: [], weights: [{ categoryId: 'k1', name: 'Formativa', sum: 90 }], open: [] },
      { courseId: 'c6', code: 'INTERNAL_ERROR', ungraded: [], weights: [], open: [] },
      { courseId: 'c7', code: 'GRADEBOOK_OPEN_ACTIVITIES', ungraded: [], weights: [], open: [{ activityItemId: 'z1', title: 'Prueba 1', until: '2030-05-20T15:00:00Z' }] },
    ],
    courses: ['Matemática 1A', 'Lengua 1A', 'Arte 1A', 'Historia 1A', 'Física 1A', 'Química 1A', 'Biología 1A'].map((fullName, i) => ({ id: `c${i + 1}`, shortName: `C${i + 1}`, fullName })),
  };
  let tpl: GradingTemplate;
  let answer: () => Response;
  beforeEach(() => {
    calls = []; tpl = template; answer = () => Response.json(report);
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      const method = String(init?.method ?? 'GET');
      calls.push({ method, url: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (String(url).endsWith('/grading/template')) return Response.json(tpl);
      if (method === 'GET') return Response.json(list);
      return answer();
    });
  });
  const open = async () => {
    render(<PeriodsView initial={list} />);
    await userEvent.click(within(row('Año lectivo 2026')).getByRole('button', { name: 'Cerrar un bloque en todos los cursos de Año lectivo 2026' }));
    return screen.findByRole('dialog', { name: 'Cerrar un bloque en todos los cursos' });
  };
  const section = (dialog: HTMLElement, name: string) => within(dialog).getByRole('region', { name });

  it('solo los periodos activos lo ofrecen', () => {
    render(<PeriodsView initial={list} />);
    for (const name of ['Semestre 2027-1', 'Año lectivo 2025', 'Convocatoria vacía']) expect(buttons(name)).not.toContain('Cerrar un bloque');
  });

  it('elige un bloque de la plantilla (por su identificador) y lista cerrados, ya cerrados, sin el bloque y bloqueados con su motivo', async () => {
    const dialog = await open();
    const radios = await within(dialog).findAllByRole('radio');
    expect(radios.map((r) => r.closest('label')?.textContent)).toEqual([expect.stringContaining('Trimestre 1'), expect.stringContaining('Trimestre 2')]);
    expect(dialog).toHaveTextContent('Identificador t1');
    const confirm = within(dialog).getByRole('button', { name: 'Cerrar en todos los cursos' });
    expect(confirm).toBeDisabled();
    await userEvent.click(within(dialog).getByRole('radio', { name: /Trimestre 1/ }));
    await userEvent.click(confirm);
    await waitFor(() => expect(calls.find((c) => c.method === 'POST')).toEqual({ method: 'POST', url: '/bff/tenant/grading/periods/p2/close-block', body: { templateBlockId: 't1' } }));
    expect(section(dialog, 'Cerrados (1)')).toHaveTextContent('Matemática 1A');
    expect(section(dialog, 'Ya estaban cerrados (1)')).toHaveTextContent('Lengua 1A');
    expect(section(dialog, 'Sin ese bloque (1)')).toHaveTextContent('Arte 1A');
    const blocked = section(dialog, 'No se pudieron cerrar (4)');
    expect(blocked).toHaveTextContent('Historia 1A');
    expect(blocked).toHaveTextContent('Hay entregas sin calificar:');
    expect(blocked).toHaveTextContent('Ana Pérez — Ensayo');
    expect(blocked).toHaveTextContent('Física 1A');
    expect(blocked).toHaveTextContent('Formativa: 90 %');
    expect(blocked).toHaveTextContent('Química 1A');
    expect(blocked).toHaveTextContent('Falló algo inesperado: el curso quedó como estaba. Vuelve a intentarlo.');
    expect(blocked).toHaveTextContent('Biología 1A');
    expect(blocked).toHaveTextContent('Hay actividades todavía abiertas:');
    expect(blocked).toHaveTextContent('Prueba 1 — abierta hasta el 20 de mayo de 2030 a las 15:00');
    await expectNoA11yViolations(dialog);
  });

  it('un periodo cerrado mientras tanto (409 COURSE_READ_ONLY) se explica y no hay informe', async () => {
    answer = () => Response.json({ status: 409, code: 'COURSE_READ_ONLY', title: 'x' }, { status: 409, headers: { 'content-type': 'application/problem+json' } });
    const dialog = await open();
    await userEvent.click(await within(dialog).findByRole('radio', { name: /Trimestre 2/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar en todos los cursos' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('El periodo está cerrado: sus cursos son de solo lectura y no hay nada que cerrar.');
    expect(within(dialog).queryByRole('region', { name: /Cerrados/ })).not.toBeInTheDocument();
  });

  it('sin bloques en la plantilla lo dice y no deja cerrar', async () => {
    tpl = { editable: true, nodes: [] };
    const dialog = await open();
    expect(await within(dialog).findByText('La plantilla de la institución no tiene bloques de evaluación: créalos en «Calificación».')).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Cerrar en todos los cursos' })).toBeDisabled();
  });
});
