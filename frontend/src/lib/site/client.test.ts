import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import { createElement, type ReactNode } from 'react';
import { MAX_SITE_IMAGE_BYTES, SiteImageError, uploadSiteImage, useSiteCourses, useSiteCoursesById } from './client';

class FakeXhr {
  static last: FakeXhr | null = null;
  static status = 200;
  static afterLoad: (() => void) | null = null;
  upload: { onprogress: ((e: { lengthComputable: boolean; loaded: number; total: number }) => void) | null } = { onprogress: null };
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onabort: (() => void) | null = null;
  status = 0;
  headers: Record<string, string> = {};
  url = '';
  open(_m: string, url: string) { this.url = url; }
  setRequestHeader(k: string, v: string) { this.headers[k] = v; }
  send() {
    FakeXhr.last = this;
    queueMicrotask(() => { this.upload.onprogress?.({ lengthComputable: true, loaded: 5, total: 10 }); this.status = FakeXhr.status; this.onload?.(); FakeXhr.afterLoad?.(); });
  }
  abort() { this.onabort?.(); }
}

const file = (type = 'image/png', size = 3) => new File([new Uint8Array(size)], 'foto.png', { type });
const reason = async (p: Promise<unknown>) => { try { await p; } catch (e) { return e instanceof SiteImageError ? e.reason : 'other'; } return 'none'; };

describe('uploadSiteImage', () => {
  beforeEach(() => { FakeXhr.afterLoad = null; vi.restoreAllMocks(); vi.stubGlobal('XMLHttpRequest', FakeXhr); FakeXhr.status = 200; });
  afterEach(() => vi.unstubAllGlobals());

  it('rejects a wrong type or more than 5 MiB before any request', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    expect(await reason(uploadSiteImage(file('application/pdf')))).toBe('type');
    expect(await reason(uploadSiteImage(file('image/gif')))).toBe('type');
    expect(await reason(uploadSiteImage(file('image/png', MAX_SITE_IMAGE_BYTES + 1)))).toBe('size');
    expect(spy).not.toHaveBeenCalled();
    expect(FakeXhr.last).toBeNull();
  });

  it('asks for a ticket on the site endpoint, PUTs with its headers and completes', async () => {
    const calls: { url: string; body?: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      calls.push({ url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (url.endsWith('/bff/tenant/site/images')) return Response.json({ assetId: 'a1', uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'image/png' }, expiresAt: 'x' }, { status: 201 });
      return Response.json({ id: 'a1', url: 'https://cdn.test/a1.png', status: 'READY' });
    });
    const progress: number[] = [];
    const result = await uploadSiteImage(file('image/png', 3), (p) => progress.push(p));
    expect(result).toEqual({ assetId: 'a1', url: 'https://cdn.test/a1.png' });
    expect(calls[0]).toEqual({ url: '/bff/tenant/site/images', body: { filename: 'foto.png', contentType: 'image/png', sizeBytes: 3 } });
    expect(calls[1]!.url).toBe('/bff/tenant/site/images/a1/complete');
    expect(FakeXhr.last!.url).toBe('https://s3.test/put');
    expect(FakeXhr.last!.headers).toEqual({ 'Content-Type': 'image/png' });
    expect(progress.at(-1)).toBe(100);
    expect(progress.every((p, i) => i === 0 || p >= progress[i - 1]!)).toBe(true);
  });

  it('classifies backend 422 (with its detail), and network failures', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 422, code: 'VALIDATION', detail: 'Formato no permitido' }, { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    const err = await uploadSiteImage(file()).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(SiteImageError);
    expect((err as SiteImageError).reason).toBe('server');
    expect((err as SiteImageError).detail).toBe('Formato no permitido');

    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ assetId: 'a1', uploadUrl: 'https://s3.test/put', headers: {}, expiresAt: 'x' }));
    FakeXhr.status = 500;
    expect(await reason(uploadSiteImage(file()))).toBe('network');
  });

  it('does not call complete when the upload is aborted right after the PUT', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).endsWith('/bff/tenant/site/images')
      ? Response.json({ assetId: 'a1', uploadUrl: 'https://s3.test/put', headers: {}, expiresAt: 'x' }, { status: 201 })
      : Response.json({ id: 'a1', url: 'https://cdn.test/a1.png' }));
    const controller = new AbortController();
    FakeXhr.afterLoad = () => controller.abort();
    expect(await reason(uploadSiteImage(file(), undefined, controller.signal))).toBe('aborted');
    expect(spy).toHaveBeenCalledTimes(1);
  });
});

describe('useSiteCoursesById', () => {
  const dto = (id: string) => ({ id, fullName: `Curso ${id}`, shortName: id, summary: null, visible: true });
  const problem = (status: number) => Response.json({ status, code: status === 404 ? 'NOT_FOUND' : 'INTERNAL', detail: 'x' }, { status, headers: { 'content-type': 'application/problem+json' } });
  const wrapper = () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const Wrapper = ({ children }: { children: ReactNode }) => createElement(QueryClientProvider, { client }, children);
    return Wrapper;
  };
  const idOf = (input: unknown) => decodeURIComponent(String(input).split('/').pop()!);
  afterEach(() => vi.restoreAllMocks());

  it('un 404 y un 500 de ids sueltos no hunden a los demás', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const id = idOf(input);
      return id === 'gone' ? problem(404) : id === 'boom' ? problem(500) : Response.json(dto(id));
    });
    const { result } = renderHook(() => useSiteCoursesById(['ok', 'gone', 'boom'], true), { wrapper: wrapper() });
    await waitFor(() => expect(result.current.isPending).toBe(false));
    expect(result.current.data.ok).toMatchObject({ id: 'ok' });
    expect(result.current.data.gone).toBeNull();
    expect('boom' in result.current.data).toBe(false);
    expect(result.current.failedIds).toEqual(['boom']);
    expect(result.current.isError).toBe(true);
  });

  it('añadir un id no vuelve a pedir ni hace parpadear los ya resueltos', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => Response.json(dto(idOf(input))));
    const { result, rerender } = renderHook(({ ids }: { ids: string[] }) => useSiteCoursesById(ids, true), { wrapper: wrapper(), initialProps: { ids: ['a'] } });
    await waitFor(() => expect(result.current.data.a).toBeDefined());
    rerender({ ids: ['a', 'b'] });
    expect(result.current.data.a).toBeDefined();
    await waitFor(() => expect(result.current.data.b).toBeDefined());
    expect(spy.mock.calls.filter(([u]) => idOf(u) === 'a')).toHaveLength(1);
  });

  it('pasa un AbortSignal a cada petición', async () => {
    const signals: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { signals.push(init?.signal); return Response.json(dto(idOf(input))); });
    const { result } = renderHook(() => useSiteCoursesById(['a', 'b'], true), { wrapper: wrapper() });
    await waitFor(() => expect(result.current.isPending).toBe(false));
    expect(signals).toHaveLength(2);
    for (const sig of signals) expect(sig).toBeInstanceOf(AbortSignal);
  });

  it('no consulta nada si está deshabilitado o sin ids', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    renderHook(() => useSiteCoursesById(['a'], false), { wrapper: wrapper() });
    renderHook(() => useSiteCoursesById([], true), { wrapper: wrapper() });
    await new Promise((r) => setTimeout(r, 10));
    expect(spy).not.toHaveBeenCalled();
  });
});

describe('useSiteCourses', () => {
  afterEach(() => vi.restoreAllMocks());

  it('pide los cursos de todos los periodos, también los ocultos', async () => {
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { urls.push(String(input)); return Response.json({ content: [], totalElements: 0, page: 0, size: 100 }); });
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const { result } = renderHook(() => useSiteCourses({ enabled: true, query: ' mat ' }), { wrapper: ({ children }: { children: ReactNode }) => createElement(QueryClientProvider, { client }, children) });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(urls).toEqual(['/bff/tenant/courses?page=0&size=100&includeHidden=true&period=all&query=mat']);
  });
});
