import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { UserMenu } from './user-menu';

const user = { name: 'Ana Pérez', email: 'ana@x.test' };
const open = () => userEvent.click(screen.getByRole('button', { name: /Ana Pérez/ }));

describe('UserMenu', () => {
  it('en el shell de la institución ofrece «Mis certificados» junto al perfil', async () => {
    render(<UserMenu user={user} />);
    await open();
    expect(screen.getByRole('menuitem', { name: 'Mi perfil' })).toHaveAttribute('href', '/profile');
    expect(screen.getByRole('menuitem', { name: 'Mis certificados' })).toHaveAttribute('href', '/profile/certificates');
  });
  it('ofrece «Mis notas» (todos los cursos en los que es estudiante) junto al perfil', async () => {
    render(<UserMenu user={user} />);
    await open();
    expect(screen.getByRole('menuitem', { name: 'Mis notas' })).toHaveAttribute('href', '/profile/grades');
  });
  it('en el shell de la plataforma (sin perfil) no lo ofrece', async () => {
    render(<UserMenu user={user} profileHref={null} />);
    await open();
    expect(screen.queryByRole('menuitem', { name: 'Mis certificados' })).not.toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: 'Mis notas' })).not.toBeInTheDocument();
    expect(screen.getByRole('menuitem', { name: 'Cerrar sesión' })).toBeInTheDocument();
  });
});
