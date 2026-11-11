import type { ImportResult } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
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
    render(<ImportDialog courseId="c1" hasGroups={false} open onOpenChange={() => undefined} onDone={() => undefined} />);
    await userEvent.type(screen.getByLabelText(/pega|CSV/i, { selector: 'textarea' }), 'ana,student{enter}luis,student');
    await userEvent.click(screen.getByRole('button', { name: /vista previa|previsualizar/i }));
    await screen.findAllByRole('cell');
    expectStackedLabels();
  });

  describe('paralelos', () => {
    const csv = 'login,rol,paralelo{enter}ana,student,Paralelo A{enter}luis,student,';
    const calls: { url: string; body?: string }[] = [];
    function mockApi(access: { canManage: boolean; restricted: boolean }, rows: ImportResult[] = results) {
      calls.length = 0;
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
        const url = String(input);
        calls.push({ url, body: init?.body ? String(init.body) : undefined });
        if (url.endsWith('/groups/access')) return Response.json(access);
        return Response.json(rows);
      });
    }
    const typeCsv = (text: string) => userEvent.type(screen.getByLabelText(/pega|CSV/i, { selector: 'textarea' }), text);
    const preview = () => userEvent.click(screen.getByRole('button', { name: /vista previa|previsualizar/i }));

    it('sin paralelos en el curso no hay columna de paralelo aunque el archivo la traiga, y las filas no la envían', async () => {
      mockApi({ canManage: true, restricted: false });
      render(<ImportDialog courseId="c1" hasGroups={false} open onOpenChange={() => undefined} onDone={() => undefined} />);
      await typeCsv(csv);
      await preview();
      await screen.findAllByRole('cell');
      expect(screen.queryByRole('columnheader', { name: 'Paralelo' })).toBeNull();
      expect(JSON.parse(calls.find((c) => c.url.includes('/import'))!.body!).rows[0]).not.toHaveProperty('group');
      expect(screen.queryByText(/asigna paralelos/)).toBeNull();
    });

    it('con paralelos, la vista previa muestra el paralelo de cada fila y las filas lo envían', async () => {
      mockApi({ canManage: true, restricted: false }, [
        { line: 1, login: 'ana', outcome: 'CREATED', message: null },
        { line: 2, login: 'luis', outcome: 'ERROR', message: 'group-not-found' },
      ]);
      render(<ImportDialog courseId="c1" hasGroups open onOpenChange={() => undefined} onDone={() => undefined} />);
      await typeCsv(csv);
      await preview();
      expect(await screen.findByRole('columnheader', { name: 'Paralelo' })).toBeInTheDocument();
      const ana = screen.getByText('ana').closest('tr') as HTMLElement;
      expect(ana).toHaveTextContent('Paralelo A');
      expect(screen.getByText('El paralelo no existe en este curso.')).toBeInTheDocument();
      expect(JSON.parse(calls.find((c) => c.url.includes('/import'))!.body!).rows[0].group).toBe('Paralelo A');
      expectStackedLabels();
      await expectNoA11yViolations(document.body);
    });

    it('traduce el mensaje de paralelo protegido', async () => {
      mockApi({ canManage: true, restricted: false }, [{ line: 1, login: 'ana', outcome: 'ERROR', message: 'group-membership-protected' }]);
      render(<ImportDialog courseId="c1" hasGroups open onOpenChange={() => undefined} onDone={() => undefined} />);
      await typeCsv(csv);
      await preview();
      expect(await screen.findByText('Su paralelo lo fija un método de matrícula.')).toBeInTheDocument();
    });

    it('con el mismo login en dos filas, cada fila muestra su propio paralelo', async () => {
      mockApi({ canManage: true, restricted: false }, [
        { line: 1, login: 'ana', outcome: 'CREATED', message: null },
        { line: 2, login: 'ana', outcome: 'UPDATED', message: null },
      ]);
      render(<ImportDialog courseId="c1" hasGroups open onOpenChange={() => undefined} onDone={() => undefined} />);
      await typeCsv('login,rol,paralelo{enter}ana,student,Paralelo A{enter}ana,student,Paralelo B');
      await preview();
      await screen.findAllByRole('cell');
      const filas = screen.getAllByRole('row').slice(1);
      expect(filas[0]).toHaveTextContent('Paralelo A');
      expect(filas[1]).toHaveTextContent('Paralelo B');
      await expectNoA11yViolations(document.body);
    });

    it('si el archivo asigna paralelos y no puede gestionarlos, también desactiva la vista previa', async () => {
      mockApi({ canManage: false, restricted: true });
      render(<ImportDialog courseId="c1" hasGroups open onOpenChange={() => undefined} onDone={() => undefined} />);
      await typeCsv(csv);
      expect(await screen.findByText(/asigna paralelos y no tienes permiso/)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /vista previa|previsualizar/i })).toBeDisabled();
    });

    it('si el archivo asigna paralelos y no puede gestionarlos, avisa y no deja importar', async () => {
      mockApi({ canManage: false, restricted: true });
      render(<ImportDialog courseId="c1" hasGroups open onOpenChange={() => undefined} onDone={() => undefined} />);
      await typeCsv(csv);
      expect(await screen.findByText(/asigna paralelos y no tienes permiso/)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Aplicar importación' })).toBeDisabled();
      await expectNoA11yViolations(document.body);
    });
  });
});
