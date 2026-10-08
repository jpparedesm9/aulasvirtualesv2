import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { QuotaDefaultsForm } from './quota-defaults-form';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn() }) }));

describe('QuotaDefaultsForm', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('edits the four defaults in MiB and sends bytes', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({ fileBytesLimit: 1_073_741_824, maxFileBytes: 209_715_200, videoBytesLimit: 107_374_182_400, maxVideoBytes: 5_368_709_120 });
    });
    const { container } = render(<QuotaDefaultsForm initial={{ fileBytesLimit: 5_368_709_120, maxFileBytes: 209_715_200, videoBytesLimit: 53_687_091_200, maxVideoBytes: 5_368_709_120 }} />);
    const limit = screen.getByRole('textbox', { name: /Espacio total de archivos/ });
    const video = screen.getByRole('textbox', { name: /Espacio total de vídeo/ });
    expect(limit).toHaveValue('5120');
    expect(video).toHaveValue('51200');
    await expectNoA11yViolations(container);
    await userEvent.clear(video);
    await userEvent.type(video, '0');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(screen.getByText('Escribe un número entero mayor que cero.')).toBeInTheDocument();
    expect(calls).toHaveLength(0);
    await userEvent.clear(limit);
    await userEvent.type(limit, '1024');
    await userEvent.clear(video);
    await userEvent.type(video, '102400');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/material/quota-defaults',
      body: { fileBytesLimit: 1_073_741_824, maxFileBytes: 209_715_200, videoBytesLimit: 107_374_182_400, maxVideoBytes: 5_368_709_120 } }));
  });

  it('resends the original bytes of an untouched default that is not a multiple of MiB', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return Response.json({});
    });
    render(<QuotaDefaultsForm initial={{ fileBytesLimit: 5_368_709_120, maxFileBytes: 209_715_200, videoBytesLimit: 53_687_091_200, maxVideoBytes: 1_500_000_000 }} />);
    const limit = screen.getByRole('textbox', { name: /Espacio total de archivos/ });
    await userEvent.clear(limit);
    await userEvent.type(limit, '1024');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/platform/material/quota-defaults',
      body: { fileBytesLimit: 1_073_741_824, maxFileBytes: 209_715_200, videoBytesLimit: 53_687_091_200, maxVideoBytes: 1_500_000_000 } }));
  });
});
