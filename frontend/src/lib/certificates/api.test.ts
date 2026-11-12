import { certificatesApi } from './api';

function stub(body: unknown = {}) {
  const calls: Array<{ method: string; url: string; body: unknown }> = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    calls.push({ method: String(init?.method ?? 'GET'), url: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return new Response(JSON.stringify(body), { status: 200 });
  });
  return calls;
}

describe('certificatesApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lee la configuración, «Tu certificado» y guarda', async () => {
    const calls = stub();
    await certificatesApi.settings('c 1');
    await certificatesApi.me('c1');
    await certificatesApi.save('c1', { participation: true, approval: false, minAttendancePercent: null, minGradePercent: 60, requireEndorsement: false, templateId: 't1' });
    expect(calls).toEqual([
      { method: 'GET', url: '/bff/tenant/courses/c%201/certificate', body: undefined },
      { method: 'GET', url: '/bff/tenant/courses/c1/certificate/me', body: undefined },
      { method: 'PUT', url: '/bff/tenant/courses/c1/certificate', body: { participation: true, approval: false, minAttendancePercent: null, minGradePercent: 60, requireEndorsement: false, templateId: 't1' } },
    ]);
  });

  it('la lista lleva group y state solo si se filtra', async () => {
    const calls = stub({ restricted: false, rows: [] });
    await certificatesApi.participants('c1', { group: null, state: 'all' });
    await certificatesApi.participants('c1', { group: 'g1', state: 'qualified' });
    await certificatesApi.participants('c1', { group: 'none', state: 'all' });
    expect(calls.map((c) => c.url)).toEqual([
      '/bff/tenant/courses/c1/certificate/participants',
      '/bff/tenant/courses/c1/certificate/participants?group=g1&state=qualified',
      '/bff/tenant/courses/c1/certificate/participants?group=none',
    ]);
  });

  it('da visto bueno con el cuerpo del servidor', async () => {
    const calls = stub({ changed: 1 });
    expect(await certificatesApi.endorse('c1', ['u1'], true)).toEqual({ changed: 1 });
    expect(calls[0]).toEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/certificate/endorsements', body: { userIds: ['u1'], endorsed: true } });
  });

  it('emite a mano, regenera y lee la orden', async () => {
    const calls = stub({ id: 'k1' });
    await certificatesApi.issue('c1', { userId: 'u1', type: 'APPROVAL', note: 'x' });
    await certificatesApi.regenerate('c1', 'k 1');
    await certificatesApi.order('c1', 'o1');
    expect(calls).toEqual([
      { method: 'POST', url: '/bff/tenant/courses/c1/certificate/issue', body: { userId: 'u1', type: 'APPROVAL', note: 'x' } },
      { method: 'POST', url: '/bff/tenant/courses/c1/certificate/certificates/k%201/regenerate', body: undefined },
      { method: 'GET', url: '/bff/tenant/courses/c1/certificate/orders/o1', body: undefined },
    ]);
  });

  it('parte las órdenes en bloques de 500 personas; sin personas, una sola', async () => {
    const calls: unknown[] = [];
    let n = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { calls.push(JSON.parse(String(init?.body))); return Response.json({ orderId: `o${++n}` }, { status: 202 }); });
    const ids = await certificatesApi.createOrders('c1', 'REGENERATE', Array.from({ length: 1100 }, (_, i) => `u${i}`));
    expect(ids).toEqual(['o1', 'o2', 'o3']);
    expect((calls as Array<{ userIds: string[] }>).map((c) => c.userIds.length)).toEqual([500, 500, 100]);
    expect(await certificatesApi.createOrders('c1', 'ISSUE_QUALIFIED')).toEqual(['o4']);
    expect(calls[3]).toEqual({ kind: 'ISSUE_QUALIFIED' });
  });
});
