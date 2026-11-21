import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import type { MemberView, MyMembership } from '@/lib/membership/types';
import { goToPayPal } from '@/lib/membership/approval';
import { MyMembershipView } from './my-membership';

vi.mock('@/lib/membership/approval', () => ({ goToPayPal: vi.fn() }));

const offer = { enabled: true, priceCents: 1500, title: 'Comunidad', benefits: null, courses: [], pagoPluxEnabled: false, paypalConfigured: true, pagoPluxTaxIncluded: false };
const sub = (over: Partial<MemberView> = {}): MemberView => ({ id: 's1', status: 'ACTIVE', source: 'PAYPAL', priceCents: 1500, currentPeriodEnd: '2099-11-14T00:00:00Z', cancelAtPeriodEnd: false,
  cancelRequestedAt: null, cancelOrigin: null, cancelReasonCode: null, cancelReasonText: null, keepAvailable: false, keepPriceCents: null, successor: null, ...over });
const mine = (subscription: MemberView | null, enabled = true): MyMembership => ({ offer: { ...offer, enabled }, subscription });
/** La línea de datos de facturación lee sus perfiles por su cuenta: estas pruebas miran solo lo que toca a la membresía. */
const isProfilesRead = (url: unknown) => String(url).includes('billing-profiles');
const membershipCalls = (spy: { mock: { calls: unknown[][] } }) => spy.mock.calls.filter(([u]) => !isProfilesRead(u));

describe('MyMembershipView', () => {
  afterEach(() => { vi.restoreAllMocks(); vi.mocked(goToPayPal).mockClear(); window.history.replaceState(null, '', '/'); });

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
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    const dialog = await screen.findByRole('alertdialog', { name: '¿Cancelar tu suscripción?' });
    expect(dialog).toHaveTextContent(/Conservas el acceso hasta el 14 de noviembre de 2099/);
    await userEvent.click(await screen.findByRole('button', { name: 'Sí, cancelar' }));
    expect(await screen.findByText('No se renovará: conservas el acceso hasta la fecha de fin.')).toBeInTheDocument();
    expect(screen.getByText('Termina el')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancelar suscripción' })).toBeNull();
    expect(spy.mock.calls.some(([u, init]) => String(u) === '/bff/tenant/membership/me/cancel' && init?.method === 'POST')).toBe(true);
  });

  it('closes the confirmation with Escape without cancelling', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    await screen.findByRole('alertdialog');
    await userEvent.keyboard('{Escape}');
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(membershipCalls(spy)).toHaveLength(0);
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
      if (isProfilesRead(url)) return Response.json({ profiles: [], canSave: true, max: 5 });
      if (String(url).endsWith('/me/cancel')) return Response.json({ status: 409, code: 'BILLING_STATE', detail: 'x' }, { status: 409 });
      reads += 1;
      return reads === 1 ? Response.json({ status: 500, code: 'INTERNAL', detail: 'boom' }, { status: 500 }) : Response.json(mine(sub({ cancelAtPeriodEnd: true })));
    });
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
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
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Sí, cancelar' }));
    expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
  });

  it('cancelling without picking a reason takes two clicks and sends an empty body', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      if (String(url).endsWith('/me/cancel')) bodies.push(JSON.parse(String(init?.body)));
      return Response.json(mine(sub({ cancelAtPeriodEnd: true })));
    });
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('No se te volverá a cobrar. Conservas el acceso hasta el 14 de noviembre de 2099.');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Sí, cancelar' }));
    await waitFor(() => expect(bodies).toEqual([{}]));
  });

  it('sends the reason and the free text when the member gives them', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      if (String(url).endsWith('/me/cancel')) bodies.push(JSON.parse(String(init?.body)));
      return Response.json(mine(sub({ cancelAtPeriodEnd: true })));
    });
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    const dialog = await screen.findByRole('alertdialog');
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Motivo (opcional)' }));
    await userEvent.click(await screen.findByRole('option', { name: 'El precio' }));
    await userEvent.type(within(dialog).getByRole('textbox', { name: 'Cuéntanos más (opcional)' }), 'Es caro');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Sí, cancelar' }));
    await waitFor(() => expect(bodies).toEqual([{ reasonCode: 'PRICE', reasonText: 'Es caro' }]));
  });

  it('limits the free text to 500 characters', async () => {
    vi.spyOn(globalThis, 'fetch');
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    expect(await screen.findByRole('textbox', { name: 'Cuéntanos más (opcional)' })).toHaveAttribute('maxlength', '500');
  });

  it('a cancelled subscription shows its end date and offers to keep it, not to cancel again', () => {
    const cancelled = sub({ cancelAtPeriodEnd: true, cancelRequestedAt: '2099-10-01T00:00:00Z', cancelOrigin: 'SELF', keepAvailable: true, keepPriceCents: 1500 });
    render(<MyMembershipView initial={mine(cancelled)} locale="es" />);
    expect(screen.getByText('Termina el')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Mantener mi suscripción' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancelar suscripción' })).toBeNull();
  });

  it('does not offer to keep when the backend says it is not available', () => {
    render(<MyMembershipView initial={mine(sub({ cancelAtPeriodEnd: true, keepAvailable: false }))} locale="es" />);
    expect(screen.queryByRole('button', { name: 'Mantener mi suscripción' })).toBeNull();
  });

  it('warns before PayPal that the approval is needed again, with the first charge date, and then goes to PayPal', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => { calls.push(String(url)); return Response.json({ approveUrl: 'https://www.paypal.com/approve' }); });
    render(<MyMembershipView initial={mine(sub({ cancelAtPeriodEnd: true, keepAvailable: true, keepPriceCents: 1500 }))} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Mantener mi suscripción' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('Tendrás que aprobarla de nuevo en PayPal.');
    expect(dialog).toHaveTextContent('Tu primer cobro será el 14 de noviembre de 2099.');
    expect(dialog).not.toHaveTextContent('El precio ahora es');
    expect(goToPayPal).not.toHaveBeenCalled();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Continuar a PayPal' }));
    await waitFor(() => expect(goToPayPal).toHaveBeenCalledWith('https://www.paypal.com/approve'));
    expect(calls).toContain('/bff/tenant/membership/me/keep');
  });

  it('tells the new price when it changed since the member subscribed', async () => {
    render(<MyMembershipView initial={mine(sub({ priceCents: 1500, cancelAtPeriodEnd: true, keepAvailable: true, keepPriceCents: 2000 }))} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Mantener mi suscripción' }));
    expect(await screen.findByRole('alertdialog')).toHaveTextContent(/El precio ahora es 20,00.*al mes/);
  });

  it('a failed keep leaves the member in the page with an error', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 409, code: 'BILLING_STATE', detail: 'x' }, { status: 409 }));
    render(<MyMembershipView initial={mine(sub({ cancelAtPeriodEnd: true, keepAvailable: true, keepPriceCents: 1500 }))} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Mantener mi suscripción' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Continuar a PayPal' }));
    expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(goToPayPal).not.toHaveBeenCalled();
  });

  it('with an approved successor says it continues and still allows cancelling', () => {
    const withSuccessor = sub({ cancelAtPeriodEnd: true, successor: { status: 'ACTIVE', priceCents: 1500, firstChargeAt: '2099-11-14T00:00:00Z' } });
    render(<MyMembershipView initial={mine(withSuccessor)} locale="es" />);
    expect(screen.getByText('Tu suscripción continúa. Primer cobro el 14 de noviembre de 2099.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Mantener mi suscripción' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Cancelar suscripción' })).toBeInTheDocument();
  });

  it('on return from PayPal confirms the successor and refreshes the view', async () => {
    const calls: { url: string; body: string }[] = [];
    let confirmed = false;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      calls.push({ url: String(url), body: String(init?.body ?? '') });
      if (String(url) === '/bff/public/membership/return') { confirmed = true; return Response.json({ status: 'ACTIVE', accountReady: true }); }
      return Response.json(mine(sub({ cancelAtPeriodEnd: true, successor: confirmed ? { status: 'ACTIVE', priceCents: 1500, firstChargeAt: '2099-11-14T00:00:00Z' } : null })));
    });
    render(<MyMembershipView initial={mine(sub({ cancelAtPeriodEnd: true, keepAvailable: true, keepPriceCents: 1500 }))} locale="es" returnSubscriptionId="s2" />);
    expect(await screen.findByText('Tu suscripción continúa. Primer cobro el 14 de noviembre de 2099.')).toBeInTheDocument();
    expect(calls.find((c) => c.url === '/bff/public/membership/return')?.body).toBe(JSON.stringify({ subscriptionId: 's2' }));
    expect(calls.filter((c) => c.url === '/bff/public/membership/return')).toHaveLength(1);
  });

  it('without a return parameter does not call the public return endpoint', () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    expect(membershipCalls(spy)).toHaveLength(0);
  });
});

describe('MyMembershipView · filas PagoPlux (prepago)', () => {
  const prepaid = (over: Partial<MemberView> = {}) => sub({ source: 'PAGOPLUX', ...over });
  const PAY_URL = '/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Fprofile%2Fmembership';
  afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); window.history.replaceState(null, '', '/'); });

  it('renewButtonForPagoPluxRows: POSTs the renewal and goes to the payment route with a full navigation', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ subscriptionId: 's1', payUrl: PAY_URL }));   // una respuesta nueva por llamada: la lectura de perfiles también pasa por aquí
    const { container } = render(<MyMembershipView initial={mine(prepaid())} locale="es" />);
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Renovar' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith(PAY_URL));
    const [url, init] = membershipCalls(spy)[0] as [string, RequestInit];
    expect(url).toBe('/bff/tenant/membership/me/renew');
    expect(init?.method).toBe('POST');
    expect(goToPayPal).not.toHaveBeenCalled();
  });

  it('shows the paid-until date instead of the next charge, and the contracted price', () => {
    render(<MyMembershipView initial={mine(prepaid())} locale="es" />);
    expect(screen.getByText('Pagada hasta')).toBeInTheDocument();
    expect(screen.getByText('14 de noviembre de 2099')).toBeInTheDocument();
    expect(screen.queryByText('Próximo cobro')).toBeNull();
    expect(screen.getByText(/15,00/)).toBeInTheDocument();
  });

  it('noKeepForPagoPluxRows: a cancelled prepaid row never offers «Mantener», even if the backend says keepAvailable', () => {
    render(<MyMembershipView initial={mine(prepaid({ cancelAtPeriodEnd: true, cancelRequestedAt: '2099-10-01T00:00:00Z', cancelOrigin: 'SELF', keepAvailable: true, keepPriceCents: 1500 }))} locale="es" />);
    expect(screen.queryByRole('button', { name: 'Mantener mi suscripción' })).toBeNull();
    expect(screen.getByText('Termina el')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Renovar' })).toBeInTheDocument();
  });

  it('PayPal rows keep «Mantener» and have no «Renovar»', () => {
    render(<MyMembershipView initial={mine(sub({ cancelAtPeriodEnd: true, keepAvailable: true, keepPriceCents: 1500 }))} locale="es" />);
    expect(screen.getByRole('button', { name: 'Mantener mi suscripción' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Renovar' })).toBeNull();
  });

  it('cancelling keeps the access until the end of what was paid and says so', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      if (String(url).endsWith('/me/cancel')) bodies.push(JSON.parse(String(init?.body)));
      return Response.json(mine(prepaid({ cancelAtPeriodEnd: true })));
    });
    render(<MyMembershipView initial={mine(prepaid())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('Conservas el acceso hasta el 14 de noviembre de 2099.');
    expect(dialog).not.toHaveTextContent('ahora mismo');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Sí, cancelar' }));
    await waitFor(() => expect(bodies).toEqual([{}]));
  });

  it('a failed renewal keeps the member in the page with an error and does not navigate', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 409, code: 'MEMBERSHIP_EXISTS', detail: 'x' }, { status: 409 }));
    render(<MyMembershipView initial={mine(prepaid())} locale="es" />);
    await userEvent.click(screen.getByRole('button', { name: 'Renovar' }));
    expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(assign).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Renovar' })).toBeEnabled();
  });

  it('a pending PagoPlux sign-up does not talk about PayPal and still offers to resume it', () => {
    render(<MyMembershipView initial={mine(prepaid({ status: 'PENDING', currentPeriodEnd: null }))} locale="es" />);
    expect(screen.getByText(/Tu alta está esperando el pago/)).toBeInTheDocument();
    expect(screen.queryByText(/PayPal/)).toBeNull();
    expect(screen.getByRole('link', { name: 'Retomar mi alta' })).toHaveAttribute('href', '/unirse');
    expect(screen.queryByRole('button', { name: 'Renovar' })).toBeNull();
  });
});

describe('MyMembershipView · datos de facturación guardados', () => {
  afterEach(() => vi.restoreAllMocks());
  const profile = { id: 'p1', label: null, isDefault: true, readable: true, data: { idType: 'CEDULA', identification: '1710034065', name: 'Ana Pérez', address: 'Av. Siempre Viva 1', phone: '0999999999', email: 'ana@example.com' }, updatedAt: '2026-11-01T00:00:00Z' };
  const reading = (body: () => Response) => vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => (isProfilesRead(url) ? body() : Response.json(mine(sub()))));

  it('profilesLineOnlyWithSavedProfiles: it shows with a PERSONAL profile and «Gestionar» opens the manager', async () => {
    const spy = reading(() => Response.json({ profiles: [profile], canSave: true, max: 5 }));
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    expect(await screen.findByText(/Datos de facturación guardados: 1/)).toBeInTheDocument();
    expect(spy.mock.calls.some(([u]) => String(u) === '/bff/tenant/billing-profiles?scope=PERSONAL')).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    expect(await screen.findByRole('dialog', { name: 'Datos de facturación guardados' })).toBeInTheDocument();
  });

  it('profilesLineOnlyWithSavedProfiles: with no profile there is no line', async () => {
    const spy = reading(() => Response.json({ profiles: [], canSave: true, max: 5 }));
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await waitFor(() => expect(spy.mock.calls.some(([u]) => isProfilesRead(u))).toBe(true));
    await new Promise((r) => setTimeout(r, 20));
    expect(screen.queryByText(/Datos de facturación guardados/)).toBeNull();
  });

  it.each([[403], [500]])('no line and no error when the read fails with %i', async (status) => {
    const spy = reading(() => Response.json({ status, code: 'X', detail: 'x' }, { status }));
    render(<MyMembershipView initial={mine(sub())} locale="es" />);
    await waitFor(() => expect(spy.mock.calls.some(([u]) => isProfilesRead(u))).toBe(true));
    await new Promise((r) => setTimeout(r, 20));
    expect(screen.queryByText(/Datos de facturación guardados/)).toBeNull();
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
