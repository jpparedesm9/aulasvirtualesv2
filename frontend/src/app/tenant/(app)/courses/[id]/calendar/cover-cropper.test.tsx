import { mockCoverCrop } from '@/test/cover-crop';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CoverCropper } from './cover-cropper';

const file = new File(['png'], 'portada.png', { type: 'image/png' });
const onDone = vi.fn<(f: File, preview: string) => void>();
const onCancel = vi.fn();

beforeEach(() => { vi.restoreAllMocks(); onDone.mockReset(); onCancel.mockReset(); });

/** Muestra el recortador y simula la carga de la imagen (jsdom no decodifica). */
async function ready(src: File = file) {
  const view = render(<CoverCropper file={src} onDone={onDone} onCancel={onCancel} />);
  const img = await screen.findByRole('img', { name: 'Imagen que se recorta' });
  fireEvent.load(img);
  return { ...view, img };
}
const apply = () => userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));

describe('CoverCropper', () => {
  it('applies the centred 3:1 crop as a WebP file with the new extension and a data: preview', async () => {
    const { drawImage, requested } = mockCoverCrop();
    await ready();
    await apply();
    await waitFor(() => expect(onDone).toHaveBeenCalledTimes(1));
    const [cropped, preview] = onDone.mock.calls[0]!;
    expect(cropped).toBeInstanceOf(File);
    expect(cropped.type).toBe('image/webp');
    expect(cropped.name).toBe('portada.webp');
    expect(preview).toMatch(/^data:image\/webp/);
    expect(requested).toEqual(['image/webp:1600x533']);
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 0, 500, 3000, 1000, 0, 0, 1600, 533);
  });

  it('falls back to JPEG when the browser cannot encode WebP', async () => {
    const { requested } = mockCoverCrop({ webp: false });
    await ready();
    await apply();
    await waitFor(() => expect(onDone).toHaveBeenCalledTimes(1));
    const [cropped, preview] = onDone.mock.calls[0]!;
    expect(cropped.type).toBe('image/jpeg');
    expect(cropped.name).toBe('portada.jpg');
    expect(preview).toMatch(/^data:image\/jpeg/);
    expect(requested).toEqual(['image/webp:1600x533', 'image/jpeg:1600x533']);
  });

  it('paints white behind the image before encoding the JPEG fallback (a transparent PNG would turn black) and not for WebP', async () => {
    const { order, filled } = mockCoverCrop({ webp: false });
    await ready();
    await apply();
    await waitFor(() => expect(onDone).toHaveBeenCalledTimes(1));
    expect(order).toEqual(['toBlob:image/webp', 'fillRect', 'toBlob:image/jpeg']);
    expect(filled).toEqual([{ fillStyle: '#fff', operation: 'destination-over', rect: [0, 0, 1600, 533] }]);
  });

  it('keeps the transparency (no fill) when WebP is available', async () => {
    const { order } = mockCoverCrop();
    await ready();
    await apply();
    await waitFor(() => expect(onDone).toHaveBeenCalledTimes(1));
    expect(order).toEqual(['toBlob:image/webp']);
  });

  it('never enlarges an image smaller than the output (800x200 is drawn at 600x200)', async () => {
    const { drawImage, requested } = mockCoverCrop({ width: 800, height: 200 });
    await ready();
    await apply();
    await waitFor(() => expect(onDone).toHaveBeenCalledTimes(1));
    expect(requested).toEqual(['image/webp:600x200']);
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 100, 0, 600, 200, 0, 0, 600, 200);
  });

  it('has a labelled zoom that narrows the crop around the centre', async () => {
    const { drawImage } = mockCoverCrop();
    await ready();
    const zoom = screen.getByRole('slider', { name: 'Zoom' });
    expect(zoom).toHaveAttribute('min', '1');
    expect(zoom).toHaveAttribute('max', '4');
    fireEvent.change(zoom, { target: { value: '2' } });
    await apply();
    await waitFor(() => expect(onDone).toHaveBeenCalled());
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 750, 750, 1500, 500, 0, 0, 1500, 500);
  });

  it('moves the framing 10 source pixels per arrow key', async () => {
    const { drawImage } = mockCoverCrop();
    await ready();
    fireEvent.change(screen.getByRole('slider', { name: 'Zoom' }), { target: { value: '2' } });
    const frame = screen.getByRole('group', { name: 'Encuadra la portada' });
    expect(frame).toHaveAttribute('tabindex', '0');
    frame.focus();
    await userEvent.keyboard('{ArrowRight}{ArrowRight}{ArrowRight}{ArrowDown}');
    await apply();
    await waitFor(() => expect(onDone).toHaveBeenCalled());
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 780, 760, 1500, 500, 0, 0, 1500, 500);
  });

  it('drags the image with the pointer (the image follows the pointer, so the centre goes the other way)', async () => {
    const { drawImage } = mockCoverCrop();
    await ready();
    fireEvent.change(screen.getByRole('slider', { name: 'Zoom' }), { target: { value: '2' } });
    const frame = screen.getByRole('group', { name: 'Encuadra la portada' });
    // 750 px de marco para 1500 px de origen: cada píxel del puntero son 2 px de la imagen.
    vi.spyOn(frame, 'getBoundingClientRect').mockReturnValue({ x: 0, y: 0, left: 0, top: 0, right: 750, bottom: 250, width: 750, height: 250, toJSON: () => ({}) });
    fireEvent.pointerDown(frame, { pointerId: 1, clientX: 400, clientY: 100 });
    fireEvent.pointerMove(frame, { pointerId: 1, clientX: 350, clientY: 90 });
    fireEvent.pointerUp(frame, { pointerId: 1 });
    await apply();
    await waitFor(() => expect(onDone).toHaveBeenCalled());
    expect(drawImage).toHaveBeenCalledWith(expect.anything(), 850, 770, 1500, 500, 0, 0, 1500, 500);
  });

  it('Cancelar calls onCancel and never onDone', async () => {
    mockCoverCrop();
    await ready();
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onDone).not.toHaveBeenCalled();
  });

  it('shows an error and disables Aplicar when the image cannot be decoded', async () => {
    mockCoverCrop();
    render(<CoverCropper file={file} onDone={onDone} onCancel={onCancel} />);
    fireEvent.error(await screen.findByRole('img', { name: 'Imagen que se recorta' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudo abrir la imagen');
    expect(screen.getByRole('button', { name: 'Aplicar' })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    expect(onCancel).toHaveBeenCalled();
  });

  it('has no accessibility violations', async () => {
    mockCoverCrop();
    const { container } = await ready();
    await expectNoA11yViolations(container);
  });
});
