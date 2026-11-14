import type { RegradeSummary } from '@/lib/quiz/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { stat } from './quiz-fixtures';
import { QuizRegradeDialog } from './quiz-regrade-dialog';

const BASE = '/bff/tenant/courses/c1/quizzes/z1/results';
const summary = (over: Partial<RegradeSummary> = {}): RegradeSummary => ({ changed: 12, up: 9, down: 3, unchangedManual: 2, ...over });

function api(preview: RegradeSummary, apply: () => Response = () => Response.json(preview)) {
  return mockFetch((method, url) => {
    if (method === 'POST' && url === `${BASE}/regrade/preview`) return Response.json(preview);
    if (method === 'POST' && url === `${BASE}/regrade`) return apply();
    return undefined;
  });
}
const renderDialog = (onClose = vi.fn()) => render(<QuizRegradeDialog courseId="c1" itemId="z1" question={stat()} onClose={onClose} />);

describe('QuizRegradeDialog', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('muestra la vista previa (cuántos cambian, bajan y no cambian por estar calificados a mano) y recalifica al confirmar', async () => {
    const calls = api(summary());
    const onClose = vi.fn();
    renderDialog(onClose);
    const dialog = await screen.findByRole('dialog', { name: 'Recalificar «Capital de Ecuador»' });
    expect(await within(dialog).findByText('12 cambian, 3 bajan, 2 no cambian: calificadas a mano')).toBeInTheDocument();
    expect(within(dialog).getByText(/Los intentos que siguen en curso no se recalifican/)).toBeInTheDocument();
    expect(calls[0]).toEqual({ method: 'POST', url: `${BASE}/regrade/preview`, body: { questionId: 'q1' } });
    await expectNoA11yViolations(dialog);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Recalificar' }));
    await waitFor(() => expect(calls.find((c) => c.url === `${BASE}/regrade`)).toEqual({ method: 'POST', url: `${BASE}/regrade`, body: { questionId: 'q1' } }));
    expect(await screen.findByText('Recalificado: 12 intentos cambiaron.')).toBeInTheDocument();
    expect(onClose).toHaveBeenCalled();
  });

  it('si es incompatible explica el motivo y no deja confirmar', async () => {
    const calls = api(summary({ changed: 0, up: 0, down: 0, unchangedManual: 0, incompatible: { reason: 'optionsChanged' } }));
    renderDialog();
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText(/Las opciones de la pregunta ya no son las que se respondieron/)).toBeInTheDocument();
    expect(within(dialog).queryByRole('button', { name: 'Recalificar' })).toBeNull();
    expect(within(dialog).queryByText(/cambian/)).toBeNull();
    await expectNoA11yViolations(dialog);
    expect(calls.some((c) => c.url === `${BASE}/regrade`)).toBe(false);
  });

  it('el cambio de tipo también se explica', async () => {
    api(summary({ incompatible: { reason: 'typeChanged' } }));
    renderDialog();
    expect(await screen.findByText(/La pregunta cambió de tipo/)).toBeInTheDocument();
  });

  it('si la pregunta cambió entre la vista previa y la confirmación, el 409 lo explica y quita «Recalificar»', async () => {
    api(summary(), () => problem(409, { code: 'QUIZ_REGRADE_INCOMPATIBLE', reason: 'typeChanged' }));
    const onClose = vi.fn();
    renderDialog(onClose);
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(await within(dialog).findByRole('button', { name: 'Recalificar' }));
    expect(await within(dialog).findByText(/La pregunta cambió de tipo/)).toBeInTheDocument();
    expect(within(dialog).queryByRole('button', { name: 'Recalificar' })).toBeNull();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('si nada cambia lo dice y no ofrece recalificar', async () => {
    api(summary({ changed: 0, up: 0, down: 0, unchangedManual: 1 }));
    renderDialog();
    const dialog = await screen.findByRole('dialog');
    expect(await within(dialog).findByText('Ningún intento cambia con la versión actual de la pregunta.')).toBeInTheDocument();
    expect(within(dialog).getByText('0 cambian, 0 bajan, 1 no cambia: calificada a mano')).toBeInTheDocument();
    expect(within(dialog).queryByRole('button', { name: 'Recalificar' })).toBeNull();
  });
});
