'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { scormApi, scormResultsApi } from './api';
import type { CreateScormInput, LaunchView, PersonDetail, PersonPage, ResultFilter, ScormActivity, ScormCreated, ScormMe, ScormPackage, ScormPatch } from './types';

export { scormAvailabilityKey, useScormAvailability } from './availability';

/** Everything of an activity (configuration, packages, student view, results): invalidating it refreshes it all. */
/**
 * File: scorm/hooks.ts
 *
 * TanStack Query hooks of the SCORM activities: configuration and package (staff), student view, player launch and
 * results.
 */

/**
 * Function: scormKey
 *
 * Cache root of a SCORM activity.
 */
export const scormKey = (courseId: string, itemId: string) => ['scorm', courseId, itemId] as const;
export const scormStaffKey = (courseId: string, itemId: string) => [...scormKey(courseId, itemId), 'staff'] as const;
export const scormMeKey = (courseId: string, itemId: string) => [...scormKey(courseId, itemId), 'me'] as const;
export const scormResultsKey = (courseId: string, itemId: string) => [...scormKey(courseId, itemId), 'results'] as const;
const peopleKey = (courseId: string, itemId: string) => [...scormResultsKey(courseId, itemId), 'people'] as const;

/** How often a package's status is re-read while it is being processed. */
export const PROCESSING_POLL_MS = 3_000;

/** Creates the activity: refreshes the course material (the new item). */
export function useCreateScorm(courseId: string) {
  const qc = useQueryClient();
  return useMutation<ScormCreated, Error, { sectionId: string; input: CreateScormInput }>({
    mutationFn: ({ sectionId, input }) => scormApi.create(courseId, sectionId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['material', courseId] }),
  });
}

const processing = (a: ScormActivity | undefined) => a?.current?.status === 'PROCESSING' || a?.replacement?.status === 'PROCESSING';

/**
 * Function: useScormStaff
 *
 * The activity for the staff. It is re-read every <PROCESSING_POLL_MS> while a package (current or replacement) is `PROCESSING`.
 */
export function useScormStaff(courseId: string, itemId: string, enabled = true) {
  return useQuery<ScormActivity>({
    queryKey: scormStaffKey(courseId, itemId), queryFn: () => scormApi.get(courseId, itemId), enabled,
    refetchInterval: (q) => (processing(q.state.data) ? PROCESSING_POLL_MS : false),
  });
}

/** `PATCH` of the configuration; the title also changes the material. */
export function useSaveScorm(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<ScormActivity, Error, ScormPatch>({
    mutationFn: (patch) => scormApi.update(courseId, itemId, patch),
    onSuccess: (saved) => {
      qc.setQueryData(scormStaffKey(courseId, itemId), saved);
      return Promise.all([qc.invalidateQueries({ queryKey: scormMeKey(courseId, itemId) }), qc.invalidateQueries({ queryKey: ['material', courseId] })]);
    },
  });
}

/** A newly uploaded package (current or replacement): the activity is re-read to see it `PROCESSING`. */
export function useRefreshScormStaff(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return (_pkg?: ScormPackage) => qc.invalidateQueries({ queryKey: scormStaffKey(courseId, itemId) });
}

/**
 * The student's view. It is read again every time it mounts (`refetchOnMount: 'always'`): on returning from the player the dates,
 * the attempts and the grade changed, and an old copy would offer «Comenzar» on an attempt already started.
 */
export function useScormMe(courseId: string, itemId: string, enabled = true) {
  return useQuery<ScormMe>({ queryKey: scormMeKey(courseId, itemId), queryFn: () => scormApi.me(courseId, itemId), enabled, refetchOnMount: 'always' });
}

// ---- player

/**
 * Function: scormLaunchKey
 *
 * Separate from <scormKey> on purpose: invalidating the activity must not relaunch (and reload) the open content.
 */
export const scormLaunchKey = (courseId: string, itemId: string) => ['scorm-launch', courseId, itemId] as const;

/**
 * Interface: LaunchOptions
 *
 * Hooks of the <useScormLaunch> launch.
 */
export interface LaunchOptions {
  /**
   * It is read on **every** launch (it is not part of the key): «new attempt» applies only to the first launch that succeeds. If it
   * were repeated (reload, «Reintentar» with an expired token) and the last attempt were already finished, the server would create another.
   */
  newAttempt?: () => boolean;
  /** Runs before each launch (pending local copies are sent first, R7). */
  prepare?: () => Promise<void>;
  /** After each launch that succeeds, with what was requested. */
  launched?: (view: LaunchView, asked: { newAttempt: boolean }) => void;
}

/**
 * Function: useScormLaunch
 *
 * The player launch, requested **on every mount** (`refetchOnMount: 'always'`, no cache after unmounting): the token and the status
 * change. It is never relaunched on its own (focus, network): relaunching reloads the content. Use only with `isFetchedAfterMount`.
 */
export function useScormLaunch(courseId: string, itemId: string, { newAttempt, prepare, launched }: LaunchOptions = {}) {
  return useQuery<LaunchView>({
    queryKey: scormLaunchKey(courseId, itemId),
    queryFn: async () => {
      await prepare?.();
      const asked = { newAttempt: newAttempt?.() ?? false };
      const view = await scormApi.launch(courseId, itemId, asked);
      launched?.(view, asked);
      return view;
    },
    refetchOnMount: 'always', refetchOnWindowFocus: false, refetchOnReconnect: false, staleTime: Infinity, gcTime: 0, retry: false,
  });
}

// ---- staff results

/** The people table, 50 at a time by cursor; changing the filter starts over. */
export function useScormResults(courseId: string, itemId: string, filter: ResultFilter, enabled = true) {
  return useInfiniteQuery<PersonPage, Error, { pages: PersonPage[]; pageParams: (string | null)[] }, readonly unknown[], string | null>({
    queryKey: [...peopleKey(courseId, itemId), 'list', filter.group ?? 'ALL', filter.state ?? 'ALL'],
    queryFn: ({ pageParam }) => scormResultsApi.people(courseId, itemId, filter, pageParam),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
    refetchOnMount: 'always',
    enabled,
  });
}

/** A person's attempts; `userId` null: no query. */
export function useScormPerson(courseId: string, itemId: string, userId: string | null) {
  return useQuery<PersonDetail>({
    queryKey: [...peopleKey(courseId, itemId), 'one', userId ?? ''], queryFn: () => scormResultsApi.person(courseId, itemId, userId!), enabled: !!userId, refetchOnMount: 'always',
  });
}

/** Deletes all of a person's attempts: refreshes the table, the activity (its count) and the student's view. */
export function useDeleteScormAttempts(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<{ deleted: number }, Error, string>({
    mutationFn: (userId) => scormResultsApi.deleteAttempts(courseId, itemId, userId),
    onSuccess: () => Promise.all([
      qc.invalidateQueries({ queryKey: scormResultsKey(courseId, itemId) }),
      qc.invalidateQueries({ queryKey: scormStaffKey(courseId, itemId) }),
      qc.invalidateQueries({ queryKey: scormMeKey(courseId, itemId) }),
    ]),
  });
}
