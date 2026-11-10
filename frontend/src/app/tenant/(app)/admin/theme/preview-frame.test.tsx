import { renderWithProviders as render, screen } from '@/test/render';
import { PreviewFrame } from './preview-frame';

describe('PreviewFrame', () => {
  // La vista previa es interactiva (menús y diálogos de muestra): debe poder alcanzarse con el teclado (WCAG 2.1.1). Quien no quiera recorrerla usa el
  // enlace «Saltar la vista previa» del editor, no un tabindex negativo.
  it('queda en el orden del Tab (sin tabindex negativo)', () => {
    render(<PreviewFrame src="/design?preview=1" title="Vista previa del tema" />);
    expect(screen.getByTitle('Vista previa del tema')).not.toHaveAttribute('tabindex', '-1');
  });
});
