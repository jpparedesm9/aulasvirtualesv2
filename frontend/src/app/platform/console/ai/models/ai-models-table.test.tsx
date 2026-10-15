import type { AiModel } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { AiModelsTable } from './ai-models-table';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const model = (over: Partial<AiModel>): AiModel => ({
  id: 'm1', provider: 'DEEPINFRA', kind: 'CHAT', modelId: 'deepseek-ai/DeepSeek-V3.2', label: 'DeepSeek V3.2', priceIn: 0.26, priceOut: 0.38, priceCached: 0.13,
  maxConcurrency: 180, supportsJson: true, dimensions: null, extraParams: null, active: false, sortOrder: 10, notes: null,
  lastTestOk: null, lastTestAt: null, lastTestMs: null, assigned: false, ...over,
});
const titan = () => model({ id: 'm2', provider: 'BEDROCK', kind: 'EMBEDDING', modelId: 'amazon.titan-embed-text-v2:0', label: 'Titan', dimensions: 1024, active: true, assigned: true, lastTestOk: true, lastTestMs: 320, lastTestAt: '2026-10-10T10:00:00Z' });

type Call = { url: string; method: string | undefined; body: unknown };
/** Registra cada llamada (URL, método y cuerpo JSON) y responde con `respond`. */
function mockFetch(respond: () => Response = () => Response.json(model({ id: 'new' }), { status: 201 })) {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
    calls.push({ url: String(u), method: init?.method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    return respond();
  });
  return calls;
}

describe('AiModelsTable', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('lists models with provider, kind, prices, cap, last test and in-use badge', async () => {
    const { container } = render(<AiModelsTable initial={[model({}), titan()]} />);
    const rows = screen.getAllByRole('row').slice(1);
    expect(rows).toHaveLength(2);
    expect(within(rows[0]!).getByText('DeepInfra')).toBeInTheDocument();
    expect(within(rows[0]!).getByText('Sin probar')).toBeInTheDocument();
    expect(within(rows[0]!).getByText('Inactivo')).toBeInTheDocument();
    expect(within(rows[1]!).getByText('Embeddings')).toBeInTheDocument();
    expect(within(rows[1]!).getByText('En uso')).toBeInTheDocument();
    expect(within(rows[1]!).getByText(/Correcta \(320 ms\)/)).toBeInTheDocument();
    expect(within(rows[1]!).queryByRole('button', { name: 'Borrar' })).not.toBeInTheDocument();
    expect(within(rows[1]!).queryByRole('button', { name: 'Desactivar' })).not.toBeInTheDocument();
    expect(within(rows[0]!).getByRole('button', { name: 'Borrar' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('shows the empty state', () => {
    render(<AiModelsTable initial={[]} />);
    expect(screen.getByText('Aún no hay modelos')).toBeInTheDocument();
  });

  it('tests a model and shows the result inline', async () => {
    const calls = mockFetch(() => Response.json({ ok: true, message: 'Respondió «OK»', elapsedMs: 210, promptTokens: 9, completionTokens: 1, jsonHonored: true }));
    render(<AiModelsTable initial={[model({})]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar' }));
    expect(await screen.findByText(/DeepSeek V3.2: Respondió «OK»/)).toBeInTheDocument();
    expect(screen.getByText('JSON respetado')).toBeInTheDocument();
    expect(calls[0]).toMatchObject({ method: 'POST' });
    expect(calls[0]!.url).toContain('/bff/platform/ai/models/m1/test');
    expect(refresh).toHaveBeenCalled();
  });

  it('creates a model from the dialog sending a parsed extraParams object', async () => {
    const calls = mockFetch();
    render(<AiModelsTable initial={[]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo modelo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo modelo' });
    await userEvent.type(within(dialog).getByLabelText(/^Id del modelo/), 'openai/gpt-oss-120b');
    await userEvent.type(within(dialog).getByLabelText(/^Nombre/), 'gpt-oss');
    await userEvent.clear(within(dialog).getByLabelText(/^Cupo/));
    await userEvent.type(within(dialog).getByLabelText(/^Cupo/), '150');
    await userEvent.type(within(dialog).getByLabelText(/^Parámetros extra/), '{{"reasoning_effort":"low"}');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ method: 'POST' });
    expect(calls[0]!.url).toMatch(/\/bff\/platform\/ai\/models$/);
    expect(calls[0]!.body).toEqual({
      provider: 'DEEPINFRA', kind: 'CHAT', modelId: 'openai/gpt-oss-120b', label: 'gpt-oss', priceIn: null, priceOut: null, priceCached: null, maxConcurrency: 150,
      supportsJson: false, dimensions: null, extraParams: { reasoning_effort: 'low' }, active: false, sortOrder: 100, notes: null,
    });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('rejects invalid JSON in extraParams before calling the API', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<AiModelsTable initial={[]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo modelo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo modelo' });
    await userEvent.type(within(dialog).getByLabelText(/^Id del modelo/), 'x/y');
    await userEvent.type(within(dialog).getByLabelText(/^Nombre/), 'x');
    await userEvent.type(within(dialog).getByLabelText(/^Parámetros extra/), 'nope');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(await within(dialog).findByText('Debe ser un objeto JSON válido')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it('rejects a negative price before calling the API', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<AiModelsTable initial={[]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo modelo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo modelo' });
    await userEvent.type(within(dialog).getByLabelText(/^Id del modelo/), 'x/y');
    await userEvent.type(within(dialog).getByLabelText(/^Nombre/), 'x');
    await userEvent.type(within(dialog).getByLabelText(/^Precio entrada \(/), '-1');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(await within(dialog).findByText('Número no válido o fuera de rango')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it('edits a model with PUT keeping its values and extraParams', async () => {
    const calls = mockFetch(() => Response.json(model({})));
    render(<AiModelsTable initial={[model({ extraParams: { reasoning_effort: 'low' }, notes: 'nota' })]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Editar modelo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Editar modelo' });
    await userEvent.clear(within(dialog).getByLabelText(/^Nombre/));
    await userEvent.type(within(dialog).getByLabelText(/^Nombre/), 'Renombrado');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ method: 'PUT' });
    expect(calls[0]!.url).toContain('/bff/platform/ai/models/m1');
    expect(calls[0]!.body).toEqual({
      provider: 'DEEPINFRA', kind: 'CHAT', modelId: 'deepseek-ai/DeepSeek-V3.2', label: 'Renombrado', priceIn: 0.26, priceOut: 0.38, priceCached: 0.13, maxConcurrency: 180,
      supportsJson: true, dimensions: null, extraParams: { reasoning_effort: 'low' }, active: false, sortOrder: 10, notes: 'nota',
    });
  });

  it('locks kind, provider, model id and dimensions of an assigned embedding model', async () => {
    const calls = mockFetch(() => Response.json(titan()));
    render(<AiModelsTable initial={[titan()]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Editar modelo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Editar modelo' });
    expect(within(dialog).getByLabelText(/^Tipo/)).toBeDisabled();
    expect(within(dialog).getByLabelText(/^Proveedor/)).toBeDisabled();
    expect(within(dialog).getByLabelText(/^Id del modelo/)).toBeDisabled();
    expect(within(dialog).getByLabelText(/^Dimensiones/)).toBeDisabled();
    expect(within(dialog).getByLabelText(/^Nombre/)).toBeEnabled();
    expect(within(dialog).getAllByText(/En uso/).length).toBeGreaterThan(0);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ provider: 'BEDROCK', kind: 'EMBEDDING', modelId: 'amazon.titan-embed-text-v2:0', dimensions: 1024, active: true });
  });

  it('only locks the kind of an assigned chat model', async () => {
    render(<AiModelsTable initial={[model({ assigned: true })]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Editar modelo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Editar modelo' });
    expect(within(dialog).getByLabelText(/^Tipo/)).toBeDisabled();
    expect(within(dialog).getByLabelText(/^Proveedor/)).toBeEnabled();
    expect(within(dialog).getByLabelText(/^Id del modelo/)).toBeEnabled();
  });

  it('activates a model sending the full body with active=true', async () => {
    const calls = mockFetch(() => Response.json(model({ active: true })));
    render(<AiModelsTable initial={[model({ extraParams: { a: 1 } })]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Activar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ method: 'PUT' });
    expect(calls[0]!.url).toContain('/bff/platform/ai/models/m1');
    expect(calls[0]!.body).toEqual({
      provider: 'DEEPINFRA', kind: 'CHAT', modelId: 'deepseek-ai/DeepSeek-V3.2', label: 'DeepSeek V3.2', priceIn: 0.26, priceOut: 0.38, priceCached: 0.13, maxConcurrency: 180,
      supportsJson: true, dimensions: null, extraParams: { a: 1 }, active: true, sortOrder: 10, notes: null,
    });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('deactivates an active model', async () => {
    const calls = mockFetch(() => Response.json(model({})));
    render(<AiModelsTable initial={[model({ active: true })]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Desactivar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ active: false, supportsJson: true });
  });

  it('deletes a model only after confirming', async () => {
    const calls = mockFetch(() => new Response(null, { status: 204 }));
    render(<AiModelsTable initial={[model({})]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Borrar' }));
    const confirm = await screen.findByRole('alertdialog');
    expect(within(confirm).getByText(/¿Borrar el modelo DeepSeek V3.2\?/)).toBeInTheDocument();
    expect(calls).toHaveLength(0);
    await userEvent.click(within(confirm).getByRole('button', { name: 'Borrar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toMatchObject({ method: 'DELETE' });
    expect(calls[0]!.url).toContain('/bff/platform/ai/models/m1');
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    await waitFor(() => expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument());
  });

  it('offers Anthropic as provider and disables the Embeddings kind once chosen', async () => {
    render(<AiModelsTable initial={[]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo modelo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo modelo' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: /^Proveedor/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Anthropic (Claude)' }));
    await userEvent.click(within(dialog).getByRole('combobox', { name: /^Tipo/ }));
    expect(await screen.findByRole('option', { name: 'Embeddings' })).toHaveAttribute('aria-disabled', 'true');
    expect(screen.getByRole('option', { name: 'Chat' })).not.toHaveAttribute('aria-disabled', 'true');
  });

  it('sends provider ANTHROPIC with kind CHAT and lists it in the table', async () => {
    const calls = mockFetch();
    render(<AiModelsTable initial={[model({ id: 'a1', provider: 'ANTHROPIC', modelId: 'claude-haiku', label: 'Haiku' })]} />);
    expect(within(screen.getAllByRole('row')[1]!).getByText('Anthropic (Claude)')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo modelo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo modelo' });
    await userEvent.click(within(dialog).getByRole('combobox', { name: /^Proveedor/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'Anthropic (Claude)' }));
    await userEvent.type(within(dialog).getByLabelText(/^Id del modelo/), 'claude-sonnet');
    await userEvent.type(within(dialog).getByLabelText(/^Nombre/), 'Sonnet');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ provider: 'ANTHROPIC', kind: 'CHAT', modelId: 'claude-sonnet' });
  });
});
