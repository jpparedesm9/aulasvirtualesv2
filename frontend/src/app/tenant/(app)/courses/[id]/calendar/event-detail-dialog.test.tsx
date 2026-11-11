import type { EventView } from '@/lib/calendar/types';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { DataSaverProvider } from '@/components/app/data-saver';
import { EventDetailDialog } from './event-detail-dialog';
import { event, platformMeeting } from './fixtures';

vi.setConfig({ testTimeout: 20_000 });

let one: EventView;
let calls: string[];
let recordings: unknown[];

beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; recordings = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    calls.push(url);
    if (url.endsWith('/tenant/events/e1/recordings')) return Response.json(recordings);
    if (url.includes('/material')) return Response.json({ courseId: 'c1', canEdit: true, sections: [
      { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [] },
      { id: 's2', title: 'Funciones lineales', summary: '', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [] },
    ] });
    if (url.endsWith('/tenant/events/e1')) return Response.json(one);
    return Response.json({ title: 'not found' }, { status: 404 });
  });
});

const open = () => render(<EventDetailDialog id="e1" timezone="America/Guayaquil" now={Date.parse('2026-11-03T14:00:00Z')} showCourseName={false} onClose={() => {}} />);

describe('EventDetailDialog recordings', () => {
  it('offers recordings only to editors of platform meetings, and fetches them only when expanded', async () => {
    one = event({ canEdit: true, meeting: platformMeeting() });
    open();
    const toggle = await screen.findByRole('button', { name: 'Ver grabaciones' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(calls.some((u) => u.endsWith('/recordings'))).toBe(false);
    await userEvent.click(toggle);
    expect(await screen.findByText(/Aún no hay grabaciones/)).toBeInTheDocument();
    expect(calls.filter((u) => u.endsWith('/recordings'))).toHaveLength(1);
    expect(screen.getByRole('button', { name: 'Ocultar grabaciones' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('does not offer recordings to editors of events without a platform meeting', async () => {
    one = event({ canEdit: true, meeting: null });
    open();
    await screen.findByRole('button', { name: 'Ver asistentes' });
    expect(screen.queryByRole('button', { name: /grabaciones/ })).toBeNull();
  });

  it('does not offer recordings to people who cannot edit the event', async () => {
    one = event({ canEdit: false, canViewAsEditor: false, meeting: platformMeeting() });
    open();
    await screen.findByRole('heading', { name: 'Clase en vivo' });
    expect(screen.queryByRole('button', { name: /grabaciones/ })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Ver asistentes' })).toBeNull();
  });
});

/** Curso de solo lectura: `canEdit` baja a false, `canViewAsEditor` (el permiso real) no. Asistentes y grabaciones son lecturas. */
describe('EventDetailDialog en un curso de solo lectura', () => {
  it('quien edita sigue viendo la lista de asistentes', async () => {
    one = event({ canEdit: false, canViewAsEditor: true });
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver asistentes' }));
    await vi.waitFor(() => expect(calls.some((u) => u.endsWith('/tenant/events/e1/attendees'))).toBe(true));
    // sin controles de escritura del evento
    expect(screen.queryByRole('button', { name: /^(Editar|Borrar)/ })).toBeNull();
  });

  it('quien edita sigue viendo las grabaciones, sin publicar ni eliminar', async () => {
    one = event({ canEdit: false, canViewAsEditor: true, meeting: platformMeeting() });
    recordings = [{ id: 'r1', status: 'READY', error: null, startedAt: '2026-11-03T15:00:00Z', stoppedAt: '2026-11-03T16:00:00Z', durationSeconds: 3600, sizeBytes: 1024, publishedItemId: null }];
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver grabaciones' }));
    expect(await screen.findByRole('button', { name: 'Ver grabación del 3 nov' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^Publicar en el curso…/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Eliminar/ })).toBeNull();
  });
});

describe('EventDetailDialog unit', () => {
  it('labels an event of a unit', async () => {
    one = event({ section: { id: 's2', title: 'Funciones lineales', position: 1 } });
    open();
    expect(await screen.findByText('Unidad 2 · Funciones lineales')).toBeInTheDocument();
  });

  it('publishing a recording proposes the unit of the event', async () => {
    one = event({ canEdit: true, meeting: platformMeeting(), section: { id: 's2', title: 'Funciones lineales', position: 1 } });
    recordings = [{ id: 'r1', status: 'READY', error: null, startedAt: '2026-11-03T15:00:00Z', stoppedAt: '2026-11-03T16:00:00Z', durationSeconds: 3600, sizeBytes: 1024, publishedItemId: null }];
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Ver grabaciones' }));
    await userEvent.click(await screen.findByRole('button', { name: /^Publicar en el curso…/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Publicar en el curso' });
    expect(await within(dialog).findByRole('combobox', { name: /^Sección/ })).toHaveTextContent('Funciones lineales');
  });
});

describe('EventDetailDialog con ahorro de datos', () => {
  it('con ahorro de datos la portada espera a «Ver imagen»', async () => {
    one = event({ coverUrl: 'https://cdn.example/c.png' });
    const { baseElement } = render(<DataSaverProvider initial={{ pref: 'on', active: true }}><EventDetailDialog id="e1" timezone="America/Guayaquil" now={Date.parse('2026-11-03T14:00:00Z')} showCourseName={false} onClose={() => {}} /></DataSaverProvider>);
    const button = await screen.findByRole('button', { name: 'Ver imagen' });
    expect(baseElement.querySelector('img')).toBeNull();
    await userEvent.click(button);
    expect(baseElement.querySelector('img')).toHaveAttribute('src', 'https://cdn.example/c.png');
  });
  it('sin ahorro de datos la portada se pinta directamente', async () => {
    one = event({ coverUrl: 'https://cdn.example/c.png' });
    const { baseElement } = open();
    await screen.findByRole('heading', { name: 'Clase en vivo' });
    expect(baseElement.querySelector('img')).toHaveAttribute('src', 'https://cdn.example/c.png');
    expect(screen.queryByRole('button', { name: 'Ver imagen' })).toBeNull();
  });
});
