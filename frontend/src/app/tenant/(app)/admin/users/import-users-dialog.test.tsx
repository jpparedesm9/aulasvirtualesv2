import { onlineManager } from '@tanstack/react-query';
import { act } from 'react';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import type { ImportPreview, UserImportJob } from '@/lib/user-import/types';
import { ImportUsersDialog } from './import-users-dialog';

const job = (over: Partial<UserImportJob> = {}): UserImportJob => ({
  id: 'j1', status: 'RUNNING', sendWelcome: true, totalRows: 4, totalPeople: 4, processedPeople: 1, createdCount: 1, existingCount: 0, errorRows: 0,
  welcomesQueued: 1, welcomesDelivered: 0, welcomesFailed: 0, createdBy: 'u1', createdAt: '2026-11-11T10:00:00Z', startedAt: null, finishedAt: null,
  error: null, ...over,
});
const preview = (over: Partial<ImportPreview['summary']> = {}): ImportPreview => ({
  rows: [
    { line: 2, email: 'ana@demo.edu', username: 'ana', outcome: 'CREATE', problems: [], notes: [] },
    { line: 3, email: 'luis@demo.edu', username: 'luis', outcome: 'EXISTING', problems: [], notes: ['role-ignored-existing'] },
    { line: 4, email: 'sin-arroba', username: null, outcome: 'ERROR', problems: ['email-invalid'], notes: [] },
    { line: 5, email: 'eva@demo.edu', username: 'eva', outcome: 'ERROR', problems: ['cohort-not-found', 'group-without-course'], notes: [] },
  ],
  summary: { newAccounts: 1, existingAccounts: 1, assignments: 3, errorRows: 2, freeSeats: 10, fits: true, ...over },
});
const problem = (status: number, code: string, extra: Record<string, unknown> = {}) => new Response(JSON.stringify({ status, code, detail: code, ...extra }), { status, headers: { 'content-type': 'application/problem+json' } });

type Handler = (url: string, init?: RequestInit) => Response | Promise<Response>;
interface Call { url: string; method: string; body: unknown; contentType: string | null }

/** Simula el BFF: sin trabajos activos salvo que `list` diga otra cosa; el resto lo responde `handler`. */
function server(handler: Handler = () => Response.json(preview()), list: UserImportJob[] = []) {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push({ url, method: init?.method ?? 'GET', body: init?.body, contentType: new Headers(init?.headers).get('content-type') });
    if (url === '/bff/tenant/user-imports' && (init?.method ?? 'GET') === 'GET') return Response.json(list);
    return handler(url, init);
  });
  return calls;
}

const csv = () => new File(['correo;nombre\nana@demo.edu;Ana\n'], 'alumnos.csv', { type: 'text/csv' });

async function choose(file = csv()) {
  await userEvent.upload(await screen.findByLabelText('Archivo CSV'), file);
  return file;
}
async function previewFile(file = csv()) {
  await choose(file);
  await userEvent.click(screen.getByRole('button', { name: 'Vista previa' }));
  await screen.findByRole('table');
}

describe('ImportUsersDialog', () => {
  beforeEach(() => vi.restoreAllMocks());
  afterEach(() => vi.useRealTimers());

  it('la vista previa envía el archivo tal cual como text/csv', async () => {
    const calls = server();
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    expect(await screen.findByRole('button', { name: 'Vista previa' })).toBeDisabled();
    const file = await choose();
    await userEvent.click(screen.getByRole('button', { name: 'Vista previa' }));
    await screen.findByRole('table');
    const post = calls.find((c) => c.method === 'POST')!;
    expect(post).toMatchObject({ url: '/bff/tenant/user-imports/preview', contentType: 'text/csv' });
    expect(post.body).toBe(file);
  });

  it('muestra los contadores, las filas con su motivo traducido y filtra solo los errores', async () => {
    server();
    const { container } = render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    const counters = screen.getByRole('list', { name: 'Resumen de la vista previa' });
    expect(within(counters).getByText('Cuentas nuevas').parentElement).toHaveTextContent('1');
    expect(within(counters).getByText('Cuentas existentes').parentElement).toHaveTextContent('1');
    expect(within(counters).getByText('Asignaciones').parentElement).toHaveTextContent('3');
    expect(within(counters).getByText('Filas con error').parentElement).toHaveTextContent('2');
    expect(within(counters).getByText('Cupos libres').parentElement).toHaveTextContent('10');
    const table = screen.getByRole('table');
    expect(within(table).getAllByRole('row')).toHaveLength(5);
    expect(within(table).getByText('El correo no es válido.')).toBeInTheDocument();
    expect(within(table).getByText('No existe esa cohorte.')).toBeInTheDocument();
    expect(within(table).getByText('La cuenta ya existía: su rol no se cambia.')).toBeInTheDocument();
    expectStackedLabels(container.ownerDocument.body);
    await expectNoA11yViolations(container.ownerDocument.body);

    await userEvent.click(screen.getByRole('checkbox', { name: 'Solo errores' }));
    expect(within(table).getAllByRole('row')).toHaveLength(3);
    expect(within(table).queryByText('ana@demo.edu')).toBeNull();
    expect(within(table).getByText('sin-arroba')).toBeInTheDocument();
  });

  it('el correo y el usuario de la vista previa se parten donde haga falta, no letra a letra', async () => {
    server();
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    const table = screen.getByRole('table');
    for (const text of ['ana@demo.edu', 'ana']) {
      const cell = within(table).getByText(text).closest('td')!;
      expect(cell).toHaveClass('[overflow-wrap:anywhere]');
      expect(cell).not.toHaveClass('break-all');
    }
  });

  it('sin tope en el plan, los cupos dicen «Sin límite»', async () => {
    server(() => Response.json(preview({ freeSeats: null })));
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    expect(screen.getByText('Cupos libres').parentElement).toHaveTextContent('Sin límite');
  });

  it('si las cuentas nuevas no caben lo avisa y no deja importar', async () => {
    server(() => Response.json(preview({ newAccounts: 5, freeSeats: 2, fits: false })));
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    expect(screen.getByText(/Caben 2 de 5 cuentas nuevas/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Importar' })).toBeDisabled();
  });

  it('sin filas válidas no deja importar', async () => {
    server(() => Response.json(preview({ newAccounts: 0, existingAccounts: 0, assignments: 0 })));
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    expect(screen.getByText(/Ninguna fila es válida/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Importar' })).toBeDisabled();
  });

  it('cambiar de archivo descarta la vista previa anterior', async () => {
    server();
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    await choose(new File(['correo\nb@demo.edu\n'], 'otro.csv', { type: 'text/csv' }));
    expect(screen.queryByRole('table')).toBeNull();
    expect(screen.getByRole('button', { name: 'Importar' })).toBeDisabled();
  });

  it('la casilla de bienvenida está marcada y se envía como sendWelcome', async () => {
    const calls = server((url) => (url.includes('?sendWelcome') ? Response.json(job({ status: 'PENDING', processedPeople: 0 }), { status: 202 }) : url.endsWith('/j1') ? Response.json(job()) : Response.json(preview())));
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    const file = csv();
    await previewFile(file);
    const box = screen.getByRole('checkbox', { name: /Enviar correo de bienvenida/ });
    expect(box).toBeChecked();
    await userEvent.click(box);
    await userEvent.click(screen.getByRole('button', { name: 'Importar' }));
    await screen.findByRole('progressbar');
    const start = calls.find((c) => c.url.startsWith('/bff/tenant/user-imports?'))!;
    expect(start).toMatchObject({ url: '/bff/tenant/user-imports?sendWelcome=false', method: 'POST', contentType: 'text/csv' });
    expect(start.body).toBe(file);
  });

  it('por defecto lanza la carga con bienvenida y muestra el avance «entregadas al servicio de correo»', async () => {
    const calls = server((url) => (url.includes('?sendWelcome') ? Response.json(job({ status: 'PENDING', processedPeople: 0 }), { status: 202 })
      : url.endsWith('/j1') ? Response.json(job({ processedPeople: 2, createdCount: 2, welcomesQueued: 2, welcomesDelivered: 1 })) : Response.json(preview())));
    const { container } = render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    await userEvent.click(screen.getByRole('button', { name: 'Importar' }));
    expect(calls.some((c) => c.url === '/bff/tenant/user-imports?sendWelcome=true')).toBe(true);
    await waitFor(() => expect(screen.getByRole('progressbar', { name: 'Personas procesadas' })).toHaveAttribute('aria-valuenow', '50'));
    expect(screen.getByText('2 de 4 personas procesadas')).toBeInTheDocument();
    expect(screen.getByText('Bienvenidas entregadas al servicio de correo: 1 de 2')).toBeInTheDocument();
    expect(container.ownerDocument.body).not.toHaveTextContent(/recibid/i);
    expect(screen.queryByLabelText('Archivo CSV')).toBeNull();
    await expectNoA11yViolations(container.ownerDocument.body);
  });

  it('el sondeo se detiene al terminar y entonces ofrece el informe', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let gets = 0;
    server((url) => {
      if (url.endsWith('/j1')) { gets++; return Response.json(gets < 2 ? job() : job({ status: 'COMPLETED', processedPeople: 4, createdCount: 3, errorRows: 1, welcomesQueued: 3, welcomesDelivered: 3 })); }
      return Response.json(preview());
    }, [job()]);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await screen.findByRole('progressbar');
    expect(screen.queryByRole('button', { name: 'Descargar informe' })).toBeNull();
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    expect(await screen.findByRole('button', { name: 'Descargar informe' })).toBeInTheDocument();
    expect(screen.getByText('Terminada')).toBeInTheDocument();
    const after = gets;
    await act(async () => { await vi.advanceTimersByTimeAsync(15_000); });
    expect(gets).toBe(after);
  });

  it('si al abrir hay un trabajo activo muestra su avance en vez del selector de archivo', async () => {
    server((url) => (url.endsWith('/j7') ? Response.json(job({ id: 'j7', processedPeople: 3, welcomesQueued: 2, welcomesDelivered: 2 })) : Response.json(preview())), [job({ id: 'j7' })]);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    expect(await screen.findByText('3 de 4 personas procesadas')).toBeInTheDocument();
    expect(screen.getByText('Importando')).toBeInTheDocument();
    expect(screen.queryByLabelText('Archivo CSV')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Vista previa' })).toBeNull();
  });

  it('sin trabajo activo muestra la última carga terminada encima del selector, para volver a su resumen', async () => {
    const last = job({
      id: 'j9', status: 'COMPLETED', processedPeople: 4, createdCount: 3, existingCount: 1, errorRows: 2, welcomesQueued: 3, welcomesDelivered: 2,
      welcomesFailed: 1, createdAt: '2026-11-10T09:00:00Z', finishedAt: '2026-11-10T09:12:00Z',
    });
    server(() => Response.json(preview()), [last, job({ id: 'j8', status: 'COMPLETED', createdAt: '2026-11-01T09:00:00Z' })]);
    const { container } = render(<ImportUsersDialog open onOpenChange={vi.fn()} />);

    const panel = await screen.findByRole('region', { name: 'Última carga' });
    expect(within(panel).getByText('Terminada')).toBeInTheDocument();
    expect(within(panel).getByText('Creadas').parentElement).toHaveTextContent('3');
    expect(within(panel).getByText('Existentes').parentElement).toHaveTextContent('1');
    expect(within(panel).getByText('Filas con error').parentElement).toHaveTextContent('2');
    expect(within(panel).getByText('Bienvenidas entregadas al servicio de correo: 2 de 3')).toBeInTheDocument();
    expect(within(panel).getByText(/1 bienvenida no se pudo entregar/)).toBeInTheDocument();
    expect(within(panel).getByRole('button', { name: 'Descargar informe' })).toBeInTheDocument();
    // el selector sigue disponible para una carga nueva, debajo
    const picker = screen.getByLabelText('Archivo CSV');
    expect(panel.compareDocumentPosition(picker) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    await expectNoA11yViolations(container.ownerDocument.body);
  });

  it('una última carga detenida dice su motivo; sin cargas anteriores no hay resumen', async () => {
    server(() => Response.json(preview()), [job({ id: 'j9', status: 'FAILED', error: 'launcher-gone', sendWelcome: false, welcomesQueued: 0 })]);
    const { unmount } = render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    const panel = await screen.findByRole('region', { name: 'Última carga' });
    expect(within(panel).getByText('Detenida')).toBeInTheDocument();
    expect(within(panel).getByText('La carga se detuvo: la cuenta de quien la lanzó ya no existe o no está activa.')).toBeInTheDocument();
    expect(within(panel).queryByText(/Bienvenidas entregadas/)).toBeNull();
    unmount();

    server(() => Response.json(preview()), []);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await screen.findByLabelText('Archivo CSV');
    expect(screen.queryByRole('region', { name: 'Última carga' })).toBeNull();
  });

  it('al lanzar una carga nueva el resumen de la anterior deja paso al avance', async () => {
    server((url) => (url.includes('?sendWelcome') ? Response.json(job({ id: 'j10', status: 'PENDING', processedPeople: 0 }), { status: 202 })
      : url.endsWith('/j10') ? Response.json(job({ id: 'j10' })) : Response.json(preview())), [job({ id: 'j9', status: 'COMPLETED' })]);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await screen.findByRole('region', { name: 'Última carga' });
    await previewFile();
    await userEvent.click(screen.getByRole('button', { name: 'Importar' }));
    await screen.findByRole('progressbar');
    expect(screen.queryByRole('region', { name: 'Última carga' })).toBeNull();
  });

  it('sin bienvenida, el avance lo dice en vez de contar entregas', async () => {
    server((url) => (url.endsWith('/j1') ? Response.json(job({ sendWelcome: false, welcomesQueued: 0 })) : Response.json(preview())), [job({ sendWelcome: false, welcomesQueued: 0 })]);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    expect(await screen.findByText(/No se enviaron bienvenidas/)).toBeInTheDocument();
    expect(screen.queryByText(/entregadas al servicio de correo/)).toBeNull();
  });

  it('un trabajo detenido muestra el motivo', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let gets = 0;
    server((url) => (url.endsWith('/j1') ? Response.json(gets++ < 1 ? job() : job({ status: 'FAILED', error: 'launcher-gone' })) : Response.json(preview())), [job()]);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await screen.findByRole('progressbar');
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    expect(await screen.findByText('La carga se detuvo: la cuenta de quien la lanzó ya no existe o no está activa.')).toBeInTheDocument();
    expect(screen.getByText('Detenida')).toBeInTheDocument();
  });

  it('un trabajo retomado sigue a la vista aunque la lista se vuelva a leer sin activos (reconexión)', async () => {
    const list = [job()];
    let gets = 0;
    server((url) => (url.endsWith('/j1') ? Response.json(gets++ < 1 ? job() : job({ status: 'COMPLETED', processedPeople: 4 })) : Response.json(preview())), list);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await screen.findByRole('progressbar');
    list.length = 0;
    await act(async () => { onlineManager.setOnline(false); });
    await act(async () => { onlineManager.setOnline(true); });
    expect(await screen.findByRole('button', { name: 'Descargar informe' })).toBeInTheDocument();
    expect(screen.getByText('Terminada')).toBeInTheDocument();
    expect(screen.queryByLabelText('Archivo CSV')).toBeNull();
  });

  it('el avance y las bienvenidas están en una región que se anuncia', async () => {
    server((url) => (url.endsWith('/j1') ? Response.json(job({ processedPeople: 2, welcomesQueued: 2, welcomesDelivered: 1 })) : Response.json(preview())), [job()]);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    const progress = await screen.findByText('2 de 4 personas procesadas');
    const live = progress.closest('[aria-live="polite"]');
    expect(live).not.toBeNull();
    expect(live).toHaveTextContent('Bienvenidas entregadas al servicio de correo: 1 de 2');
  });

  it('el foco pasa al encabezado de cada paso: vista previa y luego avance', async () => {
    server((url) => (url.includes('?sendWelcome') ? Response.json(job({ status: 'PENDING', processedPeople: 0 }), { status: 202 }) : url.endsWith('/j1') ? Response.json(job()) : Response.json(preview())));
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Resultado de la vista previa' })).toHaveFocus());
    await userEvent.click(screen.getByRole('button', { name: 'Importar' }));
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Avance de la carga' })).toHaveFocus());
  });

  it('al retomar un trabajo en curso el foco va al avance', async () => {
    server((url) => (url.endsWith('/j1') ? Response.json(job()) : Response.json(preview())), [job()]);
    const { container } = render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Avance de la carga' })).toHaveFocus());
    await expectNoA11yViolations(container.ownerDocument.body);
  });

  it('si falla una lectura del avance lo avisa sin perder el último estado', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let gets = 0;
    server((url) => {
      if (!url.endsWith('/j1')) return Response.json(preview());
      gets++;
      return gets === 2 ? problem(503, 'UNAVAILABLE') : Response.json(job({ processedPeople: gets === 1 ? 1 : 3 }));
    }, [job()]);
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await screen.findByText('1 de 4 personas procesadas');
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    expect(await screen.findByText('No se pudo actualizar el progreso; reintentando…')).toBeInTheDocument();
    expect(screen.getByText('1 de 4 personas procesadas')).toBeInTheDocument();
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    expect(await screen.findByText('3 de 4 personas procesadas')).toBeInTheDocument();
    expect(screen.queryByText('No se pudo actualizar el progreso; reintentando…')).toBeNull();
  });

  it('en una vista previa grande muestra todos los errores y las demás filas de 200 en 200', async () => {
    const rows = Array.from({ length: 1000 }, (_, i) => ({
      line: i + 2, email: `p${i}@demo.edu`, username: `p${i}`, outcome: (i % 100 === 99 ? 'ERROR' : 'CREATE') as 'ERROR' | 'CREATE',
      problems: i % 100 === 99 ? ['email-invalid'] : [], notes: [],
    }));
    server(() => Response.json({ rows, summary: { newAccounts: 990, existingAccounts: 0, assignments: 0, errorRows: 10, freeSeats: null, fits: true } }));
    render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
    await previewFile();
    const table = screen.getByRole('table');
    const dataRows = () => within(table).getAllByRole('row').length - 1;
    // los 10 errores (aunque estén al final) y las 200 primeras de las demás
    expect(dataRows()).toBe(210);
    expect(within(table).getByText('p999@demo.edu')).toBeInTheDocument();
    expect(within(table).queryByText('p500@demo.edu')).toBeNull();
    expect(screen.getByText('Se muestran 210 de 1000 filas')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Mostrar más' }));
    expect(dataRows()).toBe(410);
    await userEvent.click(screen.getByRole('checkbox', { name: 'Solo errores' }));
    expect(dataRows()).toBe(10);
    expect(screen.queryByRole('button', { name: 'Mostrar más' })).toBeNull();
  });

  describe('descargas', () => {
    const saved = URL.createObjectURL;
    const savedRevoke = URL.revokeObjectURL;
    afterEach(() => { URL.createObjectURL = saved; URL.revokeObjectURL = savedRevoke; });

    it('descarga el informe de un trabajo terminado', async () => {
      URL.createObjectURL = vi.fn(() => 'blob:informe');
      URL.revokeObjectURL = vi.fn();
      const names: string[] = [];
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) { names.push(this.download); });
      vi.useFakeTimers({ shouldAdvanceTime: true });
      let gets = 0;
      const calls = server((url) => {
        if (url.endsWith('/report')) return new Response('﻿linea;correo\n', { headers: { 'content-type': 'text/csv', 'content-disposition': 'attachment; filename="importacion-2026-11-11.csv"' } });
        return Response.json(gets++ < 1 ? job() : job({ status: 'COMPLETED', processedPeople: 4 }));
      }, [job()]);
      render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
      await screen.findByRole('progressbar');
      await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
      await userEvent.click(await screen.findByRole('button', { name: 'Descargar informe' }));
      await waitFor(() => expect(names).toEqual(['importacion-2026-11-11.csv']));
      expect(calls.some((c) => c.url === '/bff/tenant/user-imports/j1/report')).toBe(true);
    });

    it('descarga el informe de la última carga terminada al volver a abrir', async () => {
      URL.createObjectURL = vi.fn(() => 'blob:informe');
      URL.revokeObjectURL = vi.fn();
      const names: string[] = [];
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) { names.push(this.download); });
      const calls = server((url) => (url.endsWith('/j9/report')
        ? new Response('﻿linea;correo\n', { headers: { 'content-type': 'text/csv', 'content-disposition': 'attachment; filename="importacion-2026-11-10.csv"' } })
        : Response.json(preview())), [job({ id: 'j9', status: 'COMPLETED', processedPeople: 4 })]);
      render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
      const panel = await screen.findByRole('region', { name: 'Última carga' });
      await userEvent.click(within(panel).getByRole('button', { name: 'Descargar informe' }));
      await waitFor(() => expect(names).toEqual(['importacion-2026-11-10.csv']));
      expect(calls.some((c) => c.url === '/bff/tenant/user-imports/j9/report')).toBe(true);
    });

    it('descarga la plantilla en el idioma de la interfaz', async () => {
      const blobs: Blob[] = [];
      URL.createObjectURL = vi.fn((b: Blob) => { blobs.push(b); return 'blob:plantilla'; });
      URL.revokeObjectURL = vi.fn();
      const names: string[] = [];
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) { names.push(this.download); });
      server();
      render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
      await userEvent.click(await screen.findByRole('button', { name: 'Descargar plantilla' }));
      expect(names).toEqual(['plantilla-usuarios.csv']);
      expect(await blobs[0]!.text()).toContain('correo;nombre;usuario;rol;cohorte;curso;rol_curso;paralelo;idioma');
    });
  });

  describe('errores del servidor', () => {
    it('archivo no válido en la vista previa', async () => {
      server(() => problem(422, 'IMPORT_FILE_INVALID', { reason: 'no-email-column' }));
      render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
      await choose();
      await userEvent.click(screen.getByRole('button', { name: 'Vista previa' }));
      expect(await screen.findByRole('alert')).toHaveTextContent('El archivo no es válido: falta la columna «correo» (o «email»).');
    });

    it.each([
      ['IMPORT_BUSY', problem(409, 'IMPORT_BUSY'), 'Ya hay una carga de usuarios en curso; espera a que termine.'],
      ['IMPORT_EXCEEDS_PLAN', problem(409, 'IMPORT_EXCEEDS_PLAN', { newAccounts: 6, freeSeats: 4 }), 'Caben 4 de 6 cuentas nuevas en los cupos libres del plan.'],
      ['IMPORT_FILE_INVALID', problem(422, 'IMPORT_FILE_INVALID', { reason: 'no-valid-rows' }), 'El archivo no es válido: ninguna fila es válida (revisa la vista previa).'],
      ['FORBIDDEN', problem(403, 'FORBIDDEN'), 'No tienes permiso para importar usuarios.'],
    ])('%s al importar', async (_code, response, text) => {
      server((url) => (url.includes('?sendWelcome') ? response : Response.json(preview())));
      render(<ImportUsersDialog open onOpenChange={vi.fn()} />);
      await previewFile();
      await userEvent.click(screen.getByRole('button', { name: 'Importar' }));
      expect(await screen.findByRole('alert')).toHaveTextContent(text);
      expect(screen.queryByRole('progressbar')).toBeNull();
    });
  });
});
