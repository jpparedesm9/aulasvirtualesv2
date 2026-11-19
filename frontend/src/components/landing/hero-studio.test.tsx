import { beforeEach, describe, expect, it, vi } from 'vitest';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';

const push = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn() }), usePathname: () => '/', useSearchParams: () => new URLSearchParams() }));
const apiFetch = vi.fn();
vi.mock('@/lib/api/client', () => ({ apiFetch: (...args: unknown[]) => apiFetch(...args) }));

import { HeroStudio } from './hero-studio';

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
    expect(await screen.findByText('Disponible. Será la dirección de tu campus.')).toBeInTheDocument();
    // la dirección también se muestra en el formulario, con su estado en una región de estado
    expect(screen.getByRole('status')).toHaveTextContent('https://colegio-san-martin.aulasvirtuales.cloud');
    expect(apiFetch).toHaveBeenCalledWith('public/slugs/colegio-san-martin/availability', expect.objectContaining({ retry: false }));
  });

  it('the field is labelled and described by its hint and the address status', () => {
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled={false} cover={null} intro={intro} note="Nota" />);
    const field = screen.getByLabelText('Nombre de tu institución');
    expect(field).toHaveAccessibleDescription(/Con este nombre armamos la dirección de tu campus\./);
  });

  it('the brand color picker changes the preview brand with the mouse and with the arrow keys', async () => {
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled={false} cover={null} intro={intro} note="Nota" />);
    const preview = screen.getByRole('group', { name: 'Vista previa de tu campus' });
    // el verde de la marca de plataforma es el color con que arranca la demostración
    expect(preview.closest('[data-brand]')).toHaveAttribute('data-brand', 'leaf');
    // un solo selector (en móvil y en escritorio), con una sola parada de tabulador
    expect(screen.getAllByRole('radio')).toHaveLength(4);
    await userEvent.click(screen.getByRole('radio', { name: 'Índigo' }));
    expect(preview.closest('[data-brand]')).toHaveAttribute('data-brand', 'iris');
    await userEvent.keyboard('{ArrowRight}');
    expect(preview.closest('[data-brand]')).toHaveAttribute('data-brand', 'coral');
    expect(screen.getByRole('radio', { name: 'Coral' })).toHaveFocus();
    await userEvent.keyboard('{Home}');
    expect(preview.closest('[data-brand]')).toHaveAttribute('data-brand', 'leaf');
    expect(screen.queryByLabelText('Mostrar mi institución en el directorio público')).toBeNull();
  });

  it('submits to the register wizard with the name, the slug and the directory choice', async () => {
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled cover={cover} intro={intro} note="Nota" />);
    await userEvent.type(screen.getByLabelText('Nombre de tu institución'), 'Colegio San Martín');
    await screen.findByText('Disponible. Será la dirección de tu campus.');
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi campus gratis' }));
    expect(push).toHaveBeenCalledWith('/register?name=Colegio+San+Mart%C3%ADn&slug=colegio-san-martin&listed=1');
    // mientras se abre el registro el botón lo dice y no se puede enviar dos veces
    expect(screen.getByRole('button', { name: 'Abriendo el registro…' })).toBeDisabled();
  });

  it('does not submit while the address is taken', async () => {
    apiFetch.mockResolvedValue({ available: false });
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled={false} cover={cover} intro={intro} note="Nota" />);
    await userEvent.type(screen.getByLabelText('Nombre de tu institución'), 'Colegio San Martín');
    expect(await screen.findByText(/Ya está en uso/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi campus gratis' }));
    expect(push).not.toHaveBeenCalled();
    expect(screen.getByRole('alert')).toHaveTextContent('Corrige la dirección para continuar.');
    expect(screen.getByLabelText('Nombre de tu institución')).toHaveFocus();
  });

  it('asks for a valid address when submitted empty', async () => {
    render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled={false} cover={null} intro={intro} note="Nota" />);
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi campus gratis' }));
    expect(push).not.toHaveBeenCalled();
    expect(screen.getByRole('alert')).toBeInTheDocument();
    expect(screen.getByLabelText('Nombre de tu institución')).toBeInvalid();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<HeroStudio baseDomain="aulasvirtuales.cloud" directoryEnabled cover={cover} intro={intro} note="Nota" />);
    await expectNoA11yViolations(container);
  });
});
