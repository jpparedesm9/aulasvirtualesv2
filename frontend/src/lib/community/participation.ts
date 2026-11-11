'use client';
import { useInfiniteQuery, type InfiniteData } from '@tanstack/react-query';
import { forumApi } from './api';
import { participationKey } from './keys';
import type { ParticipationPage } from './types';

/** Informe de participación de una actividad, una página por cursor (el servidor ordena por nombre, id); `group` (id de paralelo o `none`) nulo = todos. */
export function useParticipation(courseId: string, spaceId: string, group: string | null = null) {
  return useInfiniteQuery<ParticipationPage, Error, InfiniteData<ParticipationPage, string | null>, ReturnType<typeof participationKey>, string | null>({
    queryKey: participationKey(courseId, spaceId, group),
    queryFn: ({ pageParam }) => forumApi.participation(courseId, spaceId, pageParam, group),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
  });
}
