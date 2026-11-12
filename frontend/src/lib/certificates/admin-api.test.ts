import { isApiError } from '@/lib/api/problem';
import { issuedApi, issuedPdfHref, templatesApi } from './admin-api';
import type { TemplateInput } from './types';

const input: TemplateInput = {
  name: 'Clásica', style: 'CLASSIC', accentColor: '#1d4ed8', logoAssetId: null, signatures: [], showHours: true, showDates: true, showGrade: true,
  showPeriod: false, showNationalId: false, footerText: null, isDefault: false,
};

function stub(body: unknown = {}) {
  const calls: Array<{ method: string; url: string; body: unknown }> = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    calls.push({ method: String(init?.method ?? 'GET'), url: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return new Response(JSON.stringify(body), { status: 200 });
  });
  return calls;
}

describe('templatesApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lista, crea, guarda y borra con el cuerpo completo', async () => {
    const calls = stub();
    await templatesApi.list();
    await templatesApi.create(input);
    await templatesApi.update('t 1', input);
    await templatesApi.remove('t 1');
    expect(calls).toEqual([
      { method: 'GET', url: '/bff/tenant/certificate-templates', body: undefined },
      { method: 'POST', url: '/bff/tenant/certificate-templates', body: input },
      { method: 'PUT', url: '/bff/tenant/certificate-templates/t%201', body: input },
      { method: 'DELETE', url: '/bff/tenant/certificate-templates/t%201', body: undefined },
    ]);
  });

  it('la vista previa envía la plantilla y el tipo y devuelve el PDF como blob', async () => {
    const calls: Array<{ url: string; body: unknown; headers: Headers }> = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      calls.push({ url: String(url), body: JSON.parse(String(init?.body)), headers: new Headers(init?.headers) });
      return new Response('%PDF-1.7', { status: 200, headers: { 'content-type': 'application/pdf' } });
    });
    const blob = await templatesApi.preview(input, 'APPROVAL');
    expect(calls).toHaveLength(1);
    expect(calls[0]!.url).toBe('/bff/tenant/certificate-templates/preview');
    expect(calls[0]!.body).toEqual({ template: input, type: 'APPROVAL' });
    expect(calls[0]!.headers.get('content-type')).toBe('application/json');
    expect(blob.type).toBe('application/pdf');
    expect(await blob.text()).toBe('%PDF-1.7');
  });

  it('la vista previa convierte un problem+json en ApiError', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 422, code: 'CERTIFICATE_TEMPLATE_IMAGE_INVALID', title: 'x' }, { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    const error = await templatesApi.preview(input, 'PARTICIPATION').catch((e: unknown) => e);
    expect(isApiError(error) && error.code).toBe('CERTIFICATE_TEMPLATE_IMAGE_INVALID');
  });
});

describe('issuedApi', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lista con los filtros que existen y la página, y omite los vacíos', async () => {
    const calls = stub({ items: [], total: 0 });
    await issuedApi.list({ q: '', status: '', from: '', to: '', page: 0 });
    await issuedApi.list({ q: 'AB CD', status: 'REVOKED', from: '2026-01-01', to: '2026-02-01', page: 2 });
    expect(calls.map((c) => c.url)).toEqual([
      '/bff/tenant/certificates?page=0&size=25',
      '/bff/tenant/certificates?q=AB+CD&status=REVOKED&from=2026-01-01&to=2026-02-01&page=2&size=25',
    ]);
  });

  it('revoca con el motivo recortado', async () => {
    const calls = stub();
    await issuedApi.revoke('c 1', '  Error de datos ');
    expect(calls).toEqual([{ method: 'POST', url: '/bff/tenant/certificates/c%201/revoke', body: { reason: 'Error de datos' } }]);
  });

  it('el PDF se pide por el BFF para que el navegador siga el 302', () => {
    expect(issuedPdfHref('c 1')).toBe('/bff/tenant/certificates/c%201/pdf');
  });
});
