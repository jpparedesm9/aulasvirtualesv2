import type { EventView } from '@/lib/calendar/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { event } from '../../calendar/fixtures';
import { item } from '../fixtures';
import { LiveBlock } from './live-block';

// El diálogo real (lazy, con su formulario) se prueba en `event-dialog.test.tsx`: aquí basta ver con qué se abre.
vi.mock('../../calendar/lazy', () => ({
  LazyEventDialog: (p: { courseId: string | null; initialSection?: string; defaultTimezone: string; onClose(): void }) => (
    <div role="dialog" aria-label="Nuevo evento">
      {`${p.courseId}|${p.initialSection}|${p.defaultTimezone}`}
      <button type="button" onClick={p.onClose}>Cerrar</button>
    </div>
  ),
}));

const unit = { id: 's2', title: 'Funciones lineales', position: 1 };
/** 14:50Z: diez minutos antes de la «Clase en vivo» de las 15:00Z (10:00 en Guayaquil), dentro de la ventana de «Unirse». */
const NOW = Date.parse('2026-11-03T14:50:00Z');
const recordings = [item('v1', 's2', 'LIVE', { kind: 'VIDEO', title: 'Grabación 1', link: null }), item('v2', 's2', 'LIVE', { kind: 'VIDEO', title: 'Grabación 2', link: null })];

const block = (events: EventView[], over: Partial<Parameters<typeof LiveBlock>[0]> = {}) =>
  render(<LiveBlock courseId="c1" sectionId="s2" events={events} recordings={[]} now={NOW} timezone="America/Guayaquil" canEdit={false} meetingsEnabled={false} preview={false} {...over} />);

describe('LiveBlock', () => {
  it('shows the next class of the unit in the user zone, with «Unirse» inside the window', () => {
    block([
      event({ id: 'other', title: 'Otra unidad', startsAt: '2026-11-03T15:00:00Z', section: { id: 's1', title: 'Sección 1', position: 0 } }),
      event({ id: 'past', title: 'Ya terminó', startsAt: '2026-11-02T15:00:00Z', endsAt: '2026-11-02T16:00:00Z', section: unit }),
      event({ id: 'later', title: 'Repaso', startsAt: '2026-11-05T15:00:00Z', endsAt: '2026-11-05T16:00:00Z', section: unit }),
      event({ section: unit }),
    ]);
    const region = screen.getByRole('region', { name: 'Clases síncronas' });
    expect(within(region).getByRole('heading', { level: 3, name: 'Clase en vivo' })).toBeInTheDocument();
    expect(within(region).getByText(/^martes, 3 de noviembre · 10:00/)).toBeInTheDocument();
    expect(within(region).getByRole('link', { name: 'Unirse' })).toHaveAttribute('href', 'https://zoom.us/j/1');
    // Las siguientes, debajo; ni la de otra unidad ni la ya terminada.
    expect(within(region).getByText(/Repaso/)).toBeInTheDocument();
    expect(within(region).queryByText(/Otra unidad/)).toBeNull();
    expect(within(region).queryByText(/Ya terminó/)).toBeNull();
    expect(within(region).getByRole('link', { name: 'Ver en el calendario' })).toHaveAttribute('href', '/courses/c1?tab=calendar');
  });

  it('shows at most three classes after the next one', () => {
    const days = ['04', '05', '06', '07', '08'];
    block([event({ section: unit }), ...days.map((d) => event({ id: `e${d}`, title: `Clase ${d}`, startsAt: `2026-11-${d}T15:00:00Z`, endsAt: `2026-11-${d}T16:00:00Z`, section: unit }))]);
    expect(screen.getByText(/Clase 04/)).toBeInTheDocument();
    expect(screen.getByText(/Clase 06/)).toBeInTheDocument();
    expect(screen.queryByText(/Clase 07/)).toBeNull();
  });

  it('does not offer «Unirse» outside the window', () => {
    block([event({ section: unit })], { now: Date.parse('2026-11-03T12:00:00Z') });
    expect(screen.queryByRole('link', { name: 'Unirse' })).toBeNull();
  });

  it('shows the address of an in-person class', () => {
    block([event({ section: unit, locationKind: 'IN_PERSON', locationUrl: null, locationAddress: 'Aula 204' })]);
    expect(screen.getByText('Aula 204')).toBeInTheDocument();
  });

  it('lists «Grabaciones (2)», each opening the classroom on it', () => {
    block([], { recordings, preview: true });
    expect(screen.getByRole('heading', { level: 3, name: 'Grabaciones (2)' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Grabación 1' })).toHaveAttribute('href', '/courses/c1/learn?item=v1&preview=1');
    expect(screen.queryByText('No hay clases programadas')).toBeNull();
  });

  it('says there are no classes when there are neither events nor recordings', () => {
    block([]);
    expect(screen.getByText('No hay clases programadas')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Nueva clase' })).toBeNull();
  });

  it('«Nueva clase» opens the event dialog with the unit preselected', async () => {
    block([], { canEdit: true });
    await userEvent.click(screen.getByRole('button', { name: 'Nueva clase' }));
    expect(screen.getByRole('dialog', { name: 'Nuevo evento' })).toHaveTextContent('c1|s2|America/Guayaquil');
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar' }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('has no axe violations', async () => {
    const { container } = block([event({ section: unit })], { recordings, canEdit: true });
    await expectNoA11yViolations(container);
  });
});
