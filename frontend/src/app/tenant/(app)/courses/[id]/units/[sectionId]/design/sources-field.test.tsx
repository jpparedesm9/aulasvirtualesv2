import type { DesignDraft, DesignSource } from '@/lib/designer/types';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SourcesField } from './sources-field';

const source = (n: number, over: Partial<DesignSource> = {}): DesignSource => ({ id: `src${n}`, kind: 'TEXT', title: `Fuente ${n}`, words: 10 * n, ...over });
const draft = (sources: DesignSource[]): DesignDraft => ({
  sectionId: 's2', courseId: 'c1', saved: false, sources, levelSuggestions: [], ai: 'READY', updatedAt: null,
  brief: { objective: '', durationWeeks: 3, level: '', language: 'es', tone: 'WARM', blocks: ['RESOURCES'] },
});

let calls: { url: string; method: string }[];

/** Answers the DELETE with the draft left without the removed source, as the server does. */
function serverRemoves(current: DesignSource[]) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET' });
    const id = String(input).split('/').pop();
    return Response.json(draft(current.filter((s) => s.id !== id)));
  });
}

beforeEach(() => { calls = []; });
afterEach(() => vi.restoreAllMocks());

describe('SourcesField', () => {
  it('rendersOneChipPerSourceWithWordCount', () => {
    render(<SourcesField sectionId="s2" draft={draft([source(1, { title: 'Ecuaciones', words: 1 }), source(2, { title: 'Guía', words: 120 })])} />);
    const list = screen.getByRole('list', { name: 'Fuentes agregadas' });
    const items = within(list).getAllByRole('listitem');
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveTextContent('Ecuaciones · 1 palabra');
    expect(items[1]).toHaveTextContent('Guía · 120 palabras');
    expect(screen.getByRole('button', { name: 'Quitar «Ecuaciones»' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Pegar texto' })).toBeEnabled();
  });

  it('removeAsksForConfirmationThenCallsDelete', async () => {
    const sources = [source(1, { title: 'Ecuaciones' }), source(2, { title: 'Guía' })];
    serverRemoves(sources);
    render(<SourcesField sectionId="s2" draft={draft(sources)} />);

    await userEvent.click(screen.getByRole('button', { name: 'Quitar «Ecuaciones»' }));

    const dialog = await screen.findByRole('alertdialog', { name: '¿Quitar «Ecuaciones»?' });
    expect(calls).toEqual([]);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Quitar' }));

    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(calls).toEqual([{ url: '/bff/tenant/sections/s2/design/sources/src1', method: 'DELETE' }]);
    // The list reads the cached draft: the removed chip is gone, the other stays.
    expect(screen.queryByText(/Ecuaciones/)).toBeNull();
    expect(screen.getByText(/Guía/)).toBeInTheDocument();
    // The removed chip took its button along, so focus moves to «Pegar texto» instead of falling to the page.
    expect(screen.getByRole('button', { name: 'Pegar texto' })).toHaveFocus();
  });

  it('cancelingTheConfirmationKeepsTheSource', async () => {
    serverRemoves([]);
    render(<SourcesField sectionId="s2" draft={draft([source(1, { title: 'Ecuaciones' })])} />);
    await userEvent.click(screen.getByRole('button', { name: 'Quitar «Ecuaciones»' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Cancelar' }));

    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(calls).toEqual([]);
    expect(screen.getByText(/Ecuaciones/)).toBeInTheDocument();
  });

  it('pasteButtonDisabledAtFiveSourcesWithTheReason', () => {
    render(<SourcesField sectionId="s2" draft={draft([1, 2, 3, 4, 5].map((n) => source(n)))} />);
    const paste = screen.getByRole('button', { name: 'Pegar texto' });
    // aria-disabled, not disabled: the button stays in the tab order so focus can land on it (see the paste dialog test).
    expect(paste).toHaveAttribute('aria-disabled', 'true');
    expect(screen.getByText('Ya agregaste las 5 fuentes permitidas.')).toBeVisible();
    expect(paste).toHaveAccessibleDescription('Ya agregaste las 5 fuentes permitidas.');
  });

  it('clickingPasteAtTheLimitDoesNotOpenTheDialog', async () => {
    render(<SourcesField sectionId="s2" draft={draft([1, 2, 3, 4, 5].map((n) => source(n)))} />);
    await userEvent.click(screen.getByRole('button', { name: 'Pegar texto' }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('pasteButtonIsEnabledBelowTheLimitWithoutTheReason', () => {
    render(<SourcesField sectionId="s2" draft={draft([1, 2, 3, 4].map((n) => source(n)))} />);
    expect(screen.getByRole('button', { name: 'Pegar texto' })).not.toHaveAttribute('aria-disabled');
    expect(screen.queryByText('Ya agregaste las 5 fuentes permitidas.')).toBeNull();
  });

  it('noFileOrVideoButtons', () => {
    render(<SourcesField sectionId="s2" draft={draft([source(1)])} />);
    expect(screen.queryByRole('button', { name: /archivo|adjuntar|video|subir|file|upload|attach/i })).toBeNull();
  });
});
