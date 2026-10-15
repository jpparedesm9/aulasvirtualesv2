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
});
