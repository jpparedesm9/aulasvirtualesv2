import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { BrandUploader } from './brand-uploader';

const png = (size = 3) => new File([new Uint8Array(size)], 'logo.png', { type: 'image/png' });

describe('BrandUploader', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('rejects files over 1 MB or of an unsupported type without calling the API', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    const user = userEvent.setup({ applyAccept: false });
    render(<BrandUploader logo={null} favicon={null} onLogoChange={vi.fn()} onFaviconChange={vi.fn()} />);
    const input = screen.getByLabelText('Subir imagen · Logotipo');
    await user.upload(input, png(1_048_577));
    expect(await screen.findByText('La imagen supera 1 MB')).toBeInTheDocument();
    await user.upload(input, new File(['x'], 'a.pdf', { type: 'application/pdf' }));
    expect(await screen.findByText('Formato no admitido')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it('uploads a PNG as PUBLIC and reports the asset with its URL; remove clears it', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      if (url.endsWith('/bff/tenant/assets/uploads')) { bodies.push(JSON.parse(String(init?.body))); return Response.json({ assetId: 'a1', uploadUrl: 'https://s3.test/x', headers: { 'Content-Type': 'image/png' }, expiresAt: 'x' }); }
      if (url.startsWith('https://s3.test/')) return new Response(null, { status: 200 });
      return Response.json({ id: 'a1', url: 'https://s3.test/x/a1', status: 'READY' });
    });
    const onLogoChange = vi.fn();
    render(<BrandUploader logo={{ assetId: 'old', url: null }} favicon={null} onLogoChange={onLogoChange} onFaviconChange={vi.fn()} />);
    await userEvent.upload(screen.getByLabelText('Subir imagen · Logotipo'), png());
    await waitFor(() => expect(onLogoChange).toHaveBeenCalledWith({ assetId: 'a1', url: 'https://s3.test/x/a1' }));
    expect(bodies[0]).toEqual({ filename: 'logo.png', contentType: 'image/png', sizeBytes: 3, visibility: 'PUBLIC' });
    await userEvent.click(screen.getByRole('button', { name: 'Quitar' }));
    expect(onLogoChange).toHaveBeenLastCalledWith(null);
  });

  it('shows an error when the upload fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 500, code: 'X' }, { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    render(<BrandUploader logo={null} favicon={null} onLogoChange={vi.fn()} onFaviconChange={vi.fn()} />);
    await userEvent.upload(screen.getByLabelText('Subir imagen · Favicon'), png());
    expect(await screen.findByText('No se pudo subir la imagen')).toBeInTheDocument();
  });
});
