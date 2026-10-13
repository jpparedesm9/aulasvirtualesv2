import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ReplyBox } from './reply-box';

let posted: unknown[];
beforeEach(() => {
  vi.restoreAllMocks();
  posted = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    if (init?.method === 'POST' && String(input).endsWith('/topics/t1/posts')) { posted.push(JSON.parse(String(init.body))); return Response.json({ id: 'new' }, { status: 201 }); }
    return Response.json({});
  });
});

describe('ReplyBox', () => {
  it('sends the reply to the parent and clears the editor', async () => {
    const onDone = vi.fn();
    render(<ReplyBox courseId="c1" topicId="t1" parentId="p0" onDone={onDone} />);
    const box = await screen.findByRole('textbox', { name: 'Responder' });
    await userEvent.type(box, 'Gracias por la ayuda');
    await userEvent.click(screen.getByRole('button', { name: 'Comentar' }));
    await waitFor(() => expect(posted).toEqual([{ parentId: 'p0', body: 'Gracias por la ayuda', attachmentIds: [] }]));
    await waitFor(() => expect(box).toHaveValue(''));
    expect(onDone).toHaveBeenCalled();
  });

  it('offers attachments by default and omits the picker with noAttachments', async () => {
    const { unmount } = render(<ReplyBox courseId="c1" topicId="t1" parentId="p0" />);
    expect(await screen.findByRole('button', { name: 'Adjuntar archivo' })).toBeInTheDocument();
    unmount();
    render(<ReplyBox courseId="c1" topicId="t1" parentId="p0" noAttachments />);
    await screen.findByRole('textbox', { name: 'Responder' });
    expect(screen.queryByRole('button', { name: 'Adjuntar archivo' })).not.toBeInTheDocument();
  });

  it('does not send an empty reply', async () => {
    render(<ReplyBox courseId="c1" topicId="t1" parentId="p0" />);
    // Los botones aparecen al enfocar la caja (como en Skool).
    expect(screen.queryByRole('button', { name: 'Comentar' })).not.toBeInTheDocument();
    await userEvent.click(await screen.findByRole('textbox', { name: 'Responder' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Comentar' }));
    expect(await screen.findByText('Escribe un mensaje.')).toBeInTheDocument();
    expect(posted).toEqual([]);
  });

  it('is disabled with the reason when it cannot be used', async () => {
    render(<ReplyBox courseId="c1" topicId="t1" parentId="p0" disabledReason="Este tema está cerrado." />);
    expect(screen.getByRole('textbox', { name: 'Responder' })).toBeDisabled();
    expect(screen.getByText('Este tema está cerrado.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Comentar' })).not.toBeInTheDocument();
  });

  it('has no axe violations', async () => {
    const { container } = render(<ReplyBox courseId="c1" topicId="t1" parentId="p0" />);
    await screen.findByRole('textbox', { name: 'Responder' });
    await expectNoA11yViolations(container);
  });
});
