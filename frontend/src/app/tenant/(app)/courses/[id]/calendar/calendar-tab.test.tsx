import type { CalendarPage, EventView } from '@/lib/calendar/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { CalendarTab } from './calendar-tab';
import { deadline, event } from './fixtures';
import { gridRange } from './month';

// La prueba de crear carga el diálogo diferido (primera importación en frío), tipea en él y abre el detalle: ronda los 5 s por
// defecto incluso en solitario. Se amplía solo en este fichero, como en `event-dialog.test.tsx`.
vi.setConfig({ testTimeout: 20_000 });

// La dirección real del documento: el detalle se puede abrir al cargar con `?evento=`.
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }), usePathname: () => '/courses/c1', useSearchParams: () => new URLSearchParams(window.location.search) }));

let page: CalendarPage;
let one: EventView;
let calls: { url: string; method: string }[];
let failRange: boolean;

const OCT_20 = Date.parse('2026-10-20T12:00:00Z');
const taller = () => event({ id: 'e2', title: 'Taller', startsAt: '2026-10-24T15:00:00Z', endsAt: '2026-10-24T17:00:00Z', durationMinutes: 120, locationKind: 'IN_PERSON', locationUrl: null, locationAddress: 'Aula 204' });
const startOfDayIso = (day: string) => new Date(`${day}T05:00:00Z`).toISOString();
const rangeCalls = () => calls.filter((c) => c.method === 'GET' && c.url.includes('/tenant/calendar?')).map((c) => new URL(c.url, 'http://x').searchParams);

beforeEach(() => {
  vi.restoreAllMocks();
  window.history.replaceState(null, '', '/courses/c1?tab=calendar');
  calls = [];
  failRange = false;
  one = event();
  page = { events: [event(), taller()], deadlines: [deadline()], meetingsEnabled: false };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method });
    if (url.includes('/tenant/calendar?')) return failRange ? Response.json({ title: 'boom' }, { status: 500 }) : Response.json(page);
    if (method === 'DELETE') return new Response(null, { status: 204 });
    if (method === 'POST' && url.endsWith('/tenant/courses/c1/events')) return Response.json(one, { status: 201 });
    if (/\/tenant\/events\/e1\/attendees$/.test(url)) return Response.json({ going: [{ id: 'u2', name: 'Beto Ruiz' }], notGoing: [], noResponse: 4 });
    if (/\/tenant\/events\/e1$/.test(url)) return Response.json(one);
    return Response.json({ title: 'not found' }, { status: 404 });
  });
});

describe('CalendarTab', () => {
  it('mientras carga el esqueleto se anuncia como estado con nombre accesible', async () => {
    const { container } = render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    expect(screen.getByRole('status', { name: 'Cargando…' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
    await screen.findByRole('heading', { level: 3, name: 'martes, 3 de noviembre' });
    expect(screen.queryByRole('status', { name: 'Cargando…' })).toBeNull();
  });

  it('groups entries by day in the user zone and shows the zone label', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    const nov3 = await screen.findByRole('heading', { level: 3, name: 'martes, 3 de noviembre' });
    expect(screen.getByRole('heading', { level: 2, name: 'Calendario' })).toBeInTheDocument();
    expect(screen.getByText(/Hora de America\/Guayaquil \(GMT-5\)/)).toBeInTheDocument();
    const day = nov3.closest('section') as HTMLElement;
    expect(within(day).getByText('10:00')).toBeInTheDocument(); // 15:00Z
    expect(within(day).getByText('60 min')).toBeInTheDocument();
    // 04:59Z del 6 = 23:59 del 5.
    const nov5 = screen.getByRole('heading', { level: 3, name: 'jueves, 5 de noviembre' }).closest('section') as HTMLElement;
    expect(within(nov5).getByText('23:59')).toBeInTheDocument();
    expect(within(nov5).getByText('Práctica 3')).toBeInTheDocument();
    // Orden cronológico de los días; la fecha va en <time>.
    expect(screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual(['sábado, 24 de octubre', 'martes, 3 de noviembre', 'jueves, 5 de noviembre']);
    expect(nov3.querySelector('time')).toHaveAttribute('datetime', '2026-11-03');
  });

  it('asks the API for today 00:00 in the user zone up to 60 days later, for the course', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    await screen.findByText('Taller');
    const [q] = rangeCalls();
    expect(q?.get('from')).toBe('2026-10-20T05:00:00.000Z');
    expect(q?.get('to')).toBe('2026-12-19T05:00:00.000Z');
    expect(q?.get('courseId')).toBe('c1');
  });

  it('Ver anteriores extends the range 30 days back', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    await screen.findByText('Taller');
    await userEvent.click(screen.getByRole('button', { name: 'Ver anteriores' }));
    await waitFor(() => expect(rangeCalls()).toHaveLength(2));
    expect(rangeCalls()[1]?.get('from')).toBe('2026-09-20T05:00:00.000Z');
    expect(rangeCalls()[1]?.get('to')).toBe('2026-12-19T05:00:00.000Z');
    expect(screen.queryByRole('button', { name: 'Ver anteriores' })).toBeNull();
  });

  it('the Entregas chip keeps only deadlines', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    await screen.findByText('Clase en vivo');
    const chips = screen.getByRole('group', { name: 'Filtrar el calendario' });
    expect(within(chips).getByRole('button', { name: 'Próximos' })).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(within(chips).getByRole('button', { name: 'Entregas' }));
    expect(within(chips).getByRole('button', { name: 'Entregas' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText('Práctica 3')).toBeInTheDocument();
    expect(screen.queryByText('Clase en vivo')).toBeNull();
    expect(screen.queryByText('Taller')).toBeNull();
  });

  it('Unirse is a link only from 15 minutes before the start until the end', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={Date.parse('2026-11-03T14:50:00Z')} />);
    const join = await screen.findByRole('link', { name: 'Unirse' });
    expect(join).toHaveAttribute('href', 'https://zoom.us/j/1');
    expect(join).toHaveAttribute('target', '_blank');
    expect(join).toHaveAttribute('rel', 'noopener');
  });

  it('shows the hour instead of Unirse before the window', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={OCT_20} />);
    expect(await screen.findByText('Clase en vivo')).toBeInTheDocument();
    expect(screen.getAllByText('15:00').length).toBeGreaterThan(0);
    expect(screen.queryByRole('link', { name: 'Unirse' })).toBeNull();
  });

  it('never renders a join href that is not https', async () => {
    page = { events: [event({ locationUrl: 'javascript:x' })], deadlines: [], meetingsEnabled: false };
    render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={Date.parse('2026-11-03T15:10:00Z')} />);
    expect(await screen.findByText('Clase en vivo')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Unirse' })).toBeNull();
    expect(document.querySelector('a[href^="javascript"]')).toBeNull();
  });

  it('Añadir offers the .ics download and Google Calendar', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    const card = (await screen.findByRole('button', { name: 'Clase en vivo' })).closest('article') as HTMLElement;
    await userEvent.click(within(card).getByRole('button', { name: 'Añadir' }));
    const menu = await screen.findByRole('menu');
    const ics = within(menu).getByRole('menuitem', { name: 'Descargar .ics' });
    expect(ics).toHaveAttribute('href', '/bff/tenant/events/e1.ics');
    expect(ics).toHaveAttribute('download');
    const google = within(menu).getByRole('menuitem', { name: 'Google Calendar' });
    expect(google.getAttribute('href')).toMatch(/^https:\/\/calendar\.google\.com\//);
    expect(google).toHaveAttribute('target', '_blank');
  });

  it('opens the event detail with ?evento= and closes with back', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Clase en vivo' }));
    const dialog = await screen.findByRole('dialog', { name: 'Clase en vivo' });
    expect(window.location.search).toBe('?tab=calendar&evento=e1');
    expect(await within(dialog).findByText('funciones')).toBeInTheDocument();
    expect(within(dialog).getByText(/martes, 3 de noviembre de 2026/)).toBeInTheDocument();
    // Misma zona que el evento: no repite la hora del evento.
    expect(within(dialog).queryByText(/Hora del evento/)).toBeNull();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await waitFor(() => expect(window.location.search).toBe('?tab=calendar'));

    await userEvent.click(screen.getByRole('button', { name: 'Clase en vivo' }));
    await screen.findByRole('dialog');
    window.history.back();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('an editor sees Ver asistentes in the detail and the list is only requested after pressing it', async () => {
    one = event({ canEdit: true });
    window.history.replaceState(null, '', '/courses/c1?tab=calendar&evento=e1');
    render(<CalendarTab courseId="c1" canEdit timezone="America/Guayaquil" now={OCT_20} />);
    const dialog = await screen.findByRole('dialog', { name: 'Clase en vivo' });
    const toggle = await within(dialog).findByRole('button', { name: 'Ver asistentes' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(calls.some((c) => c.url.endsWith('/attendees'))).toBe(false);
    await userEvent.click(toggle);
    expect(await within(dialog).findByRole('heading', { name: 'Asistirán (1)' })).toBeInTheDocument();
    expect(within(dialog).getByText('Beto Ruiz')).toBeInTheDocument();
    expect(within(dialog).getByText('4 personas sin responder')).toBeInTheDocument();
    expect(calls.some((c) => c.url === '/bff/tenant/events/e1/attendees')).toBe(true);
    expect(within(dialog).getByRole('button', { name: 'Ocultar asistentes' })).toHaveAttribute('aria-expanded', 'true');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Ocultar asistentes' }));
    expect(within(dialog).queryByRole('heading', { name: 'Asistirán (1)' })).toBeNull();
  });

  it('the detail has no Ver asistentes for someone who cannot edit the event', async () => {
    window.history.replaceState(null, '', '/courses/c1?tab=calendar&evento=e1');
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    const dialog = await screen.findByRole('dialog', { name: 'Clase en vivo' });
    expect(await within(dialog).findByText('funciones')).toBeInTheDocument();
    expect(within(dialog).queryByRole('button', { name: /asistentes/ })).toBeNull();
  });

  it('the detail shows the event hour in its own zone when the user is elsewhere', async () => {
    window.history.replaceState(null, '', '/courses/c1?tab=calendar&evento=e1');
    render(<CalendarTab courseId="c1" canEdit={false} timezone="Europe/Madrid" now={OCT_20} />);
    const dialog = await screen.findByRole('dialog', { name: 'Clase en vivo' });
    expect(await within(dialog).findByText(/Hora del evento: .*10:00 \(America\/Guayaquil\)/)).toBeInTheDocument();
  });

  it('the detail of a missing event says so', async () => {
    window.history.replaceState(null, '', '/courses/c1?tab=calendar&evento=zz');
    render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={OCT_20} />);
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText('Este evento ya no existe o no tienes acceso.')).toBeInTheDocument();
  });

  it('shows the UTC hint with a link to the profile (where everyone sets their zone) when the user has none', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={OCT_20} />);
    expect(await screen.findByText('Fija tu zona horaria para ver las horas correctas.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ir al perfil' })).toHaveAttribute('href', '/profile');
  });

  it('has no UTC hint when the user has a zone', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    await screen.findByText('Taller');
    expect(screen.queryByText('Fija tu zona horaria para ver las horas correctas.')).toBeNull();
  });

  it('offers Nuevo evento only to editors', async () => {
    const { unmount } = render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={OCT_20} />);
    await screen.findByText('Taller');
    expect(screen.queryByRole('button', { name: 'Nuevo evento' })).toBeNull();
    unmount();
    render(<CalendarTab courseId="c1" canEdit timezone="UTC" now={OCT_20} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Nuevo evento' }));
    const dialog = await screen.findByRole('dialog', { name: 'Nuevo evento' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('after creating an event closes the form and opens the detail of the new event', async () => {
    render(<CalendarTab courseId="c1" canEdit timezone="America/Guayaquil" now={OCT_20} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Nuevo evento' }));
    const form = await screen.findByRole('dialog', { name: 'Nuevo evento' });
    await userEvent.type(within(form).getByLabelText(/^Título/), 'Clase en vivo');
    fireEvent.change(within(form).getByLabelText(/^Fecha y hora/), { target: { value: '2026-11-03T10:00' } });
    await userEvent.type(within(form).getByLabelText(/^Enlace de la reunión/), 'https://zoom.us/j/1');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByRole('dialog', { name: 'Clase en vivo' })).toBeInTheDocument();
    expect(screen.queryByRole('dialog', { name: 'Nuevo evento' })).toBeNull();
    expect(window.location.search).toBe('?tab=calendar&evento=e1');
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.url)).toEqual(['/bff/tenant/courses/c1/events']);
  });

  it('offers the platform meeting in the new event form only when the page says meetings are enabled', async () => {
    page = { events: [], deadlines: [], meetingsEnabled: true };
    const { unmount } = render(<CalendarTab courseId="c1" canEdit timezone="America/Guayaquil" now={OCT_20} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Nuevo evento' }));
    expect(await screen.findByRole('radio', { name: /Reunión en la plataforma/ })).toBeInTheDocument();
    unmount();
    page = { events: [], deadlines: [], meetingsEnabled: false };
    render(<CalendarTab courseId="c1" canEdit timezone="America/Guayaquil" now={OCT_20} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Nuevo evento' }));
    await screen.findByRole('dialog', { name: 'Nuevo evento' });
    expect(screen.queryByRole('radio', { name: /Reunión en la plataforma/ })).toBeNull();
  });

  it('Editar opens the event dialog for an editable event', async () => {
    page = { events: [event({ canEdit: true })], deadlines: [], meetingsEnabled: false };
    render(<CalendarTab courseId="c1" canEdit timezone="UTC" now={OCT_20} />);
    const card = (await screen.findByRole('button', { name: 'Clase en vivo' })).closest('article') as HTMLElement;
    await userEvent.click(within(card).getByRole('button', { name: 'Editar' }));
    expect(await screen.findByRole('dialog', { name: 'Editar evento' })).toBeInTheDocument();
  });

  it('deletes an event after confirming', async () => {
    page = { events: [event({ canEdit: true })], deadlines: [], meetingsEnabled: false };
    render(<CalendarTab courseId="c1" canEdit timezone="UTC" now={OCT_20} />);
    const card = (await screen.findByRole('button', { name: 'Clase en vivo' })).closest('article') as HTMLElement;
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    await userEvent.click(within(card).getByRole('button', { name: 'Borrar' }));
    const confirm = await screen.findByRole('alertdialog', { name: /¿Borrar «Clase en vivo»\?/ });
    await userEvent.click(within(confirm).getByRole('button', { name: 'Borrar' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'DELETE')?.url).toBe('/bff/tenant/events/e1?scope=THIS'));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
  });

  it('read-only events have no Editar nor Borrar', async () => {
    render(<CalendarTab courseId="c1" canEdit timezone="UTC" now={OCT_20} />);
    await screen.findByText('Taller');
    expect(screen.queryByRole('button', { name: 'Editar' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Borrar' })).toBeNull();
  });

  it('labels institution events and, with showCourseName, the course of each event', async () => {
    page = { events: [event(), event({ id: 'e3', title: 'Feriado', courseId: null, courseName: null })], deadlines: [], meetingsEnabled: false };
    const { unmount } = render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={OCT_20} />);
    expect(await screen.findByText('Institución')).toBeInTheDocument();
    expect(screen.queryByText('Matemática')).toBeNull();
    unmount();
    render(<CalendarTab canEdit={false} timezone="UTC" now={OCT_20} showCourseName />);
    expect(await screen.findByText('Matemática')).toBeInTheDocument();
    expect(screen.getByText('Institución')).toBeInTheDocument();
    expect(rangeCalls().at(-1)?.has('courseId')).toBe(false);
  });

  it('shows an empty state when there is nothing scheduled', async () => {
    page = { events: [], deadlines: [], meetingsEnabled: false };
    render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={OCT_20} />);
    expect(await screen.findByRole('heading', { name: 'No hay eventos próximos' })).toBeInTheDocument();
  });

  it('shows an error with a retry button', async () => {
    failRange = true;
    render(<CalendarTab courseId="c1" canEdit={false} timezone="UTC" now={OCT_20} />);
    expect(await screen.findByText('No se pudo cargar el calendario.')).toBeInTheDocument();
    failRange = false;
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText('Taller')).toBeInTheDocument();
  });

  describe('Agenda / Mes toggle', () => {
    const toggle = () => screen.getByRole('group', { name: 'Vista' });

    it('switches to Mes, writes ?vista=mes and asks for the grid range in the user zone', async () => {
      render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
      await screen.findByText('Taller');
      expect(within(toggle()).getByRole('button', { name: 'Agenda' })).toHaveAttribute('aria-pressed', 'true');
      await userEvent.click(within(toggle()).getByRole('button', { name: 'Mes' }));
      expect(await screen.findByRole('grid', { name: 'octubre de 2026' })).toBeInTheDocument();
      expect(within(toggle()).getByRole('button', { name: 'Mes' })).toHaveAttribute('aria-pressed', 'true');
      expect(window.location.search).toBe('?tab=calendar&vista=mes');
      const { from, to } = gridRange('2026-10', 'America/Guayaquil');
      expect(from).toBe('2026-09-28T05:00:00.000Z');
      await waitFor(() => expect(rangeCalls().at(-1)?.get('from')).toBe(from));
      expect(rangeCalls().at(-1)?.get('to')).toBe(to);
      expect(rangeCalls().at(-1)?.get('courseId')).toBe('c1');
      // La lista de la agenda y «Ver anteriores» ya no están.
      expect(screen.queryByRole('heading', { level: 3, name: 'sábado, 24 de octubre' })).toBeNull();
      expect(screen.queryByRole('button', { name: 'Ver anteriores' })).toBeNull();
      // El evento del 24 de octubre está en su celda.
      expect(await within(screen.getByRole('gridcell', { name: /^sábado, 24 de octubre/ })).findByRole('button', { name: /Taller/ })).toBeInTheDocument();
    });

    it('moving to another month asks for the range of that month', async () => {
      render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
      await userEvent.click(await screen.findByRole('button', { name: 'Mes' }));
      await screen.findByRole('grid', { name: 'octubre de 2026' });
      await userEvent.click(screen.getByRole('button', { name: 'Mes siguiente' }));
      const { from, to } = gridRange('2026-11', 'America/Guayaquil');
      await waitFor(() => expect(rangeCalls().at(-1)?.get('from')).toBe(from));
      expect(rangeCalls().at(-1)?.get('to')).toBe(to);
    });

    it('reloading with ?vista=mes&evento=ID opens the month view and the event detail', async () => {
      window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=mes&evento=e1');
      render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
      expect(await screen.findByRole('dialog', { name: 'Clase en vivo' })).toBeInTheDocument();
      // Con el diálogo modal abierto, el resto de la página queda oculto al árbol de accesibilidad.
      expect(await screen.findByRole('grid', { name: 'octubre de 2026', hidden: true })).toBeInTheDocument();
      expect(within(screen.getByRole('group', { name: 'Vista', hidden: true })).getByRole('button', { name: 'Mes', hidden: true })).toHaveAttribute('aria-pressed', 'true');
    });

    it('opening an event from a month cell shows the detail and keeps the month view', async () => {
      page = { events: [event({ startsAt: '2026-10-22T15:00:00Z', endsAt: '2026-10-22T16:00:00Z' })], deadlines: [], meetingsEnabled: false };
      render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
      await userEvent.click(await screen.findByRole('button', { name: 'Mes' }));
      const cellEvent = await within(await screen.findByRole('gridcell', { name: /^jueves, 22 de octubre/ })).findByRole('button', { name: /Clase en vivo/ });
      await userEvent.click(cellEvent);
      expect(await screen.findByRole('dialog', { name: 'Clase en vivo' })).toBeInTheDocument();
      expect(window.location.search).toBe('?tab=calendar&vista=mes&evento=e1');
      expect(screen.getByRole('grid', { name: 'octubre de 2026', hidden: true })).toBeInTheDocument();
    });

    it('going back to Agenda removes ?vista= and shows the usual list', async () => {
      window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=mes');
      render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
      await screen.findByRole('grid', { name: 'octubre de 2026' });
      await userEvent.click(within(toggle()).getByRole('button', { name: 'Agenda' }));
      expect(await screen.findByRole('heading', { level: 3, name: 'sábado, 24 de octubre' })).toBeInTheDocument();
      expect(screen.queryByRole('grid')).toBeNull();
      expect(window.location.search).toBe('?tab=calendar');
      await waitFor(() => expect(rangeCalls().at(-1)?.get('from')).toBe('2026-10-20T05:00:00.000Z'));
    });

    it('the Entregas chip also filters the month view', async () => {
      page = { events: [taller()], deadlines: [deadline({ at: '2026-10-28T20:00:00Z' })], meetingsEnabled: false };
      window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=mes');
      render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
      const grid = await screen.findByRole('grid', { name: 'octubre de 2026' });
      expect(await within(grid).findByRole('button', { name: /Taller/ })).toBeInTheDocument();
      expect(within(grid).getByText('Práctica 3')).toBeInTheDocument();
      await userEvent.click(within(screen.getByRole('group', { name: 'Filtrar el calendario' })).getByRole('button', { name: 'Entregas' }));
      expect(within(grid).queryByRole('button', { name: /Taller/ })).toBeNull();
      expect(within(grid).getByText('Práctica 3')).toBeInTheDocument();
    });

    it('keeps Nuevo evento available in the month view', async () => {
      window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=mes');
      render(<CalendarTab courseId="c1" canEdit timezone="America/Guayaquil" now={OCT_20} />);
      await screen.findByRole('grid', { name: 'octubre de 2026' });
      expect(screen.getByRole('button', { name: 'Nuevo evento' })).toBeInTheDocument();
    });

    it('has no axe violations in the month view', async () => {
      window.history.replaceState(null, '', '/courses/c1?tab=calendar&vista=mes');
      const { container } = render(<CalendarTab courseId="c1" canEdit timezone="America/Guayaquil" now={OCT_20} />);
      await within(await screen.findByRole('grid', { name: 'octubre de 2026' })).findByRole('button', { name: /Taller/ });
      await expectNoA11yViolations(container);
    });
  });

  it('has no axe violations', async () => {
    page = { events: [event({ canEdit: true, coverUrl: 'https://cdn.example/c.png' }), taller()], deadlines: [deadline(), deadline({ kind: 'ACTIVITY', itemId: 'i8', title: 'Debate', href: '/courses/c1/community/activities/i8' })], meetingsEnabled: false };
    const { container } = render(<CalendarTab courseId="c1" canEdit timezone="UTC" now={Date.parse('2026-11-03T15:10:00Z')} />);
    await screen.findByText('Taller');
    await expectNoA11yViolations(container);
  });

  it('moves the agenda to the day picked in the mini calendar and back to today', async () => {
    render(<CalendarTab courseId="c1" canEdit={false} timezone="America/Guayaquil" now={OCT_20} />);
    await screen.findByRole('heading', { level: 3, name: 'sábado, 24 de octubre' });
    await userEvent.click(screen.getByRole('button', { name: 'martes, 27 de octubre' }));
    await waitFor(() => expect(rangeCalls().at(-1)?.get('from')).toBe(startOfDayIso('2026-10-27')));
    await userEvent.click(await screen.findByRole('button', { name: 'Hoy' }));
    await waitFor(() => expect(rangeCalls().at(-1)?.get('from')).toBe(startOfDayIso('2026-10-20')));
  });
});
