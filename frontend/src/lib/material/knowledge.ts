'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api/client';
import { parseProblem } from '@/lib/api/problem';
import type { CourseMaterialDto, VideoKnowledgeDto, VideoSearchHit } from '@/lib/api/types';
import { refreshOnce } from '@/lib/auth/client';
import { materialKey } from './hooks';

const enc = encodeURIComponent;
/** El servidor la marca `private, max-age=300`: se reutiliza 5 min y no se reintenta (un 404 = no hay conocimiento, no un fallo). */
const KNOWLEDGE_TTL_MS = 5 * 60_000;

export const videoKnowledgeKey = (itemId: string) => ['video-knowledge', itemId] as const;

/** Conocimiento del vídeo de un ítem (spec VIDEO_SERVICE §3.9). Sin `redirectOn401`: es una lectura secundaria bajo el reproductor. */
export function useVideoKnowledge(itemId: string, enabled = true) {
  return useQuery<VideoKnowledgeDto>({
    queryKey: videoKnowledgeKey(itemId),
    queryFn: () => apiFetch<VideoKnowledgeDto>(`tenant/items/${enc(itemId)}/knowledge`, { redirectOn401: false }),
    enabled, retry: false, staleTime: KNOWLEDGE_TTL_MS, gcTime: KNOWLEDGE_TTL_MS,
  });
}

/** Búsqueda semántica en los vídeos del curso: cada llamada cuesta un embedding, así que solo se lanza al enviar el formulario. */
export function searchCourseVideos(courseId: string, q: string, limit = 10): Promise<VideoSearchHit[]> {
  const qs = new URLSearchParams({ q, limit: String(limit) });
  return apiFetch<VideoSearchHit[]>(`tenant/courses/${enc(courseId)}/videos/search?${qs}`);
}

/** Descarga el Markdown del conocimiento (solo editores): se pide por el BFF (con la sesión) y se guarda con un <a download> efímero; nunca se renderiza. */
export async function downloadKnowledgeMarkdown(itemId: string, filename: string): Promise<void> {
  const url = `/bff/tenant/items/${enc(itemId)}/knowledge/markdown`;
  const get = () => fetch(url, { credentials: 'same-origin', headers: { accept: 'text/markdown, application/problem+json' } });
  let res = await get();
  if (res.status === 401 && await refreshOnce()) res = await get();
  if (!res.ok) throw await parseProblem(res);
  const href = URL.createObjectURL(await res.blob());
  try {
    const a = document.createElement('a');
    a.href = href;
    a.download = filename;
    a.rel = 'noopener';
    document.body.appendChild(a);
    a.click();
    a.remove();
  } finally {
    setTimeout(() => URL.revokeObjectURL(href), 0);
  }
}

/** Pide la transcripción de un vídeo del servicio (solo editores). `reanalyze` solo sale de «Volver a transcribir»: «Transcribir» nunca lo envía. */
export function requestVideoTranscription(itemId: string, reanalyze = false): Promise<{ arev: number; status: string }> {
  return apiFetch<{ arev: number; status: string }>(`tenant/items/${enc(itemId)}/knowledge/request`, { method: 'POST', body: reanalyze ? { reanalyze: true } : undefined });
}

/**
 * Mutación de «Transcribir» / «Volver a transcribir». Al aceptarse (202) el vídeo pasa a `queued` en la caché del material (editor y alumno:
 * el aula de quien edita lee la vista de alumno) para que la insignia «Transcribiendo…» salga ya; después se relee todo y el sondeo
 * del material sigue hasta que llegue «Transcrito».
 */
export function useRequestVideoTranscription(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<{ arev: number; status: string }, Error, { reanalyze?: boolean } | void>({
    mutationFn: (v) => requestVideoTranscription(itemId, v?.reanalyze === true),
    onSuccess: async () => {
      const queue = (m: CourseMaterialDto | undefined) => m && { ...m, sections: m.sections.map((s) => ({ ...s, items: s.items.map((i) => (i.id === itemId && i.video ? { ...i, video: { ...i.video, analysisStatus: 'queued' as const } } : i)) })) };
      for (const view of ['editor', 'student'] as const) qc.setQueryData<CourseMaterialDto>(materialKey(courseId, view), queue);
      await Promise.all([qc.invalidateQueries({ queryKey: ['material', courseId] }), qc.invalidateQueries({ queryKey: videoKnowledgeKey(itemId) })]);
    },
  });
}
