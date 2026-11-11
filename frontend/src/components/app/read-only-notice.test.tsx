import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { ReadOnlyNotice } from './read-only-notice';

describe('ReadOnlyNotice', () => {
  it('anuncia que el periodo está cerrado y el curso es de solo lectura, sin acciones', async () => {
    const { container } = render(<ReadOnlyNotice />);
    expect(screen.getByRole('status')).toHaveTextContent('Periodo cerrado: este curso es de solo lectura');
    expect(screen.queryByRole('button')).toBeNull();
    await expectNoA11yViolations(container);
  });
});
