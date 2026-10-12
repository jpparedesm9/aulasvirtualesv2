import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ReportDialog } from './report-dialog';

let bodies: unknown[];
let status: number;
beforeEach(() => {
  vi.restoreAllMocks();
  bodies = []; status = 204;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    if (init?.method === 'POST' && String(input).endsWith('/posts/p1/report')) {
      bodies.push(JSON.parse(String(init.body)));
      return status === 204 ? new Response(null, { status }) : new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code: 'FORUM_READ_ONLY' }), { status, headers: { 'content-type': 'application/problem+json' } });
    }
    return Response.json({});
  });
});

describe('ReportDialog', () => {
  it('reportDialogSendsReasonAndConfirms', async () => {
    const onOpenChange = vi.fn();
    render(<ReportDialog courseId="c1" postId="p1" open onOpenChange={onOpenChange} />);
    await userEvent.type(screen.getByLabelText(/^Motivo/), '  Es spam  ');
    await userEvent.click(screen.getByRole('button', { name: 'Enviar reporte' }));
    await waitFor(() => expect(bodies).toEqual([{ reason: 'Es spam' }]));
    expect(await screen.findByText('Reporte enviado. Gracias por avisar.')).toBeInTheDocument();
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  it('requires a reason and caps it at 500 characters', async () => {
    render(<ReportDialog courseId="c1" postId="p1" open onOpenChange={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: 'Enviar reporte' }));
    expect(await screen.findByText('Escribe un motivo.')).toBeInTheDocument();
    expect(bodies).toEqual([]);
    expect(screen.getByLabelText(/^Motivo/)).toHaveAttribute('maxlength', '500');
  });

  it('shows the translated error and stays open when the server rejects', async () => {
    status = 409;
    const onOpenChange = vi.fn();
    render(<ReportDialog courseId="c1" postId="p1" open onOpenChange={onOpenChange} />);
    await userEvent.type(screen.getByLabelText(/^Motivo/), 'spam');
    await userEvent.click(screen.getByRole('button', { name: 'Enviar reporte' }));
    expect(await screen.findByText(/solo lectura/)).toBeInTheDocument();
    expect(onOpenChange).not.toHaveBeenCalledWith(false);
  });

  it('has no axe violations', async () => {
    render(<ReportDialog courseId="c1" postId="p1" open onOpenChange={() => {}} />);
    await screen.findByRole('dialog');
    await expectNoA11yViolations(document.body);
  });
});
