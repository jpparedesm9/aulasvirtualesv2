import { beforeEach, describe, expect, it, vi } from 'vitest';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';

const push = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn() }), usePathname: () => '/', useSearchParams: () => new URLSearchParams() }));
const apiFetch = vi.fn();
vi.mock('@/lib/api/client', () => ({ apiFetch: (...args: unknown[]) => apiFetch(...args) }));

import { HeroStudio } from './hero-studio';
import { QuickStart } from './quick-start';

const cover = { src: '/landing/hero.webp', width: 752, height: 1152 };
const intro = <h1>Titular</h1>;

describe('HeroStudio', () => {
  beforeEach(() => { push.mockReset(); apiFetch.mockReset(); apiFetch.mockResolvedValue({ available: true }); });

  it('builds the sample campus from the typed name and shows the real address', async () => {
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled cover={cover} intro={intro} note="Nota" />);
    const preview = screen.getByRole('group', { name: 'Vista previa de tu campus' });
    expect(within(preview).getAllByText('Tu institución').length).toBeGreaterThan(0);
    await userEvent.type(screen.getByLabelText('Nombre de tu institución'), 'Colegio San Martín');
    expect(within(preview).getAllByText('Colegio San Martín').length).toBeGreaterThan(0);
    expect(within(preview).getByText('colegio-san-martin.aulasvirtuales.cloud')).toBeInTheDocument();
    expect(await screen.findByText('Disponible. Será la dirección de tu aula.')).toBeInTheDocument();
    expect(apiFetch).toHaveBeenCalledWith('public/slugs/colegio-san-martin/availability', expect.objectContaining({ retry: false }));
  });

  it('the brand color picker changes the preview brand', async () => {
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled={false} cover={null} intro={intro} note="Nota" />);
    const preview = screen.getByRole('group', { name: 'Vista previa de tu campus' });
    // el verde de la marca de plataforma es el color con que arranca la demostración
    expect(preview.closest('[data-brand]')).toHaveAttribute('data-brand', 'leaf');
    // dos selectores (móvil bajo `lg` y el del campus completo); jsdom no aplica las clases responsive, así que hay uno de cada
    const [compact] = screen.getAllByRole('radio', { name: 'Índigo' });
    await userEvent.click(compact!);
    expect(preview.closest('[data-brand]')).toHaveAttribute('data-brand', 'iris');
    const [, full] = screen.getAllByRole('radio', { name: 'Coral' });
    await userEvent.click(full!);
    expect(preview.closest('[data-brand]')).toHaveAttribute('data-brand', 'coral');
    expect(screen.queryByLabelText('Mostrar mi institución en el directorio público')).toBeNull();
  });

  it('submits to the register wizard with the name, the slug and the directory choice', async () => {
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled cover={cover} intro={intro} note="Nota" />);
    await userEvent.type(screen.getByLabelText('Nombre de tu institución'), 'Colegio San Martín');
    await screen.findByText('Disponible. Será la dirección de tu aula.');
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi aula' }));
    expect(push).toHaveBeenCalledWith('/register?name=Colegio+San+Mart%C3%ADn&slug=colegio-san-martin&listed=1');
  });

  it('does not submit while the address is taken', async () => {
    apiFetch.mockResolvedValue({ available: false });
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled={false} cover={cover} intro={intro} note="Nota" />);
    await userEvent.type(screen.getByLabelText('Nombre de tu institución'), 'Colegio San Martín');
    expect(await screen.findByText(/Ya está en uso/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi aula' }));
    expect(push).not.toHaveBeenCalled();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled cover={cover} intro={intro} note="Nota" />);
    await expectNoA11yViolations(container);
  });
});

describe('QuickStart', () => {
  beforeEach(() => { push.mockReset(); apiFetch.mockReset(); apiFetch.mockResolvedValue({ available: true }); });

  it('uses the same contract as the hero launcher', async () => {
    render(<QuickStart baseDomain="aulasvirtuales.cloud" directoryEnabled={false} />);
    await userEvent.type(screen.getByLabelText('Nombre de tu institución'), 'Academia Norte');
    expect(screen.getByText('academia-norte.aulasvirtuales.cloud')).toBeInTheDocument();
    await screen.findByText('Disponible. Será la dirección de tu aula.');
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi aula' }));
    expect(push).toHaveBeenCalledWith('/register?name=Academia+Norte&slug=academia-norte');
  });
});
