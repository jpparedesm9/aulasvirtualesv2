'use client';
import { useTranslations } from 'next-intl';
import { Spinner } from '@/components/ui/spinner';

/** «Entrando a la reunión…»: mientras se pide el token, se carga el kit o la sala arranca. */
export function MeetLoading() {
  const t = useTranslations('meet');
  return (
    <div className="flex h-full items-center justify-center gap-4 text-sm text-fg-muted">
      <Spinner size="md" label={t('loading')} />
      <span aria-hidden>{t('loading')}</span>
    </div>
  );
}
