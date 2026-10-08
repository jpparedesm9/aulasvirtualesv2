import { randomUUID } from 'node:crypto';
import { createServer, type Server } from 'node:http';

/** Credenciales de prueba (no son de Bunny): el backend de desarrollo apunta a este servidor con MEDIA_BUNNY_API_BASE_URL. */
export const BUNNY = { libraryId: '12345', apiKey: 'e2e-api-key-0000', tokenKey: 'e2e-token-key-0000', readonlyKey: 'e2e-readonly-key-0000', cdnHost: 'vz-e2e.b-cdn.net' } as const;

export interface FakeBunnyApi { url: string; videos: Map<string, { title: string; status: number }>; finish(guid: string): void; close(): Promise<void> }

/**
 * API de Bunny Stream simulada (solo metadatos: colecciones y vídeos). Los bytes del vídeo nunca llegan aquí ni al backend:
 * el navegador los sube por TUS, que el spec simula con `page.route`.
 */
export async function startFakeBunnyApi(port = Number(process.env.E2E_BUNNY_PORT ?? 18090)): Promise<FakeBunnyApi> {
  const videos = new Map<string, { title: string; status: number }>();
  const base = `/library/${BUNNY.libraryId}`;
  const server: Server = createServer((req, res) => {
    let body = '';
    req.on('data', (c: Buffer) => { body += c.toString('utf8'); });
    req.on('end', () => {
      const send = (status: number, json: unknown) => { res.writeHead(status, { 'content-type': 'application/json' }); res.end(JSON.stringify(json)); };
      if (req.headers.accesskey !== BUNNY.apiKey) return send(401, { message: 'Unauthorized' });
      const path = (req.url ?? '').split('?')[0]!;
      if (path === `${base}/collections`) return req.method === 'POST' ? send(200, { guid: randomUUID() }) : send(200, { totalItems: 1, items: [] });
      if (path === `${base}/videos` && req.method === 'POST') {
        const guid = randomUUID();
        videos.set(guid, { title: (JSON.parse(body || '{}') as { title?: string }).title ?? '', status: 0 });
        return send(200, { guid });
      }
      const m = new RegExp(`^${base}/videos/([0-9a-f-]{36})$`).exec(path);
      const v = m ? videos.get(m[1]!) : undefined;
      if (!m || !v) return send(404, { message: 'Not found' });
      if (req.method === 'DELETE') { videos.delete(m[1]!); return send(200, { success: true }); }
      return send(200, { guid: m[1], status: v.status, length: 42, storageSize: 1234, encodeProgress: v.status === 4 ? 100 : 0, thumbnailFileName: 'thumbnail.jpg' });
    });
  });
  await new Promise<void>((resolve, reject) => { server.once('error', reject); server.listen(port, '127.0.0.1', resolve); });
  return {
    url: `http://127.0.0.1:${port}`,
    videos,
    finish: (guid) => { const v = videos.get(guid); if (v) v.status = 4; },
    close: () => new Promise<void>((resolve) => server.close(() => resolve())),
  };
}
