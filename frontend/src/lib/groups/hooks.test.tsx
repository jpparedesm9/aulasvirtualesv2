import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import {
  groupAccessKey, groupMembersKey, groupsKey, myGroupsKey, useAddGroupMembers, useCreateGroup, useDeleteGroup, useGroupAccess, useGroupMembers, useGroups,
  useMyGroups, useRemoveGroupMember, useSetGroupMode, useUpdateGroup,
} from './hooks';

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}
const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200 });
const invalidated = (inv: { mock: { calls: unknown[][] } }) => inv.mock.calls.map((c) => (c[0] as { queryKey: unknown }).queryKey);

describe('hooks de paralelos', () => {
  afterEach(() => vi.restoreAllMocks());

  it('las claves son estables y cuelgan del curso', () => {
    expect(groupsKey('c1')).toEqual(['groups', 'c1']);
    expect(groupMembersKey('c1', 'g1')).toEqual(['groups', 'c1', 'members', 'g1']);
    expect(myGroupsKey('c1')).toEqual(['groups', 'c1', 'mine']);
    expect(groupAccessKey('c1')).toEqual(['groups', 'c1', 'access']);
  });

  it('useGroups lee la lista y respeta enabled', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json([{ id: 'g1', name: 'A' }]));
    const off = renderHook(() => useGroups('c1', { enabled: false }), { wrapper });
    expect(off.result.current.fetchStatus).toBe('idle');
    expect(spy).not.toHaveBeenCalled();
    const { result } = renderHook(() => useGroups('c1'), { wrapper });
    await waitFor(() => expect(result.current.data?.[0]?.name).toBe('A'));
  });

  it('lee miembros, propios y acceso', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json([]));
    renderHook(() => useGroupMembers('c1', 'g1'), { wrapper });
    renderHook(() => useMyGroups('c1'), { wrapper });
    renderHook(() => useGroupAccess('c1'), { wrapper });
    await waitFor(() => expect(spy).toHaveBeenCalledTimes(3));
    expect(spy.mock.calls.map((c) => String(c[0])).sort()).toEqual([
      '/bff/tenant/courses/c1/groups/access', '/bff/tenant/courses/c1/groups/g1/members', '/bff/tenant/courses/c1/groups/mine',
    ]);
  });

  it('las mutaciones invalidan paralelos y participantes', async () => {
    const mutations = [
      (r: ReturnType<typeof useCreateGroup>) => r.mutateAsync({ name: 'A', idNumber: null, description: '' }),
      (r: ReturnType<typeof useUpdateGroup>) => r.mutateAsync({ groupId: 'g1', input: { name: 'B' } }),
      (r: ReturnType<typeof useDeleteGroup>) => r.mutateAsync('g1'),
      (r: ReturnType<typeof useAddGroupMembers>) => r.mutateAsync({ groupId: 'g1', userIds: ['u1'] }),
      (r: ReturnType<typeof useRemoveGroupMember>) => r.mutateAsync({ groupId: 'g1', userId: 'u1' }),
    ] as const;
    const hooks = [useCreateGroup, useUpdateGroup, useDeleteGroup, useAddGroupMembers, useRemoveGroupMember];
    for (let i = 0; i < hooks.length; i++) {
      const { qc, wrapper } = setup();
      qc.setQueryData(groupsKey('c1'), []);
      qc.setQueryData(['participants', 'c1', 0], {});
      const inv = vi.spyOn(qc, 'invalidateQueries');
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({}));
      const { result } = renderHook(() => (hooks[i] as (id: string) => never)('c1'), { wrapper });
      await act(async () => { await (mutations[i] as (r: unknown) => Promise<unknown>)(result.current); });
      expect(invalidated(inv)).toEqual(expect.arrayContaining([groupsKey('c1'), ['participants', 'c1']]));
      expect(qc.getQueryState(groupsKey('c1'))?.isInvalidated).toBe(true);
      expect(qc.getQueryState(['participants', 'c1', 0])?.isInvalidated).toBe(true);
      vi.restoreAllMocks();
    }
  });

  it('cambiar el modo invalida además el curso y el acceso', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(['course', 'c1'], {});
    qc.setQueryData(groupAccessKey('c1'), {});
    const inv = vi.spyOn(qc, 'invalidateQueries');
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({ mode: 'SEPARATE' }));
    const { result } = renderHook(() => useSetGroupMode('c1'), { wrapper });
    await act(async () => { await result.current.mutateAsync('SEPARATE'); });
    expect(invalidated(inv)).toEqual(expect.arrayContaining([groupsKey('c1'), ['participants', 'c1'], ['course', 'c1'], groupAccessKey('c1')]));
    expect(qc.getQueryState(['course', 'c1'])?.isInvalidated).toBe(true);
  });
});
