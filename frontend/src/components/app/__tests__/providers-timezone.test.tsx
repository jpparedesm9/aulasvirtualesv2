import { render, screen } from '@testing-library/react';
import { useFormatter } from 'next-intl';
import es from '../../../../messages/es.json';
import { Providers } from '../providers';

function Clock() {
  const f = useFormatter();
  return <time>{f.dateTime(new Date('2026-11-03T15:00:00Z'), { dateStyle: 'medium', timeStyle: 'short' })}</time>;
}

it('formats dates in the time zone given to the providers', () => {
  render(<Providers locale="es" messages={es} timeZone="America/Guayaquil"><Clock /></Providers>);
  expect(screen.getByRole('time')).toHaveTextContent('3 nov 2026, 10:00');
});
it('falls back to UTC', () => {
  render(<Providers locale="es" messages={es}><Clock /></Providers>);
  expect(screen.getByRole('time')).toHaveTextContent('3 nov 2026, 15:00');
});
