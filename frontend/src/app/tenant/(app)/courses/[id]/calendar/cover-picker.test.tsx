import { useState } from 'react';
import { mockCoverCrop } from '@/test/cover-crop';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CoverPicker, type PickedCover } from './cover-picker';

const png = (name = 'portada.png') => new File(['png'], name, { type: 'image/png' });

/** Controlado como en el diálogo; `onChange` registra cada cambio. */
function Harness({ initial = null, onChange, onCroppingChange }: { initial?: PickedCover | null; onChange: (next: PickedCover | null) => void; onCroppingChange?: (c: boolean) => void }) {
  const [value, setValue] = useState<PickedCover | null>(initial);
  return <CoverPicker id="cover" value={value} onChange={(next) => { setValue(next); onChange(next); }} currentUrl={null} onCroppingChange={onCroppingChange} />;
}
const upload = (file: File) => userEvent.upload(screen.getByLabelText(/^Portada/), file);
const cropperImage = () => screen.findByRole('img', { name: 'Imagen que se recorta' });
const preview = () => screen.queryByRole('img', { name: 'Vista previa de la portada' });

beforeEach(() => { vi.restoreAllMocks(); mockCoverCrop(); });

describe('CoverPicker', () => {
  it('shows the cropper instead of the preview when a valid file is picked, and the cropped file once applied', async () => {
    const onChange = vi.fn();
    render(<Harness onChange={onChange} />);
    await upload(png());
    fireEvent.load(await cropperImage());
    expect(onChange).not.toHaveBeenCalled();
    expect(preview()).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));
    await waitFor(() => expect(onChange).toHaveBeenCalledTimes(1));
    const picked = onChange.mock.calls[0]![0] as PickedCover;
    expect(picked.file.type).toBe('image/webp');
    expect(picked.file.name).toBe('portada.webp');
    expect(picked.preview).toMatch(/^data:image\/webp/);
    expect(screen.queryByRole('group', { name: 'Encuadra la portada' })).toBeNull();
    expect(preview()).toHaveAttribute('src', picked.preview);
  });

  it('Cancelar in the cropper leaves the previous value untouched', async () => {
    const initial = { file: png('previa.webp'), preview: 'data:image/webp;base64,AAAA' };
    const onChange = vi.fn();
    render(<Harness initial={initial} onChange={onChange} />);
    await upload(png('nueva.png'));
    await cropperImage();
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    expect(onChange).not.toHaveBeenCalled();
    expect(screen.queryByRole('group', { name: 'Encuadra la portada' })).toBeNull();
    expect(preview()).toHaveAttribute('src', 'data:image/webp;base64,AAAA');
  });

  it('does not open the cropper for an invalid file', async () => {
    render(<Harness onChange={() => {}} />);
    await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['x'], 'doc.pdf', { type: 'application/pdf' }), { applyAccept: false });
    expect(await screen.findByText('La portada debe ser JPG, PNG, WebP o AVIF.')).toBeInTheDocument();
    expect(screen.queryByRole('group', { name: 'Encuadra la portada' })).toBeNull();
  });

  it('restarts the cropper when another file is picked while cropping', async () => {
    render(<Harness onChange={() => {}} />);
    await upload(png('a.png'));
    await cropperImage();
    await upload(png('b.png'));
    expect(screen.getAllByRole('group', { name: 'Encuadra la portada' })).toHaveLength(1);
    fireEvent.load(await cropperImage());
    await userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));
    expect(await screen.findByRole('img', { name: 'Vista previa de la portada' })).toBeInTheDocument();
  });

  it('Quitar still removes the applied cover', async () => {
    const onChange = vi.fn();
    render(<Harness onChange={onChange} />);
    await upload(png());
    fireEvent.load(await cropperImage());
    await userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));
    await screen.findByRole('img', { name: 'Vista previa de la portada' });
    await userEvent.click(screen.getByRole('button', { name: 'Quitar' }));
    expect(onChange).toHaveBeenLastCalledWith(null);
    expect(preview()).toBeNull();
  });

  it('reports when the cropper opens and closes (cancel and apply)', async () => {
    const onCroppingChange = vi.fn();
    render(<Harness onChange={() => {}} onCroppingChange={onCroppingChange} />);
    expect(onCroppingChange).not.toHaveBeenCalledWith(true);
    await upload(png());
    expect(onCroppingChange).toHaveBeenLastCalledWith(true);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    expect(onCroppingChange).toHaveBeenLastCalledWith(false);
    await upload(png());
    expect(onCroppingChange).toHaveBeenLastCalledWith(true);
    fireEvent.load(await cropperImage());
    await userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));
    await waitFor(() => expect(onCroppingChange).toHaveBeenLastCalledWith(false));
  });

  it('moves the focus to Quitar after Aplicar and to the file input after Cancelar', async () => {
    render(<Harness onChange={() => {}} />);
    await upload(png());
    fireEvent.load(await cropperImage());
    await userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Quitar' })).toHaveFocus());
    await upload(png('otra.png'));
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.getByLabelText(/^Portada/)).toHaveFocus());
  });
});
