import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import type { CourseMaterialDto } from '@/lib/api/types';
import { materialKey, useMaterialActions } from './hooks';

const material: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [
  { id: 's1', title: 'A', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] },
  { id: 's2', title: 'B', summary: '', position: 1, status: 'DRAFT', publishAt: null, visibleToStudents: false, items: [] },
] };

describe('useMaterialActions', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('reorders optimistically, calls the API and refetches', async () => {
    const calls: { url: string; method?: string; body?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? String(init.body) : undefined });
      return Response.json({});
    });
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    qc.setQueryData(materialKey('c1', 'editor'), material);
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMaterialActions('c1'), { wrapper });

    const pending = result.current.moveSection('s2', 0);
    await waitFor(() => expect(qc.getQueryData<CourseMaterialDto>(materialKey('c1', 'editor'))!.sections.map((s) => s.id)).toEqual(['s2', 's1']));
    await pending;
    await waitFor(() => expect(calls[0]).toEqual({ url: '/bff/tenant/sections/s2/move', method: 'POST', body: '{"position":0}' }));
  });
});
