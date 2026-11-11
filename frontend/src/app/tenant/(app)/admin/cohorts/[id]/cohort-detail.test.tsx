import type { CohortDto, CohortMember } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { expectStackedLabels } from '@/test/stacked-table';
import { CohortDetail } from './cohort-detail';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));
vi.mock('../lazy', () => ({ LazyAddMembersDialog: () => null, LazyCohortDialog: () => null }));

const cohort: CohortDto = { id: 'h1', name: 'Primero A 2026', idNumber: 'PA26', description: '', memberCount: 1, periodId: null };
const member: CohortMember = { userId: 'u1', displayName: 'Ana Pérez', username: 'ana', email: 'ana@demo.edu', addedAt: '2026-10-07T10:00:00Z' };

describe('CohortDetail', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => Response.json(String(input).endsWith('/members') ? [member] : cohort));
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    render(<CohortDetail initial={cohort} initialMembers={[member]} canManage />);
    expectStackedLabels();
  });
});
