'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Badge } from '@/components/ui';
import type { PublicationStatus } from '@/lib/api/types';

export function StatusBadge({ status, publishAt }: { status: PublicationStatus; publishAt: string | null }) {
  const t = useTranslations('material');
  const f = useFormatter();
  if (status === 'PUBLISHED') return <Badge tone="success" dot>{t('statusPUBLISHED')}</Badge>;
  if (status === 'SCHEDULED') {
    const date = publishAt ? f.dateTime(new Date(publishAt), { dateStyle: 'medium', timeStyle: 'short' }) : '';
    return <Badge tone="info" dot>{t('scheduledFor', { date })}</Badge>;
  }
  return <Badge tone="neutral" dot>{t('statusDRAFT')}</Badge>;
}
