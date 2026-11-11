'use client';
import { useTranslations } from 'next-intl';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Alert, Button, useToast } from '@/components/ui';
import { communityErrorMessage } from '@/lib/community/errors';
import { useReopen } from '@/lib/community/hooks';
import type { SpaceInfo } from '@/lib/community/types';

/**
 * Aviso de solo lectura. En el muro, quien puede reabrir ve el botón; una actividad no se reabre (se cierra por fecha:
 * `activity` activa el texto propio y quita el botón). Con el periodo del curso cerrado (`courseReadOnly`) dice eso y no ofrece
 * reabrir: el cierre del periodo manda sobre la reapertura del foro.
 */
export function ReadOnlyBanner({ courseId, info, activity = false }: { courseId: string; info: SpaceInfo; activity?: boolean }) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const { toast } = useToast();
  const reopen = useReopen(courseId);
  if (info.writable) return null;
  if (info.courseReadOnly) return <ReadOnlyNotice />;
  const canReopen = info.canReopen && !activity;
  return (
    <Alert tone="info" action={canReopen
      ? <Button size="sm" variant="secondary" loading={reopen.isPending}
          onClick={() => reopen.mutate(true, { onSuccess: () => toast({ title: t('readOnly.reopened'), tone: 'success' }), onError: (e) => toast({ title: communityErrorMessage(e, tErr), tone: 'danger' }) })}>{t('readOnly.reopen')}</Button>
      : undefined}>
      {activity ? t('readOnly.activityBanner') : canReopen ? t('readOnly.bannerStaff') : t('readOnly.banner')}
    </Alert>
  );
}
