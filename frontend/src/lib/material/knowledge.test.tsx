import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import type { CourseMaterialDto } from '@/lib/api/types';
import { materialKey } from './hooks';
import { useRequestVideoTranscription, videoKnowledgeKey } from './knowledge';

const material = (analysisStatus: string): CourseMaterialDto => ({ courseId: 'c1', canEdit: true, sections: [{ id: 's1', title: 'A', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [
  { id: 'i1', sectionId: 's1', kind: 'VIDEO', block: 'RESOURCES', title: 'V', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null,
    video: { videoId: 'm', provider: 'VIDEO_SERVICE', externalId: 'x', status: 'READY', durationSeconds: 60, thumbnailUrl: null, embedUrl: null, hasKnowledge: false, analysisStatus: analysisStatus as never } },
  { id: 'i2', sectionId: 's1', kind: 'VIDEO', block: 'RESOURCES', title: 'W', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null,
    video: { videoId: 'n', provider: 'VIDEO_SERVICE', externalId: 'y', status: 'READY', durationSeconds: 60, thumbnailUrl: null, embedUrl: null, hasKnowledge: false, analysisStatus: 'none' } }] }] });

describe('useRequestVideoTranscription', () => {
  afterEach(() => vi.restoreAllMocks());
  const setup = () => {
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    qc.setQueryData(materialKey('c1', 'editor'), material('none'));
    qc.setQueryData(materialKey('c1', 'student'), material('none'));
    qc.setQueryData(videoKnowledgeKey('i1'), { stale: true });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    return { qc, ...renderHook(() => useRequestVideoTranscription('c1', 'i1'), { wrapper }) };
  };
  const status = (qc: QueryClient, view: 'editor' | 'student', id: string) =>
    qc.getQueryData<CourseMaterialDto>(materialKey('c1', view))!.sections[0]!.items.find((i) => i.id === id)!.video!.analysisStatus;

  it('putsOnlyThatVideoInQueuedInBothMaterialViewsAndInvalidatesTheRelatedQueries', async () => {
    // El refetch tras invalidar no debe pisar la comprobación: sin observadores activos solo se marca como obsoleta.
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ arev: 2, status: 'queued' }, { status: 202 }));
    const { qc, result } = setup();
    await act(async () => { await result.current.mutateAsync(); });
    expect(fetch).toHaveBeenCalledWith('/bff/tenant/items/i1/knowledge/request', expect.objectContaining({ method: 'POST', body: undefined }));
    expect(status(qc, 'editor', 'i1')).toBe('queued');
    expect(status(qc, 'student', 'i1')).toBe('queued');
    expect(status(qc, 'editor', 'i2')).toBe('none');
    expect(qc.getQueryState(materialKey('c1', 'editor'))!.isInvalidated).toBe(true);
    expect(qc.getQueryState(videoKnowledgeKey('i1'))!.isInvalidated).toBe(true);
  });

  it('sendsReanalyzeOnlyWhenAsked', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ arev: 2, status: 'queued' }, { status: 202 }));
    const { result } = setup();
    await act(async () => { await result.current.mutateAsync({ reanalyze: true }); });
    expect(JSON.parse((fetch.mock.calls[0]![1] as RequestInit).body as string)).toEqual({ reanalyze: true });
  });

  it('leavesTheCacheUntouchedWhenTheServiceRejects', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 409, code: 'VIDEO_ANALYSIS_NOT_ENABLED', detail: 'apagado' }), { status: 409, headers: { 'content-type': 'application/problem+json' } }));
    const { qc, result } = setup();
    await act(async () => { await result.current.mutateAsync().catch(() => undefined); });
    await waitFor(() => expect(result.current.isError).toBe(true));
    expect(status(qc, 'editor', 'i1')).toBe('none');
  });
});
