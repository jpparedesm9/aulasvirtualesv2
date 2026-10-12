'use client';
import { useQuery } from '@tanstack/react-query';
import { gamificationApi } from './api';
import { myBadgesKey } from './keys';
import type { MyBadges } from './types';

export { myBadgesKey };

/** Insignias propias. Con `isError` y datos previos (refetch fallido) TanStack conserva `data`: la vista debe seguir mostrándolos. */
export function useMyBadges() {
  return useQuery<MyBadges>({ queryKey: myBadgesKey, queryFn: gamificationApi.myBadges });
}
