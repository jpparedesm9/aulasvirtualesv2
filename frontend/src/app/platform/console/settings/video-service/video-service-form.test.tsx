import type { VideoServiceSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { VideoServiceForm } from './video-service-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const initial: VideoServiceSettings = {
  configured: true, playbackReady: true, webhookReady: false, webhookUrl: 'https://api.aulasvirtuales.cloud/api/webhooks/video-service',
  deliveryOrigin: 'https://video.kiwikoders.com',
  desiredOrigins: ['https://*.aulasvirtuales.cloud', 'https://aulas.acme.edu'], desiredTotal: 2, desiredOverflow: false,
  origins: { known: true, count: 2, max: 50, overflow: false, failed: false, syncedAt: '2026-10-27T10:00:00Z' },
  corsRuleJson: '[{"AllowedMethods":["PUT"]}]',
  projectId: 'prj_01HZX0000000000000000000AA', deliveryBaseUrl: 'https://video.kiwikoders.com', webhookRegistered: false,
  fields: [
    { key: 'media.videoservice.api_base_url', secret: false, set: true, value: 'https://video-api.kiwikoders.com', last4: null },
    { key: 'media.videoservice.delivery_base_url', secret: false, set: true, value: 'https://video.kiwikoders.com', last4: null },
    { key: 'media.videoservice.project_id', secret: false, set: true, value: 'prj_01HZX0000000000000000000AA', last4: null },
    { key: 'media.videoservice.api_key', secret: true, set: true, value: null, last4: '0000' },
    { key: 'media.videoservice.playback_secret', secret: true, set: true, value: null, last4: '1111' },
    { key: 'media.videoservice.webhook_secret', secret: true, set: false, value: null, last4: null },
    { key: 'media.videoservice.profile', secret: false, set: false, value: null, last4: null },
    { key: 'media.videoservice.analysis', secret: false, set: false, value: null, last4: null },
    { key: 'media.videoservice.analysis_language', secret: false, set: false, value: null, last4: null },
  ],
};
const unconfigured: VideoServiceSettings = {
  ...initial, configured: false, playbackReady: false, projectId: '', deliveryBaseUrl: '', deliveryOrigin: '',
  fields: initial.fields.map((f) => ({ ...f, set: false, value: null, last4: null })),
  origins: { ...initial.origins, known: false, syncedAt: null },
};

describe('VideoServiceForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('asks only for the API key, masked, and never renders a saved value', async () => {
    const leaky: VideoServiceSettings = { ...initial, fields: initial.fields.map((f) => (f.key.endsWith('api_key') ? { ...f, value: 'leaked-secret-value' } : f)) };
    const { container } = render(<VideoServiceForm initial={leaky} />);
    const key = screen.getByLabelText(/^Clave API/);
    expect(key).toHaveAttribute('type', 'password');
    expect(key).toHaveAttribute('autocomplete', 'new-password');
    expect(key).toHaveValue('');
    expect(key).toHaveAttribute('placeholder', '••••0000');
    for (const gone of [/Id del proyecto/, /URL de entrega/, /Secreto de reproducción/, /Secreto de webhooks/]) expect(screen.queryByLabelText(gone)).toBeNull();
    expect(screen.getByRole('button', { name: 'Avanzado' })).toHaveAttribute('aria-expanded', 'false');
    expect(container.innerHTML).not.toContain('leaked-secret-value');
    await expectNoA11yViolations(container);
  });

  it('offers to connect when there is no connection, with the public gateway as the default URL', () => {
    render(<VideoServiceForm initial={unconfigured} />);
    expect(screen.getByRole('button', { name: 'Conectar' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Desconectar' })).toBeNull();
    expect(screen.getByLabelText(/^URL del servicio/)).toHaveValue('https://video-api.kiwikoders.com');
  });

  it('shows status, webhook URL, desired origins, CORS rule, the analysis cost and the custom domain delay', () => {
    render(<VideoServiceForm initial={initial} />);
    const status = screen.getByRole('list', { name: 'Estado' });
    expect(status).toHaveTextContent('Servicio configurado');
    expect(status).toHaveTextContent('prj_01HZX0000000000000000000AA');
    expect(status).toHaveTextContent('https://video.kiwikoders.com');
    expect(status).toHaveTextContent(/Webhook sin registrar/);
    expect(status).toHaveTextContent(/Orígenes sincronizados: 2 de 50/);
    expect(screen.getByRole('group', { name: 'URL del webhook' })).toHaveTextContent('https://api.aulasvirtuales.cloud/api/webhooks/video-service');
    expect(screen.getByRole('group', { name: 'Orígenes que se registrarán' })).toHaveTextContent('https://*.aulasvirtuales.cloud, https://aulas.acme.edu');
    expect(screen.getByRole('group', { name: 'Regla CORS (JSON)' })).toHaveTextContent('"AllowedMethods"');
    expect(screen.getByRole('group', { name: 'VIDEO_SERVICE_ORIGINS' })).toHaveTextContent('https://video.kiwikoders.com');
    expect(screen.getByText(/0,19 USD por hora/)).toBeInTheDocument();
    expect(screen.getByText(/hasta 10 minutos/)).toBeInTheDocument();
  });

  it('uses a danger card only when the desired list overflows, not when the last sync did', () => {
    const { unmount } = render(<VideoServiceForm initial={{ ...initial, origins: { ...initial.origins, overflow: true } }} />);
    expect(screen.queryByText('Hay más dominios de los que admite el servicio')).toBeNull();
    unmount();
    render(<VideoServiceForm initial={{ ...initial, desiredTotal: 61, desiredOverflow: true }} />);
    const alert = screen.getByText('Hay más dominios de los que admite el servicio').closest('[data-tone]');
    expect(alert).toHaveAttribute('data-tone', 'danger');
    expect(alert).toHaveTextContent(/61 orígenes y el servicio admite 50/);
  });

  it('warns when the service is not configured', () => {
    render(<VideoServiceForm initial={{ ...initial, configured: false, playbackReady: false, origins: { ...initial.origins, known: false, syncedAt: null } }} />);
    expect(screen.getByText(/El servicio de vídeo no está configurado/)).toBeInTheDocument();
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Servicio sin configurar');
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Orígenes aún sin sincronizar');
  });

  it('saves only the five editable fields and omits the key when not typed', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<VideoServiceForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ apiBaseUrl: 'https://video-api.kiwikoders.com', profile: '', analysis: '', analysisLanguage: '' });
    await userEvent.type(screen.getByLabelText(/^Clave API/), 'vp_otra-clave-1234567890');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]).toMatchObject({ apiKey: 'vp_otra-clave-1234567890' });
    await waitFor(() => expect(screen.getByLabelText(/^Clave API/)).toHaveValue(''));
  });

  it('shows the backend message when the project is in use', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(
      { status: 422, code: 'error.media.project-in-use', detail: 'No se puede cambiar el proyecto mientras haya vídeos en el servicio' },
      { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<VideoServiceForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText(/No se puede cambiar el proyecto mientras haya vídeos/)).toBeInTheDocument();
    expect(refresh).not.toHaveBeenCalled();
  });

  it('disconnects after confirming, and shows why it could not', async () => {
    const calls: { url: string; method?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), method: init?.method });
      return Response.json({ status: 422, code: 'VALIDATION', detail: 'Hay vídeos en el servicio' }, { status: 422, headers: { 'content-type': 'application/problem+json' } });
    });
    render(<VideoServiceForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Desconectar' }));
    expect(calls).toHaveLength(0);
    await userEvent.click(screen.getByRole('button', { name: 'Sí, desconectar' }));
    expect(await screen.findByText(/Hay vídeos en el servicio/)).toBeInTheDocument();
    expect(calls).toEqual([{ url: '/bff/platform/settings/video-service/connection', method: 'DELETE' }]);
  });

  it('tests the connection with the proposed values and shows the step on failure', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), body: JSON.parse(String(init?.body)) });
      return Response.json({ ok: false, step: 'auth', message: 'Clave inválida', elapsedMs: 80 });
    });
    render(<VideoServiceForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Clave API/), 'vp_otra-clave-1234567890');
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Falló en el paso «auth»: Clave inválida/)).toBeInTheDocument();
    expect(calls[0]!.url).toBe('/bff/platform/settings/video-service/test');
    expect(calls[0]!.body).toMatchObject({ apiKey: 'vp_otra-clave-1234567890' });
    expect(refresh).not.toHaveBeenCalled();
  });

  it('shows the successful test and clears it when the form changes', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ok: true, step: 'delivery', message: 'Entrega accesible', elapsedMs: 120 }));
    render(<VideoServiceForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/Conexión correcta \(120 ms\): Entrega accesible/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText(/^Clave API/), '9');
    await waitFor(() => expect(screen.queryByText(/Conexión correcta/)).not.toBeInTheDocument());
  });

  it('syncs origins and reports how many were registered', async () => {
    const calls: { url: string; method?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), method: init?.method });
      return Response.json({ origins: ['https://a', 'https://b', 'https://c'], max: 50, changed: true, overflow: false });
    });
    render(<VideoServiceForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Sincronizar orígenes ahora' }));
    expect(await screen.findByText(/Orígenes sincronizados: 3 \(máximo 50\)/)).toBeInTheDocument();
    expect(calls).toEqual([{ url: '/bff/platform/settings/video-service/sync-origins', method: 'POST' }]);
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('says so when the sync fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 409, code: 'MEDIA_NOT_CONFIGURED', detail: 'Servicio sin configurar' }, { status: 409, headers: { 'content-type': 'application/problem+json' } }));
    render(<VideoServiceForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Sincronizar orígenes ahora' }));
    expect(await screen.findByText(/Servicio sin configurar/)).toBeInTheDocument();
  });
});
