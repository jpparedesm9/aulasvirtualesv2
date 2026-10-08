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
    const { container } = render(<BunnyForm initial={initial} />);
    for (const name of [/^Clave API/, /^Clave de autenticación por token/, /^Clave de solo lectura/]) {
      const input = screen.getByLabelText(name);
      expect(input).toHaveAttribute('type', 'password');
      expect(input).toHaveAttribute('autocomplete', 'new-password');
      expect(input).toHaveValue('');
    }
    expect(screen.getByLabelText(/^Clave de autenticación por token/)).toHaveAttribute('placeholder', '••••1111');
    expect(screen.getAllByText(/Guardada\./)).toHaveLength(2);
    expect(container.textContent).not.toMatch(/key-secret|api_key/);
  });

  it('explains where each value lives in the Bunny dashboard and the status of playback and webhook', () => {
    render(<BunnyForm initial={initial} />);
    const guide = screen.getByRole('list', { name: 'Guía de datos de Bunny' });
    expect(guide).toHaveTextContent(/pestaña API/);
    expect(guide).toHaveTextContent(/Security/);
    expect(guide).toHaveTextContent(/Read-only API Key/);
    expect(guide).toHaveTextContent(/Replication regions/);
    expect(screen.getByText('Biblioteca configurada')).toBeInTheDocument();
    expect(screen.getByText('Reproducción con URL firmada lista')).toBeInTheDocument();
    expect(screen.getByText(/Avisos de Bunny sin verificar/)).toBeInTheDocument();
  });

  it('saves the plain fields and only the secrets the administrator types', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<BunnyForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Clave de solo lectura/), 'readonly-key-12345');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ libraryId: '12345', cdnHost: 'vz-test.b-cdn.net', readonlyKey: 'readonly-key-12345' });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    expect(screen.getByLabelText(/^Clave de solo lectura/)).toHaveValue('');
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
    expect(screen.getByText(/Reproducción sin habilitar/)).toBeInTheDocument();
    expect(screen.getByText('Configura el host del CDN para obtener el valor.')).toBeInTheDocument();
  });
});
