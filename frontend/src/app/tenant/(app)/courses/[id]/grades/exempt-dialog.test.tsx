import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { cell, columns, problem, rows } from './fixtures';
import { ExemptDialog } from './exempt-dialog';

const exam = columns[1]!;
const calls: Array<{ url: string; body: unknown }> = [];
function mockApi(res: () => Response = () => Response.json({ ref: 'm1', userId: 'u1', points: 8, label: null, exempt: true, reason: 'Viaje', version: 4 })) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), body: JSON.parse(String(init?.body)) }); return res(); });
}
const show = (c = cell({ points: 8, version: 3 }), onDone = vi.fn()) => ({ onDone, ...render(<ExemptDialog courseId="c1" row={rows[0]!} column={exam} cell={c} open onOpenChange={vi.fn()} onDone={onDone} />) });

describe('ExemptDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('el motivo es obligatorio y como mucho de 500 caracteres', async () => {
    mockApi();
    show();
    const dialog = await screen.findByRole('dialog', { name: 'Exonerar a Ana Pérez en «Examen»' });
    const reason = within(dialog).getByLabelText('Motivo');
    expect(reason).toHaveAttribute('maxlength', '500');
    await userEvent.type(reason, '   ');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Exonerar' }));
    expect(within(dialog).getByText('Escribe el motivo.')).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it('quitar la exoneración no pide motivo', async () => {
    mockApi();
    const { onDone } = show(cell({ state: 'EXEMPT', exemptReason: 'Viaje', version: 5 }));
    const dialog = await screen.findByRole('dialog', { name: 'Quitar la exoneración de Ana Pérez en «Examen»' });
    expect(within(dialog).getByText('Motivo: Viaje')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Quitar la exoneración' }));
    await waitFor(() => expect(calls[0]?.body).toEqual({ itemId: 'm1', userId: 'u1', exempt: false, version: 5 }));
    expect(onDone).toHaveBeenCalled();
  });

  it('muestra el error del servidor (bloque cerrado)', async () => {
    mockApi(() => problem(409, { code: 'GRADEBOOK_BLOCK_CLOSED' }));
    show();
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Viaje');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Exonerar' }));
    expect(await within(dialog).findByText('El bloque está cerrado: reábrelo para cambiar sus notas.')).toBeInTheDocument();
  });

  it('un 409 muestra el valor actual y el reintento va sobre la versión vigente', async () => {
    let n = 0;
    mockApi(() => {
      n += 1;
      return n === 1 ? problem(409, { code: 'GRADEBOOK_CONFLICT', current: { ref: 'm1', userId: 'u1', points: 6, label: null, exempt: false, reason: null, version: 9 } })
        : Response.json({ ref: 'm1', userId: 'u1', points: 6, label: null, exempt: true, reason: 'Viaje', version: 10 });
    });
    const { onDone } = show();
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Viaje');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Exonerar' }));
    expect(await within(dialog).findByText(/ahora es 6,00/)).toBeInTheDocument();
    expect(calls[0]!.body).toMatchObject({ version: 3 });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Exonerar' }));
    await waitFor(() => expect(calls).toHaveLength(2));
    expect(calls[1]!.body).toEqual({ itemId: 'm1', userId: 'u1', exempt: true, reason: 'Viaje', version: 9 });
    await waitFor(() => expect(onDone).toHaveBeenCalled());
  });

  it('no tiene violaciones de axe', async () => {
    mockApi();
    show();
    await screen.findByRole('dialog');
    await expectNoA11yViolations(document.body);
  });
});
