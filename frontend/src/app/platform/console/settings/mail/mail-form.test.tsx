import type { MailSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { MailForm } from './mail-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const brevo: MailSettings = {
  provider: 'brevo', configured: true, missing: [],
  fields: [
    { key: 'mail.provider', secret: false, set: true, value: 'brevo', last4: null },
    { key: 'mail.from_address', secret: false, set: true, value: 'no-reply@aulasvirtuales.cloud', last4: null },
    { key: 'mail.from_name', secret: false, set: true, value: 'Aulas Virtuales', last4: null },
    { key: 'mail.reply_to', secret: false, set: false, value: null, last4: null },
    { key: 'mail.brevo.api_key', secret: true, set: true, value: null, last4: '0000' },
    { key: 'mail.cloudflare.account_id', secret: false, set: false, value: null, last4: null },
    { key: 'mail.cloudflare.api_token', secret: true, set: false, value: null, last4: null },
  ],
};
const logOnly: MailSettings = {
  provider: 'log', configured: false, missing: [],
  fields: brevo.fields.map((f) => ({ ...f, set: false, value: null, last4: null })),
};

describe('MailForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('proposes Cloudflare and noreply@aulasvirtuales.cloud when nothing is saved', async () => {
    const { container } = render(<MailForm initial={logOnly} />);
    expect(screen.getByRole('radio', { name: /Cloudflare/ })).toBeChecked();
    expect(screen.getByLabelText(/^Dirección del remitente/)).toHaveValue('noreply@aulasvirtuales.cloud');
    expect(screen.getByLabelText(/^Id de cuenta de Cloudflare/)).toBeInTheDocument();
    expect(screen.getByLabelText(/^Token API de Cloudflare/)).toHaveAttribute('type', 'password');
    expect(screen.getByText('Cómo preparar Cloudflare Email Sending')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('saves Cloudflare with the account id and the token only when typed', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(logOnly); });
    render(<MailForm initial={logOnly} />);
    await userEvent.type(screen.getByLabelText(/^Id de cuenta de Cloudflare/), '9f2195939eccc3a8be1a44f6f3427f83');
    await userEvent.type(screen.getByLabelText(/^Token API de Cloudflare/), 'cf-token-1234567890');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ provider: 'cloudflare', fromAddress: 'noreply@aulasvirtuales.cloud', fromName: '', replyTo: '',
      cloudflareAccountId: '9f2195939eccc3a8be1a44f6f3427f83', cloudflareApiToken: 'cf-token-1234567890' });
  });

  it('shows the Cloudflare status label', () => {
    render(<MailForm initial={{ ...brevo, provider: 'cloudflare' }} />);
    expect(screen.getByText('Enviando por Cloudflare Email Sending')).toBeInTheDocument();
  });

  it('warns about log-only mode and hides the Brevo key until Brevo is chosen', async () => {
    const { container } = render(<MailForm initial={logOnly} />);
    expect(screen.getByText(/Modo solo registro/)).toBeInTheDocument();
    expect(screen.queryByLabelText(/^Clave API de Brevo/)).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('radio', { name: /Brevo/ }));
    expect(screen.getByLabelText(/^Clave API de Brevo/)).toHaveAttribute('type', 'password');
    await expectNoA11yViolations(container);
  });

  it('never renders the saved key, only its last four characters', () => {
    const leaky: MailSettings = { ...brevo, fields: brevo.fields.map((f) => (f.key === 'mail.brevo.api_key' ? { ...f, value: 'xkeysib-leaked' } : f)) };
    const { container } = render(<MailForm initial={leaky} />);
    const key = screen.getByLabelText(/^Clave API de Brevo/);
    expect(key).toHaveValue('');
    expect(key).toHaveAttribute('autocomplete', 'new-password');
    expect(key).toHaveAttribute('placeholder', '••••0000');
    expect(container.innerHTML).not.toContain('xkeysib-leaked');
    expect(screen.getByText('Enviando por Brevo')).toBeInTheDocument();
  });

  it('saves the plain fields and the key only when typed', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(brevo); });
    render(<MailForm initial={brevo} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ provider: 'brevo', fromAddress: 'no-reply@aulasvirtuales.cloud', fromName: 'Aulas Virtuales', replyTo: '', cloudflareAccountId: '' });
    await userEvent.type(screen.getByLabelText(/^Clave API de Brevo/), 'xkeysib-nueva-1234567');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]).toMatchObject({ brevoApiKey: 'xkeysib-nueva-1234567' });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('marks the missing fields when the backend rejects an incomplete provider', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(
      { status: 422, code: 'VALIDATION', detail: 'La solicitud contiene datos inválidos.', missing: ['mail.from_address', 'mail.brevo.api_key'] },
      { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<MailForm initial={logOnly} />);
    await userEvent.click(screen.getByRole('radio', { name: /Brevo/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findAllByText('Obligatorio para este proveedor')).toHaveLength(2);
  });

  it('tests the proposed values and can send a test message', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), body: JSON.parse(String(init?.body)) });
      return Response.json({ ok: true, step: 'done', message: 'Clave API de Brevo válida', elapsedMs: 42 });
    });
    render(<MailForm initial={brevo} />);
    expect(screen.getByRole('button', { name: 'Enviar correo de prueba' })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Correcto \(42 ms\): Clave API de Brevo válida/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText(/^Enviar un correo de prueba a/), 'ops@example.test');
    await userEvent.click(screen.getByRole('button', { name: 'Enviar correo de prueba' }));
    await waitFor(() => expect(calls).toHaveLength(2));
    expect(calls[0]).toEqual({ url: '/bff/platform/settings/mail/test',
      body: { settings: { provider: 'brevo', fromAddress: 'no-reply@aulasvirtuales.cloud', fromName: 'Aulas Virtuales', replyTo: '', cloudflareAccountId: '' } } });
    expect(calls[1]!.body).toMatchObject({ sendTo: 'ops@example.test' });
    expect(refresh).not.toHaveBeenCalled();
  });

  it('shows a failed test with its step', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(
      { ok: false, step: 'verify', message: 'Brevo rechazó la clave API o la IP del servidor no está autorizada (HTTP 401)', elapsedMs: 80 }));
    render(<MailForm initial={brevo} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Falló en el paso «verify»: Brevo rechazó la clave API/)).toBeInTheDocument();
  });

  it('shows a fixed message when the server rejects the test recipient', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(
      { status: 422, code: 'VALIDATION', detail: 'La solicitud contiene datos inválidos.' }, { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<MailForm initial={brevo} />);
    await userEvent.type(screen.getByLabelText(/^Enviar un correo de prueba a/), 'no-es-una-direccion');
    await userEvent.click(screen.getByRole('button', { name: 'Enviar correo de prueba' }));
    expect(await screen.findByText('Dirección de correo no válida')).toBeInTheDocument();
  });

  it('clears a stale test result when the form changes', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ok: true, step: 'done', message: 'Clave API de Brevo válida', elapsedMs: 42 }));
    render(<MailForm initial={brevo} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Correcto \(42 ms\)/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText(/^Nombre del remitente/), 'X');
    await waitFor(() => expect(screen.queryByText(/Correcto \(42 ms\)/)).not.toBeInTheDocument());
  });

  it('lists the missing settings of an incomplete saved provider', () => {
    render(<MailForm initial={{ ...brevo, configured: false, missing: ['mail.brevo.api_key'] }} />);
    expect(screen.getByText('Falta configurar: Clave API de Brevo. Mientras tanto los correos fallan.')).toBeInTheDocument();
  });
});
