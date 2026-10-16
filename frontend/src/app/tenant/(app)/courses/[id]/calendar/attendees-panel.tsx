'use client';
import { useTranslations } from 'next-intl';
import { Alert, Skeleton } from '@/components/ui';
import { useAttendees } from '@/lib/calendar/hooks';
import type { Attendee } from '@/lib/calendar/types';

/** Quién asistirá, quién no y cuántos de la audiencia no respondieron (solo para quien edita el evento). */
export function AttendeesPanel({ eventId }: { eventId: string }) {
  const t = useTranslations('calendar.attendance');
  const { data, isPending, isError } = useAttendees(eventId);
  if (isPending) return <Skeleton className="h-16" />;
  if (isError || !data) return <Alert tone="danger">{t('loadError')}</Alert>;
  return (
    <div className="grid gap-4 sm:grid-cols-2">
      <AttendeeList title={t('listGoing', { count: data.going.length })} people={data.going} empty={t('nobody')} />
      <AttendeeList title={t('listNotGoing', { count: data.notGoing.length })} people={data.notGoing} empty={t('nobody')} />
      <p className="text-sm text-fg-muted sm:col-span-2">{t('noResponse', { count: data.noResponse })}</p>
    </div>
  );
}

function AttendeeList({ title, people, empty }: { title: string; people: Attendee[]; empty: string }) {
  return (
    <section className="grid content-start gap-2">
      <h3 className="text-sm font-semibold text-fg-primary">{title}</h3>
      {people.length === 0 ? (
        <p className="text-sm text-fg-muted">{empty}</p>
      ) : (
        <ul className="grid gap-1 text-sm text-fg-default">{people.map((p) => <li key={p.id} className="break-words">{p.name}</li>)}</ul>
      )}
    </section>
  );
}
