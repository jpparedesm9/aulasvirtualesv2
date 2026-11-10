import { renderWithProviders as render, screen } from '@/test/render';
import { expectStackedLabels } from '@/test/stacked-table';
import RolesPage from './page';

vi.mock('server-only', () => ({}));
const mocks = vi.hoisted(() => ({ requireCapability: vi.fn(), serverApi: vi.fn() }));
vi.mock('@/lib/auth/server', () => ({ requireCapability: mocks.requireCapability, serverApi: mocks.serverApi }));
vi.mock('next-intl/server', () => ({ getTranslations: async () => (key: string) => key }));

describe('tenant /admin/roles', () => {
  beforeEach(() => {
    mocks.requireCapability.mockReset().mockResolvedValue({ data: [{ id: 'r1', code: 'manager', name: 'Gestor', archetype: 'MANAGER' }, { id: 'r2', code: 'guest', name: 'Invitado', archetype: null }] });
  });

  it('cada celda de datos lleva la etiqueta de su columna', async () => {
    render(await RolesPage());
    expect(screen.getByRole('table')).toHaveAttribute('data-stack');
    expectStackedLabels();
  });
});
