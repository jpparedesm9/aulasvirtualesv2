import { api } from '@/lib/api/client';
import type { MyBadges } from './types';

export const gamificationApi = {
  /** Insignias propias, en el orden del catálogo. */
  myBadges: () => api.get<MyBadges>('tenant/gamification/me/badges'),
};
