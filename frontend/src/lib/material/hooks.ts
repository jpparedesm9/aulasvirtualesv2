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
/** The block only goes in the body if given (absent = the backend decides, or it is kept). */
const withBlock = (block: ItemBlock | undefined) => (block ? { block } : {});

export const materialKey = (courseId: string, view: MaterialView) => ['material', courseId, view] as const;
export const materialQuotaKey = (courseId: string) => ['material-quota', courseId] as const;

const PENDING_VIDEO: ReadonlySet<VideoStatus> = new Set<VideoStatus>(['CREATED', 'UPLOADING', 'PROCESSING']);

/** How long, at most, to wait for the knowledge ingestion to finish after a `ready` analysis before giving up polling (and saying «Transcribiendo…»). */
export const INGEST_WAIT_MS = 10 * 60_000;

/** Video service videos are encoded elsewhere: their state changes without the browser doing anything. S3 is READY on completion. */
const isService = (i: MaterialItemDto) => i.video != null && i.video.provider === 'VIDEO_SERVICE';

/** Does any service video have a `ready` analysis whose knowledge ingestion has not arrived yet? */
function waitingForIngest(m: CourseMaterialDto | undefined): boolean {
  return Boolean(m?.sections.some((s) => s.items.some((i) => isService(i) && i.video!.analysisStatus === 'ready' && i.video!.hasKnowledge !== true)));
}

/**
 * Is any video-service video still uploading or processing, or being transcribed? The transcription (`queued`/`running`, or `ready`
 * with the knowledge ingestion still pending until `ingestExpired`) is only polled in the editor view: the analysis status does not
 * even reach the student. Meanwhile the list refreshes by itself.
 */
export function hasPendingVideos(m: CourseMaterialDto | undefined, view: MaterialView = 'editor', ingestExpired = false): boolean {
  const editor = view === 'editor';
  return Boolean(m?.sections.some((s) => s.items.some((i) => isService(i)
    && (PENDING_VIDEO.has(i.video!.status) || (editor && (i.video!.analysisStatus === 'queued' || i.video!.analysisStatus === 'running'
      || (!ingestExpired && i.video!.analysisStatus === 'ready' && i.video!.hasKnowledge !== true)))))));
}

/** `initialData`: the material already read on the server (unit page), which seeds the cache with the same key. */
export function useCourseMaterial(courseId: string, view: MaterialView, enabled = true, initialData?: CourseMaterialDto) {
  const ingestSince = useRef<number | null>(null);   // since when an ingestion is awaited (bounds the polling)
  const { active } = useDataSaver();   // with data saver the polling is spaced out (×5)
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

/** Signed URL (10 min) of an item's file; `inline` is only honoured for safe types. */
export function fetchFileUrl(itemId: string, disposition: 'inline' | 'attachment'): Promise<string> {
  return api.get<{ url: string }>(`tenant/items/${enc(itemId)}/file?disposition=${disposition}`).then((r) => r.url);
}

// State per course: mutations in flight, queue of moves and whether any of them changed what is required for the certificate. It is
// module-level because several instances of the hook share the course.
const inflight = new Map<string, { count: number; moves: Promise<unknown>; certificates: boolean }>();

/**
 * The course certificate data (`certificatesKey` of `@/lib/certificates/hooks`, written here to avoid dragging that module into the
 * course page code). Publishing, unpublishing, deleting or changing the «required» mark changes the live required items: summary, list
 * and «Tu certificado».
 */
const certificatesKey = (courseId: string) => ['certificates', courseId] as const;

/**
 * Editor mutations. Reordering is optimistic. The refresh (invalidation of material and quota, and of the certificate if any of them
 * changed what is required) happens ONLY when the last mutation in flight for the course finishes, also if it fails (so it goes back to
 * the server state without intermediate flicker). The move POSTs of one course are sent in the order they were issued: positions are
 * absolute and the final server state must match the optimistic one.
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
    /** Changes the live required items of the course: when done it also refreshes the certificate. */
    const required = { certificates: true };
    // Uploads can take minutes: they do not hold back the refresh of other mutations. If others are in flight, the last one refreshes.
    async function runUpload<T>(work: () => Promise<T>): Promise<T> {
      try { return await work(); } finally { if (!inflight.has(courseId)) await refresh(); }
    }
    /** Moves optimistically and queues the POST after the previous moves of the course. */
    function move<T>(update: (m: CourseMaterialDto) => CourseMaterialDto, send: () => Promise<T>, options?: { certificates?: boolean }): Promise<T> {
      return run(async () => {
        // Cancels queries in flight so an old response does not overwrite the optimistic view.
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
      /** Direct video upload. Returns the task at once; the list refreshes when the item exists and when it finishes. */
      uploadVideo: (sectionId: string, file: File, title?: string, options?: { durationSeconds?: number; block?: ItemBlock }): UploadTask => {
        const task = startVideoUpload({ courseId, sectionId, file, title, durationSeconds: options?.durationSeconds, ...withBlock(options?.block) });
        let last = task.state;
        task.subscribe((t) => {
          if (t.state === last) return;
          last = t.state;
          if (t.state !== 'queued' && !inflight.has(courseId)) void refresh();
        });
        return task;
      },
      setPublishWhenReady: (id: string, enabled: boolean) => run(() => api.put<MaterialItemDto>(`${item(id)}/publish-when-ready`, { enabled })),
      setRequiredForCertificate: (id: string, value: boolean) =>
        run(() => api.put<MaterialItemDto>(`${item(id)}/required-for-certificate`, { required: value }), required),
      renameItem: (id: string, title: string) => run(() => api.patch<MaterialItemDto>(item(id), { title: title.trim() })),
      deleteItem: (id: string) => run(() => api.delete<void>(item(id)), required),
      /** Without `block` the item keeps its block. */
      moveItem: (id: string, sectionId: string, position: number, block?: ItemBlock) =>
        move((m) => applyItemMove(m, id, sectionId, position, block), () => api.post<MaterialItemDto>(`${item(id)}/move`, { sectionId, position, ...withBlock(block) }), required),
      setItemPublication: (id: string, status: PublicationStatus, publishAt: string | null = null) =>
        run(() => api.put<MaterialItemDto>(`${item(id)}/publication`, { status, publishAt }), required),
    };
  }, [courseId, qc]);
}

export type MaterialActions = ReturnType<typeof useMaterialActions>;
