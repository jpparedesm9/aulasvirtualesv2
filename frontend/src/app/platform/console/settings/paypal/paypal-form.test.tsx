import type { PayPalSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { PayPalForm } from './paypal-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const WEBHOOK_URL = 'https://api.aulasvirtuales.cloud/api/webhooks/paypal';
const configured: PayPalSettings = {
  mode: 'sandbox', configured: true, webhookConfigured: false, webhookUrl: WEBHOOK_URL,
  fields: [
    { key: 'paypal.mode', secret: false, set: true, value: 'sandbox', last4: null },
    { key: 'paypal.client_id', secret: false, set: true, value: 'AbCdEfGh-client-id-000000', last4: null },
    { key: 'paypal.client_secret', secret: true, set: true, value: null, last4: '0000' },
    { key: 'paypal.webhook_id', secret: false, set: false, value: null, last4: null },
    { key: 'paypal.product_id', secret: false, set: false, value: null, last4: null },
  ],
};
const withWebhook: PayPalSettings = {
  ...configured, webhookConfigured: true,
  fields: configured.fields.map((f) => (f.key === 'paypal.webhook_id' ? { ...f, set: true, value: 'WH-OLD-00001' } : f.key === 'paypal.product_id' ? { ...f, set: true, value: 'PROD-OLD' } : f)),
};
const empty: PayPalSettings = {
  mode: 'sandbox', configured: false, webhookConfigured: false, webhookUrl: WEBHOOK_URL,
  fields: configured.fields.map((f) => ({ ...f, set: false, value: null, last4: null })),
};

const problem = (status: number, code: string, detail = 'Demasiadas solicitudes.') => Response.json({ status, code, detail },
  { status, headers: { 'content-type': 'application/problem+json' } });

describe('PayPalForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('masks the secret, shows the webhook URL and the statuses', async () => {
    const { container } = render(<PayPalForm initial={configured} />);
    expect(screen.getByText('••••0000')).toBeInTheDocument();
    const secret = screen.getByLabelText(/^Client Secret/);
    expect(secret).toHaveValue('');
    expect(secret).toHaveAttribute('type', 'password');
    expect(screen.getByText(WEBHOOK_URL)).toBeInTheDocument();
    expect(screen.getByText('Credenciales guardadas')).toBeInTheDocument();
    expect(screen.getByText('Webhook pendiente')).toBeInTheDocument();
    expect(screen.getByRole('radio', { name: /Sandbox/ })).toBeChecked();
    await expectNoA11yViolations(container);
  });

  it('never renders the saved secret value even if the API leaked it', () => {
    const leaky: PayPalSettings = { ...configured, fields: configured.fields.map((f) => (f.secret ? { ...f, value: 'EXPOSED-SECRET-VALUE' } : f)) };
    const { container } = render(<PayPalForm initial={leaky} />);
    expect(container.innerHTML).not.toContain('EXPOSED-SECRET-VALUE');
  });

  it('shows the credentials missing and the webhook ready statuses', () => {
    render(<PayPalForm initial={{ ...empty, webhookConfigured: true }} />);
    expect(screen.getByText('Faltan credenciales')).toBeInTheDocument();
    expect(screen.getByText('Webhook listo')).toBeInTheDocument();
  });

  it('omits untouched webhook and product ids and sends the secret only when typed', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body ?? '{}'))); return Response.json(configured); });
    render(<PayPalForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000' });
    await userEvent.type(screen.getByLabelText(/^Client Secret/), 'new-secret-123456789');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]).toEqual({ mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000', clientSecret: 'new-secret-123456789' });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('sends an empty webhook id only when the admin clears it and omits the untouched product id', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body ?? '{}'))); return Response.json(configured); });
    render(<PayPalForm initial={withWebhook} />);
    expect(screen.getByLabelText(/^ID del webhook/)).toHaveValue('WH-OLD-00001');
    await userEvent.clear(screen.getByLabelText(/^ID del webhook/));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000', webhookId: '' });
  });

  it('does not warn about the environment reset when mode and client id are unchanged', async () => {
    render(<PayPalForm initial={withWebhook} />);
    expect(screen.queryByText(/reinicia el producto/)).not.toBeInTheDocument();
    await userEvent.type(screen.getByLabelText(/^Client Secret/), 'rotated-secret-1234567');
    expect(screen.queryByText(/reinicia el producto/)).not.toBeInTheDocument();
  });

  it('warns and asks for confirmation when the mode changes, then saves with the ids cleared', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => {
      bodies.push(JSON.parse(String(init?.body ?? '{}')));
      return Response.json({ ...withWebhook, mode: 'live', webhookConfigured: false, fields: withWebhook.fields.map((f) => (f.key === 'paypal.mode' ? { ...f, value: 'live' } : f.key === 'paypal.webhook_id' || f.key === 'paypal.product_id' ? { ...f, set: false, value: null } : f)) });
    });
    const { container } = render(<PayPalForm initial={withWebhook} />);
    await userEvent.click(screen.getByRole('radio', { name: /Producción/ }));
    expect(screen.getByText('Con Producción se cobra dinero real.')).toBeInTheDocument();
    expect(screen.getByText(/Cambiar el modo o el Client ID reinicia el producto/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    // el diálogo pide confirmar y todavía no se envió nada
    const dialog = await screen.findByRole('alertdialog');
    expect(bodies).toHaveLength(0);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar y reiniciar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ mode: 'live', clientId: 'AbCdEfGh-client-id-000000', webhookId: '', productId: '' });
    await waitFor(() => expect(dialog).not.toBeInTheDocument());
    expect(await screen.findByText('Webhook pendiente')).toBeInTheDocument();
    expect(screen.getByLabelText(/^ID del webhook/)).toHaveValue('');
    expect(refresh).toHaveBeenCalled();
  });

  it('does not save when the confirmation is cancelled', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(configured));
    render(<PayPalForm initial={withWebhook} />);
    await userEvent.clear(screen.getByLabelText(/^Client ID/));
    await userEvent.type(screen.getByLabelText(/^Client ID/), 'another-client-id-0000');
    expect(screen.getByText(/Cambiar el modo o el Client ID reinicia el producto/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await screen.findByRole('alertdialog');
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
    expect(spy).not.toHaveBeenCalled();
  });

  it('does not ask for confirmation the first time the credentials are saved', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body ?? '{}'))); return Response.json(configured); });
    render(<PayPalForm initial={empty} />);
    await userEvent.type(screen.getByLabelText(/^Client ID/), 'AbCdEfGh-client-id-000000');
    await userEvent.type(screen.getByLabelText(/^Client Secret/), 'secret-123456789012');
    expect(screen.queryByText(/reinicia el producto/)).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
    expect(bodies[0]).toEqual({ mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000', clientSecret: 'secret-123456789012' });
  });

  it('tests the unsaved values and shows the result, clearing it when something changes', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), body: JSON.parse(String(init?.body ?? '{}')) });
      return Response.json({ ok: true, message: 'Credenciales válidas (sandbox)', elapsedMs: 120 });
    });
    render(<PayPalForm initial={configured} />);
    await userEvent.type(screen.getByLabelText(/^Client Secret/), 'unsaved-secret-1234567');
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Correcto \(120 ms\): Credenciales válidas/)).toBeInTheDocument();
    expect(calls[0]).toEqual({ url: '/bff/platform/settings/paypal/test',
      body: { settings: { mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000', clientSecret: 'unsaved-secret-1234567' } } });
    expect(refresh).not.toHaveBeenCalled();
    await userEvent.type(screen.getByLabelText(/^ID de producto/), 'X');
    await waitFor(() => expect(screen.queryByText(/Correcto \(120 ms\)/)).not.toBeInTheDocument());
  });

  it('does not wipe ids saved after the page loaded when only a new secret is saved (stale form)', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body ?? '{}'))); return Response.json(withWebhook); });
    // el formulario se cargó sin producto ni webhook; otra pestaña o un cobro los guardó después
    render(<PayPalForm initial={configured} />);
    await userEvent.type(screen.getByLabelText(/^Client Secret/), 'rotated-secret-1234567');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000', clientSecret: 'rotated-secret-1234567' });
    expect(bodies[0]).not.toHaveProperty('webhookId');
    expect(bodies[0]).not.toHaveProperty('productId');
  });

  it('applies the same rule to the test body: a cleared id travels as blank, an untouched one is omitted', async () => {
    const bodies: { settings: Record<string, unknown> }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => {
      bodies.push(JSON.parse(String(init?.body ?? '{}')));
      return Response.json({ ok: true, message: 'Credenciales válidas (sandbox)', elapsedMs: 10 });
    });
    render(<PayPalForm initial={withWebhook} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]!.settings).toEqual({ mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000' });
    await userEvent.clear(screen.getByLabelText(/^ID de producto/));
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]!.settings).toEqual({ mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000', productId: '' });
  });

  it('does not re-send the webhook id set by «Registrar webhook» on the next save', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      if (String(u).endsWith('/webhook')) return Response.json({ webhookId: 'WHTEST00001', url: WEBHOOK_URL, created: true });
      bodies.push(JSON.parse(String(init?.body ?? '{}')));
      return Response.json(configured);
    });
    render(<PayPalForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Registrar webhook' }));
    await screen.findByText('Webhook registrado: WHTEST00001');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ mode: 'sandbox', clientId: 'AbCdEfGh-client-id-000000' });
  });

  it('shows a failed test', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ok: false, message: 'PayPal rechazó las credenciales', elapsedMs: 80 }));
    render(<PayPalForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Falló \(80 ms\): PayPal rechazó las credenciales/)).toBeInTheDocument();
  });

  it('explains the rate limit of the test (429)', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(429, 'RATE_LIMITED'));
    render(<PayPalForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText('Demasiadas pruebas seguidas. Espera un minuto e inténtalo de nuevo.')).toBeInTheDocument();
  });

  it('registers the webhook and refreshes', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ webhookId: 'WHTEST00001', url: WEBHOOK_URL, created: true }));
    render(<PayPalForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Registrar webhook' }));
    expect(await screen.findByText('Webhook registrado: WHTEST00001')).toBeInTheDocument();
    expect(screen.queryByText(/se reutilizó/)).not.toBeInTheDocument();
    expect(screen.getByText('Webhook listo')).toBeInTheDocument();
    expect(screen.getByLabelText(/^ID del webhook/)).toHaveValue('WHTEST00001');
    expect(refresh).toHaveBeenCalled();
  });

  it('says when the webhook already existed and was reused', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ webhookId: 'WHEXIST0001', url: WEBHOOK_URL, created: false }));
    render(<PayPalForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Registrar webhook' }));
    expect(await screen.findByText('Webhook registrado: WHEXIST0001')).toBeInTheDocument();
    expect(screen.getByText('Ya existía un webhook con esta URL; se reutilizó.')).toBeInTheDocument();
  });

  it('disables the webhook registration until credentials are saved', () => {
    render(<PayPalForm initial={empty} />);
    expect(screen.getByRole('button', { name: 'Registrar webhook' })).toBeDisabled();
    expect(screen.getByText(/Guarda primero el Client ID y el secreto/)).toBeInTheDocument();
  });

  it('shows a toast when the webhook registration fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(502, 'PAYPAL_ERROR', 'PayPal no respondió. Inténtalo de nuevo.'));
    render(<PayPalForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Registrar webhook' }));
    expect(await screen.findByText('PayPal no respondió. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(refresh).not.toHaveBeenCalled();
  });
});
