'use client';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { Alert, Link } from '@/components/ui';

export interface AiPlanNoticeProps {
  /** `billing:manage`: solo quien administra el plan ve el enlace a «Plan y pagos»; el resto, solo el texto. */
  canManage: boolean;
  /** Texto propio de la superficie (p. ej. la búsqueda por significado); por defecto, el aviso general. */
  message?: string;
  /** Acciones alternativas junto al enlace (p. ej. «Buscar por palabras»), para no dejar a la persona sin salida. */
  children?: ReactNode;
}

/** El plan gratuito no incluye IA: la superficie que la usa muestra este aviso en lugar de la función (spec cobros §12). */
export function AiPlanNotice({ canManage, message, children }: AiPlanNoticeProps) {
  const t = useTranslations('billing');
  const link = canManage ? <Link href="/admin/billing">{t('seePlans')}</Link> : null;
  const action = link || children ? <div className="flex flex-wrap items-center gap-x-6 gap-y-3">{link}{children}</div> : undefined;
  return <Alert tone="info" action={action}>{message ?? t('aiNotInPlan')}</Alert>;
}
