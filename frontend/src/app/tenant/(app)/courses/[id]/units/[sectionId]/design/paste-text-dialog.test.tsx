import type { DesignBrief, DesignDraft, DesignSource } from '@/lib/designer/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { DescribeStep } from './describe-step';

const brief = (over: Partial<DesignBrief> = {}): DesignBrief => ({
  objective: '', durationWeeks: 3, level: '10.º EGB', language: 'es', tone: 'WARM', blocks: ['RESOURCES', 'ACTIVITIES'], ...over,
});
const draft = (sources: DesignSource[] = [], over: Partial<DesignDraft> = {}): DesignDraft => ({
  sectionId: 's2', courseId: 'c1', saved: false, brief: brief(), sources, levelSuggestions: [], ai: 'READY', updatedAt: null, ...over,
});

let calls: { url: string; method: string; body: unknown }[];

/** The server stores the source and answers the draft with it, the brief untouched and still unsaved. */
function serverAdds() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const body = typeof init?.body === 'string' ? JSON.parse(init.body) : undefined;
    calls.push({ url: String(input), method: init?.method ?? 'GET', body });
    return Response.json(draft([{ id: 'src1', kind: 'TEXT', title: body.title, words: 4 }]));
  });
}

function serverFails() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET', body: undefined });
    return Response.json({ status: 422, code: 'VALIDATION', detail: 'Ya hay cinco fuentes en esta unidad.' }, { status: 422, headers: { 'content-type': 'application/problem+json' } });
  });
}

const step = (extra: { onDirtyChange?: (dirty: boolean) => void } = {}) =>
  render(<DescribeStep sectionId="s2" draft={draft()} onProposed={vi.fn()} {...extra} />);

const pasteButton = () => screen.getByRole('button', { name: 'Pegar texto' });
const openDialog = async () => {
  await userEvent.click(pasteButton());
  return screen.findByRole('dialog', { name: 'Pegar texto' });
};
const titleInput = (dialog: HTMLElement) => within(dialog).getByRole('textbox', { name: /^Título/ });
const bodyInput = (dialog: HTMLElement) => within(dialog).getByRole('textbox', { name: /^Texto/ });

beforeEach(() => { calls = []; });
afterEach(() => vi.restoreAllMocks());

describe('PasteTextDialog', () => {
  it('addsASourceAndClosesAndReturnsFocus', async () => {
    serverAdds();
    step();
    const dialog = await openDialog();
    expect(titleInput(dialog)).toHaveAttribute('maxLength', '120');
    expect(bodyInput(dialog)).toHaveAttribute('maxLength', '20000');
    await userEvent.type(titleInput(dialog), '  Guía de fracciones ');
    await userEvent.type(bodyInput(dialog), 'Una fracción reparte un todo');
    expect(within(dialog).getByText('28/20000')).toBeInTheDocument();

    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(calls).toEqual([{ url: '/bff/tenant/sections/s2/design/sources', method: 'POST', body: { title: 'Guía de fracciones', body: 'Una fracción reparte un todo' } }]);
    expect(screen.getByRole('list', { name: 'Fuentes agregadas' })).toHaveTextContent('Guía de fracciones · 4 palabras');
    expect(pasteButton()).toHaveFocus();
  });

  it('focusLandsOnPasteTextOrLimitNoticeWhenFifthSourceIsAdded', async () => {
    const four = [1, 2, 3, 4].map((n): DesignSource => ({ id: `src${n}`, kind: 'TEXT', title: `Fuente ${n}`, words: 3 }));
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () =>
      Response.json(draft([...four, { id: 'src5', kind: 'TEXT', title: 'Quinta', words: 2 }])));
    render(<DescribeStep sectionId="s2" draft={draft(four)} onProposed={vi.fn()} />);
    const dialog = await openDialog();
    await userEvent.type(titleInput(dialog), 'Quinta');
    await userEvent.type(bodyInput(dialog), 'Texto de la quinta');

    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    // At the limit «Pegar texto» is aria-disabled, so it can still take focus; focus must never fall to the page.
    expect(pasteButton()).toHaveAttribute('aria-disabled', 'true');
    expect(document.activeElement).not.toBe(document.body);
    expect(document.activeElement).toBe(pasteButton());
  });

  it('cannotBeDismissedWhileTheSourceIsBeingSaved', async () => {
    let release!: () => void;
    const gate = new Promise<void>((resolve) => { release = resolve; });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_input, init) => {
      const body = JSON.parse(String(init?.body));
      await gate;
      return Response.json(draft([{ id: 'src1', kind: 'TEXT', title: body.title, words: 4 }]));
    });
    step();
    const dialog = await openDialog();
    await userEvent.type(titleInput(dialog), 'Guía');
    await userEvent.type(bodyInput(dialog), 'Texto de la guía');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));

    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Cancelar' })).toBeDisabled());
    await userEvent.keyboard('{Escape}');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar' }));
    expect(screen.getByRole('dialog')).toBeInTheDocument();

    release();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByRole('list', { name: 'Fuentes agregadas' })).toHaveTextContent('Guía');
  });

  it('emptiesTheFieldsWhenTheDialogIsOpenedAgain', async () => {
    step();
    let dialog = await openDialog();
    await userEvent.type(titleInput(dialog), 'Borrador');
    await userEvent.type(bodyInput(dialog), 'Texto a medias');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    dialog = await openDialog();
    expect(titleInput(dialog)).toHaveValue('');
    expect(bodyInput(dialog)).toHaveValue('');
  });

  it('blocksEmptyTitleOrBodyWithMessages', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch');
    step();
    const dialog = await openDialog();

    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    expect(within(dialog).getByText('Escribe un título para la fuente.')).toBeInTheDocument();
    expect(within(dialog).getByText('Pega el texto de la fuente.')).toBeInTheDocument();
    expect(titleInput(dialog)).toHaveFocus();

    // Whitespace only is still empty, and an error clears as soon as its field is fixed.
    await userEvent.type(titleInput(dialog), 'Guía');
    expect(within(dialog).queryByText('Escribe un título para la fuente.')).toBeNull();
    await userEvent.type(bodyInput(dialog), '   ');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    expect(within(dialog).getByText('Pega el texto de la fuente.')).toBeInTheDocument();
    expect(bodyInput(dialog)).toHaveFocus();

    expect(fetchSpy).not.toHaveBeenCalled();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('showsServerErrorAndStaysOpen', async () => {
    serverFails();
    step();
    const dialog = await openDialog();
    await userEvent.type(titleInput(dialog), 'Guía');
    await userEvent.type(bodyInput(dialog), 'Texto de la guía');

    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));

    expect(await within(dialog).findByText('Ya hay cinco fuentes en esta unidad.')).toBeInTheDocument();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(titleInput(dialog)).toHaveValue('Guía');
    expect(bodyInput(dialog)).toHaveValue('Texto de la guía');
    expect(within(dialog).getByRole('button', { name: 'Agregar' })).toBeEnabled();
  });

  it('sixthSourceFromAnotherTabShowsTheLimitMessageAndRefreshesTheList', async () => {
    const four = [1, 2, 3, 4].map((n): DesignSource => ({ id: `src${n}`, kind: 'TEXT', title: `Fuente ${n}`, words: 3 }));
    const five = [...four, { id: 'src5', kind: 'TEXT', title: 'Desde otra pestaña', words: 2 } as DesignSource];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET', body: undefined });
      if (init?.method === 'POST') {
        return Response.json({ status: 422, code: 'VALIDATION', detail: 'Too many sources', field: 'sources' }, { status: 422, headers: { 'content-type': 'application/problem+json' } });
      }
      return Response.json(draft(five));
    });
    render(<DescribeStep sectionId="s2" draft={draft(four)} onProposed={vi.fn()} />);
    const dialog = await openDialog();
    await userEvent.type(titleInput(dialog), 'Sexta');
    await userEvent.type(bodyInput(dialog), 'Texto de la sexta');

    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));

    expect(await within(dialog).findByText('Ya agregaste las 5 fuentes permitidas.')).toBeInTheDocument();
    expect(within(dialog).queryByText('Too many sources')).toBeNull();
    await waitFor(() => expect(calls.some((c) => c.method === 'GET' && c.url === '/bff/tenant/sections/s2/design')).toBe(true));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByRole('list', { name: 'Fuentes agregadas' })).toHaveTextContent('Desde otra pestaña');
  });

  it('typingInTheBriefIsNotLostWhenASourceIsAdded', async () => {
    serverAdds();
    const dirty = vi.fn();
    step({ onDirtyChange: dirty });
    await userEvent.type(screen.getByRole('textbox', { name: 'Describe el objetivo de aprendizaje' }), 'Que resuelvan fracciones');
    expect(dirty).toHaveBeenLastCalledWith(true);

    const dialog = await openDialog();
    await userEvent.type(titleInput(dialog), 'Guía');
    await userEvent.type(bodyInput(dialog), 'Una fracción reparte un todo');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(screen.getByRole('list', { name: 'Fuentes agregadas' })).toHaveTextContent('Guía');
    // The cache now holds the server's answer (an empty objective), yet the form keeps what was typed and stays dirty.
    expect(screen.getByRole('textbox', { name: 'Describe el objetivo de aprendizaje' })).toHaveValue('Que resuelvan fracciones');
    expect(dirty).toHaveBeenLastCalledWith(true);
  });

  it('addingASourceDoesNotMarkACleanFormAsDirty', async () => {
    serverAdds();
    const dirty = vi.fn();
    step({ onDirtyChange: dirty });
    const dialog = await openDialog();
    await userEvent.type(titleInput(dialog), 'Guía');
    await userEvent.type(bodyInput(dialog), 'Texto');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(dirty).not.toHaveBeenCalledWith(true);
  });

  it('noAxeViolations', async () => {
    const { container } = step();
    await expectNoA11yViolations(container);
    const dialog = await openDialog();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
    await expectNoA11yViolations(document.body);
  });
});
