import { periodsApi } from './api';

function stub(body: unknown = {}) {
  const calls: Array<{ method: string; url: string; body: unknown }> = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    calls.push({ method: String(init?.method ?? 'GET'), url: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return new Response(JSON.stringify(body), { status: 200 });
  });
  return calls;
}

describe('periodsApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lista los periodos', async () => {
    const calls = stub([]);
    await periodsApi.list();
    expect(calls).toEqual([{ method: 'GET', url: '/bff/tenant/periods', body: undefined }]);
  });

  it('crea, edita, cambia el estado y borra', async () => {
    const calls = stub();
    await periodsApi.create({ name: '2026', startsOn: '2026-03-01' });
    await periodsApi.update('p 1', { clearDates: true });
    await periodsApi.setStatus('p1', 'CLOSED');
    await periodsApi.remove('p1');
    expect(calls).toEqual([
      { method: 'POST', url: '/bff/tenant/periods', body: { name: '2026', startsOn: '2026-03-01' } },
      { method: 'PATCH', url: '/bff/tenant/periods/p%201', body: { clearDates: true } },
      { method: 'PUT', url: '/bff/tenant/periods/p1/status', body: { status: 'CLOSED' } },
      { method: 'DELETE', url: '/bff/tenant/periods/p1', body: undefined },
    ]);
  });
});
