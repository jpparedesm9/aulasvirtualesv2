import { ClickToLoad } from '@/components/ui/click-to-load';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';

const ui = (
  <ClickToLoad label="Cargar vídeo" title="Clase 1" meta="12 min" className="aspect-video w-full">
    <iframe title="x" src="https://example.test" />
  </ClickToLoad>
);

describe('ClickToLoad', () => {
  it('no monta el contenido hasta el clic', async () => {
    render(ui);
    expect(document.querySelector('iframe')).toBeNull();
    expect(screen.getByText('Clase 1')).toBeInTheDocument();
    expect(screen.getByText('12 min')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    expect(document.querySelector('iframe')).not.toBeNull();
    expect(screen.queryByRole('button', { name: 'Cargar vídeo' })).toBeNull();
  });
  it('mueve el foco al contenido cargado y no lo roba al montar', async () => {
    render(ui);
    expect(document.body).toHaveFocus();
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    expect(document.querySelector('iframe')!.parentElement).toHaveFocus();
  });
  it('el recuadro conserva el tamaño que tendrá el contenido', () => {
    const { container } = render(ui);
    expect(container.firstElementChild).toHaveClass('aspect-video', 'w-full');
  });
  it('una vez cargado, queda cargado aunque se vuelva a pintar', async () => {
    const { rerender } = render(ui);
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    const frame = document.querySelector('iframe');
    rerender(ui);
    expect(document.querySelector('iframe')).toBe(frame);
  });
  it('es accesible antes y después', async () => {
    const { container } = render(ui);
    await expectNoA11yViolations(container, { iframes: false });
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    await expectNoA11yViolations(container, { iframes: false });
  });
});
