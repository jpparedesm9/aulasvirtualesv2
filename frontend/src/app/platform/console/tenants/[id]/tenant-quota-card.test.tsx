import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantQuotaCard } from './tenant-quota-card';

const initial = { tenantId: 't1', fileBytesLimit: null, maxFileBytes: null, effectiveFileBytesLimit: 5_368_709_120, effectiveMaxFileBytes: 209_715_200, fileBytesUsed: 1_073_741_824,
  videoBytesLimit: null, maxVideoBytes: null, effectiveVideoBytesLimit: 21_474_836_480, effectiveMaxVideoBytes: 1_073_741_824, videoBytesUsed: 10_737_418_240 };

describe('TenantQuotaCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows file and video usage and saves overrides, empty meaning the default', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...initial, videoBytesLimit: 32_212_254_720, effectiveVideoBytesLimit: 32_212_254_720 });
    });
    const { container } = render(<TenantQuotaCard tenantId="t1" initial={initial} />);
    expect(screen.getByRole('meter', { name: 'Espacio de archivos en uso' })).toHaveAttribute('aria-valuetext', '1.00 GB de 5.00 GB');
    expect(screen.getByRole('meter', { name: 'Espacio de vídeo en uso' })).toHaveAttribute('aria-valuetext', '10.00 GB de 20.00 GB');
    await expectNoA11yViolations(container);
    await userEvent.type(screen.getByRole('textbox', { name: /Espacio total de vídeo/ }), '30720');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/quota',
      body: { fileBytesLimit: null, maxFileBytes: null, videoBytesLimit: 32_212_254_720, maxVideoBytes: null } }));
    expect(await screen.findByRole('meter', { name: 'Espacio de vídeo en uso' })).toHaveAttribute('aria-valuetext', '10.00 GB de 30.00 GB');
  });

  it('sends all four fields so saving does not erase the existing video overrides', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...initial });
    });
    const withVideo = { ...initial, videoBytesLimit: 21_474_836_480, maxVideoBytes: 1_073_741_824 };
    render(<TenantQuotaCard tenantId="t1" initial={withVideo} />);
    expect(screen.getByRole('textbox', { name: /Espacio total de vídeo/ })).toHaveValue('20480');
    expect(screen.getByRole('textbox', { name: /Tamaño máximo por vídeo/ })).toHaveValue('1024');
    await userEvent.type(screen.getByRole('textbox', { name: /Espacio total de archivos/ }), '2048');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/quota',
      body: { fileBytesLimit: 2_147_483_648, maxFileBytes: null, videoBytesLimit: 21_474_836_480, maxVideoBytes: 1_073_741_824 } }));
  });

  it('resends the original bytes of an override that is not a multiple of MiB when its field is untouched', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...initial });
    });
    render(<TenantQuotaCard tenantId="t1" initial={{ ...initial, maxVideoBytes: 1_500_000_000 }} />);
    await userEvent.type(screen.getByRole('textbox', { name: /Espacio total de archivos/ }), '2048');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/quota',
      body: { fileBytesLimit: 2_147_483_648, maxFileBytes: null, videoBytesLimit: null, maxVideoBytes: 1_500_000_000 } }));
  });

  it('rejects an invalid value without calling the backend', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    render(<TenantQuotaCard tenantId="t1" initial={initial} />);
    await userEvent.type(screen.getByRole('textbox', { name: /Tamaño máximo por vídeo/ }), '0');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(screen.getByText('Escribe un número entero mayor que cero.')).toBeInTheDocument();
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('muestra un aviso de error, sin formulario, cuando no se pudo cargar la cuota', async () => {
    const { container } = render(<TenantQuotaCard tenantId="t1" initial={null} />);
    expect(screen.getByRole('alert')).toHaveTextContent('No se pudo cargar la cuota de esta institución.');
    expect(screen.queryByRole('button', { name: 'Guardar' })).toBeNull();
    await expectNoA11yViolations(container);
  });
});
