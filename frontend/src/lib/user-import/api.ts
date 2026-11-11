import { apiFetch } from '@/lib/api/client';
import { parseProblem } from '@/lib/api/problem';
import { redirectToLogin, refreshOnce } from '@/lib/auth/client';
import type { ImportPreview, UserImportJob } from './types';

const BASE = 'tenant/user-imports';
const enc = encodeURIComponent;

/**
 * Petición al BFF con un 401 renovado una sola vez (como `apiFetch`). `apiFetch` serializa el cuerpo como JSON, así que el archivo y la
 * descarga del informe van por aquí: el `File` viaja tal cual (el navegador no lo lee ni lo analiza) y se puede reenviar tras renovar.
 */
async function bff(path: string, init: RequestInit): Promise<Response> {
  const send = () => fetch(`/bff/${path}`, { ...init, credentials: 'same-origin' });
  let res = await send();
  if (res.status === 401) {
    if (await refreshOnce()) res = await send();
    else redirectToLogin();
  }
  if (!res.ok) throw await parseProblem(res);
  return res;
}

const postCsv = async <T>(path: string, file: Blob): Promise<T> =>
  (await bff(path, { method: 'POST', body: file, headers: { 'content-type': 'text/csv', accept: 'application/json, application/problem+json' } })).json() as Promise<T>;

/** Guarda un blob como archivo con un `<a download>` efímero (patrón de `downloadKnowledgeMarkdown`). */
export function saveBlob(blob: Blob, filename: string): void {
  const href = URL.createObjectURL(blob);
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

/** `attachment; filename="importacion-2026-11-11.csv"` → `importacion-2026-11-11.csv`. */
function attachmentName(header: string | null): string | null {
  const m = header ? /filename="?([^";]+)"?/i.exec(header) : null;
  return m ? m[1]!.trim() : null;
}

export const userImportApi = {
  /** Lo que pasaría con cada fila y el resumen; no escribe nada. */
  preview: (file: Blob) => postCsv<ImportPreview>(`${BASE}/preview`, file),
  /** Lanza la carga en segundo plano (202) y devuelve el trabajo en `PENDING`. */
  start: (file: Blob, sendWelcome: boolean) => postCsv<UserImportJob>(`${BASE}?sendWelcome=${sendWelcome}`, file),
  /** Los trabajos de los últimos 30 días y el activo, más recientes primero. */
  list: () => apiFetch<UserImportJob[]>(BASE),
  get: (id: string) => apiFetch<UserImportJob>(`${BASE}/${enc(id)}`),
  /** El informe por fila (CSV) con el nombre que da el servidor. */
  downloadReport: async (id: string): Promise<void> => {
    const res = await bff(`${BASE}/${enc(id)}/report`, { headers: { accept: 'text/csv, application/problem+json' } });
    saveBlob(await res.blob(), attachmentName(res.headers.get('content-disposition')) ?? `importacion-${id}.csv`);
  },
};
