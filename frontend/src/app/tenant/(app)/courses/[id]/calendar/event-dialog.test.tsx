import type { EventView } from '@/lib/calendar/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { mockCoverCrop } from '@/test/cover-crop';
import { act, fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { EventDialog } from './event-dialog';
import { item, material, section } from '../units/fixtures';
import { event, platformMeeting, weeklyOccurrence } from './fixtures';

// Cada prueba tipea en varios campos y abre Selects de Radix: 2,7–3,6 s en solitario, y bajo la
// carga de la suite completa en paralelo superan los 5 s por defecto. Se amplía solo en este fichero.
vi.setConfig({ testTimeout: 20_000 });

let posted: Record<string, unknown>[];
let postedUrls: string[];
let patched: Record<string, unknown>[];
let calls: { url: string; method: string; body?: unknown; headers?: HeadersInit }[];
let failWith: { status: number; code: string } | null;
let cohorts: { id: string; name: string }[];
let cohortsUrls: string[];
let groupsList: { id: string; name: string; idNumber: null; description: string; students: number; teachers: number }[];
let materialUrls: string[];
let onSaved: ReturnType<typeof vi.fn<(e: EventView) => void>>;

beforeEach(() => {
  vi.restoreAllMocks();
  mockCoverCrop();
  posted = []; postedUrls = []; patched = []; calls = []; failWith = null;
  cohorts = [{ id: 'k1', name: 'Turno noche' }]; cohortsUrls = []; materialUrls = []; groupsList = [];
  onSaved = vi.fn<(e: EventView) => void>();
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    // Las cohortes elegibles no cuentan como llamada del guardado: lo que se mira en `calls` es lo que escribe el diálogo.
    if (url.startsWith('/bff/tenant/calendar/cohorts')) { cohortsUrls.push(url); return Response.json(cohorts); }
    // Los paralelos del curso (audiencia «Un paralelo»), tampoco.
    if (url === '/bff/tenant/courses/c1/groups') return Response.json(groupsList);
    // Las unidades del curso (selector «Unidad»), tampoco.
    if (url.startsWith('/bff/tenant/courses/c1/material')) { materialUrls.push(url); return Response.json(units); }
    const body = typeof init?.body === 'string' ? JSON.parse(init.body) : init?.body;
    calls.push({ url, method, body, headers: init?.headers });
    if (url === '/bff/tenant/events/cover' && method === 'POST') {
      return Response.json({ assetId: 'as1', uploadUrl: 'https://s3.example/put/as1', headers: { 'Content-Type': 'image/png' }, expiresAt: '2026-10-15T12:10:00Z' }, { status: 201 });
    }
    if (url === 'https://s3.example/put/as1' && method === 'PUT') return new Response(null, { status: 200 });
    if (url === '/bff/tenant/events/cover/as1/complete') return Response.json({ id: 'as1', status: 'READY', visibility: 'PUBLIC' });
    if (failWith) return Response.json({ status: failWith.status, code: failWith.code, title: 'x' }, { status: failWith.status });
    if (method === 'POST') { posted.push(body); postedUrls.push(url); return Response.json(event({ id: 'new1', ...body }), { status: 201 }); }
    if (method === 'PATCH') { patched.push(body); return Response.json(event({ ...body })); }
    return Response.json({ title: 'not found' }, { status: 404 });
  });
});

const units = material([section('s1', 'Sección 1', 0, []), section('s2', 'Funciones lineales', 1, [item('a', 's2', 'RESOURCES')])], true);

const title = () => screen.getByLabelText(/^Título/);
const when = () => screen.getByLabelText(/^Fecha y hora/) as HTMLInputElement;
/** Encuadra la portada elegida: simula la carga de la imagen en el recortador (jsdom no decodifica) y pulsa «Aplicar». */
const applyCrop = async () => {
  fireEvent.load(await screen.findByRole('img', { name: 'Imagen que se recorta' }));
  await userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));
};
const save = () => userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
/** Elige una opción de un `Select` (Radix: combobox + listbox). */
const pick = async (label: RegExp, option: string) => {
  await userEvent.click(screen.getByRole('combobox', { name: label }));
  await userEvent.click(await screen.findByRole('option', { name: option }));
};
const fillOnline = async () => {
  await userEvent.type(title(), 'Clase en vivo');
  fireEvent.change(when(), { target: { value: '2026-11-03T10:00' } });
  await userEvent.type(screen.getByLabelText(/^Enlace de la reunión/), 'https://zoom.us/j/1');
};

describe('EventDialog', () => {
  it('creates an online event converting the wall-clock time in the chosen zone', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    expect(screen.getByRole('dialog', { name: 'Nuevo evento' })).toBeInTheDocument();
    await fillOnline();
    await pick(/^Duración/, '1 h 30 min');
    await userEvent.type(screen.getByRole('textbox', { name: 'Descripción' }), 'Traer dudas');
    await save();
    await waitFor(() => expect(posted).toHaveLength(1));
    expect(posted[0]).toEqual({ title: 'Clase en vivo', description: 'Traer dudas', startsAt: '2026-11-03T15:00:00.000Z', durationMinutes: 90,
      timezone: 'America/Guayaquil', locationKind: 'ONLINE', locationUrl: 'https://zoom.us/j/1', audience: { cohortId: null, groupId: null }, section: { sectionId: null } });
    expect(postedUrls[0]).toBe('/bff/tenant/courses/c1/events');
    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(expect.objectContaining({ id: 'new1' })));
  });

  it('converts with another zone picked in the time zone select', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    await pick(/^Zona horaria/, 'Europe/Madrid');
    await save();
    await waitFor(() => expect(posted[0]).toMatchObject({ startsAt: '2026-11-03T09:00:00.000Z', timezone: 'Europe/Madrid', durationMinutes: 60 }));
  });

  it('offers the user zone first in the time zone select', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await userEvent.click(screen.getByRole('combobox', { name: /^Zona horaria/ }));
    const options = await screen.findAllByRole('option');
    expect(options[0]).toHaveTextContent('America/Guayaquil');
    expect(options.map((o) => o.textContent)).toContain('UTC');
  });

  it('posts institution events to /events when courseId is null', async () => {
    render(<EventDialog meetingsEnabled={false} courseId={null} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    await save();
    await waitFor(() => expect(postedUrls).toEqual(['/bff/tenant/events']));
  });

  it('switching to in-person asks for an address and drops the url', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    await pick(/^Modalidad/, 'Presencial');
    expect(screen.queryByLabelText(/^Enlace de la reunión/)).toBeNull();
    await save();
    expect(await screen.findByText('Indica la dirección o el aula.')).toBeInTheDocument();
    expect(posted).toHaveLength(0);
    await userEvent.type(screen.getByLabelText(/^Dirección/), 'Aula 204');
    await save();
    await waitFor(() => expect(posted).toHaveLength(1));
    expect(posted[0]).toMatchObject({ locationKind: 'IN_PERSON', locationAddress: 'Aula 204' });
    expect(posted[0]).not.toHaveProperty('locationUrl');
  });

  it('rejects a non-https url before sending', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await userEvent.type(title(), 'Clase');
    fireEvent.change(when(), { target: { value: '2026-11-03T10:00' } });
    await userEvent.type(screen.getByLabelText(/^Enlace de la reunión/), 'http://zoom.us/j/1');
    await save();
    expect(await screen.findByText('Debe empezar por https://')).toBeInTheDocument();
    expect(screen.getByLabelText(/^Enlace de la reunión/)).toHaveAttribute('aria-invalid', 'true');
    expect(posted).toHaveLength(0);
  });

  it('requires a date, a title and the meeting link', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await save();
    expect(await screen.findByText('Escribe un título.')).toBeInTheDocument();
    expect(screen.getByText('Indica la fecha y la hora.')).toBeInTheDocument();
    expect(screen.getByText('Pega el enlace de la reunión.')).toBeInTheDocument();
    expect(title()).toHaveAttribute('aria-invalid', 'true');
    expect(when()).toHaveAttribute('aria-invalid', 'true');
    expect(calls).toHaveLength(0);
  });

  it('edits an existing event prefilled in its zone and sends only the changed fields', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ timezone: 'America/Guayaquil' })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
    expect(screen.getByRole('dialog', { name: 'Editar evento' })).toBeInTheDocument();
    expect(when()).toHaveValue('2026-11-03T10:00');
    expect(screen.getByRole('combobox', { name: /^Zona horaria/ })).toHaveTextContent('America/Guayaquil');
    expect(screen.getByLabelText(/^Enlace de la reunión/)).toHaveValue('https://zoom.us/j/1');
    await userEvent.clear(title());
    await userEvent.type(title(), 'Otro');
    await save();
    await waitFor(() => expect(patched[0]).toEqual({ title: 'Otro' }));
    expect(calls[0]).toMatchObject({ method: 'PATCH', url: '/bff/tenant/events/e1?scope=THIS' });
    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(expect.objectContaining({ title: 'Otro' })));
  });

  it('compares the start by instant: the same instant in another zone only changes the zone', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ timezone: 'America/Guayaquil' })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
    await pick(/^Zona horaria/, 'UTC');
    fireEvent.change(when(), { target: { value: '2026-11-03T15:00' } });
    await save();
    await waitFor(() => expect(patched[0]).toEqual({ timezone: 'UTC' }));
  });

  it('sends the new start and duration when they change', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" event={event()} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
    fireEvent.change(when(), { target: { value: '2026-11-10T10:00' } });
    await pick(/^Duración/, '2 h');
    await save();
    await waitFor(() => expect(patched[0]).toEqual({ startsAt: '2026-11-10T15:00:00.000Z', durationMinutes: 120 }));
  });

  it('shows the translated server error and keeps the draft', async () => {
    failWith = { status: 422, code: 'EVENT_INVALID_WINDOW' };
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    await save();
    expect(await screen.findByRole('alert')).toHaveTextContent('La fecha debe estar entre hace un año y dentro de dos');
    expect(title()).toHaveValue('Clase en vivo');
    expect(when()).toHaveValue('2026-11-03T10:00');
    expect(onSaved).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Guardar' })).toBeEnabled();
  });

  it('si el periodo del curso se cerró con el diálogo abierto (COURSE_READ_ONLY) lo dice y conserva el borrador', async () => {
    failWith = { status: 409, code: 'COURSE_READ_ONLY' };
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    await save();
    expect(await screen.findByRole('alert')).toHaveTextContent('El periodo de este curso está cerrado: es de solo lectura y no admite cambios.');
    expect(title()).toHaveValue('Clase en vivo');
    expect(onSaved).not.toHaveBeenCalled();
  });

  it('falls back to a generic message for unknown server errors', async () => {
    failWith = { status: 500, code: 'INTERNAL_ERROR' };
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    await save();
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudo guardar el evento. Inténtalo de nuevo.');
  });

  it('saves only once on a double click', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    await userEvent.dblClick(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(onSaved).toHaveBeenCalledTimes(1));
    expect(posted).toHaveLength(1);
  });

  it('uploads a cover and sends its assetId', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    const file = new File(['png'], 'portada.png', { type: 'image/png' });
    await userEvent.upload(screen.getByLabelText(/^Portada/), file);
    expect(screen.queryByRole('img', { name: 'Vista previa de la portada' })).toBeNull();
    await applyCrop();
    expect(await screen.findByRole('img', { name: 'Vista previa de la portada' })).toHaveAttribute('src', expect.stringMatching(/^data:image\/webp/));
    await save();
    await waitFor(() => expect(posted).toHaveLength(1));
    expect(posted[0]).toMatchObject({ coverAssetId: 'as1' });
    const ticket = calls.find((c) => c.url === '/bff/tenant/events/cover');
    expect(ticket?.body).toEqual({ courseId: 'c1', filename: 'portada.webp', contentType: 'image/webp', sizeBytes: 'cropped'.length });
    const put = calls.find((c) => c.method === 'PUT');
    expect(put).toMatchObject({ url: 'https://s3.example/put/as1', headers: { 'Content-Type': 'image/png' } });
    expect((put?.body as File).type).toBe('image/webp');
    expect(calls.map((c) => c.url)).toEqual(['/bff/tenant/events/cover', 'https://s3.example/put/as1', '/bff/tenant/events/cover/as1/complete', '/bff/tenant/courses/c1/events']);
  });

  it('removes a picked cover with Quitar and rejects one over 5 MB', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await userEvent.upload(screen.getByLabelText(/^Portada/), new File([new Uint8Array(5 * 1024 * 1024 + 1)], 'grande.png', { type: 'image/png' }));
    expect(await screen.findByText('La portada supera los 5 MB.')).toBeInTheDocument();
    expect(screen.queryByRole('img', { name: 'Vista previa de la portada' })).toBeNull();
    await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['png'], 'portada.png', { type: 'image/png' }));
    await applyCrop();
    expect(await screen.findByRole('img', { name: 'Vista previa de la portada' })).toBeInTheDocument();
    expect(screen.queryByText('La portada supera los 5 MB.')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar' }));
    expect(screen.queryByRole('img', { name: 'Vista previa de la portada' })).toBeNull();
    await fillOnline();
    await save();
    await waitFor(() => expect(posted).toHaveLength(1));
    expect(posted[0]).not.toHaveProperty('coverAssetId');
    expect(calls.some((c) => c.url.includes('/events/cover'))).toBe(false);
  });

  it('uploads the cover again after the server rejects it as invalid', async () => {
    failWith = { status: 422, code: 'EVENT_COVER_INVALID' };
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await fillOnline();
    await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['png'], 'portada.png', { type: 'image/png' }));
    await applyCrop();
    await screen.findByRole('img', { name: 'Vista previa de la portada' });
    await save();
    expect(await screen.findByRole('alert')).toHaveTextContent('La portada no es válida: súbela de nuevo');
    failWith = null;
    await save();
    await waitFor(() => expect(posted).toHaveLength(1));
    expect(calls.filter((c) => c.url === '/bff/tenant/events/cover')).toHaveLength(2);
    expect(posted[0]).toMatchObject({ coverAssetId: 'as1' });
  });

  describe('while the cover is being cropped', () => {
    const startCrop = async () => {
      await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['png'], 'portada.png', { type: 'image/png' }));
      fireEvent.load(await screen.findByRole('img', { name: 'Imagen que se recorta' }));
    };

    it('Guardar does not submit: it asks to apply or cancel the crop, and saves once that is done', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await startCrop();
      await save();
      expect(await screen.findByText('Aplica o cancela el recorte de la portada.')).toBeInTheDocument();
      expect(calls).toEqual([]);
      expect(onSaved).not.toHaveBeenCalled();
      await userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));
      await screen.findByRole('img', { name: 'Vista previa de la portada' });
      expect(screen.queryByText('Aplica o cancela el recorte de la portada.')).toBeNull();
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
    });

    it('Escape cancels the crop and keeps the dialog open; a second Escape closes it', async () => {
      const onClose = vi.fn();
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={onClose} onSaved={onSaved} />);
      await startCrop();
      await userEvent.keyboard('{Escape}');
      expect(screen.queryByRole('group', { name: 'Encuadra la portada' })).toBeNull();
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(onClose).not.toHaveBeenCalled();
      expect(screen.getByLabelText(/^Portada/)).toHaveFocus();
      await userEvent.keyboard('{Escape}');
      expect(onClose).toHaveBeenCalledTimes(1);
    });
  });

  describe('with a controllable FileReader', () => {
    let readers: { file: File; onload: (() => void) | null; result: string | null; aborted: boolean }[];
    const load = (i: number) => act(() => { const r = readers[i]!; r.result = `data:${r.file.type};name=${r.file.name}`; r.onload?.(); });
    const preview = () => screen.queryByRole('img', { name: 'Vista previa de la portada' });
    const cropperImage = () => screen.queryByRole('img', { name: 'Imagen que se recorta' });
    beforeEach(() => {
      readers = [];
      vi.stubGlobal('FileReader', class {
        onload: (() => void) | null = null; result: string | null = null; aborted = false; file!: File;
        readAsDataURL(file: File) { this.file = file; readers.push(this); }
        abort() { this.aborted = true; }
      });
    });
    afterEach(() => vi.unstubAllGlobals());

    it('ignores a file that finishes reading after a newer pick', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['a'], 'a.png', { type: 'image/png' }));
      await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['b'], 'b.png', { type: 'image/png' }));
      load(1);
      expect(cropperImage()).toHaveAttribute('src', 'data:image/png;name=b.png');
      load(0);
      expect(cropperImage()).toHaveAttribute('src', 'data:image/png;name=b.png');
      expect(readers[0]!.aborted).toBe(true);
      expect(preview()).toBeNull();
    });

    it('Quitar discards a file still being read', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['a'], 'a.png', { type: 'image/png' }));
      load(0);
      fireEvent.load(screen.getByRole('img', { name: 'Imagen que se recorta' }));
      await userEvent.click(screen.getByRole('button', { name: 'Aplicar' }));
      await waitFor(() => expect(readers).toHaveLength(2));
      load(1);
      expect(await screen.findByRole('img', { name: 'Vista previa de la portada' })).toHaveAttribute('src', 'data:image/webp;name=a.webp');
      await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['b'], 'b.png', { type: 'image/png' }));
      await userEvent.click(screen.getByRole('button', { name: 'Quitar' }));
      load(2);
      expect(preview()).toBeNull();
      expect(cropperImage()).toBeNull();
      expect(readers[2]!.aborted).toBe(true);
    });

    it('aborts the read on unmount', async () => {
      const { unmount } = render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.upload(screen.getByLabelText(/^Portada/), new File(['a'], 'a.png', { type: 'image/png' }));
      unmount();
      expect(readers[0]!.aborted).toBe(true);
    });
  });

  it('shows the current cover of an edited event', () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ coverUrl: 'https://cdn.example/c.png' })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
    expect(screen.getByRole('img', { name: 'Vista previa de la portada' })).toHaveAttribute('src', 'https://cdn.example/c.png');
  });

  it('Cancelar closes without saving', async () => {
    const onClose = vi.fn();
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={onClose} onSaved={onSaved} />);
    await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancelar' }));
    expect(onClose).toHaveBeenCalled();
    expect(calls).toHaveLength(0);
  });

  describe('recurrence', () => {
    const body = (i = 0) => patched[i] as Record<string, unknown>;

    it('creates a weekly series with the start day and a count', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await pick(/Repetir/, 'Cada semana');
      await userEvent.click(screen.getByRole('button', { name: /jueves/i }));
      expect(screen.getByText(/martes y jueves/)).toBeInTheDocument();
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]!.recurrence).toEqual({ freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], count: 10 });
    });

    it('shows the block disabled until the date is picked', () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      expect(screen.getByRole('combobox', { name: /Repetir/ })).toBeDisabled();
      expect(screen.getByText('Elige primero la fecha')).toBeInTheDocument();
    });

    it('does not send recurrence when the event does not repeat', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]).not.toHaveProperty('recurrence');
    });

    it('the start weekday chip is pressed and disabled', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await pick(/Repetir/, 'Cada semana');
      const tuesday = screen.getByRole('button', { name: /martes/i });
      expect(tuesday).toHaveAttribute('aria-pressed', 'true');
      expect(tuesday).toBeDisabled();
      expect(screen.getByRole('button', { name: /jueves/i })).toHaveAttribute('aria-pressed', 'false');
    });

    it('ends on a date when the until radio is chosen', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await pick(/Repetir/, 'Cada día');
      await userEvent.click(screen.getByRole('radio', { name: 'El' }));
      fireEvent.change(screen.getByLabelText(/Termina el/i), { target: { value: '2026-11-10' } });
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]!.recurrence).toEqual({ freq: 'DAILY', interval: 1, until: '2026-11-10' });
    });

    it('shows the count error and does not submit', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await pick(/Repetir/, 'Cada día');
      await userEvent.clear(screen.getByLabelText(/veces/));
      await userEvent.type(screen.getByLabelText(/veces/), '150');
      await save();
      expect(await screen.findByRole('alert')).toHaveTextContent(/entre 1 y 100/);
      expect(posted).toHaveLength(0);
    });

    it('editing an occurrence asks for the scope and sends THIS by default without recurrence', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      expect(screen.getByRole('radio', { name: 'Solo este evento' })).toBeChecked();
      expect(screen.getByRole('combobox', { name: /Repetir/ })).toBeDisabled();
      await userEvent.clear(title());
      await userEvent.type(title(), 'Clase especial');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(calls[0]!.url).toContain('scope=THIS');
      expect(body()).toEqual({ title: 'Clase especial' });
    });

    it('with "all events" a changed rule is sent with scope ALL', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      expect(screen.getByText(/a partir de este evento/)).toBeInTheDocument();
      expect(screen.getByRole('combobox', { name: /Repetir/ })).toBeEnabled();
      await userEvent.click(screen.getByRole('button', { name: /lunes/i }));
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(calls[0]!.url).toContain('scope=ALL');
      expect((body().recurrence as { weekdays: string[] }).weekdays).toEqual(['MO', 'TU', 'TH']);
    });

    it('with "all events" and an unchanged rule it sends no recurrence', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      await userEvent.clear(title());
      await userEvent.type(title(), 'Nuevo nombre');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(calls[0]!.url).toContain('scope=ALL');
      expect(body()).toEqual({ title: 'Nuevo nombre' });
    });

    it('warns that future events are recreated when the rule, the day or the zone changes, but not for a title change', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      const warning = /La nueva repetición se aplica desde este evento; los anteriores no cambian/;
      expect(screen.queryByText(warning)).toBeNull();
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      await userEvent.clear(title());
      await userEvent.type(title(), 'Solo el título');
      expect(screen.queryByText(warning)).toBeNull();
      await userEvent.click(screen.getByRole('button', { name: /lunes/i }));
      expect(screen.getByText(warning)).toBeInTheDocument();
      await userEvent.click(screen.getByRole('button', { name: /lunes/i }));
      expect(screen.queryByText(warning)).toBeNull();
      fireEvent.change(when(), { target: { value: '2026-11-04T10:00' } });
      expect(screen.getByText(warning)).toBeInTheDocument();
      fireEvent.change(when(), { target: { value: '2026-11-03T10:00' } });
      expect(screen.queryByText(warning)).toBeNull();
      await pick(/^Zona horaria/, 'Europe/Madrid');
      expect(screen.getByText(warning)).toBeInTheDocument();
    });

    it('does not warn with the "this event" scope even if the day changes', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      fireEvent.change(when(), { target: { value: '2026-11-04T10:00' } });
      expect(screen.queryByText(/La nueva repetición se aplica desde este evento/)).toBeNull();
    });

    it('turns an event without series into a series with scope ALL', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={event()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      expect(screen.queryByRole('radio', { name: 'Solo este evento' })).toBeNull();
      await pick(/Repetir/, 'Cada día');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(calls[0]!.url).toContain('scope=ALL');
      expect(body().recurrence).toEqual({ freq: 'DAILY', interval: 1, count: 10 });
    });

    it('shows the translated server error for an invalid recurrence', async () => {
      failWith = { status: 422, code: 'EVENT_RECURRENCE_INVALID' };
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await pick(/Repetir/, 'Cada día');
      await save();
      expect(await screen.findByRole('alert')).toHaveTextContent('La repetición no es válida');
    });

    it('with "all events" from an occurrence detached to another day, a title change sends no recurrence', async () => {
      const friday = weeklyOccurrence({ detached: true, startsAt: '2026-11-06T15:00:00Z', endsAt: '2026-11-06T16:00:00Z' });
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={friday} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      expect(screen.queryByText(/La nueva repetición se aplica/)).toBeNull();
      await userEvent.clear(title());
      await userEvent.type(title(), 'Nuevo nombre');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(calls[0]!.url).toContain('scope=ALL');
      expect(body()).toEqual({ title: 'Nuevo nombre' });
    });

    it('with "all events" the count starts with the occurrences left from this one', async () => {
      const tenth = weeklyOccurrence({ startsAt: '2026-11-10T15:00:00Z', endsAt: '2026-11-10T16:00:00Z' });
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={tenth} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      // «Solo este evento» muestra la serie tal cual (6 veces); «Todos», las que quedan desde el 10 (10, 12, 17 y 19).
      expect(screen.getByLabelText(/veces/)).toHaveValue(6);
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      expect(screen.getByLabelText(/veces/)).toHaveValue(4);
      expect(screen.queryByText(/La nueva repetición se aplica/)).toBeNull();
      await userEvent.clear(title());
      await userEvent.type(title(), 'Nuevo nombre');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(body()).toEqual({ title: 'Nuevo nombre' });
    });

    it('creating a weekly series and then changing the date replaces the start weekday and moves an until that falls before it', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await pick(/Repetir/, 'Cada semana');
      await userEvent.click(screen.getByRole('button', { name: /jueves/i }));
      await userEvent.click(screen.getByRole('radio', { name: 'El' }));
      fireEvent.change(screen.getByLabelText(/Termina el/i), { target: { value: '2026-11-10' } });
      fireEvent.change(when(), { target: { value: '2026-11-18T10:00' } });   // miércoles
      expect(screen.getByRole('button', { name: /martes/i })).toHaveAttribute('aria-pressed', 'false');
      expect(screen.getByRole('button', { name: /miércoles/i })).toHaveAttribute('aria-pressed', 'true');
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]!.recurrence).toEqual({ freq: 'WEEKLY', interval: 1, weekdays: ['WE', 'TH'], until: '2027-02-18' });
    });

    it('with "all events" changing the date replaces the start weekday of the rule', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      fireEvent.change(when(), { target: { value: '2026-11-04T10:00' } });   // miércoles
      expect(screen.getByRole('button', { name: /martes/i })).toHaveAttribute('aria-pressed', 'false');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(body()).toEqual({ startsAt: '2026-11-04T15:00:00.000Z', recurrence: { freq: 'WEEKLY', interval: 1, weekdays: ['WE', 'TH'], count: 6 } });
    });

    it('explains a day already taken by another occurrence of the series', async () => {
      failWith = { status: 409, code: 'CONFLICT' };
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      fireEvent.change(when(), { target: { value: '2026-11-05T10:00' } });
      await save();
      expect(await screen.findByRole('alert')).toHaveTextContent('Ese día ya lo ocupa otra ocurrencia de la serie.');
    });

    it('has no axe violations with the weekly block open', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence()} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      await userEvent.click(screen.getByRole('button', { name: /lunes/i }));
      await expectNoA11yViolations(document.body);
    });
  });

  describe('unit (Unidad)', () => {
    const unitSelect = () => screen.getByRole('combobox', { name: /^Unidad/ });

    it('is offered only for course events, listing the units of the course', async () => {
      const { unmount } = render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      expect(unitSelect()).toHaveTextContent('Sin unidad');
      await userEvent.click(unitSelect());
      expect((await screen.findAllByRole('option')).map((o) => o.textContent)).toEqual(['Sin unidad', 'Unidad 1', 'Funciones lineales']);
      expect(materialUrls[0]).toBe('/bff/tenant/courses/c1/material');
      unmount();
      render(<EventDialog meetingsEnabled={false} courseId={null} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      expect(screen.queryByRole('combobox', { name: /^Unidad/ })).toBeNull();
    });

    it('creates with initialSection preselected and sends its id', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" initialSection="s2" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      // El nombre llega con las unidades del curso.
      await waitFor(() => expect(unitSelect()).toHaveTextContent('Funciones lineales'));
      await fillOnline();
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]!.section).toEqual({ sectionId: 's2' });
    });

    it('does not send the unit of an institution event', async () => {
      render(<EventDialog meetingsEnabled={false} courseId={null} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]).not.toHaveProperty('section');
    });

    it('shows the unit of the edited event even when it is not among the loaded units', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ section: { id: 's9', title: 'Estadística', position: 8 } })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      // Ya antes de que lleguen las unidades del curso.
      expect(unitSelect()).toHaveTextContent('Estadística');
      await waitFor(() => expect(materialUrls).toHaveLength(1));
      expect(unitSelect()).toHaveTextContent('Estadística');
      await userEvent.clear(title());
      await userEvent.type(title(), 'Otro');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ title: 'Otro' });
    });

    it('editing without touching the unit does not send it; changing it does', async () => {
      const inUnit = event({ section: { id: 's2', title: 'Funciones lineales', position: 1 } });
      const { unmount } = render(<EventDialog meetingsEnabled={false} courseId="c1" event={inUnit} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      await waitFor(() => expect(unitSelect()).toHaveTextContent('Funciones lineales'));
      await userEvent.clear(title());
      await userEvent.type(title(), 'Otro');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ title: 'Otro' });
      unmount();
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={inUnit} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      await pick(/^Unidad/, 'Sin unidad');
      await save();
      await waitFor(() => expect(patched).toHaveLength(2));
      expect(patched[1]).toEqual({ section: { sectionId: null } });
    });
  });

  describe('audience (Para)', () => {
    const cohortRadio = () => screen.findByRole('radio', { name: 'Una cohorte' });
    const cohortSelect = () => screen.getByRole('combobox', { name: /^Cohorte/ });
    const nightShift = { id: 'k1', name: 'Turno noche' };

    it('creates an event limited to a cohort and sends its id', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      expect(await screen.findByRole('radio', { name: 'Todo el curso' })).toBeChecked();
      expect(screen.queryByRole('combobox', { name: /^Cohorte/ })).toBeNull();
      await userEvent.click(await cohortRadio());
      await pick(/^Cohorte/, 'Turno noche');
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]!.audience).toEqual({ cohortId: 'k1', groupId: null });
      // Guardar invalida el calendario (también esta lista), así que puede pedirse otra vez; siempre la del mismo curso.
      expect(new Set(cohortsUrls)).toEqual(new Set(['/bff/tenant/calendar/cohorts?courseId=c1']));
    });

    it('sends a null cohort for the whole course', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await screen.findByRole('radio', { name: 'Todo el curso' });
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]!.audience).toEqual({ cohortId: null, groupId: null });
    });

    it('asks for a cohort when "Una cohorte" has none chosen and sends nothing', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await userEvent.click(await cohortRadio());
      await save();
      expect(await screen.findByText('Elige una cohorte')).toBeInTheDocument();
      expect(cohortSelect()).toHaveAttribute('aria-invalid', 'true');
      expect(posted).toHaveLength(0);
      expect(calls).toHaveLength(0);
    });

    it('does not show "Para" when there are no eligible cohorts', async () => {
      cohorts = [];
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await waitFor(() => expect(cohortsUrls).toHaveLength(1));
      expect(screen.queryByText('Para')).toBeNull();
      expect(screen.queryByRole('radio', { name: 'Todo el curso' })).toBeNull();
    });

    it('names the first option after the institution for an institution event', async () => {
      render(<EventDialog meetingsEnabled={false} courseId={null} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      expect(await screen.findByRole('radio', { name: 'Toda la institución' })).toBeChecked();
      expect(screen.queryByRole('radio', { name: 'Todo el curso' })).toBeNull();
      expect(cohortsUrls).toEqual(['/bff/tenant/calendar/cohorts']);
    });

    it('editing without touching the cohort does not send the audience; changing it does', async () => {
      const { unmount } = render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ cohort: nightShift })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      expect(await cohortRadio()).toBeChecked();
      expect(cohortSelect()).toHaveTextContent('Turno noche');
      await userEvent.clear(title());
      await userEvent.type(title(), 'Otro');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ title: 'Otro' });
      unmount();
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ cohort: nightShift })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(await screen.findByRole('radio', { name: 'Todo el curso' }));
      await save();
      await waitFor(() => expect(patched).toHaveLength(2));
      expect(patched[1]).toEqual({ audience: { cohortId: null, groupId: null } });
    });

    it('limits a whole-course event to a cohort when editing', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={event()} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(await cohortRadio());
      await pick(/^Cohorte/, 'Turno noche');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ audience: { cohortId: 'k1', groupId: null } });
    });

    it('shows the cohort of the event as selected even if it is no longer eligible', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ cohort: { id: 'k9', name: 'Turno mañana' } })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      expect(await cohortRadio()).toBeChecked();
      expect(cohortSelect()).toHaveTextContent('Turno mañana');
      await userEvent.click(cohortSelect());
      expect(await screen.findByRole('option', { name: 'Turno mañana' })).toBeInTheDocument();
      expect(screen.getByRole('option', { name: 'Turno noche' })).toBeInTheDocument();
    });

    it('in a series occurrence the audience is disabled with "Solo este evento" and enabled with "Todos"', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence({ cohort: nightShift })} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      expect(await cohortRadio()).toBeDisabled();
      expect(screen.getByRole('radio', { name: 'Todo el curso' })).toBeDisabled();
      expect(cohortSelect()).toBeDisabled();
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      expect(await cohortRadio()).toBeEnabled();
      expect(cohortSelect()).toBeEnabled();
      await userEvent.click(screen.getByRole('radio', { name: 'Todo el curso' }));
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(calls[0]!.url).toContain('scope=ALL');
      expect(patched[0]).toEqual({ audience: { cohortId: null, groupId: null } });
    });

    it('never sends the audience with "Solo este evento", even if it was changed under "Todos"', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={weeklyOccurrence({ cohort: nightShift })} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(screen.getByRole('radio', { name: 'Todos los eventos de la serie' }));
      await userEvent.click(await screen.findByRole('radio', { name: 'Todo el curso' }));
      await userEvent.click(screen.getByRole('radio', { name: 'Solo este evento' }));
      expect(await cohortRadio()).toBeChecked();
      await userEvent.clear(title());
      await userEvent.type(title(), 'Solo el título');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(calls[0]!.url).toContain('scope=THIS');
      expect(patched[0]).toEqual({ title: 'Solo el título' });
    });

    it('shows the translated server error for an invalid cohort', async () => {
      failWith = { status: 422, code: 'EVENT_COHORT_INVALID' };
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await userEvent.click(await cohortRadio());
      await pick(/^Cohorte/, 'Turno noche');
      await save();
      expect(await screen.findByRole('alert')).toHaveTextContent('La cohorte no es válida para este evento.');
    });

    it('has no axe violations with the cohort selector open', async () => {
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(await cohortRadio());
      await save();
      await screen.findByText('Elige una cohorte');
      await expectNoA11yViolations(document.body);
    });
  });

  it('has no axe violations', async () => {
    render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
    await save();
    await screen.findByText('Escribe un título.');
    await expectNoA11yViolations(document.body);
  });

  describe('audience: un paralelo', () => {
    const groupRadio = () => screen.findByRole('radio', { name: 'Un paralelo' });
    const groupSelect = () => screen.getByRole('combobox', { name: /^Paralelo/ });
    const sectionA = { id: 'g1', name: 'Paralelo A', idNumber: null, description: '', students: 3, teachers: 1 };

    it('el diálogo de evento ofrece «Un paralelo» y envía audience.groupId', async () => {
      groupsList = [sectionA];
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await userEvent.click(await groupRadio());
      await pick(/^Paralelo/, 'Paralelo A');
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]!.audience).toEqual({ cohortId: null, groupId: 'g1' });
    });

    it('elegir un paralelo deselecciona la cohorte, y al revés', async () => {
      groupsList = [sectionA];
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await userEvent.click(await screen.findByRole('radio', { name: 'Una cohorte' }));
      await pick(/^Cohorte/, 'Turno noche');
      await userEvent.click(await groupRadio());
      expect(screen.getByRole('radio', { name: 'Una cohorte' })).not.toBeChecked();
      expect(screen.queryByRole('combobox', { name: /^Cohorte/ })).toBeNull();
      await pick(/^Paralelo/, 'Paralelo A');
      // Volver a la cohorte descarta el paralelo: nunca viajan los dos a la vez (422 EVENT_GROUP_INVALID).
      await userEvent.click(screen.getByRole('radio', { name: 'Una cohorte' }));
      await pick(/^Cohorte/, 'Turno noche');
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]!.audience).toEqual({ cohortId: 'k1', groupId: null });
    });

    it('pide un paralelo cuando se elige «Un paralelo» sin escoger y no envía nada', async () => {
      groupsList = [sectionA];
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await userEvent.click(await groupRadio());
      await save();
      expect(await screen.findByText('Elige un paralelo')).toBeInTheDocument();
      expect(groupSelect()).toHaveAttribute('aria-invalid', 'true');
      expect(posted).toHaveLength(0);
    });

    it('un evento con paralelo abre el diálogo con esa audiencia; sin tocarla no la envía', async () => {
      groupsList = [sectionA];
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ group: { id: 'g1', name: 'Paralelo A' } })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      expect(await groupRadio()).toBeChecked();
      expect(groupSelect()).toHaveTextContent('Paralelo A');
      await userEvent.clear(title());
      await userEvent.type(title(), 'Otro');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ title: 'Otro' });
    });

    it('pasar de un paralelo a todo el curso envía la audiencia con los dos campos', async () => {
      groupsList = [sectionA];
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ group: { id: 'g1', name: 'Paralelo A' } })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(await screen.findByRole('radio', { name: 'Todo el curso' }));
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ audience: { cohortId: null, groupId: null } });
    });

    it('el paralelo del evento sigue seleccionable aunque quien edita ya no lo vea', async () => {
      groupsList = [sectionA];
      render(<EventDialog meetingsEnabled={false} courseId="c1" event={event({ group: { id: 'g9', name: 'Paralelo Z' } })} defaultTimezone="UTC" onClose={() => {}} onSaved={onSaved} />);
      expect(await groupRadio()).toBeChecked();
      expect(groupSelect()).toHaveTextContent('Paralelo Z');
    });

    it('un 422 EVENT_GROUP_INVALID se explica con su texto', async () => {
      groupsList = [sectionA];
      render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await fillOnline();
      await userEvent.click(await groupRadio());
      await pick(/^Paralelo/, 'Paralelo A');
      failWith = { status: 422, code: 'EVENT_GROUP_INVALID' };
      await save();
      expect(await screen.findByText('El paralelo no es válido para este evento.')).toBeInTheDocument();
    });

    it('sin paralelos no aparece la opción «Un paralelo» y la audiencia es la de siempre', async () => {
      const { container } = render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      expect(await screen.findByRole('radio', { name: 'Una cohorte' })).toBeInTheDocument();
      expect(screen.queryByRole('radio', { name: 'Un paralelo' })).toBeNull();
      await expectNoA11yViolations(container);
    });

    it('un evento de la institución no ofrece paralelos', async () => {
      groupsList = [sectionA];
      render(<EventDialog meetingsEnabled={false} courseId={null} defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await screen.findByRole('radio', { name: 'Toda la institución' });
      expect(screen.queryByRole('radio', { name: 'Un paralelo' })).toBeNull();
    });

    it('el grupo de audiencia con paralelos no tiene violaciones de accesibilidad', async () => {
      groupsList = [sectionA];
      const { container } = render(<EventDialog meetingsEnabled={false} courseId="c1" defaultTimezone="America/Guayaquil" onClose={() => {}} onSaved={onSaved} />);
      await userEvent.click(await groupRadio());
      await expectNoA11yViolations(container);
    });
  });

  describe('meeting on the platform', () => {
    const dialog = (props: Partial<Parameters<typeof EventDialog>[0]> = {}) =>
      render(<EventDialog courseId="c1" defaultTimezone="America/Guayaquil" meetingsEnabled onClose={() => {}} onSaved={onSaved} {...props} />);
    const platformEvent = () => event({ meeting: platformMeeting(), locationUrl: 'https://aulas.test/meet/e1' });
    const platformRadio = () => screen.getByRole('radio', { name: /Reunión en la plataforma/ });
    const externalRadio = () => screen.getByRole('radio', { name: /Enlace externo/ });
    const confirmSwitch = async () => {
      const alert = await screen.findByRole('alertdialog');
      expect(within(alert).getByText('Las grabaciones existentes se conservan.')).toBeInTheDocument();
      await userEvent.click(within(alert).getByRole('button', { name: 'Guardar' }));
    };

    it('createsWithPlatformProvider: creates a platform meeting without a url', async () => {
      dialog();
      expect(externalRadio()).toBeChecked();
      await userEvent.type(title(), 'Clase en vivo');
      fireEvent.change(when(), { target: { value: '2026-11-03T10:00' } });
      await userEvent.click(platformRadio());
      expect(screen.queryByLabelText(/^Enlace de la reunión/)).toBeNull();
      // neutral: the institution's provider may be Nexora, which never records
      expect(screen.getByText('La reunión se abre 15 min antes. Se graba solo si el servicio de reuniones de la institución lo permite')).toBeInTheDocument();
      expect(screen.queryByText(/se graba automáticamente/)).toBeNull();
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]).toEqual({ title: 'Clase en vivo', description: '', startsAt: '2026-11-03T15:00:00.000Z', durationMinutes: 60, timezone: 'America/Guayaquil',
        locationKind: 'ONLINE', meetingProvider: 'PLATFORM', audience: { cohortId: null, groupId: null }, section: { sectionId: null } });
      expect(posted[0]).not.toHaveProperty('locationUrl');
    });

    it('hides the platform option when meetings are disabled', async () => {
      dialog({ meetingsEnabled: false });
      expect(screen.getByLabelText(/^Enlace de la reunión/)).toBeInTheDocument();
      expect(screen.queryByRole('radio', { name: /Reunión en la plataforma/ })).toBeNull();
      await fillOnline();
      await save();
      await waitFor(() => expect(posted).toHaveLength(1));
      expect(posted[0]).not.toHaveProperty('meetingProvider');
    });

    it('does not strand an existing platform meeting when meetings are disabled', () => {
      dialog({ meetingsEnabled: false, event: platformEvent() });
      expect(platformRadio()).toBeChecked();
    });

    it('does not offer the choice for an in-person event', async () => {
      dialog();
      await pick(/^Modalidad/, 'Presencial');
      expect(screen.queryByRole('radio', { name: /Reunión en la plataforma/ })).toBeNull();
    });

    it('switching back to external requires a url and sends an empty provider', async () => {
      dialog({ event: platformEvent() });
      expect(platformRadio()).toBeChecked();
      expect(screen.queryByLabelText(/^Enlace de la reunión/)).toBeNull();
      await userEvent.click(externalRadio());
      expect(screen.getByLabelText(/^Enlace de la reunión/)).toHaveValue('');
      await save();
      expect(await screen.findByText('Pega el enlace de la reunión.')).toBeInTheDocument();
      expect(screen.queryByRole('alertdialog')).toBeNull();
      expect(patched).toHaveLength(0);
      await userEvent.type(screen.getByLabelText(/^Enlace de la reunión/), 'https://zoom.us/j/9');
      await save();
      await confirmSwitch();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ locationUrl: 'https://zoom.us/j/9', meetingProvider: '' });
    });

    it('cancelling the switch confirmation sends nothing', async () => {
      dialog({ event: platformEvent() });
      await userEvent.click(externalRadio());
      await userEvent.type(screen.getByLabelText(/^Enlace de la reunión/), 'https://zoom.us/j/9');
      await save();
      await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Cancelar' }));
      expect(screen.queryByRole('alertdialog')).toBeNull();
      expect(patched).toHaveLength(0);
    });

    it('does not send an empty provider for an event that never had one', async () => {
      dialog({ event: event() });
      await userEvent.clear(title());
      await userEvent.type(title(), 'Otro');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ title: 'Otro' });
      expect(screen.queryByRole('alertdialog')).toBeNull();
    });

    it('does not send an empty provider when an event that never had one goes in person', async () => {
      dialog({ event: event() });
      await pick(/^Modalidad/, 'Presencial');
      await userEvent.type(screen.getByLabelText(/^Dirección/), 'Aula 204');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ locationKind: 'IN_PERSON', locationAddress: 'Aula 204' });
      expect(screen.queryByRole('alertdialog')).toBeNull();
    });

    it('turns an external event into a platform meeting without sending a url', async () => {
      dialog({ event: event() });
      await userEvent.click(platformRadio());
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ meetingProvider: 'PLATFORM' });
    });

    it('editing a platform meeting without changing the choice sends no provider and no url', async () => {
      dialog({ event: platformEvent() });
      await userEvent.clear(title());
      await userEvent.type(title(), 'Otro');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ title: 'Otro' });
      expect(screen.queryByRole('alertdialog')).toBeNull();
    });

    it('editKeepsExistingProvider: editing a Nexora meeting sends neither provider nor url', async () => {
      dialog({ event: event({ meeting: platformMeeting({ provider: 'NEXORA' }), locationUrl: 'https://aulas.test/meet/e1' }) });
      expect(platformRadio()).toBeChecked();
      await userEvent.clear(title());
      await userEvent.type(title(), 'Otro');
      await save();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ title: 'Otro' });
      expect(screen.queryByRole('alertdialog')).toBeNull();
    });

    it('platform to in-person sends an empty provider', async () => {
      dialog({ event: platformEvent() });
      await pick(/^Modalidad/, 'Presencial');
      await userEvent.type(screen.getByLabelText(/^Dirección/), 'Aula 204');
      await save();
      await confirmSwitch();
      await waitFor(() => expect(patched).toHaveLength(1));
      expect(patched[0]).toEqual({ locationKind: 'IN_PERSON', locationAddress: 'Aula 204', meetingProvider: '' });
    });

    it('has no axe violations with the choice shown', async () => {
      dialog();
      await expectNoA11yViolations(document.body);
    });
  });
});
