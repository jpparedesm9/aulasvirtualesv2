import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import type { PublicMembership } from '@/lib/membership/types';
import type { MembershipBlock as MembershipBlockType } from '@/lib/site/types';
import { MembershipBlock } from './membership';

const ctx = { locale: 'es', defaultLocale: 'es', assets: {} };
const block = (title?: Record<string, string>): MembershipBlockType => ({ id: 'm', type: 'membership', props: title ? { title } : {} });
const offer = (over: Partial<PublicMembership> = {}): PublicMembership => ({ enabled: true, priceCents: 1500, title: 'Comunidad Pro', benefits: 'Todos los cursos\nForo', courses: [], pagoPluxEnabled: false, paypalConfigured: true, pagoPluxTaxIncluded: false, ...over });

describe('MembershipBlock', () => {
  it('shows the price, the benefits and the join button', async () => {
    const { container } = render(<main><MembershipBlock block={block()} ctx={ctx} membership={offer()} /></main>);
    expect(screen.getByRole('heading', { level: 2, name: 'Comunidad Pro' })).toBeInTheDocument();
    expect(screen.getByText(/15,00/)).toBeInTheDocument();
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Todos los cursos', 'Foro']);
    expect(screen.getByRole('link', { name: 'Unirme' })).toHaveAttribute('href', '/unirse');
    await expectNoA11yViolations(container);
  });

  it('the block title wins over the offer title and a free membership says so', () => {
    render(<MembershipBlock block={block({ es: 'Entra gratis' })} ctx={ctx} membership={offer({ priceCents: 0, benefits: null })} />);
    expect(screen.getByRole('heading', { name: 'Entra gratis' })).toBeInTheDocument();
    expect(screen.getByText('Gratis')).toBeInTheDocument();
    expect(screen.queryByRole('list')).toBeNull();
  });

  it('without data (editor preview) shows placeholders', () => {
    render(<MembershipBlock block={block()} ctx={ctx} membership={undefined} />);
    expect(screen.getByRole('heading', { name: 'Únete a nuestra comunidad' })).toBeInTheDocument();
    expect(screen.getByText('Precio de tu membresía')).toBeInTheDocument();
  });
});
