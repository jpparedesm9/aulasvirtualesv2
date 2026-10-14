import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within, act, fireEvent } from '@/test/render';
import type { SiteBlock } from '@/lib/site/types';
import type { EditorState } from '../editor-state';
import { Harness } from './test-harness';
import { FakeXhr, mockSiteUploads, NEW_ASSET, NEW_URL, pngFile } from './test-upload';

const OLD = '123e4567-e89b-42d3-a456-426614174000';
let last: EditorState;
const onState = (s: EditorState) => { last = s; };
const props = (): any => last.content.blocks[0]!.props;
// Los formularios con imagen se descargan bajo demanda (`next/dynamic`): se espera a que el cargador esté montado.
const show = async (block: SiteBlock, extra: Partial<Parameters<typeof Harness>[0]> = {}) => {
  const view = render(<Harness block={block} onState={onState} assets={{ [OLD]: 'https://cdn.test/old.png' }} {...extra} />);
  await screen.findByText(/hasta 5 MB/);
  return view;
};
const imageBlock = (image: Record<string, unknown> = { assetId: OLD, decorative: true }, extra: Record<string, unknown> = {}): SiteBlock => ({ id: 'i', type: 'image', props: { image, ...extra } }) as SiteBlock;
const hero = (over: Record<string, unknown> = {}): SiteBlock => ({ id: 'h', type: 'hero', props: { title: { es: 'Hola' }, subtitle: { es: 'Sub' }, ...over } }) as SiteBlock;
const preview = () => within(screen.getByRole('group', { name: 'Imagen' })).getByRole('presentation', { hidden: true }) as HTMLImageElement;
const fileInput = () => document.querySelector<HTMLInputElement>('input[type="file"]')!;
const named = (name: string) => new RegExp(`^${name}( ?\\(obligatorio\\))?$`);

beforeEach(() => vi.restoreAllMocks());
afterEach(() => vi.unstubAllGlobals());

describe('image block form', () => {
  it('shows the current image preview from the assets map and offers to change it (no remove for a required image)', async () => {
    await show(imageBlock());
    const img = preview();
    expect(img).toHaveAttribute('src', 'https://cdn.test/old.png');
    expect(screen.getByText('Cambiar imagen')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Quitar imagen' })).toBeNull();
  });

  it('uploads: ticket, PUT, complete; the block gets the new assetId, keeps its alt data and the new URL is previewed', async () => {
    const mock = mockSiteUploads();
    await show(imageBlock({ assetId: OLD, alt: { es: 'Foto' } }));
    await userEvent.upload(fileInput(), pngFile());
    await waitFor(() => expect(props().image.assetId).toBe(NEW_ASSET));
    expect(props().image.alt).toEqual({ es: 'Foto' });
    expect(mock.calls.map((c) => c.url)).toEqual(['/bff/tenant/site/images', `/bff/tenant/site/images/${NEW_ASSET}/complete`]);
    expect(mock.calls[0]!.body).toEqual({ filename: 'foto.png', contentType: 'image/png', sizeBytes: 3 });
    await waitFor(() => expect(preview()).toHaveAttribute('src', NEW_URL));
  });

  it('rejects a wrong type or more than 5 MiB with a translated error and no request', async () => {
    const mock = mockSiteUploads();
    const user = userEvent.setup({ applyAccept: false });
    await show(imageBlock());
    await user.upload(fileInput(), pngFile(3, 'application/pdf', 'a.pdf'));
    expect(await screen.findByText(/Formato no admitido/)).toBeInTheDocument();
    await user.upload(fileInput(), pngFile(5 * 1024 * 1024 + 1));
    expect(await screen.findByText('La imagen supera 5 MB.')).toBeInTheDocument();
    expect(mock.calls).toHaveLength(0);
    expect(props().image.assetId).toBe(OLD);
  });

  it('shows the backend 422 message and keeps the current image', async () => {
    mockSiteUploads({ ticketStatus: 422, detail: 'Formato no permitido por el servidor' });
    await show(imageBlock());
    await userEvent.upload(fileInput(), pngFile());
    expect(await screen.findByText('Formato no permitido por el servidor')).toBeInTheDocument();
    expect(props().image.assetId).toBe(OLD);
  });

  it('shows a network error when the PUT fails', async () => {
    mockSiteUploads();
    FakeXhr.status = 500;
    await show(imageBlock());
    await userEvent.upload(fileInput(), pngFile());
    expect(await screen.findByText(/No se pudo subir la imagen/)).toBeInTheDocument();
  });

  it('shows the upload progress while uploading and disables a second upload', async () => {
    mockSiteUploads();
    FakeXhr.hang = true;
    await show(imageBlock());
    await userEvent.upload(fileInput(), pngFile());
    await waitFor(() => expect(FakeXhr.last).not.toBeNull());
    act(() => FakeXhr.last!.progress(5, 10));
    const bar = await screen.findByRole('progressbar', { name: 'Progreso de la subida' });
    expect(bar).toHaveAttribute('aria-valuenow', '50');
    expect(fileInput()).toBeDisabled();
    act(() => FakeXhr.last!.finish());
    await waitFor(() => expect(props().image.assetId).toBe(NEW_ASSET));
    expect(screen.queryByRole('progressbar')).toBeNull();
  });

  it('disables Quitar imagen while uploading, announces only start and end (no percentage), and applies the result to the current props', async () => {
    mockSiteUploads();
    FakeXhr.hang = true;
    await show(hero({ backgroundImage: { assetId: OLD, decorative: true } }));
    await userEvent.upload(fileInput(), pngFile());
    await waitFor(() => expect(FakeXhr.last).not.toBeNull());
    act(() => FakeXhr.last!.progress(5, 10));
    expect(screen.getByRole('button', { name: 'Quitar imagen' })).toBeDisabled();
    const status = screen.getAllByRole('status').find((el) => /Subiendo/.test(el.textContent ?? ''))!;
    expect(status.textContent).not.toMatch(/%/);
    // Mientras sube, el autor desactiva «decorativa» y escribe el alt: el resultado no debe pisarlo.
    await userEvent.click(screen.getByRole('switch', { name: 'Imagen decorativa' }));
    await userEvent.type(screen.getByRole('textbox', { name: /^Texto alternativo/ }), 'Aula');
    act(() => FakeXhr.last!.finish());
    await waitFor(() => expect(props().backgroundImage.assetId).toBe(NEW_ASSET));
    expect(props().backgroundImage.alt).toEqual({ es: 'Aula' });
    expect('decorative' in props().backgroundImage).toBe(false);
    expect(await screen.findByText('Imagen subida.')).toBeInTheDocument();
  });

  it('a cancel after the PUT but before complete resolves leaves the block untouched', async () => {
    const mock = mockSiteUploads({ holdComplete: true });
    await show(imageBlock());
    await userEvent.upload(fileInput(), pngFile());
    await waitFor(() => expect(mock.calls.some((c) => c.url.endsWith('/complete'))).toBe(true));
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar subida' }));
    mock.releaseComplete();
    await new Promise((r) => setTimeout(r, 50));
    expect(props().image.assetId).toBe(OLD);
  });

  it('accepts an image dropped on the field', async () => {
    mockSiteUploads();
    await show(imageBlock());
    const zone = document.querySelector<HTMLElement>('[data-image-drop]')!;
    const file = pngFile();
    fireEvent.drop(zone, { dataTransfer: { files: [file], types: ['Files'] } });
    await waitFor(() => expect(props().image.assetId).toBe(NEW_ASSET));
  });

  it('decorative switch: on removes alt; off requires alt in the default locale', async () => {
    await show(imageBlock({ assetId: OLD, alt: { es: 'Foto', en: 'Photo' } }));
    expect(screen.getByRole('switch', { name: 'Imagen decorativa' })).not.toBeChecked();
    await userEvent.click(screen.getByRole('switch', { name: 'Imagen decorativa' }));
    expect(props().image).toEqual({ assetId: OLD, decorative: true });
    expect(screen.queryByRole('textbox', { name: /Texto alternativo/ })).toBeNull();
    await userEvent.click(screen.getByRole('switch', { name: 'Imagen decorativa' }));
    expect('decorative' in props().image).toBe(false);
    expect(await screen.findByText(/Este campo es obligatorio/)).toBeInTheDocument();
    expect(screen.getByText(/falta el texto alternativo/)).toBeInTheDocument();
    await userEvent.type(screen.getByRole('textbox', { name: /^Texto alternativo \(Español\)/ }), 'Aula');
    expect(props().image).toEqual({ assetId: OLD, alt: { es: 'Aula' } });
    expect(screen.queryByText(/falta el texto alternativo/)).toBeNull();
  });

  it('edits the alt per locale, the localized caption and the width', async () => {
    await show(imageBlock({ assetId: OLD, alt: { es: 'Foto' } }));
    await userEvent.click(screen.getByRole('tab', { name: /English/ }));
    await userEvent.type(screen.getByRole('textbox', { name: /^Texto alternativo \(English\)/ }), 'Photo');
    expect(props().image.alt).toEqual({ es: 'Foto', en: 'Photo' });
    await userEvent.type(screen.getByRole('textbox', { name: 'Pie de imagen (English)' }), 'Pie');
    expect(props().caption).toEqual({ en: 'Pie' });
    await userEvent.click(screen.getByRole('combobox', { name: 'Ancho' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Ancho completo' }));
    expect(props().width).toBe('full');
  });

  it('has no accessibility violations', async () => {
    const { container } = await show(imageBlock({ assetId: OLD, alt: { es: 'Foto' } }));
    await expectNoA11yViolations(container);
  });
});

describe('hero background image', () => {
  it('is optional: uploading adds a decorative image, removing omits the key', async () => {
    mockSiteUploads();
    await show(hero());
    expect(screen.getByText('Todavía no hay imagen.')).toBeInTheDocument();
    expect(screen.getByText('Subir imagen')).toBeInTheDocument();
    await userEvent.upload(fileInput(), pngFile());
    await waitFor(() => expect(props().backgroundImage).toEqual({ assetId: NEW_ASSET, decorative: true }));
    expect(screen.getByRole('switch', { name: 'Imagen decorativa' })).toBeChecked();
    expect(screen.getByText(/Las imágenes de fondo suelen ser decorativas/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar imagen' }));
    expect('backgroundImage' in props()).toBe(false);
    expect(JSON.stringify(last.content)).not.toContain('null');
  });
});

describe('program item image', () => {
  const programs = (image?: Record<string, unknown>): SiteBlock => ({ id: 'g', type: 'programs', props: { items: [{ title: { es: 'P1' }, text: { es: 'X1' }, ...(image ? { image } : {}) }] } }) as SiteBlock;
  it('uploads a decorative image into the item, edits its alt and removes it (key omitted)', async () => {
    mockSiteUploads();
    await show(programs());
    await userEvent.upload(fileInput(), pngFile());
    await waitFor(() => expect(props().items[0].image).toEqual({ assetId: NEW_ASSET, decorative: true }));
    expect(props().items[0].title).toEqual({ es: 'P1' });
    await userEvent.click(screen.getByRole('switch', { name: 'Imagen decorativa' }));
    expect(props().items[0].image).toEqual({ assetId: NEW_ASSET });
    await userEvent.type(screen.getByRole('textbox', { name: /^Texto alternativo \(Español\)/ }), 'Aula');
    expect(props().items[0].image).toEqual({ assetId: NEW_ASSET, alt: { es: 'Aula' } });
    await userEvent.click(screen.getByRole('switch', { name: 'Imagen decorativa' }));
    expect(props().items[0].image).toEqual({ assetId: NEW_ASSET, decorative: true });
    await userEvent.click(screen.getByRole('button', { name: 'Quitar imagen' }));
    expect('image' in props().items[0]).toBe(false);
    expect(JSON.stringify(last.content)).not.toContain('null');
  });

  it('replacing the image keeps the alt text', async () => {
    mockSiteUploads();
    await show(programs({ assetId: OLD, alt: { es: 'Foto' } }));
    await userEvent.upload(fileInput(), pngFile());
    await waitFor(() => expect(props().items[0].image).toEqual({ assetId: NEW_ASSET, alt: { es: 'Foto' } }));
  });
});

describe('split image', () => {
  it('is optional: uploading adds a decorative image, removing omits the key', async () => {
    mockSiteUploads();
    await show({ id: 'p', type: 'split', props: { title: { es: 'T' }, markdown: { es: 'M' } } } as SiteBlock);
    await userEvent.upload(fileInput(), pngFile());
    await waitFor(() => expect(props().image).toEqual({ assetId: NEW_ASSET, decorative: true }));
    await userEvent.click(screen.getByRole('button', { name: 'Quitar imagen' }));
    expect('image' in props()).toBe(false);
  });
});
