import { createHmac, randomInt } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import { join } from 'node:path';

/**
 * Credenciales de prueba con el formato que valida el backend (no son de ningún servicio real): el superadministrador las fija por la
 * API de plataforma al empezar el spec. El `projectId` es fijo a propósito: el backend rechaza cambiarlo mientras haya vídeos
 * VIDEO_SERVICE (de una ejecución anterior), y enviar el mismo valor es un no-op.
 */
export const VIDEO_SERVICE = {
  projectId: 'prj_01J9ZX4Y7Q8R2K5M3N6P0T1V2W',
  apiKey: 'vp_e2e_key_fake_AAAAAAAAAAAAAAAAAAAAAAAA',
  playbackSecret: '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef',
  webhookSecret: 'whsec_e2e_fake_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
  /**
   * Origen de entrega (reproductor incrustado). Debe ser https (el frontend nunca incrusta otra cosa), así que no puede ser este servidor:
   * el spec lo sirve con `page.route` desde `/delivery/embed/…` del fake. Va en VIDEO_SERVICE_ORIGINS (frame-src) del servidor de pruebas.
   */
  deliveryOrigin: process.env.E2E_VIDEO_SERVICE_DELIVERY_ORIGIN ?? 'https://vp-delivery.e2e.test',
} as const;

export interface FakeServiceVideo {
  id: string; externalId: string; title: string; filename: string; sizeBytes: number; contentType: string;
  status: 'awaiting_upload' | 'processing' | 'ready' | 'failed' | 'deleted';
  durationSec: number | null; bytes: number | null;
  uploaded: boolean; uploadedBytes: number; uploadedContentType: string | null;
  /** Análisis (transcripción): `null` = sin análisis. Los artefactos se sirven en `/artifacts/{id}/…` cuando está `ready`. */
  analysis: { status: 'queued' | 'running' | 'ready' | 'failed'; arev: number } | null;
  artifacts: { knowledge: string; chunks: string; markdown: string } | null;
  /** Cuántas veces se pidió el análisis por `POST /v1/videos/{id}/analysis` (para las aserciones del spec). */
  analysisRequests: { reanalyze: boolean }[];
}

export interface FakeVideoServiceApi {
  /** Base del gateway (`media.videoservice.api_base_url`); el «bucket» del PUT cuelga de aquí. */
  url: string;
  videos: Map<string, FakeServiceVideo>;
  origins: string[];
  /** Como el procesado del servicio: el GET devolverá ese estado (y duración/bytes al quedar `ready`). */
  setStatus(id: string, status: FakeServiceVideo['status'], durationSec?: number, bytes?: number): void;
  /** El servicio termina el análisis: deja `ready` con los artefactos de ejemplo del backend (mismos que su test de flujo). La ingesta del backend los recoge. */
  finishAnalysis(id: string): void;
  /** Cuerpo `{event, [rev,] video}` con la vista actual del vídeo, como lo envía el servicio. */
  webhookBody(id: string, event: string): string;
  /** HTML del reproductor simulado (lo sirve `/delivery/embed/{id}`). */
  embedHtml(): string;
  close(): Promise<void>;
}

/** `X-Video-Signature` = `"sha256=" + hex(HMAC-SHA256(secret, ts + "." + cuerpo))` sobre los bytes exactos del cuerpo. */
export function signWebhook(secret: string, ts: number, body: string): string {
  return 'sha256=' + createHmac('sha256', secret).update(`${ts}.${body}`).digest('hex');
}

const SAMPLE_ID = 'vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W';
const FIXTURES = join(__dirname, '..', '..', '..', 'backend', 'src', 'test', 'resources', 'videoservice');
const fixture = (name: string) => readFileSync(join(FIXTURES, name), 'utf8');

const CROCKFORD = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const ulid = () => Array.from({ length: 26 }, () => CROCKFORD[randomInt(32)]).join('');
const TOP_FIELDS = new Set(['externalId', 'collection', 'title', 'source', 'retainOriginal', 'autoProcess', 'uploadTtlSec', 'durationSec', 'metadata', 'analysis']);
const UPLOAD_FIELDS = new Set(['filename', 'sizeBytes', 'contentType', 'profile']);
// El navegador sube al «bucket» desde la página del tenant (otro origen): CORS como el de la regla del bucket real.
const BUCKET_CORS = { 'access-control-allow-origin': '*', 'access-control-allow-methods': 'PUT', 'access-control-allow-headers': 'content-type', 'access-control-expose-headers': 'ETag' };

/**
 * API del servicio de vídeo simulada (mismo comportamiento que el `FakeVideoService` del backend): `Authorization: Bearer <apiKey>`,
 * `POST /v1/videos` estricto → 201 con `upload.url` hacia `/bucket/{id}` de este mismo servidor; el PUT al bucket guarda solo el tamaño y
 * el `Content-Type`; `complete` → 202 `processing`; GET devuelve el estado que el spec fije con `setStatus`. La entrega
 * (`/delivery/assets/player.js` y `/delivery/embed/{id}`) es pública, como la real. Nada sale a internet.
 */
export async function startFakeVideoServiceApi(port = Number(process.env.E2E_VIDEO_SERVICE_PORT ?? 18091)): Promise<FakeVideoServiceApi> {
  const url = `http://127.0.0.1:${port}`;
  const videos = new Map<string, FakeServiceVideo>();
  const state = { origins: [] as string[] };
  const embed = readFileSync(join(__dirname, 'fake-embed.html'), 'utf8');

  const view = (v: FakeServiceVideo) => ({
    id: v.id, status: v.status, reprocessing: false, externalId: v.externalId, collection: 'e2e', title: v.title,
    durationSec: v.durationSec, bytes: v.bytes, error: null, metadata: null,
    analysis: v.analysis ? { status: v.analysis.status, stage: v.analysis.status === 'ready' ? 'publish' : 'transcribe', arev: v.analysis.arev,
      readyAt: v.analysis.status === 'ready' ? new Date().toISOString().replace(/\.\d{3}Z$/, 'Z') : null, error: null } : null,
    upload: v.status === 'awaiting_upload' ? { expiresAt: new Date(Date.now() + 3_600_000).toISOString(), sizeBytes: v.sizeBytes, filename: v.filename } : null,
  });
  const uploadBlock = (v: FakeServiceVideo) => ({
    protocol: 's3-put', method: 'PUT', url: `${url}/bucket/${v.id}`, headers: { 'content-type': v.contentType },
    expiresAt: new Date(Date.now() + 3_600_000).toISOString().replace(/\.\d{3}Z$/, 'Z'), maxBytes: v.sizeBytes,
    completeUrl: `/v1/videos/${v.id}/upload/complete`, renewUrl: `/v1/videos/${v.id}/upload/renew`,
  });

  const handle = (req: IncomingMessage, res: ServerResponse, raw: Buffer) => {
    const send = (status: number, json: unknown, headers: Record<string, string> = {}) => {
      res.writeHead(status, { 'content-type': 'application/json', ...headers });
      res.end(JSON.stringify(json));
    };
    const error = (status: number, code: string) => send(status, { error: { code, message: 'fallo simulado' } });
    const method = req.method ?? 'GET';
    const [path = '', query = ''] = (req.url ?? '').split('?');
    // Conexión con solo la clave: el servicio entrega el proyecto, la entrega y los secretos.
    if (path === '/v1/integration' || path === '/v1/integration/connect') {
      if (req.headers.authorization !== `Bearer ${VIDEO_SERVICE.apiKey}`) return error(401, 'UNAUTHORIZED');
      const base = { projectId: VIDEO_SERVICE.projectId, deliveryBaseUrl: VIDEO_SERVICE.deliveryOrigin, secretsVersion: 'e'.repeat(64) };
      if (method === 'GET') return send(200, { ...base, webhook: { url: null, hasSecret: true }, playback: { hasPlaybackSecret: true } });
      return send(200, { ...base, webhook: { url: null, secret: VIDEO_SERVICE.webhookSecret }, playback: { secret: VIDEO_SERVICE.playbackSecret } });
    }

    const bucket = /^\/bucket\/([^/]+)$/.exec(path);
    if (bucket) {
      if (method === 'OPTIONS') { res.writeHead(204, BUCKET_CORS); res.end(); return; }
      const v = videos.get(bucket[1]!);
      if (method !== 'PUT' || !v) { res.writeHead(404, BUCKET_CORS); res.end(); return; }
      // URL «prefirmada» con su Content-Type: otro tipo (p. ej. `video/WEBM`) no casa con la firma → 403, como S3/R2.
      if ((req.headers['content-type'] ?? '') !== v.contentType) { res.writeHead(403, BUCKET_CORS); res.end(); return; }
      v.uploaded = true;
      v.uploadedBytes = raw.length;
      v.uploadedContentType = req.headers['content-type'] ?? null;
      res.writeHead(200, { ...BUCKET_CORS, etag: '"fake"' });
      res.end();
      return;
    }
    if (path === '/delivery/assets/player.js' && (method === 'GET' || method === 'HEAD')) {
      res.writeHead(200, { 'content-type': 'text/javascript' });
      res.end(method === 'GET' ? '/* reproductor simulado */' : undefined);
      return;
    }
    if (/^\/delivery\/embed\/vid_[0-9A-Z]{26}$/.test(path) && method === 'GET') {
      res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
      res.end(embed);
      return;
    }
    const artifact = /^\/artifacts\/([^/]+)\/(knowledge\.json|chunks\.jsonl|knowledge\.md)$/.exec(path);
    if (artifact && method === 'GET') {   // «prefirmada»: sin Authorization, como las reales
      const a = videos.get(artifact[1]!)?.artifacts;
      const content = a && (artifact[2] === 'knowledge.json' ? a.knowledge : artifact[2] === 'chunks.jsonl' ? a.chunks : a.markdown);
      if (content === undefined) return error(404, 'NOT_FOUND');
      res.writeHead(200, { 'content-type': 'text/plain; charset=utf-8' });
      res.end(content);
      return;
    }
    if (req.headers.authorization !== `Bearer ${VIDEO_SERVICE.apiKey}`) return error(401, 'UNAUTHORIZED');

    const body = raw.toString('utf8');
    if (path === '/v1/videos' && method === 'POST') {
      let n: Record<string, unknown>;
      try { n = JSON.parse(body) as Record<string, unknown>; } catch { return error(400, 'VALIDATION_ERROR'); }
      const up = ((n.source ?? {}) as { upload?: Record<string, unknown> }).upload ?? {};
      if (Object.keys(n).some((k) => !TOP_FIELDS.has(k)) || Object.keys(up).some((k) => !UPLOAD_FIELDS.has(k))) return error(400, 'VALIDATION_ERROR');
      if (typeof up.contentType !== 'string' || !/^video\/[a-z0-9.+-]+$/.test(up.contentType)) return error(400, 'VALIDATION_ERROR');
      if (typeof up.sizeBytes !== 'number' || up.sizeBytes < 1 || typeof up.filename !== 'string' || typeof n.title !== 'string') return error(400, 'VALIDATION_ERROR');
      const v: FakeServiceVideo = {
        id: `vid_${ulid()}`, externalId: String(n.externalId ?? ''), title: n.title, filename: up.filename, sizeBytes: up.sizeBytes,
        contentType: up.contentType, status: 'awaiting_upload', durationSec: null, bytes: null, uploaded: false, uploadedBytes: 0, uploadedContentType: null, analysis: null, artifacts: null, analysisRequests: [],
      };
      videos.set(v.id, v);
      return send(201, { id: v.id, status: v.status, statusUrl: `/v1/videos/${v.id}`, upload: uploadBlock(v) });
    }
    const action = /^\/v1\/videos\/([^/]+)\/upload\/(complete|renew)$/.exec(path);
    if (action && method === 'POST') {
      const v = videos.get(action[1]!);
      if (!v) return error(404, 'NOT_FOUND');
      if (action[2] === 'renew') return v.status === 'awaiting_upload' ? send(200, { upload: uploadBlock(v) }) : error(409, 'UPLOAD_NOT_PENDING');
      if (v.status === 'processing' || v.status === 'ready') return send(200, view(v));
      if (v.status !== 'awaiting_upload') return error(409, 'UPLOAD_NOT_PENDING');
      if (!v.uploaded) return error(409, 'UPLOAD_NOT_FOUND');
      if (v.uploadedBytes !== v.sizeBytes) { v.status = 'failed'; return error(422, 'UPLOAD_SIZE_MISMATCH'); }
      v.status = 'processing';
      return send(202, { id: v.id, status: 'processing', statusUrl: `/v1/videos/${v.id}` });
    }
    const analysis = /^\/v1\/videos\/([^/]+)\/analysis$/.exec(path);
    if (analysis) {
      const v = videos.get(analysis[1]!);
      if (!v) return error(404, 'NOT_FOUND');
      if (method === 'POST') {
        let n: { reanalyze?: boolean } = {};
        try { n = body ? (JSON.parse(body) as { reanalyze?: boolean }) : {}; } catch { return error(400, 'VALIDATION_ERROR'); }
        const reanalyze = n.reanalyze === true;
        v.analysisRequests.push({ reanalyze });
        if (v.analysis?.status === 'ready' && !reanalyze) return error(409, 'ANALYSIS_EXISTS');
        const active = v.analysis?.status === 'queued' || v.analysis?.status === 'running';
        v.analysis = { status: 'queued', arev: active && v.analysis ? v.analysis.arev : (v.analysis?.arev ?? 0) + 1 };
        return send(202, { analysisId: 'van_01J9ZX4Y7Q8R2K5M3N6P0T1V2W', arev: v.analysis.arev, status: 'queued' });
      }
      if (method === 'GET') {
        const wanted = /arev=(\d+)/.exec(query)?.[1];
        if (!v.analysis || (wanted && Number(wanted) !== v.analysis.arev)) return error(404, 'NOT_FOUND');
        if (v.analysis.status !== 'ready' || !v.artifacts) return send(409, { error: { code: 'ANALYSIS_NOT_READY', message: 'el análisis no está listo' }, analysis: view(v).analysis });
        const base = `${url}/artifacts/${v.id}/`;
        return send(200, { ...view(v).analysis, id: 'van_01J9ZX4Y7Q8R2K5M3N6P0T1V2W', language: 'es', outputLanguage: 'es',
          artifacts: { knowledge: `${base}knowledge.json?X-Amz-Signature=FAKESIG`, chunks: `${base}chunks.jsonl?X-Amz-Signature=FAKESIG`, markdown: `${base}knowledge.md?X-Amz-Signature=FAKESIG` } });
      }
      return error(404, 'NOT_FOUND');
    }
    const one = /^\/v1\/videos\/([^/]+)$/.exec(path);
    if (one) {
      const v = videos.get(one[1]!);
      if (!v) return error(404, 'NOT_FOUND');
      if (method === 'GET') return send(200, view(v));
      if (method === 'DELETE') { videos.delete(v.id); return send(200, { deleted: true, filesDeleted: query.includes('deleteFiles=true') }); }
      return error(404, 'NOT_FOUND');
    }
    if (path === '/v1/allowed-origins') {
      if (method === 'GET') return send(200, { origins: state.origins, max: 50 });
      if (method === 'PUT') {
        const n = JSON.parse(body || '{}') as { origins?: unknown };
        if (!Array.isArray(n.origins) || n.origins.length > 50 || Object.keys(n).length !== 1) return error(400, 'VALIDATION_ERROR');
        state.origins = n.origins.map(String);
        return send(200, { origins: state.origins, max: 50 });
      }
    }
    if (path === '/v1/storage-profiles' && method === 'GET') return send(200, { profiles: [{ name: 'r2-test' }] });
    return error(404, 'NOT_FOUND');
  };

  const server: Server = createServer((req, res) => {
    const chunks: Buffer[] = [];
    req.on('data', (c: Buffer) => chunks.push(c));
    req.on('end', () => {
      try { handle(req, res, Buffer.concat(chunks)); } catch { if (!res.headersSent) { res.writeHead(500); res.end(); } }
    });
  });
  await new Promise<void>((resolve, reject) => { server.once('error', reject); server.listen(port, '127.0.0.1', resolve); });
  return {
    url,
    videos,
    get origins() { return state.origins; },
    setStatus(id, status, durationSec, bytes) {
      const v = videos.get(id);
      if (!v) return;
      v.status = status;
      v.durationSec = durationSec ?? v.durationSec;
      v.bytes = bytes ?? v.bytes;
    },
    finishAnalysis(id) {
      const v = videos.get(id);
      if (!v?.analysis) return;
      const arev = v.analysis.arev;
      v.analysis = { status: 'ready', arev };
      v.artifacts = {
        knowledge: fixture('knowledge.sample.json').replaceAll(SAMPLE_ID, v.id).replace('"arev": 1', `"arev": ${arev}`),
        chunks: fixture('chunks.sample.jsonl').replaceAll(SAMPLE_ID, v.id).replaceAll(':a1:', `:a${arev}:`).replace('"arev": 1', `"arev": ${arev}`),
        markdown: fixture('knowledge.sample.md'),
      };
    },
    webhookBody(id, event) {
      const v = videos.get(id);
      const rev = event === 'video.ready' || event === 'video.failed' ? { rev: 1 } : {};
      const analysis = event.startsWith('video.analysis_') ? { arev: v?.analysis?.arev ?? 1, analysis: { id: 'van_01J9ZX4Y7Q8R2K5M3N6P0T1V2W', status: event === 'video.analysis_ready' ? 'ready' : 'failed' } } : {};
      return JSON.stringify({ event, ...rev, ...analysis, video: v ? view(v) : { id } });
    },
    embedHtml: () => embed,
    close: () => new Promise<void>((resolve) => server.close(() => resolve())),
  };
}
