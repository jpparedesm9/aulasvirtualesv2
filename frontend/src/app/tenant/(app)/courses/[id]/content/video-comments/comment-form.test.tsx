import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { CommentForm } from './comment-form';

let posts: unknown[];
let gate: Promise<void>;
let release: () => void;

beforeEach(() => {
  vi.restoreAllMocks();
  posts = [];
  gate = new Promise<void>((r) => { release = r; });
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    if (init?.method === 'POST' && String(input).endsWith('/forum/spaces/v1/topics')) {
      posts.push(JSON.parse(String(init.body)));
      await gate;
      return Response.json({ topic: { id: 'n1' }, posts: [], nextCursor: null }, { status: 201 });
    }
    return Response.json({});
  });
});

const setup = (over: Partial<Parameters<typeof CommentForm>[0]> = {}) => {
  const onCreated = vi.fn(); const onCancel = vi.fn();
  const view = render(<CommentForm courseId="c1" spaceId="v1" second={222} onCreated={onCreated} onCancel={onCancel} {...over} />);
  return { onCreated, onCancel, ...view };
};

describe('CommentForm', () => {
  it('sendsOnlyBodyAndSecondAndReportsSuccess', async () => {
    const { onCreated } = setup();
    await userEvent.type(await screen.findByRole('textbox', { name: 'Tu comentario' }), '  Hola  ');
    await userEvent.click(screen.getByRole('button', { name: 'Publicar comentario' }));
    release();
    await waitFor(() => expect(onCreated).toHaveBeenCalledTimes(1));
    expect(posts).toEqual([{ body: 'Hola', videoSecond: 222 }]);
  });

  it('abortsOnUnmount: no success callback after leaving', async () => {
    const { onCreated, unmount } = setup();
    await userEvent.type(await screen.findByRole('textbox', { name: 'Tu comentario' }), 'Hola');
    await userEvent.click(screen.getByRole('button', { name: 'Publicar comentario' }));
    await waitFor(() => expect(posts).toHaveLength(1));
    unmount();
    release();
    await new Promise((r) => setTimeout(r, 20));
    expect(onCreated).not.toHaveBeenCalled();
  });

  it('disablesTheFieldsWhileSending and has a visible time heading', async () => {
    setup();
    expect(screen.getByRole('heading', { name: 'Comentario en 3:42' })).toBeInTheDocument();
    await userEvent.type(await screen.findByRole('textbox', { name: 'Tu comentario' }), 'Hola');
    await userEvent.click(screen.getByRole('button', { name: 'Publicar comentario' }));
    expect(await screen.findByRole('textbox', { name: 'Tu comentario' })).toBeDisabled();
    release();
  });

  it('hasNoAxeViolations', async () => {
    const { container } = setup();
    await screen.findByRole('textbox', { name: 'Tu comentario' });
    await expectNoA11yViolations(container);
  });
});
