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
    await certificatesApi.save('c1', { participation: true, approval: false, minAttendancePercent: null, minGradePercent: 60, requireEndorsement: false });
    expect(calls).toEqual([
      { method: 'GET', url: '/bff/tenant/courses/c%201/certificate', body: undefined },
      { method: 'GET', url: '/bff/tenant/courses/c1/certificate/me', body: undefined },
      { method: 'PUT', url: '/bff/tenant/courses/c1/certificate', body: { participation: true, approval: false, minAttendancePercent: null, minGradePercent: 60, requireEndorsement: false } },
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
});
