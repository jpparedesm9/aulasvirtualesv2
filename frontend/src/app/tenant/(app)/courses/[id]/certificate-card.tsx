'use client';
import { useTranslations } from 'next-intl';
import { ProgressBar } from '@/components/ui';
import { useMyCertificate } from '@/lib/certificates/hooks';
import type { MyCertificateStatus, Outcome } from '@/lib/certificates/types';

/** Cuántos pendientes se nombran; el resto se resume en «y N más». */
const MAX_PENDING = 3;

/**
 * «Tu certificado» en la columna del curso: qué le falta al estudiante para cada certificado activado. No pinta nada (ni reserva espacio)
 * si el curso no tiene certificado, mientras carga o si el servidor no lo permite: es información extra, nunca un error de la ficha.
 */
export function CertificateCard({ courseId }: { courseId: string }) {
  const t = useTranslations('certificates.mine');
  const me = useMyCertificate(courseId).data;
  if (!me?.enabled) return null;
  const kinds = (['participation', 'approval'] as const).filter((k) => me[k] !== 'NOT_ENABLED');
  if (kinds.length === 0) return null;
  const pending = me.pending.slice(0, MAX_PENDING).map((p) => p.title).join(', ');
  const more = me.pending.length - MAX_PENDING;
  return (
    <section aria-labelledby="rail-certificate" className="grid gap-3">
      <h2 id="rail-certificate" className="text-sm font-semibold text-fg-primary">{t('title')}</h2>
      {kinds.map((k) => <OutcomeLine key={k} kind={k} outcome={me[k]} me={me} />)}
      {me.requiredTotal > 0 ? (
        <div className="grid gap-1">
          <ProgressBar value={(me.requiredDone / me.requiredTotal) * 100} label={t('progress')} />
          <p className="text-xs tabular-nums text-fg-muted">{t('progressText', { done: me.requiredDone, total: me.requiredTotal })}</p>
        </div>
      ) : null}
      {me.pending.length > 0 ? <p className="text-xs text-fg-default">{more > 0 ? t('pendingMore', { titles: pending, more }) : t('pending', { titles: pending })}</p> : null}
      {me.attendance.minPercent !== null ? (
        <p className="text-xs text-fg-default">{t('attendance', { attended: me.attendance.attended, held: me.attendance.held, min: me.attendance.minPercent })}</p>
      ) : null}
      {me.approval !== 'NOT_ENABLED' && me.grade?.percent != null ? (
        <p className="text-xs text-fg-default">{t('grade', { percent: me.grade.percent, min: me.grade.minPercent })}</p>
      ) : null}
    </section>
  );
}

/** Frase del estado de un certificado; «en curso» no dice nada aparte (lo cuentan la barra y los pendientes). */
function OutcomeLine({ kind, outcome, me }: { kind: 'participation' | 'approval'; outcome: Outcome; me: MyCertificateStatus }) {
  const t = useTranslations('certificates.mine');
  switch (outcome) {
    case 'QUALIFIED': return <p className="text-sm font-medium text-status-success-fg">{t('qualified', { kind: t(kind === 'participation' ? 'kindParticipation' : 'kindApproval') })}</p>;
    case 'AWAITING_ENDORSEMENT': return <p className="text-sm font-medium text-fg-primary">{t('awaitingEndorsement')}</p>;
    case 'AWAITING_GRADING': return <p className="text-sm font-medium text-fg-primary">{t('awaitingGrading')}</p>;
    case 'NOT_REACHED': return <p className="text-sm font-medium text-fg-primary">{t('notReached', { percent: me.grade?.percent ?? 0, min: me.grade?.minPercent ?? 0 })}</p>;
    default: return null;
  }
}
