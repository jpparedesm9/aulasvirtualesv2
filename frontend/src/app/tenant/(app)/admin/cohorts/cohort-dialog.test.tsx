import type { CohortDto } from '@/lib/api/types';
import type { PeriodDto } from '@/lib/periods/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CohortDialog } from './cohort-dialog';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const cohort: CohortDto = { id: 'h1', name: 'Primero A 2026', idNumber: null, description: '', memberCount: 3, periodId: null };
const period = (id: string, name: string, status: PeriodDto['status']): PeriodDto => ({ id, name, code: null, startsOn: null, endsOn: null, status, courseCount: null });
const periods = [period('p1', '2026-1', 'ACTIVE'), period('p2', '2025-2', 'CLOSED')];

function serve(list: PeriodDto[]) {
  const writes: Array<{ method: string; body: Record<string, unknown> }> = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    if (init?.method === 'PATCH' || init?.method === 'POST') { writes.push({ method: init.method, body: JSON.parse(String(init.body)) }); return Response.json({ ...cohort, id: 'h9' }); }
    if (String(url).endsWith('/tenant/periods')) return Response.json(list);
    return Response.json({});
  });
  return writes;
}

describe('CohortDialog: periodo', () => {
  afterEach(() => vi.restoreAllMocks());

  it('sin periodos en la institución no pinta el selector ni envía periodo', async () => {
    const writes = serve([]);
    render(<CohortDialog open onOpenChange={() => {}} cohort={cohort} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes).toHaveLength(1));
    expect(screen.queryByRole('combobox', { name: 'Periodo' })).toBeNull();
    expect(writes[0]!.body).not.toHaveProperty('periodId');
    expect(writes[0]!.body).not.toHaveProperty('clearPeriod');
  });

  it('al crear envía el periodo elegido, también uno cerrado', async () => {
    const writes = serve(periods);
    render(<CohortDialog open onOpenChange={() => {}} cohort={null} />);
    await userEvent.type(screen.getByLabelText(/^Nombre/), 'Segundo B');
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: '2025-2 · Cerrado' }));
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(writes).toHaveLength(1));
    expect(writes[0]).toMatchObject({ method: 'POST', body: { name: 'Segundo B', periodId: 'p2' } });
  });

  it('al editar, quitar el periodo envía clearPeriod', async () => {
    const writes = serve(periods);
    render(<CohortDialog open onOpenChange={() => {}} cohort={{ ...cohort, periodId: 'p1' }} />);
    await userEvent.click(await screen.findByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(screen.getByRole('option', { name: 'Sin periodo' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes).toHaveLength(1));
    expect(writes[0]).toMatchObject({ method: 'PATCH', body: { clearPeriod: true } });
    expect(writes[0]!.body).not.toHaveProperty('periodId');
  });
});
