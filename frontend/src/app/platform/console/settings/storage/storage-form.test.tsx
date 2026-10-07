import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import type { StorageSettings } from '@/lib/api/types';
import { StorageForm } from './storage-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const initial: StorageSettings = {
  configured: true,
  fields: [
    { key: 'storage.r2.endpoint', secret: false, set: true, value: 'https://acct.r2.cloudflarestorage.com', last4: null },
    { key: 'storage.r2.region', secret: false, set: true, value: 'auto', last4: null },
    { key: 'storage.r2.bucket', secret: false, set: true, value: 'aulas', last4: null },
    { key: 'storage.r2.access_key', secret: true, set: true, value: null, last4: '7890' },
    { key: 'storage.r2.secret_key', secret: true, set: false, value: null, last4: null },
    { key: 'storage.r2.public_base_url', secret: false, set: false, value: null, last4: null },
  ],
};
const ORIGINS = 'https://acct.r2.cloudflarestorage.com https://s3.aulasvirtuales.cloud';

describe('StorageForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('shows saved secrets only as a masked placeholder', () => {
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    expect(screen.getByLabelText(/Access key/)).toHaveAttribute('placeholder', '••••7890');
    expect(screen.getByLabelText(/Access key/)).toHaveValue('');
    expect(screen.getByLabelText(/Secret key/)).toHaveAttribute('placeholder', '');
  });

  it('saves the plain fields and leaves blank secrets out of the request', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ endpoint: 'https://acct.r2.cloudflarestorage.com', region: 'auto', bucket: 'aulas', publicBaseUrl: '' });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('sends a secret only when the administrator types one', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.type(screen.getByLabelText(/Secret key/), 'new-secret-value-1');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]!.secretKey).toBe('new-secret-value-1');
    expect(bodies[0]).not.toHaveProperty('accessKey');
  });

  it('disables browser autofill of saved passwords on the secret inputs', () => {
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    expect(screen.getByLabelText(/Access key/)).toHaveAttribute('autocomplete', 'new-password');
    expect(screen.getByLabelText(/Secret key/)).toHaveAttribute('autocomplete', 'new-password');
  });

  it('clears the secret inputs after a successful save', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(initial));
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.type(screen.getByLabelText(/Access key/), 'AKIA-new-access-1');
    await userEvent.type(screen.getByLabelText(/Secret key/), 'new-secret-value-1');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    expect(screen.getByLabelText(/Access key/)).toHaveValue('');
    expect(screen.getByLabelText(/Secret key/)).toHaveValue('');
    expect(screen.getByLabelText(/Bucket/)).toHaveValue('aulas');
  });

  it('reports a successful connection test with its timing', async () => {
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u) => { urls.push(String(u)); return Response.json({ ok: true, step: 'done', message: 'Conexión correcta', elapsedMs: 42 }); });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText('Conexión correcta (42 ms)')).toBeInTheDocument();
    expect(urls[0]).toBe('/bff/platform/settings/storage/test');
  });

  it('reports the failing step of a connection test', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ ok: false, step: 'put', message: 'HTTP 403 SignatureDoesNotMatch', elapsedMs: 7 }));
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText('Falló en el paso «put»: HTTP 403 SignatureDoesNotMatch')).toBeInTheDocument();
  });

  it('copies the STORAGE_ORIGINS value for the public Worker', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    expect(screen.getByText(ORIGINS)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Copiar' }));
    expect(writeText).toHaveBeenCalledWith(ORIGINS);
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<StorageForm initial={initial} origins={ORIGINS} />);
    await expectNoA11yViolations(container);
  });
});
