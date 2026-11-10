import { Brand } from '@/components/app/brand';
import { renderWithProviders as render, screen } from '@/test/render';

vi.mock('next/navigation', async (orig) => ({ ...(await orig<typeof import('next/navigation')>()), useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }), usePathname: () => '/' }));

describe('Brand', () => {
  // Con un nombre largo el enlace no puede crecer más que su contenedor (la barra lateral recorta lo que sobresale, y con ello el anillo de foco):
  // el enlace se limita al ancho disponible y el nombre se trunca con puntos suspensivos.
  it('con enlace, limita su ancho al del contenedor y trunca el nombre largo', () => {
    render(<Brand name="Instituto Superior Tecnológico de Nombre Larguísimo" href="/" title="Ir a la página principal" />);
    const link = screen.getByRole('link');
    expect(link).toHaveClass('max-w-full');
    const inner = link.firstElementChild as HTMLElement;
    expect(inner).toHaveClass('max-w-full');
    const name = screen.getByText('Instituto Superior Tecnológico de Nombre Larguísimo');
    expect(name).toHaveClass('truncate', 'min-w-0');
  });

  // El nombre truncado debe poder leerse completo (al pasar el puntero) sin cambiar el nombre accesible del enlace.
  it('el nombre truncado lleva el nombre completo en title y el enlace conserva su nombre accesible', () => {
    render(<Brand name="Instituto Superior Tecnológico de Nombre Larguísimo" href="/" title="Ir a la página principal" />);
    expect(screen.getByText('Instituto Superior Tecnológico de Nombre Larguísimo')).toHaveAttribute('title', 'Instituto Superior Tecnológico de Nombre Larguísimo');
    expect(screen.getByRole('link')).toHaveAccessibleName('Instituto Superior Tecnológico de Nombre Larguísimo');
  });
});
