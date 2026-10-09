import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { SiteBlock } from '@/lib/site/types';
import { Harness } from './test-harness';

const hero = (title: Record<string, string>): SiteBlock => ({ id: 'h', type: 'hero', props: { title, subtitle: { es: 'Sub', en: 'Sub' } } });

describe('LocaleTabs', () => {
  it('renders one tab per tenant locale with its native name, es selected', () => {
    render(<Harness block={hero({ es: 'A', en: 'B' })} />);
    expect(screen.getByRole('tab', { name: /Español/ })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('tab', { name: /English/ })).toHaveAttribute('aria-selected', 'false');
  });

  it('switches the active locale', async () => {
    render(<Harness block={hero({ es: 'A', en: 'B' })} />);
    await userEvent.click(screen.getByRole('tab', { name: /English/ }));
    expect(screen.getByRole('tab', { name: /English/ })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('textbox', { name: /^Título \(English\)/ })).toHaveValue('B');
  });

  it('marks a non-default locale with an empty field as using the default language', () => {
    render(<Harness block={hero({ es: 'A' })} />);
    expect(screen.getByRole('tab', { name: /English.*usa el idioma por defecto/ })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Español' })).toBeInTheDocument();
  });

  it('marks the default locale as an error when a required field is empty', () => {
    render(<Harness block={hero({ es: '', en: 'B' })} />);
    expect(screen.getByRole('tab', { name: /Español.*falta texto obligatorio/ })).toBeInTheDocument();
  });

  it('shows no marker when every localized field is filled in every locale', () => {
    render(<Harness block={hero({ es: 'A', en: 'B' })} />);
    expect(screen.getByRole('tab', { name: 'English' })).toBeInTheDocument();
  });

  it('ignores absent optional fields', () => {
    render(<Harness block={{ id: 'l', type: 'loginCard', props: {} }} />);
    expect(screen.getByRole('tab', { name: 'English' })).toBeInTheDocument();
  });

  it('hides the tabs when the tenant has a single locale', () => {
    render(<Harness block={hero({ es: 'A' })} locales={['es']} />);
    expect(screen.queryByRole('tablist')).toBeNull();
    expect(screen.getByRole('textbox', { name: /^Título/ })).toHaveValue('A');
  });
});
