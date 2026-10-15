import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { MemberView, MyMembership } from '@/lib/membership/types';
import { MyMembershipView } from './my-membership';

const offer = { enabled: true, priceCents: 1500, title: 'Comunidad', benefits: null, courses: [] };
const sub = (over: Partial<MemberView> = {}): MemberView => ({ id: 's1', status: 'ACTIVE', source: 'PAYPAL', priceCents: 1500, currentPeriodEnd: '2099-11-14T00:00:00Z', cancelAtPeriodEnd: false, ...over });
const mine = (subscription: MemberView | null, enabled = true): MyMembership => ({ offer: { ...offer, enabled }, subscription });

describe('MyMembershipView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('shows an active paid membership and cancels its renewal', async () => {
    let cancelled = false;   // el backend recuerda la baja: la relectura tras invalidar ya la trae
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => {
      if (String(url).endsWith('/me/cancel')) cancelled = true;
      return Response.json(mine(sub({ cancelAtPeriodEnd: cancelled })));
    });
    const { container } = render(<MyMembershipView initial={mine(sub())} locale="es" />);
    expect(screen.getByText('Activa')).toBeInTheDocument();
    expect(screen.getByText(/15,00/)).toBeInTheDocument();
    expect(screen.getByText('Próximo cobro')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar la renovación' }));
    const dialog = await screen.findByRole('alertdialog', { name: '¿Cancelar la renovación?' });
    expect(dialog).toHaveTextContent(/Conservas el acceso hasta el 14 de noviembre de 2099/);
    await userEvent.click(await screen.findByRole('button', { name: 'Sí, cancelar' }));
    expect(await screen.findByText('No se renovará: conservas el acceso hasta la fecha de fin.')).toBeInTheDocument();
    expect(screen.getByText('Termina el')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancelar la renovación' })).toBeNull();
    expect(spy.mock.calls.some(([u, init]) => String(u) === '/bff/tenant/membership/me/cancel' && init?.method === 'POST')).toBe(true);
  });

  it('closes the confirmation with Escape without cancelling', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar la renovación' }));
    await screen.findByRole('alertdialog');
    await userEvent.keyboard('{Escape}');
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(spy).not.toHaveBeenCalled();
  });

  it('a free membership leaves right away and says so', async () => {
    render(<MyMembershipView initial={mine(sub({ source: 'FREE', priceCents: 0, currentPeriodEnd: null }))} locale="es" />);
    expect(screen.getByText('Gratuita')).toBeInTheDocument();
    expect(screen.queryByText('Próximo cobro')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Darme de baja' }));
    expect(await screen.findByText(/Perderás el acceso a los cursos ahora mismo/)).toBeInTheDocument();
  });

  it('shows the contracted price, not the current offer price', () => {
    render(<MyMembershipView initial={{ offer: { ...offer, priceCents: 3000 }, subscription: sub({ priceCents: 1500 }) }} locale="es" />);
    expect(screen.getByText(/15,00/)).toBeInTheDocument();
    expect(screen.queryByText(/30,00/)).toBeNull();
  });

  it('without a membership invites to join when the sale is open', () => {
    render(<MyMembershipView initial={mine(null)} locale="es" />);
    expect(screen.getByText('No tienes una membresía activa.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Unirme' })).toHaveAttribute('href', '/unirse');
  });

  it('an expired membership invites to sign up again when the sale is open', () => {
    render(<MyMembershipView initial={mine(sub({ status: 'EXPIRED' }))} locale="es" />);
    expect(screen.getByRole('link', { name: 'Volver a inscribirme' })).toHaveAttribute('href', '/unirse');
  });

  it('an expired membership with the sale closed just says so', () => {
    render(<MyMembershipView initial={mine(sub({ status: 'EXPIRED' }), false)} locale="es" />);
    expect(screen.getByText('Esta institución no ofrece membresías por ahora.')).toBeInTheDocument();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('a pending sign-up offers to resume it and a past-due one warns', () => {
    const { unmount } = render(<MyMembershipView initial={mine(sub({ status: 'PENDING', currentPeriodEnd: null }))} locale="es" />);
    expect(screen.getByRole('link', { name: 'Retomar mi alta' })).toHaveAttribute('href', '/unirse');
    unmount();
    render(<MyMembershipView initial={mine(sub({ status: 'PAST_DUE' }))} locale="es" />);
    expect(screen.getByText(/PayPal no pudo cobrar la renovación/)).toBeInTheDocument();
  });

  it('a stale cancel (409) closes the dialog and a failed refresh offers retry', async () => {
    let reads = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => {
      if (String(url).endsWith('/me/cancel')) return Response.json({ status: 409, code: 'BILLING_STATE', detail: 'x' }, { status: 409 });
      reads += 1;
      return reads === 1 ? Response.json({ status: 500, code: 'INTERNAL', detail: 'boom' }, { status: 500 }) : Response.json(mine(sub({ cancelAtPeriodEnd: true })));
    });
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar la renovación' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Sí, cancelar' }));
    expect(await screen.findByText('No pudimos actualizar el estado de tu membresía.')).toBeInTheDocument();
    expect(screen.queryByRole('alertdialog')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText('No se renovará: conservas el acceso hasta la fecha de fin.')).toBeInTheDocument();
    expect(screen.queryByText('No pudimos actualizar el estado de tu membresía.')).toBeNull();
  });

  it('any other cancel failure keeps the dialog open to retry', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 500, code: 'INTERNAL', detail: 'boom' }, { status: 500 }));
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar la renovación' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Sí, cancelar' }));
    expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
  });
});
