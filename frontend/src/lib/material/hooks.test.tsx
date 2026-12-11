import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { act } from '@testing-library/react';
import type { CourseMaterialDto } from '@/lib/api/types';
import { DataSaverProvider } from '@/components/app/data-saver';
import { hasPendingVideos, materialKey, useCourseMaterial, useMaterialActions } from './hooks';

const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  { id: 's1', title: 'A', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] },
  { id: 's2', title: 'B', summary: '', position: 1, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] },
] };

const { fakeTask } = vi.hoisted(() => ({
  fakeTask: () => {
    const listeners = new Set<(x: unknown) => void>();
    const t: Record<string, any> = { id: `t-${Math.random()}`, itemId: null, state: 'queued', progress: 0,
      subscribe(l: (x: unknown) => void) { listeners.add(l); return () => listeners.delete(l); },
      emit(p: Record<string, unknown>) { Object.assign(t, p); listeners.forEach((l) => l(t)); } };
    return t;
  },
}));
vi.mock('./upload-task', () => ({ createVideoUploadTask: vi.fn(() => fakeTask()) }));

const pendingMaterial = (status: string): CourseMaterialDto => ({ ...material, sections: [{ ...material.sections[0]!, items: [{ id: 'v', sectionId: 's1', kind: 'VIDEO', block: 'RESOURCES',
  title: 'V', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: null,
  video: { videoId: 'm', provider: 'VIDEO_SERVICE', externalId: 'g', status: status as never, durationSeconds: null, thumbnailUrl: null, embedUrl: null } }] }] });

describe('useCourseMaterial polling', () => {
  afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });
  const run = async (data: CourseMaterialDto) => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(data));
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useCourseMaterial('c1', 'editor'), { wrapper });
    await waitFor(() => expect(result.current.data).toBeDefined());
    await act(async () => { await vi.advanceTimersByTimeAsync(9_000); });
    const before = fetch.mock.calls.length;
    await act(async () => { await vi.advanceTimersByTimeAsync(2_000); });
    const after = fetch.mock.calls.length;
    await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
    return { before, after, later: fetch.mock.calls.length };
  };

  it('refreshes every 10 s while video-service videos are pending', async () => {
    const r = await run(pendingMaterial('PROCESSING'));
    expect(r.after).toBe(r.before + 1);
    expect(r.later).toBeGreaterThan(r.after);
  });

  it('con el ahorro de datos sondea cada 50 s (×5) en vez de cada 10 s', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(pendingMaterial('PROCESSING')));
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => (
      <DataSaverProvider initial={{ pref: 'on', active: true }}><QueryClientProvider client={qc}>{children}</QueryClientProvider></DataSaverProvider>);
    const { result } = renderHook(() => useCourseMaterial('c1', 'editor'), { wrapper });
    await waitFor(() => expect(result.current.data).toBeDefined());
    const first = fetch.mock.calls.length;
    await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
    expect(fetch.mock.calls.length).toBe(first);
    await act(async () => { await vi.advanceTimersByTimeAsync(25_000); });
    expect(fetch.mock.calls.length).toBe(first + 1);
  });

  it('does not poll without pending videos', async () => {
    const r = await run(pendingMaterial('READY'));
    expect(r.after).toBe(r.before);
    expect(r.later).toBe(r.before);
  });
});

describe('hasPendingVideos with transcription', () => {
  const withAnalysis = (provider: string, analysisStatus: string | null) => {
    const m = pendingMaterial('READY');
    m.sections[0]!.items[0]!.video = { ...m.sections[0]!.items[0]!.video!, provider: provider as never, analysisStatus: analysisStatus as never };
    return m;
  };
  it.each([['queued', true], ['running', true], ['ready', true], ['failed', false], ['none', false], [null, false]])('VIDEO_SERVICE analysis %s (no knowledge yet) → pending %s', (status, pending) => {
    expect(hasPendingVideos(withAnalysis('VIDEO_SERVICE', status))).toBe(pending);
  });
  it('students never poll for transcription: not queued/running, not the pending ingest', () => {
    for (const status of ['queued', 'running', 'ready']) expect(hasPendingVideos(withAnalysis('VIDEO_SERVICE', status), 'student')).toBe(false);
  });
  it('editors give up on the pending ingest once the wait is over, but keep polling while queued/running', () => {
    expect(hasPendingVideos(withAnalysis('VIDEO_SERVICE', 'ready'), 'editor', true)).toBe(false);
    expect(hasPendingVideos(withAnalysis('VIDEO_SERVICE', 'running'), 'editor', true)).toBe(true);
  });
  it('stops polling once the ingested knowledge is there', () => {
    const m = withAnalysis('VIDEO_SERVICE', 'ready');
    m.sections[0]!.items[0]!.video!.hasKnowledge = true;
    expect(hasPendingVideos(m)).toBe(false);
  });
  it('ignores analysisStatus of other providers', () => {
    expect(hasPendingVideos(withAnalysis('S3', 'queued'))).toBe(false);
  });
  it('keeps refreshing every 10 s while a VIDEO_SERVICE video is being transcribed', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(withAnalysis('VIDEO_SERVICE', 'running')));
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useCourseMaterial('c1', 'editor'), { wrapper });
    await waitFor(() => expect(result.current.data).toBeDefined());
    const before = fetch.mock.calls.length;
    await act(async () => { await vi.advanceTimersByTimeAsync(11_000); });
    expect(fetch.mock.calls.length).toBe(before + 1);
    vi.useRealTimers(); vi.restoreAllMocks();
  });
});

describe('useCourseMaterial ingest wait', () => {
  afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });
  it('stops polling a ready video without knowledge about 10 minutes after first seeing it', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const m = pendingMaterial('READY');
    m.sections[0]!.items[0]!.video = { ...m.sections[0]!.items[0]!.video!, provider: 'VIDEO_SERVICE', analysisStatus: 'ready' };
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(m));
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useCourseMaterial('c1', 'editor'), { wrapper });
    await waitFor(() => expect(result.current.data).toBeDefined());
    await act(async () => { await vi.advanceTimersByTimeAsync(5 * 60_000); });
    const mid = fetch.mock.calls.length;
    expect(mid).toBeGreaterThan(5);   // keeps polling within the wait
    await act(async () => { await vi.advanceTimersByTimeAsync(6 * 60_000); });
    const done = fetch.mock.calls.length;
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(fetch.mock.calls.length).toBe(done);   // it gave up
  });
});

describe('uploadVideo', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('refreshes the material and quota on every real state change, not on queued', () => {
    const qc = new QueryClient();
    const invalidate = vi.spyOn(qc, 'invalidateQueries').mockResolvedValue();
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });
    const task = result.current.uploadVideo('s1', new File(['x'], 'a.mp4')) as unknown as Record<string, any>;
    task.emit({ state: 'uploading' });
    expect(invalidate).toHaveBeenCalledTimes(2);          // material + quota
    task.emit({ progress: 0.5 });                          // same state: nothing
    expect(invalidate).toHaveBeenCalledTimes(2);
    task.emit({ state: 'queued' });
    task.emit({ state: 'uploading' });
    expect(invalidate).toHaveBeenCalledTimes(4);
    for (const s of ['processing', 'done'] as const) task.emit({ state: s });
    expect(invalidate).toHaveBeenCalledTimes(8);
    const other = result.current.uploadVideo('s1', new File(['x'], 'b.mp4')) as unknown as Record<string, any>;
    other.emit({ state: 'failed' });
    other.emit({ state: 'canceled' });
    expect(invalidate).toHaveBeenCalledTimes(12);
  });

  it('passes the block (and the duration) to the upload task only when given', async () => {
    const { createVideoUploadTask } = await import('./upload-task');
    const create = vi.mocked(createVideoUploadTask);
    create.mockClear();
    const qc = new QueryClient();
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });
    const file = new File(['x'], 'a.mp4');
    result.current.uploadVideo('s1', file, 'Clase', { durationSeconds: 30, block: 'LIVE' });
    expect(create).toHaveBeenLastCalledWith({ courseId: 'c1', sectionId: 's1', file, title: 'Clase', durationSeconds: 30, block: 'LIVE' });
    result.current.uploadVideo('s1', file);
    expect(create.mock.lastCall![0]).not.toHaveProperty('block');
  });
});

describe('useMaterialActions block', () => {
  beforeEach(() => vi.restoreAllMocks());
  const setup = () => {
    const calls: { url: string; method?: string; body?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? String(init.body) : undefined });
      return Response.json({});
    });
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });
    return { calls, qc, actions: () => result.current };
  };

  it('creates links and YouTube videos in a block only when one is given', async () => {
    const { calls, actions } = setup();
    await actions().createLink('s1', 'https://e.org', 'Web');
    await actions().createLink('s1', 'https://e.org', 'Web', 'PROJECT');
    await actions().createYouTube('s1', 'https://youtu.be/x', undefined, 'LIVE');
    const posts = calls.filter((c) => c.method === 'POST');
    expect(posts.map((c) => [c.url, JSON.parse(c.body!)])).toEqual([
      ['/bff/tenant/sections/s1/items', { kind: 'LINK', url: 'https://e.org', title: 'Web' }],
      ['/bff/tenant/sections/s1/items', { kind: 'LINK', url: 'https://e.org', title: 'Web', block: 'PROJECT' }],
      ['/bff/tenant/sections/s1/items', { kind: 'VIDEO', url: 'https://youtu.be/x', title: null, block: 'LIVE' }],
    ]);
  });

  it('moves an item into a block optimistically and sends the block only when given', async () => {
    const { calls, qc, actions } = setup();
    qc.setQueryData(materialKey('c1', 'editor'), { ...material, sections: [{ ...material.sections[0]!, items: [{ id: 'i1', sectionId: 's1', kind: 'LINK', block: 'RESOURCES',
      title: 'L', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: { url: 'https://e.org' }, video: null }] }, material.sections[1]!] });
    const pending = actions().moveItem('i1', 's2', 0, 'ASSESSMENT');
    await waitFor(() => expect(qc.getQueryData<CourseMaterialDto>(materialKey('c1', 'editor'))!.sections[1]!.items[0]!.block).toBe('ASSESSMENT'));
    await pending;
    await actions().moveItem('i1', 's2', 1);
    const posts = calls.filter((c) => c.method === 'POST');
    expect(posts.map((c) => [c.url, c.body])).toEqual([
      ['/bff/tenant/items/i1/move', '{"sectionId":"s2","position":0,"block":"ASSESSMENT"}'],
      ['/bff/tenant/items/i1/move', '{"sectionId":"s2","position":1}'],
    ]);
  });
});

describe('useMaterialActions', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('applies the optimistic reorder before the request finishes, then calls the API and refetches', async () => {
    const calls: { url: string; method?: string; body?: string }[] = [];
    let release: () => void = () => undefined;
    const gate = new Promise<void>((r) => { release = r; });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? String(init.body) : undefined });
      if (init?.method === 'POST') await gate;
      return Response.json({});
    });
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    qc.setQueryData(materialKey('c1', 'editor'), material);
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });

    const pending = result.current.moveSection('s2', 0);
    await waitFor(() => expect(qc.getQueryData<CourseMaterialDto>(materialKey('c1', 'editor'))!.sections.map((s) => s.id)).toEqual(['s2', 's1']));
    await waitFor(() => expect(calls[0]).toEqual({ url: '/bff/tenant/sections/s2/move', method: 'POST', body: '{"position":0}' }));
    release();
    await pending;
  });

  it('keeps the optimistic order across consecutive moves: one refetch at the end, no flicker, POSTs in emission order', async () => {
    const three: CourseMaterialDto = { ...material, sections: [...material.sections, { id: 's3', title: 'C', summary: '', position: 2, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] }] };
    const posts: { url: string; release: () => void }[] = [];
    let gets = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      if (init?.method === 'POST') {
        await new Promise<void>((release) => posts.push({ url, release }));
        return Response.json({});
      }
      gets += 1;
      // the server has applied both moves by the time the final refetch arrives
      const [a, b, c] = three.sections;
      return Response.json({ ...three, sections: [a, c, b] });
    });
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => ({ actions: useMaterialActions('c1'), query: useCourseMaterial('c1', 'editor') }), { wrapper });
    await waitFor(() => expect(result.current.query.data).toBeDefined());
    expect(gets).toBe(1);
    const order = () => qc.getQueryData<CourseMaterialDto>(materialKey('c1', 'editor'))!.sections.map((s) => s.id);

    const first = result.current.actions.moveSection('s3', 0);
    await waitFor(() => expect(order()).toEqual(['s3', 's1', 's2']));
    const second = result.current.actions.moveSection('s3', 1);
    await waitFor(() => expect(order()).toEqual(['s1', 's3', 's2']));
    await waitFor(() => expect(posts).toHaveLength(1));
    expect(posts[0]!.url).toBe('/bff/tenant/sections/s3/move');

    posts[0]!.release();
    await first;
    // the second POST is only sent when the first ends; no refetch nor return to the old order while one is in flight
    await waitFor(() => expect(posts).toHaveLength(2));
    expect(gets).toBe(1);
    expect(order()).toEqual(['s1', 's3', 's2']);

    posts[1]!.release();
    await second;
    await waitFor(() => expect(gets).toBe(2));
    expect(order()).toEqual(['s1', 's3', 's2']);
  });

  it('marks videos to publish when ready and knows when to keep refreshing', async () => {
    const calls: { url: string; method?: string; body?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? String(init.body) : undefined });
      return Response.json({});
    });
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });
    await result.current.setPublishWhenReady('i1', true);
    expect(calls[0]).toEqual({ url: '/bff/tenant/items/i1/publish-when-ready', method: 'PUT', body: '{"enabled":true}' });

    const withVideo = (status: string, provider = 'VIDEO_SERVICE'): CourseMaterialDto => ({ ...material, sections: [{ ...material.sections[0]!, items: [{ id: 'v', sectionId: 's1', kind: 'VIDEO', block: 'RESOURCES',
      title: 'V', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: null,
      video: { videoId: 'm', provider: provider as never, externalId: 'g', status: status as never, durationSeconds: null, thumbnailUrl: null, embedUrl: null } }] }] });
    expect(hasPendingVideos(withVideo('PROCESSING'))).toBe(true);
    expect(hasPendingVideos(withVideo('READY'))).toBe(false);
    expect(hasPendingVideos(material)).toBe(false);
    // Video service: it also refreshes by itself while being created or processed (the backend webhook/poll leaves it READY).
    expect(hasPendingVideos(withVideo('CREATED', 'VIDEO_SERVICE'))).toBe(true);
    expect(hasPendingVideos(withVideo('PROCESSING', 'VIDEO_SERVICE'))).toBe(true);
    expect(hasPendingVideos(withVideo('READY', 'VIDEO_SERVICE'))).toBe(false);
    expect(hasPendingVideos(withVideo('PROCESSING', 'S3'))).toBe(false);
  });
});

describe('useMaterialActions y el certificado', () => {
  beforeEach(() => vi.restoreAllMocks());
  const setup = (fail = false) => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => (fail ? new Response('{}', { status: 500 }) : Response.json({})));
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const invalidate = vi.spyOn(qc, 'invalidateQueries');
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });
    const keys = () => invalidate.mock.calls.map((c) => (c[0] as { queryKey: unknown }).queryKey);
    return { actions: () => result.current, keys };
  };

  it('lo que cambia los obligatorios refresca también el certificado del curso', async () => {
    const { actions, keys } = setup();
    await actions().setRequiredForCertificate('i1', false);
    await actions().setItemPublication('i1', 'DRAFT');
    await actions().deleteItem('i1');
    await actions().setSectionPublication('s1', 'PUBLISHED');
    await actions().deleteSection('s1');
    expect(keys().filter((k) => (k as string[])[0] === 'certificates')).toEqual(Array(5).fill(['certificates', 'c1']));
  });

  it('mover un ítem (cambia el apartado y con él lo obligatorio) refresca el certificado', async () => {
    const { actions, keys } = setup();
    await actions().moveItem('i1', 's2', 0);
    expect(keys()).toContainEqual(['certificates', 'c1']);
  });

  it('también si la petición falla (vuelve al estado del servidor)', async () => {
    const { actions, keys } = setup(true);
    await expect(actions().setRequiredForCertificate('i1', false)).rejects.toThrow();
    expect(keys()).toContainEqual(['certificates', 'c1']);
  });

  it('renombrar no toca el certificado', async () => {
    const { actions, keys } = setup();
    await actions().renameItem('i1', 'Otro');
    expect(keys()).not.toContainEqual(['certificates', 'c1']);
  });
});
