'use client';
import { useTranslations } from 'next-intl';
import { Alert } from '@/components/ui/alert';

/** Aviso de un curso de solo lectura (su periodo está cerrado). Sin acciones: solo reabrir el periodo lo devuelve a escritura. */
export function ReadOnlyNotice({ className }: { className?: string }) {
  const t = useTranslations('periods');
  return <Alert tone="info" className={className}>{t('readOnlyNotice')}</Alert>;
}
