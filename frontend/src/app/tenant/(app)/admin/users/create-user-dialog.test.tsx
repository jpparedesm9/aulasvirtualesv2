import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CreateUserDialog } from './create-user-dialog';

const roles = [{ id: 'r1', code: 'teacher', name: 'Docente', archetype: null }, { id: 'r2', code: 'admin', name: 'Administrador', archetype: 'MANAGER' }];
const problem = (status: number, code: string, detail = '', extra: Record<string, unknown> = {}) => new Response(JSON.stringify({ status, code, detail, ...extra }), { status, headers: { 'content-type': 'application/problem+json' } });

async function fill() {
  await userEvent.type(screen.getByLabelText(/^Nombre/), 'Profe Uno');
  await userEvent.type(screen.getByLabelText(/^Usuario/), 'prof1');
  await userEvent.type(screen.getByLabelText(/^Correo/), 'prof1@demo.edu');
  await userEvent.type(screen.getByLabelText(/^Contraseña temporal/), 'Clave-segura-2026!');
}

describe('CreateUserDialog', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('creates the user without roles in the body, then assigns roles with PUT', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, method: init?.method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (url === '/bff/tenant/roles') return Response.json(roles);
      if (init?.method === 'POST') return Response.json({ user: { id: 'u9' }, roles: [] });
      return Response.json({ roles: ['teacher'] });
    });
    const onOpenChange = vi.fn();
    render(<CreateUserDialog open onOpenChange={onOpenChange} canManageRoles />);
    await fill();
    await userEvent.click(await screen.findByRole('checkbox', { name: /Docente/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
    const post = calls.find((c) => c.method === 'POST')!;
    expect(post.body).toEqual({ username: 'prof1', email: 'prof1@demo.edu', displayName: 'Profe Uno', password: 'Clave-segura-2026!', locale: 'es', sendWelcome: true });
    expect(calls.find((c) => c.method === 'PUT')).toMatchObject({ url: '/bff/tenant/users/u9/roles', body: { roles: ['teacher'] } });
    await waitFor(() => expect(onOpenChange).toHaveBeenCalledWith(false));
  });

  it('does not load roles nor offer them without roles:manage', () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<CreateUserDialog open onOpenChange={vi.fn()} canManageRoles={false} />);
    // solo queda la casilla del correo de bienvenida
    expect(screen.getAllByRole('checkbox')).toHaveLength(1);
    expect(screen.getByRole('checkbox', { name: /Enviar correo de bienvenida/ })).toBeChecked();
    expect(spy).not.toHaveBeenCalled();
  });

  it('can create the user without the welcome email', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_input, init) => {
      if (init?.method === 'POST') { bodies.push(JSON.parse(String(init.body))); return Response.json({ user: { id: 'u9' }, roles: [] }); }
      return Response.json([]);
    });
    render(<CreateUserDialog open onOpenChange={vi.fn()} canManageRoles={false} />);
    await fill();
    await userEvent.click(screen.getByRole('checkbox', { name: /Enviar correo de bienvenida/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toMatchObject({ sendWelcome: false });
  });

  it('shows a form error on duplicate username/email and keeps the dialog open', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(409, 'CONFLICT', 'conflicto'));
    const onOpenChange = vi.fn();
    render(<CreateUserDialog open onOpenChange={onOpenChange} canManageRoles={false} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    expect(await screen.findByText('Ya existe un usuario con ese nombre de usuario o ese correo.')).toBeInTheDocument();
    expect(onOpenChange).not.toHaveBeenCalledWith(false);
  });

  it('maps PASSWORD_POLICY onto the password field', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(422, 'PASSWORD_POLICY', 'La contraseña no cumple la política: falta un símbolo.'));
    render(<CreateUserDialog open onOpenChange={vi.fn()} canManageRoles={false} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    expect(await screen.findByText('La contraseña no cumple la política: falta un símbolo.')).toBeInTheDocument();
  });

  it('validates the username pattern before calling the API', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<CreateUserDialog open onOpenChange={vi.fn()} canManageRoles={false} />);
    await userEvent.type(screen.getByLabelText(/^Nombre/), 'Profe Uno');
    await userEvent.type(screen.getByLabelText(/^Usuario/), 'Prof Uno');
    await userEvent.type(screen.getByLabelText(/^Correo/), 'prof1@demo.edu');
    await userEvent.type(screen.getByLabelText(/^Contraseña temporal/), 'Clave-segura-2026!');
    await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
    expect(await screen.findByText(/Usa de 3 a 64 caracteres/)).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  describe('PLAN_LIMIT_REACHED', () => {
    const limit = () => problem(409, 'PLAN_LIMIT_REACHED', 'tope', { maxUsers: 5, used: 5, planCode: 'TIER_5' });

    it('shows the plan limit message with a link to billing and keeps the dialog open', async () => {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => limit());
      const onOpenChange = vi.fn();
      const { baseElement } = render(<CreateUserDialog open onOpenChange={onOpenChange} canManageRoles={false} canManageBilling />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
      expect(await screen.findByText('Tu plan admite 5 usuarios y ya hay 5.')).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Ver planes' })).toHaveAttribute('href', '/admin/billing');
      expect(onOpenChange).not.toHaveBeenCalledWith(false);
      await expectNoA11yViolations(baseElement);
    });

    it('without billing:manage there is no link and it points to the administrator', async () => {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => limit());
      render(<CreateUserDialog open onOpenChange={vi.fn()} canManageRoles={false} canManageBilling={false} />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
      expect(await screen.findByText('Tu plan admite 5 usuarios y ya hay 5.')).toBeInTheDocument();
      expect(screen.getByText(/administrador/)).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: 'Ver planes' })).toBeNull();
    });

    it('drops the link when a later attempt fails for another reason', async () => {
      let n = 0;
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => (n++ === 0 ? limit() : problem(409, 'CONFLICT', 'conflicto')));
      render(<CreateUserDialog open onOpenChange={vi.fn()} canManageRoles={false} canManageBilling />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
      await screen.findByRole('link', { name: 'Ver planes' });
      await userEvent.click(screen.getByRole('button', { name: 'Crear' }));
      expect(await screen.findByText('Ya existe un usuario con ese nombre de usuario o ese correo.')).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: 'Ver planes' })).toBeNull();
    });
  });
});
