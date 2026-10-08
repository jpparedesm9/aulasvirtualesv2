'use client';
import { useTranslations } from 'next-intl';
import { QuotaBar, quotaTone } from '@/components/ui';
import { useMaterialQuota } from '@/lib/material/hooks';
import { formatBytes } from '@/lib/utils/datetime';

/** Cuota visible de archivos y de vídeo (spec §6) con avisos al 80 % y al 100 % (spec §7); el aviso va en texto, no solo en color. */
export function QuotaSummary({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const { data } = useMaterialQuota(courseId);
  if (!data) return null;
  const tone = quotaTone(data.fileBytesUsed, data.fileBytesLimit);
  const files = (
    <QuotaBar label={t('quotaLabel')} value={data.fileBytesUsed} max={data.fileBytesLimit}
      valueText={t('quotaValue', { used: formatBytes(data.fileBytesUsed), limit: formatBytes(data.fileBytesLimit) })}
      statusText={tone === 'danger' ? t('quotaFull') : t('quotaWarning')} />
  );
  // Un backend sin la cuota de vídeo (o respuestas antiguas) solo muestra la de archivos.
  if (typeof data.videoBytesLimit !== 'number' || typeof data.videoBytesUsed !== 'number') return files;
  const videoTone = quotaTone(data.videoBytesUsed, data.videoBytesLimit);
  return (
    <div className="grid gap-6 sm:grid-cols-2">
      {files}
      <QuotaBar label={t('videoQuotaLabel')} value={data.videoBytesUsed} max={data.videoBytesLimit}
        valueText={t('quotaValue', { used: formatBytes(data.videoBytesUsed), limit: formatBytes(data.videoBytesLimit) })}
        statusText={videoTone === 'danger' ? t('videoQuotaFull') : t('videoQuotaWarning')} />
    </div>
  );
}
