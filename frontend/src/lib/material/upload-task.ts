import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { CourseMaterialDto, ItemBlock, MaterialItemDto, S3VideoUploadTicket, VideoServiceVideoUploadTicket, VideoUploadResponse, VideoUploadTicket } from '@/lib/api/types';
import { extensionOf, titleFromFilename } from './files';
import { putWithProgress } from './upload';
import { UploadNetworkError } from './upload-errors';

export type UploadState = 'queued' | 'uploading' | 'paused' | 'processing' | 'done' | 'failed' | 'canceled';

/**
 * Una subida en curso (contrato con la bandeja de subidas del Plan 3).
 *
 * - `pause()` solo actúa en `uploading`; `resume()` solo en `paused` (antes pide otra firma si a la vigente le quedan
 *   menos de {@link RENEW_MARGIN_S} segundos).
 * - `cancel()` en `queued | uploading | paused` cancela de verdad: aborta TUS (terminate) y borra el ítem a medio subir.
 *   En `processing` es «descartar de la bandeja»: deja de seguir el procesamiento y pasa a `canceled` SIN borrar nada ni
 *   terminar el upload (el vídeo ya está en Bunny; quitarlo es «Eliminar» del menú, con confirmación — la interfaz no
 *   debe rotularlo «Cancelar», R6). En `failed` descarta la tarea y borra el ítem solo si el vídeo no llegó a subirse.
 *   En `done`/`canceled` no hace nada.
 * - `retry()` solo actúa en `failed`: si Bunny ya guarda parte del upload (el `Upload` conserva su `url`) se reanuda ese
 *   mismo upload con una firma vigente; si no, empieza uno nuevo; tras `PROCESSING_FAILED` crea ítem y vídeo nuevos.
 *   Si Bunny rechazó la firma (401/403) el reintento pide otra aunque por reloj aún valga.
 * - `processing` + `error: 'PROCESSING_TIMEOUT'`: se dejó de consultar el procesamiento (más de 2 h, o 5 consultas
 *   seguidas fallidas). No es un fallo del vídeo (Bunny puede terminarlo; el material lo mostrará al recargar), por eso
 *   el estado sigue en `processing`; la interfaz avisa con `uploadErrorText` y ofrece descartar de la bandeja.
 * - `error` es un código estable (`MEDIA_NOT_CONFIGURED`, `QUOTA_EXCEEDED`, `UPLOAD_TOO_LARGE`, `MEDIA_PROVIDER_ERROR`,
 *   `FORBIDDEN`, `UPLOAD_FAILED`, `PROCESSING_FAILED`, `PROCESSING_TIMEOUT`…), nunca el mensaje crudo.
 * - `resumable === false` (S3 y VIDEO_SERVICE): un único PUT; no hay pausa ni reanudación y `retry()` crea un ítem nuevo (el viejo
 *   se borra antes de pedir el ticket).
 * - VIDEO_SERVICE: PUT al bucket del servicio con las cabeceras exactas del ticket (renovado antes si le quedan menos de 5 min),
 *   «completar» (reintenta 409 VIDEO_UPLOAD_NOT_VISIBLE) y después `processing` + sondeo del material hasta READY/FAILED.
 * - PUT (S3 y VIDEO_SERVICE) sin límite de tiempo: solo falla ante un fallo real. Si la conexión se corta o la respuesta no llega
 *   (`UploadNetworkError`), el objeto puede estar guardado igual: se verifica con «completar» antes de dar error; sin conexión,
 *   espera en `uploading` con `error: 'WAITING_CONNECTION'` hasta que vuelva. Un rechazo del almacenamiento falla al instante.
 * - La firma (ticket) solo vive en memoria mientras hace falta: se suelta al pasar a `processing` (y por tanto en
 *   `done`), al cancelar y cuando Bunny la rechaza; en `failed` se conserva solo si sigue sirviendo para `retry()`.
 */
export interface UploadTask {
  readonly id: string; readonly itemId: string | null; readonly file: File; readonly kind: 'video' | 'file';
  readonly state: UploadState; readonly progress: number; /* 0..1 */ readonly error?: string; readonly resumable?: boolean;
  pause(): void; resume(): void; cancel(): void; retry(): void;
  subscribe(listener: (task: UploadTask) => void): () => void;
}

/** Único destino de los bytes (también es el de la CSP): un ticket con otro endpoint no recibe la firma. */
export const BUNNY_TUS_ENDPOINT = 'https://video.bunnycdn.com/tusupload';
/** Reintentos de tus-js-client que recomienda Bunny (spec §5). */
export const TUS_RETRY_DELAYS = [0, 3000, 5000, 10000, 20000, 60000];
/** Si a la firma le quedan menos segundos que esto, se pide otra antes de (re)empezar (la firma dura 24 h). */
export const RENEW_MARGIN_S = 300;
const POLL_DELAYS_MS = [5000, 5000, 10000, 15000];
const POLL_LIMIT_MS = 2 * 60 * 60 * 1000;
/** Consultas seguidas fallidas tras las que se deja de seguir el procesamiento (con PROCESSING_TIMEOUT). */
const POLL_MAX_FAILURES = 5;
/** VIDEO_SERVICE: reintentos de «completar» mientras el objeto aún no se ve en el bucket (409 VIDEO_UPLOAD_NOT_VISIBLE), y su espera. */
const COMPLETE_RETRIES = 5;
const COMPLETE_RETRY_DELAY_MS = 3000;
/** Tras perder la respuesta del PUT: reintentos de «completar» con 409 VIDEO_UPLOAD_NOT_VISIBLE antes de concluir que no se subió. */
const VERIFY_RETRIES = 2;
/** Errores tras los que repetir «completar» no sirve: hay que volver a subir el archivo en un ítem nuevo. */
const REUPLOAD_ERRORS: ReadonlySet<string> = new Set(['ASSET_INVALID', 'NOT_FOUND', 'PROCESSING_FAILED', 'VIDEO_UPLOAD_EXPIRED', 'VIDEO_UPLOAD_NOT_PENDING']);

/** Tickets de un único PUT prefirmado (S3 y servicio de vídeo). */
type PutTicket = S3VideoUploadTicket | VideoServiceVideoUploadTicket;

const VIDEO_TYPES: Record<string, string> = {
  mp4: 'video/mp4', m4v: 'video/x-m4v', mov: 'video/quicktime', webm: 'video/webm', mkv: 'video/x-matroska', avi: 'video/x-msvideo', wmv: 'video/x-ms-wmv',
  mpg: 'video/mpeg', mpeg: 'video/mpeg', ts: 'video/mp2t', '3gp': 'video/3gpp',
};

/** Tipo del vídeo para el backend y los metadatos TUS: el del navegador (en minúsculas, sin parámetros) si es video/*; si no, el de la extensión. */
export function videoContentType(file: Pick<File, 'name' | 'type'>): string {
  const t = (file.type || '').split(';')[0]!.trim().toLowerCase();
  if (t.startsWith('video/')) return t;
  return VIDEO_TYPES[extensionOf(file.name)] ?? 'video/mp4';
}

/** Tipos que se suben directos a S3 (ADR-0028): el backend rechaza cualquier otro con VIDEO_FORMAT_UNSUPPORTED. */
export const DIRECT_VIDEO_TYPES: ReadonlySet<string> = new Set(['video/mp4', 'video/webm']);

/** ¿Puede ir por el camino S3? Con el tipo del navegador o, si no lo da, el de la extensión (mismo criterio que videoContentType). */
export function isDirectVideoFile(file: Pick<File, 'name' | 'type'>): boolean { return DIRECT_VIDEO_TYPES.has(videoContentType(file)); }

interface TusUploadLike { url: string | null; options: { headers?: Record<string, string> }; start(): void; abort(shouldTerminate?: boolean): Promise<void> }
type TusError = Error & { originalResponse?: { getStatus(): number } | null };

const enc = encodeURIComponent;
const newId = () => globalThis.crypto?.randomUUID?.() ?? `u-${Date.now()}-${Math.random().toString(36).slice(2)}`;
const tusHeaders = (t: VideoUploadTicket): Record<string, string> =>
  ({ AuthorizationSignature: t.signature, AuthorizationExpire: String(t.expire), VideoId: t.videoId, LibraryId: t.libraryId });
const ignore = () => undefined;
const tusStatus = (err: TusError) => err.originalResponse?.getStatus() ?? 0;
/** tus solo reintenta red caída (0), 5xx, 409 (desfase de offset) y 423 (bloqueado); el resto de 4xx no mejora reintentando. */
const tusShouldRetry = (s: number) => s === 0 || s >= 500 || s === 409 || s === 423;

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
  #provider: 'BUNNY' | 'S3' | 'VIDEO_SERVICE' | null = null;
  #s3: AbortController | null = null;
  /** S3/VIDEO_SERVICE: ticket vigente y si el PUT ya terminó (entonces un fallo posterior de «completar» no obliga a subir el archivo otra vez). */
  #s3Ticket: PutTicket | null = null;
  #putDone = false;
  /** El último fallo fue una respuesta perdida sin verificar del todo: `retry()` vuelve a verificar antes de subir otra vez. */
  #verifiable = false;
  /** Quitar la espera de conexión pendiente (evento `online`). */
  #stopWaiting: (() => void) | null = null;
  /** Bunny ya tiene todos los bytes: cancelar a partir de aquí no borra el ítem ni termina el upload TUS. */
  #uploaded = false;
  /** Hay que crear ítem y vídeo nuevos (el anterior falló al codificarse); el ítem viejo se borra al llegar el ticket nuevo. */
  #replacing = false;
  #gen = 0;
  #pollTimer: ReturnType<typeof setTimeout> | null = null;
  readonly #title: string;
  /** Duración leída en el navegador (preparación S3 o `readDuration`); viaja al crear la subida y en «completar». */
  readonly #durationSeconds: number | undefined;
  /** Apartado de la unidad; solo viaja al crear la subida (también en los reintentos que crean un ítem nuevo). */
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
  get resumable() { return this.#provider !== 'S3' && this.#provider !== 'VIDEO_SERVICE'; }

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
    this.#restart(this.#upload, ++this.#gen);
  }

  /** Reanuda el mismo upload TUS (Bunny guarda el offset) con una firma vigente. */
  #restart(upload: TusUploadLike, gen: number) {
    this.#set({ state: 'uploading', error: undefined });
    void (async () => {
      try {
        const ticket = await this.#freshTicket(gen);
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
    this.#stopWaiting?.();
    this.#s3?.abort();
    this.#s3 = null;
    const upload = this.#upload;
    this.#upload = null;
    this.#ticket = null;
    this.#set({ state: 'canceled' });
    if (this.#uploaded) return;                                  // vídeo ya subido: se quita con «Eliminar» (spec R6)
    if (upload) void upload.abort(true).catch(ignore);
    if (this.#itemId) void api.delete<void>(`tenant/items/${enc(this.#itemId)}`).catch(ignore);
  }

  retry(): void {
    if (this.#state !== 'failed') return;
    const gen = ++this.#gen;
    const previous = this.#upload;
    this.#upload = null;
    if (!this.#itemId) { void this.#begin(gen); return; }
    if (this.#provider === 'S3' || this.#provider === 'VIDEO_SERVICE') {
      const ticket = this.#s3Ticket;
      if (!this.#putDone && this.#verifiable && ticket) {
        this.#set({ state: 'uploading', error: undefined });     // respuesta perdida: antes de subir otra vez, ¿ya está en el bucket?
        this.#verify(gen, ticket);
        return;
      }
      if (this.#putDone && ticket && !REUPLOAD_ERRORS.has(this.#error ?? '')) {
        this.#set({ state: 'uploading', error: undefined });     // el objeto ya está en el bucket: solo se repite «completar» (idempotente)
        void (ticket.provider === 'S3' ? this.#finishS3(gen, ticket) : this.#finishService(gen, ticket, 0));
        return;
      }
      // Un PUT no se reanuda: ítem nuevo. El abandonado se borra ANTES de pedir el ticket, porque su tamaño sigue reservado en la
      // cuota de vídeo (24 h) y un reintento cerca del límite recibiría QUOTA_EXCEEDED.
      const old = this.#itemId;
      this.#itemId = null;
      this.#putDone = false;
      this.#s3Ticket = null;
      this.#set({ state: 'queued', progress: 0, error: undefined });
      void (async () => {
        await api.delete<void>(`tenant/items/${enc(old)}`).catch(ignore);
        await this.#begin(gen);
      })();
      return;
    }
    if (this.#error === 'PROCESSING_FAILED') this.#replacing = true;
    if (this.#replacing) {                                       // Bunny no pudo codificarlo: ítem y vídeo nuevos
      // Se crea primero el nuevo; el viejo (y su fila, con su error) se conserva hasta que llegue el ticket.
      this.#ticket = null;
      void this.#begin(gen);
      return;
    }
    if (previous?.url) {                                         // Bunny ya tiene parte: se reanuda ese upload
      this.#upload = previous;
      this.#restart(previous, gen);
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
      const ticket = await api.post<VideoUploadResponse>(`tenant/courses/${enc(this.courseId)}/material/video-uploads`, {
        sectionId: this.sectionId, title: this.#title, filename: this.file.name, sizeBytes: this.file.size, contentType: videoContentType(this.file),
        ...(this.#durationSeconds !== undefined ? { durationSeconds: this.#durationSeconds } : {}),
        ...(this.#block ? { block: this.#block } : {}),
      });
      if (gen !== this.#gen) {                                   // cancelado mientras se creaba: no dejar el ítem huérfano
        if (this.#state === 'canceled') void api.delete<void>(`tenant/items/${enc(ticket.itemId)}`).catch(ignore);
        return;
      }
      const old = this.#replacing ? this.#itemId : null;
      this.#replacing = false;
      this.#uploaded = false;
      this.#itemId = ticket.itemId;
      if (old) void api.delete<void>(`tenant/items/${enc(old)}`).catch(ignore);
      if (ticket.provider === 'S3' || ticket.provider === 'VIDEO_SERVICE') {
        this.#provider = ticket.provider;
        this.#ticket = null;
        await this.#startPut(gen, ticket);
        return;
      }
      this.#provider = 'BUNNY';
      this.#ticket = ticket;
      await this.#startTus(gen);
    } catch (e) { if (gen === this.#gen) this.#fail(e); }
  }

  /**
   * PUT directo al bucket con exactamente las cabeceras firmadas del ticket y progreso real; después «completar».
   * S3 (ADR-0028): el backend hace HEAD y deja el vídeo READY, sin sondeo. VIDEO_SERVICE: antes del PUT se renueva el ticket si le
   * quedan menos de RENEW_MARGIN_S segundos; tras «completar» el servicio transcodifica (`processing` + sondeo). El PUT se aborta al
   * cancelar; mientras no haya terminado «completar», cancelar o descartar un fallo borra el ítem (y el objeto o vídeo remoto con él).
   */
  async #startPut(gen: number, initial: PutTicket) {
    const controller = new AbortController();
    this.#s3 = controller;
    this.#s3Ticket = initial;
    this.#putDone = false;
    this.#set({ state: 'uploading', progress: 0, error: undefined });
    let ticket = initial;
    try {
      if (ticket.provider === 'VIDEO_SERVICE' && Date.parse(ticket.expiresAt) - Date.now() < RENEW_MARGIN_S * 1000) {
        const renewed = await api.post<VideoUploadResponse>(`tenant/items/${enc(ticket.itemId)}/video-upload/renew`);
        if (gen !== this.#gen) return;
        if (renewed.provider !== 'VIDEO_SERVICE') throw new Error('UPLOAD_FAILED');
        ticket = renewed;
        this.#s3Ticket = renewed;
      }
      await putWithProgress(ticket.uploadUrl, ticket.headers, this.file, (percent) => {
        if (gen === this.#gen && this.#state === 'uploading') this.#set({ progress: Math.min(0.99, percent / 100) });
      }, controller.signal, () => {
        if (gen === this.#gen && this.#state === 'uploading') this.#set({ progress: 1 });  // todo enviado: falta la respuesta
      });
    } catch (e) {
      if (gen !== this.#gen) return;
      this.#s3 = null;
      if (e instanceof UploadNetworkError) { this.#verify(gen, ticket); return; }  // ¿llegó igual? lo dice el servidor
      this.#fail(e);
      return;
    }
    if (gen !== this.#gen) return;
    this.#putDone = true;
    if (ticket.provider === 'S3') await this.#finishS3(gen, ticket);
    else await this.#finishService(gen, ticket, 0);
  }

  /**
   * Tras perder la respuesta del PUT: sin conexión espera a que vuelva (en `uploading`, `error: 'WAITING_CONNECTION'`); con
   * conexión pregunta al servidor con «completar» si el objeto está. Si está, sigue como una subida normal; si no, UPLOAD_FAILED y
   * `retry()` sube de nuevo. Un fallo que no aclara nada (red, 5xx) deja `#verifiable` para que `retry()` vuelva a preguntar.
   */
  #verify(gen: number, ticket: PutTicket) {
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

  /** El objeto no está en el bucket: fallo real, y `retry()` sube el archivo otra vez en un ítem nuevo. */
  #notUploaded() {
    this.#verifiable = false;
    this.#fail(new Error('UPLOAD_FAILED'));
  }

  /**
   * «Completar» en el servicio de vídeo. 409 VIDEO_UPLOAD_NOT_VISIBLE (el objeto aún no se ve en el bucket) se reintenta hasta
   * COMPLETE_RETRIES veces cada COMPLETE_RETRY_DELAY_MS; agotados, la tarea pasa igualmente a `processing` (el cron del servicio
   * completa solo y llega el webhook). Los errores finales llegan como 200 con `video.status === 'FAILED'` → PROCESSING_FAILED.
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
        if (verifying) { this.#s3 = null; this.#notUploaded(); return; }
      } else {
        this.#s3 = null;
        this.#fail(e);
        return;
      }
    }
    if (gen !== this.#gen) return;
    this.#s3 = null;
    this.#putDone = true;
    this.#verifiable = false;
    if (view?.video?.status === 'FAILED') { this.#fail(new Error('PROCESSING_FAILED')); return; }
    this.#s3Ticket = null;                                       // la URL firmada ya no hace falta
    this.#uploaded = true;                                       // el vídeo ya está en el servicio: cancelar solo deja de seguirlo
    const pollGen = ++this.#gen;
    if (view?.video?.status === 'READY') { this.#set({ state: 'done', progress: 1 }); return; }
    this.#set({ state: 'processing', progress: 1 });
    this.#poll(pollGen, 0, 0, Date.now());
  }

  /** «Completar»: el backend comprueba el objeto real y deja el vídeo READY. Se puede repetir sin volver a subir el archivo. */
  async #finishS3(gen: number, ticket: S3VideoUploadTicket, verifying = false) {
    try {
      await api.post<unknown>(`tenant/items/${enc(ticket.itemId)}/video-upload/complete`, this.#durationSeconds !== undefined ? { durationSeconds: this.#durationSeconds } : undefined);
      if (gen !== this.#gen) return;
      this.#s3 = null;
      this.#putDone = true;
      this.#verifiable = false;
      this.#set({ state: 'done', progress: 1 });
    } catch (e) {
      if (gen !== this.#gen) return;
      this.#s3 = null;
      // Verificando, un 4xx dice que el objeto no está (o no vale): hay que subirlo otra vez. Red o 5xx no aclaran nada.
      if (verifying && isApiError(e) && e.status >= 400 && e.status < 500) { this.#notUploaded(); return; }
      this.#fail(e);
    }
  }

  /** Firma vigente: si quedan menos de RENEW_MARGIN_S segundos, pide otra para el mismo vídeo (…/video-upload/renew). */
  async #freshTicket(gen: number): Promise<VideoUploadTicket> {
    const now = Math.floor(Date.now() / 1000);
    if (this.#ticket && this.#ticket.expire - now > RENEW_MARGIN_S) return this.#ticket;
    const ticket = await api.post<VideoUploadTicket>(`tenant/items/${enc(this.#itemId!)}/video-upload/renew`);
    if (gen !== this.#gen) return ticket;                        // cancelado/pausado durante la renovación: no se guarda
    this.#ticket = ticket;
    return ticket;
  }

  async #startTus(gen: number) {
    try {
      const ticket = await this.#freshTicket(gen);
      if (gen !== this.#gen) return;
      if (ticket.endpoint !== BUNNY_TUS_ENDPOINT) throw new Error('UPLOAD_FAILED');  // la firma no sale hacia otro host
      const { Upload } = await import('tus-js-client');          // carga diferida: fuera del bundle inicial
      if (gen !== this.#gen) return;
      const current = () => this.#upload === upload;             // callbacks de un Upload ya sustituido: se ignoran
      const upload: TusUploadLike = new Upload(this.file, {
        endpoint: BUNNY_TUS_ENDPOINT,
        retryDelays: TUS_RETRY_DELAYS,
        uploadSize: this.file.size,
        headers: tusHeaders(ticket),
        metadata: { filetype: videoContentType(this.file), title: this.#title, collection: ticket.collectionId },
        storeFingerprintForResuming: false,                      // nada en localStorage; reanudar tras recargar llega en la fase 3
        onProgress: (sent: number, total: number | null) => {
          if (current() && this.#state === 'uploading') this.#set({ progress: total ? Math.min(0.99, sent / total) : 0 });
        },
        onError: (err: TusError) => {
          if (!current()) return;                                // se conserva el Upload: retry() lo reanuda si tiene url
          const s = tusStatus(err);
          if (s === 401 || s === 403) this.#ticket = null;       // firma rechazada: el reintento pide otra
          this.#fail(err);
        },
        onShouldRetry: (err: TusError) => tusShouldRetry(tusStatus(err)),
        onSuccess: () => {
          if (!current() || this.#state === 'canceled') return;
          this.#upload = null;
          this.#ticket = null;                                   // ya no hace falta la firma
          this.#uploaded = true;
          const pollGen = ++this.#gen;
          this.#set({ state: 'processing', progress: 1 });
          this.#poll(pollGen, 0, 0, Date.now());
        },
      });
      this.#upload = upload;
      this.#set({ state: 'uploading', error: undefined });
      upload.start();
    } catch (e) { if (gen === this.#gen) this.#fail(e); }
  }

  /**
   * Consulta el material (mismo endpoint que useCourseMaterial) hasta READY/FAILED. Tras 2 h, o tras
   * POLL_MAX_FAILURES consultas seguidas fallidas, deja de consultar y lo señala con `error: 'PROCESSING_TIMEOUT'`.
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
        if (gen !== this.#gen || this.#state !== 'processing') return;   // cancelado mientras se consultaba
        const item = m.sections.flatMap((s) => s.items).find((i) => i.id === this.#itemId);
        if (!item) { this.#set({ state: 'canceled' }); return; }          // lo borraron mientras se procesaba
        if (item.video?.status === 'READY') { this.#set({ state: 'done' }); return; }
        if (item.video?.status === 'FAILED') { this.#fail(new Error('PROCESSING_FAILED')); return; }
      } catch {
        failed = true;                                           // red caída: se reintenta en la siguiente vuelta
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
