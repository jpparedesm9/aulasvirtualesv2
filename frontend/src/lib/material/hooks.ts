'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useMemo } from 'react';
import { api } from '@/lib/api/client';
import { useApiQuery } from '@/lib/api/hooks';
import type { CourseMaterialDto, MaterialItemDto, MaterialQuotaDto, MaterialSectionDto, PublicationStatus } from '@/lib/api/types';
import { applyItemMove, applySectionMove } from './outline';
import { uploadMaterialFile, type UploadOptions } from './upload';

export type MaterialView = 'editor' | 'student';
const enc = encodeURIComponent;

export const materialKey = (courseId: string, view: MaterialView) => ['material', courseId, view] as const;
export const materialQuotaKey = (courseId: string) => ['material-quota', courseId] as const;

export function useCourseMaterial(courseId: string, view: MaterialView) {
  return useApiQuery<CourseMaterialDto>(materialKey(courseId, view), `tenant/courses/${enc(courseId)}/material${view === 'student' ? '?view=student' : ''}`);
}

export function useMaterialQuota(courseId: string, enabled = true) {
  return useApiQuery<MaterialQuotaDto>(materialQuotaKey(courseId), `tenant/courses/${enc(courseId)}/material/quota`, { enabled });
}

/** URL firmada (10 min) del archivo de un ítem; `inline` solo se respeta para tipos seguros. */
export function fetchFileUrl(itemId: string, disposition: 'inline' | 'attachment'): Promise<string> {
  return api.get<{ url: string }>(`tenant/items/${enc(itemId)}/file?disposition=${disposition}`).then((r) => r.url);
}

/** Mutaciones del editor. Reordenar es optimista; todo refresca material y cuota al terminar (también si falla). */
export function useMaterialActions(courseId: string) {
  const qc = useQueryClient();
  return useMemo(() => {
    const refresh = () => Promise.all([qc.invalidateQueries({ queryKey: ['material', courseId] }), qc.invalidateQueries({ queryKey: materialQuotaKey(courseId) })]);
    async function run<T>(p: Promise<T>): Promise<T> {
      try { return await p; } finally { await refresh(); }
    }
    // Cancela las consultas en vuelo para que una respuesta vieja no pise la vista optimista.
    const optimistic = async (update: (m: CourseMaterialDto) => CourseMaterialDto) => {
      await qc.cancelQueries({ queryKey: ['material', courseId] });
      qc.setQueryData<CourseMaterialDto>(materialKey(courseId, 'editor'), (m) => (m ? update(m) : m));
    };
    const section = (id: string) => `tenant/sections/${enc(id)}`;
    const item = (id: string) => `tenant/items/${enc(id)}`;
    return {
      createSection: (title: string) => run(api.post<MaterialSectionDto>(`tenant/courses/${enc(courseId)}/sections`, { title: title.trim() })),
      renameSection: (id: string, title: string) => run(api.patch<MaterialSectionDto>(section(id), { title: title.trim() })),
      deleteSection: (id: string) => run(api.delete<void>(section(id))),
      moveSection: async (id: string, position: number) => {
        await optimistic((m) => applySectionMove(m, id, position));
        return run(api.post<MaterialSectionDto>(`${section(id)}/move`, { position }));
      },
      setSectionPublication: (id: string, status: PublicationStatus, publishAt: string | null = null) =>
        run(api.put<MaterialSectionDto>(`${section(id)}/publication`, { status, publishAt })),
      createLink: (sectionId: string, url: string, title?: string) =>
        run(api.post<MaterialItemDto>(`${section(sectionId)}/items`, { kind: 'LINK', url, title: title?.trim() || null })),
      createYouTube: (sectionId: string, url: string, title?: string) =>
        run(api.post<MaterialItemDto>(`${section(sectionId)}/items`, { kind: 'VIDEO', url, title: title?.trim() || null })),
      uploadFile: (sectionId: string, file: File, options: UploadOptions = {}) => run(uploadMaterialFile({ courseId, sectionId, file, ...options })),
      renameItem: (id: string, title: string) => run(api.patch<MaterialItemDto>(item(id), { title: title.trim() })),
      deleteItem: (id: string) => run(api.delete<void>(item(id))),
      moveItem: async (id: string, sectionId: string, position: number) => {
        await optimistic((m) => applyItemMove(m, id, sectionId, position));
        return run(api.post<MaterialItemDto>(`${item(id)}/move`, { sectionId, position }));
      },
      setItemPublication: (id: string, status: PublicationStatus, publishAt: string | null = null) =>
        run(api.put<MaterialItemDto>(`${item(id)}/publication`, { status, publishAt })),
    };
  }, [courseId, qc]);
}

export type MaterialActions = ReturnType<typeof useMaterialActions>;
