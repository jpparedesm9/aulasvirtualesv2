import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { MiniCalendar } from './mini-calendar';

describe('MiniCalendar', () => {
  it('marks today and the selected day and picks another on click', async () => {
    const onSelect = vi.fn();
    const { container } = render(<MiniCalendar selected="2026-11-05" today="2026-11-03" onSelect={onSelect} />);
    expect(screen.getByText('noviembre de 2026')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'martes, 3 de noviembre' })).toHaveAttribute('aria-current', 'date');
    expect(screen.getByRole('button', { name: 'jueves, 5 de noviembre' })).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(screen.getByRole('button', { name: 'sábado, 14 de noviembre' }));
    expect(onSelect).toHaveBeenCalledWith('2026-11-14');
    await expectNoA11yViolations(container);
  });

  it('browses months without selecting and follows the selected day when it changes', async () => {
    const onSelect = vi.fn();
    const { rerender } = render(<MiniCalendar selected="2026-11-05" today="2026-11-03" onSelect={onSelect} />);
    await userEvent.click(screen.getByRole('button', { name: 'Mes siguiente del minicalendario' }));
    expect(screen.getByText('diciembre de 2026')).toBeInTheDocument();
    expect(onSelect).not.toHaveBeenCalled();
    rerender(<MiniCalendar selected="2026-10-20" today="2026-11-03" onSelect={onSelect} />);
    expect(screen.getByText('octubre de 2026')).toBeInTheDocument();
  });

  it('moves focus with the arrow keys and across months', async () => {
    render(<MiniCalendar selected="2026-11-30" today="2026-11-03" onSelect={vi.fn()} />);
    screen.getByRole('button', { name: 'lunes, 30 de noviembre' }).focus();
    await userEvent.keyboard('{ArrowRight}{ArrowRight}');
    expect(screen.getByText('diciembre de 2026')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'miércoles, 2 de diciembre' })).toHaveFocus();
  });
});
