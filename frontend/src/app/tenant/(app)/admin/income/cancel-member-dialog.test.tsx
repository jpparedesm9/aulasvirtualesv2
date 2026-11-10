import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import type { CancelPreview } from '@/lib/membership/types';
import { CancelMemberDialog } from './cancel-member-dialog';

const preview = (over: Partial<CancelPreview> = {}): CancelPreview => ({ cancellable: true, periodEnd: '2099-11-14T00:00:00Z', refundable: true, refundDebitCents: 1500, refundBlocked: null, ...over });
const row = { subscriptionId: 's1', userId: 'u1', displayName: 'Ana Pérez', email: 'ana@x.test', status: 'ACTIVE', source: 'PAYPAL', priceCents: 1500, currentPeriodEnd: '2099-11-14T00:00:00Z',
  cancelAtPeriodEnd: true, createdAt: '2026-10-14T00:00:00Z', cancelRequestedAt: '2026-11-10T00:00:00Z', cancelOrigin: 'ADMIN', cancelReasonCode: null, cancelReasonText: null, cancelPending: true };
const problem = (status: number, code: string, extra: object = {}) => Response.json({ status, code, detail: 'x', ...extra }, { status, headers: { 'content-type': 'application/problem+json' } });

interface Call { url: string; method?: string; body: unknown }
function mockApi(p: Response | CancelPreview, cancel: () => Response = () => Response.json({ member: row, refund: 'NONE' })) {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push({ url, method: init?.method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (url.endsWith('/cancel-preview')) return p instanceof Response ? p.clone() : Response.json(p);
    if (url.endsWith('/cancel')) return cancel();
    return Response.json({});
  });
  return calls;
}
function open(onOpenChange = vi.fn()) {
  render(<CancelMemberDialog open onOpenChange={onOpenChange} userId="u1" name="Ana Pérez" />);
  return onOpenChange;
}

describe('CancelMemberDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('shows the figure the refund will debit, formatted as the rest of the income view', async () => {
    mockApi(preview({ refundDebitCents: 1239 }));
    open();
    const box = await screen.findByRole('checkbox', { name: /Reembolsar el último pago/ });
    expect(box).toBeEnabled();
    expect(screen.getByRole('alertdialog')).toHaveTextContent(/12,39/);
  });

  it.each([
    ['NO_PAYMENT', 'Este miembro no tiene un pago que reembolsar.'],
    ['PERIOD_ENDED', 'El periodo que cubre el último pago ya terminó.'],
    ['ALREADY_REFUNDED', 'El último pago ya se reembolsó.'],
    ['INSUFFICIENT_BALANCE', 'Tu saldo disponible no alcanza para cubrir el reembolso.'],
  ] as const)('disables the refund with its explanation when blocked by %s', async (refundBlocked, text) => {
    mockApi(preview({ refundable: false, refundBlocked }));
    open();
    expect(await screen.findByRole('checkbox', { name: /Reembolsar el último pago/ })).toBeDisabled();
    expect(screen.getByText(text)).toBeInTheDocument();
  });

  it('cancels with no refund and no note by default and closes', async () => {
    const calls = mockApi(preview());
    const onOpenChange = open();
    await screen.findByRole('checkbox', { name: /Reembolsar/ });
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    await waitFor(() => expect(onOpenChange).toHaveBeenCalledWith(false));
    expect(calls.find((c) => c.url === '/bff/tenant/membership/members/u1/cancel')).toMatchObject({ method: 'POST', body: { refundLastPayment: false, note: null } });
  });

  it('sends the refund request and the note', async () => {
    const calls = mockApi(preview(), () => Response.json({ member: row, refund: 'DONE' }));
    open();
    await userEvent.click(await screen.findByRole('checkbox', { name: /Reembolsar/ }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Nota (opcional)' }), '  Pidió la baja por correo ');
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/members/u1/cancel'))).toBe(true));
    expect(calls.find((c) => c.url.endsWith('/members/u1/cancel'))?.body).toEqual({ refundLastPayment: true, note: 'Pidió la baja por correo' });
    expect(await screen.findByText('Suscripción cancelada y último pago reembolsado')).toBeInTheDocument();
  });

  it('limits the note to 500 characters', async () => {
    mockApi(preview());
    open();
    expect(await screen.findByRole('textbox', { name: 'Nota (opcional)' })).toHaveAttribute('maxlength', '500');
  });

  it('says so when PayPal rejected the refund but the cancellation is done', async () => {
    mockApi(preview(), () => Response.json({ member: row, refund: 'FAILED' }));
    const onOpenChange = open();
    await userEvent.click(await screen.findByRole('checkbox', { name: /Reembolsar/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    expect(await screen.findByText('Suscripción cancelada, pero PayPal no pudo hacer el reembolso')).toBeInTheDocument();
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  it('keeps the dialog open and explains when the refund is no longer allowed', async () => {
    mockApi(preview(), () => problem(409, 'MEMBERSHIP_REFUND_NOT_ALLOWED', { reason: 'ALREADY_REFUNDED' }));
    const onOpenChange = open();
    await userEvent.click(await screen.findByRole('checkbox', { name: /Reembolsar/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    expect(await screen.findByText('El reembolso ya no es posible. No se canceló nada.')).toBeInTheDocument();
    expect(onOpenChange).not.toHaveBeenCalledWith(false);
    expect(screen.getByRole('alertdialog')).toBeInTheDocument();
  });

  it('closes the dialog when there is nothing left to cancel (409 BILLING_STATE)', async () => {
    mockApi(preview(), () => problem(409, 'BILLING_STATE'));
    const onOpenChange = open();
    await screen.findByRole('checkbox', { name: /Reembolsar/ });
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar suscripción' }));
    expect(await screen.findByText('Este miembro ya no tiene nada que cancelar.')).toBeInTheDocument();
    await waitFor(() => expect(onOpenChange).toHaveBeenCalledWith(false));
  });

  it('still lets the administrator cancel when the preview cannot be loaded', async () => {
    const calls = mockApi(problem(500, 'INTERNAL'));
    open();
    expect(await screen.findByText('No pudimos consultar el reembolso.')).toBeInTheDocument();
    expect(screen.queryByRole('checkbox')).toBeNull();
    await userEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Cancelar suscripción' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/members/u1/cancel'))).toBe(true));
  });
});
