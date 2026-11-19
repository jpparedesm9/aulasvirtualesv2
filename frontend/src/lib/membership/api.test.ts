import { membershipApi } from './api';

describe('membershipApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('posts the public join through the BFF', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/a', confirmationSent: false }));
    const r = await membershipApi.join({ displayName: 'Ana', email: 'ana@x.test', password: 'ClaveSocia123', locale: 'es' });
    expect(r.approvalUrl).toBe('https://paypal.test/a');
    expect(spy.mock.calls[0]![0]).toBe('/bff/public/membership/join');
  });

  it('a rejected confirmation token is an error, not a trip to /login', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 401, code: 'TOKEN_INVALID', detail: 'x' }),
      { status: 401, headers: { 'content-type': 'application/problem+json' } }));
    await expect(membershipApi.confirm('bad')).rejects.toMatchObject({ code: 'TOKEN_INVALID' });
    expect(spy).toHaveBeenCalledTimes(1);   // sin refresco
  });

  it('builds the members query', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ content: [], totalElements: 0, page: 1, size: 20 }));
    await membershipApi.members({ page: 1, size: 20, status: 'ACTIVE' });
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/members?page=1&size=20&status=ACTIVE');
  });

  it('records the PayPal return anonymously', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 'ACTIVE', accountReady: true }));
    const r = await membershipApi.afterReturn('s1');
    expect(r.accountReady).toBe(true);
    expect(spy.mock.calls[0]![0]).toBe('/bff/public/membership/return');
    expect((spy.mock.calls[0]![1] as RequestInit).method).toBe('POST');
    expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({ subscriptionId: 's1' }));
  });

  it('joins with the current session', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false }));
    await membershipApi.joinSignedIn();
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/join');
    expect((spy.mock.calls[0]![1] as RequestInit).method).toBe('POST');
  });

  it('sends the chosen provider in the public join and in the signed-in join, and nothing when none is chosen', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false, payUrl: '/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Funirse%2Fretorno' }));
    const r = await membershipApi.join({ displayName: 'Ana', email: 'ana@x.test', password: 'ClaveSocia123', locale: 'es', provider: 'PAGOPLUX' });
    expect(r.payUrl).toBe('/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Funirse%2Fretorno');
    expect(JSON.parse(String((spy.mock.calls[0]![1] as RequestInit).body))).toEqual({ displayName: 'Ana', email: 'ana@x.test', password: 'ClaveSocia123', locale: 'es', provider: 'PAGOPLUX' });
    await membershipApi.joinSignedIn('PAGOPLUX');
    expect(spy.mock.calls[1]![0]).toBe('/bff/tenant/membership/join');
    expect((spy.mock.calls[1]![1] as RequestInit).body).toBe(JSON.stringify({ provider: 'PAGOPLUX' }));
    await membershipApi.joinSignedIn();
    expect((spy.mock.calls[2]![1] as RequestInit).body).toBe(JSON.stringify({}));
  });

  it('renews a PagoPlux membership with POST me/renew and gets the payment route', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', payUrl: '/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Fprofile%2Fmembership' }));
    const r = await membershipApi.renew();
    expect(r.payUrl).toBe('/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Fprofile%2Fmembership');
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/me/renew');
    expect((spy.mock.calls[0]![1] as RequestInit).method).toBe('POST');
  });

  it('updates the offer with PUT', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({}));
    const body = { enabled: true, priceCents: 1500, title: 'T', benefits: null };
    await membershipApi.updateOffer(body);
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/offer');
    expect((spy.mock.calls[0]![1] as RequestInit).method).toBe('PUT');
    expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify(body));
  });

  it('builds the payments query', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ content: [], totalElements: 0, page: 2, size: 10 }));
    await membershipApi.payments({ page: 2, size: 10 });
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/payments?page=2&size=10');
  });

  it('omits the status filter when none is given', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ content: [], totalElements: 0, page: 0, size: 20 }));
    await membershipApi.members({ page: 0, size: 20 });
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/members?page=0&size=20');
  });

  it('cancels my own membership with an optional reason', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({}));
    await membershipApi.cancel({ reasonCode: 'PRICE', reasonText: 'caro' });
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/me/cancel');
    expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({ reasonCode: 'PRICE', reasonText: 'caro' }));
    await membershipApi.cancel();
    expect((spy.mock.calls[1]![1] as RequestInit).body).toBe(JSON.stringify({}));
  });

  it('asks to keep the cancelled subscription and gets the PayPal link', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ approveUrl: 'https://www.paypal.com/x' }));
    const r = await membershipApi.keep();
    expect(r.approveUrl).toBe('https://www.paypal.com/x');
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/me/keep');
    expect((spy.mock.calls[0]![1] as RequestInit).method).toBe('POST');
  });

  it('previews and performs the administrator cancellation of a member', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({}));
    await membershipApi.cancelPreview('u 1');
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/members/u%201/cancel-preview');
    await membershipApi.cancelMember('u1', { refundLastPayment: true, note: 'n' });
    expect(spy.mock.calls[1]![0]).toBe('/bff/tenant/membership/members/u1/cancel');
    expect((spy.mock.calls[1]![1] as RequestInit).method).toBe('POST');
    expect((spy.mock.calls[1]![1] as RequestInit).body).toBe(JSON.stringify({ refundLastPayment: true, note: 'n' }));
  });
});
