import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { AccessibilityForm } from './accessibility-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

describe('AccessibilityForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('muestra el contacto guardado y no tiene violaciones de accesibilidad', async () => {
    const { container } = render(<AccessibilityForm initial={{ contactEmail: 'a@b.test' }} />);
    expect(screen.getByLabelText(/^Correo de contacto/)).toHaveValue('a@b.test');
    await expectNoA11yViolations(container);
  });

  it('guarda el correo escrito', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json({ contactEmail: 'x@y.test' }); });
    render(<AccessibilityForm initial={{ contactEmail: null }} />);
    await userEvent.type(screen.getByLabelText(/^Correo de contacto/), '  x@y.test ');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toEqual([{ contactEmail: 'x@y.test' }]));
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('en blanco envía una cadena vacía para borrar el contacto', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json({ contactEmail: null }); });
    render(<AccessibilityForm initial={{ contactEmail: 'a@b.test' }} />);
    await userEvent.clear(screen.getByLabelText(/^Correo de contacto/));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toEqual([{ contactEmail: '' }]));
  });
});
