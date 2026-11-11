import type { EnrolMethodDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { MethodsPanel } from './methods-panel';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const method = (over: Partial<EnrolMethodDto>): EnrolMethodDto => ({
  id: 'm1', type: 'SELF', name: '', enabled: true, roleCode: 'student', periodSeconds: null, availableFrom: null, availableTo: null,
  hasKey: false, maxEnrolled: null, cohortId: null, expiryAction: 'SUSPEND', removedAction: 'SUSPEND', groupId: null, ...over,
});

function mockApi(methods: EnrolMethodDto[]) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.includes('/enrol-methods')) return Response.json(methods);
    if (url.includes('/course-roles')) return Response.json([{ code: 'student', name: 'Estudiante', archetype: 'STUDENT' }]);
    return Response.json([]);
  });
}

describe('MethodsPanel', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows a membership method read-only: switch disabled, no edit and no remove', async () => {
    mockApi([method({ id: 'mm', type: 'MEMBERSHIP' })]);
    const { container } = render(<MethodsPanel courseId="c1" canConfigure />);
    expect(await screen.findByText('Habilitado')).toBeInTheDocument();
    expect(screen.getAllByText('Membresía').length).toBeGreaterThan(0);
    expect(screen.getByRole('switch')).toBeDisabled();
    expect(screen.queryByRole('button', { name: /Configurar método/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Eliminar método/ })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('keeps edit and remove for ordinary methods', async () => {
    mockApi([method({ id: 'ms', type: 'SELF' })]);
    render(<MethodsPanel courseId="c1" canConfigure />);
    expect(await screen.findByRole('button', { name: /Configurar método/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Eliminar método/ })).toBeInTheDocument();
    expect(screen.getByRole('switch')).toBeEnabled();
  });
});
