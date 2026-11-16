import { useState } from 'react';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { deadline, event } from './fixtures';
import { MonthView, type MonthViewProps } from './month-view';

const NOW = Date.parse('2026-11-03T15:00:00Z');

/** Cinco clases el 3 de noviembre (10:00 a 14:00 en Guayaquil). */
const fiveOnTheThird = () => Array.from({ length: 5 }, (_, i) => event({ id: `e${i + 1}`, title: `Clase ${i + 1}`, startsAt: `2026-11-03T${15 + i}:00:00Z`, endsAt: `2026-11-03T${16 + i}:00:00Z` }));

const props = (over: Partial<MonthViewProps> = {}): MonthViewProps => ({
  month: '2026-11', onMonthChange: vi.fn(), today: '2026-11-03', timezone: 'America/Guayaquil', events: [], deadlines: [], loading: false, now: NOW,
  showCourseName: false, onOpenEvent: vi.fn(), ...over,
});

/** El mes lo guarda el padre: aquí, un estado real para ver el efecto de cambiar de mes. */
function Harness({ initial = '2026-11', ...rest }: Partial<MonthViewProps> & { initial?: string }) {
  const [month, setMonth] = useState(initial);
  const base = props(rest);
  return <MonthView {...base} month={month} onMonthChange={(m) => { setMonth(m); rest.onMonthChange?.(m); }} />;
}

const cell = (name: RegExp | string) => screen.getByRole('gridcell', { name });

describe('MonthView', () => {
  it('shows the month title, the week days starting on Monday and a cell per day', () => {
    render(<MonthView {...props()} />);
    expect(screen.getByRole('heading', { name: 'noviembre de 2026' })).toBeInTheDocument();
    const headers = screen.getAllByRole('columnheader').map((h) => h.textContent);
    expect(headers).toEqual(['lun', 'mar', 'mié', 'jue', 'vie', 'sáb', 'dom']);
    // Noviembre de 2026 empieza en domingo y acaba en lunes: la primera fila arranca el lunes 26 de octubre y son 6 semanas.
    expect(screen.getAllByRole('gridcell')).toHaveLength(42);
    expect(screen.getAllByRole('row')).toHaveLength(7);
    expect(cell(/^lunes, 26 de octubre/)).toBeInTheDocument();
    expect(cell(/^lunes, 30 de noviembre/)).toBeInTheDocument();
  });

  it('shows 3 entries of a day with five events and a "+2 más" button', () => {
    render(<MonthView {...props({ events: fiveOnTheThird() })} />);
    const day = within(cell(/^martes, 3 de noviembre/));
    expect(day.getAllByRole('button', { name: /^\d\d:\d\d Clase/ })).toHaveLength(3);
    expect(day.getByRole('button', { name: '+2 más' })).toBeInTheDocument();
  });

  it('names every cell with its day and number of events, and marks today', () => {
    render(<MonthView {...props({ events: [...fiveOnTheThird(), event({ id: 'x', title: 'Taller', startsAt: '2026-11-04T15:00:00Z' })], deadlines: [deadline({ at: '2026-11-04T20:00:00Z' })] })} />);
    expect(cell('martes, 3 de noviembre, 5 eventos')).toHaveAttribute('aria-current', 'date');
    // Un evento y una entrega: las entregas también cuentan.
    expect(cell('miércoles, 4 de noviembre, 2 eventos')).not.toHaveAttribute('aria-current');
    expect(cell('lunes, 2 de noviembre, sin eventos')).toBeInTheDocument();
    expect(screen.getAllByRole('gridcell').filter((c) => c.getAttribute('aria-current') === 'date')).toHaveLength(1);
  });

  it('says "1 evento" in the singular', () => {
    render(<MonthView {...props({ events: [event({ startsAt: '2026-11-10T15:00:00Z' })] })} />);
    expect(cell('martes, 10 de noviembre, 1 evento')).toBeInTheDocument();
  });

  it('shows a deadline as text with the "Entrega" mark, not as a button', () => {
    render(<MonthView {...props({ deadlines: [deadline({ at: '2026-11-04T20:00:00Z' })] })} />);
    const day = within(cell(/^miércoles, 4 de noviembre/));
    expect(day.getByText('Entrega')).toBeInTheDocument();
    expect(day.getByText(/Práctica 3/)).toBeInTheDocument();
    expect(day.queryByRole('button')).toBeNull();
  });

  it('marks the close of a quiz or a SCORM package as "Cierre", not "Entrega"', () => {
    render(<MonthView {...props({ deadlines: [
      deadline({ kind: 'QUIZ', itemId: 'z1', title: 'Prueba 1', at: '2026-11-04T20:00:00Z' }),
      deadline({ kind: 'SCORM', itemId: 's1', title: 'Paquete 1', at: '2026-11-04T21:00:00Z' }),
    ] })} />);
    const day = within(cell(/^miércoles, 4 de noviembre/));
    expect(day.getAllByText('Cierre')).toHaveLength(2);
    expect(day.queryByText('Entrega')).toBeNull();
  });

  it('opens the event when its entry is clicked, without selecting the day', async () => {
    const onOpenEvent = vi.fn();
    render(<MonthView {...props({ events: [event()], onOpenEvent })} />);
    await userEvent.click(screen.getByRole('button', { name: /Clase en vivo/ }));
    expect(onOpenEvent).toHaveBeenCalledTimes(1);
    expect(onOpenEvent).toHaveBeenCalledWith('e1');
    expect(screen.queryByRole('region')).toBeNull();
  });

  it('selecting a day lists its heading and cards below the grid', async () => {
    render(<MonthView {...props({ events: [event({ title: 'Clase en vivo' })], deadlines: [deadline({ at: '2026-11-03T20:00:00Z' })] })} />);
    await userEvent.click(cell(/^martes, 3 de noviembre/));
    const list = screen.getByRole('region', { name: 'martes, 3 de noviembre' });
    expect(within(list).getAllByRole('article')).toHaveLength(2);
    expect(within(list).getByRole('button', { name: 'Clase en vivo' })).toBeInTheDocument();
    expect(within(list).getByRole('heading', { name: 'Práctica 3' })).toBeInTheDocument();
    expect(cell(/^martes, 3 de noviembre/)).toHaveAttribute('aria-selected', 'true');
  });

  it('selecting a day without events says so', async () => {
    render(<MonthView {...props()} />);
    await userEvent.click(cell(/^viernes, 6 de noviembre/));
    const list = screen.getByRole('region', { name: 'viernes, 6 de noviembre' });
    expect(within(list).getByText('Sin eventos este día')).toBeInTheDocument();
    expect(within(list).queryByRole('article')).toBeNull();
  });

  it('lists nothing below the grid until a day is selected', () => {
    render(<MonthView {...props({ events: [event()] })} />);
    expect(screen.queryByRole('region')).toBeNull();
    expect(screen.queryByText('Sin eventos este día')).toBeNull();
  });

  it('"+N más" selects the day', async () => {
    render(<MonthView {...props({ events: fiveOnTheThird() })} />);
    await userEvent.click(screen.getByRole('button', { name: '+2 más' }));
    const list = screen.getByRole('region', { name: 'martes, 3 de noviembre' });
    expect(within(list).getAllByRole('article')).toHaveLength(5);
  });

  it('Enter on the focused cell selects the day', async () => {
    render(<MonthView {...props()} />);
    cell(/^martes, 3 de noviembre/).focus();
    await userEvent.keyboard('{Enter}');
    expect(screen.getByRole('region', { name: 'martes, 3 de noviembre' })).toBeInTheDocument();
  });

  it('places an event in the user zone, not in the browser one (Tokyo 00:30 is the 3rd)', () => {
    render(<MonthView {...props({ timezone: 'Asia/Tokyo', today: '2026-11-03', events: [event({ title: 'Madrugada', startsAt: '2026-11-02T15:30:00Z', endsAt: '2026-11-02T16:30:00Z' })] })} />);
    const third = within(cell(/^martes, 3 de noviembre/));
    expect(third.getByRole('button', { name: '00:30 Madrugada' })).toBeInTheDocument();
    expect(within(cell(/^lunes, 2 de noviembre/)).queryByRole('button')).toBeNull();
  });

  it('only the focused day is in the tab order (today at first)', () => {
    render(<MonthView {...props()} />);
    const stops = screen.getAllByRole('gridcell').filter((c) => c.tabIndex === 0);
    expect(stops).toHaveLength(1);
    expect(stops[0]).toBe(cell(/^martes, 3 de noviembre/));
  });

  it('Tab goes from the focused cell to its own buttons; the buttons of other cells are out of the tab order', async () => {
    render(<MonthView {...props({ events: [...fiveOnTheThird(), event({ id: 'x', title: 'Taller', startsAt: '2026-11-04T15:00:00Z' })] })} />);
    const other = within(cell(/^miércoles, 4 de noviembre/)).getByRole('button', { name: /Taller/ });
    expect(other.tabIndex).toBe(-1);
    cell(/^martes, 3 de noviembre/).focus();
    await userEvent.tab();
    expect(screen.getByRole('button', { name: '10:00 Clase 1' })).toHaveFocus();
    await userEvent.tab();
    await userEvent.tab();
    await userEvent.tab();
    expect(screen.getByRole('button', { name: '+2 más' })).toHaveFocus();
    // Todo el resto de botones de la cuadrícula está fuera del orden de tabulación.
    const stops = within(screen.getByRole('grid')).getAllByRole('button').filter((b) => b.tabIndex === 0);
    expect(stops).toHaveLength(4);
  });

  it('arrow keys move the focus between days', async () => {
    render(<MonthView {...props()} />);
    cell(/^martes, 3 de noviembre/).focus();
    await userEvent.keyboard('{ArrowRight}');
    expect(cell(/^miércoles, 4 de noviembre/)).toHaveFocus();
    expect(cell(/^miércoles, 4 de noviembre/).tabIndex).toBe(0);
    expect(cell(/^martes, 3 de noviembre/).tabIndex).toBe(-1);
    await userEvent.keyboard('{ArrowDown}');
    expect(cell(/^miércoles, 11 de noviembre/)).toHaveFocus();
  });

  it('clicking a dimmed day outside the month makes it the roving day (tabIndex 0) instead of leaving a focused cell at -1', async () => {
    render(<MonthView {...props()} />);
    const outside = cell(/^lunes, 26 de octubre/);
    await userEvent.click(outside);
    expect(outside).toHaveFocus();
    expect(outside.tabIndex).toBe(0);
    expect(cell(/^martes, 3 de noviembre/).tabIndex).toBe(-1);
    expect(screen.getAllByRole('gridcell').filter((c) => c.tabIndex === 0)).toHaveLength(1);
  });

  it('ArrowRight on November 30 asks for December and keeps the focus on the day', async () => {
    const onMonthChange = vi.fn();
    render(<Harness onMonthChange={onMonthChange} />);
    await userEvent.click(cell(/^lunes, 30 de noviembre/));
    await userEvent.keyboard('{ArrowRight}');
    expect(onMonthChange).toHaveBeenCalledWith('2026-12');
    expect(screen.getByRole('heading', { name: 'diciembre de 2026' })).toBeInTheDocument();
    expect(cell(/^martes, 1 de diciembre/)).toHaveFocus();
    // Al cambiar de mes se quita la selección.
    expect(screen.queryByRole('region')).toBeNull();
  });

  it('the arrows change the month and drop the selection', async () => {
    const onMonthChange = vi.fn();
    render(<Harness onMonthChange={onMonthChange} />);
    await userEvent.click(cell(/^martes, 3 de noviembre/));
    expect(screen.getByRole('region')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Mes siguiente' }));
    expect(onMonthChange).toHaveBeenLastCalledWith('2026-12');
    expect(screen.queryByRole('region')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Mes anterior' }));
    await userEvent.click(screen.getByRole('button', { name: 'Mes anterior' }));
    expect(onMonthChange).toHaveBeenLastCalledWith('2026-10');
    expect(screen.getByRole('heading', { name: 'octubre de 2026' })).toBeInTheDocument();
  });

  it('"Hoy" goes back to the month of today and selects it', async () => {
    const onMonthChange = vi.fn();
    render(<Harness initial="2027-02" onMonthChange={onMonthChange} />);
    expect(screen.getByRole('heading', { name: 'febrero de 2027' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Hoy' }));
    expect(onMonthChange).toHaveBeenCalledWith('2026-11');
    expect(screen.getByRole('heading', { name: 'noviembre de 2026' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'martes, 3 de noviembre' })).toBeInTheDocument();
    expect(cell(/^martes, 3 de noviembre/)).toHaveAttribute('aria-selected', 'true');
  });

  it('"Hoy" in the month of today does not ask for a month change but selects the day', async () => {
    const onMonthChange = vi.fn();
    render(<Harness onMonthChange={onMonthChange} />);
    await userEvent.click(screen.getByRole('button', { name: 'Hoy' }));
    expect(onMonthChange).not.toHaveBeenCalled();
    expect(screen.getByRole('region', { name: 'martes, 3 de noviembre' })).toBeInTheDocument();
  });

  it('while loading, shows a skeleton instead of the grid and keeps the header', () => {
    render(<MonthView {...props({ loading: true, events: [event()] })} />);
    expect(screen.queryByRole('grid')).toBeNull();
    expect(screen.getByRole('heading', { name: 'noviembre de 2026' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Mes siguiente' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Clase en vivo/ })).toBeNull();
  });
});
