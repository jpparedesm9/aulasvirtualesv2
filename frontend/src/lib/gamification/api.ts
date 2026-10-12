import { api } from '@/lib/api/client';
import type { CourseBadges, MyBadges } from './types';

export const gamificationApi = {
  /** Insignias propias, en el orden del catálogo. */
  myBadges: () => api.get<MyBadges>('tenant/gamification/me/badges'),
  /** Insignias de los estudiantes efectivos del curso (solo docentes). */
  courseBadges: (courseId: string) => api.get<CourseBadges>(`tenant/courses/${encodeURIComponent(courseId)}/gamification/students`),
};
