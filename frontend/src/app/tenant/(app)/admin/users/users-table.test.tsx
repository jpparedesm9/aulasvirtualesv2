import type { Entitlement } from '@/lib/billing/types';
import type { PageResponse, UserAccount } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { UsersTable } from './users-table';
import { ENTITLEMENT_V2 } from '@/test/billing-fixtures';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const user = (over: Partial<UserAccount>): UserAccount => ({ id: 'u1', tenantId: 't1', username: 'ana', email: 'ana@demo.edu', displayName: 'Ana Pérez', status: 'ACTIVE', locale: 'es', timezone: null, authMethod: 'PASSWORD', locked: false, ...over });
const page = (content: UserAccount[]): PageResponse<UserAccount> => ({ content, totalElements: content.length, page: 0, size: 50 });

const plan = (over: Partial<Entitlement> = {}): Entitlement => ({ planCode: 'TIER_5', kind: 'TIERED', maxUsers: 5, usedUsers: 2, aiEnabled: false, sellingEnabled: false, status: 'ACTIVE', periodEnd: null, cancelAtPeriodEnd: false, ...ENTITLEMENT_V2, ...over });

describe('UsersTable', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page([]))); });

  it('lists users with status and locked badges and a link to the detail', () => {
    render(<UsersTable initial={page([user({}), user({ id: 'u2', username: 'luis', displayName: 'Luis', status: 'SUSPENDED', locked: true })])} page={0} canManage canManageRoles />);
    expect(screen.getByRole('link', { name: /Ana Pérez/ })).toHaveAttribute('href', '/admin/users/u1');
    expect(screen.getByText('Activo')).toBeInTheDocument();
    expect(screen.getByText('Suspendido')).toBeInTheDocument();
    expect(screen.getByText('Bloqueado')).toBeInTheDocument();
  });

  it('hides the create action without users:manage', () => {
    render(<UsersTable initial={page([user({})])} page={0} canManage={false} canManageRoles={false} />);
    expect(screen.queryByRole('button', { name: 'Nuevo usuario' })).toBeNull();
  });

  it('shows the empty state', () => {
    render(<UsersTable initial={page([])} page={0} canManage canManageRoles />);
    expect(screen.getByText('Aún no hay usuarios')).toBeInTheDocument();
  });

  describe('plan quota', () => {
    it('shows the usage bar without a warning below 80 %', () => {
      render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles entitlement={plan({ usedUsers: 2 })} canManageBilling />);
      expect(screen.getByRole('meter', { name: 'Usuarios' })).toHaveAttribute('aria-valuetext', '2 de 5');
      expect(screen.queryByText('Cerca del tope')).toBeNull();
      expect(screen.queryByText(/Has llegado al tope/)).toBeNull();
    });

    it('warns «Cerca del tope» from 80 %', async () => {
      const { container } = render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles entitlement={plan({ usedUsers: 4 })} canManageBilling />);
      expect(screen.getByRole('meter', { name: 'Usuarios' })).toHaveAttribute('aria-valuetext', '4 de 5');
      expect(screen.getByText('Cerca del tope')).toBeInTheDocument();
      expect(screen.queryByText(/Has llegado al tope/)).toBeNull();
      await expectNoA11yViolations(container);
    });

    it('at 100 % says the cap is reached and links to billing for managers', async () => {
      const { container } = render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles entitlement={plan({ usedUsers: 5 })} canManageBilling />);
      expect(screen.getByText(/Has llegado al tope de usuarios de tu plan/)).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Ver planes' })).toHaveAttribute('href', '/admin/billing');
      await expectNoA11yViolations(container);
    });

    it('at 100 % without billing:manage asks to contact the administrator, with no link', () => {
      render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles entitlement={plan({ usedUsers: 5 })} canManageBilling={false} />);
      expect(screen.getByText(/Has llegado al tope de usuarios de tu plan/)).toBeInTheDocument();
      expect(screen.getByText(/administrador/)).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: 'Ver planes' })).toBeNull();
    });

    it('unlimited plans show the count without a bar or a warning', () => {
      render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles entitlement={plan({ kind: 'COMMUNITY', maxUsers: null, usedUsers: 120 })} canManageBilling />);
      expect(screen.getByText('120 usuarios (sin límite)')).toBeInTheDocument();
      expect(screen.queryByRole('meter')).toBeNull();
      expect(screen.queryByText('Cerca del tope')).toBeNull();
    });

    it('shows nothing without an entitlement', () => {
      render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles entitlement={null} canManageBilling={false} />);
      expect(screen.queryByRole('meter')).toBeNull();
    });
  });

  describe('importar usuarios', () => {
    it('sin users:manage no ofrece importar', () => {
      render(<UsersTable initial={page([user({})])} page={0} canManage={false} canManageRoles={false} />);
      expect(screen.queryByRole('button', { name: 'Importar usuarios' })).toBeNull();
    });

    it('el diálogo no se descarga hasta pulsar el botón, y entonces se abre', async () => {
      const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input) === '/bff/tenant/user-imports' ? Response.json([]) : Response.json(page([]))));
      render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles />);
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(fetch.mock.calls.some((c) => String(c[0]).includes('user-imports'))).toBe(false);
      await userEvent.click(screen.getByRole('button', { name: 'Importar usuarios' }));
      expect(await screen.findByRole('dialog', { name: 'Importar usuarios' })).toBeInTheDocument();
      expect(await screen.findByLabelText('Archivo CSV')).toBeInTheDocument();
    });
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles />);
    expectStackedLabels();
  });
});
