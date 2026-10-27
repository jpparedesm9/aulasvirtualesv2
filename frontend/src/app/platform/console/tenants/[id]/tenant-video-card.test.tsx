import type { VideoProviderDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantVideoCard } from './tenant-video-card';

const base: VideoProviderDto = {
  tenantId: 't1', videoProvider: null, effectiveProvider: 'S3', bunnyConfigured: true, videoServiceConfigured: true,
  s3MaxVideoBytes: 1_073_741_824, videoServiceMaxVideoBytes: 5_368_709_120,
};

describe('TenantVideoCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('offers the four options, shows the effective provider and the technical limit from the backend', async () => {
    const { container } = render(<TenantVideoCard tenantId="t1" initial={base} />);
    expect(screen.getByRole('heading', { name: 'Proveedor de vídeo' })).toBeInTheDocument();
    expect(screen.getByText('Almacenamiento (S3)', { selector: '[data-tone]' })).toBeInTheDocument();
    expect(screen.getByText(/cada vídeo puede pesar hasta 1\.00 GB/)).toBeInTheDocument();
    expect(screen.getByText(/hasta 5\.00 GB/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('combobox', { name: 'Proveedor de los vídeos nuevos' }));
    expect(screen.getByRole('option', { name: 'Por defecto de la plataforma (Almacenamiento (S3))' })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: 'Almacenamiento (S3)' })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: 'Bunny Stream' })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: 'Servicio de vídeo' })).toBeInTheDocument();
  });

  it('saves the chosen provider and updates the badge from the response', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...base, videoProvider: 'VIDEO_SERVICE', effectiveProvider: 'VIDEO_SERVICE' });
    });
    render(<TenantVideoCard tenantId="t1" initial={base} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Proveedor de los vídeos nuevos' }));
    await userEvent.click(screen.getByRole('option', { name: 'Servicio de vídeo' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/video-provider', method: 'PUT', body: { videoProvider: 'VIDEO_SERVICE' } }));
    expect(await screen.findByText('Servicio de vídeo', { selector: '[data-tone]' })).toBeInTheDocument();
  });

  it('sends videoProvider null when going back to the platform default', async () => {
    const calls: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { calls.push(JSON.parse(String(init?.body))); return Response.json(base); });
    render(<TenantVideoCard tenantId="t1" initial={{ ...base, videoProvider: 'BUNNY', effectiveProvider: 'BUNNY' }} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Proveedor de los vídeos nuevos' }));
    await userEvent.click(screen.getByRole('option', { name: /^Por defecto de la plataforma/ }));
    await waitFor(() => expect(calls).toEqual([{ videoProvider: null }]));
  });

  // Por texto y no por rol: el proveedor de toasts de renderWithProviders puede tener sus propias regiones status/alert.
  it('warns when the chosen provider is not configured', () => {
    render(<TenantVideoCard tenantId="t1" initial={{ ...base, videoProvider: 'VIDEO_SERVICE', videoServiceConfigured: false }} />);
    expect(screen.getByText(/El servicio de vídeo no está configurado en la plataforma/).closest('[data-tone]')).toHaveAttribute('data-tone', 'warning');
    expect(screen.getByText(/Ajustes → Servicio de vídeo/)).toBeInTheDocument();
  });

  it('warns about Bunny not configured and stays quiet when the default is used', () => {
    const { unmount } = render(<TenantVideoCard tenantId="t1" initial={{ ...base, videoProvider: 'BUNNY', bunnyConfigured: false }} />);
    expect(screen.getByText(/Bunny Stream no está configurado en la plataforma/).closest('[data-tone]')).toHaveAttribute('data-tone', 'warning');
    expect(screen.getByText(/Ajustes → Vídeo \(Bunny\)/)).toBeInTheDocument();
    unmount();
    render(<TenantVideoCard tenantId="t1" initial={{ ...base, bunnyConfigured: false, videoServiceConfigured: false }} />);
    expect(screen.queryByText(/no está configurado/)).toBeNull();
  });

  it('keeps the previous state and says so when saving fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 500, code: 'INTERNAL_ERROR' }, { status: 500 }));
    render(<TenantVideoCard tenantId="t1" initial={base} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Proveedor de los vídeos nuevos' }));
    await userEvent.click(screen.getByRole('option', { name: 'Bunny Stream' }));
    expect(await screen.findByText(/No se pudo guardar el cambio/)).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Proveedor de los vídeos nuevos' })).toHaveTextContent('Por defecto de la plataforma');
  });

  it('shows a load error when the settings could not be read', () => {
    render(<TenantVideoCard tenantId="t1" initial={null} />);
    expect(screen.getByText(/No se pudo cargar la configuración de vídeo/)).toBeInTheDocument();
    expect(screen.queryByRole('combobox')).toBeNull();
  });
});
