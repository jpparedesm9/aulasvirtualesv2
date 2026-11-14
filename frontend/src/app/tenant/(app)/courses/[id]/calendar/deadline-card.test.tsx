import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { DeadlineCard } from './deadline-card';
import { deadline } from './fixtures';

describe('DeadlineCard: cuestionario', () => {
  it('el cierre de un cuestionario se dice como tal y enlaza al cuestionario en el aula', async () => {
    const { container } = render(<DeadlineCard deadline={deadline({ kind: 'QUIZ', itemId: 'z1', title: 'Prueba 1', href: '/courses/c1/learn?item=z1' })} timezone="America/Guayaquil" />);
    expect(screen.getByText('Cierre')).toBeInTheDocument();
    expect(screen.queryByText('Entrega')).toBeNull();
    expect(screen.getByRole('heading', { name: 'Prueba 1' })).toBeInTheDocument();
    expect(screen.getByText('Cuestionario del aula')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ir al cuestionario' })).toHaveAttribute('href', '/courses/c1/learn?item=z1');
    await expectNoA11yViolations(container);
  });

  it('la tarea conserva su texto', () => {
    render(<DeadlineCard deadline={deadline()} timezone="UTC" />);
    expect(screen.getByText('Entrega')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ir a la tarea' })).toBeInTheDocument();
  });
});
