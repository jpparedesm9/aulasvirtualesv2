import type { HistoryEntry } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import { column, columns, rows } from './fixtures';
import { CellHistoryDialog } from './cell-history-dialog';

const entries: HistoryEntry[] = [
  { id: 'h2', at: '2026-11-11T15:00:00Z', source: 'EXEMPT', reason: 'Viaje', actorId: 'x', actorName: 'Profe Uno', before: { points: 8, label: null, exempt: false, reason: null }, after: { points: 8, label: null, exempt: true, reason: 'Viaje' } },
  { id: 'h1', at: '2026-11-10T15:00:00Z', source: 'IMPORT', reason: null, actorId: 'x', actorName: null, before: null, after: { points: 8.5, label: null, exempt: false, reason: null } },
];
const show = (list: HistoryEntry[] = entries, col = columns[1]!) => {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(list));
  return render(<CellHistoryDialog courseId="c1" row={rows[0]!} column={col} open onOpenChange={vi.fn()} />);
};

describe('CellHistoryDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lista los cambios con origen, autor, antes y después y motivo', async () => {
    show();
    const dialog = await screen.findByRole('dialog', { name: 'Historial: Ana Pérez en «Examen»' });
    const items = await within(dialog).findAllByRole('listitem');
    expect(items[0]).toHaveTextContent('Exoneración');
    expect(items[0]).toHaveTextContent('Profe Uno');
    expect(items[0]).toHaveTextContent('8,00 → Exonerado');
    expect(items[0]).toHaveTextContent('Motivo: Viaje');
    expect(items[1]).toHaveTextContent('Importación');
    expect(items[1]).toHaveTextContent('— → 8,50');
  });

  it('un cierre que deja la celda sin entrega muestra 0 y no «sin nota»', async () => {
    show([{ id: 'h3', at: '2026-11-12T15:00:00Z', source: 'CLOSE', reason: null, actorId: 'x', actorName: 'Profe Uno',
      before: { points: null, label: null, exempt: false, reason: null, state: 'PENDING' }, after: { points: null, label: null, exempt: false, reason: null, state: 'MISSED' } }]);
    const items = await screen.findAllByRole('listitem');
    expect(items[0]).toHaveTextContent('Cierre');
    expect(items[0]).toHaveTextContent('— → 0,00 (Sin entrega)');
  });

  it('un cambio que viene de la actividad la nombra por su tipo', async () => {
    const entry: HistoryEntry = { id: 'h4', at: '2026-11-12T15:00:00Z', source: 'ACTIVITY', reason: null, actorId: null, actorName: null,
      before: null, after: { points: 7, label: null, exempt: false, reason: null } };
    show([entry], column({ ref: 'z1', name: 'Prueba 1', categoryId: 'b1', source: 'ACTIVITY', kind: 'QUIZ' }));
    expect((await screen.findAllByRole('listitem'))[0]).toHaveTextContent('Cuestionario');
  });

  it('sin cambios lo dice', async () => {
    show([]);
    expect(await screen.findByText('Esta celda no tiene cambios registrados.')).toBeInTheDocument();
  });

  it('un ítem borrado (404) explica que ya no está en el libro, sin error genérico', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ status: 404, code: 'NOT_FOUND', title: 'x' },
      { status: 404, headers: { 'content-type': 'application/problem+json' } }));
    render(<CellHistoryDialog courseId="c1" row={rows[0]!} column={columns[1]!} open onOpenChange={vi.fn()} />);
    expect(await screen.findByText(/Este ítem ya no está en el libro/)).toBeInTheDocument();
    expect(screen.queryByText('No se encontró: puede que ya no exista.')).toBeNull();
  });

  it('no tiene violaciones de axe', async () => {
    show();
    await screen.findAllByRole('listitem');
    await expectNoA11yViolations(document.body);
  });
});
