'use client';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { issuedApi, templatesApi } from './admin-api';
import type { CertificateKind, IssuedFilter, IssuedPage, TemplateInput, TemplateView } from './types';

export const templatesKey = ['certificate-templates'] as const;
export const issuedKey = (filter: IssuedFilter) => ['certificates-issued', filter.q, filter.status, filter.from, filter.to, filter.page] as const;

/** Plantillas entre las que elegir para un curso (`certificate:issue` en él, no hace falta `certificate:manage`). */
export function useCourseTemplates(courseId: string) {
  return useQuery<TemplateView[]>({ queryKey: [...templatesKey, 'course', courseId], queryFn: () => templatesApi.listForCourse(courseId) });
}

export function useTemplates({ initialData }: { initialData?: TemplateView[] } = {}) {
  return useQuery<TemplateView[]>({ queryKey: templatesKey, queryFn: templatesApi.list, initialData });
}

/** Marcar una por defecto quita la marca de otra y cambiar una plantilla cambia lo que usan los cursos: se vuelve a leer la lista entera. */
export function useSaveTemplate() {
  const qc = useQueryClient();
  return useMutation<TemplateView, Error, { id: string | null; input: TemplateInput }>({
    mutationFn: ({ id, input }) => (id ? templatesApi.update(id, input) : templatesApi.create(input)),
    onSuccess: () => qc.invalidateQueries({ queryKey: templatesKey }),
  });
}

export function useDeleteTemplate() {
  const qc = useQueryClient();
  return useMutation<void, Error, string>({ mutationFn: templatesApi.remove, onSuccess: () => qc.invalidateQueries({ queryKey: templatesKey }) });
}

export function useTemplatePreview() {
  return useMutation<Blob, Error, { template: TemplateInput; type: CertificateKind }>({ mutationFn: ({ template, type }) => templatesApi.preview(template, type) });
}

/** Mantiene la página anterior mientras llega la siguiente (sin parpadeo al paginar o filtrar). */
export function useIssued(filter: IssuedFilter) {
  return useQuery<IssuedPage>({ queryKey: issuedKey(filter), queryFn: () => issuedApi.list(filter), placeholderData: keepPreviousData });
}

export function useRevokeCertificate() {
  const qc = useQueryClient();
  return useMutation<void, Error, { id: string; reason: string }>({
    mutationFn: ({ id, reason }) => issuedApi.revoke(id, reason),
    // También lo que cuelga de un curso (lista de participantes y «Tu certificado»): revocar se puede hacer desde la pantalla del curso.
    onSettled: () => Promise.all([qc.invalidateQueries({ queryKey: ['certificates-issued'] }), qc.invalidateQueries({ queryKey: ['certificates'] })]),
  });
}
