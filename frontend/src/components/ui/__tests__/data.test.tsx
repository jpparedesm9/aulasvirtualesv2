import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Avatar, AvatarGroup, Badge, ProgressBar, QuotaBar, Stat } from '@/components/ui';

describe('Badge', () => {
  it('exposes tone and renders dot', async () => {
    const { container } = render(<Badge tone="success" dot>Completado</Badge>);
    expect(screen.getByText('Completado').closest('[data-tone="success"]')).not.toBeNull();
    expect(container.querySelector('[data-slot="dot"]')).not.toBeNull();
    await expectNoA11yViolations(container);
  });
});

describe('Avatar', () => {
  it('shows initials', () => {
    render(<Avatar name="Sofía Martín" />);
    expect(screen.getByText('SM')).toBeInTheDocument();
  });
  it('same seed → same hue', () => {
    const { container: a } = render(<Avatar name="A" seed="u-1" />);
    const { container: b } = render(<Avatar name="B" seed="u-1" />);
    expect(a.firstElementChild?.getAttribute('data-hue')).toBe(b.firstElementChild?.getAttribute('data-hue'));
  });
  it('different seeds give different hues for at least one of three', () => {
    const hues = ['seed-a', 'seed-b', 'seed-c'].map((seed) => {
      const { container, unmount } = render(<Avatar name="X" seed={seed} />);
      const h = container.firstElementChild?.getAttribute('data-hue');
      unmount();
      return h;
    });
    expect(new Set(hues).size).toBeGreaterThan(1);
  });
  it('group collapses extras', () => {
    render(<AvatarGroup max={2} items={[{ name: 'A B' }, { name: 'C D' }, { name: 'E F' }]} />);
    expect(screen.getByText('+1')).toBeInTheDocument();
  });
});

describe('ProgressBar', () => {
  it('is a labelled progressbar clamped to 0..100', async () => {
    const { container } = render(<ProgressBar value={140} label="Progreso del curso" showValue />);
    expect(screen.getByRole('progressbar', { name: 'Progreso del curso' })).toHaveAttribute('aria-valuenow', '100');
    expect(screen.getByText('100%')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });
});

describe('Stat', () => {
  it('renders numeral with serif utility and delta trend', () => {
    render(<Stat label="XP hoy" value="240" delta="+18%" trend="up" />);
    expect(screen.getByText('240')).toHaveClass('ds-numeral');
    expect(screen.getByText('+18%').closest('[data-trend="up"]')).not.toBeNull();
  });
});

describe('QuotaBar', () => {
  it('con max=0 mantiene aria-valuenow numérico y no tiene violaciones', async () => {
    const { container } = render(<QuotaBar value={0} max={0} label="Sin cuota asignada" valueText="0 GB de 0 GB" statusText="Sin cuota" />);
    const meter = screen.getByRole('meter');
    expect(meter).toHaveAttribute('aria-valuenow', '0');
    expect(meter).toHaveAttribute('aria-valuemax', '1');
    expect(meter).toHaveAttribute('aria-valuetext', '0 GB de 0 GB');
    await expectNoA11yViolations(container);
  });
});
