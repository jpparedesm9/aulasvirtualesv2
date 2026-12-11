import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { CourseMaterialDto, ItemBlock, MaterialItemDto, S3VideoUploadTicket, VideoServiceVideoUploadTicket, VideoUploadResponse } from '@/lib/api/types';
import { extensionOf, titleFromFilename } from './files';
import { putWithProgress } from './upload';
import { UploadNetworkError } from './upload-errors';

/**
 * File: upload-task.ts
 *
 * Direct video upload from the browser to storage (S3) or to the video service: a single presigned PUT and then «complete».
 */

/**
 * Type: UploadState
 *
 * State of an upload: `queued` → `uploading` → `processing` (video service only) → `done` | `failed` | `canceled`.
 */
export type UploadState = 'queued' | 'uploading' | 'processing' | 'done' | 'failed' | 'canceled';

/**
 * Interface: UploadTask
 *
 * An upload in progress (contract with the upload tray of Plan 3).
 *
 * - `cancel()` in `queued | uploading` really cancels: it aborts the PUT and deletes the half-uploaded item. In `processing` it means
 *   «dismiss from the tray»: it stops following the processing and moves to `canceled` WITHOUT deleting anything (the video is already
 *   in the video service; removing it is «Eliminar» in the menu, with confirmation — the UI must not label it «Cancelar», R6).
 *   In `failed` it discards the task and deletes the item only if the video never got uploaded. In `done`/`canceled` it does nothing.
 * - `retry()` only acts in `failed`. A PUT cannot be resumed: it creates a new item (the old one is deleted before asking for the
 *   ticket). If the file did reach the bucket and only «complete» failed, it just repeats «complete».
 * - `processing` + `error: 'PROCESSING_TIMEOUT'`: processing stopped being polled (more than 2 h, or 5 failed checks in a row). It is
 *   not a failure of the video (the service may still finish it; the material will show it on reload), so the state stays `processing`;
 *   the UI warns with `uploadErrorText` and offers to dismiss it from the tray.
 * - `error` is a stable code (`MEDIA_NOT_CONFIGURED`, `QUOTA_EXCEEDED`, `UPLOAD_TOO_LARGE`, `MEDIA_PROVIDER_ERROR`, `FORBIDDEN`,
 *   `UPLOAD_FAILED`, `PROCESSING_FAILED`, `PROCESSING_TIMEOUT`…), never the raw message.
 * - VIDEO_SERVICE: PUT to the service bucket with the exact headers of the ticket (renewed first if less than 5 min are left),
 *   «complete» (retries 409 VIDEO_UPLOAD_NOT_VISIBLE) and then `processing` + polling of the material until READY/FAILED.
 * - The PUT has no time limit: it only fails on a real failure. If the connection drops or the answer never arrives
 *   (`UploadNetworkError`), the object may have been stored anyway: it is checked with «complete» before reporting an error; while
 *   offline it waits in `uploading` with `error: 'WAITING_CONNECTION'` until the connection returns. A refusal from storage fails at once.
 * - The signed URL (ticket) only lives in memory while it is needed: it is dropped on moving to `processing` and on cancel; in
 *   `failed` it is kept only for what `retry()` can still use.
 */
export interface UploadTask {
  readonly id: string; readonly itemId: string | null; readonly file: File; readonly kind: 'video' | 'file';
  readonly state: UploadState; readonly progress: number; /* 0..1 */ readonly error?: string;
  cancel(): void; retry(): void;
  subscribe(listener: (task: UploadTask) => void): () => void;
}

/** If the ticket has fewer seconds left than this, another one is requested before starting the PUT. */
export const RENEW_MARGIN_S = 300;
const POLL_DELAYS_MS = [5000, 5000, 10000, 15000];
const POLL_LIMIT_MS = 2 * 60 * 60 * 1000;
/** Failed checks in a row after which processing stops being followed (with PROCESSING_TIMEOUT). */
const POLL_MAX_FAILURES = 5;
/** VIDEO_SERVICE: retries of «complete» while the object is not yet visible in the bucket (409 VIDEO_UPLOAD_NOT_VISIBLE), and their wait. */
const COMPLETE_RETRIES = 5;
const COMPLETE_RETRY_DELAY_MS = 3000;
/** After losing the answer of the PUT: retries of «complete» on 409 VIDEO_UPLOAD_NOT_VISIBLE before concluding it was not uploaded. */
const VERIFY_RETRIES = 2;
/** Errors after which repeating «complete» is useless: the file has to be uploaded again into a new item. */
const REUPLOAD_ERRORS: ReadonlySet<string> = new Set(['ASSET_INVALID', 'NOT_FOUND', 'PROCESSING_FAILED', 'VIDEO_UPLOAD_EXPIRED', 'VIDEO_UPLOAD_NOT_PENDING']);

const VIDEO_TYPES: Record<string, string> = {
  mp4: 'video/mp4', m4v: 'video/x-m4v', mov: 'video/quicktime', webm: 'video/webm', mkv: 'video/x-matroska', avi: 'video/x-msvideo', wmv: 'video/x-ms-wmv',
  mpg: 'video/mpeg', mpeg: 'video/mpeg', ts: 'video/mp2t', '3gp': 'video/3gpp',
};

/** Video type sent to the backend: the browser's one (lowercase, without parameters) if it is video/*; otherwise the one of the extension. */
export function videoContentType(file: Pick<File, 'name' | 'type'>): string {
  const t = (file.type || '').split(';')[0]!.trim().toLowerCase();
  if (t.startsWith('video/')) return t;
  return VIDEO_TYPES[extensionOf(file.name)] ?? 'video/mp4';
}

/** Types uploaded straight to S3 (ADR-0028): the backend rejects any other with VIDEO_FORMAT_UNSUPPORTED. */
export const DIRECT_VIDEO_TYPES: ReadonlySet<string> = new Set(['video/mp4', 'video/webm']);

/** Can it take the S3 path? With the browser's type or, if it gives none, the one of the extension (same rule as videoContentType). */
export function isDirectVideoFile(file: Pick<File, 'name' | 'type'>): boolean { return DIRECT_VIDEO_TYPES.has(videoContentType(file)); }

const enc = encodeURIComponent;
const newId = () => globalThis.crypto?.randomUUID?.() ?? `u-${Date.now()}-${Math.random().toString(36).slice(2)}`;
const ignore = () => undefined;

/**
 * Class: VideoUploadTask
 *
 * Video straight from the browser to the bucket (no byte goes through the backend). States: queued → uploading → processing
 * (video service: it transcodes and the material is polled until READY/FAILED) → done | failed | canceled.
 *
 * Concurrency: every user action (cancel, retry) increments `#gen`; every asynchronous continuation checks that its generation is
 * still current before touching the state. The signed URL only lives in memory: never in logs, errors or localStorage.
 */
class VideoUploadTask implements UploadTask {
  readonly id = newId();
  readonly kind = 'video' as const;
  readonly file: File;
  #state: UploadState = 'queued';
  #progress = 0;
  #error: string | undefined;
  #itemId: string | null = null;
  #abort: AbortController | null = null;
  /** Current ticket, and whether the PUT already finished (then a later failure of «complete» does not force uploading the file again). */
  #ticket: VideoUploadResponse | null = null;
  #putDone = false;
  /** The last failure was a lost answer not fully checked: `retry()` checks again before uploading once more. */
  #verifiable = false;
  /** Removes the pending wait for the connection (`online` event). */
  #stopWaiting: (() => void) | null = null;
  /** The video service already has every byte: cancelling from here on does not delete the item. */
  #uploaded = false;
  #gen = 0;
  #pollTimer: ReturnType<typeof setTimeout> | null = null;
  readonly #title: string;
  /** Duration read in the browser (S3 preparation or `readDuration`); it is sent when creating the upload and on «complete». */
  readonly #durationSeconds: number | undefined;
  /** Block of the unit; it is only sent when creating the upload (also on retries that create a new item). */
  readonly #block: ItemBlock | undefined;
  readonly #listeners = new Set<(task: UploadTask) => void>();

  constructor(private readonly courseId: string, private readonly sectionId: string, file: File, title?: string, durationSeconds?: number, block?: ItemBlock) {
    this.file = file;
    this.#title = title?.trim() || titleFromFilename(file.name);
    this.#durationSeconds = durationSeconds;
    this.#block = block;
    const gen = this.#gen;
    queueMicrotask(() => { void this.#begin(gen); });
  }

  get state() { return this.#state; }
  get progress() { return this.#progress; }
  get error() { return this.#error; }
  get itemId() { return this.#itemId; }

  /** Only what the UI needs (no ticket, no signed URL) in case someone serializes the task. */
  toJSON() { return { id: this.id, itemId: this.#itemId, kind: this.kind, state: this.#state, progress: this.#progress, error: this.#error }; }

  subscribe(listener: (task: UploadTask) => void): () => void {
    this.#listeners.add(listener);
    return () => { this.#listeners.delete(listener); };
  }

  cancel(): void {
    if (this.#state === 'done' || this.#state === 'canceled') return;
    this.#gen++;
    this.#stopPolling();
    this.#stopWaiting?.();
    this.#abort?.abort();
    this.#abort = null;
    this.#ticket = null;
    this.#set({ state: 'canceled' });
    if (this.#uploaded) return;                                  // video already uploaded: it is removed with «Eliminar» (spec R6)
    if (this.#itemId) void api.delete<void>(`tenant/items/${enc(this.#itemId)}`).catch(ignore);
  }

  retry(): void {
    if (this.#state !== 'failed') return;
    const gen = ++this.#gen;
    if (!this.#itemId) { void this.#begin(gen); return; }
    const ticket = this.#ticket;
    if (!this.#putDone && this.#verifiable && ticket) {
      this.#set({ state: 'uploading', error: undefined });       // lost answer: before uploading again, is it already in the bucket?
      this.#verify(gen, ticket);
      return;
    }
    if (this.#putDone && ticket && !REUPLOAD_ERRORS.has(this.#error ?? '')) {
      this.#set({ state: 'uploading', error: undefined });       // the object is already in the bucket: only «complete» is repeated (idempotent)
      void (ticket.provider === 'S3' ? this.#finishS3(gen, ticket) : this.#finishService(gen, ticket, 0));
      return;
    }
    // A PUT cannot be resumed: new item. The abandoned one is deleted BEFORE asking for the ticket, because its size stays reserved in
    // the video quota (24 h) and a retry close to the limit would get QUOTA_EXCEEDED.
    const old = this.#itemId;
    this.#itemId = null;
    this.#putDone = false;
    this.#ticket = null;
    this.#set({ state: 'queued', progress: 0, error: undefined });
    void (async () => {
      await api.delete<void>(`tenant/items/${enc(old)}`).catch(ignore);
      await this.#begin(gen);
    })();
  }

  #set(patch: { state?: UploadState; progress?: number; error?: string | undefined }) {
    if (patch.state !== undefined) this.#state = patch.state;
    if (patch.progress !== undefined) this.#progress = patch.progress;
    if ('error' in patch) this.#error = patch.error;
    for (const l of [...this.#listeners]) {
      try { l(this); } catch (e) { queueMicrotask(() => { throw e; }); }  // a broken listener does not stop the upload
    }
  }

  #fail(e: unknown) {
    if (this.#state === 'canceled') return;
    this.#stopPolling();
    const code = isApiError(e) ? e.code : e instanceof Error && e.message === 'PROCESSING_FAILED' ? 'PROCESSING_FAILED' : 'UPLOAD_FAILED';
    this.#set({ state: 'failed', error: code });
  }

  async #begin(gen: number) {
    if (gen !== this.#gen) return;                               // canceled before starting
    this.#set({ state: 'queued', progress: 0, error: undefined });
    try {
      const ticket = await api.post<VideoUploadResponse>(`tenant/courses/${enc(this.courseId)}/material/video-uploads`, {
        sectionId: this.sectionId, title: this.#title, filename: this.file.name, sizeBytes: this.file.size, contentType: videoContentType(this.file),
        ...(this.#durationSeconds !== undefined ? { durationSeconds: this.#durationSeconds } : {}),
        ...(this.#block ? { block: this.#block } : {}),
      });
      if (gen !== this.#gen) {                                   // canceled while it was being created: do not leave an orphan item
        if (this.#state === 'canceled') void api.delete<void>(`tenant/items/${enc(ticket.itemId)}`).catch(ignore);
        return;
      }
      this.#uploaded = false;
      this.#itemId = ticket.itemId;
      await this.#startPut(gen, ticket);
    } catch (e) { if (gen === this.#gen) this.#fail(e); }
  }

  /**
   * PUT straight to the bucket with exactly the signed headers of the ticket and real progress; then «complete».
   * S3 (ADR-0028): the backend does a HEAD and leaves the video READY, without polling. VIDEO_SERVICE: before the PUT the ticket is
   * renewed if it has fewer than RENEW_MARGIN_S seconds left; after «complete» the service transcodes (`processing` + polling). The
   * PUT is aborted on cancel; until «complete» has finished, cancelling or discarding a failure deletes the item (and with it the
   * remote object or video).
   */
  async #startPut(gen: number, initial: VideoUploadResponse) {
    const controller = new AbortController();
    this.#abort = controller;
    this.#ticket = initial;
    this.#putDone = false;
    this.#set({ state: 'uploading', progress: 0, error: undefined });
    let ticket = initial;
    try {
      if (ticket.provider === 'VIDEO_SERVICE' && Date.parse(ticket.expiresAt) - Date.now() < RENEW_MARGIN_S * 1000) {
        const renewed = await api.post<VideoUploadResponse>(`tenant/items/${enc(ticket.itemId)}/video-upload/renew`);
        if (gen !== this.#gen) return;
        if (renewed.provider !== 'VIDEO_SERVICE') throw new Error('UPLOAD_FAILED');
        ticket = renewed;
        this.#ticket = renewed;
      }
      await putWithProgress(ticket.uploadUrl, ticket.headers, this.file, (percent) => {
        if (gen === this.#gen && this.#state === 'uploading') this.#set({ progress: Math.min(0.99, percent / 100) });
      }, controller.signal, () => {
        if (gen === this.#gen && this.#state === 'uploading') this.#set({ progress: 1 });  // everything sent: the answer is missing
      });
    } catch (e) {
      if (gen !== this.#gen) return;
      this.#abort = null;
      if (e instanceof UploadNetworkError) { this.#verify(gen, ticket); return; }  // did it arrive anyway? the server knows
      this.#fail(e);
      return;
    }
    if (gen !== this.#gen) return;
    this.#putDone = true;
    if (ticket.provider === 'S3') await this.#finishS3(gen, ticket);
    else await this.#finishService(gen, ticket, 0);
  }

  /**
   * After losing the answer of the PUT: while offline it waits for the connection to return (in `uploading`,
   * `error: 'WAITING_CONNECTION'`); online it asks the server with «complete» whether the object is there. If it is, it goes on as a
   * normal upload; if not, UPLOAD_FAILED and `retry()` uploads again. A failure that settles nothing (network, 5xx) leaves
   * `#verifiable` set so `retry()` asks again.
   */
  #verify(gen: number, ticket: VideoUploadResponse) {
    this.#verifiable = true;
    if (typeof navigator !== 'undefined' && navigator.onLine === false) {
      this.#set({ state: 'uploading', error: 'WAITING_CONNECTION' });
      const onOnline = () => {
        this.#stopWaiting?.();
        if (gen === this.#gen) this.#verify(gen, ticket);
      };
      window.addEventListener('online', onOnline);
      this.#stopWaiting = () => { window.removeEventListener('online', onOnline); this.#stopWaiting = null; };
      return;
    }
    this.#set({ state: 'uploading', error: undefined });
    if (ticket.provider === 'S3') void this.#finishS3(gen, ticket, true);
    else void this.#finishService(gen, ticket, 0, true);
  }

  /** The object is not in the bucket: a real failure, and `retry()` uploads the file again into a new item. */
  #notUploaded() {
    this.#verifiable = false;
    this.#fail(new Error('UPLOAD_FAILED'));
  }

  /**
   * «Complete» in the video service. 409 VIDEO_UPLOAD_NOT_VISIBLE (the object is not yet visible in the bucket) is retried up to
   * COMPLETE_RETRIES times every COMPLETE_RETRY_DELAY_MS; once exhausted, the task moves to `processing` anyway (the service cron
   * completes on its own and the webhook arrives). Final errors arrive as 200 with `video.status === 'FAILED'` → PROCESSING_FAILED.
   */
  async #finishService(gen: number, ticket: VideoServiceVideoUploadTicket, attempt: number, verifying = false) {
    let view: MaterialItemDto | null = null;
    try {
      view = await api.post<MaterialItemDto>(`tenant/items/${enc(ticket.itemId)}/video-upload/complete`, this.#durationSeconds !== undefined ? { durationSeconds: this.#durationSeconds } : undefined);
    } catch (e) {
      if (gen !== this.#gen) return;
      if (isApiError(e) && e.code === 'VIDEO_UPLOAD_NOT_VISIBLE') {
        if (attempt < (verifying ? VERIFY_RETRIES : COMPLETE_RETRIES)) {
          this.#pollTimer = setTimeout(() => { this.#pollTimer = null; if (gen === this.#gen) void this.#finishService(gen, ticket, attempt + 1, verifying); }, COMPLETE_RETRY_DELAY_MS);
          return;
        }
        if (verifying) { this.#abort = null; this.#notUploaded(); return; }
      } else {
        this.#abort = null;
        this.#fail(e);
        return;
      }
    }
    if (gen !== this.#gen) return;
    this.#abort = null;
    this.#putDone = true;
    this.#verifiable = false;
    if (view?.video?.status === 'FAILED') { this.#fail(new Error('PROCESSING_FAILED')); return; }
    this.#ticket = null;                                         // the signed URL is no longer needed
    this.#uploaded = true;                                       // the video is already in the service: cancelling only stops following it
    const pollGen = ++this.#gen;
    if (view?.video?.status === 'READY') { this.#set({ state: 'done', progress: 1 }); return; }
    this.#set({ state: 'processing', progress: 1 });
    this.#poll(pollGen, 0, 0, Date.now());
  }

  /** «Complete»: the backend checks the real object and leaves the video READY. It can be repeated without uploading the file again. */
  async #finishS3(gen: number, ticket: S3VideoUploadTicket, verifying = false) {
    try {
      await api.post<unknown>(`tenant/items/${enc(ticket.itemId)}/video-upload/complete`, this.#durationSeconds !== undefined ? { durationSeconds: this.#durationSeconds } : undefined);
      if (gen !== this.#gen) return;
      this.#abort = null;
      this.#putDone = true;
      this.#verifiable = false;
      this.#set({ state: 'done', progress: 1 });
    } catch (e) {
      if (gen !== this.#gen) return;
      this.#abort = null;
      // While verifying, a 4xx says the object is not there (or is not valid): it has to be uploaded again. Network or 5xx settle nothing.
      if (verifying && isApiError(e) && e.status >= 400 && e.status < 500) { this.#notUploaded(); return; }
      this.#fail(e);
    }
  }

  /**
   * Polls the material (same endpoint as useCourseMaterial) until READY/FAILED. After 2 h, or after POLL_MAX_FAILURES failed checks
   * in a row, it stops polling and signals it with `error: 'PROCESSING_TIMEOUT'`.
   */
  #poll(gen: number, step: number, failures: number, startedAt: number) {
    if (failures >= POLL_MAX_FAILURES || Date.now() - startedAt > POLL_LIMIT_MS) {
      this.#set({ error: 'PROCESSING_TIMEOUT' });
      return;
    }
    const delay = POLL_DELAYS_MS[Math.min(step, POLL_DELAYS_MS.length - 1)]!;
    this.#pollTimer = setTimeout(async () => {
      this.#pollTimer = null;
      let failed = false;
      try {
        const m = await api.get<CourseMaterialDto>(`tenant/courses/${enc(this.courseId)}/material`);
        if (gen !== this.#gen || this.#state !== 'processing') return;   // canceled while checking
        const item = m.sections.flatMap((s) => s.items).find((i) => i.id === this.#itemId);
        if (!item) { this.#set({ state: 'canceled' }); return; }          // it was deleted while processing
        if (item.video?.status === 'READY') { this.#set({ state: 'done' }); return; }
        if (item.video?.status === 'FAILED') { this.#fail(new Error('PROCESSING_FAILED')); return; }
      } catch {
        failed = true;                                           // network down: retried on the next round
      }
      if (gen === this.#gen && this.#state === 'processing') this.#poll(gen, step + 1, failed ? failures + 1 : 0, startedAt);
    }, delay);
  }

  #stopPolling() {
    if (this.#pollTimer) clearTimeout(this.#pollTimer);
    this.#pollTimer = null;
  }
}

export function createVideoUploadTask(args: { courseId: string; sectionId: string; file: File; title?: string; durationSeconds?: number; block?: ItemBlock }): UploadTask {
  return new VideoUploadTask(args.courseId, args.sectionId, args.file, args.title, args.durationSeconds, args.block);
}
