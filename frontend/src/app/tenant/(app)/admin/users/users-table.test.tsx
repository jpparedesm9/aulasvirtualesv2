import type { Entitlement } from '@/lib/billing/types';
import type { PageResponse, UserAccount } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { UsersTable } from './users-table';
import { ENTITLEMENT_V2 } from '@/test/billing-fixtures';

const push = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push, replace: vi.fn() }) }));

const user = (over: Partial<UserAccount>): UserAccount => ({ id: 'u1', tenantId: 't1', username: 'ana', email: 'ana@demo.edu', displayName: 'Ana Pérez', status: 'ACTIVE', locale: 'es', timezone: null, authMethod: 'PASSWORD', locked: false, lastLoginAt: null, ...over });
const page = (content: UserAccount[]): PageResponse<UserAccount> => ({ content, totalElements: content.length, page: 0, size: 50 });

const plan = (over: Partial<Entitlement> = {}): Entitlement => ({ planCode: 'TIER_5', kind: 'TIERED', maxUsers: 5, usedUsers: 2, aiEnabled: false, sellingEnabled: false, status: 'ACTIVE', periodEnd: null, cancelAtPeriodEnd: false, ...ENTITLEMENT_V2, ...over });

describe('UsersTable', () => {
  beforeEach(() => { vi.restoreAllMocks(); push.mockClear(); vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page([]))); });

  it('lists users with status and locked badges and a link to the detail', () => {
    render(<UsersTable initial={page([user({}), user({ id: 'u2', username: 'luis', displayName: 'Luis', status: 'SUSPENDED', locked: true })])} page={0} canManage canManageRoles />);
    expect(screen.getByRole('link', { name: /Ana Pérez/ })).toHaveAttribute('href', '/admin/users/u1');
    expect(screen.getByText('Activo')).toBeInTheDocument();
    expect(screen.getByText('Suspendido')).toBeInTheDocument();
    expect(screen.getByText('Bloqueado')).toBeInTheDocument();
  });

  it('un usuario o un correo muy largos se parten donde haga falta (sin desbordar a 320 px ni partir cada palabra en pantallas anchas)', () => {
    const long = user({ username: 'u'.repeat(64), email: `${'e'.repeat(60)}@una-institucion-con-un-dominio-largo.edu.ec` });
    render(<UsersTable initial={page([long])} page={0} canManage canManageRoles />);
    for (const text of [long.username, long.email]) {
      const cell = screen.getByText(text).closest('td')!;
      expect(cell).toHaveClass('[overflow-wrap:anywhere]');
      expect(cell).not.toHaveClass('break-all');
    }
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

  describe('nunca han entrado y enviar bienvenida', () => {
    const many = [user({ id: 'u1', displayName: 'Ana Pérez' }), user({ id: 'u2', username: 'luis', email: 'luis@demo.edu', displayName: 'Luis Gómez' })];
    // La lista inicial se relee al montar: el mock devuelve las mismas filas para que no se vacíe.
    beforeEach(() => { vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ...page(many), totalElements: 200 })); });

    it('el filtro «Nunca han entrado» va a la URL y reinicia la página', async () => {
      render(<UsersTable initial={{ ...page(many), page: 2, totalElements: 200 }} page={2} canManage canManageRoles />);
      const filtro = screen.getByRole('checkbox', { name: 'Nunca han entrado' });
      expect(filtro).not.toBeChecked();
      await userEvent.click(filtro);
      expect(push).toHaveBeenCalledWith('?neverLoggedIn=true');
    });

    it('con el filtro activo pide la lista filtrada, lo muestra marcado y la paginación lo conserva', async () => {
      const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ...page(many), totalElements: 200 }));
      render(<UsersTable initial={{ ...page(many), totalElements: 200 }} page={0} neverLoggedIn canManage canManageRoles />);
      expect(screen.getByRole('checkbox', { name: 'Nunca han entrado' })).toBeChecked();
      await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
      expect(push).toHaveBeenCalledWith('?page=1&neverLoggedIn=true');
      await userEvent.click(screen.getByRole('checkbox', { name: 'Nunca han entrado' }));
      expect(push).toHaveBeenCalledWith('?');
      // la consulta del cliente comparte parámetros con la del servidor: con initialData no se repite, pero la clave los incluye
      expect(fetch.mock.calls.every((c) => !String(c[0]).includes('users?') || String(c[0]).includes('neverLoggedIn=true'))).toBe(true);
    });

    it('cada fila tiene una casilla con el nombre de la persona y hay «Seleccionar todos»', () => {
      render(<UsersTable initial={page(many)} page={0} canManage canManageRoles />);
      expect(screen.getByRole('checkbox', { name: 'Seleccionar a Ana Pérez' })).toBeInTheDocument();
      expect(screen.getByRole('checkbox', { name: 'Seleccionar a Luis Gómez' })).toBeInTheDocument();
      expect(screen.getByRole('checkbox', { name: 'Seleccionar todos' })).toBeInTheDocument();
    });

    it('sin users:manage no hay casillas de selección ni acción', () => {
      render(<UsersTable initial={page(many)} page={0} canManage={false} canManageRoles={false} />);
      expect(screen.queryByRole('checkbox', { name: /Seleccionar/ })).toBeNull();
      expect(screen.queryByRole('button', { name: /Enviar bienvenida/ })).toBeNull();
    });

    it('la acción solo aparece con selección, manda los ids y muestra el resultado', async () => {
      const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input) === '/bff/tenant/users/welcome' ? Response.json({ queued: 1, skipped: 1 }) : Response.json(page(many))));
      render(<UsersTable initial={page(many)} page={0} canManage canManageRoles />);
      expect(screen.queryByRole('button', { name: /Enviar bienvenida/ })).toBeNull();
      await userEvent.click(screen.getByRole('checkbox', { name: 'Seleccionar todos' }));
      expect(screen.getByRole('checkbox', { name: 'Seleccionar a Ana Pérez' })).toBeChecked();
      await userEvent.click(screen.getByRole('button', { name: /Enviar bienvenida/ }));
      const post = fetch.mock.calls.find((c) => String(c[0]) === '/bff/tenant/users/welcome')!;
      expect(JSON.parse(String((post[1] as RequestInit).body))).toEqual({ userIds: ['u1', 'u2'] });
      expect(await screen.findByText('1 en cola; 1 ya habían entrado o no están activas')).toBeInTheDocument();
      expect(screen.getByRole('checkbox', { name: 'Seleccionar a Ana Pérez' })).not.toBeChecked();
    });

    it('si el envío falla avisa y conserva la selección', async () => {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input) === '/bff/tenant/users/welcome' ? Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }) : Response.json(page(many))));
      render(<UsersTable initial={page(many)} page={0} canManage canManageRoles />);
      await userEvent.click(screen.getByRole('checkbox', { name: 'Seleccionar a Ana Pérez' }));
      await userEvent.click(screen.getByRole('button', { name: /Enviar bienvenida/ }));
      expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
      expect(screen.getByRole('checkbox', { name: 'Seleccionar a Ana Pérez' })).toBeChecked();
    });

    it('la tabla apilada y la accesibilidad siguen en orden con casillas', async () => {
      const { container } = render(<UsersTable initial={page(many)} page={0} canManage canManageRoles />);
      await userEvent.click(screen.getByRole('checkbox', { name: 'Seleccionar a Ana Pérez' }));
      expectStackedLabels();
      await expectNoA11yViolations(container);
    });
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    render(<UsersTable initial={page([user({})])} page={0} canManage canManageRoles />);
    expectStackedLabels();
  });
});
