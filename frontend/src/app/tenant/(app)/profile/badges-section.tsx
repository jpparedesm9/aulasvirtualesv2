'use client';
import { Award, Lock } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { Alert, Badge, Button, Card, Skeleton } from '@/components/ui';
import { useMyBadges } from '@/lib/gamification/hooks';
import type { BadgeDto } from '@/lib/gamification/types';
import { cn } from '@/lib/utils/cn';

/** «Mis insignias»: una tarjeta por insignia del catálogo, en el orden del servidor. Un fallo aquí nunca se propaga: el resto del perfil no depende de esta consulta. */
export function BadgesSection() {
  const t = useTranslations('gamification');
  const { data, isError, isPending, refetch, isFetching } = useMyBadges();
  return (
    <section aria-labelledby="badges-title" className="rounded-xl bg-bg-surface p-7 ring-1 ring-inset ring-border-subtle">
      <h2 id="badges-title" className="mb-6 text-sm font-semibold text-fg-primary">{t('title')}</h2>
      {data ? (
        <div className="flex flex-col gap-5">
          {isError ? <Alert tone="warning">{t('refetchError')}</Alert> : null}
          <ul className="grid gap-5 sm:grid-cols-3">{data.items.map((b) => <BadgeCard key={b.code} badge={b} />)}</ul>
        </div>
      ) : isError ? (
        <Alert tone="danger" action={<Button size="sm" variant="secondary" loading={isFetching} onClick={() => void refetch()}>{t('retry')}</Button>}>{t('error')}</Alert>
      ) : isPending ? (
        <div role="status" aria-label={t('loading')} className="grid gap-5 sm:grid-cols-3">
          <Skeleton variant="rect" className="h-28" /><Skeleton variant="rect" className="h-28" /><Skeleton variant="rect" className="h-28" />
        </div>
      ) : null}
    </section>
  );
}

function BadgeCard({ badge }: { badge: BadgeDto }) {
  const t = useTranslations('gamification');
  const format = useFormatter();
  const name = t(`badges.${badge.code}.name`);
  const Icon = badge.earned ? Award : Lock;
  const progress = !badge.earned ? badge.progress : null;
  return (
    <li>
      <Card padding="md" className={cn('flex h-full flex-col gap-3', !badge.earned && 'bg-fill-subtle')}>
        <div className="flex items-center justify-between gap-4">
          <Icon className={cn('size-icon', badge.earned ? 'text-status-xp-fg' : 'text-fg-muted')} strokeWidth={1.75} aria-hidden />
          <Badge tone={badge.earned ? 'success' : 'neutral'} size="sm">{badge.earned ? t('earned') : t('locked')}</Badge>
        </div>
        <h3 className="text-base font-semibold tracking-tight text-fg-primary">{name}</h3>
        {badge.earned && badge.awardedAt ? (
          <p className="text-sm text-fg-muted">{t('earnedOn')} <time dateTime={badge.awardedAt}>{format.dateTime(new Date(badge.awardedAt), { dateStyle: 'medium' })}</time></p>
        ) : null}
        {!badge.earned ? <p className="text-sm text-fg-muted">{t(`badges.${badge.code}.hint`)}</p> : null}
        {progress ? (
          <div className="mt-auto flex flex-col gap-2">
            <p className="text-xs font-semibold tabular-nums text-fg-default">{t('progressText', { current: progress.current, target: progress.target })}</p>
            <div role="progressbar" aria-label={t('progressLabel', { name })} aria-valuemin={0} aria-valuemax={progress.target} aria-valuenow={progress.current} className="h-1.5 overflow-hidden rounded-full bg-fill-subtle-hover">
              <div className="h-full rounded-full bg-accent" style={{ width: `${Math.min(100, (progress.current / Math.max(1, progress.target)) * 100)}%` }} />
            </div>
          </div>
        ) : null}
      </Card>
    </li>
  );
}
