import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { designKey, useAddSource, useDesign, useRemoveSource, useSaveDesign } from './hooks';
import type { DesignBrief, DesignDraft } from './types';

const SECTION = 'sec-1';
const brief: DesignBrief = {
  objective: 'Understand fractions and use them in daily life', durationWeeks: 2, level: '', language: 'es', tone: 'WARM',
  blocks: ['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT', 'LIVE'],
};
const initial: DesignDraft = {
  sectionId: SECTION, courseId: 'course-1', saved: false, brief: { ...brief, objective: '' }, sources: [], levelSuggestions: [], ai: 'READY', updatedAt: null,
};

let client: QueryClient;
let calls: { url: string; method: string; body: unknown }[];

function wrapper({ children }: { children: ReactNode }) {
  return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
}

function respondWith(draft: DesignDraft) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET', body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined });
    return Response.json(draft, { status: init?.method === 'POST' ? 201 : 200 });
  });
}

beforeEach(() => {
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  calls = [];
});
afterEach(() => vi.restoreAllMocks());

describe('designer hooks', () => {
  it('serves the initial draft without fetching', () => {
    respondWith(initial);
    const { result } = renderHook(() => useDesign(SECTION, initial), { wrapper });
    expect(result.current).toEqual(initial);
    expect(calls).toHaveLength(0);
  });

  it('saveWritesTheReturnedDraftIntoTheCache', async () => {
    const saved: DesignDraft = { ...initial, saved: true, brief, levelSuggestions: ['10th grade'], updatedAt: '2026-12-11T15:04:05Z' };
    respondWith(saved);
    const { result } = renderHook(() => ({ draft: useDesign(SECTION, initial), save: useSaveDesign(SECTION) }), { wrapper });

    await act(() => result.current.save.mutateAsync(brief));

    expect(calls).toEqual([{ url: `/bff/tenant/sections/${SECTION}/design`, method: 'PUT', body: brief }]);
    expect(client.getQueryData(designKey(SECTION))).toEqual(saved);
    await waitFor(() => expect(result.current.draft).toEqual(saved));
  });

  it('addSourceUpdatesTheSourceListWithoutTouchingTheBrief', async () => {
    const withSource: DesignDraft = { ...initial, sources: [{ id: 's1', kind: 'TEXT', title: 'Teacher guide', words: 812 }] };
    respondWith(withSource);
    const { result } = renderHook(() => ({ draft: useDesign(SECTION, initial), add: useAddSource(SECTION) }), { wrapper });

    await act(() => result.current.add.mutateAsync({ title: 'Teacher guide', body: 'text' }));

    expect(calls).toEqual([{ url: `/bff/tenant/sections/${SECTION}/design/sources`, method: 'POST', body: { title: 'Teacher guide', body: 'text' } }]);
    await waitFor(() => expect(result.current.draft.sources).toEqual(withSource.sources));
    expect(result.current.draft.brief).toEqual(initial.brief);
    expect(result.current.draft.saved).toBe(false);
  });

  it('removeSourceDropsIt', async () => {
    const withSource: DesignDraft = { ...initial, sources: [{ id: 's1', kind: 'TEXT', title: 'Teacher guide', words: 812 }] };
    client.setQueryData(designKey(SECTION), withSource);
    respondWith(initial);
    const { result } = renderHook(() => ({ draft: useDesign(SECTION, withSource), remove: useRemoveSource(SECTION) }), { wrapper });

    await act(() => result.current.remove.mutateAsync('s1'));

    expect(calls).toEqual([{ url: `/bff/tenant/sections/${SECTION}/design/sources/s1`, method: 'DELETE', body: undefined }]);
    await waitFor(() => expect(result.current.draft.sources).toEqual([]));
  });
});
