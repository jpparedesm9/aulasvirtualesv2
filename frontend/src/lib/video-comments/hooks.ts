'use client';
import { useQuery } from '@tanstack/react-query';
import { isApiError } from '@/lib/api/problem';
import { videoCommentsApi } from './api';
import { videoSpaceKey } from './keys';
import type { VideoSpace } from './types';

export { videoSpaceKey };

/** Espacio de comentarios de un vídeo; `null` = no hay panel (404), que no es un error de pantalla. */
export function useVideoSpace(courseId: string, itemId: string, enabled = true) {
  return useQuery<VideoSpace | null>({
    queryKey: videoSpaceKey(courseId, itemId),
    enabled,
    queryFn: async () => {
      try { return await videoCommentsApi.space(courseId, itemId); } catch (e) {
        if (isApiError(e) && e.status === 404) return null;
        throw e;
      }
    },
  });
}
