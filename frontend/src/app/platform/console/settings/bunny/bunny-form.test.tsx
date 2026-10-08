import type { BunnySettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { BunnyForm } from './bunny-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const initial: BunnySettings = {
  configured: true, webhookUrl: 'https://api.aulasvirtuales.cloud/api/webhooks/bunny-stream', cdnOrigin: 'https://vz-test.b-cdn.net',
  playbackReady: true, webhookReady: false,
  fields: [
    { key: 'media.bunny.library_id', secret: false, set: true, value: '12345', last4: null },
    { key: 'media.bunny.api_key', secret: true, set: true, value: null, last4: '0000' },
    { key: 'media.bunny.token_key', secret: true, set: true, value: null, last4: '1111' },
    { key: 'media.bunny.readonly_key', secret: true, set: false, value: null, last4: null },
    { key: 'media.bunny.cdn_host', secret: false, set: true, value: 'vz-test.b-cdn.net', last4: null },
  ],
};

describe('BunnyForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('masks saved secrets, shows the webhook URL and the two manual steps', async () => {
    const { container } = render(<BunnyForm initial={initial} />);
    expect(screen.getByLabelText(/^Clave API/)).toHaveAttribute('placeholder', '••••0000');
    expect(screen.getByLabelText(/^Clave API/)).toHaveValue('');
    expect(screen.getByLabelText(/^Clave de solo lectura/)).toHaveAttribute('placeholder', '');
    expect(screen.getByRole('group', { name: 'URL del webhook' })).toHaveTextContent('https://api.aulasvirtuales.cloud/api/webhooks/bunny-stream');
    expect(screen.getByRole('group', { name: 'MEDIA_CDN_ORIGINS' })).toHaveTextContent('https://vz-test.b-cdn.net');
    const steps = screen.getByRole('list', { name: 'Dos pasos manuales en Bunny' });
    expect(steps).toHaveTextContent(/Embed view token authentication/);
    expect(steps).toHaveTextContent(/Webhook/);
    expect(screen.getByText('Clave de token guardada')).toBeInTheDocument();
    expect(screen.getByText('Falta la clave de solo lectura')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('never renders a saved secret: password fields stay empty, no autofill, only the last four characters as hint', () => {
    const leaky: BunnySettings = { ...initial, fields: initial.fields.map((f) => (f.key === 'media.bunny.api_key' ? { ...f, value: 'leaked-secret-value' } : f)) };
    const { container } = render(<BunnyForm initial={leaky} />);
    for (const name of [/^Clave API/, /^Clave de autenticación por token/, /^Clave de solo lectura/]) {
      const input = screen.getByLabelText(name);
      expect(input).toHaveAttribute('type', 'password');
      expect(input).toHaveAttribute('autocomplete', 'new-password');
      expect(input).toHaveValue('');
    }
    expect(screen.getByLabelText(/^Clave de autenticación por token/)).toHaveAttribute('placeholder', '••••1111');
    expect(screen.getAllByText(/Guardada\./)).toHaveLength(2);
    expect(container.innerHTML).not.toContain('leaked-secret-value');
    for (const input of container.querySelectorAll('input')) expect((input as HTMLInputElement).value).not.toContain('leaked-secret-value');
  });

  it('keeps long explanations out of the badges so they wrap at 375 px', () => {
    render(<BunnyForm initial={initial} />);
    const status = screen.getByRole('list', { name: 'Estado' });
    const badge = screen.getAllByText('Listo')[0]!;
    expect(status).toContainElement(badge);
    expect(badge.textContent).toBe('Listo');
    const text = screen.getByText('Clave de token guardada (confirma el paso 1 con la prueba de reproducción)');
    expect(text.className).not.toContain('whitespace-nowrap');
    expect(text.closest('[data-tone]')).toBeNull();
    expect(text.parentElement?.className).toContain('flex-wrap');
  });

  it('warns that token authentication must be saved in Bunny and gives the negative check', () => {
    render(<BunnyForm initial={initial} />);
    expect(screen.getByRole('list', { name: 'Dos pasos manuales en Bunny' })).toHaveTextContent(/pulsa Guardar en Bunny/);
    expect(screen.getByText(/sin \?token=… \(o con el token alterado\): debe dar 403/)).toBeInTheDocument();
    expect(screen.queryByText('Reproducción con URL firmada lista')).not.toBeInTheDocument();
  });

  it('warns about missing thumbnails when the CDN origin is empty even if the library is configured', () => {
    render(<BunnyForm initial={{ ...initial, cdnOrigin: '' }} />);
    expect(screen.getByText(/las miniaturas de los vídeos no se mostrarán/)).toBeInTheDocument();
  });

  it('derives the step badges from the saved keys and clears a stale test result when the form changes', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ok: true, step: 'done', message: 'Biblioteca accesible', elapsedMs: 5 }));
    render(<BunnyForm initial={{ ...initial, playbackReady: false }} />);
    expect(screen.getByText('Clave de token guardada')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Conexión correcta/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText(/^Id de la biblioteca/), '9');
    await waitFor(() => expect(screen.queryByText(/Conexión correcta/)).not.toBeInTheDocument());
  });

  it('shows a 422 from the test as a readable per-field error', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(
      { status: 422, code: 'VALIDATION_FAILED', detail: 'media.bunny.api_key: no puede contener espacios' }, { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<BunnyForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText('no puede contener espacios')).toBeInTheDocument();
    expect(screen.queryByText(/media\.bunny\.api_key/)).not.toBeInTheDocument();
  });

  it('explains where each value lives in the Bunny dashboard and the status of playback and webhook', () => {
    render(<BunnyForm initial={initial} />);
    const guide = screen.getByRole('list', { name: 'Guía de datos de Bunny' });
    expect(guide).toHaveTextContent(/pestaña API/);
    expect(guide).toHaveTextContent(/Security/);
    expect(guide).toHaveTextContent(/Read-only API Key/);
    expect(guide).not.toHaveTextContent(/Replication regions/);
    expect(screen.getByText('Biblioteca configurada')).toBeInTheDocument();
    expect(screen.getByText(/Clave de token guardada \(confirma/)).toBeInTheDocument();
    expect(screen.getByText(/Falta la clave de solo lectura: los avisos/)).toBeInTheDocument();
  });

  it('saves the plain fields and only the secrets the administrator types', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<BunnyForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Clave API/), 'api-key-12345');
    await userEvent.type(screen.getByLabelText(/^Clave de autenticación por token/), 'token-key-12345');
    await userEvent.type(screen.getByLabelText(/^Clave de solo lectura/), 'readonly-key-12345');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ libraryId: '12345', cdnHost: 'vz-test.b-cdn.net', apiKey: 'api-key-12345', tokenKey: 'token-key-12345', readonlyKey: 'readonly-key-12345' });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    for (const name of [/^Clave API/, /^Clave de autenticación por token/, /^Clave de solo lectura/]) expect(screen.getByLabelText(name)).toHaveValue('');
  });

  it('tests the connection with the proposed values', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), body: JSON.parse(String(init?.body)) });
      return Response.json({ ok: false, step: 'collections', message: 'Bunny rechazó la clave API para esta biblioteca (HTTP 401)', elapsedMs: 80 });
    });
    render(<BunnyForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Clave API/), 'otra-clave-123456');
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Bunny rechazó la clave API/)).toBeInTheDocument();
    expect(calls[0]).toEqual({ url: '/bff/platform/settings/bunny/test', body: { libraryId: '12345', cdnHost: 'vz-test.b-cdn.net', apiKey: 'otra-clave-123456' } });
    expect(refresh).not.toHaveBeenCalled();
    expect(screen.getByLabelText(/^Clave API/)).toHaveValue('otra-clave-123456');
    expect(screen.getByText(/Falló en el paso «collections»/)).toBeInTheDocument();
  });

  it('shows the successful test result', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ok: true, step: 'done', message: 'Biblioteca accesible', elapsedMs: 120 }));
    render(<BunnyForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Conexión correcta \(120 ms\): Biblioteca accesible/)).toBeInTheDocument();
  });

  it('says clearly when Bunny is not configured yet', () => {
    render(<BunnyForm initial={{ ...initial, configured: false, playbackReady: false, cdnOrigin: '' }} />);
    expect(screen.getByText(/Bunny Stream no está configurado/)).toBeInTheDocument();
    expect(screen.getByText('Biblioteca sin configurar')).toBeInTheDocument();
    expect(screen.getByText(/la reproducción no está habilitada/)).toBeInTheDocument();
    expect(screen.getByText('Configura el host del CDN para obtener el valor.')).toBeInTheDocument();
  });
});
