import { renderWithProviders as render, screen } from '@/test/render';
import { CollapsibleSection, CourseCard } from '@/components/ui';

describe('CollapsibleSection wrapTitle', () => {
  it('truncates and has fixed height by default', () => {
    render(<CollapsibleSection title="Largo">x</CollapsibleSection>);
    const b = screen.getByRole('button', { name: 'Largo' });
    expect(b.className).toContain('h-control');
    expect(screen.getByText('Largo').className).toContain('truncate');
  });
  it('wraps the title and does not fix the height with wrapTitle', () => {
    render(<CollapsibleSection title="Largo" wrapTitle>x</CollapsibleSection>);
    const b = screen.getByRole('button', { name: 'Largo' });
    expect(b.className).not.toMatch(/(^|\s)h-control/);
    expect(b.className).toContain('min-h-control');
    expect(screen.getByText('Largo').className).not.toContain('truncate');
  });
});

describe('CourseCard meta', () => {
  it('renders no empty paragraph when meta is omitted', () => {
    const { container } = render(<CourseCard title="T" tag="x" cover="iris" />);
    expect(container.querySelector('p')).toBeNull();
  });
});
