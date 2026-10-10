import type { AiAssignment, AiModel, AiSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { AiAssignmentsForm } from './ai-assignments-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const model = (id: string, provider: 'BEDROCK' | 'DEEPINFRA', kind: 'CHAT' | 'EMBEDDING', label: string, active = true): AiModel => ({
  id, provider, kind, modelId: id, label, priceIn: null, priceOut: null, priceCached: null, maxConcurrency: 10, supportsJson: false, dimensions: null,
  extraParams: null, active, sortOrder: 1, notes: null, lastTestOk: true, lastTestAt: null, lastTestMs: 100, assigned: false,
});
const models = [model('c1', 'DEEPINFRA', 'CHAT', 'DeepSeek'), model('c2', 'BEDROCK', 'CHAT', 'Haiku'), model('c3', 'BEDROCK', 'CHAT', 'Apagado', false), model('e1', 'DEEPINFRA', 'EMBEDDING', 'bge-m3')];
const assignments: AiAssignment[] = [
  { slot: 'TEACHER', primary: null, fallback: null, temperature: 0.3, maxTokens: null, ready: false },
  { slot: 'STUDENT', primary: models[0]!, fallback: models[1]!, temperature: 0.2, maxTokens: 512, ready: true },
  { slot: 'EMBEDDING', primary: models[3]!, fallback: null, temperature: 0, maxTokens: null, ready: false },
];
const settings: AiSettings = { fields: [], bedrockConfigured: false, deepInfraConfigured: true };

describe('AiAssignmentsForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('renders the three sections with their help, status and only active models of the right kind', async () => {
    const { container } = render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    const teacher = screen.getByRole('region', { name: 'Profesores' });
    expect(within(teacher).getByText(/Modelo más capaz/)).toBeInTheDocument();
    expect(within(teacher).getAllByText('Sin modelo')).toHaveLength(2);   // insignia + valor del selector
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    expect(within(student).getByText(/Modelo liviano y barato/)).toBeInTheDocument();
    expect(within(student).getByText('Listo')).toBeInTheDocument();
    expect(within(student).getByText(/Faltan credenciales del proveedor/)).toBeInTheDocument();   // respaldo en Bedrock sin credenciales
    const embedding = screen.getByRole('region', { name: 'Embeddings' });
    expect(within(embedding).queryByLabelText(/^Temperatura/)).not.toBeInTheDocument();
    expect(within(embedding).queryByLabelText(/^Modelo de respaldo/)).toBeNull();
    expect(within(embedding).getByText(/no tiene respaldo/)).toBeInTheDocument();
    await userEvent.click(within(teacher).getByRole('combobox', { name: /^Modelo primario/ }));
    const listbox = await screen.findByRole('listbox');
    expect(within(listbox).getByRole('option', { name: /DeepSeek/ })).toBeInTheDocument();
    expect(within(listbox).getByRole('option', { name: /Haiku/ })).toBeInTheDocument();
    expect(within(listbox).queryByRole('option', { name: /Apagado/ })).not.toBeInTheDocument();
    expect(within(listbox).queryByRole('option', { name: /bge-m3/ })).not.toBeInTheDocument();
    await userEvent.keyboard('{Escape}');
    await expectNoA11yViolations(container);
  });

  it('saves a section with primary, fallback, temperature and max tokens', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => { calls.push({ url: String(u), body: JSON.parse(String(init?.body)) }); return Response.json(assignments[0]); });
    render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    const teacher = screen.getByRole('region', { name: 'Profesores' });
    await userEvent.click(within(teacher).getByRole('combobox', { name: /^Modelo primario/ }));
    await userEvent.click(await screen.findByRole('option', { name: /Haiku/ }));
    await userEvent.click(within(teacher).getByRole('combobox', { name: /^Modelo de respaldo/ }));
    await userEvent.click(await screen.findByRole('option', { name: /DeepSeek/ }));
    await userEvent.clear(within(teacher).getByLabelText(/^Temperatura/));
    await userEvent.type(within(teacher).getByLabelText(/^Temperatura/), '0.5');
    await userEvent.type(within(teacher).getByLabelText(/^Máx\. tokens/), '2048');
    await userEvent.click(within(teacher).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.url).toContain('/bff/platform/ai/assignments/TEACHER');
    expect(calls[0]!.body).toEqual({ primaryModelId: 'c2', fallbackModelId: 'c1', temperature: 0.5, maxTokens: 2048 });
    expect(refresh).toHaveBeenCalled();
  });

  it('saves the embeddings section without fallback', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => { calls.push({ url: String(u), body: JSON.parse(String(init?.body)) }); return Response.json(assignments[2]); });
    render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    await userEvent.click(within(screen.getByRole('region', { name: 'Embeddings' })).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.url).toContain('/bff/platform/ai/assignments/EMBEDDING');
    expect(calls[0]!.body).toEqual({ primaryModelId: 'e1', fallbackModelId: null, temperature: 0, maxTokens: null });
  });

  it('tests primary and fallback of a section and shows both results', async () => {
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u) => { urls.push(String(u)); return Response.json({ ok: true, message: 'Respondió «OK»', elapsedMs: 50, promptTokens: 1, completionTokens: 1, jsonHonored: null }); });
    render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    await userEvent.click(within(student).getByRole('button', { name: 'Probar' }));
    expect(await within(student).findByText(/DeepSeek: Respondió «OK»/)).toBeInTheDocument();
    expect(await within(student).findByText(/Haiku: Respondió «OK»/)).toBeInTheDocument();
    expect(urls).toEqual(expect.arrayContaining([expect.stringContaining('/models/c1/test'), expect.stringContaining('/models/c2/test')]));
  });

  it('shows a failed last test instead of Listo', () => {
    const failing: AiAssignment[] = [{ ...assignments[1]!, primary: { ...models[0]!, lastTestOk: false } }];
    render(<AiAssignmentsForm assignments={failing} models={models} settings={settings} />);
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    expect(within(student).getByText('La última prueba falló')).toBeInTheDocument();
    expect(within(student).queryByText('Listo')).not.toBeInTheDocument();
  });

  it('resets the fallback when the chosen primary equals it and saves no fallback', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => { calls.push({ url: String(u), body: JSON.parse(String(init?.body)) }); return Response.json(assignments[1]); });
    render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    expect(within(student).getByRole('combobox', { name: /^Modelo de respaldo/ })).toHaveTextContent(/Haiku/);
    await userEvent.click(within(student).getByRole('combobox', { name: /^Modelo primario/ }));
    await userEvent.click(await screen.findByRole('option', { name: /Haiku/ }));
    expect(within(student).getByRole('combobox', { name: /^Modelo de respaldo/ })).toHaveTextContent('Sin respaldo');
    await userEvent.click(within(student).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ primaryModelId: 'c2', fallbackModelId: null });
  });

  it('still shows the primary result when the fallback test request fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u) => {
      if (String(u).includes('/models/c2/test')) throw new Error('Sin conexión con Haiku');
      return Response.json({ ok: true, message: 'Respondió «OK»', elapsedMs: 50, promptTokens: 1, completionTokens: 1, jsonHonored: null });
    });
    render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    await userEvent.click(within(student).getByRole('button', { name: 'Probar' }));
    expect(await within(student).findByText(/DeepSeek: Respondió «OK»/)).toBeInTheDocument();
    expect(await within(student).findByText(/Haiku: /)).toBeInTheDocument();
    expect(within(student).getAllByRole('alert').some((x) => /Haiku/.test(x.textContent ?? ''))).toBe(true);
  });
});
