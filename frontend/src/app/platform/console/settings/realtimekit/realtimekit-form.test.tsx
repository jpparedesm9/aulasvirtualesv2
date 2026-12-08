import type { RealtimeKitSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { RealtimeKitForm } from './realtimekit-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const ACCOUNT = '0123456789abcdef0123456789abcdef';
const APP = '3f2b8c1e-9a4d-4e7b-8c11-0a1b2c3d4e5f';
const WEBHOOK = 'https://api.aulasvirtuales.cloud/api/webhooks/realtimekit';
const initial: RealtimeKitSettings = {
  configured: true, webhookUrl: WEBHOOK,
  fields: [
    { key: 'meetings.realtimekit.account_id', secret: false, set: true, value: ACCOUNT, last4: null },
    { key: 'meetings.realtimekit.app_id', secret: false, set: true, value: APP, last4: null },
    { key: 'meetings.realtimekit.api_token', secret: true, set: true, value: null, last4: '9f3a' },
    { key: 'meetings.realtimekit.inbox_bucket', secret: false, set: true, value: 'rtk-inbox', last4: null },
    { key: 'meetings.realtimekit.inbox_access_key', secret: true, set: true, value: null, last4: '1111' },
    { key: 'meetings.realtimekit.inbox_secret_key', secret: true, set: false, value: null, last4: null },
    { key: 'meetings.realtimekit.preset_host', secret: false, set: true, value: 'group_call_host', last4: null },
    { key: 'meetings.realtimekit.preset_participant', secret: false, set: false, value: null, last4: null },
  ],
};
const problem = (status: number, body: Record<string, unknown>) =>
  Response.json({ status, ...body }, { status, headers: { 'content-type': 'application/problem+json' } });

describe('RealtimeKitForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('masks saved secrets with the last four characters and never renders their value', async () => {
    const leaky: RealtimeKitSettings = { ...initial, fields: initial.fields.map((f) => (f.key.endsWith('api_token') ? { ...f, value: 'leaked-secret-value' } : f)) };
    const { container } = render(<RealtimeKitForm initial={leaky} />);
    for (const name of [/^Token de la API/, /^Clave de acceso de la bandeja/, /^Clave secreta de la bandeja/]) {
      const input = screen.getByLabelText(name);
      expect(input).toHaveAttribute('type', 'password');
      expect(input).toHaveValue('');
    }
    expect(screen.getByLabelText(/^Token de la API/)).toHaveAttribute('placeholder', '••••9f3a');
    expect(screen.getByLabelText(/^Clave secreta de la bandeja/)).toHaveAttribute('placeholder', '');
    expect(container.innerHTML).not.toContain('leaked-secret-value');
    expect(screen.getByLabelText(/^Id de la cuenta/)).toHaveValue(ACCOUNT);
    expect(screen.getByLabelText(/^Id de la app/)).toHaveValue(APP);
    await expectNoA11yViolations(container);
  });

  it('saves only typed secrets', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Clave secreta de la bandeja/), 's'.repeat(40));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({
      accountId: ACCOUNT, appId: APP, inboxBucket: 'rtk-inbox', presetHost: 'group_call_host', presetParticipant: '',
      inboxSecretKey: 's'.repeat(40),
    });
    expect(bodies[0]).not.toHaveProperty('apiToken');
    expect(bodies[0]).not.toHaveProperty('inboxAccessKey');
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    expect(screen.getByLabelText(/^Clave secreta de la bandeja/)).toHaveValue('');
  });

  it('blank non-secret clears the setting (sends empty string)', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.clear(screen.getByLabelText(/^Bucket de la bandeja/));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toMatchObject({ inboxBucket: '' });
  });

  it('rejects malformed values before sending anything', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(initial));
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.clear(screen.getByLabelText(/^Id de la cuenta/));
    await userEvent.type(screen.getByLabelText(/^Id de la cuenta/), 'no-es-hex');
    await userEvent.type(screen.getByLabelText(/^Token de la API/), 'con espacio');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText(/32 caracteres hexadecimales/)).toBeInTheDocument();
    expect(screen.getByText(/sin espacios/)).toBeInTheDocument();
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('maps the 422 field to the matching form field', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(422, { code: 'error.validation', detail: 'id de app de RealtimeKit no válido (uuid)', field: 'meetings.realtimekit.app_id' }));
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    const input = await screen.findByLabelText(/^Id de la app/);
    await waitFor(() => expect(input).toHaveAccessibleDescription(/id de app de RealtimeKit no válido/));
    expect(input).toBeInvalid();
    expect(refresh).not.toHaveBeenCalled();
  });

  it('falls back to a form error when the 422 has no known field', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(422, { code: 'error.validation', detail: 'algo no válido' }));
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('algo no válido')).toBeInTheDocument();
  });

  it('test button reports api and inbox', async () => {
    const calls: { url: string; method?: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), method: init?.method, body: JSON.parse(String(init?.body)) });
      return Response.json({ apiOk: true, inboxOk: false, error: 'inbox-unreachable' });
    });
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Token de la API/), 'nuevo-token-1234');
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));
    const region = await screen.findByTestId('rtk-test-result');
    await waitFor(() => expect(region).toHaveTextContent(/La API de RealtimeKit responde/));
    expect(region).toHaveTextContent(/El backend no alcanza la bandeja/);
    expect(region).toHaveTextContent(/No se pudo llegar a la bandeja/);
    expect(region).toHaveAttribute('aria-live', 'polite');
    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({ url: '/bff/platform/settings/realtimekit/test', method: 'POST' });
    expect(calls[0]!.body).toMatchObject({ accountId: ACCOUNT, apiToken: 'nuevo-token-1234' });
    expect(calls[0]!.body).not.toHaveProperty('inboxAccessKey');
    expect(refresh).not.toHaveBeenCalled();
  });

  it('inbox result says the backend reaches the bucket', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ apiOk: true, inboxOk: true, error: null }));
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));
    const region = await screen.findByTestId('rtk-test-result');
    await waitFor(() => expect(region).toHaveTextContent('El backend alcanza la bandeja'));
    expect(region).toHaveTextContent(/La API de RealtimeKit responde/);
    expect(region).not.toHaveTextContent(/credenciales/i);
    expect(region).not.toHaveTextContent(/válid/i);
  });

  it('sin bandeja, «Probar» muestra solo la línea de la API y el resultado es correcto', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ apiOk: true, inboxOk: null, error: null }));
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));
    const region = await screen.findByTestId('rtk-test-result');
    await waitFor(() => expect(region).toHaveTextContent(/La API de RealtimeKit responde/));
    expect(region).toHaveTextContent('Todo en orden.');
    expect(region).not.toHaveTextContent(/bandeja/i);
    expect(region.querySelectorAll('li')).toHaveLength(1);
  });

  it('a missing inboxOk is also read as no inbox', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ apiOk: true, error: null }));
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));
    const region = await screen.findByTestId('rtk-test-result');
    await waitFor(() => expect(region).toHaveTextContent('Todo en orden.'));
    expect(region.querySelectorAll('li')).toHaveLength(1);
  });

  it('the inbox bucket is optional and its help says so', () => {
    render(<RealtimeKitForm initial={initial} />);
    const bucket = screen.getByLabelText(/^Bucket de la bandeja/);
    expect(bucket).not.toHaveAttribute('aria-required');
    expect(bucket).toHaveAccessibleDescription(/^Opcional\. Solo si el almacén de la plataforma es R2 de la misma cuenta; en blanco, las grabaciones se importan por la API de RealtimeKit\./);
    for (const name of [/^Clave de acceso de la bandeja/, /^Clave secreta de la bandeja/]) expect(screen.getByLabelText(name)).not.toHaveAttribute('aria-required');
  });

  it('clears the test result when the form changes', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ apiOk: true, inboxOk: true, error: null }));
    render(<RealtimeKitForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));
    await screen.findByText('El backend alcanza la bandeja');
    await userEvent.type(screen.getByLabelText(/^Bucket de la bandeja/), 'x');
    await waitFor(() => expect(screen.queryByText('El backend alcanza la bandeja')).toBeNull());
  });

  it('shows the webhook url with a copy button and the unknown fallback', () => {
    const { unmount } = render(<RealtimeKitForm initial={initial} />);
    const group = screen.getByRole('group', { name: 'URL del webhook' });
    expect(group).toHaveTextContent(WEBHOOK);
    expect(screen.getByRole('button', { name: 'Copiar' })).toBeInTheDocument();
    expect(screen.getByText(/recording\.statusUpdate/)).toBeInTheDocument();
    unmount();
    render(<RealtimeKitForm initial={{ ...initial, webhookUrl: null }} />);
    expect(screen.queryByRole('group', { name: 'URL del webhook' })).toBeNull();
    expect(screen.getByText(/aún no se conoce/i)).toBeInTheDocument();
  });

  it('shows the configured status and the not-configured warning', () => {
    const { unmount } = render(<RealtimeKitForm initial={initial} />);
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Reuniones configuradas');
    expect(screen.queryByText(/no está configurado/)).toBeNull();
    unmount();
    render(<RealtimeKitForm initial={{ ...initial, configured: false }} />);
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Reuniones sin configurar');
    expect(screen.getByText(/RealtimeKit no está configurado/)).toBeInTheDocument();
  });

  it('explains the inbox bucket and the per-participant-minute cost', () => {
    render(<RealtimeKitForm initial={initial} />);
    expect(screen.getByText(/Object Read & Write/)).toBeInTheDocument();
    expect(screen.getByText(/por minuto de participante/)).toBeInTheDocument();
  });
});
