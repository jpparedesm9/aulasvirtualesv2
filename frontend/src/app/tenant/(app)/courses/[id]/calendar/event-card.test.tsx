import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { DataSaverProvider } from '@/components/app/data-saver';
import { DeadlineCard } from './deadline-card';
import { EventCard } from './event-card';
import { deadline, event, platformMeeting, weeklyOccurrence } from './fixtures';

const at = (iso: string) => Date.parse(iso);
const card = (over: Parameters<typeof event>[0] = {}, now = at('2026-10-20T12:00:00Z'), more: { showCourseName?: boolean; onOpen?: (id: string) => void } = {}) =>
  render(<EventCard event={event(over)} now={now} timezone="America/Guayaquil" showCourseName={more.showCourseName ?? false} onOpen={more.onOpen ?? vi.fn()} />);

describe('EventCard', () => {
  it('shows the hour in the user zone, the duration, the place and the author', () => {
    card();
    expect(screen.getByRole('article')).toBeInTheDocument();
    expect(screen.getByText('10:00').closest('time')).toHaveAttribute('datetime', '2026-11-03T15:00:00Z');
    expect(screen.getByText('60 min')).toBeInTheDocument();
    expect(screen.getByText(/En línea/)).toBeInTheDocument();
    expect(screen.getByText('por Ana Pérez')).toBeInTheDocument();
  });

  it('the title opens the detail', async () => {
    const onOpen = vi.fn();
    card({}, undefined, { onOpen });
    await userEvent.click(screen.getByRole('button', { name: 'Clase en vivo' }));
    expect(onOpen).toHaveBeenCalledWith('e1');
  });

  it('an in-person event shows its address and never a join link', () => {
    card({ locationKind: 'IN_PERSON', locationUrl: null, locationAddress: 'Aula 204' }, at('2026-11-03T15:10:00Z'));
    expect(screen.getByText(/Aula 204/)).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Unirse' })).toBeNull();
  });

  it.each([
    ['15 min before the start', '2026-11-03T14:45:00Z', true],
    ['16 min before the start', '2026-11-03T14:44:00Z', false],
    ['at the end', '2026-11-03T16:00:00Z', true],
    ['after the end', '2026-11-03T16:01:00Z', false],
  ])('Unirse %s: %s', (_label, now, shown) => {
    card({}, at(now));
    expect(!!screen.queryByRole('link', { name: 'Unirse' })).toBe(shown);
  });

  it('an online event with an http (not https) link has no join link', () => {
    card({ locationUrl: 'http://zoom.us/j/1' }, at('2026-11-03T15:10:00Z'));
    expect(screen.queryByRole('link', { name: 'Unirse' })).toBeNull();
  });

  it('the cover is decorative', () => {
    const { container } = card({ coverUrl: 'https://cdn.example/c.png' });
    expect(container.querySelector('img')).toHaveAttribute('alt', '');
  });

  it('names the course only with showCourseName, and always marks institution events', () => {
    const { unmount } = card({}, undefined, { showCourseName: true });
    expect(screen.getByText('Matemática')).toBeInTheDocument();
    unmount();
    card({ courseId: null, courseName: null });
    expect(screen.getByText('Institución')).toBeInTheDocument();
  });
});

describe('EventCard cohort', () => {
  it('labels an event limited to a cohort', () => {
    card({ cohort: { id: 'k1', name: 'Turno noche' } });
    expect(screen.getByText('Solo para Turno noche')).toBeInTheDocument();
  });

  it('an event without a cohort has no label', () => {
    card();
    expect(screen.queryByText(/Solo para/)).toBeNull();
  });
});

describe('EventCard unit', () => {
  it('labels an event of a unit with its number and title', () => {
    card({ section: { id: 's2', title: 'Funciones lineales', position: 1 } });
    expect(screen.getByText('Unidad 2 · Funciones lineales')).toBeInTheDocument();
  });

  it('a generic unit title shows only «Unidad n»', () => {
    card({ section: { id: 's3', title: 'Sección 3', position: 2 } });
    expect(screen.getByText('Unidad 3')).toBeInTheDocument();
    expect(screen.queryByText(/Sección 3/)).toBeNull();
  });

  it('an event without a unit has no label', () => {
    card();
    expect(screen.queryByText(/Unidad/)).toBeNull();
  });

  it('in the institution calendar it sits next to the course name', () => {
    card({ section: { id: 's2', title: 'Funciones lineales', position: 1 } }, undefined, { showCourseName: true });
    expect(screen.getByText('Matemática')).toBeInTheDocument();
    expect(screen.getByText('Unidad 2 · Funciones lineales')).toBeInTheDocument();
  });
});

describe('EventCard attendance', () => {
  it('shows the attendance buttons when the viewer can answer', () => {
    card({ attendance: { going: 1, notGoing: 0, mine: null, canRespond: true } });
    expect(screen.getByRole('group', { name: 'Asistencia: Clase en vivo' })).toBeInTheDocument();
    expect(screen.getByText('1 asistirá · 0 no')).toBeInTheDocument();
  });

  it('shows nothing about attendance when there are no answers and the viewer cannot answer', () => {
    card();
    expect(screen.queryByRole('group', { name: 'Asistencia: Clase en vivo' })).toBeNull();
    expect(screen.queryByText(/asistirá/)).toBeNull();
  });
});

describe('EventCard repeat', () => {
  it('shows the repeat summary of a series occurrence', () => {
    render(<EventCard event={weeklyOccurrence()} now={at('2026-10-20T12:00:00Z')} timezone="America/Guayaquil" showCourseName={false} onOpen={vi.fn()} />);
    expect(screen.getByText(/Se repite cada semana los martes y jueves, 6 veces/)).toBeInTheDocument();
    expect(screen.queryByText('Modificado')).toBeNull();
  });

  it('marks a detached occurrence as Modificado', () => {
    render(<EventCard event={weeklyOccurrence({ detached: true })} now={at('2026-10-20T12:00:00Z')} timezone="America/Guayaquil" showCourseName={false} onOpen={vi.fn()} />);
    expect(screen.getByText('Modificado')).toBeInTheDocument();
  });

  it('summarises the rule from the series start, not from a detached occurrence moved to another day', () => {
    render(<EventCard event={weeklyOccurrence({ detached: true, startsAt: '2026-11-06T15:00:00Z', endsAt: '2026-11-06T16:00:00Z' })} now={at('2026-10-20T12:00:00Z')}
      timezone="America/Guayaquil" showCourseName={false} onOpen={vi.fn()} />);
    expect(screen.getByText(/Se repite cada semana los martes y jueves, 6 veces/)).toBeInTheDocument();
    expect(screen.queryByText(/viernes/)).toBeNull();
  });

  it('a one-off event shows no repeat summary', () => {
    card();
    expect(screen.queryByText(/Se repite/)).toBeNull();
  });
});

describe('EventCard platform meeting', () => {
  const meet = (over: Parameters<typeof platformMeeting>[0] = {}) => ({ locationUrl: 'https://aulas.test/meet/e1', meeting: platformMeeting(over) });

  it('join button points to /meet and is disabled before opensAt', () => {
    const { unmount } = card(meet(), at('2026-11-03T14:30:00Z'));
    expect(screen.getByRole('button', { name: 'Se abre a las 09:45' })).toBeDisabled();
    expect(screen.queryByRole('link', { name: 'Entrar a la reunión' })).toBeNull();
    unmount();
    card(meet(), at('2026-11-03T14:45:00Z'));
    const link = screen.getByRole('link', { name: 'Entrar a la reunión' });
    expect(link).toHaveAttribute('href', '/meet/e1');
    expect(link).toHaveAttribute('target', '_blank');   // la sala se abre en una pestaña nueva
    expect(link).toHaveAttribute('rel', 'noopener');
    expect(screen.queryByRole('button', { name: /Se abre a las/ })).toBeNull();
  });

  it('join button shows closed text after closesAt', () => {
    card(meet(), at('2026-11-03T16:16:00Z'));
    expect(screen.getByText('La reunión ya terminó')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Entrar a la reunión' })).toBeNull();
  });

  it('shows the live dot', () => {
    const { unmount } = card(meet({ live: true }), at('2026-11-03T15:10:00Z'));
    expect(screen.getByText('En curso')).toBeInTheDocument();
    unmount();
    card(meet(), at('2026-11-03T15:10:00Z'));
    expect(screen.queryByText('En curso')).toBeNull();
  });

  it('external events keep the old join link', () => {
    card({}, at('2026-11-03T15:10:00Z'));
    const link = screen.getByRole('link', { name: 'Unirse' });
    expect(link).toHaveAttribute('href', 'https://zoom.us/j/1');
    expect(link).toHaveAttribute('target', '_blank');
    expect(screen.queryByText('En curso')).toBeNull();
  });
});

describe('DeadlineCard', () => {
  it('shows the Entrega chip, the hour, the kind and the link to the assignment', () => {
    render(<DeadlineCard deadline={deadline()} timezone="America/Guayaquil" />);
    expect(screen.getByText('Entrega')).toBeInTheDocument();
    expect(screen.getByText('23:59').closest('time')).toHaveAttribute('datetime', '2026-11-06T04:59:00Z');
    expect(screen.getByText('Práctica 3')).toBeInTheDocument();
    expect(screen.getByText('Tarea del aula')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ir a la tarea' })).toHaveAttribute('href', '/courses/c1/learn?item=i9');
  });

  it('a forum activity links to the activity', () => {
    render(<DeadlineCard deadline={deadline({ kind: 'ACTIVITY', href: '/courses/c1/community/activities/i8' })} timezone="UTC" />);
    expect(screen.getByText('Actividad del foro')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ir a la actividad' })).toHaveAttribute('href', '/courses/c1/community/activities/i8');
  });
});

describe('EventCard con ahorro de datos', () => {
  it('con ahorro de datos la portada decorativa no se pinta', () => {
    const { container } = render(<DataSaverProvider initial={{ pref: 'on', active: true }}><EventCard event={event({ coverUrl: 'https://cdn.example/c.png' })} now={Date.parse('2026-10-20T12:00:00Z')} timezone="America/Guayaquil" showCourseName={false} onOpen={vi.fn()} /></DataSaverProvider>);
    expect(container.querySelector('img')).toBeNull();
  });
});

describe('EventCard paralelo', () => {
  it('etiqueta un evento dirigido a un paralelo', () => {
    card({ group: { id: 'g1', name: 'Paralelo A' } });
    expect(screen.getByText('Solo el paralelo Paralelo A')).toBeInTheDocument();
  });

  it('un evento sin paralelo no lleva etiqueta de paralelo', () => {
    card();
    expect(screen.queryByText(/Solo el paralelo/)).toBeNull();
  });
});
