'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { designerApi } from './api';
import type { DesignBrief, DesignDraft } from './types';

/**
 * File: designer/hooks.ts
 *
 * TanStack Query hooks of the unit design draft. The server page hands over the draft it already read, so nothing is fetched
 * on mount; every mutation answers the full draft and writes it into the cache.
 */

/**
 * Function: designKey
 *
 * Cache key of the draft of a unit.
 */
export const designKey = (sectionId: string) => ['designer', 'design', sectionId] as const;

/**
 * Function: useDesign
 *
 * The draft of a unit.
 *
 * Parameters:
 *
 *    sectionId - Unit the draft belongs to.
 *    initial   - Draft read by the server page; it is never considered stale, so it is not re-read on its own.
 *
 * Returns:
 *
 *    The cached draft (always defined thanks to the initial one).
 */
export function useDesign(sectionId: string, initial: DesignDraft): DesignDraft {
  return useQuery<DesignDraft>({
    queryKey: designKey(sectionId), queryFn: () => designerApi.get(sectionId), initialData: initial, staleTime: Infinity,
  }).data;
}

/** Saves the six fields (marks the draft as saved) and caches the returned draft. */
export function useSaveDesign(sectionId: string) {
  const qc = useQueryClient();
  return useMutation<DesignDraft, Error, DesignBrief>({
    mutationFn: (brief) => designerApi.save(sectionId, brief),
    onSuccess: (draft) => qc.setQueryData(designKey(sectionId), draft),
  });
}

/** Adds a pasted-text source and caches the returned draft. */
export function useAddSource(sectionId: string) {
  const qc = useQueryClient();
  return useMutation<DesignDraft, Error, { title: string; body: string }>({
    mutationFn: (source) => designerApi.addSource(sectionId, source),
    onSuccess: (draft) => qc.setQueryData(designKey(sectionId), draft),
  });
}

/** Removes a source (by id) and caches the returned draft. */
export function useRemoveSource(sectionId: string) {
  const qc = useQueryClient();
  return useMutation<DesignDraft, Error, string>({
    mutationFn: (sourceId) => designerApi.removeSource(sectionId, sourceId),
    onSuccess: (draft) => qc.setQueryData(designKey(sectionId), draft),
  });
}
