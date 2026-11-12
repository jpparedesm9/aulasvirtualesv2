import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ContentEditor } from './content-editor';

type Call = { url: string; method: string; body?: unknown };
const item = (over: Partial<MaterialItemDto> = {}): MaterialItemDto => ({
  id: 'i1', sectionId: 's1', kind: 'LINK', block: 'RESOURCES', title: 'Lectura', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false,
  file: null, link: { url: 'https://example.org/x' }, video: null, ...over,
});
function mockApi(calls: Call[], items: MaterialItemDto[]) {
  const data: CourseMaterialDto = { courseId: 'c1', canEdit: true, sections: [{ id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'DRAFT', publishAt: null, visibleToStudents: false, items }] };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) return Response.json(data);
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 100, maxFileBytes: 50 });
    return Response.json({});
  });
}
const openMenu = async () => { await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Lectura»' })); await screen.findByRole('menu'); };

describe('ItemRow: obligatorio para el certificado', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('el menú ofrece «Obligatorio para el certificado» con casilla y llama a PUT required-for-certificate', async () => {
    const calls: Call[] = [];
    mockApi(calls, [item({ requiredForCertificate: true })]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await openMenu();
    const box = screen.getByRole('menuitemcheckbox', { name: 'Obligatorio para el certificado' });
    expect(box).toHaveAttribute('aria-checked', 'true');
    await userEvent.click(box);
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/required-for-certificate', method: 'PUT', body: { required: false } }));
  });

  it('un ítem sin marca explícita cuenta como obligatorio y se puede volver a marcar', async () => {
    const calls: Call[] = [];
    mockApi(calls, [item({ requiredForCertificate: false })]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await openMenu();
    const box = screen.getByRole('menuitemcheckbox', { name: 'Obligatorio para el certificado' });
    expect(box).toHaveAttribute('aria-checked', 'false');
    await userEvent.click(box);
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/required-for-certificate', method: 'PUT', body: { required: true } }));
  });

  it('no se ofrece en páginas', async () => {
    mockApi([], [item({ kind: 'PAGE', link: null, requiredForCertificate: true })]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await openMenu();
    expect(screen.queryByRole('menuitemcheckbox', { name: 'Obligatorio para el certificado' })).toBeNull();
  });

  it('el ítem no obligatorio muestra la marca «No obligatorio»', async () => {
    mockApi([], [item({ requiredForCertificate: false }), item({ id: 'i2', title: 'Otra', requiredForCertificate: true })]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findAllByText('No obligatorio')).toHaveLength(1);
  });
});
