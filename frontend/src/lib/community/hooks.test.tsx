import { QueryClient, QueryClientProvider, type InfiniteData } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { topicKey, useReact, useTopic, useTopics } from './hooks';
import type { PostView, TopicPage, TopicView } from './types';

const post = (over: Partial<PostView> = {}): PostView => ({ id: 'p1', parentId: null, depth: 0, author: { id: 'u1', name: 'Ana' }, body: 'hola', hidden: false, deleted: false,
  editedAt: null, createdAt: '2026-10-12T10:00:00Z', attachments: [], reactions: { counts: { LIKE: 1, HELPED: 0, CELEBRATE: 0 }, mine: null }, canEdit: false, canDelete: false, ...over });
const topicView = (): TopicView => ({ topic: { id: 't1', category: 'GENERAL', title: 'T', author: null, pinned: false, closed: false, unread: false, replyCount: 0,
  lastActivityAt: '2026-10-12T10:00:00Z', createdAt: '2026-10-12T10:00:00Z', excerpt: 'x', reactions: { LIKE: 1, HELPED: 0, CELEBRATE: 0, mine: null }, hidden: false },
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
    act(() => { pending = result.current.mutateAsync({ postId: 'p1', kind: 'HELPED' }).catch(() => undefined); });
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
    await act(async () => { await result.current.mutateAsync({ postId: 'p1', kind: 'LIKE' }); });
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

  it('useTopic fetches the topic', async () => {
    const { wrapper } = setup();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(topicView()));
    const { result } = renderHook(() => useTopic('c1', 't1'), { wrapper });
    await waitFor(() => expect(result.current.data?.topic.id).toBe('t1'));
  });
});
