'use client';
import { useTranslations } from 'next-intl';
import { QuotaBar, quotaTone } from '@/components/ui';
import { useMaterialQuota } from '@/lib/material/hooks';
import { formatBytes } from '@/lib/utils/datetime';

/** Cuota visible (spec §6) con avisos al 80 % y al 100 % (spec §7); el aviso va en texto, no solo en color. */
export function QuotaSummary({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const { data } = useMaterialQuota(courseId);
  if (!data) return null;
  const tone = quotaTone(data.fileBytesUsed, data.fileBytesLimit);
  return (
    <QuotaBar label={t('quotaLabel')} value={data.fileBytesUsed} max={data.fileBytesLimit}
      valueText={t('quotaValue', { used: formatBytes(data.fileBytesUsed), limit: formatBytes(data.fileBytesLimit) })}
      statusText={tone === 'danger' ? t('quotaFull') : t('quotaWarning')} />
  );
}
