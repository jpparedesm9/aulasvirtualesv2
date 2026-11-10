import { ClickToLoad } from '@/components/ui/click-to-load';
import { expectNoA11yViolations } from '@/test/a11y';
import { DataSaverProvider } from '@/components/app/data-saver';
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
  it('mueve el foco al iframe cargado y no lo roba al montar', async () => {
    render(ui);
    expect(document.body).toHaveFocus();
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    expect(screen.getByTitle('x')).toHaveFocus();
  });
  it('sin hijo enfocable el foco va al contenedor, que se anuncia como grupo con el título', async () => {
    render(<ClickToLoad label="Cargar imagen" title="Foto 1"><img alt="" src="data:," /></ClickToLoad>);
    await userEvent.click(screen.getByRole('button', { name: 'Cargar imagen' }));
    const group = screen.getByRole('group', { name: 'Foto 1' });
    expect(group).toHaveFocus();
  });
  it('el recuadro conserva el tamaño que tendrá el contenido', () => {
    const { container } = render(ui);
    expect(container.firstElementChild).toHaveClass('aspect-video', 'w-full');
  });
  it('una vez cargado, el contenedor conserva el tamaño reservado', async () => {
    render(ui);
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    expect(screen.getByRole('group', { name: 'Clase 1' })).toHaveClass('aspect-video', 'w-full');
  });
  it('una vez cargado, queda cargado aunque el modo cambie', async () => {
    const wrap = (initial: { pref: 'on' | 'off'; active: boolean }) => <DataSaverProvider initial={initial}>{ui}</DataSaverProvider>;
    const { rerender } = render(wrap({ pref: 'on', active: true }));
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    const frame = document.querySelector('iframe');
    rerender(wrap({ pref: 'off', active: false }));
    expect(document.querySelector('iframe')).toBe(frame);
    rerender(wrap({ pref: 'on', active: true }));
    expect(document.querySelector('iframe')).toBe(frame);
  });
  it('es accesible antes y después', async () => {
    const { container } = render(ui);
    await expectNoA11yViolations(container, { iframes: false });
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    await expectNoA11yViolations(container, { iframes: false });
  });
});
