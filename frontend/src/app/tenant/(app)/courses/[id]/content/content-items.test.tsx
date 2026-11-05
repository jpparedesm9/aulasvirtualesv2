import type { CourseMaterialDto, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { ContentEditor } from './content-editor';

type Call = { url: string; method: string; body?: unknown };
const link = (id: string, sectionId: string, title: string, position: number): MaterialItemDto => ({
  id, sectionId, kind: 'LINK', block: 'RESOURCES', title, position, status: 'DRAFT', publishAt: null, visibleToStudents: false, file: null, link: { url: 'https://example.org/x' }, video: null,
});
const section = (id: string, title: string, position: number, items: MaterialItemDto[]): MaterialSectionDto => ({
  id, title, summary: '', position, status: 'DRAFT', publishAt: null, visibleToStudents: false, items,
});
const material = (): CourseMaterialDto => ({ courseId: 'c1', canEdit: true, sections: [
  section('s1', 'Unidad 1', 0, [link('i1', 's1', 'Bibliografía', 0), link('i2', 's1', 'Lecturas', 1)]),
  section('s2', 'Unidad 2', 1, []),
] });

class FakeXhr {
  upload: { onprogress: ((e: { lengthComputable: boolean; loaded: number; total: number }) => void) | null } = { onprogress: null };
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  onabort: (() => void) | null = null;
  status = 0;
  open() {}
  setRequestHeader() {}
  send() { queueMicrotask(() => { this.upload.onprogress?.({ lengthComputable: true, loaded: 1, total: 2 }); this.status = 200; this.onload?.(); }); }
  abort() { this.onabort?.(); }
}

function mockApi(calls: Call[], quota = { fileBytesUsed: 10, fileBytesLimit: 100, maxFileBytes: 50 }, data: CourseMaterialDto = material()) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'GET' && url.endsWith('/material')) return Response.json(data);
    if (method === 'GET' && url.endsWith('/material/quota')) return Response.json(quota);
    if (url.endsWith('/material/uploads')) return Response.json({ assetId: 'as1', uploadUrl: 'https://s3.test/put', headers: { 'Content-Type': 'application/pdf' }, expiresAt: '2099-01-01T00:00:00Z' }, { status: 201 });
    return Response.json({}, { status: method === 'POST' ? 201 : 200 });
  });
}

async function openAdd(label: string, option: string) {
  await userEvent.click(await screen.findByRole('button', { name: `Agregar a «${label}»` }));
  await userEvent.click(await screen.findByRole('menuitem', { name: option }));
  return screen.findByRole('dialog');
}

describe('ContentEditor — ítems', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.stubGlobal('XMLHttpRequest', FakeXhr); });
  afterEach(() => vi.unstubAllGlobals());

  it('pasting a YouTube link creates a video and any other link a LINK', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    const { container } = render(<ContentEditor courseId="c1" timezone="UTC" />);
    let dialog = await openAdd('Unidad 1', 'Enlace o vídeo de YouTube');
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección/ }), 'https://youtu.be/dQw4w9WgXcQ');
    expect(within(dialog).getByText('Vídeo de YouTube detectado')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1/items', method: 'POST', body: { kind: 'VIDEO', url: 'https://youtu.be/dQw4w9WgXcQ', title: null, block: 'RESOURCES' } }));

    dialog = await openAdd('Unidad 2', 'Enlace o vídeo de YouTube');
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección/ }), 'javascript:alert(1)');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    expect(await within(dialog).findByText('Escribe una dirección http o https válida.')).toBeInTheDocument();
    await userEvent.clear(within(dialog).getByRole('textbox', { name: /Dirección/ }));
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección/ }), 'https://example.org/libro');
    await userEvent.type(within(dialog).getByRole('textbox', { name: 'Título' }), 'Libro');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s2/items', method: 'POST', body: { kind: 'LINK', url: 'https://example.org/libro', title: 'Libro', block: 'RESOURCES' } }));
    await expectNoA11yViolations(container);
  });

  it('sends videos to the video library, refuses oversized files before uploading, then uploads a PDF straight to storage', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openAdd('Unidad 1', 'Archivo');
    const input = within(dialog).getByLabelText(/^Archivo/);
    await userEvent.upload(input, new File(['x'], 'clase.mp4', { type: 'video/mp4' }));
    expect(within(dialog).getByText(/Se subirá a la biblioteca de vídeo/)).toBeInTheDocument();
    await userEvent.upload(input, new File(['x'.repeat(60)], 'grande.pdf', { type: 'application/pdf' }));
    expect(within(dialog).getByText('El archivo supera el máximo de 50 B.')).toBeInTheDocument();
    await userEvent.upload(input, new File(['%PDF'], 'Guía_1.pdf', { type: 'application/pdf' }));
    expect(within(dialog).getByRole('textbox', { name: 'Título' })).toHaveValue('Guía 1');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/sections/s1/items', method: 'POST', body: { kind: 'FILE', assetId: 'as1', title: 'Guía 1', block: 'RESOURCES' } }));
    expect(calls.find((c) => c.url.endsWith('/material/uploads'))?.body).toEqual({ filename: 'Guía_1.pdf', contentType: 'application/pdf', sizeBytes: 4 });
  });

  it('moves an item to another section from its menu and asks before deleting', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Mover a la unidad «Unidad 2»' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/move', method: 'POST', body: { sectionId: 's2', position: 0, block: 'RESOURCES' } }));
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    expect(await screen.findByRole('alertdialog', { name: '¿Eliminar «Bibliografía»?' })).toBeInTheDocument();
  });

  it('moves an item to another block from the «Apartado» submenu, with the current block marked', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Apartado' }));
    expect(await screen.findByRole('menuitemcheckbox', { name: 'Recursos de aprendizaje' })).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByRole('menuitemcheckbox', { name: 'Clases síncronas' })).toHaveAttribute('aria-checked', 'false');
    await userEvent.click(screen.getByRole('menuitemcheckbox', { name: 'Actividades de aprendizaje autónomo' }));
    // sin i1: [i2] y Actividades vacío ⇒ final de la unidad
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/move', method: 'POST', body: { sectionId: 's1', position: 1, block: 'ACTIVITIES' } }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Acciones de «Bibliografía»' })).toHaveFocus());
  });

  it('keeps the block when moving an item to another unit', async () => {
    const calls: Call[] = [];
    const data = material();
    data.sections[1]!.items = [{ ...link('p1', 's2', 'Proyecto', 0), block: 'PROJECT' }, link('r1', 's2', 'Lectura', 1)];
    data.sections[0]!.items[0] = { ...data.sections[0]!.items[0]!, block: 'PROJECT' };
    mockApi(calls, undefined, data);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Mover a la unidad «Unidad 2»' }));
    // al final de Proyecto en la Unidad 2: tras p1
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/move', method: 'POST', body: { sectionId: 's2', position: 1, block: 'PROJECT' } }));
  });

  it('reorders items inside their section with the Subir/Bajar buttons', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Bajar «Bibliografía»' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1/move', method: 'POST', body: { sectionId: 's1', position: 1, block: 'RESOURCES' } }));
  });

  it('renames an item inline', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Renombrar «Bibliografía»' }));
    const input = screen.getByRole('textbox', { name: 'Título' });
    await userEvent.clear(input);
    await userEvent.type(input, 'Lecturas base{Enter}');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/items/i1', method: 'PATCH', body: { title: 'Lecturas base' } }));
  });

  it('warns when the quota is almost full, with text and not only color', async () => {
    mockApi([], { fileBytesUsed: 85, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: /^Espacio usado/ }));
    expect(await screen.findByRole('meter', { name: 'Espacio de archivos de la institución' })).toHaveAttribute('aria-valuetext', '85 B de 100 B');
    expect(screen.getByText('Queda poco espacio para archivos.')).toBeInTheDocument();
  });

  it('shows the full-quota message and refuses files that no longer fit', async () => {
    mockApi([], { fileBytesUsed: 100, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Se alcanzó la cuota de archivos: no se pueden subir más.')).toBeInTheDocument();
    const dialog = await openAdd('Unidad 1', 'Archivo');
    await waitFor(() => expect(within(dialog).getByText(/Máximo 50 B por archivo/)).toBeInTheDocument());
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['%PDF'], 'a.pdf', { type: 'application/pdf' }));
    expect(within(dialog).getByText('No queda espacio suficiente: disponibles 0 B.')).toBeInTheDocument();
  });

  it('shows no editing controls to a user who cannot edit', async () => {
    mockApi([], undefined, { ...material(), canEdit: false });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    expect(await screen.findByText('Bibliografía')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Agregar a/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Acciones de/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Renombrar/ })).toBeNull();
    expect(screen.queryByRole('meter')).toBeNull();
  });

  it('returns focus to the Agregar button when an add dialog closes', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openAdd('Unidad 1', 'Enlace o vídeo de YouTube');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByRole('button', { name: 'Agregar a «Unidad 1»' })).toHaveFocus();
  });

  it('returns focus to the row menu after cancelling a delete, and to a neighbour after deleting', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(screen.getByRole('button', { name: 'Acciones de «Bibliografía»' })).toHaveFocus();

    await userEvent.click(screen.getByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Eliminar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(document.activeElement?.getAttribute('aria-label') ?? document.activeElement?.tagName).toBe('Acciones de «Lecturas»'));
  });

  it('keeps focus on the item menu after moving it to another section', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Acciones de «Bibliografía»' }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Mover a la unidad «Unidad 2»' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Acciones de «Bibliografía»' })).toHaveFocus());
  });

  it('cancelling an upload from the UI never creates the item', async () => {
    const calls: Call[] = [];
    mockApi(calls);
    vi.stubGlobal('XMLHttpRequest', class extends FakeXhr { override send() { /* se queda esperando */ } });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openAdd('Unidad 1', 'Archivo');
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['%PDF'], 'a.pdf', { type: 'application/pdf' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Subir' }));
    await within(dialog).findByRole('progressbar');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls.some((c) => c.url.endsWith('/items') && c.method === 'POST')).toBe(false);
  });

  it('gives a user who cannot edit no drag handle nor Subir/Bajar on items', async () => {
    mockApi([], undefined, { ...material(), canEdit: false });
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await screen.findByText('Bibliografía');
    expect(screen.queryByRole('button', { name: /Reordenar|Subir|Bajar/ })).toBeNull();
    expect(screen.getByText('Sin elementos')).toBeInTheDocument();
  });

  it('shows no quota warning while there is plenty of space', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    await userEvent.click(await screen.findByRole('button', { name: /^Espacio usado/ }));
    expect(await screen.findByRole('meter')).toHaveAttribute('aria-valuetext', '10 B de 100 B');
    expect(screen.queryByText('Queda poco espacio para archivos.')).toBeNull();
  });

  it('does not overwrite a title the user already typed when picking a file', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openAdd('Unidad 1', 'Archivo');
    await userEvent.type(within(dialog).getByRole('textbox', { name: 'Título' }), 'Mi título');
    await userEvent.upload(within(dialog).getByLabelText(/^Archivo/), new File(['%PDF'], 'Guía_1.pdf', { type: 'application/pdf' }));
    expect(within(dialog).getByRole('textbox', { name: 'Título' })).toHaveValue('Mi título');
  });

  it('announces the link detection in a polite live region', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const dialog = await openAdd('Unidad 1', 'Enlace o vídeo de YouTube');
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección/ }), 'https://example.org:8443/x');
    expect(within(dialog).getByText('Enlace externo').closest('[aria-live]')).toHaveAttribute('aria-live', 'polite');
  });

  it('shows a compact row: thumbnail, kind text for screen readers and one status badge', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const row = (await screen.findByText('Bibliografía')).closest('[data-item-id]') as HTMLElement;
    expect(row).not.toBeNull();
    expect(row.querySelector('.sr-only')).not.toBeNull();
    expect(within(row).getAllByText('Borrador')).toHaveLength(1);
    expect(row.querySelector('.aspect-video')).not.toBeNull();
  });

  it('scopes the Subir/Bajar reveal to its own row, not to any ancestor group', async () => {
    mockApi([]);
    render(<ContentEditor courseId="c1" timezone="UTC" />);
    const row = (await screen.findByText('Bibliografía')).closest('[data-item-id]') as HTMLElement;
    expect(row.className).toContain('group/row');
    const reveal = within(row).getByRole('button', { name: 'Bajar «Bibliografía»' }).closest('span.inline-flex') as HTMLElement;
    expect(reveal.className).toContain('group-hover/row:opacity-100!');
    // revelar (hover/foco) es `!important`: gana a la regla de ocultar sea cual sea el orden en el CSS compilado
    expect(reveal.className).toContain('focus-within:opacity-100!');
    expect(reveal.className).not.toContain('[&:not(:focus-within)]');
    expect(reveal.className).not.toMatch(/(^|\s|:)group-hover:/);
  });
});
