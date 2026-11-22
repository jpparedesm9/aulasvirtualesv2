'use client';
import { useQuery } from '@tanstack/react-query';
import { gamificationApi } from './api';
import { courseBadgesKey } from './keys';
import type { CourseBadges } from './types';

export { courseBadgesKey };

/**
 * Function: useCourseBadges
 *
 * Badges of the whole course in ONE request per screen (not per report page); the view looks up each row by `userId`.
 * With `isError` and previous data TanStack keeps `data`: the view must keep showing them.
 */
export function useCourseBadges(courseId: string) {
  return useQuery<CourseBadges>({ queryKey: courseBadgesKey(courseId), queryFn: () => gamificationApi.courseBadges(courseId) });
}
