'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useMemo, useRef } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { api } from '@/lib/api/client';
import { useApiQuery } from '@/lib/api/hooks';
import type { CourseMaterialDto, ItemBlock, MaterialItemDto, MaterialQuotaDto, MaterialSectionDto, PublicationStatus, VideoStatus } from '@/lib/api/types';
import { pollInterval } from '@/lib/data-saver/poll';
import { applyItemMove, applySectionMove } from './outline';
import { uploadMaterialFile, type UploadOptions } from './upload';
import type { UploadTask } from './upload-task';
import { startVideoUpload } from './video-uploads';

export type MaterialView = 'editor' | 'student';
const enc = encodeURIComponent;
/** El apartado solo viaja en el cuerpo si se indica (ausente = lo decide el backend o se conserva). */
const withBlock = (block: ItemBlock | undefined) => (block ? { block } : {});

export const materialKey = (courseId: string, view: MaterialView) => ['material', courseId, view] as const;
export const materialQuotaKey = (courseId: string) => ['material-quota', courseId] as const;

const PENDING_VIDEO: ReadonlySet<VideoStatus> = new Set<VideoStatus>(['CREATED', 'UPLOADING', 'PROCESSING']);

/** Proveedores que codifican fuera (Bunny y el servicio de vídeo): el estado cambia sin que el navegador haga nada. S3 queda READY al completar. */
const ASYNC_PROVIDERS: ReadonlySet<string> = new Set(['BUNNY', 'VIDEO_SERVICE']);

/** Cuánto se espera, como mucho, a que la ingesta del conocimiento termine tras un análisis `ready` antes de dejar de sondear (y de decir «Transcribiendo…»). */
export const INGEST_WAIT_MS = 10 * 60_000;

const isService = (i: MaterialItemDto) => i.video != null && i.video.provider === 'VIDEO_SERVICE';

/** ¿Algún vídeo del servicio tiene el análisis `ready` pero la ingesta del conocimiento aún no ha llegado? */
function waitingForIngest(m: CourseMaterialDto | undefined): boolean {
  return Boolean(m?.sections.some((s) => s.items.some((i) => isService(i) && i.video!.analysisStatus === 'ready' && i.video!.hasKnowledge !== true)));
}

/**
 * ¿Algún vídeo de Bunny o del servicio de vídeo sigue subiéndose o procesándose, o uno del servicio se está transcribiendo? La transcripción
 * (`queued`/`running`, o `ready` con la ingesta del conocimiento aún pendiente hasta `ingestExpired`) solo se sondea en la vista del editor:
 * el estado del análisis ni siquiera llega al alumno. Mientras tanto la lista se refresca sola.
 */
export function hasPendingVideos(m: CourseMaterialDto | undefined, view: MaterialView = 'editor', ingestExpired = false): boolean {
  const editor = view === 'editor';
  return Boolean(m?.sections.some((s) => s.items.some((i) => i.video != null && ASYNC_PROVIDERS.has(i.video.provider)
    && (PENDING_VIDEO.has(i.video.status) || (editor && isService(i) && (i.video.analysisStatus === 'queued' || i.video.analysisStatus === 'running'
      || (!ingestExpired && i.video.analysisStatus === 'ready' && i.video.hasKnowledge !== true)))))));
}

/** `initialData`: el material ya leído en el servidor (página de la unidad), que siembra la caché con la misma clave. */
export function useCourseMaterial(courseId: string, view: MaterialView, enabled = true, initialData?: CourseMaterialDto) {
  const ingestSince = useRef<number | null>(null);   // desde cuándo se espera una ingesta (acota el sondeo)
  const { active } = useDataSaver();   // con el ahorro de datos el sondeo se espacia (×5)
  return useApiQuery<CourseMaterialDto>(materialKey(courseId, view), `tenant/courses/${enc(courseId)}/material${view === 'student' ? '?view=student' : ''}`,
    { enabled, initialData, refetchInterval: (m) => {
      if (!waitingForIngest(m)) ingestSince.current = null;
      else ingestSince.current ??= Date.now();
      const expired = ingestSince.current != null && Date.now() - ingestSince.current >= INGEST_WAIT_MS;
      return hasPendingVideos(m, view, expired) ? pollInterval(10_000, active) : false;
    } });
}

export function useMaterialQuota(courseId: string, enabled = true) {
  return useApiQuery<MaterialQuotaDto>(materialQuotaKey(courseId), `tenant/courses/${enc(courseId)}/material/quota`, { enabled });
}

/** URL firmada (10 min) del archivo de un ítem; `inline` solo se respeta para tipos seguros. */
export function fetchFileUrl(itemId: string, disposition: 'inline' | 'attachment'): Promise<string> {
  return api.get<{ url: string }>(`tenant/items/${enc(itemId)}/file?disposition=${disposition}`).then((r) => r.url);
}

// Estado por curso: mutaciones en vuelo, cola de movimientos y si alguna cambió lo obligatorio para el certificado. Es de módulo porque
// varias instancias del hook comparten el curso.
const inflight = new Map<string, { count: number; moves: Promise<unknown>; certificates: boolean }>();

/**
 * Lo del certificado del curso (`certificatesKey` de `@/lib/certificates/hooks`, escrita aquí para no arrastrar ese módulo al código de la
 * ficha). Publicar, despublicar, borrar o cambiar la marca «obligatorio» cambia los obligatorios vivos: resumen, lista y «Tu certificado».
 */
const certificatesKey = (courseId: string) => ['certificates', courseId] as const;

/**
 * Mutaciones del editor. Reordenar es optimista. El refresco (invalidate de material y cuota, y del certificado si alguna cambió lo
 * obligatorio) ocurre SOLO cuando termina la última mutación en vuelo del curso, también si falla (así se revierte al estado del servidor
 * sin parpadeos intermedios). Los POST de mover
 * de un mismo curso salen en orden de emisión: las posiciones son absolutas y el estado final del servidor debe coincidir con el optimista.
 */
export function useMaterialActions(courseId: string) {
  const qc = useQueryClient();
  return useMemo(() => {
    const refresh = (certificates = false) => Promise.all([
      qc.invalidateQueries({ queryKey: ['material', courseId] }), qc.invalidateQueries({ queryKey: materialQuotaKey(courseId) }),
      ...(certificates ? [qc.invalidateQueries({ queryKey: certificatesKey(courseId) })] : []),
    ]);
    async function run<T>(work: () => Promise<T>, { certificates = false }: { certificates?: boolean } = {}): Promise<T> {
      const state = inflight.get(courseId) ?? { count: 0, moves: Promise.resolve(), certificates: false };
      state.count += 1;
      state.certificates ||= certificates;
      inflight.set(courseId, state);
      try { return await work(); } finally {
        state.count -= 1;
        if (state.count === 0) {
          inflight.delete(courseId);
          await refresh(state.certificates);
        }
      }
    }
    /** Cambia los obligatorios vivos del curso: al terminar refresca también el certificado. */
    const required = { certificates: true };
    // Las subidas pueden durar minutos: no retienen el refresco de las demás mutaciones. Si hay otras en vuelo, la última se encarga de refrescar.
    async function runUpload<T>(work: () => Promise<T>): Promise<T> {
      try { return await work(); } finally { if (!inflight.has(courseId)) await refresh(); }
    }
    /** Mueve de forma optimista y encola el POST tras los movimientos anteriores del curso. */
    function move<T>(update: (m: CourseMaterialDto) => CourseMaterialDto, send: () => Promise<T>, options?: { certificates?: boolean }): Promise<T> {
      return run(async () => {
        // Cancela las consultas en vuelo para que una respuesta vieja no pise la vista optimista.
        await qc.cancelQueries({ queryKey: ['material', courseId] });
        qc.setQueryData<CourseMaterialDto>(materialKey(courseId, 'editor'), (m) => (m ? update(m) : m));
        const state = inflight.get(courseId)!;
        const result = state.moves.then(send, send);
        state.moves = result.catch(() => undefined);
        return result;
      }, options);
    }
    const section = (id: string) => `tenant/sections/${enc(id)}`;
    const item = (id: string) => `tenant/items/${enc(id)}`;
    return {
      createSection: (title: string) => run(() => api.post<MaterialSectionDto>(`tenant/courses/${enc(courseId)}/sections`, { title: title.trim() })),
      renameSection: (id: string, title: string) => run(() => api.patch<MaterialSectionDto>(section(id), { title: title.trim() })),
      deleteSection: (id: string) => run(() => api.delete<void>(section(id)), required),
      moveSection: (id: string, position: number) =>
        move((m) => applySectionMove(m, id, position), () => api.post<MaterialSectionDto>(`${section(id)}/move`, { position })),
      setSectionPublication: (id: string, status: PublicationStatus, publishAt: string | null = null) =>
        run(() => api.put<MaterialSectionDto>(`${section(id)}/publication`, { status, publishAt }), required),
      createLink: (sectionId: string, url: string, title?: string, block?: ItemBlock) =>
        run(() => api.post<MaterialItemDto>(`${section(sectionId)}/items`, { kind: 'LINK', url, title: title?.trim() || null, ...withBlock(block) })),
      createYouTube: (sectionId: string, url: string, title?: string, block?: ItemBlock) =>
        run(() => api.post<MaterialItemDto>(`${section(sectionId)}/items`, { kind: 'VIDEO', url, title: title?.trim() || null, ...withBlock(block) })),
      uploadFile: (sectionId: string, file: File, options: UploadOptions = {}) => runUpload(() => uploadMaterialFile({ courseId, sectionId, file, ...options })),
      /** Subida directa a Bunny (TUS). Devuelve la tarea al instante; la lista se refresca cuando el ítem existe y al terminar. */
      uploadVideo: (sectionId: string, file: File, title?: string, options?: { durationSeconds?: number; block?: ItemBlock }): UploadTask => {
        const task = startVideoUpload({ courseId, sectionId, file, title, durationSeconds: options?.durationSeconds, ...withBlock(options?.block) });
        let last = task.state;
        task.subscribe((t) => {
          if (t.state === last) return;
          last = t.state;
          if (t.state !== 'paused' && t.state !== 'queued' && !inflight.has(courseId)) void refresh();
        });
        return task;
      },
      setPublishWhenReady: (id: string, enabled: boolean) => run(() => api.put<MaterialItemDto>(`${item(id)}/publish-when-ready`, { enabled })),
      setRequiredForCertificate: (id: string, value: boolean) =>
        run(() => api.put<MaterialItemDto>(`${item(id)}/required-for-certificate`, { required: value }), required),
      renameItem: (id: string, title: string) => run(() => api.patch<MaterialItemDto>(item(id), { title: title.trim() })),
      deleteItem: (id: string) => run(() => api.delete<void>(item(id)), required),
      /** Sin `block` el ítem conserva su apartado. */
      moveItem: (id: string, sectionId: string, position: number, block?: ItemBlock) =>
        move((m) => applyItemMove(m, id, sectionId, position, block), () => api.post<MaterialItemDto>(`${item(id)}/move`, { sectionId, position, ...withBlock(block) }), required),
      setItemPublication: (id: string, status: PublicationStatus, publishAt: string | null = null) =>
        run(() => api.put<MaterialItemDto>(`${item(id)}/publication`, { status, publishAt }), required),
    };
  }, [courseId, qc]);
}

export type MaterialActions = ReturnType<typeof useMaterialActions>;
