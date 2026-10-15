import { QueryClient, QueryClientProvider, type InfiniteData } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { reportsKey, searchKey, spaceKey, threadKey, topicKey, topicsKey, useCreateTopic, useAcceptAnswer, useDeletePost, useEditPost, useHidePost, useReact, useReopen, useResolveReport, useSetClosed, useSetPinned, useSpace, useTopicThread, useTopics } from './hooks';
import type { PostView, ReportPage, TopicPage, TopicView } from './types';

const post = (over: Partial<PostView> = {}): PostView => ({ id: 'p1', parentId: null, depth: 0, author: { id: 'u1', name: 'Ana' }, body: 'hola', hidden: false, deleted: false,
  editedAt: null, createdAt: '2026-10-12T10:00:00Z', attachments: [], reactions: { counts: { LIKE: 1, HELPED: 0, CELEBRATE: 0 }, mine: null }, canEdit: false, canDelete: false, late: false, accepted: false, ...over });
const topicView = (): TopicView => ({ topic: { id: 't1', category: 'GENERAL', title: 'T', author: null, pinned: false, closed: false, unread: false, replyCount: 0,
  lastActivityAt: '2026-10-12T10:00:00Z', createdAt: '2026-10-12T10:00:00Z', excerpt: 'x', reactions: { LIKE: 1, HELPED: 0, CELEBRATE: 0, mine: null }, hidden: false, resolved: false, participants: [], thumbnail: null },
  posts: [post()], nextCursor: null });

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}
const deferred = <T,>() => { let resolve!: (v: T) => void; let reject!: (e: unknown) => void; const promise = new Promise<T>((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };

describe('community hooks', () => {
  afterEach(() => vi.restoreAllMocks());

  it('reactionIsOptimisticAndRevertsOnFailure', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(topicKey('c1', 't1'), topicView());
    const gate = deferred<Response>();
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => gate.promise);
    const { result } = renderHook(() => useReact('c1', 't1'), { wrapper });
    let pending!: Promise<unknown>;
    act(() => { pending = result.current.mutateAsync({ postId: 'p1', kind: 'HELPED', mine: null }).catch(() => undefined); });
    await waitFor(() => expect(qc.getQueryData<TopicView>(topicKey('c1', 't1'))!.posts[0]!.reactions).toEqual({ counts: { LIKE: 1, HELPED: 1, CELEBRATE: 0 }, mine: 'HELPED' }));
    gate.resolve(new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'INTERNAL' }), { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    await act(async () => { await pending; });
    await waitFor(() => expect(qc.getQueryData<TopicView>(topicKey('c1', 't1'))!.posts[0]!.reactions).toEqual({ counts: { LIKE: 1, HELPED: 0, CELEBRATE: 0 }, mine: null }));
  });

  it('switches reaction and removes it when tapping the same kind', async () => {
    const { qc, wrapper } = setup();
    const view = topicView();
    view.posts[0]!.reactions = { counts: { LIKE: 1, HELPED: 0, CELEBRATE: 0 }, mine: 'LIKE' };
    qc.setQueryData(topicKey('c1', 't1'), view);
    const calls: Array<[string, string | undefined]> = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => { calls.push([String(init?.method), String(url)]); return new Response(JSON.stringify(post()), { status: 200 }); });
    const { result } = renderHook(() => useReact('c1', 't1'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ postId: 'p1', kind: 'LIKE', mine: 'LIKE' }); });
    expect(calls[0]).toEqual(['DELETE', '/bff/tenant/courses/c1/forum/posts/p1/reaction']);
  });

  it('topicsPagesFollowCursor', async () => {
    const { wrapper } = setup();
    const summary = (id: string) => ({ ...topicView().topic, id });
    const pages: Record<string, TopicPage> = {
      first: { items: [summary('a')], nextCursor: 'C1' },
      C1: { items: [summary('b')], nextCursor: null },
    };
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => {
      urls.push(String(url));
      const cursor = new URL(String(url), 'http://x').searchParams.get('cursor');
      return Response.json(pages[cursor ?? 'first']);
    });
    const { result } = renderHook(() => useTopics('c1', 'QUESTIONS'), { wrapper });
    await waitFor(() => expect(result.current.data).toBeDefined());
    expect(result.current.hasNextPage).toBe(true);
    await act(async () => { await result.current.fetchNextPage(); });
    await waitFor(() => expect((result.current.data as InfiniteData<TopicPage>).pages).toHaveLength(2));
    expect(result.current.hasNextPage).toBe(false);
    expect(urls[0]).toBe('/bff/tenant/courses/c1/forum/topics?category=QUESTIONS');
    expect(urls[1]).toBe('/bff/tenant/courses/c1/forum/topics?category=QUESTIONS&cursor=C1');
  });
});

describe('community hooks — space and wall', () => {
  afterEach(() => vi.restoreAllMocks());
  const info = { courseId: 'c1', spaceId: 'w1', kind: 'WALL' as const, writable: true, reopened: false, canPost: true, canAnnounce: false, canModerate: false, canReopen: true };

  it('useSpace loads the space with a key scoped to the course', async () => {
    const { qc, wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(info));
    const { result } = renderHook(() => useSpace('c1'), { wrapper });
    await waitFor(() => expect(result.current.data).toEqual(info));
    expect(String(spy.mock.calls[0]![0])).toContain('tenant/courses/c1/forum/space');
    expect(qc.getQueryData(spaceKey('c1'))).toEqual(info);
    expect(spaceKey('c1')).not.toEqual(spaceKey('c2'));
  });

  it('createTopic invalidates every wall query of the course', async () => {
    const { qc, wrapper } = setup();
    const page: TopicPage = { items: [], nextCursor: null };
    qc.setQueryData(['forum', 'c1', 'topics', 'ALL'], { pages: [page], pageParams: [null] } satisfies InfiniteData<TopicPage, string | null>);
    qc.setQueryData(['forum', 'c1', 'topics', 'QUESTIONS'], { pages: [page], pageParams: [null] });
    qc.setQueryData(['forum', 'c2', 'topics', 'ALL'], { pages: [page], pageParams: [null] });
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(topicView(), { status: 201 }));
    const { result } = renderHook(() => useCreateTopic('c1'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ category: 'GENERAL', title: 'T', body: 'b' }); });
    expect(qc.getQueryState(['forum', 'c1', 'topics', 'ALL'])!.isInvalidated).toBe(true);
    expect(qc.getQueryState(['forum', 'c1', 'topics', 'QUESTIONS'])!.isInvalidated).toBe(true);
    expect(qc.getQueryState(['forum', 'c2', 'topics', 'ALL'])!.isInvalidated).toBe(false);
  });

  it('useReopen calls the reopen endpoint and refetches the space', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(spaceKey('c1'), { ...info, writable: false });
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    const { result } = renderHook(() => useReopen('c1'), { wrapper });
    await act(async () => { await result.current.mutateAsync(true); });
    expect(spy.mock.calls[0]![1]).toMatchObject({ method: 'PUT' });
    expect(String(spy.mock.calls[0]![0])).toContain('forum/reopen');
    expect(qc.getQueryState(spaceKey('c1'))!.isInvalidated).toBe(true);
  });
});

describe('community hooks — topic page', () => {
  afterEach(() => vi.restoreAllMocks());
  const wallKey = ['forum', 'c1', 'topics', 'ALL'];
  const wall = { pages: [{ items: [], nextCursor: null }], pageParams: [null] };

  it('twoRapidTapsOnSameReactionSendConsistentRequests', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(topicKey('c1', 't1'), topicView());
    const gate = deferred<Response>();
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation((_url, init) => {
      calls.push(String(init?.method));
      return calls.length === 1 ? gate.promise : Promise.resolve(new Response(null, { status: 204 }));
    });
    const { result } = renderHook(() => useReact('c1', 't1', 'p1'), { wrapper });
    const reactions = () => qc.getQueryData<TopicView>(topicKey('c1', 't1'))!.posts[0]!.reactions;
    act(() => { void result.current.mutateAsync({ postId: 'p1', kind: 'LIKE', mine: null }).catch(() => undefined); });
    await waitFor(() => expect(reactions().mine).toBe('LIKE'));
    // Segundo toque con la vista optimista (mine = LIKE): quitar.
    act(() => { void result.current.mutateAsync({ postId: 'p1', kind: 'LIKE', mine: 'LIKE' }).catch(() => undefined); });
    await waitFor(() => expect(reactions().mine).toBeNull());
    expect(calls).toEqual(['PUT']); // el segundo espera al primero: llegan en orden
    gate.resolve(Response.json(post()));
    await waitFor(() => expect(calls).toEqual(['PUT', 'DELETE']));
    await waitFor(() => expect(result.current.isPending).toBe(false));
    expect(reactions()).toEqual({ counts: { LIKE: 1, HELPED: 0, CELEBRATE: 0 }, mine: null });
  });

  it('a settled reaction also invalidates the wall summaries', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(topicKey('c1', 't1'), topicView());
    qc.setQueryData(wallKey, wall);
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(null, { status: 204 }));
    const { result } = renderHook(() => useReact('c1', 't1'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ postId: 'p1', kind: 'LIKE', mine: null }); });
    expect(qc.getQueryState(wallKey)!.isInvalidated).toBe(true);
  });

  it('loadMoreRepliesFetchesNextPage', async () => {
    const { wrapper } = setup();
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => {
      urls.push(String(url));
      const second = new URL(String(url), 'http://x').searchParams.get('cursor') === 'C1';
      return Response.json({ ...topicView(), posts: [post({ id: second ? 'p2' : 'p1' })], nextCursor: second ? null : 'C1' });
    });
    const { result } = renderHook(() => useTopicThread('c1', 't1'), { wrapper });
    await waitFor(() => expect(result.current.data).toBeDefined());
    expect(result.current.hasNextPage).toBe(true);
    await act(async () => { await result.current.fetchNextPage(); });
    await waitFor(() => expect(result.current.data!.pages.flatMap((pg) => pg.posts.map((x) => x.id))).toEqual(['p1', 'p2']));
    expect(result.current.hasNextPage).toBe(false);
    expect(urls).toEqual(['/bff/tenant/courses/c1/forum/topics/t1', '/bff/tenant/courses/c1/forum/topics/t1?cursor=C1']);
  });

  it('openingTopicRefreshesWallUnreadState', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(wallKey, wall);
    qc.setQueryData(['forum', 'c2', 'topics', 'ALL'], wall);
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(topicView()));
    const { result } = renderHook(() => useTopicThread('c1', 't1'), { wrapper });
    await waitFor(() => expect(result.current.data).toBeDefined());
    expect(qc.getQueryState(wallKey)!.isInvalidated).toBe(true);
    expect(qc.getQueryState(['forum', 'c2', 'topics', 'ALL'])!.isInvalidated).toBe(false);
  });

  it('reacts on the thread cache (infinite pages) too', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(['forum', 'c1', 'topic', 't1', 'thread'], { pages: [topicView()], pageParams: [null] });
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => new Promise(() => undefined));
    const { result } = renderHook(() => useReact('c1', 't1'), { wrapper });
    act(() => { void result.current.mutate({ postId: 'p1', kind: 'HELPED', mine: null }); });
    await waitFor(() => expect((qc.getQueryData(['forum', 'c1', 'topic', 't1', 'thread']) as InfiniteData<TopicView>).pages[0]!.posts[0]!.reactions.mine).toBe('HELPED'));
  });

  it('edit, hide, pin and close call their endpoints and refresh topic and wall', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(topicKey('c1', 't1'), topicView());
    qc.setQueryData(wallKey, wall);
    const calls: Array<[string, string]> = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => { calls.push([String(init?.method), String(url)]); return Response.json(post()); });
    const edit = renderHook(() => useEditPost('c1', 't1'), { wrapper });
    await act(async () => { await edit.result.current.mutateAsync({ postId: 'p1', body: 'nuevo' }); });
    const hide = renderHook(() => useHidePost('c1', 't1'), { wrapper });
    await act(async () => { await hide.result.current.mutateAsync({ postId: 'p1', hidden: true }); await hide.result.current.mutateAsync({ postId: 'p1', hidden: false }); });
    const pin = renderHook(() => useSetPinned('c1', 't1'), { wrapper });
    await act(async () => { await pin.result.current.mutateAsync(true); await pin.result.current.mutateAsync(false); });
    const close = renderHook(() => useSetClosed('c1', 't1'), { wrapper });
    await act(async () => { await close.result.current.mutateAsync(true); await close.result.current.mutateAsync(false); });
    expect(calls.map(([m, u]) => `${m} ${u.replace('/bff/tenant/courses/c1/forum/', '')}`)).toEqual([
      'PUT posts/p1', 'POST posts/p1/hide', 'POST posts/p1/unhide', 'PUT topics/t1/pin', 'DELETE topics/t1/pin', 'PUT topics/t1/close', 'DELETE topics/t1/close',
    ]);
    expect(qc.getQueryState(wallKey)!.isInvalidated).toBe(true);
  });

  it('deleting a reply refreshes the topic; deleting the root drops it and refreshes the wall', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(topicKey('c1', 't1'), topicView());
    qc.setQueryData(wallKey, wall);
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(null, { status: 204 }));
    const { result } = renderHook(() => useDeletePost('c1', 't1'), { wrapper });
    await act(async () => { await result.current.mutateAsync({ postId: 'p2' }); });
    expect(qc.getQueryState(topicKey('c1', 't1'))!.isInvalidated).toBe(true);
    await act(async () => { await result.current.mutateAsync({ postId: 'p1', root: true }); });
    expect(qc.getQueryData(topicKey('c1', 't1'))).toBeUndefined();
    expect(qc.getQueryState(wallKey)!.isInvalidated).toBe(true);
  });
});

describe('community hooks — moderation queue', () => {
  afterEach(() => vi.restoreAllMocks());

  const queue = (): InfiniteData<ReportPage, string | null> => ({ pageParams: [null], pages: [{ nextCursor: null, items: [
    { id: 'r1', reason: 'spam', createdAt: '2026-10-12T10:00:00Z', reporter: null, topic: { id: 't1', title: 'T' },
      post: { id: 'p1', author: null, body: 'x', hidden: false, deleted: false, createdAt: '2026-10-12T10:00:00Z' } },
    { id: 'r2', reason: 'spam', createdAt: '2026-10-12T10:00:00Z', reporter: null, topic: { id: 't2', title: 'U' },
      post: { id: 'p2', author: null, body: 'y', hidden: false, deleted: false, createdAt: '2026-10-12T10:00:00Z' } },
  ] }] });

  it('resolving as HIDDEN refreshes the reported topic (first page and thread); dismissing does not', async () => {
    const { qc, wrapper } = setup();
    qc.setQueryData(reportsKey('c1'), queue());
    qc.setQueryData(topicKey('c1', 't1'), topicView());
    qc.setQueryData(threadKey('c1', 't1'), { pageParams: [null], pages: [topicView()] });
    qc.setQueryData(threadKey('c1', 't2'), { pageParams: [null], pages: [topicView()] });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(null, { status: 204 }));
    const { result } = renderHook(() => useResolveReport('c1'), { wrapper });

    await act(async () => { await result.current.mutateAsync({ reportId: 'r2', resolution: 'DISMISSED' }); });
    expect(qc.getQueryState(threadKey('c1', 't2'))!.isInvalidated).toBe(false);

    await act(async () => { await result.current.mutateAsync({ reportId: 'r1', resolution: 'HIDDEN' }); });
    expect(qc.getQueryState(topicKey('c1', 't1'))!.isInvalidated).toBe(true);
    expect(qc.getQueryState(threadKey('c1', 't1'))!.isInvalidated).toBe(true);
    expect(qc.getQueryState(threadKey('c1', 't2'))!.isInvalidated).toBe(false);
  });
});

describe('community hooks — wall vs space routes', () => {
  afterEach(() => vi.restoreAllMocks());
  const page: TopicPage = { items: [], nextCursor: null };

  it('wallHooksStillUseWallRoutes', async () => {
    const { wrapper } = setup();
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => { urls.push(String(url)); return Response.json(String(url).endsWith('/space') ? {} : page); });
    renderHook(() => useTopics('c1', null), { wrapper });
    renderHook(() => useSpace('c1'), { wrapper });
    await waitFor(() => expect(urls).toHaveLength(2));
    expect(urls).toContain('/bff/tenant/courses/c1/forum/topics');
    expect(urls).toContain('/bff/tenant/courses/c1/forum/space');
  });

  it('spaceHooksUseSpaceRoutes', async () => {
    const { wrapper } = setup();
    const calls: Array<[string, string]> = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      calls.push([String(init?.method ?? 'GET'), String(url)]);
      return String(url).endsWith('/topics') && init?.method === 'POST' ? Response.json(topicView(), { status: 201 }) : Response.json(String(url).endsWith('/space') ? {} : page);
    });
    renderHook(() => useTopics('c1', 'QUESTIONS', 's9'), { wrapper });
    renderHook(() => useSpace('c1', { spaceId: 's9' }), { wrapper });
    const create = renderHook(() => useCreateTopic('c1', 's9'), { wrapper });
    await act(async () => { await create.result.current.mutateAsync({ category: 'GENERAL', title: 'T', body: 'b' }); });
    await waitFor(() => expect(calls.length).toBeGreaterThanOrEqual(3));
    expect(calls).toContainEqual(['GET', '/bff/tenant/courses/c1/forum/spaces/s9/topics?category=QUESTIONS']);
    expect(calls).toContainEqual(['GET', '/bff/tenant/courses/c1/forum/spaces/s9/space']);
    expect(calls).toContainEqual(['POST', '/bff/tenant/courses/c1/forum/spaces/s9/topics']);
  });

  it('queryKeysDoNotCollideBetweenWallAndActivity', async () => {
    const { qc } = setup();
    expect(topicsKey('c1', null)).not.toEqual(topicsKey('c1', null, 's9'));
    expect(topicKey('c1', 't1')).not.toEqual(topicKey('c1', 't1', 's9'));
    expect(threadKey('c1', 't1')).not.toEqual(threadKey('c1', 't1', 's9'));
    expect(spaceKey('c1')).not.toEqual(spaceKey('c1', 's9'));
    expect(searchKey('c1', 'ab')).not.toEqual(searchKey('c1', 'ab', 's9'));
    expect(reportsKey('c1')).not.toEqual(reportsKey('c1', 's9'));
    // Invalidar el muro no toca las consultas de la actividad (y al revés).
    qc.setQueryData(topicsKey('c1', null), 1);
    qc.setQueryData(topicsKey('c1', null, 's9'), 2);
    await qc.invalidateQueries({ queryKey: ['forum', 'c1', 'topics'] });
    expect(qc.getQueryState(topicsKey('c1', null))!.isInvalidated).toBe(true);
    expect(qc.getQueryState(topicsKey('c1', null, 's9'))!.isInvalidated).toBe(false);
  });

  it('participationRefreshesOnlyForActivities', async () => {
    const { qc, wrapper } = setup();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(topicView(), { status: 201 }));
    qc.setQueryData(['forum', 'c1', 'activity', 'i1'], { myTopics: 0 });
    const wall = renderHook(() => useCreateTopic('c1'), { wrapper });
    await act(async () => { await wall.result.current.mutateAsync({ category: 'GENERAL', title: 'T', body: 'b' }); });
    expect(qc.getQueryState(['forum', 'c1', 'activity', 'i1'])!.isInvalidated).toBe(false);
    const inActivity = renderHook(() => useCreateTopic('c1', 's9'), { wrapper });
    await act(async () => { await inActivity.result.current.mutateAsync({ category: 'GENERAL', title: 'T', body: 'b' }); });
    expect(qc.getQueryState(['forum', 'c1', 'activity', 'i1'])!.isInvalidated).toBe(true);
  });
});

describe('community hooks — accepted answer', () => {
  afterEach(() => vi.restoreAllMocks());
  const key = topicKey('c1', 't1', 's9');
  const seed = (qc: QueryClient) => {
    const view = topicView();
    view.posts = [post(), post({ id: 'a', parentId: 'p1', depth: 1, accepted: true }), post({ id: 'b', parentId: 'p1', depth: 1 })];
    view.topic = { ...view.topic, resolved: true };
    qc.setQueryData(key, view);
    qc.setQueryData(topicsKey('c1', null, 's9'), { pages: [{ items: [view.topic], nextCursor: null }], pageParams: [null] });
  };
  const flags = (qc: QueryClient) => qc.getQueryData<TopicView>(key)!.posts.map((p) => p.accepted);

  it('acceptReplacesPreviousOptimistically', async () => {
    const { qc, wrapper } = setup();
    seed(qc);
    const gate = deferred<Response>();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(() => gate.promise);
    const { result } = renderHook(() => useAcceptAnswer('c1', 't1', 's9'), { wrapper });
    let pending!: Promise<unknown>;
    act(() => { pending = result.current.mutateAsync('b').catch(() => undefined); });
    // Solo una aceptada por tema: la nueva sustituye a la anterior antes de que responda el servidor.
    await waitFor(() => expect(flags(qc)).toEqual([false, false, true]));
    expect(qc.getQueryData<TopicView>(key)!.topic.resolved).toBe(true);
    gate.resolve(Response.json(post({ id: 'b', accepted: true })));
    await act(async () => { await pending; });
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/courses/c1/forum/spaces/s9/topics/t1/accepted');
    expect(spy.mock.calls[0]![1]).toMatchObject({ method: 'PUT', body: JSON.stringify({ postId: 'b' }) });
  });

  it('removing clears the flag and the resolved mark, with DELETE', async () => {
    const { qc, wrapper } = setup();
    seed(qc);
    const gate = deferred<Response>();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(() => gate.promise);
    const { result } = renderHook(() => useAcceptAnswer('c1', 't1', 's9'), { wrapper });
    let pending!: Promise<unknown>;
    act(() => { pending = result.current.mutateAsync(null).catch(() => undefined); });
    await waitFor(() => expect(flags(qc)).toEqual([false, false, false]));
    expect(qc.getQueryData<TopicView>(key)!.topic.resolved).toBe(false);
    expect(qc.getQueryData<InfiniteData<TopicPage>>(topicsKey('c1', null, 's9'))!.pages[0]!.items[0]!.resolved).toBe(false);
    gate.resolve(new Response(null, { status: 204 }));
    await act(async () => { await pending; });
    expect(spy.mock.calls[0]![1]).toMatchObject({ method: 'DELETE' });
  });

  it('acceptRevertsOnFailure', async () => {
    const { qc, wrapper } = setup();
    seed(qc);
    const gate = deferred<Response>();
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => gate.promise);
    const { result } = renderHook(() => useAcceptAnswer('c1', 't1', 's9'), { wrapper });
    let pending!: Promise<unknown>;
    act(() => { pending = result.current.mutateAsync('b').catch(() => undefined); });
    await waitFor(() => expect(flags(qc)).toEqual([false, false, true]));
    gate.resolve(new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 409, code: 'FORUM_POLICY' }), { status: 409, headers: { 'content-type': 'application/problem+json' } }));
    await act(async () => { await pending; });
    await waitFor(() => expect(flags(qc)).toEqual([false, true, false]));
    expect(result.current.error).toMatchObject({ code: 'FORUM_POLICY' });
  });

  it('refreshes the topic, the topic lists (resolved) and the activity queries once settled', async () => {
    const { qc, wrapper } = setup();
    seed(qc);
    qc.setQueryData(['forum', 'c1', 'activity', 'i1'], { spaceId: 's9' });
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(post({ id: 'b', accepted: true })));
    const inv = vi.spyOn(qc, 'invalidateQueries');
    const { result } = renderHook(() => useAcceptAnswer('c1', 't1', 's9'), { wrapper });
    await act(async () => { await result.current.mutateAsync('b'); });
    const keys = inv.mock.calls.map(([f]) => f?.queryKey);
    expect(keys).toContainEqual(key);
    expect(keys).toContainEqual(['forum', 'c1', 'in', 's9', 'topics']);
    expect(keys).toContainEqual(['forum', 'c1', 'activity']);
  });
});
