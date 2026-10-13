import { api } from '@/lib/api/client';
import type { VideoSpace } from './types';

const enc = encodeURIComponent;

export const videoCommentsApi = {
  /** 404: el ítem no es un vídeo con comentarios (o no es visible para quien pregunta). */
  space: (courseId: string, itemId: string) => api.get<VideoSpace>(`tenant/courses/${enc(courseId)}/forum/video/by-item/${enc(itemId)}`),
};
