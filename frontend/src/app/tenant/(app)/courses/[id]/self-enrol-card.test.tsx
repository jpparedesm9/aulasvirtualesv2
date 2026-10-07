import type { SelfOption } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { SelfEnrolCard } from './self-enrol-card';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code }), { status, headers: { 'content-type': 'application/problem+json' } });
const opt = (over: Partial<SelfOption>): SelfOption => ({ methodId: 'm1', name: '', requiresKey: true, open: true, full: false, enrolled: false, availableFrom: null, availableTo: null, ...over });

describe('SelfEnrolCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('renders nothing when the course has no self-enrolment', () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([]));
    const { container } = render(<SelfEnrolCard courseId="c1" initial={[]} />);
    expect(container).toBeEmptyDOMElement();
  });

  it('sends the key and reports a wrong key', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => {
      if (init?.method === 'POST') { bodies.push(JSON.parse(String(init.body))); return problem(403, 'ENROLMENT_KEY_INVALID'); }
      return Response.json([opt({})]);
    });
    const { container } = render(<SelfEnrolCard courseId="c1" initial={[opt({})]} />);
    await expectNoA11yViolations(container);
    await userEvent.type(screen.getByLabelText('Clave de matriculación'), 'mala');
    await userEvent.click(screen.getByRole('button', { name: 'Matricularme' }));
    expect(await screen.findByText('La clave no es correcta.')).toBeInTheDocument();
    expect(bodies[0]).toEqual({ methodId: 'm1', key: 'mala' });
  });

  it('disables joining when full or closed and lets enrolled users leave', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => (init?.method === 'DELETE' ? new Response(null, { status: 204 }) : Response.json([opt({ enrolled: true })])));
    const first = render(<SelfEnrolCard courseId="c1" initial={[opt({ requiresKey: false, full: true })]} />);
    expect(screen.getByRole('button', { name: 'Matricularme' })).toBeDisabled();
    first.unmount();
    render(<SelfEnrolCard courseId="c1" initial={[opt({ enrolled: true })]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Darme de baja' }));
    await waitFor(() => expect(globalThis.fetch).toHaveBeenCalledWith('/bff/tenant/courses/c1/self-enrol', expect.objectContaining({ method: 'DELETE' })));
  });
});
