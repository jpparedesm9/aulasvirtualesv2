import { groupsApi } from './api';

function stub(body: unknown = {}) {
  const calls: Array<{ method: string; url: string; body: unknown }> = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    calls.push({ method: String(init?.method ?? 'GET'), url: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return new Response(JSON.stringify(body), { status: 200 });
  });
  return calls;
}

describe('groupsApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lee paralelos, miembros, los propios y el acceso', async () => {
    const calls = stub([]);
    await groupsApi.list('c 1');
    await groupsApi.members('c1', 'g1');
    await groupsApi.mine('c1');
    await groupsApi.access('c1');
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
      'GET /bff/tenant/courses/c%201/groups',
      'GET /bff/tenant/courses/c1/groups/g1/members',
      'GET /bff/tenant/courses/c1/groups/mine',
      'GET /bff/tenant/courses/c1/groups/access',
    ]);
  });

  it('crea, edita y borra', async () => {
    const calls = stub();
    await groupsApi.create('c1', { name: 'A', idNumber: null, description: '' });
    await groupsApi.update('c1', 'g1', { name: 'B' });
    await groupsApi.remove('c1', 'g1');
    expect(calls).toEqual([
      { method: 'POST', url: '/bff/tenant/courses/c1/groups', body: { name: 'A', idNumber: null, description: '' } },
      { method: 'PATCH', url: '/bff/tenant/courses/c1/groups/g1', body: { name: 'B' } },
      { method: 'DELETE', url: '/bff/tenant/courses/c1/groups/g1', body: undefined },
    ]);
  });

  it('añade y quita miembros', async () => {
    const calls = stub([]);
    await groupsApi.addMembers('c1', 'g1', ['u1', 'u2']);
    await groupsApi.removeMember('c1', 'g1', 'u1');
    expect(calls[0]).toMatchObject({ method: 'POST', url: '/bff/tenant/courses/c1/groups/g1/members', body: { userIds: ['u1', 'u2'] } });
    expect(calls[1]).toMatchObject({ method: 'DELETE', url: '/bff/tenant/courses/c1/groups/g1/members/u1' });
  });

  it('cambia el modo con PUT .../groups/mode', async () => {
    const calls = stub({ mode: 'SEPARATE' });
    await expect(groupsApi.setMode('c1', 'SEPARATE')).resolves.toEqual({ mode: 'SEPARATE' });
    expect(calls[0]).toEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/groups/mode', body: { mode: 'SEPARATE' } });
  });
});
