import { ProviderButtons, SsoErrorAlert } from './provider-buttons';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';

describe('ProviderButtons', () => {
  it('sin proveedores no pinta nada (ni separador)', () => {
    const { container } = render(<ProviderButtons methods={['local']} next="/" />);
    expect(container).toBeEmptyDOMElement();
    expect(screen.queryByText('o')).not.toBeInTheDocument();
  });

  it('pinta un enlace por proveedor, en el orden recibido, con href exacto y nombre accesible', () => {
    render(<ProviderButtons methods={['local', 'microsoft', 'google']} next="/cursos/1?a=b" />);
    const links = screen.getAllByRole('link');
    expect(links.map((l) => l.textContent)).toEqual(['Entrar con Microsoft', 'Entrar con Google']);
    expect(screen.getByRole('link', { name: 'Entrar con Google' })).toHaveAttribute('href', '/bff/sso/start/google?next=%2Fcursos%2F1%3Fa%3Db');
    expect(screen.getByRole('link', { name: 'Entrar con Microsoft' })).toHaveAttribute('href', '/bff/sso/start/microsoft?next=%2Fcursos%2F1%3Fa%3Db');
    expect(screen.getByText('o')).toBeInTheDocument();
  });

  it('un next inseguro se sanea a la raíz', () => {
    render(<ProviderButtons methods={['google']} next="//evil.example" />);
    expect(screen.getByRole('link', { name: 'Entrar con Google' })).toHaveAttribute('href', '/bff/sso/start/google?next=%2F');
  });

  it('ignora métodos desconocidos', () => {
    render(<ProviderButtons methods={['github', 'google']} next="/" />);
    expect(screen.getAllByRole('link')).toHaveLength(1);
  });

  it('no tiene violaciones de accesibilidad', async () => {
    const { container } = render(<ProviderButtons methods={['google', 'microsoft']} next="/" />);
    await expectNoA11yViolations(container);
  });
});

describe('SsoErrorAlert', () => {
  const cases: [string, string][] = [
    ['not_registered', 'Tu cuenta no está registrada en Instituto Demo. Pide a tu institución que te dé de alta.'],
    ['suspended', 'Tu cuenta está suspendida.'],
    ['pending', 'Completa primero tu inscripción desde el correo que te enviamos.'],
    ['no_seats', 'Instituto Demo no tiene cupos libres para cuentas nuevas.'],
    ['linked_elsewhere', 'Esta cuenta ya está vinculada a otra cuenta. Pide a tu institución que revise el vínculo.'],
    ['domain_not_allowed', 'Instituto Demo solo permite entrar con cuentas de su organización.'],
    ['cancelled', 'Cancelaste el ingreso o tu organización aún no aprobó Aulas Virtuales. Si tu organización lo bloquea, pide a tu área de informática que lo apruebe.'],
    ['not_enabled', 'Este método de ingreso no está disponible.'],
    ['failed', 'No pudimos completar el ingreso. Inténtalo otra vez o entra con tu contraseña.'],
  ];

  it.each(cases)('%s muestra su texto en un role=alert', (code, text) => {
    render(<SsoErrorAlert code={code} institution="Instituto Demo" />);
    expect(screen.getByRole('alert')).toHaveTextContent(text);
  });

  it('un código desconocido muestra el texto de failed', () => {
    render(<SsoErrorAlert code="inventado" institution="Instituto Demo" />);
    expect(screen.getByRole('alert')).toHaveTextContent('No pudimos completar el ingreso.');
  });

  it('sin código no pinta nada', () => {
    const { container } = render(<SsoErrorAlert code={undefined} institution="Instituto Demo" />);
    expect(container).toBeEmptyDOMElement();
  });

  it('no tiene violaciones de accesibilidad', async () => {
    const { container } = render(<SsoErrorAlert code="cancelled" institution="Instituto Demo" />);
    await expectNoA11yViolations(container);
  });
});
