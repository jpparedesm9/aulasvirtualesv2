import type { RoleView, UserWithRoles } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { UserDetail } from './user-detail';

const refresh = vi.fn();
vi.mock('@/components/auth/linked-accounts', () => ({ LinkedAccounts: ({ userId }: { userId?: string }) => <p>Cuentas vinculadas de {userId}</p> }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const roles: RoleView[] = [{ id: 'r1', code: 'teacher', name: 'Docente', archetype: null }, { id: 'r2', code: 'admin', name: 'Administrador', archetype: 'MANAGER' }];
const detail = (over: Partial<UserWithRoles['user']> = {}, userRoles: string[] = ['admin']): UserWithRoles => ({
  user: { id: 'u1', tenantId: 't1', username: 'ana', email: 'ana@demo.edu', displayName: 'Ana Pérez', status: 'ACTIVE', locale: 'es', timezone: 'America/Guayaquil', authMethod: 'PASSWORD', locked: false, lastLoginAt: null, ...over },
  roles: userRoles,
});
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: 'x' }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('UserDetail: cédula', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });
  function record() {
    const calls: { url: string; method?: string; body: Record<string, unknown> }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), method: init?.method, body: JSON.parse(String(init?.body)) }); return Response.json({}); });
    return calls;
  }

  it('guarda y borra la cédula; más de 30 caracteres muestra error', async () => {
    const calls = record();
    const { unmount } = render(<UserDetail initial={detail()} roles={roles} canManage canManageRoles={false} canManageMembership={false} />);
    await userEvent.type(screen.getByLabelText('Cédula o documento'), '  1712345678 ');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/users/u1', method: 'PATCH', body: { nationalId: '1712345678' } });
    unmount();

    calls.length = 0;
    render(<UserDetail initial={detail({ nationalId: '1712345678' })} roles={roles} canManage canManageRoles={false} canManageMembership={false} />);
    const input = screen.getByLabelText('Cédula o documento');
    expect(input).toHaveValue('1712345678');
    await userEvent.clear(input);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ nationalId: '' });

    calls.length = 0;
    await userEvent.type(input, 'x'.repeat(31));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Máximo 30 caracteres.')).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it('si no cambió la cédula no la envía', async () => {
    const calls = record();
    render(<UserDetail initial={detail({ nationalId: '1712345678' })} roles={roles} canManage canManageRoles={false} canManageMembership={false} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).not.toHaveProperty('nationalId');
  });
});

describe('UserDetail', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('shows «Cuentas vinculadas» of that user only to who can manage users', () => {
    const { unmount } = render(<UserDetail initial={detail()} roles={roles} canManage canManageRoles={false} canManageMembership={false} />);
    expect(screen.getByText('Cuentas vinculadas de u1')).toBeInTheDocument();
    unmount();
    render(<UserDetail initial={detail()} roles={roles} canManage={false} canManageRoles={false} canManageMembership={false} />);
    expect(screen.queryByText(/Cuentas vinculadas de/)).toBeNull();
  });

  it('read-only without users:manage / roles:manage', () => {
    render(<UserDetail initial={detail()} roles={roles} canManage={false} canManageRoles={false} canManageMembership={false} />);
    expect(screen.getByText('ana@demo.edu')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Guardar' })).toBeNull();
    expect(screen.queryByRole('checkbox')).toBeNull();
    expect(screen.getByText('Administrador')).toBeInTheDocument();
  });

  it('suspends the user through PATCH after confirming', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), method: init?.method, body: JSON.parse(String(init?.body)) }); return Response.json({}); });
    render(<UserDetail initial={detail()} roles={roles} canManage canManageRoles canManageMembership={false} />);
    await userEvent.click(screen.getByRole('combobox', { name: /Estado/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Suspendido' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(calls).toHaveLength(0);   // antes de confirmar no se toca nada
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Suspender' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/users/u1', method: 'PATCH', body: { displayName: 'Ana Pérez', locale: 'es', timezone: 'America/Guayaquil', status: 'SUSPENDED' } });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('saving the profile without suspending does not open the dialog', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { calls.push(String(input)); return Response.json({}); });
    render(<UserDetail initial={detail()} roles={roles} canManage canManageRoles canManageMembership />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toEqual(['/bff/tenant/users/u1']));
    expect(screen.queryByRole('alertdialog')).toBeNull();
  });

  it('an invalid form does not open the dialog nor cancel or refund anything', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { calls.push(String(input)); return Response.json({}); });
    render(<UserDetail initial={detail()} roles={roles} canManage canManageRoles canManageMembership />);
    await userEvent.clear(screen.getByLabelText(/Nombre/));
    await userEvent.click(screen.getByRole('combobox', { name: /Estado/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Suspendido' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(calls).toEqual([]);
  });

  describe('suspending a user with a subscription', () => {
    const preview = (over: object = {}) => ({ cancellable: true, periodEnd: '2099-11-14T00:00:00Z', refundable: true, refundDebitCents: 1500, refundBlocked: null, ...over });
    async function startSuspend(canManageMembership: boolean, previewResponse: () => Response) {
      const calls: { url: string; method?: string; body?: unknown }[] = [];
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
        const url = String(input);
        calls.push({ url, method: init?.method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
        if (url.endsWith('/cancel-preview')) return previewResponse();
        if (url.endsWith('/cancel')) return Response.json({ member: {}, refund: 'DONE' });
        return Response.json({});
      });
      render(<UserDetail initial={detail()} roles={roles} canManage canManageRoles canManageMembership={canManageMembership} />);
      await userEvent.click(screen.getByRole('combobox', { name: /Estado/ }));
      await userEvent.click(await screen.findByRole('option', { name: 'Suspendido' }));
      await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
      return { calls, dialog: await screen.findByRole('alertdialog') };
    }

    it('without membership:manage only warns in general terms and never consults the preview', async () => {
      const { calls, dialog } = await startSuspend(false, () => Response.json(preview()));
      expect(dialog).toHaveTextContent('Si tiene una suscripción activa, se cancelará su cobro.');
      expect(within(dialog).queryByRole('checkbox')).toBeNull();
      expect(calls.some((c) => c.url.includes('/membership/'))).toBe(false);
    });

    it('with membership:manage and a paying member says it and offers the refund', async () => {
      const { calls, dialog } = await startSuspend(true, () => Response.json(preview()));
      expect(await within(dialog).findByText('Este miembro tiene una suscripción activa. Se cancelará su cobro.')).toBeInTheDocument();
      expect(within(dialog).getByRole('checkbox', { name: /Reembolsar el último pago/ })).toBeEnabled();
      expect(calls.map((c) => c.url)).toContain('/bff/tenant/membership/members/u1/cancel-preview');
    });

    it('confirming with a refund cancels first and then patches the status', async () => {
      const { calls, dialog } = await startSuspend(true, () => Response.json(preview()));
      await userEvent.click(await within(dialog).findByRole('checkbox', { name: /Reembolsar/ }));
      await userEvent.click(within(dialog).getByRole('button', { name: 'Suspender' }));
      await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
      const writes = calls.filter((c) => c.method === 'POST' || c.method === 'PATCH');
      expect(writes.map((c) => `${c.method} ${c.url}`)).toEqual(['POST /bff/tenant/membership/members/u1/cancel', 'PATCH /bff/tenant/users/u1']);
      expect(writes[0]!.body).toEqual({ refundLastPayment: true, note: null });
    });

    it('confirming without a refund only patches the status', async () => {
      const { calls, dialog } = await startSuspend(true, () => Response.json(preview()));
      await within(dialog).findByRole('checkbox', { name: /Reembolsar/ });
      await userEvent.click(within(dialog).getByRole('button', { name: 'Suspender' }));
      await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
      expect(calls.some((c) => c.method === 'POST')).toBe(false);
    });

    it('does not patch the status if the refund cancellation fails', async () => {
      const { calls, dialog } = await startSuspend(true, () => Response.json(preview()));
      vi.mocked(globalThis.fetch).mockImplementation(async (input, init) => {
        const url = String(input);
        calls.push({ url, method: init?.method });
        if (url.endsWith('/cancel')) return problem(409, 'MEMBERSHIP_REFUND_NOT_ALLOWED');
        return Response.json(preview());
      });
      await userEvent.click(await within(dialog).findByRole('checkbox', { name: /Reembolsar/ }));
      await userEvent.click(within(dialog).getByRole('button', { name: 'Suspender' }));
      expect(await screen.findByText('El reembolso ya no es posible. No se canceló nada.')).toBeInTheDocument();
      expect(calls.some((c) => c.method === 'PATCH')).toBe(false);
      expect(screen.getByRole('alertdialog')).toBeInTheDocument();
    });

    /** Responde cada ruta; `patch` y `cancel` configurables. */
    async function confirmWith(opts: { patch?: () => Response; cancel?: () => Response; refund?: boolean }) {
      const { calls, dialog } = await startSuspend(true, () => Response.json(preview()));
      vi.mocked(globalThis.fetch).mockImplementation(async (input, init) => {
        const url = String(input);
        calls.push({ url, method: init?.method });
        if (url.endsWith('/cancel-preview')) return Response.json(preview());
        if (url.endsWith('/cancel')) return opts.cancel ? opts.cancel() : Response.json({ member: {}, refund: 'DONE' });
        return opts.patch ? opts.patch() : Response.json({});
      });
      if (opts.refund !== false) await userEvent.click(await within(dialog).findByRole('checkbox', { name: /Reembolsar/ }));
      await userEvent.click(within(dialog).getByRole('button', { name: 'Suspender' }));
      return calls;
    }

    it('confirms the cancellation and refund when the suspension is saved', async () => {
      await confirmWith({});
      expect(await screen.findByText('Cobro cancelado y último pago reembolsado')).toBeInTheDocument();
    });

    it('tells the refund was not made and can be retried from Income when PayPal rejects it', async () => {
      await confirmWith({ cancel: () => Response.json({ member: {}, refund: 'FAILED' }) });
      expect(await screen.findByText(/PayPal no pudo hacer el reembolso\. Puedes reintentarlo desde Ingresos\./)).toBeInTheDocument();
    });

    it('says the subscription was cancelled and refunded but the suspension failed', async () => {
      await confirmWith({ patch: () => problem(500, 'INTERNAL') });
      expect(await screen.findByText(/Se canceló el cobro y se reembolsó el último pago, pero no se pudo suspender al usuario/)).toBeInTheDocument();
      expect(screen.queryByText('Cobro cancelado y último pago reembolsado')).toBeNull();
    });

    it('says nothing extra when no refund was asked and the suspension fails', async () => {
      await confirmWith({ patch: () => problem(500, 'INTERNAL'), refund: false });
      await screen.findByRole('alert');
      expect(screen.queryByText(/se reembolsó/)).toBeNull();
    });

    it('disables the refund with its explanation when it is blocked', async () => {
      const { dialog } = await startSuspend(true, () => Response.json(preview({ refundable: false, refundBlocked: 'ALREADY_REFUNDED' })));
      expect(await within(dialog).findByRole('checkbox', { name: /Reembolsar/ })).toBeDisabled();
      expect(within(dialog).getByText('El último pago ya se reembolsó.')).toBeInTheDocument();
    });

    it('does not mention a subscription when the user has none (preview 404)', async () => {
      const { dialog } = await startSuspend(true, () => problem(404, 'NOT_FOUND'));
      await waitFor(() => expect(within(dialog).queryByText(/Cargando/)).toBeNull());
      expect(within(dialog).queryByRole('checkbox')).toBeNull();
      expect(dialog).not.toHaveTextContent('suscripción');
    });
  });

  it('does not send status for a pending account', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json({}); });
    render(<UserDetail initial={detail({ status: 'PENDING' }, [])} roles={roles} canManage canManageRoles canManageMembership={false} />);
    expect(screen.getByText('La cuenta está pendiente de activación.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).not.toHaveProperty('status');
  });

  it('saves roles with PUT and the codes selected', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), method: init?.method, body: JSON.parse(String(init?.body)) }); return Response.json({ roles: ['admin', 'teacher'] }); });
    render(<UserDetail initial={detail()} roles={roles} canManage={false} canManageRoles canManageMembership={false} />);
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
    render(<UserDetail initial={detail()} roles={roles} canManage={false} canManageRoles canManageMembership={false} />);
    await userEvent.click(screen.getByRole('checkbox', { name: /Administrador/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar roles' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No puedes quitar el último administrador.');
  });
});
