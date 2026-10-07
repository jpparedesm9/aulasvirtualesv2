import type { PageResponse, UserAccount } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { UsersTable } from './users-table';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const user = (over: Partial<UserAccount>): UserAccount => ({ id: 'u1', tenantId: 't1', username: 'ana', email: 'ana@demo.edu', displayName: 'Ana Pérez', status: 'ACTIVE', locale: 'es', timezone: null, authMethod: 'PASSWORD', locked: false, ...over });
const page = (content: UserAccount[]): PageResponse<UserAccount> => ({ content, totalElements: content.length, page: 0, size: 50 });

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
});
