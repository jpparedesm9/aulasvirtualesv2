import type { CourseDto } from '@/lib/api/types';
import type { PeriodDto } from '@/lib/periods/types';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SettingsPanel } from './settings-panel';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, hours: null };
const period = (id: string, name: string, status: PeriodDto['status']): PeriodDto => ({ id, name, code: null, startsOn: null, endsOn: null, status, courseCount: null });
const periods = [period('p1', '2026-1', 'ACTIVE'), period('p2', '2025-2', 'CLOSED')];

/** Sirve los periodos y registra los PATCH del curso; `patchReply` decide la respuesta al guardar. */
function serve(list: PeriodDto[], patchReply: () => Response = () => Response.json(course)) {
  const patches: unknown[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    if (init?.method === 'PATCH') { patches.push(JSON.parse(String(init.body))); return patchReply(); }
    if (String(url).endsWith('/tenant/periods')) return Response.json(list);
    return Response.json({});
  });
  return patches;
}
const show = (c: CourseDto = course) => render(<SettingsPanel course={c} categories={[]} canDelete={false} />);

describe('SettingsPanel: periodo', () => {
  afterEach(() => vi.restoreAllMocks());

  it('no pinta el selector si la institución no tiene periodos y no envía periodo', async () => {
    const patches = serve([]);
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(screen.queryByRole('combobox', { name: 'Periodo' })).toBeNull();
    expect(patches[0]).not.toHaveProperty('periodId');
    expect(patches[0]).not.toHaveProperty('clearPeriod');
  });

  it('asigna el periodo en el mismo PATCH', async () => {
    const patches = serve(periods);
    show();
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: '2026-1 · Activo' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(patches[0]).toMatchObject({ fullName: 'Matemática', periodId: 'p1' });
    expect(patches[0]).not.toHaveProperty('clearPeriod');
  });

  it('quita el periodo con clearPeriod', async () => {
    const patches = serve(periods);
    show({ ...course, periodId: 'p1' });
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: 'Sin periodo' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(patches[0]).toMatchObject({ clearPeriod: true });
    expect(patches[0]).not.toHaveProperty('periodId');
  });

  it('un periodo cerrado no se puede elegir para un curso', async () => {
    serve(periods);
    show();
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    expect(screen.getByRole('option', { name: '2025-2 · Cerrado' })).toHaveAttribute('aria-disabled', 'true');
  });

  it('si el servidor responde PERIOD_CLOSED muestra su texto', async () => {
    serve(periods, () => Response.json({ code: 'PERIOD_CLOSED', message: 'raw' }, { status: 409 }));
    show();
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: '2026-1 · Activo' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('El periodo está cerrado. Reábrelo para asignarle cursos.')).toBeInTheDocument();
  });

  it('si el periodo del curso se cerró con la pantalla abierta (COURSE_READ_ONLY) lo dice al guardar', async () => {
    serve([], () => Response.json({ code: 'COURSE_READ_ONLY', message: 'raw' }, { status: 409 }));
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('El periodo de este curso está cerrado: es de solo lectura y no admite cambios.')).toBeInTheDocument();
  });

  it('… y también al borrarlo', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) => (init?.method === 'DELETE'
      ? Response.json({ code: 'COURSE_READ_ONLY', message: 'raw' }, { status: 409 }) : Response.json([])));
    render(<SettingsPanel course={course} categories={[]} canDelete />);
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar curso' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByText('El periodo de este curso está cerrado: es de solo lectura y no admite cambios.')).toBeInTheDocument();
  });
});

describe('SettingsPanel: horas', () => {
  afterEach(() => vi.restoreAllMocks());

  it('guarda las horas (40 y 7,5) y las borra', async () => {
    const patches = serve([]);
    const { unmount } = show();
    await userEvent.type(screen.getByLabelText('Duración (horas)'), '40');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(patches[0]).toMatchObject({ hours: 40 });
    expect(patches[0]).not.toHaveProperty('clearHours');
    unmount();

    patches.length = 0;
    show({ ...course, hours: 40 });
    const input = screen.getByLabelText('Duración (horas)');
    expect(input).toHaveValue('40');
    await userEvent.clear(input);
    await userEvent.type(input, '7,5');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(patches[0]).toMatchObject({ hours: 7.5 });

    patches.length = 0;
    await userEvent.clear(input);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(patches[0]).toMatchObject({ clearHours: true });
    expect(patches[0]).not.toHaveProperty('hours');
  });

  it('un curso sin horas y sin escribir nada no envía ni hours ni clearHours', async () => {
    const patches = serve([]);
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(patches).toHaveLength(1));
    expect(patches[0]).not.toHaveProperty('hours');
    expect(patches[0]).not.toHaveProperty('clearHours');
  });

  it.each(['0', '7,3', 'abc', '10000'])('«%s» no es válido: se avisa y no se envía nada', async (value) => {
    const patches = serve([]);
    show();
    await userEvent.type(screen.getByLabelText('Duración (horas)'), value);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Escribe las horas en múltiplos de 0,5, entre 0,5 y 9999.')).toBeInTheDocument();
    expect(patches).toHaveLength(0);
  });
});
