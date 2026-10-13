import type { ActivityDto, PostView, TopicView as TopicViewData } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { activity, post, topic, topicView } from '../../../fixtures';
import { ActivityTopic } from './activity-topic';

let current: ActivityDto;
let data: TopicViewData;
let calls: { url: string; method: string; body?: unknown }[];

const root = () => post({ id: 'p0', body: 'Consigna del debate' });
const reply = (id: string, body: string): PostView => post({ id, parentId: 'p0', depth: 1, author: { id: 'u2', name: 'Luis Gómez' }, body });

beforeEach(() => {
  vi.restoreAllMocks();
  calls = [];
  current = activity({ policy: 'RESPOND_FIRST', myReplies: 0 });
  data = topicView([root()], { topic: topic({ id: 't1', title: 'Debate del tema 1' }) });
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'POST' && url.endsWith('/spaces/s9/topics/t1/posts')) {
      // El servidor ya cuenta la respuesta y deja de filtrar las ajenas.
      current = { ...current, myReplies: 1 };
      data = topicView([root(), reply('mine', 'Mi respuesta'), reply('r2', 'Respuesta de Luis')], { topic: topic({ id: 't1', title: 'Debate del tema 1' }) });
      return Response.json(reply('mine', 'Mi respuesta'), { status: 201 });
    }
    if (method === 'GET' && url.endsWith('/forum/activities/by-item/i1')) return Response.json(current);
    if (method === 'GET' && url.endsWith('/forum/spaces/s9/space')) return Response.json(current.space);
    if (method === 'GET' && /\/forum\/spaces\/s9\/topics\/t1(\?|$)/.test(url)) return Response.json(data);
    return Response.json({});
  });
});

const renderTopic = () => render(<ActivityTopic courseId="c1" itemId="i1" topicId="t1" initialActivity={current} />);

describe('ActivityTopic', () => {
  it('respondFirstShowsNoticeUntilStudentReplies', async () => {
    renderTopic();
    expect(await screen.findByText('Consigna del debate')).toBeInTheDocument();
    expect(screen.getByText(/Publica tu respuesta para ver las de tus compañeros/)).toBeInTheDocument();
    expect(screen.queryByText('Respuesta de Luis')).not.toBeInTheDocument();
  });

  it('repliesAppearAfterPosting', async () => {
    renderTopic();
    await userEvent.type(await screen.findByRole('textbox', { name: 'Responder' }), 'Mi respuesta');
    await userEvent.click(screen.getByRole('button', { name: 'Comentar' }));
    expect(await screen.findByText('Respuesta de Luis')).toBeInTheDocument();
    expect(calls.find((c) => c.method === 'POST')).toMatchObject({ url: '/bff/tenant/courses/c1/forum/spaces/s9/topics/t1/posts', body: { parentId: 'p0', body: 'Mi respuesta' } });
    // La participación se refresca: el aviso desaparece.
    await waitFor(() => expect(screen.queryByText(/Publica tu respuesta para ver/)).not.toBeInTheDocument());
  });

  it('linksStayInsideActivityPath', async () => {
    renderTopic();
    const back = await screen.findByRole('link', { name: 'Volver al foro' });
    expect(back).toHaveAttribute('href', '/courses/c1/community/activities/i1');
    expect(calls.filter((c) => !c.url.endsWith('/auth/me')).every((c) => c.url.includes('/spaces/s9/') || c.url.includes('/activities/'))).toBe(true);
  });

  it('closedActivityShowsReadOnlyBanner', async () => {
    current = activity({ policy: 'OPEN', state: 'CLOSED' }, { writable: false });
    renderTopic();
    // Esperar al hilo: el aviso del encabezado y la razón de la caja de respuesta salen de la actividad, no del muro.
    await screen.findByText('Consigna del debate');
    const texts = await screen.findAllByText('Este foro está en modo solo lectura porque se cerró.');
    expect(texts.length).toBeGreaterThanOrEqual(2);
    expect(screen.queryByText(/el curso terminó/)).not.toBeInTheDocument();
  });

  it('closedRespondFirstShowsClosedNoticeInsteadOfEmptyReplies', async () => {
    current = activity({ policy: 'RESPOND_FIRST', state: 'CLOSED', myReplies: 0 }, { writable: false });
    renderTopic();
    await screen.findByText('Consigna del debate');
    expect(screen.getByText(/Este foro se cerró y no publicaste una respuesta/)).toBeInTheDocument();
    expect(screen.queryByText('Todavía no hay comentarios.')).not.toBeInTheDocument();
    expect(document.querySelector('#replies-heading')!.parentElement!.querySelector('ul')).toBeNull();
  });

  it('hides the category badge inside an activity', async () => {
    renderTopic();
    await screen.findByText('Consigna del debate');
    expect(screen.queryByText('General')).not.toBeInTheDocument();
  });

  it('has no accessibility violations', async () => {
    const { container } = renderTopic();
    await screen.findByText('Consigna del debate');
    await expectNoA11yViolations(container);
  });
});
