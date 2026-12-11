import { Plus } from 'lucide-react';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Button, IconButton, Link } from '@/components/ui';

describe('Button', () => {
  it('renders variants and sizes as data attributes', () => {
    render(<Button variant="danger" size="sm">Eliminar</Button>);
    const b = screen.getByRole('button', { name: 'Eliminar' });
    expect(b).toHaveAttribute('data-variant', 'danger');
    expect(b).toHaveAttribute('data-size', 'sm');
  });
  it('aiVariantRendersWithItsDataAttribute', () => {
    render(<Button variant="ai">Diseñar con IA</Button>);
    const b = screen.getByRole('button', { name: 'Diseñar con IA' });
    expect(b).toHaveAttribute('data-variant', 'ai');
    // Iris gradient with fixed white text, independent of the tenant theme tokens.
    expect(b).toHaveClass('bg-gradient-to-br', 'from-iris-600', 'to-iris-700', 'text-white');
  });
  it('loading disables the button, keeps the label and shows a spinner', () => {
    render(<Button loading>Guardar</Button>);
    const b = screen.getByRole('button', { name: /Guardar/ });
    expect(b).toBeDisabled();
    expect(b).toHaveAttribute('aria-busy', 'true');
    expect(b.querySelector('[data-slot="spinner"]')).not.toBeNull();
  });
  it('fires onClick with keyboard', async () => {
    const onClick = vi.fn();
    render(<Button onClick={onClick}>Ir</Button>);
    await userEvent.tab();
    await userEvent.keyboard('{Enter}');
    expect(onClick).toHaveBeenCalledTimes(1);
  });
  it('has no a11y violations', async () => {
    const { container } = render(<div><Button>Primario</Button><Button variant="secondary">Secundario</Button><Button variant="ghost">Fantasma</Button><Button variant="strong">Fuerte</Button><Button variant="danger">Peligro</Button><Button variant="ai">IA</Button><Button disabled>Deshabilitado</Button></div>);
    await expectNoA11yViolations(container);
  });
});

describe('IconButton', () => {
  it('requires an accessible label', async () => {
    const { container } = render(<IconButton label="Crear"><Plus /></IconButton>);
    expect(screen.getByRole('button', { name: 'Crear' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('Link', () => {
  it('renders an anchor with inline variant by default', () => {
    render(<Link href="/x">Ver todo</Link>);
    expect(screen.getByRole('link', { name: 'Ver todo' })).toHaveAttribute('href', '/x');
  });
  it('button variant reuses button styles', () => {
    render(<Link href="/x" variant="button" buttonVariant="secondary">Ir</Link>);
    expect(screen.getByRole('link')).toHaveAttribute('data-variant', 'secondary');
  });
  it('has no a11y violations', async () => {
    const { container } = render(<div><Link href="/x">Inline</Link><Link href="/y" variant="button">Botón</Link></div>);
    await expectNoA11yViolations(container);
  });
});
