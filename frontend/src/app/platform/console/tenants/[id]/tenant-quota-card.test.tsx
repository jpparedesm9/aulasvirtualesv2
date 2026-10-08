import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantQuotaCard } from './tenant-quota-card';

const initial = { tenantId: 't1', fileBytesLimit: null, maxFileBytes: null, effectiveFileBytesLimit: 5_368_709_120, effectiveMaxFileBytes: 209_715_200, fileBytesUsed: 1_073_741_824,
  videoBytesLimit: null, maxVideoBytes: null, effectiveVideoBytesLimit: 53_687_091_200, effectiveMaxVideoBytes: 2_147_483_648, videoBytesUsed: 10_737_418_240 };

describe('TenantQuotaCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows usage and saves overrides, empty meaning the default', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ ...initial, fileBytesLimit: 2_147_483_648, effectiveFileBytesLimit: 2_147_483_648 });
    });
    const { container } = render(<TenantQuotaCard tenantId="t1" initial={initial} />);
    expect(screen.getByRole('meter', { name: 'Espacio de archivos en uso' })).toHaveAttribute('aria-valuetext', '1.00 GB de 5.00 GB');
    await expectNoA11yViolations(container);
    await userEvent.type(screen.getByRole('textbox', { name: /Espacio total de archivos/ }), '2048');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/tenants/t1/quota', body: { fileBytesLimit: 2_147_483_648, maxFileBytes: null } }));
    expect(await screen.findByRole('meter', { name: 'Espacio de archivos en uso' })).toHaveAttribute('aria-valuetext', '1.00 GB de 2.00 GB');
  });

  it('muestra un aviso de error, sin formulario, cuando no se pudo cargar la cuota', async () => {
    const { container } = render(<TenantQuotaCard tenantId="t1" initial={null} />);
    expect(screen.getByRole('alert')).toHaveTextContent('No se pudo cargar la cuota de esta institución.');
    expect(screen.queryByRole('button', { name: 'Guardar' })).toBeNull();
    await expectNoA11yViolations(container);
  });
});
