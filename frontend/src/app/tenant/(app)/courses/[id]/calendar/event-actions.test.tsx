import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { AddMenu, OwnerActions } from './event-actions';
import { event, weeklyOccurrence } from './fixtures';

const lastUrl = (spy: ReturnType<typeof vi.spyOn>) => String(spy.mock.calls[0]![0]);
const deleteSpy = () => vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));

afterEach(() => vi.restoreAllMocks());

describe('OwnerActions delete', () => {
  it('deleting a series occurrence asks for the scope and sends it', async () => {
    const spy = deleteSpy();
    render(<OwnerActions event={weeklyOccurrence({ canEdit: true })} timezone="America/Guayaquil" />);
    await userEvent.click(screen.getByRole('button', { name: 'Borrar' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByRole('radio', { name: 'Solo este evento' })).toBeChecked();
    expect(within(dialog).getByText('Las ocurrencias pasadas se conservan.')).toBeInTheDocument();
    // Las opciones no entran en la descripción del diálogo: el lector solo lee la frase corta.
    const described = document.getElementById(dialog.getAttribute('aria-describedby')!)!;
    expect(within(described).queryByRole('radio')).toBeNull();
    expect(described).toHaveTextContent('Las ocurrencias pasadas se conservan.');
    await expectNoA11yViolations(dialog);
    await userEvent.click(within(dialog).getByRole('radio', { name: 'Todos los eventos futuros de la serie' }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Borrar' }));
    await waitFor(() => expect(spy).toHaveBeenCalled());
    expect(lastUrl(spy)).toBe('/bff/tenant/events/e1?scope=ALL');
    expect(spy.mock.calls[0]![1]).toMatchObject({ method: 'DELETE' });
  });

  it('the series confirmation deletes only this occurrence by default', async () => {
    const spy = deleteSpy();
    render(<OwnerActions event={weeklyOccurrence({ canEdit: true })} timezone="America/Guayaquil" />);
    await userEvent.click(screen.getByRole('button', { name: 'Borrar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Borrar' }));
    await waitFor(() => expect(spy).toHaveBeenCalled());
    expect(lastUrl(spy)).toBe('/bff/tenant/events/e1?scope=THIS');
  });

  it('a one-off event keeps the plain confirmation, with no scope', async () => {
    const spy = deleteSpy();
    render(<OwnerActions event={event({ canEdit: true })} timezone="America/Guayaquil" />);
    await userEvent.click(screen.getByRole('button', { name: 'Borrar' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).queryByRole('radio')).toBeNull();
    expect(within(dialog).queryByText('Las ocurrencias pasadas se conservan.')).toBeNull();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Borrar' }));
    await waitFor(() => expect(spy).toHaveBeenCalled());
    expect(lastUrl(spy)).toBe('/bff/tenant/events/e1?scope=THIS');
  });
});

describe('AddMenu', () => {
  it('offers the series .ics for a series occurrence', async () => {
    render(<AddMenu event={weeklyOccurrence()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Añadir' }));
    expect(await screen.findByRole('menuitem', { name: 'Añadir la serie (.ics)' })).toHaveAttribute('href', '/bff/tenant/events/e1.ics?scope=ALL');
    expect(screen.getByRole('menuitem', { name: 'Descargar .ics' })).toHaveAttribute('href', '/bff/tenant/events/e1.ics');
  });

  it('a one-off event has no series .ics', async () => {
    render(<AddMenu event={event()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Añadir' }));
    await screen.findByRole('menuitem', { name: 'Descargar .ics' });
    expect(screen.queryByRole('menuitem', { name: 'Añadir la serie (.ics)' })).toBeNull();
  });
});
