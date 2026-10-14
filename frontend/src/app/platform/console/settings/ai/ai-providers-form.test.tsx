import type { AiSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { AiProvidersForm } from './ai-providers-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const field = (key: string, secret: boolean, set: boolean, value: string | null = null, last4: string | null = null) => ({ key, secret, set, value, last4 });
const initial: AiSettings = {
  bedrockConfigured: false, deepInfraConfigured: true, anthropicConfigured: false,
  fields: [
    field('ai.bedrock.region', false, false), field('ai.bedrock.access_key', true, false), field('ai.bedrock.secret_key', true, false),
    field('ai.deepinfra.api_key', true, true, null, '0000'), field('ai.deepinfra.base_url', false, true, 'https://api.deepinfra.com/v1/openai'),
    field('ai.anthropic.api_key', true, false), field('ai.anthropic.base_url', false, true, 'https://api.anthropic.com'),
    field('ai.queue.max_wait_ms', false, false), field('ai.queue.fallback_wait_ms', false, false), field('ai.cache.chat_ttl_hours', false, true, '12'),
    field('ai.cache.embedding_ttl_days', false, false), field('ai.provider.timeout_ms', false, false), field('ai.retry.fast_fail_ms', false, false),
  ],
};

describe('AiProvidersForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('shows both providers with status, masks secrets and keeps defaults as placeholders', async () => {
    const { container } = render(<AiProvidersForm initial={initial} />);
    expect(screen.getByRole('heading', { name: 'Amazon Bedrock' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'DeepInfra' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Anthropic (Claude)' })).toBeInTheDocument();
    expect(screen.getAllByText('Sin configurar')).toHaveLength(2);
    expect(screen.getAllByText('Configurado')).toHaveLength(1);
    const key = screen.getByLabelText(/^Clave API de DeepInfra/);
    expect(key).toHaveAttribute('type', 'password');
    expect(key).toHaveAttribute('autocomplete', 'new-password');
    expect(key).toHaveAttribute('placeholder', '••••0000');
    expect(key).toHaveValue('');
    expect(screen.getByLabelText(/^Espera máxima en cola/)).toHaveAttribute('placeholder', '30000');
    expect(screen.getByLabelText(/^Caché de chat/)).toHaveValue('12');
    expect(screen.getAllByText(/Si cambias la URL base, escribe también la clave API para probarla y para guardarla\./)).toHaveLength(2);   // DeepInfra y Anthropic
    await expectNoA11yViolations(container);
  });

  it('never renders a saved secret value', () => {
    const leaky: AiSettings = { ...initial, fields: initial.fields.map((f) => (f.key === 'ai.deepinfra.api_key' ? { ...f, value: 'leaked-secret-value' } : f)) };
    const { container } = render(<AiProvidersForm initial={leaky} />);
    expect(container.innerHTML).not.toContain('leaked-secret-value');
    expect(screen.getByLabelText(/^Clave API de DeepInfra/)).toHaveValue('');
  });

  it('saves plain fields always and secrets only when typed', async () => {
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<AiProvidersForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Región/), 'us-east-1');
    await userEvent.type(screen.getByLabelText(/^Access key/), 'AKIATESTACCESSKEY000');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toMatchObject({ bedrockRegion: 'us-east-1', bedrockAccessKey: 'AKIATESTACCESSKEY000', deepInfraBaseUrl: 'https://api.deepinfra.com/v1/openai', cacheChatTtlHours: '12' });
    expect(bodies[0]).not.toHaveProperty('deepInfraApiKey');
    expect(bodies[0]).not.toHaveProperty('bedrockSecretKey');
    expect(refresh).toHaveBeenCalled();
  });

  it('tests one provider with the proposed values and shows the result; a 422 lands on the field', async () => {
    const calls: string[] = [];
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push(String(u)); bodies.push(JSON.parse(String(init?.body)));
      return Response.json({ ok: true, step: 'done', message: 'Conexión correcta (2 modelos visibles)', elapsedMs: 40 });
    });
    render(<AiProvidersForm initial={initial} />);
    await userEvent.type(screen.getByLabelText(/^Clave API de DeepInfra/), 'typed-key');
    await userEvent.click(screen.getByRole('button', { name: 'Probar DeepInfra' }));
    expect(await screen.findByText(/Conexión correcta \(2 modelos visibles\)/)).toBeInTheDocument();
    expect(calls[0]).toContain('/bff/platform/settings/ai/test/DEEPINFRA');
    expect(bodies[0]).toMatchObject({ deepInfraApiKey: 'typed-key', deepInfraBaseUrl: 'https://api.deepinfra.com/v1/openai' });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(
      { status: 422, code: 'VALIDATION', detail: 'ai.bedrock.region: región de AWS no válida (p. ej. us-east-1)' }, { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    await userEvent.click(screen.getByRole('button', { name: 'Probar Amazon Bedrock' }));
    expect(await screen.findByText('región de AWS no válida (p. ej. us-east-1)')).toBeInTheDocument();
    expect(screen.queryByText(/ai\.bedrock\.region/)).not.toBeInTheDocument();
  });

  it('shows a failed test with its step', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ok: false, step: 'config', message: 'Falta la clave', elapsedMs: 3 }));
    render(<AiProvidersForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar DeepInfra' }));
    expect(await screen.findByText('DeepInfra: falló en «config»: Falta la clave')).toBeInTheDocument();
  });

  it('shows the Anthropic card with a write-only key and base URL, and tests it against ANTHROPIC', async () => {
    const calls: string[] = [];
    const bodies: Record<string, unknown>[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push(String(u)); bodies.push(JSON.parse(String(init?.body)));
      return Response.json({ ok: true, step: 'done', message: 'Conexión correcta', elapsedMs: 12 });
    });
    render(<AiProvidersForm initial={initial} />);
    const key = screen.getByLabelText(/^Clave API de Anthropic/);
    expect(key).toHaveAttribute('type', 'password');
    expect(key).toHaveAttribute('autocomplete', 'new-password');
    expect(key).toHaveValue('');
    expect(screen.getByLabelText(/^URL base de Anthropic/)).toHaveValue('https://api.anthropic.com');
    await userEvent.type(key, 'sk-ant-fake-key');
    await userEvent.click(screen.getByRole('button', { name: 'Probar Anthropic (Claude)' }));
    expect(await screen.findByText(/Anthropic \(Claude\): Conexión correcta/)).toBeInTheDocument();
    expect(calls[0]).toContain('/bff/platform/settings/ai/test/ANTHROPIC');
    expect(bodies[0]).toMatchObject({ anthropicApiKey: 'sk-ant-fake-key', anthropicBaseUrl: 'https://api.anthropic.com' });
  });

  it('shows the server config-step error when the Anthropic URL changes without the key', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(
      { status: 422, code: 'VALIDATION', detail: 'anthropicBaseUrl: para cambiar la URL base indica también la clave API' }, { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<AiProvidersForm initial={initial} />);
    const url = screen.getByLabelText(/^URL base de Anthropic/);
    await userEvent.clear(url);
    await userEvent.type(url, 'https://proxy.example.test');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText(/para cambiar la URL base indica también la clave API/)).toBeInTheDocument();
  });
});
