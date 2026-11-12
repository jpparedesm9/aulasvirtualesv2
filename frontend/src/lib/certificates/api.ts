import { api } from '@/lib/api/client';
import { ORDER_BATCH, type CertificateKind, type CertificateSettings, type IssuedRef, type MyCertificate, type MyIssuedCertificate, type OrderKind, type OrderProgress, type ParticipantsFilter, type ParticipantsView, type SettingsInput } from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/certificate`;
/** El servidor admite de 1 a 500 estudiantes por petición de visto bueno. */
export const ENDORSE_BATCH = 500;

/** Cliente del certificado del curso (a través del BFF: `/bff/tenant/courses/{courseId}/certificate/…`). */
export const certificatesApi = {
  /** «Mis certificados»: todo lo recibido, en cualquier curso. */
  mine: () => api.get<MyIssuedCertificate[]>('tenant/me/certificates'),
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
  /** `note`: nota interna opcional; el servidor responde 409 si la persona ya tiene uno vigente de ese tipo. */
  issue: (courseId: string, input: { userId: string; type: CertificateKind; note?: string }) => api.post<IssuedRef>(`${base(courseId)}/issue`, input),
  regenerate: (courseId: string, certificateId: string) => api.post<IssuedRef>(`${base(courseId)}/certificates/${enc(certificateId)}/regenerate`),
  /** Parte las personas en órdenes del máximo que acepta el servidor; sin personas, una sola orden para todo el curso. Devuelve los ids. */
  createOrders: async (courseId: string, kind: OrderKind, userIds?: string[]): Promise<string[]> => {
    const bodies = userIds === undefined ? [{ kind }] : Array.from({ length: Math.ceil(userIds.length / ORDER_BATCH) }, (_, i) => ({ kind, userIds: userIds.slice(i * ORDER_BATCH, (i + 1) * ORDER_BATCH) }));
    const ids: string[] = [];
    for (const body of bodies) ids.push((await api.post<{ orderId: string }>(`${base(courseId)}/orders`, body)).orderId);
    return ids;
  },
  order: (courseId: string, orderId: string) => api.get<OrderProgress>(`${base(courseId)}/orders/${enc(orderId)}`),
};
