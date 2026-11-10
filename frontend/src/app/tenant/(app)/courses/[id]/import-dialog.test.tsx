import type { ImportResult } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectStackedLabels } from '@/test/stacked-table';
import { ImportDialog } from './import-dialog';

const results: ImportResult[] = [
  { line: 2, login: 'ana', outcome: 'CREATED', message: null },
  { line: 3, login: 'luis', outcome: 'ERROR', message: 'Usuario desconocido' },
];

describe('ImportDialog', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(results));
  });

  it('cada celda de datos lleva la etiqueta de su columna', async () => {
    render(<ImportDialog courseId="c1" open onOpenChange={() => undefined} onDone={() => undefined} />);
    await userEvent.type(screen.getByLabelText(/pega|CSV/i, { selector: 'textarea' }), 'ana,student{enter}luis,student');
    await userEvent.click(screen.getByRole('button', { name: /vista previa|previsualizar/i }));
    await screen.findAllByRole('cell');
    expectStackedLabels();
  });
});
