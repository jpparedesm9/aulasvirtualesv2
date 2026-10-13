import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { progressKey } from '@/lib/progress/api';
import { ApiError } from '@/lib/api/problem';
import { assignmentKey, submissionsKey, useAssignment, useAssignmentLimits, useCreateAssignment, useGrade, useSubmissionDetail, useReturn, useSubmissions, useSubmit, useUpdateAssignment } from './hooks';
import type { SubmissionDto, SubmissionPageDto } from './types';

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}
const submission: SubmissionDto = { id: 's1', userId: 'u1', text: 'x', linkUrl: null, files: [], submittedAt: null, updatedAt: null, late: false, points: null, feedback: null, gradedAt: null };
const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200 });

describe('assignment hooks', () => {
  afterEach(() => vi.restoreAllMocks());

  it('useAssignment reads the assignment under its key', async () => {
    const { qc, wrapper } = setup();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({ itemId: 'i1', title: 'T' }));
    const { result } = renderHook(() => useAssignment('c1', 'i1'), { wrapper });
    await waitFor(() => expect(result.current.data?.title).toBe('T'));
    expect(qc.getQueryData(assignmentKey('c1', 'i1'))).toBeDefined();
  });

  it('useAssignmentLimits reads the effective cap of the course', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({ maxFileBytes: 26214400 }));
    const { result } = renderHook(() => useAssignmentLimits('c1'), { wrapper });
    await waitFor(() => expect(result.current.data?.maxFileBytes).toBe(26214400));
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/courses/c1/assignments/limits');
  });

  it('useSubmit invalidates the assignment, the material and the course progress', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(assignmentKey('c1', 'i1'), { itemId: 'i1' });
    qc.setQueryData(['material', 'c1', 'student'], {});
    qc.setQueryData(progressKey('c1'), {});
    const inv = vi.spyOn(qc, 'invalidateQueries');
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json(submission));
    const { result } = renderHook(() => useSubmit('c1', 'i1'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ text: 'x', assetIds: [] }); });
    const keys = inv.mock.calls.map((c) => c[0]?.queryKey);
    expect(keys).toEqual(expect.arrayContaining([assignmentKey('c1', 'i1'), ['material', 'c1'], progressKey('c1')]));
    expect(qc.getQueryState(progressKey('c1'))?.isInvalidated).toBe(true);
  });

  it('useUpdateAssignment invalidates the assignment and the material', async () => {
    const { qc, wrapper } = setup();
    const inv = vi.spyOn(qc, 'invalidateQueries');
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({ itemId: 'i1' }));
    const { result } = renderHook(() => useUpdateAssignment('c1', 'i1'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ title: 'N', openAt: null, dueAt: null, cutoffAt: null }); });
    const keys = inv.mock.calls.map((c) => c[0]?.queryKey);
    expect(keys).toEqual(expect.arrayContaining([assignmentKey('c1', 'i1'), ['material', 'c1']]));
  });

  it('useSubmit re-reads the assignment when the server says it is closed or locked', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(assignmentKey('c1', 'i1'), { itemId: 'i1' });
    for (const code of ['ASSIGNMENT_CLOSED', 'ASSIGNMENT_LOCKED']) {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(JSON.stringify({ status: 409, code }), { status: 409, headers: { 'content-type': 'application/problem+json' } }));
      const { result } = renderHook(() => useSubmit('c1', 'i1'), { wrapper });
      await act(async () => { await result.current.mutateAsync({ text: 'x', assetIds: [] }).catch((e: unknown) => { expect(e).toBeInstanceOf(ApiError); }); });
      expect(qc.getQueryState(assignmentKey('c1', 'i1'))?.isInvalidated).toBe(true);
      qc.setQueryData(assignmentKey('c1', 'i1'), { itemId: 'i1' });
      vi.restoreAllMocks();
    }
  });

  it('useCreateAssignment posts under the section and refreshes the material and progress', async () => {
    const { qc, wrapper } = setup();
    const inv = vi.spyOn(qc, 'invalidateQueries');
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => { calls.push(`${init?.method} ${String(url)}`); return json({ itemId: 'i9' }); });
    const { result } = renderHook(() => useCreateAssignment('c1'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ sectionId: 's1', input: { title: 'T', instructions: 'x', acceptFiles: true, acceptText: false, acceptLink: false, maxPoints: 10 } }); });
    expect(calls).toEqual(['POST /bff/tenant/courses/c1/assignments/sections/s1']);
    const keys = inv.mock.calls.map((c) => c[0]?.queryKey);
    expect(keys).toEqual(expect.arrayContaining([['assignment', 'c1'], ['material', 'c1'], progressKey('c1')]));
  });

  it('useSubmissionDetail fetches only with a user id', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({ displayName: 'Ana', submission, files: [] }));
    const off = renderHook(() => useSubmissionDetail('c1', 'i1', null), { wrapper });
    expect(off.result.current.fetchStatus).toBe('idle');
    expect(spy).not.toHaveBeenCalled();
    const on = renderHook(() => useSubmissionDetail('c1', 'i1', 'u1'), { wrapper });
    await waitFor(() => expect(on.result.current.data?.displayName).toBe('Ana'));
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/courses/c1/assignments/i1/submissions/u1');
  });

  it('useSubmissions follows the cursor and keys by status', async () => {
    const { qc, wrapper } = setup();
    const urls: string[] = [];
    const pages: SubmissionPageDto[] = [
      { items: [{ userId: 'u1', displayName: 'Ana', status: 'SUBMITTED', submittedAt: null, points: null }], nextCursor: 'c2' },
      { items: [{ userId: 'u2', displayName: 'Beto', status: 'GRADED', submittedAt: null, points: 9 }], nextCursor: null },
    ];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => { urls.push(String(url)); return json(pages[urls.length - 1]); });
    const { result } = renderHook(() => useSubmissions('c1', 'i1', 'SUBMITTED'), { wrapper });
    await waitFor(() => expect(result.current.data?.pages).toHaveLength(1));
    expect(result.current.hasNextPage).toBe(true);
    await act(async () => { await result.current.fetchNextPage(); });
    await waitFor(() => expect(result.current.data?.pages).toHaveLength(2));
    expect(urls).toEqual(['/bff/tenant/courses/c1/assignments/i1/submissions?status=SUBMITTED', '/bff/tenant/courses/c1/assignments/i1/submissions?status=SUBMITTED&cursor=c2']);
    expect(qc.getQueryData(submissionsKey('c1', 'i1', 'SUBMITTED'))).toBeDefined();
  });

  it('useGrade and useReturn refresh everything hanging from the assignment', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(submissionsKey('c1', 'i1', null), { pages: [], pageParams: [] });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json(submission));
    const g = renderHook(() => useGrade('c1', 'i1', 'u1'), { wrapper });
    await act(async () => { await g.result.current.mutateAsync({ points: 8, feedback: null }); });
    expect(qc.getQueryState(submissionsKey('c1', 'i1', null))?.isInvalidated).toBe(true);
    qc.setQueryData(submissionsKey('c1', 'i1', null), { pages: [], pageParams: [] });
    const r = renderHook(() => useReturn('c1', 'i1', 'u1'), { wrapper });
    await act(async () => { await r.result.current.mutateAsync(); });
    expect(qc.getQueryState(submissionsKey('c1', 'i1', null))?.isInvalidated).toBe(true);
  });
});
