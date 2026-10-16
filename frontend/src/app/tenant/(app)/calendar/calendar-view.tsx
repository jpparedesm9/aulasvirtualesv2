'use client';
import { CalendarSync } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { Suspense, lazy, useState } from 'react';
import { Button } from '@/components/ui';
import { DialogLoading } from '@/components/ui/dialog-loading';
import { CalendarTab } from '../courses/[id]/calendar/calendar-tab';

/**
 * El diálogo de suscripción se descarga al pulsar «Suscribirse». Va con `React.lazy` y no con `next/dynamic`: no se monta al cargar la página,
 * así que según la REGLA de `scripts/check-bundle.mjs` queda fuera del presupuesto de `/tenant/calendar`.
 */
const SubscribeDialog = lazy(() => import('./subscribe-dialog').then((m) => ({ default: m.SubscribeDialog })));

/**
 * Calendario general: los eventos de todos mis cursos y los de la institución, con el curso en cada tarjeta.
 * «Nuevo evento» (solo con `event:manage`) crea un evento de la institución (`courseId: null`).
 * «Suscribirse» (solo aquí, no en la pestaña del curso) abre el enlace de suscripción personal para Google, Outlook o Apple.
 */
export function CalendarView({ canManage, timezone }: { canManage: boolean; timezone: string }) {
  const t = useTranslations('calendar.feed');
  const [subscribing, setSubscribing] = useState(false);
  return (
    <div className="grid gap-6">
      <div className="flex justify-end">
        <Button variant="secondary" size="sm" leading={<CalendarSync className="size-icon-sm" aria-hidden strokeWidth={1.75} />} onClick={() => setSubscribing(true)}>{t('subscribe')}</Button>
      </div>
      <CalendarTab canEdit={canManage} timezone={timezone} showCourseName />
      {subscribing ? <Suspense fallback={<DialogLoading />}><SubscribeDialog onClose={() => setSubscribing(false)} /></Suspense> : null}
    </div>
  );
}
