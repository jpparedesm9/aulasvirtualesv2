import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { activityByItemKey, useActivityByItem, useCreateActivity, useUpdateActivity } from './activity';
import type { ActivityDto } from './types';

const activity = (over: Partial<ActivityDto> = {}): ActivityDto => ({ spaceId: 's9', itemId: 'i1', courseId: 'c1', title: 'Debate', prompt: 'Consigna', policy: 'OPEN', acceptAnswers: false,
  dueAt: null, closeAt: null, state: 'OPEN', myTopics: 0, myReplies: 0,
  space: { courseId: 'c1', spaceId: 's9', kind: 'ACTIVITY', writable: true, reopened: false, canPost: true, canAnnounce: false, canModerate: false, canReopen: false, courseReadOnly: false }, ...over });

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}

describe('activity hooks', () => {
  afterEach(() => vi.restoreAllMocks());

  it('useActivityByItem resolves the item to its activity', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(activity()));
    const { result } = renderHook(() => useActivityByItem('c1', 'i1'), { wrapper });
    await waitFor(() => expect(result.current.data?.spaceId).toBe('s9'));
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/courses/c1/forum/activities/by-item/i1');
  });

  it('useCreateActivity posts every field (explicit null dates) and refreshes the material', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(['material', 'c1', 'editor'], { sections: [] });
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(activity(), { status: 201 }));
    const { result } = renderHook(() => useCreateActivity('c1'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ sectionId: 's1', title: 'Debate', prompt: 'Consigna', policy: 'OPEN', acceptAnswers: false, dueAt: null, closeAt: null }); });
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/courses/c1/forum/activities');
    expect(spy.mock.calls[0]![1]).toMatchObject({ method: 'POST' });
    expect(JSON.parse(String(spy.mock.calls[0]![1]!.body))).toEqual({ sectionId: 's1', title: 'Debate', prompt: 'Consigna', policy: 'OPEN', acceptAnswers: false, dueAt: null, closeAt: null });
    expect(qc.getQueryState(['material', 'c1', 'editor'])!.isInvalidated).toBe(true);
  });

  it('useUpdateActivity ALWAYS sends dueAt and closeAt (explicit null clears them)', async () => {
    const { qc, wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(activity({ prompt: 'Nueva' })));
    const { result } = renderHook(() => useUpdateActivity('c1', 's9'), { wrapper });
    // Aunque el llamante olvide las fechas (undefined), el cuerpo lleva null explícito: en el backend ausente ≠ null.
    await act(async () => { await result.current.mutateAsync({ prompt: 'Nueva' } as never); });
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/courses/c1/forum/activities/s9');
    expect(spy.mock.calls[0]![1]).toMatchObject({ method: 'PUT' });
    const body = JSON.parse(String(spy.mock.calls[0]![1]!.body)) as Record<string, unknown>;
    expect(body).toHaveProperty('dueAt', null);
    expect(body).toHaveProperty('closeAt', null);
    expect(body.prompt).toBe('Nueva');
    expect(qc.getQueryData(activityByItemKey('c1', 'i1'))).toMatchObject({ prompt: 'Nueva' });
  });

  it('useUpdateActivity refreshes the activity space (writable can change with the dates)', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(['forum', 'c1', 'in', 's9', 'space'], activity().space);
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(activity()));
    const { result } = renderHook(() => useUpdateActivity('c1', 's9'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ dueAt: null, closeAt: '2026-01-01T00:00:00Z' }); });
    expect(qc.getQueryState(['forum', 'c1', 'in', 's9', 'space'])!.isInvalidated).toBe(true);
  });

  it('useUpdateActivity refreshes the topics and threads of the space (seed title/prompt, accepted marks) but not the wall', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(['forum', 'c1', 'in', 's9', 'topics', 'ALL'], { pages: [] });
    qc.setQueryData(['forum', 'c1', 'in', 's9', 'topic', 't1', 'thread'], { pages: [] });
    qc.setQueryData(['forum', 'c1', 'topics', 'ALL'], { pages: [] });
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(activity({ prompt: 'Nueva' })));
    const { result } = renderHook(() => useUpdateActivity('c1', 's9'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ prompt: 'Nueva', dueAt: null, closeAt: null }); });
    expect(qc.getQueryState(['forum', 'c1', 'in', 's9', 'topics', 'ALL'])!.isInvalidated).toBe(true);
    expect(qc.getQueryState(['forum', 'c1', 'in', 's9', 'topic', 't1', 'thread'])!.isInvalidated).toBe(true);
    expect(qc.getQueryState(['forum', 'c1', 'topics', 'ALL'])!.isInvalidated).toBe(false);
  });

  it('useUpdateActivity keeps real dates', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(activity()));
    const { result } = renderHook(() => useUpdateActivity('c1', 's9'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ dueAt: '2026-11-01T10:00:00Z', closeAt: null }); });
    expect(JSON.parse(String(spy.mock.calls[0]![1]!.body))).toMatchObject({ dueAt: '2026-11-01T10:00:00Z', closeAt: null });
  });
});
