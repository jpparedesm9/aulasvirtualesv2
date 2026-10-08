import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { CourseMaterialDto, VideoUploadTicket } from '@/lib/api/types';
import { extensionOf, titleFromFilename } from './files';

export type UploadState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled';

/**
 * Una subida en curso (contrato con la bandeja de subidas del Plan 3).
 *
 * - `pause()` solo actúa en `uploading`; `resume()` solo en `paused` (antes pide otra firma si a la vigente le quedan
 *   menos de {@link RENEW_MARGIN_S} segundos).
 * - `cancel()` está pensado para `queued | uploading | paused` (aborta TUS y borra el ítem a medio subir). La interfaz NO
 *   debe ofrecer «Cancelar» en `processing` (el vídeo ya está subido; se quita con «Eliminar» del menú, con confirmación):
 *   si aun así se llama, solo deja de consultar el procesamiento y pasa a `canceled` SIN borrar el ítem. En `failed`
 *   descarta la tarea (y el ítem si el vídeo no llegó a subirse). En `done`/`canceled` no hace nada.
 * - `retry()` solo actúa en `failed`.
 * - `error` es un código estable (`MEDIA_NOT_CONFIGURED`, `QUOTA_EXCEEDED`, `UPLOAD_TOO_LARGE`, `MEDIA_PROVIDER_ERROR`,
 *   `FORBIDDEN`, `UPLOAD_FAILED`, `PROCESSING_FAILED`…), nunca el mensaje crudo; se traduce con `uploadErrorText`.
 */
export interface UploadTask {
  readonly id: string; readonly itemId: string | null; readonly file: File; readonly kind: 'video' | 'file';
  readonly state: UploadState; readonly progress: number; /* 0..1 */ readonly error?: string;
  pause(): void; resume(): void; cancel(): void; retry(): void;
  subscribe(listener: (task: UploadTask) => void): () => void;
}

/** Reintentos de tus-js-client que recomienda Bunny (spec §5). */
export const TUS_RETRY_DELAYS = [0, 3000, 5000, 10000, 20000, 60000];
/** Si a la firma le quedan menos segundos que esto, se pide otra antes de (re)empezar (la firma dura 24 h). */
export const RENEW_MARGIN_S = 300;
const POLL_DELAYS_MS = [5000, 5000, 10000, 15000];
const POLL_LIMIT_MS = 2 * 60 * 60 * 1000;

const VIDEO_TYPES: Record<string, string> = {
  mp4: 'video/mp4', m4v: 'video/x-m4v', mov: 'video/quicktime', webm: 'video/webm', mkv: 'video/x-matroska', avi: 'video/x-msvideo', wmv: 'video/x-ms-wmv',
};

/** Tipo del vídeo para el backend y los metadatos TUS: el del navegador si es video/*; si no, el de la extensión. */
export function videoContentType(file: Pick<File, 'name' | 'type'>): string {
  const t = (file.type || '').split(';')[0]!.trim().toLowerCase();
  if (t.startsWith('video/')) return t;
  return VIDEO_TYPES[extensionOf(file.name)] ?? 'video/mp4';
}

interface TusUploadLike { options: { headers?: Record<string, string> }; start(): void; abort(shouldTerminate?: boolean): Promise<void> }
type TusError = Error & { originalResponse?: { getStatus(): number } | null };

const enc = encodeURIComponent;
const newId = () => globalThis.crypto?.randomUUID?.() ?? `u-${Date.now()}-${Math.random().toString(36).slice(2)}`;
const tusHeaders = (t: VideoUploadTicket): Record<string, string> =>
  ({ AuthorizationSignature: t.signature, AuthorizationExpire: String(t.expire), VideoId: t.videoId, LibraryId: t.libraryId });
const ignore = () => undefined;

/**
 * Vídeo directo del navegador a Bunny por TUS (ningún byte pasa por el backend). Estados: queued → uploading ⇄ paused →
 * processing (subido, Bunny codifica; se consulta el material hasta READY/FAILED) → done | failed | canceled.
 *
 * Concurrencia: cada acción del usuario (pausa, reanudación, cancelación, reintento) incrementa `#gen`; toda continuación
 * asíncrona comprueba que su generación siga vigente antes de tocar el estado, y los callbacks de TUS se ignoran si su
 * `Upload` ya no es el actual. La firma solo vive en memoria (cabeceras de TUS): nunca en logs, errores ni localStorage.
 */
class VideoUploadTask implements UploadTask {
  readonly id = newId();
  readonly kind = 'video' as const;
  readonly file: File;
  #state: UploadState = 'queued';
  #progress = 0;
  #error: string | undefined;
  #itemId: string | null = null;
  #ticket: VideoUploadTicket | null = null;
  #upload: TusUploadLike | null = null;
  /** Bunny ya tiene todos los bytes: cancelar a partir de aquí no borra el ítem ni termina el upload TUS. */
  #uploaded = false;
  #gen = 0;
  #pollTimer: ReturnType<typeof setTimeout> | null = null;
  readonly #title: string;
  readonly #listeners = new Set<(task: UploadTask) => void>();

  constructor(private readonly courseId: string, private readonly sectionId: string, file: File, title?: string) {
    this.file = file;
    this.#title = title?.trim() || titleFromFilename(file.name);
    const gen = this.#gen;
    queueMicrotask(() => { void this.#begin(gen); });
  }

  get state() { return this.#state; }
  get progress() { return this.#progress; }
  get error() { return this.#error; }
  get itemId() { return this.#itemId; }

  /** Solo lo que la interfaz necesita (sin ticket ni firma) por si alguien serializa la tarea. */
  toJSON() { return { id: this.id, itemId: this.#itemId, kind: this.kind, state: this.#state, progress: this.#progress, error: this.#error }; }

  subscribe(listener: (task: UploadTask) => void): () => void {
    this.#listeners.add(listener);
    return () => { this.#listeners.delete(listener); };
  }

  pause(): void {
    if (this.#state !== 'uploading' || !this.#upload) return;
    this.#gen++;
    void this.#upload.abort(false).catch(ignore);
    this.#set({ state: 'paused' });
  }

  resume(): void {
    if (this.#state !== 'paused' || !this.#upload) return;
    const upload = this.#upload;
    const gen = ++this.#gen;
    this.#set({ state: 'uploading' });
    void (async () => {
      try {
        const ticket = await this.#freshTicket();
        if (gen !== this.#gen) return;                           // pausado o cancelado mientras se renovaba la firma
        upload.options.headers = tusHeaders(ticket);
        upload.start();
      } catch (e) { if (gen === this.#gen) this.#fail(e); }
    })();
  }

  cancel(): void {
    if (this.#state === 'done' || this.#state === 'canceled') return;
    this.#gen++;
    this.#stopPolling();
    const upload = this.#upload;
    this.#upload = null;
    this.#set({ state: 'canceled' });
    if (this.#uploaded) return;                                  // vídeo ya subido: se quita con «Eliminar» (spec R6)
    if (upload) void upload.abort(true).catch(ignore);
    if (this.#itemId) void api.delete<void>(`tenant/items/${enc(this.#itemId)}`).catch(ignore);
  }

  retry(): void {
    if (this.#state !== 'failed') return;
    const gen = ++this.#gen;
    this.#upload = null;
    if (!this.#itemId) { void this.#begin(gen); return; }
    if (this.#error === 'PROCESSING_FAILED') {                   // Bunny no pudo codificarlo: ítem y vídeo nuevos
      const old = this.#itemId;
      this.#itemId = null;
      this.#ticket = null;
      this.#uploaded = false;
      this.#set({ state: 'queued', progress: 0, error: undefined });
      void api.delete<void>(`tenant/items/${enc(old)}`).catch(ignore).then(() => this.#begin(gen));
      return;
    }
    this.#set({ state: 'queued', progress: 0, error: undefined });  // TUS nuevo desde cero con una firma vigente
    void this.#startTus(gen);
  }

  #set(patch: { state?: UploadState; progress?: number; error?: string | undefined }) {
    if (patch.state !== undefined) this.#state = patch.state;
    if (patch.progress !== undefined) this.#progress = patch.progress;
    if ('error' in patch) this.#error = patch.error;
    for (const l of [...this.#listeners]) {
      try { l(this); } catch (e) { queueMicrotask(() => { throw e; }); }  // un oyente roto no detiene la subida
    }
  }

  #fail(e: unknown) {
    if (this.#state === 'canceled') return;
    this.#stopPolling();
    const code = isApiError(e) ? e.code : e instanceof Error && e.message === 'PROCESSING_FAILED' ? 'PROCESSING_FAILED' : 'UPLOAD_FAILED';
    this.#set({ state: 'failed', error: code });
  }

  async #begin(gen: number) {
    if (gen !== this.#gen) return;                               // cancelado antes de empezar
    this.#set({ state: 'queued', progress: 0, error: undefined });
    try {
      const ticket = await api.post<VideoUploadTicket>(`tenant/courses/${enc(this.courseId)}/material/video-uploads`, {
        sectionId: this.sectionId, title: this.#title, filename: this.file.name, sizeBytes: this.file.size, contentType: videoContentType(this.file),
      });
      if (gen !== this.#gen) {                                   // cancelado mientras se creaba: no dejar el ítem huérfano
        if (this.#state === 'canceled') void api.delete<void>(`tenant/items/${enc(ticket.itemId)}`).catch(ignore);
        return;
      }
      this.#ticket = ticket;
      this.#itemId = ticket.itemId;
      await this.#startTus(gen);
    } catch (e) { if (gen === this.#gen) this.#fail(e); }
  }

  /** Firma vigente: si quedan menos de RENEW_MARGIN_S segundos, pide otra para el mismo vídeo (…/video-upload/renew). */
  async #freshTicket(): Promise<VideoUploadTicket> {
    const now = Math.floor(Date.now() / 1000);
    if (this.#ticket && this.#ticket.expire - now > RENEW_MARGIN_S) return this.#ticket;
    this.#ticket = await api.post<VideoUploadTicket>(`tenant/items/${enc(this.#itemId!)}/video-upload/renew`);
    return this.#ticket;
  }

  async #startTus(gen: number) {
    try {
      const ticket = await this.#freshTicket();
      const { Upload } = await import('tus-js-client');          // carga diferida: fuera del bundle inicial
      if (gen !== this.#gen) return;
      const current = () => this.#upload === upload;             // callbacks de un Upload ya sustituido: se ignoran
      const upload: TusUploadLike = new Upload(this.file, {
        endpoint: ticket.endpoint,
        retryDelays: TUS_RETRY_DELAYS,
        uploadSize: this.file.size,
        headers: tusHeaders(ticket),
        metadata: { filetype: videoContentType(this.file), title: this.#title, collection: ticket.collectionId },
        storeFingerprintForResuming: false,                      // nada en localStorage; reanudar tras recargar llega en la fase 3
        onProgress: (sent: number, total: number | null) => {
          if (current() && this.#state === 'uploading') this.#set({ progress: total ? Math.min(0.99, sent / total) : 0 });
        },
        onError: (err: TusError) => {
          if (!current()) return;
          this.#upload = null;
          this.#fail(err);
        },
        onShouldRetry: (err: TusError) => {
          const s = err.originalResponse?.getStatus() ?? 0;
          return s !== 401 && s !== 403 && s !== 404;             // firma caducada o rechazada: reintentar no sirve
        },
        onSuccess: () => {
          if (!current() || this.#state === 'canceled') return;
          this.#upload = null;
          this.#uploaded = true;
          const pollGen = ++this.#gen;
          this.#set({ state: 'processing', progress: 1 });
          this.#poll(pollGen, 0, Date.now());
        },
      });
      this.#upload = upload;
      this.#set({ state: 'uploading', error: undefined });
      upload.start();
    } catch (e) { if (gen === this.#gen) this.#fail(e); }
  }

  /** Consulta el material (mismo endpoint que useCourseMaterial) hasta READY/FAILED; tras 2 h se queda en «procesando». */
  #poll(gen: number, step: number, startedAt: number) {
    if (Date.now() - startedAt > POLL_LIMIT_MS) return;
    const delay = POLL_DELAYS_MS[Math.min(step, POLL_DELAYS_MS.length - 1)]!;
    this.#pollTimer = setTimeout(async () => {
      this.#pollTimer = null;
      try {
        const m = await api.get<CourseMaterialDto>(`tenant/courses/${enc(this.courseId)}/material`);
        if (gen !== this.#gen || this.#state !== 'processing') return;   // cancelado mientras se consultaba
        const item = m.sections.flatMap((s) => s.items).find((i) => i.id === this.#itemId);
        if (!item) { this.#set({ state: 'canceled' }); return; }          // lo borraron mientras se procesaba
        if (item.video?.status === 'READY') { this.#set({ state: 'done' }); return; }
        if (item.video?.status === 'FAILED') { this.#fail(new Error('PROCESSING_FAILED')); return; }
      } catch {
        // red caída: se vuelve a intentar en la siguiente vuelta
      }
      if (gen === this.#gen && this.#state === 'processing') this.#poll(gen, step + 1, startedAt);
    }, delay);
  }

  #stopPolling() {
    if (this.#pollTimer) clearTimeout(this.#pollTimer);
    this.#pollTimer = null;
  }
}

export function createVideoUploadTask(args: { courseId: string; sectionId: string; file: File; title?: string }): UploadTask {
  return new VideoUploadTask(args.courseId, args.sectionId, args.file, args.title);
}
