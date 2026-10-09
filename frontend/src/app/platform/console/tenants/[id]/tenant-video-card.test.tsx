import type { VideoProviderDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantVideoCard } from './tenant-video-card';

const off: VideoProviderDto = { tenantId: 't1', bunnyEnabled: false, bunnyConfigured: true, videoProvider: 'S3', s3MaxVideoBytes: 1_073_741_824 };

describe('TenantVideoCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('explains the choice, shows the destination and turns Bunny on', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...off, bunnyEnabled: true, videoProvider: 'BUNNY' });
    });
    const { container } = render(<TenantVideoCard tenantId="t1" initial={off} />);
    expect(screen.getByRole('heading', { name: 'Vídeo en Bunny Stream' })).toBeInTheDocument();
    expect(screen.getByText('Almacenamiento (S3)')).toBeInTheDocument();
    expect(screen.getByText(/cada vídeo puede pesar hasta 1\.00 GB/)).toBeInTheDocument();      // el tope viene del backend, no está fijo en el texto
    await expectNoA11yViolations(container);
    const toggle = screen.getByRole('switch', { name: 'Subir los vídeos nuevos de esta institución a Bunny Stream' });
    expect(toggle).toHaveAccessibleDescription(/Los vídeos ya subidos no se mueven/);
    await userEvent.click(toggle);
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/video-provider', method: 'PUT', body: { bunnyEnabled: true } }));
    expect(await screen.findByText('Bunny Stream', { selector: '[data-tone]' })).toBeInTheDocument();
    expect(screen.getByRole('switch')).toBeChecked();
  });

  // Por texto y no por rol: el proveedor de toasts de renderWithProviders puede tener sus propias regiones status/alert.
  it('warns when Bunny is not configured', () => {
    render(<TenantVideoCard tenantId="t1" initial={{ ...off, bunnyEnabled: true, bunnyConfigured: false }} />);
    expect(screen.getByText(/Bunny Stream no está configurado en la plataforma/).closest('[data-tone]')).toHaveAttribute('data-tone', 'warning');
    expect(screen.getByText(/Ajustes → Vídeo \(Bunny\)/)).toBeInTheDocument();                    // mismo nombre que el menú de la consola
    expect(screen.getByText('Almacenamiento (S3)')).toBeInTheDocument();
  });

  it('keeps the previous state and says so when saving fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 500, code: 'INTERNAL_ERROR' }, { status: 500 }));
    render(<TenantVideoCard tenantId="t1" initial={off} />);
    await userEvent.click(screen.getByRole('switch'));
    expect(await screen.findByText(/No se pudo guardar el cambio/)).toBeInTheDocument();
    expect(screen.getByRole('switch')).not.toBeChecked();
  });

  it('shows a load error when the settings could not be read', () => {
    render(<TenantVideoCard tenantId="t1" initial={null} />);
    expect(screen.getByText(/No se pudo cargar la configuración de vídeo/)).toBeInTheDocument();
    expect(screen.queryByRole('switch')).toBeNull();
  });
});
