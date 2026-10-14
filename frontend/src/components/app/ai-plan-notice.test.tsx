import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { AiPlanNotice } from './ai-plan-notice';

describe('AiPlanNotice', () => {
  it('links to billing for managers', async () => {
    const { container } = render(<AiPlanNotice canManage />);
    expect(screen.getByText(/incluye inteligencia artificial/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ver planes' })).toHaveAttribute('href', '/admin/billing');
    await expectNoA11yViolations(container);
  });

  it('shows plain text without billing:manage', async () => {
    const { container } = render(<AiPlanNotice canManage={false} />);
    expect(screen.getByText(/incluye inteligencia artificial/)).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('accepts a custom message and extra actions', () => {
    render(<AiPlanNotice canManage={false} message="Mensaje propio"><button type="button">Alternativa</button></AiPlanNotice>);
    expect(screen.getByText('Mensaje propio')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Alternativa' })).toBeInTheDocument();
  });
});
