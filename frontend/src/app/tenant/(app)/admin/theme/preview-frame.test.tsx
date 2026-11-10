import { renderWithProviders as render, screen } from '@/test/render';
import { PreviewFrame } from './preview-frame';

describe('PreviewFrame', () => {
  // La galería de la vista previa tiene decenas de controles de muestra: con tabindex=-1 el navegador no mete el contenido del iframe en el orden del Tab
  // (sin él, quien tabula tendría que atravesar la galería entera para pasar del editor al botón «Guardar»). El título sigue disponible para lectores de pantalla.
  it('no mete los controles de muestra de la galería en el orden del Tab', () => {
    render(<PreviewFrame src="/design?preview=1" title="Vista previa del tema" />);
    expect(screen.getByTitle('Vista previa del tema')).toHaveAttribute('tabindex', '-1');
  });
});
