import type { DesignBrief, DesignDraft, DesignerAi } from '@/lib/designer/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { DescribeStep } from './describe-step';

const ALL_BLOCKS: DesignBrief['blocks'] = ['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT', 'LIVE'];
const BLOCK_NAMES = ['Recursos de aprendizaje', 'Actividades de aprendizaje autónomo', 'Evaluación de la unidad', 'Proyecto interdisciplinario', 'Clases síncronas'];
const GOOD_OBJECTIVE = 'Que resuelvan sistemas de dos ecuaciones lineales';

const brief = (over: Partial<DesignBrief> = {}): DesignBrief => ({
  objective: '', durationWeeks: 3, level: '10.º EGB', language: 'en', tone: 'FORMAL', blocks: ALL_BLOCKS, ...over,
});
const draft = (over: Partial<DesignDraft> = {}): DesignDraft => ({
  sectionId: 's2', courseId: 'c1', saved: false, brief: brief(), sources: [], levelSuggestions: ['10.º EGB', '1.º BGU'], ai: 'READY', updatedAt: null, ...over,
});

let calls: { url: string; method: string; body: unknown }[];

/** Answers every PUT with the draft carrying the sent brief (as the server does). */
function serverSaves() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const body = typeof init?.body === 'string' ? JSON.parse(init.body) : undefined;
    calls.push({ url: String(input), method: init?.method ?? 'GET', body });
    return Response.json(draft({ saved: true, brief: body as DesignBrief }));
  });
}

function serverFails() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET', body: undefined });
    return Response.json({ status: 422, code: 'VALIDATION', detail: 'El nivel no es válido.' }, { status: 422, headers: { 'content-type': 'application/problem+json' } });
  });
}

const onProposed = vi.fn();
const step = (d: DesignDraft = draft(), extra: { onDirtyChange?: (dirty: boolean) => void } = {}) =>
  render(<DescribeStep sectionId="s2" draft={d} courseHref="/courses/c1" onProposed={onProposed} {...extra} />);

const objective = () => screen.getByRole('textbox', { name: 'Describe el objetivo de aprendizaje' });
const blockToggle = (name: string) => screen.getByRole('button', { name });
const saveButton = () => screen.getByRole('button', { name: 'Guardar borrador' });
const proposeButton = () => screen.getByRole('button', { name: 'Proponer plan' });

beforeEach(() => {
  calls = [];
  onProposed.mockReset();
});
afterEach(() => vi.restoreAllMocks());

describe('DescribeStep', () => {
  it('startsFromTheDraft', () => {
    step(draft({ brief: brief({ objective: GOOD_OBJECTIVE, blocks: ['RESOURCES', 'PROJECT'] }) }));
    expect(objective()).toHaveValue(GOOD_OBJECTIVE);
    expect(objective()).toHaveAttribute('maxLength', '2000');
    expect(screen.getByText(`${GOOD_OBJECTIVE.length}/2000`)).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Duración' })).toHaveTextContent('3 semanas');
    expect(screen.getByLabelText('Nivel')).toHaveValue('10.º EGB');
    expect(screen.getByLabelText('Nivel')).toHaveAttribute('maxLength', '60');
    expect(screen.getByRole('combobox', { name: 'Idioma' })).toHaveTextContent('Inglés');
    expect(screen.getByRole('combobox', { name: 'Tono' })).toHaveTextContent('Formal');
    expect(BLOCK_NAMES.map((n) => blockToggle(n).getAttribute('aria-pressed'))).toEqual(['true', 'false', 'false', 'true', 'false']);
    // No file or video buttons in this stage.
    expect(screen.queryByRole('button', { name: /adjuntar|video/i })).toBeNull();
  });

  it('saveDraftSendsTheSixFieldsAndShowsTheToast', async () => {
    serverSaves();
    const dirty = vi.fn();
    step(draft(), { onDirtyChange: dirty });
    await userEvent.type(objective(), 'Fracciones');
    await userEvent.clear(screen.getByLabelText('Nivel'));
    await userEvent.type(screen.getByLabelText('Nivel'), '1.º BGU');
    await userEvent.click(blockToggle('Clases síncronas'));
    expect(dirty).toHaveBeenLastCalledWith(true);

    await userEvent.click(saveButton());

    expect(await screen.findByText('Borrador guardado')).toBeInTheDocument();
    expect(calls).toEqual([{
      url: '/bff/tenant/sections/s2/design', method: 'PUT',
      body: { objective: 'Fracciones', durationWeeks: 3, level: '1.º BGU', language: 'en', tone: 'FORMAL', blocks: ['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT'] },
    }]);
    // The saved draft lands in the cache: the form is clean again.
    await waitFor(() => expect(dirty).toHaveBeenLastCalledWith(false));
    expect(onProposed).not.toHaveBeenCalled();
  });

  it('proposeWithShortObjectiveShowsTheErrorAndDoesNotCallTheServer', async () => {
    serverSaves();
    step();
    await userEvent.click(proposeButton());
    expect(screen.getByText('Describe el objetivo para que podamos proponer un plan.')).toBeInTheDocument();
    await userEvent.type(objective(), 'Muy corto');
    await userEvent.click(proposeButton());
    const error = screen.getByText('Cuéntanos un poco más: al menos 20 caracteres.');
    expect(error).toHaveAttribute('role', 'alert');
    expect(objective()).toHaveAttribute('aria-invalid', 'true');
    expect(objective().getAttribute('aria-describedby')).toContain(error.id);
    expect(calls).toHaveLength(0);
    expect(onProposed).not.toHaveBeenCalled();
  });

  it('proposeWithoutBlocksShowsTheError', async () => {
    serverSaves();
    step(draft({ brief: brief({ objective: GOOD_OBJECTIVE, blocks: [] }) }));
    await userEvent.click(proposeButton());
    expect(screen.getByText('Elige al menos un apartado.')).toHaveAttribute('role', 'alert');
    expect(calls).toHaveLength(0);
    expect(onProposed).not.toHaveBeenCalled();
  });

  it('proposeSavesThenCallsOnProposed', async () => {
    serverSaves();
    step();
    await userEvent.type(objective(), GOOD_OBJECTIVE);
    await userEvent.click(proposeButton());
    await waitFor(() => expect(onProposed).toHaveBeenCalledTimes(1));
    expect(calls).toEqual([{ url: '/bff/tenant/sections/s2/design', method: 'PUT', body: { ...brief(), objective: GOOD_OBJECTIVE } }]);
  });

  it('allBlocksCanBeUntoggledButProposalIsRefused', async () => {
    serverSaves();
    step(draft({ brief: brief({ objective: GOOD_OBJECTIVE }) }));
    for (const name of BLOCK_NAMES) await userEvent.click(blockToggle(name));
    expect(BLOCK_NAMES.every((n) => blockToggle(n).getAttribute('aria-pressed') === 'false')).toBe(true);

    await userEvent.click(proposeButton());
    expect(screen.getByText('Elige al menos un apartado.')).toBeInTheDocument();
    // The server requires at least one block: saving the draft is refused in the browser too.
    await userEvent.click(saveButton());
    expect(screen.getByText('Elige al menos un apartado.')).toBeInTheDocument();
    expect(calls).toHaveLength(0);

    await userEvent.click(blockToggle('Evaluación de la unidad'));
    expect(screen.queryByText('Elige al menos un apartado.')).toBeNull();
  });

  it.each<[DesignerAi, string]>([
    ['NOT_IN_PLAN', 'El plan de tu institución no incluye IA.'],
    ['QUOTA_EXHAUSTED', 'Tu institución agotó el cupo de IA de este mes.'],
    ['NOT_CONFIGURED', 'La IA todavía no está configurada en la plataforma.'],
  ])('showsEachAiNoticeAndStillAllowsSaving (%s)', async (ai, text) => {
    serverSaves();
    step(draft({ ai, brief: brief({ objective: GOOD_OBJECTIVE }) }));
    const notice = screen.getByRole('status');
    expect(notice).toHaveTextContent(text);
    expect(notice).toHaveTextContent('Puedes guardar la descripción.');
    expect(saveButton()).toBeEnabled();
    expect(proposeButton()).toBeEnabled();
    await userEvent.click(saveButton());
    expect(await screen.findByText('Borrador guardado')).toBeInTheDocument();
    expect(calls).toHaveLength(1);
  });

  it('noNoticeWhenReady', () => {
    step();
    expect(screen.queryByText('Puedes guardar la descripción.')).toBeNull();
  });

  it('serverErrorKeepsTheTypedData', async () => {
    serverFails();
    const dirty = vi.fn();
    step(draft(), { onDirtyChange: dirty });
    await userEvent.type(objective(), GOOD_OBJECTIVE);
    await userEvent.click(proposeButton());
    expect(await screen.findByRole('alert')).toHaveTextContent('El nivel no es válido.');
    expect(objective()).toHaveValue(GOOD_OBJECTIVE);
    expect(onProposed).not.toHaveBeenCalled();
    expect(dirty).toHaveBeenLastCalledWith(true);
  });

  it('levelSuggestionsFeedTheDatalist', () => {
    const { container } = step();
    const level = screen.getByLabelText('Nivel');
    const list = container.querySelector(`datalist#${CSS.escape(level.getAttribute('list') ?? '')}`);
    expect(list).not.toBeNull();
    expect([...list!.querySelectorAll('option')].map((o) => o.value)).toEqual(['10.º EGB', '1.º BGU']);
  });

  it('noAxeViolations', async () => {
    serverSaves();
    const { container } = step(draft({ ai: 'NOT_IN_PLAN' }));
    await userEvent.click(proposeButton());
    await expectNoA11yViolations(container);
  });
});
