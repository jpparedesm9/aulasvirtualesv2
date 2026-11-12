import type { IssuedItem, IssuedPage, TemplateView } from '@/lib/certificates/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { CertificatesAdminView } from './certificates-admin-view';

const saved = vi.hoisted(() => ({ blobs: [] as Array<{ blob: Blob; filename: string }> }));
vi.mock('@/lib/user-import/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/user-import/api')>()),
  saveBlob: (blob: Blob, filename: string) => { saved.blobs.push({ blob, filename }); },
}));

/** El nombre del campo lleva «*» y «(obligatorio)»; no debe coincidir con «Nombre de la firma n». */
const NAME = /^Nombre(?! de la firma)/;
const SERVER_IMAGE_TEXT = 'Las imágenes de la plantilla deben ser PNG o JPEG públicas.';
const tpl = (over: Partial<TemplateView> = {}): TemplateView => ({
  id: 't1', name: 'Clásica', style: 'CLASSIC', accentColor: '#1d4ed8', logoAssetId: null, logoUrl: null, signatures: [], showHours: true, showDates: true,
  showGrade: true, showPeriod: false, showNationalId: false, footerText: null, isDefault: true, usedBy: 3, ...over,
});
const issued = (over: Partial<IssuedItem> = {}): IssuedItem => ({
  id: 'c1', code: 'ABCD-EFGH-JKLM', type: 'PARTICIPATION', status: 'VALID', participantName: 'Ana Pérez', courseName: 'Matemática', issuedAt: '2026-03-01T10:00:00Z', issuedOn: '2026-03-01',
  manual: false, revokedAt: null, revokedOn: null, ...over,
});

interface Setup { templates?: TemplateView[]; page?: IssuedPage; deleteConflict?: boolean; revokeFails?: boolean }
let calls: Array<{ method: string; url: string; body: unknown }>;
function mockApi({ templates = [tpl(), tpl({ id: 't2', name: 'Moderna', style: 'MODERN', isDefault: false, usedBy: 1 })], page = { items: [issued(), issued({ id: 'c2', code: 'ZZZZ-ZZZZ-ZZZZ', status: 'REVOKED', revokedAt: '2026-03-02T00:00:00Z', revokedOn: '2026-03-02', manual: true, type: 'APPROVAL' })], total: 2 }, deleteConflict, revokeFails }: Setup = {}) {
  calls = [];
  let state = [...templates];
  const problem = (status: number, code: string) => Response.json({ status, code, title: 'x' }, { status, headers: { 'content-type': 'application/problem+json' } });
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = String(init?.method ?? 'GET');
    const body = typeof init?.body === 'string' ? JSON.parse(init.body) : undefined;
    calls.push({ method, url, body });
    if (url === '/bff/tenant/certificate-templates/preview') return new Response('%PDF-1.7', { headers: { 'content-type': 'application/pdf' } });
    if (url === '/bff/tenant/certificate-templates' && method === 'GET') return Response.json(state);
    if (url === '/bff/tenant/certificate-templates' && method === 'POST') { const created = { ...tpl({ id: 't9', usedBy: 0, isDefault: false }), ...body }; state = [...state, created]; return Response.json(created, { status: 201 }); }
    if (/certificate-templates\/t\d$/.test(url) && method === 'PUT') return Response.json({ ...tpl(), ...body });
    if (/certificate-templates\/t\d$/.test(url) && method === 'DELETE') return deleteConflict ? problem(409, 'CERTIFICATE_TEMPLATE_IN_USE') : new Response(null, { status: 204 });
    if (url.startsWith('/bff/tenant/certificates?')) return Response.json(page);
    if (/certificates\/c\d\/revoke$/.test(url)) return revokeFails ? problem(409, 'CERTIFICATE_REVOKED') : new Response(null, { status: 204 });
    throw new Error(`sin simular: ${method} ${url}`);
  });
}
const show = (templates?: TemplateView[]) => render(<CertificatesAdminView initial={templates ?? [tpl(), tpl({ id: 't2', name: 'Moderna', style: 'MODERN', isDefault: false, usedBy: 1 })]} />);
const urls = (method: string, part: string) => calls.filter((c) => c.method === method && c.url.includes(part));

beforeEach(() => {
  saved.blobs = [];
  let n = 0;
  vi.stubGlobal('URL', Object.assign(URL, { createObjectURL: vi.fn(() => `blob:preview-${++n}`), revokeObjectURL: vi.fn() }));
});
afterEach(() => vi.restoreAllMocks());

describe('CertificatesAdminView · plantillas', () => {
  it('ofrece las pestañas Plantillas y Emitidos y lista las plantillas con su uso y la marca «Por defecto»', async () => {
    mockApi();
    const { container } = show();
    expect(screen.getByRole('tab', { name: 'Plantillas', selected: true })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Emitidos' })).toBeInTheDocument();
    const row = screen.getByText('Clásica').closest('tr') as HTMLElement;
    expect(within(row).getByText('Por defecto')).toBeInTheDocument();
    expect(within(row).getByText('Usada por 3 cursos')).toBeInTheDocument();
    expect(within(screen.getByText('Moderna').closest('tr') as HTMLElement).getByText('Usada por 1 curso')).toBeInTheDocument();
    expectStackedLabels(container);
    await expectNoA11yViolations(container);
  });

  it('crea una plantilla y envía el cuerpo exacto', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Nueva plantilla' }));
    await userEvent.type(await screen.findByLabelText(NAME), 'Azul institucional');
    await userEvent.click(screen.getByRole('radio', { name: /Moderno/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(urls('POST', 'certificate-templates')).toHaveLength(1));
    expect(urls('POST', 'certificate-templates')[0]!.body).toEqual({
      name: 'Azul institucional', style: 'MODERN', accentColor: '#1d4ed8', logoAssetId: null, signatures: [], showHours: true, showDates: true, showGrade: true,
      showPeriod: false, showNationalId: false, footerText: null, isDefault: false,
    });
    expect(await screen.findByText('Plantilla creada')).toBeInTheDocument();
    expect(await screen.findByText('Azul institucional')).toBeInTheDocument();
  });

  it('exige el nombre antes de guardar', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Nueva plantilla' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Este campo es obligatorio')).toBeInTheDocument();
    expect(urls('POST', 'certificate-templates')).toHaveLength(0);
  });

  it('al editar, el PUT lleva TODOS los campos actuales aunque solo cambie el nombre', async () => {
    const full = tpl({ logoAssetId: 'a-logo', logoUrl: 'https://s3.test/logo.png', signatures: [{ assetId: 'a-sig', url: 'https://s3.test/sig.png', name: 'Dra. Mora', role: 'Rectora' }], footerText: 'Pie', showPeriod: true, showNationalId: true, showGrade: false });
    mockApi({ templates: [full] });
    show([full]);
    await userEvent.click(screen.getByRole('button', { name: 'Editar Clásica' }));
    const name = await screen.findByLabelText(NAME);
    await userEvent.clear(name);
    await userEvent.type(name, 'Clásica 2');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(urls('PUT', 'certificate-templates/t1')).toHaveLength(1));
    expect(urls('PUT', 'certificate-templates/t1')[0]!.body).toEqual({
      name: 'Clásica 2', style: 'CLASSIC', accentColor: '#1d4ed8', logoAssetId: 'a-logo', signatures: [{ assetId: 'a-sig', name: 'Dra. Mora', role: 'Rectora' }],
      showHours: true, showDates: true, showGrade: false, showPeriod: true, showNationalId: true, footerText: 'Pie', isDefault: true,
    });
  });

  it('duplicar abre el editor con los datos de la plantilla, otro nombre y sin ser la por defecto, y crea una nueva', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Duplicar Clásica' }));
    expect(await screen.findByLabelText(NAME)).toHaveValue('Clásica (copia)');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(urls('POST', 'certificate-templates')).toHaveLength(1));
    expect(urls('POST', 'certificate-templates')[0]!.body).toMatchObject({ name: 'Clásica (copia)', style: 'CLASSIC', isDefault: false });
  });

  it('un nombre repetido (409) se muestra en el campo', async () => {
    mockApi();
    show();
    (globalThis.fetch as ReturnType<typeof vi.spyOn>).mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
      if (String(input).endsWith('/certificate-templates') && init?.method === 'POST') return Response.json({ status: 409, code: 'CERTIFICATE_TEMPLATE_NAME_TAKEN', title: 'x' }, { status: 409, headers: { 'content-type': 'application/problem+json' } });
      return Response.json([]);
    });
    await userEvent.click(screen.getByRole('button', { name: 'Nueva plantilla' }));
    await userEvent.type(await screen.findByLabelText(NAME), 'Clásica');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Ya hay una plantilla con ese nombre.')).toBeInTheDocument();
  });

  it('rechaza un SVG en el cliente con el mismo texto que el servidor y no sube nada', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Nueva plantilla' }));
    const input = await screen.findByLabelText('Subir logo');
    expect(input).toHaveAttribute('accept', 'image/png,image/jpeg');
    fireEvent.change(input, { target: { files: [new File(['<svg/>'], 'logo.svg', { type: 'image/svg+xml' })] } });
    expect(await screen.findByText(SERVER_IMAGE_TEXT)).toBeInTheDocument();
    expect(urls('POST', 'assets/uploads')).toHaveLength(0);
  });

  it('sube un PNG como logo y lo envía al guardar', async () => {
    mockApi();
    show();
    const base = globalThis.fetch as ReturnType<typeof vi.spyOn>;
    const handler = base.getMockImplementation()!;
    base.mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (url === '/bff/tenant/assets/uploads') return Response.json({ assetId: 'a1', uploadUrl: 'https://s3.test/put', headers: {} });
      if (url === 'https://s3.test/put') return new Response(null, { status: 200 });
      if (url === '/bff/tenant/assets/a1/complete') return Response.json({ id: 'a1', url: 'https://s3.test/a1.png' });
      return handler(input, init);
    });
    await userEvent.click(screen.getByRole('button', { name: 'Nueva plantilla' }));
    await userEvent.type(await screen.findByLabelText(NAME), 'Con logo');
    fireEvent.change(screen.getByLabelText('Subir logo'), { target: { files: [new File(['x'], 'logo.png', { type: 'image/png' })] } });
    expect(await screen.findByRole('button', { name: 'Usar el logo de la institución' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(urls('POST', 'certificate-templates')).toHaveLength(1));
    expect(urls('POST', 'certificate-templates')[0]!.body).toMatchObject({ logoAssetId: 'a1' });
  });

  it('no ofrece más de 3 firmas', async () => {
    const two = tpl({ signatures: [{ assetId: null, url: null, name: 'A', role: '' }, { assetId: null, url: null, name: 'B', role: '' }] });
    mockApi({ templates: [two] });
    show([two]);
    await userEvent.click(screen.getByRole('button', { name: 'Editar Clásica' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Añadir firma' }));
    expect(screen.getByLabelText(/^Nombre de la firma 3/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Añadir firma' })).toBeNull();
    expect(screen.queryByLabelText(/^Nombre de la firma 4/)).toBeNull();
  });

  it('exige el nombre de cada firma y quita las que se descartan', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Nueva plantilla' }));
    await userEvent.type(await screen.findByLabelText(NAME), 'Con firma');
    await userEvent.click(screen.getByRole('button', { name: 'Añadir firma' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Escribe el nombre de la firma.')).toBeInTheDocument();
    expect(urls('POST', 'certificate-templates')).toHaveLength(0);
    await userEvent.click(screen.getByRole('button', { name: 'Quitar firma 1' }));
    expect(screen.queryByLabelText(/^Nombre de la firma 1/)).toBeNull();
  });

  it('la vista previa pide el PDF con la plantilla del formulario y el tipo elegido, y lo pinta en un iframe', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Nueva plantilla' }));
    await userEvent.type(await screen.findByLabelText(NAME), 'Previa');
    await userEvent.click(screen.getByRole('radio', { name: 'Aprobación' }));
    await userEvent.click(screen.getByRole('button', { name: 'Actualizar vista previa' }));
    const frame = await screen.findByTitle('Vista previa del certificado');
    expect(frame).toHaveAttribute('src', 'blob:preview-1');
    expect(urls('POST', 'preview')[0]!.body).toMatchObject({ type: 'APPROVAL', template: { name: 'Previa', style: 'CLASSIC', footerText: null } });
    await userEvent.click(screen.getByRole('button', { name: 'Actualizar vista previa' }));
    await waitFor(() => expect(screen.getByTitle('Vista previa del certificado')).toHaveAttribute('src', 'blob:preview-2'));
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:preview-1');
  });

  it('el editor no tiene fallos de accesibilidad', async () => {
    mockApi();
    const { container } = show();
    await userEvent.click(screen.getByRole('button', { name: 'Nueva plantilla' }));
    await screen.findByLabelText(NAME);
    await userEvent.click(screen.getByRole('button', { name: 'Actualizar vista previa' }));
    await screen.findByTitle('Vista previa del certificado');
    await expectNoA11yViolations(container, { iframes: false });
  });

  it('borrar una plantilla en uso muestra el error 409 traducido', async () => {
    mockApi({ deleteConflict: true });
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar Moderna' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByText('La plantilla la usa algún curso: cámbialo de plantilla antes de borrarla.')).toBeInTheDocument();
    expect(urls('DELETE', 'certificate-templates/t2')).toHaveLength(1);
  });

  it('borra una plantilla libre', async () => {
    mockApi();
    show();
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar Moderna' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByText('Plantilla eliminada')).toBeInTheDocument();
  });
});

describe('CertificatesAdminView · emitidos', () => {
  const openIssued = async () => {
    await userEvent.click(screen.getByRole('tab', { name: 'Emitidos' }));
    await screen.findByText('ABCD-EFGH-JKLM');
  };

  it('lista lo emitido con su estado, sin fallos de accesibilidad y con etiquetas apiladas', async () => {
    mockApi();
    const { container } = show();
    await openIssued();
    expect(urls('GET', 'certificates?')[0]!.url).toBe('/bff/tenant/certificates?page=0&size=25');
    const row = screen.getByText('ABCD-EFGH-JKLM').closest('tr') as HTMLElement;
    expect(within(row).getByText('Ana Pérez')).toBeInTheDocument();
    expect(within(row).getByText('Vigente')).toBeInTheDocument();
    expect(within(row).getByRole('link', { name: 'Ver PDF de ABCD-EFGH-JKLM' })).toHaveAttribute('href', '/bff/tenant/certificates/c1/pdf');
    const revoked = screen.getByText('ZZZZ-ZZZZ-ZZZZ').closest('tr') as HTMLElement;
    expect(within(revoked).getByText('Revocado')).toBeInTheDocument();
    expect(within(revoked).queryByRole('button', { name: /Revocar/ })).toBeNull();
    expectStackedLabels(container);
    await expectNoA11yViolations(container);
  });

  it('busca por código, nombre o curso y filtra por estado y fechas, volviendo a la primera página', async () => {
    mockApi();
    show();
    await openIssued();
    await userEvent.type(screen.getByLabelText('Buscar por código, nombre o curso'), 'abcd');
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Revocado' }));
    fireEvent.change(screen.getByLabelText('Desde'), { target: { value: '2026-03-01' } });
    fireEvent.change(screen.getByLabelText('Hasta'), { target: { value: '2026-03-31' } });
    await userEvent.click(screen.getByRole('button', { name: 'Buscar' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/tenant/certificates?q=abcd&status=REVOKED&from=2026-03-01&to=2026-03-31&page=0&size=25')).toBe(true));
  });

  it('pagina con el total del servidor', async () => {
    mockApi({ page: { items: [issued()], total: 60 } });
    show();
    await openIssued();
    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/tenant/certificates?page=1&size=25')).toBe(true));
  });

  it('revocar exige el motivo y llama al endpoint', async () => {
    mockApi();
    show();
    await openIssued();
    await userEvent.click(screen.getByRole('button', { name: 'Revocar ABCD-EFGH-JKLM' }));
    const dialog = await screen.findByRole('dialog', { name: 'Revocar el certificado ABCD-EFGH-JKLM' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Revocar' }));
    expect(await within(dialog).findByText('Escribe el motivo de la revocación.')).toBeInTheDocument();
    expect(urls('POST', '/revoke')).toHaveLength(0);
    await userEvent.type(within(dialog).getByLabelText(/^Motivo/), 'Nombre mal escrito');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Revocar' }));
    await waitFor(() => expect(urls('POST', '/revoke')).toHaveLength(1));
    expect(urls('POST', '/revoke')[0]).toMatchObject({ url: '/bff/tenant/certificates/c1/revoke', body: { reason: 'Nombre mal escrito' } });
    expect(await screen.findByText('Certificado revocado')).toBeInTheDocument();
  });

  it('si ya estaba revocado (409) lo dice y deja el diálogo abierto', async () => {
    mockApi({ revokeFails: true });
    show();
    await openIssued();
    await userEvent.click(screen.getByRole('button', { name: 'Revocar ABCD-EFGH-JKLM' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText(/^Motivo/), 'x');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Revocar' }));
    expect(await within(dialog).findByText('El certificado ya estaba revocado.')).toBeInTheDocument();
  });

  it('la lista muestra el día impreso (03:00Z del 1 de dic. es el 30 de nov.)', async () => {
    mockApi({ page: { items: [issued({ issuedAt: '2026-12-01T03:00:00Z', issuedOn: '2026-11-30' })], total: 1 } });
    show();
    await userEvent.click(screen.getByRole('tab', { name: 'Emitidos' }));
    expect(await screen.findByText('30 nov 2026')).toBeInTheDocument();
  });

  it('exporta la página actual a CSV con BOM y «;»', async () => {
    mockApi();
    show();
    await openIssued();
    await userEvent.click(screen.getByRole('button', { name: 'Exportar CSV' }));
    expect(saved.blobs).toHaveLength(1);
    expect(saved.blobs[0]!.filename).toBe('certificados.csv');
    const { blob } = saved.blobs[0]!;
    expect([...new Uint8Array(await blob.arrayBuffer()).slice(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);   // `Blob.text()` quita el BOM: se mira en bytes
    const text = await blob.text();
    expect(text.startsWith('codigo;participante;curso;tipo;emitido;manual;estado;revocado\r\n')).toBe(true);
    expect(text).toContain('ABCD-EFGH-JKLM;Ana Pérez;Matemática;Participación;2026-03-01;no;Vigente;');
    expect(text).toContain('ZZZZ-ZZZZ-ZZZZ;Ana Pérez;Matemática;Aprobación;2026-03-01;si;Revocado;2026-03-02');
  });

  it('sin resultados lo dice y no ofrece exportar', async () => {
    mockApi({ page: { items: [], total: 0 } });
    show();
    await userEvent.click(screen.getByRole('tab', { name: 'Emitidos' }));
    expect(await screen.findByText('No hay certificados con estos filtros')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Exportar CSV' })).toBeDisabled();
  });
});
