import { __resetRefreshForTests } from '@/lib/auth/client';
import { ApiError } from '@/lib/api/problem';
import { userImportApi } from './api';

const job = { id: 'j1', status: 'PENDING', sendWelcome: true, totalRows: 3, totalPeople: 2, processedPeople: 0 };
const problem = (status: number, code: string, extra: Record<string, unknown> = {}) => new Response(JSON.stringify({ status, code, detail: code, ...extra }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('userImportApi', () => {
  beforeEach(() => { vi.restoreAllMocks(); __resetRefreshForTests(); });

  it('preview envía el archivo tal cual como text/csv, sin analizarlo', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ rows: [], summary: {} }));
    const file = new File(['correo;nombre\nana@demo.edu;Ana\n'], 'alumnos.csv', { type: 'text/csv' });
    await userImportApi.preview(file);
    const [url, init] = fetch.mock.calls[0]!;
    expect(url).toBe('/bff/tenant/user-imports/preview');
    expect(init?.method).toBe('POST');
    expect(init?.body).toBe(file);
    expect(new Headers(init?.headers).get('content-type')).toBe('text/csv');
  });

  it('start lanza la carga con sendWelcome en la consulta y devuelve el trabajo', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(job, { status: 202 }));
    const file = new File(['correo\nana@demo.edu\n'], 'a.csv');
    await expect(userImportApi.start(file, false)).resolves.toMatchObject({ id: 'j1' });
    const [url, init] = fetch.mock.calls[0]!;
    expect(url).toBe('/bff/tenant/user-imports?sendWelcome=false');
    expect(init?.body).toBe(file);
    expect(new Headers(init?.headers).get('content-type')).toBe('text/csv');
  });

  it('tras un 401 renueva la sesión y reenvía el mismo archivo', async () => {
    const urls: string[] = [];
    const bodies: unknown[] = [];
    let first = true;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      urls.push(url);
      if (url.endsWith('/bff/auth/refresh')) return new Response(null, { status: 204 });
      bodies.push(init?.body);
      if (first) { first = false; return problem(401, 'TOKEN_INVALID'); }
      return Response.json(job, { status: 202 });
    });
    const file = new File(['correo\nana@demo.edu\n'], 'a.csv');
    await userImportApi.start(file, true);
    expect(urls).toEqual(['/bff/tenant/user-imports?sendWelcome=true', '/bff/auth/refresh', '/bff/tenant/user-imports?sendWelcome=true']);
    expect(bodies).toEqual([file, file]);
  });

  it('un problema del servidor sale como ApiError con sus propiedades', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(409, 'IMPORT_EXCEEDS_PLAN', { newAccounts: 5, freeSeats: 2 }));
    const err = await userImportApi.start(new File(['x'], 'a.csv'), true).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect(err).toMatchObject({ status: 409, code: 'IMPORT_EXCEEDS_PLAN', problem: { newAccounts: 5, freeSeats: 2 } });
  });

  it('list y get leen los trabajos', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input).endsWith('/j1') ? Response.json(job) : Response.json([job])));
    await expect(userImportApi.list()).resolves.toHaveLength(1);
    await expect(userImportApi.get('j1')).resolves.toMatchObject({ id: 'j1' });
    expect(fetch.mock.calls.map((c) => String(c[0]))).toEqual(['/bff/tenant/user-imports', '/bff/tenant/user-imports/j1']);
  });

  describe('downloadReport', () => {
    const saved = URL.createObjectURL;
    const savedRevoke = URL.revokeObjectURL;
    afterEach(() => { URL.createObjectURL = saved; URL.revokeObjectURL = savedRevoke; });

    it('descarga el informe por blob con el nombre que da el servidor, reintentando tras un 401', async () => {
      const blobs: Blob[] = [];
      URL.createObjectURL = vi.fn((b: Blob) => { blobs.push(b); return 'blob:informe'; });
      URL.revokeObjectURL = vi.fn();
      const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
        expect(this.download).toBe('importacion-2026-11-11.csv');
        expect(this.href).toBe('blob:informe');
      });
      const urls: string[] = [];
      let first = true;
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
        const url = String(input);
        urls.push(url);
        if (url.endsWith('/bff/auth/refresh')) return new Response(null, { status: 204 });
        if (first) { first = false; return problem(401, 'TOKEN_INVALID'); }
        return new Response('﻿linea;correo\n', { headers: { 'content-type': 'text/csv;charset=UTF-8', 'content-disposition': 'attachment; filename="importacion-2026-11-11.csv"' } });
      });
      await userImportApi.downloadReport('j1');
      expect(urls).toEqual(['/bff/tenant/user-imports/j1/report', '/bff/auth/refresh', '/bff/tenant/user-imports/j1/report']);
      expect(click).toHaveBeenCalledTimes(1);
      expect(blobs).toHaveLength(1);
    });

    it('un error del servidor sale como ApiError y no descarga nada', async () => {
      URL.createObjectURL = vi.fn(() => 'blob:x');
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(403, 'FORBIDDEN'));
      await expect(userImportApi.downloadReport('j1')).rejects.toMatchObject({ code: 'FORBIDDEN' });
      expect(URL.createObjectURL).not.toHaveBeenCalled();
    });
  });
});
