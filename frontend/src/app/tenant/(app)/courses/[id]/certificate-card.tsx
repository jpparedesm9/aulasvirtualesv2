'use client';
import { useTranslations } from 'next-intl';
import { ProgressBar } from '@/components/ui';
import { issuedPdfHref } from '@/lib/certificates/admin-api';
import { useMyCertificate } from '@/lib/certificates/hooks';
import type { IssuedRef, MyCertificateStatus, Outcome } from '@/lib/certificates/types';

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
  // La barra y los pendientes cuentan lo que falta para un certificado «En curso»; sin ninguno (p. ej. solo aprobación, esperando la nota) no dicen nada útil.
  const inProgress = kinds.some((k) => me[k] === 'IN_PROGRESS');
  const pending = me.pending.slice(0, MAX_PENDING).map((p) => p.title).join(', ');
  const more = me.pending.length - MAX_PENDING;
  return (
    <section aria-labelledby="rail-certificate" className="grid gap-3">
      <h2 id="rail-certificate" className="text-sm font-semibold text-fg-primary">{t('title')}</h2>
      {kinds.map((k) => <KindLine key={k} kind={k} outcome={me[k]} issued={me[k === 'participation' ? 'participationCertificate' : 'approvalCertificate']} me={me} many={kinds.length > 1} />)}
      {inProgress && me.requiredTotal > 0 ? (
        <div className="grid gap-1">
          <ProgressBar value={(me.requiredDone / me.requiredTotal) * 100} label={t('progress')} />
          <p className="text-xs tabular-nums text-fg-muted">{t('progressText', { done: me.requiredDone, total: me.requiredTotal })}</p>
        </div>
      ) : null}
      {inProgress && me.pending.length > 0 ? <p className="text-xs text-fg-default">{more > 0 ? t('pendingMore', { titles: pending, more }) : t('pending', { titles: pending })}</p> : null}
      {me.attendance.minPercent !== null ? (
        <p className="text-xs text-fg-default">{t('attendance', { attended: me.attendance.attended, held: me.attendance.held, min: me.attendance.minPercent })}</p>
      ) : null}
      {me.approval !== 'NOT_ENABLED' && me.grade?.percent != null ? (
        <p className="text-xs text-fg-default">{t('grade', { percent: me.grade.percent, min: me.grade.minPercent })}</p>
      ) : null}
    </section>
  );
}

/** Un certificado emitido manda sobre el estado: vigente con descarga y verificación, o revocado; si no hay, la frase del estado. */
function KindLine({ kind, outcome, issued, me, many }: { kind: 'participation' | 'approval'; outcome: Outcome; issued: IssuedRef | null; me: MyCertificateStatus; many: boolean }) {
  const t = useTranslations('certificates.mine');
  if (!issued) return <OutcomeLine kind={kind} outcome={outcome} me={me} />;
  const label = t(kind === 'participation' ? 'kindParticipation' : 'kindApproval');
  if (issued.status === 'REVOKED') return <p className="text-sm font-medium text-status-danger-fg">{many ? t('revokedOf', { kind: label }) : t('revoked')}</p>;
  const linkClass = 'text-sm font-medium text-accent underline-offset-2 hover:underline';
  return (
    <div className="grid gap-1">
      <p className="text-sm font-medium text-status-success-fg">{t('issued', { kind: label })}</p>
      <div className="flex flex-wrap gap-x-4 gap-y-1">
        <a className={linkClass} href={issuedPdfHref(issued.id)} aria-label={many ? t('downloadOf', { kind: label }) : undefined}>{t('download')}</a>
        <a className={linkClass} href={`/verificar/${encodeURIComponent(issued.code)}`} aria-label={many ? t('verifyOf', { kind: label }) : undefined}>{t('verify')}</a>
      </div>
    </div>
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
