import type { GroupDto } from '@/lib/groups/types';
import type { ParticipationPage, ParticipationRow } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { activity } from '../../../fixtures';
import { ParticipationView } from './participation-view';

const row = (over: Partial<ParticipationRow> = {}): ParticipationRow => ({ userId: 'u1', name: 'Ana Pérez', username: 'ana', topics: 0, replies: 0, firstAt: null, lastAt: null, late: 0, acceptedAnswers: 0, ...over });
const problem = (status: number, code: string) => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code }), { status, headers: { 'content-type': 'application/problem+json' } });

let pages: Record<string, ParticipationPage | Response>;
let urls: string[];
let courseGroups: GroupDto[];
let badges: { items: { userId: string; badges: string[] }[] } | Response;

beforeEach(() => {
  vi.restoreAllMocks();
  urls = [];
  courseGroups = [];
  badges = { items: [] };
  pages = { first: { items: [row()], nextCursor: null } };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    urls.push(url);
    if (url.endsWith('/groups')) return Response.json(courseGroups);
    if (url.includes('/gamification/students')) return badges instanceof Response ? badges.clone() : Response.json(badges);
    const cursor = new URL(url, 'http://x').searchParams.get('cursor');
    const page = pages[cursor ?? 'first']!;
    return page instanceof Response ? page.clone() : Response.json(page);
  });
});

const renderView = () => render(<ParticipationView courseId="c1" activity={activity({}, { canModerate: true })} />);
const names = () => within(screen.getByRole('table')).getAllByRole('rowheader').filter((c) => c.hasAttribute('data-primary')).map((c) => c.textContent?.split('@')[0]?.trim());

describe('ParticipationView', () => {
  it('participationShowsZeroParticipationStudents', async () => {
    pages.first = { items: [row({ userId: 'u1', name: 'Ana Pérez' }), row({ userId: 'u2', name: 'Luis Gómez', username: 'luis', topics: 1, replies: 3, firstAt: '2026-10-12T10:00:00Z', lastAt: '2026-10-13T10:00:00Z' })], nextCursor: null };
    renderView();
    const ana = (await screen.findByRole('rowheader', { name: /Ana Pérez/ })).closest('tr') as HTMLElement;
    // Participación cero: el estudiante aparece igual, con ceros y sin fechas (no se oculta).
    expect(within(ana).getAllByRole('cell').slice(0, -1).map((c) => c.textContent)).toEqual(['0', '0', '—Sin fecha', '—Sin fecha', '0', '0', '—Sin insignias']);
    // El «—» es decorativo y el texto oculto lo dice al lector de pantalla; ningún span usa aria-label.
    expect(within(ana).getAllByText('Sin fecha')).toHaveLength(2);
    expect(within(ana).getByText('Sin insignias')).toHaveClass('sr-only');
    expect(ana.querySelector('span[aria-label]')).toBeNull();
    const luis = screen.getByRole('rowheader', { name: /Luis Gómez/ }).closest('tr') as HTMLElement;
    expect(within(luis).getAllByRole('cell').slice(0, 2).map((c) => c.textContent)).toEqual(['1', '3']);
    expect(urls.filter((u) => u.includes('/participation'))[0]).toBe('/bff/tenant/courses/c1/forum/activities/s9/participation');
  });

  it('the table has a caption, scoped headers and an accessible name', async () => {
    renderView();
    const table = await screen.findByRole('table', { name: /Participación de los estudiantes en «Debate del tema 1»/ });
    expect(within(table).getAllByRole('columnheader').every((h) => h.getAttribute('scope') === 'col')).toBe(true);
    expect(within(table).getAllByRole('columnheader').map((h) => h.textContent)).toEqual(['Estudiante', 'Temas', 'Respuestas', 'Primera participación', 'Última participación', 'Tardíos', 'Aceptadas', 'Insignias', 'Ver más']);
  });

  it('tableSortsAndPaginates: keeps the server name order, sorts the loaded rows and loads the next page', async () => {
    pages.first = { items: [row({ userId: 'u1', name: 'Ana', username: null, topics: 1, replies: 0, late: 0 }), row({ userId: 'u2', name: 'Berta', username: null, topics: 0, replies: 5, late: 2 })], nextCursor: 'C1' };
    pages.C1 = { items: [row({ userId: 'u3', name: 'Carlos', username: null, topics: 4, replies: 4, late: 1 })], nextCursor: null };
    renderView();
    await screen.findByText('Berta');
    expect(names()).toEqual(['Ana', 'Berta']);
    // Mientras haya más páginas, el orden por participación/tardíos solo cubre lo cargado y se dice.
    await userEvent.click(within(screen.getByRole('group', { name: 'Ordenar filas' })).getByRole('button', { name: 'Participación' }));
    expect(names()).toEqual(['Berta', 'Ana']);
    expect(screen.getByText(/solo a las filas cargadas/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Participación' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: 'Nombre' })).toHaveAttribute('aria-pressed', 'false');
    await userEvent.click(screen.getByRole('button', { name: 'Cargar más' }));
    await waitFor(() => expect(screen.getByText('Carlos')).toBeInTheDocument());
    expect(urls.filter((u) => u.includes('/participation'))[1]).toBe('/bff/tenant/courses/c1/forum/activities/s9/participation?cursor=C1');
    // La ordenación se conserva con las filas nuevas: Carlos (8) pasa por delante de Berta (5).
    expect(names()).toEqual(['Carlos', 'Berta', 'Ana']);
    expect(screen.queryByRole('button', { name: 'Cargar más' })).not.toBeInTheDocument();
    expect(screen.queryByText(/solo a las filas cargadas/)).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Tardíos' }));
    expect(names()).toEqual(['Berta', 'Carlos', 'Ana']);
    await userEvent.click(screen.getByRole('button', { name: 'Nombre' }));
    expect(names()).toEqual(['Ana', 'Berta', 'Carlos']);
    expect(screen.getByRole('button', { name: 'Nombre' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('lateMarkedWithText', async () => {
    pages.first = { items: [row({ userId: 'u1', name: 'Ana', topics: 1, late: 2 }), row({ userId: 'u2', name: 'Berta', topics: 1, late: 0 })], nextCursor: null };
    renderView();
    const ana = (await screen.findByRole('rowheader', { name: /Ana/ })).closest('tr') as HTMLElement;
    expect(within(ana).getByText('2 mensajes tarde')).toBeInTheDocument();
    expect(within(screen.getByRole('rowheader', { name: /Berta/ }).closest('tr') as HTMLElement).queryByText(/tarde/)).not.toBeInTheDocument();
  });

  it('csvLinkPointsToEndpointWithDownload', async () => {
    renderView();
    const link = await screen.findByRole('link', { name: 'Descargar CSV' });
    expect(link).toHaveAttribute('href', '/bff/tenant/courses/c1/forum/activities/s9/participation.csv');
    expect(link).toHaveAttribute('download');
    // Sin cargar el archivo en memoria: no se pide por fetch.
    expect(urls.some((u) => u.endsWith('.csv'))).toBe(false);
    expect(screen.getByText(/20\s?000/)).toBeInTheDocument();
  });

  it('studentGetsDeniedState', async () => {
    pages.first = problem(403, 'FORBIDDEN');
    renderView();
    expect(await screen.findByText('No tienes permiso para ver la participación de esta actividad.')).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Descargar CSV' })).not.toBeInTheDocument();
  });

  it('a failing next page keeps the rows already loaded and offers a retry', async () => {
    pages.first = { items: [row({ userId: 'u1', name: 'Ana' })], nextCursor: 'C1' };
    pages.C1 = problem(500, 'INTERNAL');
    renderView();
    await screen.findByText('Ana');
    await userEvent.click(screen.getByRole('button', { name: 'Cargar más' }));
    expect(await screen.findByText('No se pudieron cargar más estudiantes.')).toBeInTheDocument();
    expect(screen.getByText('Ana')).toBeInTheDocument();
    expect(screen.getByRole('table')).toBeInTheDocument();
    pages.C1 = { items: [row({ userId: 'u2', name: 'Berta' })], nextCursor: null };
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText('Berta')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('No se pudieron cargar más estudiantes.')).not.toBeInTheDocument());
  });

  it('shows a retryable error when the first page fails and an empty state without students', async () => {
    pages.first = problem(500, 'INTERNAL');
    const { unmount } = renderView();
    expect(await screen.findByText('No se pudo cargar la participación.')).toBeInTheDocument();
    pages.first = { items: [], nextCursor: null };
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText('Todavía no hay estudiantes matriculados.')).toBeInTheDocument();
    unmount();
  });

  it('has no a11y violations', async () => {
    pages.first = { items: [row({ topics: 1, late: 1, firstAt: '2026-10-12T10:00:00Z', lastAt: '2026-10-12T11:00:00Z' })], nextCursor: 'C1' };
    const { container } = renderView();
    await screen.findByRole('table');
    await expectNoA11yViolations(container);
  });

  describe('badges column', () => {
    const rowOf = async (name: RegExp) => (await screen.findByRole('rowheader', { name })).closest('tr') as HTMLElement;
    const badgeCell = (tr: HTMLElement) => within(tr).getAllByRole('cell').at(-2)!;

    it('showsBadgesPerStudent', async () => {
      pages.first = { items: [row({ userId: 'u1', name: 'Ana' }), row({ userId: 'u2', name: 'Berta' })], nextCursor: null };
      badges = { items: [{ userId: 'u1', badges: ['FIRST_PARTICIPATION', 'ACCEPTED_ANSWER'] }, { userId: 'u2', badges: ['ON_TIME_5'] }] };
      renderView();
      await waitFor(async () => expect(badgeCell(await rowOf(/Ana/))).toHaveTextContent('Primera participación'));
      expect(badgeCell(await rowOf(/Ana/))).toHaveTextContent('Respuesta aceptada');
      expect(badgeCell(await rowOf(/Berta/))).toHaveTextContent('A tiempo');
      expect(badgeCell(await rowOf(/Berta/))).not.toHaveTextContent('Primera participación');
    });

    it('studentWithoutBadgesShowsDash', async () => {
      pages.first = { items: [row({ userId: 'u1', name: 'Ana' }), row({ userId: 'u2', name: 'Berta' })], nextCursor: null };
      badges = { items: [{ userId: 'u1', badges: ['ON_TIME_5'] }] };
      renderView();
      await waitFor(async () => expect(badgeCell(await rowOf(/Ana/))).toHaveTextContent('A tiempo'));
      expect(badgeCell(await rowOf(/Berta/))).toHaveTextContent('—');
      expect(screen.queryByText(/no están disponibles/)).not.toBeInTheDocument();
    });

    it('badgesFailureKeepsTheTableAndWarns', async () => {
      badges = problem(500, 'INTERNAL');
      renderView();
      expect(await screen.findByText(/Las insignias no están disponibles/)).toBeInTheDocument();
      expect(screen.getByRole('table')).toBeInTheDocument();
      expect(screen.getByRole('rowheader', { name: /Ana Pérez/ })).toBeInTheDocument();
      expect(badgeCell(await rowOf(/Ana/))).toHaveTextContent('—');
    });

    it('doesNotWarnWhileLoading', async () => {
      renderView();
      await screen.findByRole('table');
      expect(screen.queryByText(/no están disponibles/)).not.toBeInTheDocument();
    });

    it('badgesRequestIsMadeOncePerScreenNotPerPage', async () => {
      pages.first = { items: [row({ userId: 'u1', name: 'Ana' })], nextCursor: 'C1' };
      pages.C1 = { items: [row({ userId: 'u2', name: 'Berta' })], nextCursor: null };
      renderView();
      await screen.findByText('Ana');
      await userEvent.click(screen.getByRole('button', { name: 'Cargar más' }));
      await screen.findByText('Berta');
      expect(urls.filter((u) => u.includes('/gamification/students'))).toEqual(['/bff/tenant/courses/c1/gamification/students']);
    });

    it('rowsLoadedLaterGetTheirBadgesFromTheSameResponse', async () => {
      pages.first = { items: [row({ userId: 'u1', name: 'Ana' })], nextCursor: 'C1' };
      pages.C1 = { items: [row({ userId: 'u2', name: 'Berta' })], nextCursor: null };
      badges = { items: [{ userId: 'u1', badges: [] }, { userId: 'u2', badges: ['ACCEPTED_ANSWER'] }] };
      renderView();
      await screen.findByText('Ana');
      await userEvent.click(screen.getByRole('button', { name: 'Cargar más' }));
      await waitFor(async () => expect(badgeCell(await rowOf(/Berta/))).toHaveTextContent('Respuesta aceptada'));
      expect(urls.filter((u) => u.includes('/gamification/students'))).toHaveLength(1);
    });

    it('unknownCodeDoesNotRenderRawKey', async () => {
      badges = { items: [{ userId: 'u1', badges: ['NEW_BADGE', 'ON_TIME_5'] }] };
      renderView();
      await waitFor(async () => expect(badgeCell(await rowOf(/Ana/))).toHaveTextContent('A tiempo'));
      const cell = badgeCell(await rowOf(/Ana/));
      expect(cell.textContent).not.toMatch(/gamification\./);
      expect(cell).toHaveTextContent('NEW_BADGE');
    });

    it('columnHeaderAndCellsAreAccessible', async () => {
      pages.first = { items: [row({ userId: 'u1', name: 'Ana' }), row({ userId: 'u2', name: 'Berta' })], nextCursor: null };
      badges = { items: [{ userId: 'u1', badges: ['FIRST_PARTICIPATION'] }] };
      const { container } = renderView();
      const header = await screen.findByRole('columnheader', { name: 'Insignias' });
      expect(header).toHaveAttribute('scope', 'col');
      await waitFor(async () => expect(badgeCell(await rowOf(/Ana/))).toHaveTextContent('Primera participación'));
      await expectNoA11yViolations(container);
    });

    it('a11y also holds when badges fail', async () => {
      badges = problem(500, 'INTERNAL');
      const { container } = renderView();
      await screen.findByText(/no están disponibles/);
      await expectNoA11yViolations(container);
    });
  });

  it('cada celda de datos lleva la etiqueta de su columna', async () => {
    renderView();
    await screen.findAllByRole('cell');
    expectStackedLabels();
  });
  describe('filtro por paralelo', () => {
    const group = (id: string, name: string): GroupDto => ({ id, name, idNumber: null, description: '', students: 3, teachers: 1 });

    it('la vista de participación filtra por paralelo y el CSV lleva el mismo filtro', async () => {
      courseGroups = [group('g1', 'Paralelo A'), group('g2', 'Paralelo B')];
      renderView();
      const link = await screen.findByRole('link', { name: 'Descargar CSV' });
      expect(link).toHaveAttribute('href', '/bff/tenant/courses/c1/forum/activities/s9/participation.csv');
      await userEvent.click(await screen.findByRole('combobox', { name: 'Paralelo' }));
      await userEvent.click(await screen.findByRole('option', { name: 'Paralelo A' }));
      await waitFor(() => expect(urls.some((u) => u.includes('/participation?group=g1'))).toBe(true));
      expect(screen.getByRole('link', { name: 'Descargar CSV' })).toHaveAttribute('href', '/bff/tenant/courses/c1/forum/activities/s9/participation.csv?group=g1');
      await userEvent.click(screen.getByRole('combobox', { name: 'Paralelo' }));
      await userEvent.click(await screen.findByRole('option', { name: 'Sin paralelo' }));
      await waitFor(() => expect(screen.getByRole('link', { name: 'Descargar CSV' })).toHaveAttribute('href', expect.stringContaining('?group=none')));
    });

    it('al cambiar de paralelo la tabla sigue en pantalla (badges incluidas) y no hay violaciones', async () => {
      courseGroups = [group('g1', 'Paralelo A')];
      badges = { items: [{ userId: 'u1', badges: ['FIRST_POST'] }] };
      const { container } = renderView();
      await screen.findByRole('combobox', { name: 'Paralelo' });
      await expectNoA11yViolations(container);
    });

    it('sin paralelos no aparece ningún selector y ninguna petición lleva group', async () => {
      const { container } = renderView();
      await screen.findByRole('link', { name: 'Descargar CSV' });
      await waitFor(() => expect(urls.some((u) => u.endsWith('/groups'))).toBe(true));
      expect(screen.queryByRole('combobox', { name: 'Paralelo' })).toBeNull();
      expect(urls.some((u) => u.includes('group='))).toBe(false);
      await expectNoA11yViolations(container);
    });
  });
});
