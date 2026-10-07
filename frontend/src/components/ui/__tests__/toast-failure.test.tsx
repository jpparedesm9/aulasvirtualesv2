import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';

describe('Toast: fallo al cargar la capa', () => {
  it('la app sigue renderizando y toast() no lanza', async () => {
    vi.resetModules();
    vi.doMock('../toast-layer', () => { throw new Error('chunk load failed'); });
    const spy = vi.spyOn(console, 'error').mockImplementation(() => {});
    const { ToastProvider, useToast } = await import('../toast');
    function Demo() { const { toast } = useToast(); return <button onClick={() => toast({ title: 'Guardado' })}>Guardar</button>; }
    render(<ToastProvider><p>Contenido</p><Demo /></ToastProvider>);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await vi.waitFor(() => expect(spy).toHaveBeenCalledWith(expect.stringContaining('[toast]'), expect.any(Error)));
    expect(screen.getByText('Contenido')).toBeInTheDocument();
    spy.mockRestore();
    vi.doUnmock('../toast-layer');
  });
});
