import { api } from '@/lib/api/client';
import { parseProblem } from '@/lib/api/problem';
import { refreshOnce } from '@/lib/auth/client';
import { ISSUED_PAGE_SIZE, type CertificateKind, type IssuedFilter, type IssuedPage, type TemplateInput, type TemplateView } from './types';

const enc = encodeURIComponent;
const templates = 'tenant/certificate-templates';

/** Cliente de las plantillas de certificado (a través del BFF: `/bff/tenant/certificate-templates/…`). Todo `PUT` lleva la plantilla completa. */
export const templatesApi = {
  list: () => api.get<TemplateView[]>(templates),
  /** Para elegir la del curso: basta `certificate:issue` en él. */
  listForCourse: (courseId: string) => api.get<TemplateView[]>(`${templates}?courseId=${enc(courseId)}`),
  create: (input: TemplateInput) => api.post<TemplateView>(templates, input),
  update: (id: string, input: TemplateInput) => api.put<TemplateView>(`${templates}/${enc(id)}`, input),
  remove: (id: string) => api.delete<void>(`${templates}/${enc(id)}`),
  /** PDF de ejemplo con la plantilla sin guardar. No es JSON, así que no pasa por `apiFetch`: un 401 se reintenta una vez tras renovar la sesión. */
  preview: async (template: TemplateInput, type: CertificateKind, retry = true): Promise<Blob> => {
    const res = await fetch(`/bff/${templates}/preview`, {
      method: 'POST', credentials: 'same-origin', headers: { 'content-type': 'application/json', accept: 'application/pdf, application/problem+json' },
      body: JSON.stringify({ template, type }),
    });
    if (res.ok) return res.blob();
    const err = await parseProblem(res);
    if (res.status === 401 && retry && (err.code === 'TOKEN_INVALID' || err.code === 'UNAUTHORIZED') && await refreshOnce()) return templatesApi.preview(template, type, false);
    throw err;
  },
};

/** El PDF pasa por el BFF (`302` a una URL firmada): el navegador sigue la redirección con la sesión de la institución. */
export const issuedPdfHref = (id: string) => `/bff/tenant/certificates/${enc(id)}/pdf`;

/** Lista de la institución y revocación (`certificate:manage`). */
export const issuedApi = {
  list: ({ q, status, from, to, page }: IssuedFilter) => {
    const params = new URLSearchParams();
    if (q.trim()) params.set('q', q.trim());
    if (status) params.set('status', status);
    if (from) params.set('from', from);
    if (to) params.set('to', to);
    params.set('page', String(page));
    params.set('size', String(ISSUED_PAGE_SIZE));
    return api.get<IssuedPage>(`tenant/certificates?${params.toString()}`);
  },
  revoke: (id: string, reason: string) => api.post<void>(`tenant/certificates/${enc(id)}/revoke`, { reason: reason.trim() }),
};
