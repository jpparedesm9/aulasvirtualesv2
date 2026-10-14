import type { AiAssignment, AiModel, AiSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { AiAssignmentsForm } from './ai-assignments-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const model = (id: string, provider: 'BEDROCK' | 'DEEPINFRA' | 'ANTHROPIC', kind: 'CHAT' | 'EMBEDDING', label: string, active = true): AiModel => ({
  id, provider, kind, modelId: id, label, priceIn: null, priceOut: null, priceCached: null, maxConcurrency: 10, supportsJson: false, dimensions: null,
  extraParams: null, active, sortOrder: 1, notes: null, lastTestOk: true, lastTestAt: null, lastTestMs: 100, assigned: false,
});
const models = [model('c1', 'DEEPINFRA', 'CHAT', 'DeepSeek'), model('c2', 'BEDROCK', 'CHAT', 'Haiku'), model('c3', 'BEDROCK', 'CHAT', 'Apagado', false), model('e1', 'DEEPINFRA', 'EMBEDDING', 'bge-m3'),
  model('c4', 'ANTHROPIC', 'CHAT', 'Claude'), model('c5', 'DEEPINFRA', 'CHAT', 'Qwen'), model('c6', 'DEEPINFRA', 'CHAT', 'Llama'), model('c7', 'DEEPINFRA', 'CHAT', 'Mistral')];
const assignments: AiAssignment[] = [
  { slot: 'TEACHER', primary: null, fallbacks: [], temperature: 0.3, maxTokens: null, ready: false },
  { slot: 'STUDENT', primary: models[0]!, fallbacks: [models[1]!], temperature: 0.2, maxTokens: 512, ready: true },
  { slot: 'EMBEDDING', primary: models[3]!, fallbacks: [], temperature: 0, maxTokens: null, ready: false },
];
const settings: AiSettings = { fields: [], bedrockConfigured: false, deepInfraConfigured: true, anthropicConfigured: false };

async function addFallback(section: HTMLElement, name: RegExp) {
  await userEvent.click(within(section).getByRole('combobox', { name: /^Añadir respaldo/ }));
  await userEvent.click(await screen.findByRole('option', { name }));
}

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
    expect(within(student).getByText('Respaldos (desborde)')).toBeInTheDocument();
    const embedding = screen.getByRole('region', { name: 'Embeddings' });
    expect(within(embedding).queryByLabelText(/^Temperatura/)).not.toBeInTheDocument();
    expect(within(embedding).queryByText('Respaldos (desborde)')).toBeNull();
    expect(within(embedding).queryByRole('combobox', { name: /^Añadir respaldo/ })).toBeNull();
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

  it('saves a section with primary, ordered fallbacks, temperature and max tokens', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => { calls.push({ url: String(u), body: JSON.parse(String(init?.body)) }); return Response.json(assignments[0]); });
    render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    const teacher = screen.getByRole('region', { name: 'Profesores' });
    await userEvent.click(within(teacher).getByRole('combobox', { name: /^Modelo primario/ }));
    await userEvent.click(await screen.findByRole('option', { name: /Haiku/ }));
    await addFallback(teacher, /DeepSeek/);
    await addFallback(teacher, /Claude/);
    await userEvent.clear(within(teacher).getByLabelText(/^Temperatura/));
    await userEvent.type(within(teacher).getByLabelText(/^Temperatura/), '0.5');
    await userEvent.type(within(teacher).getByLabelText(/^Máx\. tokens/), '2048');
    await userEvent.click(within(teacher).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.url).toContain('/bff/platform/ai/assignments/TEACHER');
    expect(calls[0]!.body).toEqual({ primaryModelId: 'c2', fallbackModelIds: ['c1', 'c4'], temperature: 0.5, maxTokens: 2048 });
    expect(refresh).toHaveBeenCalled();
  });

  it('reorders and removes fallbacks with keyboard-accessible labelled buttons and sends the shown order', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => { calls.push({ url: String(u), body: JSON.parse(String(init?.body)) }); return Response.json(assignments[0]); });
    const chain: AiAssignment[] = [{ ...assignments[1]!, fallbacks: [models[1]!, models[5]!, models[6]!] }];
    render(<AiAssignmentsForm assignments={chain} models={models} settings={settings} />);
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    const names = () => within(within(student).getByRole('list', { name: 'Respaldos (desborde)' })).getAllByRole('listitem').map((li) => li.textContent);
    expect(names()).toEqual([expect.stringContaining('Haiku'), expect.stringContaining('Qwen'), expect.stringContaining('Llama')]);
    expect(within(student).getByRole('button', { name: 'Subir Haiku' })).toBeDisabled();
    expect(within(student).getByRole('button', { name: 'Bajar Llama' })).toBeDisabled();
    await userEvent.click(within(student).getByRole('button', { name: 'Subir Llama' }));
    expect(names()).toEqual([expect.stringContaining('Haiku'), expect.stringContaining('Llama'), expect.stringContaining('Qwen')]);
    await userEvent.click(within(student).getByRole('button', { name: 'Bajar Haiku' }));
    await userEvent.click(within(student).getByRole('button', { name: 'Quitar Qwen' }));
    expect(names()).toEqual([expect.stringContaining('Llama'), expect.stringContaining('Haiku')]);
    await userEvent.click(within(student).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ primaryModelId: 'c1', fallbackModelIds: ['c6', 'c2'] });
  });

  it('keeps keyboard focus inside the chain after moving to an edge or removing (never on body)', async () => {
    const chain: AiAssignment[] = [{ ...assignments[1]!, fallbacks: [models[1]!, models[5]!, models[6]!] }];
    render(<AiAssignmentsForm assignments={chain} models={models} settings={settings} />);
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    const list = () => within(student).getByRole('list', { name: 'Respaldos (desborde)' });
    // Subir Qwen (2.º) con teclado: pasa a ser el primero y «Subir Qwen» queda deshabilitado → el foco va a «Bajar Qwen».
    const up = within(student).getByRole('button', { name: 'Subir Qwen' });
    up.focus();
    await userEvent.keyboard('{Enter}');
    expect(within(student).getByRole('button', { name: 'Subir Qwen' })).toBeDisabled();
    expect(document.activeElement).not.toBe(document.body);
    expect(list()).toContainElement(document.activeElement as HTMLElement);
    expect(document.activeElement).toBe(within(student).getByRole('button', { name: 'Bajar Qwen' }));
    // Quitar el primero con teclado: el foco pasa al «Quitar» del que ocupa su lugar.
    within(student).getByRole('button', { name: 'Quitar Qwen' }).focus();
    await userEvent.keyboard(' ');
    expect(list()).toContainElement(document.activeElement as HTMLElement);
    expect(document.activeElement).toBe(within(student).getByRole('button', { name: 'Quitar Haiku' }));
    // Quitar el último: el foco pasa al anterior.
    within(student).getByRole('button', { name: 'Quitar Llama' }).focus();
    await userEvent.keyboard('{Enter}');
    expect(document.activeElement).toBe(within(student).getByRole('button', { name: 'Quitar Haiku' }));
    // Quitar el único: la lista desaparece y el foco va al control de añadir.
    await userEvent.keyboard('{Enter}');
    expect(document.activeElement).not.toBe(document.body);
    expect(document.activeElement).toBe(within(student).getByRole('combobox', { name: /^Añadir respaldo/ }));
  });

  it('allows at most 4 fallbacks, no repeats, and only active CHAT models', async () => {
    const full: AiAssignment[] = [{ ...assignments[1]!, fallbacks: [models[1]!, models[5]!, models[6]!] }];
    render(<AiAssignmentsForm assignments={full} models={models} settings={settings} />);
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    await userEvent.click(within(student).getByRole('combobox', { name: /^Añadir respaldo/ }));
    const listbox = await screen.findByRole('listbox');
    expect(within(listbox).getByRole('option', { name: /Claude/ })).toBeInTheDocument();
    expect(within(listbox).getByRole('option', { name: /Mistral/ })).toBeInTheDocument();
    for (const gone of [/DeepSeek/, /Haiku/, /Qwen/, /Llama/, /Apagado/, /bge-m3/]) expect(within(listbox).queryByRole('option', { name: gone })).not.toBeInTheDocument();
    await userEvent.click(within(listbox).getByRole('option', { name: /Mistral/ }));
    expect(within(student).getAllByRole('listitem')).toHaveLength(4);
    expect(within(student).queryByRole('combobox', { name: /^Añadir respaldo/ })).toBeNull();
    expect(within(student).getByText(/Máximo 4 respaldos/)).toBeInTheDocument();
  });

  it('saves the embeddings section without fallback', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => { calls.push({ url: String(u), body: JSON.parse(String(init?.body)) }); return Response.json(assignments[2]); });
    render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    await userEvent.click(within(screen.getByRole('region', { name: 'Embeddings' })).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.url).toContain('/bff/platform/ai/assignments/EMBEDDING');
    expect(calls[0]!.body).toEqual({ primaryModelId: 'e1', fallbackModelIds: [], temperature: 0, maxTokens: null });
  });

  it('tests primary and fallbacks of a section and shows both results', async () => {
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

  it('drops the chosen primary from the fallbacks and saves the rest', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => { calls.push({ url: String(u), body: JSON.parse(String(init?.body)) }); return Response.json(assignments[1]); });
    render(<AiAssignmentsForm assignments={assignments} models={models} settings={settings} />);
    const student = screen.getByRole('region', { name: 'Estudiantes' });
    expect(within(student).getAllByRole('listitem')).toHaveLength(1);
    await userEvent.click(within(student).getByRole('combobox', { name: /^Modelo primario/ }));
    await userEvent.click(await screen.findByRole('option', { name: /Haiku/ }));
    expect(within(student).queryAllByRole('listitem')).toHaveLength(0);
    await userEvent.click(within(student).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ primaryModelId: 'c2', fallbackModelIds: [] });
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
