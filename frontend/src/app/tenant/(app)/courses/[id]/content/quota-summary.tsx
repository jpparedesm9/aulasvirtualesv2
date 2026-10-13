'use client';
import { AlertTriangle, ChevronDown, OctagonAlert } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { QuotaBar, quotaTone } from '@/components/ui';
import { useMaterialQuota } from '@/lib/material/hooks';
import { cn } from '@/lib/utils/cn';
import { formatBytes } from '@/lib/utils/datetime';

const pct = (used: number, limit: number) => (limit > 0 ? Math.round((used / limit) * 100) : 100);

/**
 * Cuota de archivos y de vídeo (spec §6): una línea con el porcentaje y, si aplica, el aviso en texto (spec §7: 80 %/100 %);
 * las barras se despliegan bajo demanda. El aviso nunca depende del pliegue ni solo del color.
 */
export function QuotaSummary({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const { data } = useMaterialQuota(courseId);
  const [open, setOpen] = useState(false);
  const panelId = useId();
  if (!data) return null;
  const filesTone = quotaTone(data.fileBytesUsed, data.fileBytesLimit);
  // Un backend sin la cuota de vídeo (o respuestas antiguas) solo muestra la de archivos.
  const videoUsed = typeof data.videoBytesUsed === 'number' ? data.videoBytesUsed : null;
  const videoLimit = typeof data.videoBytesLimit === 'number' ? data.videoBytesLimit : null;
  const hasVideo = videoUsed !== null && videoLimit !== null;
  const videoTone = hasVideo ? quotaTone(videoUsed, videoLimit) : 'ok';
  const files = pct(data.fileBytesUsed, data.fileBytesLimit);
  const warnings = [
    filesTone !== 'ok' ? { tone: filesTone, text: t(filesTone === 'danger' ? 'quotaFull' : 'quotaWarning') } : null,
    videoTone !== 'ok' ? { tone: videoTone, text: t(videoTone === 'danger' ? 'videoQuotaFull' : 'videoQuotaWarning') } : null,
  ].filter((w): w is { tone: 'warning' | 'danger'; text: string } => w !== null);
  return (
    <div className="grid gap-3">
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
        <button type="button" aria-expanded={open} aria-controls={open ? panelId : undefined} onClick={() => setOpen((o) => !o)}
          className="inline-flex h-control items-center gap-2 rounded-md text-sm text-fg-muted hover:text-fg-primary focus-visible:focus-ring">
          <ChevronDown aria-hidden strokeWidth={1.75} className={cn('size-icon shrink-0 transition-transform duration-200 motion-reduce:transition-none', open ? 'rotate-0' : '-rotate-90')} />
          {hasVideo ? t('quotaSummaryBoth', { files, video: pct(videoUsed, videoLimit) }) : t('quotaSummaryFiles', { files })}
        </button>
        {warnings.map((w) => {
          const Icon = w.tone === 'danger' ? OctagonAlert : AlertTriangle;
          return (
            <p key={w.text} className={cn('flex items-center gap-2 text-xs font-medium', w.tone === 'danger' ? 'text-status-danger-fg' : 'text-status-warning-fg')}>
              <Icon aria-hidden strokeWidth={1.75} className="size-icon-sm shrink-0" />{w.text}
            </p>
          );
        })}
      </div>
      {open ? (
        <div id={panelId} className="grid gap-6 sm:grid-cols-2">
          {/* El aviso en texto ya está en la línea resumen: se oculta el de la barra para no duplicarlo. */}
          <QuotaBar label={t('quotaLabel')} value={data.fileBytesUsed} max={data.fileBytesLimit}
            valueText={t('quotaValue', { used: formatBytes(data.fileBytesUsed), limit: formatBytes(data.fileBytesLimit) })}
            statusText={filesTone === 'danger' ? t('quotaFull') : t('quotaWarning')} hideStatus />
          {hasVideo ? (
            <QuotaBar label={t('videoQuotaLabel')} value={videoUsed} max={videoLimit}
              valueText={t('quotaValue', { used: formatBytes(videoUsed), limit: formatBytes(videoLimit) })}
              statusText={videoTone === 'danger' ? t('videoQuotaFull') : t('videoQuotaWarning')} hideStatus />
          ) : null}
        </div>
      ) : null}
    </div>
  );
}
