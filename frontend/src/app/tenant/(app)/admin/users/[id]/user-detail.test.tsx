import type { RoleView, UserWithRoles } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { UserDetail } from './user-detail';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const roles: RoleView[] = [{ id: 'r1', code: 'teacher', name: 'Docente', archetype: null }, { id: 'r2', code: 'admin', name: 'Administrador', archetype: 'MANAGER' }];
const detail = (over: Partial<UserWithRoles['user']> = {}, userRoles: string[] = ['admin']): UserWithRoles => ({
  user: { id: 'u1', tenantId: 't1', username: 'ana', email: 'ana@demo.edu', displayName: 'Ana Pérez', status: 'ACTIVE', locale: 'es', timezone: 'America/Guayaquil', authMethod: 'PASSWORD', locked: false, ...over },
  roles: userRoles,
});
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: 'x' }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('UserDetail', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('read-only without users:manage / roles:manage', () => {
    render(<UserDetail initial={detail()} roles={roles} canManage={false} canManageRoles={false} />);
    expect(screen.getByText('ana@demo.edu')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Guardar' })).toBeNull();
    expect(screen.queryByRole('checkbox')).toBeNull();
    expect(screen.getByText('Administrador')).toBeInTheDocument();
  });

  it('suspends the user through PATCH', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), method: init?.method, body: JSON.parse(String(init?.body)) }); return Response.json({}); });
    render(<UserDetail initial={detail()} roles={roles} canManage canManageRoles />);
    await userEvent.click(screen.getByRole('combobox', { name: /Estado/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Suspendido' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/users/u1', method: 'PATCH', body: { displayName: 'Ana Pérez', locale: 'es', timezone: 'America/Guayaquil', status: 'SUSPENDED' } });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('does not send status for a pending account', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json({}); });
    render(<UserDetail initial={detail({ status: 'PENDING' }, [])} roles={roles} canManage canManageRoles />);
    expect(screen.getByText('La cuenta está pendiente de activación.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).not.toHaveProperty('status');
  });

  it('saves roles with PUT and the codes selected', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), method: init?.method, body: JSON.parse(String(init?.body)) }); return Response.json({ roles: ['admin', 'teacher'] }); });
    render(<UserDetail initial={detail()} roles={roles} canManage={false} canManageRoles />);
    const save = screen.getByRole('button', { name: 'Guardar roles' });
    expect(save).toBeDisabled();
    await userEvent.click(screen.getByRole('checkbox', { name: /Docente/ }));
    await userEvent.click(save);
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/users/u1/roles', method: 'PUT', body: { roles: ['admin', 'teacher'] } });
    expect(await screen.findByRole('button', { name: 'Guardar roles' })).toBeDisabled();
  });

  it('surfaces the last-administrator conflict', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(409, 'CONFLICT'));
    render(<UserDetail initial={detail()} roles={roles} canManage={false} canManageRoles />);
    await userEvent.click(screen.getByRole('checkbox', { name: /Administrador/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar roles' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No puedes quitar el último administrador.');
  });
});
