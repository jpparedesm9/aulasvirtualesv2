import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import type { StorageProbeResult, StorageSettings } from '@/lib/api/types';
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
const withPathStyle = (value: string | null): StorageSettings => ({
  ...initial,
  fields: [...initial.fields, { key: 'storage.r2.path_style', secret: false, set: value !== null, value, last4: null }],
});
const STEP_IDS = ['roundtrip', 'range', 'list-delete', 'multipart', 'presigned', 'conditional-put', 'copy', 'cors'] as const;
const probe = (over: Partial<StorageProbeResult> = {}): StorageProbeResult => ({
  ok: true, conditionalPut: true, elapsedMs: 900,
  steps: STEP_IDS.map((step, i) => ({ step, required: step !== 'cors' && step !== 'conditional-put', outcome: 'OK' as const, message: null, elapsedMs: 10 + i })),
  ...over,
});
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
    expect(bodies[0]).toEqual({ endpoint: 'https://acct.r2.cloudflarestorage.com', region: 'auto', bucket: 'aulas', publicBaseUrl: '', pathStyle: 'on' });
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
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u) => { urls.push(String(u)); return Response.json(probe()); });
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText('Conexión correcta (900 ms)')).toBeInTheDocument();
    expect(urls[0]).toBe('/bff/platform/settings/storage/test');
  });

  it('reports a failed connection test as a danger summary with the failing step', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(probe({
      ok: false, steps: [{ step: 'roundtrip', required: true, outcome: 'FAILED', message: 'HTTP 403 SignatureDoesNotMatch', elapsedMs: 7 }],
    })));
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    const row = (await screen.findAllByRole('listitem')).find((li) => li.getAttribute('data-step') === 'roundtrip')!;
    expect(row).toHaveAttribute('data-tone', 'danger');
    expect(row).toHaveTextContent('falló: HTTP 403 SignatureDoesNotMatch');
    expect(screen.getByRole('alert')).toHaveTextContent('La conexión no pasó la prueba');
  });

  it('envía pathStyle on/off según el control', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(String(_u).endsWith('/test') ? probe() : initial); });
    render(<StorageForm initial={withPathStyle('on')} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('switch', { name: 'Estilo de ruta' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]!.pathStyle).toBe('off');
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]!.pathStyle).toBe('off');
  });

  it('tras «Probar» lista los ocho pasos con su estado y tiempo', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(probe()));
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    const items = await screen.findAllByRole('listitem');
    const steps = items.filter((li) => li.hasAttribute('data-step'));
    expect(steps).toHaveLength(8);
    expect(steps.map((li) => li.getAttribute('data-step'))).toEqual([...STEP_IDS]);
    expect(steps[0]).toHaveTextContent('Escribir, leer y borrar');
    expect(steps[0]).toHaveTextContent('correcto');
    expect(steps[0]).toHaveTextContent('10 ms');
    expect(steps[7]).toHaveTextContent('CORS del bucket');
    expect(steps[7]).toHaveTextContent('17 ms');
  });

  it('marca como aviso, no como error, la escritura condicional no soportada', async () => {
    const result = probe();
    result.conditionalPut = false;
    result.steps = result.steps.map((s) => (s.step === 'conditional-put' ? { ...s, outcome: 'UNSUPPORTED' as const } : s));
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(result));
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    const row = (await screen.findAllByRole('listitem')).find((li) => li.getAttribute('data-step') === 'conditional-put')!;
    expect(row).toHaveAttribute('data-tone', 'warning');
    expect(row).toHaveTextContent('no soportado');
    expect(row).not.toHaveTextContent('falló');
    expect(row).toHaveTextContent('Sin escritura condicional, una URL de subida puede reutilizarse durante 10 minutos.');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('un guardado rechazado muestra el paso que falló y no muestra «guardado»', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(
      JSON.stringify({ status: 422, code: 'VALIDATION', detail: 'The store failed a required check', step: 'multipart' }),
      { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('No se guardó: el almacén no pasó «Subida multiparte».')).toBeInTheDocument();
    expect(screen.queryByText('Almacenamiento guardado')).not.toBeInTheDocument();
    expect(refresh).not.toHaveBeenCalled();
  });

  it('el control de estilo de ruta parte del valor guardado; sin valor, activado', () => {
    const { unmount } = render(<StorageForm initial={withPathStyle('off')} origins={ORIGINS} />);
    expect(screen.getByRole('switch', { name: 'Estilo de ruta' })).toHaveAttribute('aria-checked', 'false');
    unmount();
    render(<StorageForm initial={initial} origins={ORIGINS} />);
    expect(screen.getByRole('switch', { name: 'Estilo de ruta' })).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByRole('switch', { name: 'Estilo de ruta' })).toHaveAccessibleDescription(/bucket va en la ruta/);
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
