import type { CohortDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen } from '@/test/render';
import { CohortsView } from './cohorts-view';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));
const cohort: CohortDto = { id: 'h1', name: 'Primero A 2026', idNumber: 'PA26', description: '', memberCount: 28, periodId: null };

describe('CohortsView', () => {
  it('lists cohorts linking to their detail', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([cohort]));
    const { container } = render(<CohortsView initial={[cohort]} canManage />);
    expect(screen.getByRole('link', { name: 'Primero A 2026' })).toHaveAttribute('href', '/admin/cohorts/h1');
    expect(screen.getByText('28')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Nueva cohorte' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('hides creation without cohort:manage and shows the empty state', () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([]));
    render(<CohortsView initial={[]} canManage={false} />);
    expect(screen.queryByRole('button', { name: 'Nueva cohorte' })).toBeNull();
    expect(screen.getByText('Aún no hay cohortes')).toBeInTheDocument();
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([cohort]));
    render(<CohortsView initial={[cohort]} canManage />);
    expectStackedLabels();
  });

  it('muestra la columna de periodo solo cuando alguna cohorte tiene uno', async () => {
    const withPeriod: CohortDto = { ...cohort, id: 'h2', name: 'Segundo B', periodId: 'p1' };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => Response.json(String(url).endsWith('/tenant/periods')
      ? [{ id: 'p1', name: '2026-1', code: null, startsOn: null, endsOn: null, status: 'ACTIVE', courseCount: null }] : [cohort, withPeriod]));
    const { unmount } = render(<CohortsView initial={[cohort]} canManage />);
    expect(screen.queryByRole('columnheader', { name: 'Periodo' })).toBeNull();
    unmount();
    render(<CohortsView initial={[cohort, withPeriod]} canManage />);
    expect(screen.getByRole('columnheader', { name: 'Periodo' })).toBeInTheDocument();
    expect(await screen.findByText('2026-1')).toBeInTheDocument();
  });
});
