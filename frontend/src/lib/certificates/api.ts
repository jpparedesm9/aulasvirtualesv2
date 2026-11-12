import { api } from '@/lib/api/client';
import type { CertificateSettings, MyCertificate, ParticipantsFilter, ParticipantsView, SettingsInput } from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/certificate`;
/** El servidor admite de 1 a 500 estudiantes por petición de visto bueno. */
export const ENDORSE_BATCH = 500;

/** Cliente del certificado del curso (a través del BFF: `/bff/tenant/courses/{courseId}/certificate/…`). */
export const certificatesApi = {
  settings: (courseId: string) => api.get<CertificateSettings>(base(courseId)),
  save: (courseId: string, input: SettingsInput) => api.put<CertificateSettings>(base(courseId), input),
  me: (courseId: string) => api.get<MyCertificate>(`${base(courseId)}/me`),
  participants: (courseId: string, { group, state }: ParticipantsFilter) => {
    const q = new URLSearchParams();
    if (group) q.set('group', group);
    if (state !== 'all') q.set('state', state);
    const qs = q.toString();
    return api.get<ParticipantsView>(`${base(courseId)}/participants${qs ? `?${qs}` : ''}`);
  },
  /** Parte la selección en bloques del máximo que acepta el servidor y devuelve cuántos cambiaron en total. */
  endorse: async (courseId: string, userIds: string[], endorsed: boolean): Promise<{ changed: number }> => {
    let changed = 0;
    for (let i = 0; i < userIds.length; i += ENDORSE_BATCH) {
      const res = await api.put<{ changed: number }>(`${base(courseId)}/endorsements`, { userIds: userIds.slice(i, i + ENDORSE_BATCH), endorsed });
      changed += res.changed;
    }
    return { changed };
  },
};
