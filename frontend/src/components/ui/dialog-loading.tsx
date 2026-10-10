'use client';
import { useTranslations } from 'next-intl';
import { overlayClassName } from './dialog';
import { Spinner } from './spinner';

/**
 * Marcador mientras baja el chunk de un diálogo perezoso (`next/dynamic`): sin él el botón parece muerto,
 * el usuario vuelve a pulsar y el segundo clic cierra el diálogo que acaba de abrirse.
 */
export function DialogLoading() {
  const t = useTranslations('common');
  return (
    <div className={`${overlayClassName} grid place-items-center text-fg-on-strong`}>
      <Spinner size="md" label={t('loading')} />
    </div>
  );
}
