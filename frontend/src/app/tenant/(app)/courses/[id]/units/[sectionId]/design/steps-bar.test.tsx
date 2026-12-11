import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import { StepsBar } from './steps-bar';

describe('StepsBar', () => {
  it('marksTheCurrentStepAndOnlyThat', () => {
    render(<StepsBar current="plan" />);
    const list = screen.getByRole('list', { name: 'Pasos del diseñador' });
    const items = within(list).getAllByRole('listitem');
    expect(items.map((li) => li.textContent)).toEqual(['1Describir', '2Plan', '3Generar', '4Editar', '5Publicar']);
    expect(items.filter((li) => li.getAttribute('aria-current') === 'step').map((li) => li.textContent)).toEqual(['2Plan']);
    // They are labels, not links.
    expect(within(list).queryByRole('link')).toBeNull();
  });

  it('noAxeViolations', async () => {
    const { container } = render(<StepsBar current="describe" />);
    await expectNoA11yViolations(container);
  });
});
