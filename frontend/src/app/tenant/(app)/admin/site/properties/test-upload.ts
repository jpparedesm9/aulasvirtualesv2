import { vi } from 'vitest';

export const NEW_ASSET = '223e4567-e89b-42d3-a456-426614174000';
export const NEW_URL = 'https://cdn.test/new.png';

/** XMLHttpRequest falso para el PUT directo: por defecto acaba bien al instante; con `hang` espera a `finish()`. */
export class FakeXhr {
  static last: FakeXhr | null = null;
  static hang = false;
  static status = 200;
  upload: { onprogress: ((e: { lengthComputable: boolean; loaded: number; total: number }) => void) | null } = { onprogress: null };
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onabort: (() => void) | null = null;
  status = 0;
  url = '';
  open(_m: string, url: string) { this.url = url; }
  setRequestHeader() {}
  send() {
    FakeXhr.last = this;
    if (FakeXhr.hang) return;
    queueMicrotask(() => this.finish());
  }
  progress(loaded: number, total: number) { this.upload.onprogress?.({ lengthComputable: true, loaded, total }); }
  finish() { this.status = FakeXhr.status; this.onload?.(); }
  abort() { this.onabort?.(); }
}

export interface UploadMock { calls: { url: string; body?: unknown }[]; /** Con `holdComplete`, libera la respuesta de `complete`. */ releaseComplete: () => void }

/** Servidor falso de las imágenes de la portada: ticket, PUT (FakeXhr) y complete. `ticketStatus` 422 simula el rechazo del backend. */
export function mockSiteUploads({ ticketStatus = 201, detail = 'Formato no permitido', holdComplete = false }: { ticketStatus?: number; detail?: string; holdComplete?: boolean } = {}): UploadMock {
  FakeXhr.last = null;
  FakeXhr.hang = false;
  FakeXhr.status = 200;
  vi.stubGlobal('XMLHttpRequest', FakeXhr);
  let release: () => void = () => {};
  const gate = holdComplete ? new Promise<void>((r) => { release = r; }) : Promise.resolve();
  const mock: UploadMock = { calls: [], releaseComplete: () => release() };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    mock.calls.push({ url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (url.endsWith('/bff/tenant/site/images')) {
      if (ticketStatus !== 201) return Response.json({ status: ticketStatus, code: 'VALIDATION', detail }, { status: ticketStatus, headers: { 'content-type': 'application/problem+json' } });
      return Response.json({ assetId: NEW_ASSET, uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'image/png' }, expiresAt: 'x' }, { status: 201 });
    }
    if (url.endsWith(`/${NEW_ASSET}/complete`)) { await gate; return Response.json({ id: NEW_ASSET, url: NEW_URL, status: 'READY' }); }
    if (false) return Response.json({ id: NEW_ASSET, url: NEW_URL, status: 'READY' });
    return Response.json({ content: [], totalElements: 0, page: 0, size: 100 });
  });
  return mock;
}

export const pngFile = (size = 3, type = 'image/png', name = 'foto.png') => new File([new Uint8Array(size)], name, { type });
