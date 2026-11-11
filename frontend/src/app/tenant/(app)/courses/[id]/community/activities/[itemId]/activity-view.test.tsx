import { useRouter } from 'next/navigation';
import type { ActivityDto, ActivityState, TopicSummary } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { activity, post, topic, topicView } from '../../fixtures';
import { ActivityView } from './activity-view';

let current: ActivityDto;
let items: TopicSummary[];
let calls: { url: string; method: string; body?: unknown }[];

beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; current = activity(); items = [topic({ id: 't1', title: 'Mi aporte' })];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'POST' && url.endsWith('/spaces/s9/topics')) { current = { ...current, myTopics: current.myTopics + 1 }; return Response.json({ topic: topic({ id: 'new1' }), posts: [], nextCursor: null }, { status: 201 }); }
    if (method === 'PUT' && url.endsWith('/forum/activities/s9')) { current = { ...current, ...(JSON.parse(String(init?.body)) as object) } as ActivityDto; return Response.json(current); }
    if (url.endsWith('/forum/activities/by-item/i1')) return Response.json(current);
    if (url.endsWith('/forum/spaces/s9/space')) return Response.json(current.space);
    if (/\/forum\/spaces\/s9\/topics\/new1(\?|$)/.test(url)) return Response.json(topicView([post({ id: 'p9', body: 'Hola' })], { topic: topic({ id: 'new1', title: 'Mi tema' }) }));
    if (/\/forum\/spaces\/s9\/topics\/t1(\?|$)/.test(url)) return Response.json(topicView([post({ id: 'p0', body: 'Mi aporte completo' })], { topic: topic({ id: 't1', title: 'Mi aporte' }) }));
    if (url.endsWith('/auth/me')) return Response.json({ id: 'u1', kind: 'USER', email: 'a@b.c', displayName: 'Ana Pérez', locale: 'es', roles: [], capabilities: [], entitlement: null });
    if (url.includes('/forum/spaces/s9/topics')) return Response.json({ items, nextCursor: null });
    return Response.json({});
  });
});

const renderView = (canEdit = false, viewAsEditor = canEdit) => render(<ActivityView courseId="c1" itemId="i1" initialActivity={current} canEdit={canEdit} viewAsEditor={viewAsEditor} />);

describe('ActivityView', () => {
  it('opens a topic of the activity in a dialog over the list', async () => {
    window.history.replaceState(null, '', '/courses/c1/community/activities/i1');
    renderView();
    await userEvent.click(await screen.findByRole('link', { name: 'Mi aporte' }));
    const dialog = await screen.findByRole('dialog', { name: 'Mi aporte' });
    expect(await within(dialog).findByText('Mi aporte completo')).toBeInTheDocument();
    expect(window.location.search).toBe('?tema=t1');
    // Los pedidos van al espacio de la actividad.
    expect(calls.some((c) => /\/forum\/spaces\/s9\/topics\/t1/.test(c.url))).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar tema abierto' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('activityPageShowsPromptDatesAndState', async () => {
    current = activity({ dueAt: '2026-11-01T15:00:00Z', closeAt: '2026-11-20T15:00:00Z' });
    renderView();
    expect(screen.getByRole('heading', { level: 1, name: 'Debate del tema 1' })).toBeInTheDocument();
    expect(screen.getByText('el caso').tagName).toBe('STRONG');
    expect(screen.getByText('Fecha límite')).toBeInTheDocument();
    expect(screen.getByText('Cierre')).toBeInTheDocument();
    expect(screen.getAllByRole('time').map((t) => t.getAttribute('datetime'))).toEqual(['2026-11-01T15:00:00Z', '2026-11-20T15:00:00Z']);
    expect(screen.getByText('Abierto')).toBeInTheDocument();
    // La política se explica, no solo se nombra.
    expect(screen.getByText('Cualquiera abre temas y responde.', { exact: false })).toBeInTheDocument();
    expect(await screen.findByText('Mi aporte')).toBeInTheDocument();
  });

  it('statusUsesTextNotOnlyColor', () => {
    const labels: Record<ActivityState, string> = { UPCOMING: 'Próximamente', OPEN: 'Abierto', OVERDUE: 'Vencido', CLOSED: 'Cerrado' };
    for (const [state, label] of Object.entries(labels) as [ActivityState, string][]) {
      const { unmount } = render(<ActivityView courseId="c1" itemId="i1" initialActivity={activity({ state }, state === 'CLOSED' ? { writable: false } : {})} />);
      expect(screen.getByRole('group', { name: 'Estado' })).toHaveTextContent(label);
      unmount();
    }
  });

  it('flags an open activity that is about to be due with text (after mount, not on first render)', async () => {
    current = activity({ dueAt: new Date(Date.now() + 3_600_000).toISOString() });
    renderView();
    expect(await screen.findByText('Vence pronto')).toBeInTheDocument();
  });

  it('singleDebateHidesTopicComposerForStudents', async () => {
    current = activity({ policy: 'SINGLE_DEBATE' });
    renderView();
    await screen.findByText('Mi aporte');
    expect(screen.queryByRole('button', { name: 'Nuevo tema' })).not.toBeInTheDocument();
  });

  it('respondFirst and singleDebate keep the composer for moderators', async () => {
    current = activity({ policy: 'RESPOND_FIRST' }, { canModerate: true });
    renderView();
    expect(await screen.findByRole('button', { name: 'Nuevo tema' })).toBeInTheDocument();
  });

  it('onePerStudentHidesComposerAfterOwnTopic', async () => {
    current = activity({ policy: 'ONE_PER_STUDENT', myTopics: 1 });
    renderView();
    await screen.findByText('Mi aporte');
    expect(screen.queryByRole('button', { name: 'Nuevo tema' })).not.toBeInTheDocument();
    expect(screen.getByText('Ya usaste tu tema.', { exact: false })).toBeInTheDocument();
  });

  it('onePerStudent hides the composer right after the student creates the topic (activity is refetched)', async () => {
    current = activity({ policy: 'ONE_PER_STUDENT' });
    renderView();
    expect(screen.getByText('Aún no has abierto tu tema.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Nuevo tema' }));
    await userEvent.type(await screen.findByLabelText(/^Título/), 'Mi tema');
    await userEvent.type(await screen.findByRole('textbox', { name: 'Mensaje' }), 'Hola');
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    // El tema nuevo se abre en el diálogo de la actividad (`?tema=`), sin cambiar de página.
    await waitFor(() => expect(new URL(window.location.href).searchParams.get('tema')).toBe('new1'));
    expect(useRouter().push).not.toHaveBeenCalled();
    window.history.replaceState(null, '', '/');
    expect(calls.find((c) => c.method === 'POST')?.url).toBe('/bff/tenant/courses/c1/forum/spaces/s9/topics');
    // Sin categoría para el estudiante: el tema de una actividad es siempre «General».
    expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ category: 'GENERAL', title: 'Mi tema' });
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Nuevo tema' })).not.toBeInTheDocument());
    expect(await screen.findByText('Ya usaste tu tema.', { exact: false })).toBeInTheDocument();
  });

  it('respondFirstShowsNoticeUntilStudentReplies', async () => {
    current = activity({ policy: 'RESPOND_FIRST', myReplies: 0 });
    const { unmount } = renderView();
    expect(screen.getByText('Aún no has publicado tu respuesta.')).toBeInTheDocument();
    expect(screen.getByText(/Publica tu respuesta para ver las de tus compañeros/)).toBeInTheDocument();
    unmount();
    current = activity({ policy: 'RESPOND_FIRST', myReplies: 1 });
    renderView();
    expect(screen.queryByText('Aún no has publicado tu respuesta.')).not.toBeInTheDocument();
    expect(screen.queryByText(/Publica tu respuesta para ver/)).not.toBeInTheDocument();
  });

  it('en un curso de solo lectura el aviso de la actividad dice que el periodo está cerrado', async () => {
    current = activity({}, { writable: false, courseReadOnly: true });
    renderView();
    expect(screen.getByText('Periodo cerrado: este curso es de solo lectura')).toBeInTheDocument();
    expect(screen.queryByText('Este foro está en modo solo lectura porque se cerró.')).toBeNull();
    expect(screen.queryByRole('button', { name: /Reabrir/ })).toBeNull();
  });

  it('closedActivityShowsReadOnlyBanner', async () => {
    current = activity({ state: 'CLOSED', closeAt: '2026-10-01T00:00:00Z' }, { writable: false });
    renderView();
    expect(screen.getByText(/solo lectura/)).toBeInTheDocument();
    // Una actividad no se «reabre» (se cierra por fecha): sin botón de reabrir.
    expect(screen.queryByRole('button', { name: /Reabrir/ })).not.toBeInTheDocument();
    await screen.findByText('Mi aporte');
    expect(screen.queryByRole('button', { name: 'Nuevo tema' })).not.toBeInTheDocument();
  });

  it('closedRespondFirstShowsClosedNoticeForStudentWithoutReply', async () => {
    current = activity({ policy: 'RESPOND_FIRST', state: 'CLOSED', myReplies: 0 }, { writable: false });
    renderView();
    expect(screen.getByText(/Este foro se cerró y no publicaste una respuesta/)).toBeInTheDocument();
    expect(screen.queryByText(/Publica tu respuesta para ver/)).not.toBeInTheDocument();
    await screen.findByText('Mi aporte');
  });

  it('activity topic cards hide the wall category badge', async () => {
    renderView();
    const link = await screen.findByRole('link', { name: /Mi aporte/ });
    expect(within(link.closest('li') as HTMLElement).queryByText('General')).not.toBeInTheDocument();
  });

  it('linksStayInsideActivityPath', async () => {
    current = activity({}, { canModerate: true });
    renderView();
    const link = await screen.findByRole('link', { name: /Mi aporte/ });
    expect(link).toHaveAttribute('href', '/courses/c1/community/activities/i1/t1');
    for (const a of screen.getAllByRole('link')) expect(a.getAttribute('href')).not.toMatch(/^\/courses\/c1\/community\/(search|moderation)/);
    expect(calls.every((c) => !/\/forum\/topics/.test(c.url))).toBe(true);
  });

  it('keeps the activity on screen when a refetch fails (isError with data)', async () => {
    vi.mocked(globalThis.fetch).mockImplementation(async (input) => (String(input).endsWith('/by-item/i1')
      ? Response.json({ title: 'Error', code: 'INTERNAL' }, { status: 500 }) : Response.json({ items, nextCursor: null })));
    renderView();
    await screen.findByText('Mi aporte');
    await waitFor(() => expect(vi.mocked(globalThis.fetch).mock.calls.some((c) => String(c[0]).endsWith('/by-item/i1'))).toBe(true));
    expect(screen.getByRole('heading', { level: 1, name: 'Debate del tema 1' })).toBeInTheDocument();
    expect(screen.queryByText('No se pudo cargar la comunidad.')).not.toBeInTheDocument();
  });

  it('has no accessibility violations', async () => {
    current = activity({ policy: 'ONE_PER_STUDENT', dueAt: '2026-11-01T15:00:00Z' });
    const { container } = renderView();
    await screen.findByText('Mi aporte');
    await expectNoA11yViolations(container);
    expect(within(container).getByRole('heading', { level: 1 })).toBeInTheDocument();
  });

  it.each([
    ['moderate only (a TA)', true, false, true, false],
    ['course edit only', false, true, true, true],
    ['both', true, true, true, true],
    ['neither (a student)', false, false, false, false],
  ])('toolsFollowServerPermissions: %s', async (_name, canModerate, canEdit, participation, edit) => {
    current = activity({}, { canModerate });
    renderView(canEdit);
    await screen.findByText('Mi aporte');
    expect(!!screen.queryByRole('link', { name: 'Participación' })).toBe(participation);
    expect(!!screen.queryByRole('button', { name: 'Editar' })).toBe(edit);
    if (participation) expect(screen.getByRole('link', { name: 'Participación' })).toHaveAttribute('href', '/courses/c1/community/activities/i1/participation');
  });

  it('en un curso de solo lectura quien edita sin moderar conserva el informe de participación, no «Editar»', async () => {
    // `canEdit` (course:update) baja con el periodo cerrado; `viewAsEditor` (el permiso real) no: el informe es una lectura.
    current = activity({}, { canModerate: false });
    renderView(false, true);
    await screen.findByText('Mi aporte');
    expect(screen.getByRole('link', { name: 'Participación' })).toHaveAttribute('href', '/courses/c1/community/activities/i1/participation');
    expect(screen.queryByRole('button', { name: 'Editar' })).toBeNull();
  });

  it('editActivitySavesWithExplicitDatesAndRefreshesHeader', async () => {
    current = activity({ dueAt: '2026-11-01T15:00:00Z', closeAt: null, acceptAnswers: false }, { canModerate: true });
    renderView(true);
    await userEvent.click(screen.getByRole('button', { name: 'Editar' }));
    const dialog = await screen.findByRole('dialog', { name: 'Editar foro' });
    const title = within(dialog).getByRole('textbox', { name: /Título/ });
    expect(title).toHaveValue('Debate del tema 1');
    expect(await within(dialog).findByRole('textbox', { name: 'Consigna' })).toHaveValue('Comenten **el caso** de estudio');
    expect(within(dialog).getByLabelText('Cierre')).toHaveValue('');
    await userEvent.clear(title);
    await userEvent.type(title, 'Debate renovado');
    await userEvent.click(within(dialog).getByRole('checkbox', { name: /Permitir aceptar respuestas/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar cambios' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')).toBeDefined());
    const put = calls.find((c) => c.method === 'PUT')!;
    expect(put.url).toBe('/bff/tenant/courses/c1/forum/activities/s9');
    // Las fechas viajan siempre (la fecha límite intacta, el cierre explícitamente nulo); la política no cambió y no se envía.
    expect(put.body).toEqual({ title: 'Debate renovado', prompt: 'Comenten **el caso** de estudio', acceptAnswers: true, dueAt: '2026-11-01T15:00:00.000Z', closeAt: null });
    expect(await screen.findByRole('heading', { level: 1, name: 'Debate renovado' })).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });
});
