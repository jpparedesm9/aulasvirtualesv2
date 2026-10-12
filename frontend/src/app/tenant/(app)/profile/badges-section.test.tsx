import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { NextIntlClientProvider } from 'next-intl';
import es from '../../../../../messages/es.json';
import { myBadgesKey } from '@/lib/gamification/keys';
import type { BadgeDto } from '@/lib/gamification/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { BadgesSection } from './badges-section';

const items = (over: Partial<Record<string, Partial<BadgeDto>>> = {}): BadgeDto[] => [
  { code: 'FIRST_PARTICIPATION', earned: true, awardedAt: '2026-10-12T10:00:00Z', progress: null, ...over.FIRST_PARTICIPATION },
  { code: 'ON_TIME_5', earned: false, awardedAt: null, progress: { current: 3, target: 5 }, ...over.ON_TIME_5 },
  { code: 'ACCEPTED_ANSWER', earned: false, awardedAt: null, progress: null, ...over.ACCEPTED_ANSWER },
];
const ok = (list = items()) => vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ items: list }));

describe('BadgesSection', () => {
  afterEach(() => vi.restoreAllMocks());

  it('showsEarnedBadgeWithDate', async () => {
    ok();
    render(<BadgesSection />);
    const card = (await screen.findByText('Primera participación')).closest('li')!;
    expect(card).toHaveTextContent('Ganada');
    const time = card.querySelector('time')!;
    expect(time).toHaveAttribute('datetime', '2026-10-12T10:00:00Z');
    expect(time.textContent).toMatch(/12/);
    expect(screen.getByRole('heading', { name: 'Mis insignias' })).toBeInTheDocument();
  });

  it('showsLockedBadgeWithHint', async () => {
    ok();
    render(<BadgesSection />);
    const card = (await screen.findByText('Respuesta aceptada')).closest('li')!;
    expect(card).toHaveTextContent('Bloqueada');
    expect(card).toHaveTextContent('Que otra persona acepte una de tus respuestas');
    expect(card.querySelector('time')).toBeNull();
    expect(card.querySelector('[role="progressbar"]')).toBeNull();
  });

  it('onTime5ShowsProgressAsTextAndProgressbar', async () => {
    ok();
    render(<BadgesSection />);
    const card = (await screen.findByText('A tiempo')).closest('li')!;
    expect(card).toHaveTextContent('3 de 5');
    const bar = screen.getByRole('progressbar', { name: 'Progreso de A tiempo' });
    expect(bar).toHaveAttribute('aria-valuenow', '3');
    expect(bar).toHaveAttribute('aria-valuemin', '0');
    expect(bar).toHaveAttribute('aria-valuemax', '5');
  });

  it('errorDoesNotHideTheRestOfTheProfile: without data shows an Alert with retry and does not throw', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'INTERNAL' }), { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    render(<><h1>Mi perfil</h1><BadgesSection /></>);
    expect(await screen.findByText('No pudimos cargar tus insignias.')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Mi perfil' })).toBeInTheDocument();
    spy.mockResolvedValue(Response.json({ items: items() }));
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await screen.findByText('Primera participación')).toBeInTheDocument();
  });

  it('keepsDataWhenARefetchFails', async () => {
    const fetchSpy = ok();
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(<NextIntlClientProvider locale="es" messages={es} timeZone="UTC"><QueryClientProvider client={qc}><BadgesSection /></QueryClientProvider></NextIntlClientProvider>);
    expect(await screen.findByText('Primera participación')).toBeInTheDocument();
    fetchSpy.mockResolvedValue(new Response(JSON.stringify({ type: 'about:blank', title: 'x', status: 500, code: 'INTERNAL' }), { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    await qc.refetchQueries({ queryKey: myBadgesKey });
    expect(await screen.findByText(/No pudimos actualizar tus insignias/)).toBeInTheDocument();
    expect(screen.getByText('Primera participación')).toBeInTheDocument();
    expect(screen.getByText('Respuesta aceptada')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('No pudimos cargar tus insignias.')).toBeNull());
  });

  it('hasNoAxeViolations', async () => {
    ok();
    const { container } = render(<BadgesSection />);
    await screen.findByText('Primera participación');
    await expectNoA11yViolations(container);
  });
});
