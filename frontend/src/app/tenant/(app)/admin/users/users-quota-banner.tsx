'use client';
import { useTranslations } from 'next-intl';
import { Alert, Link, QuotaBar } from '@/components/ui';
import type { Entitlement } from '@/lib/billing/types';

/** Desde este uso del tope se avisa «Cerca del tope» (spec cobros §8). */
const NEAR_PCT = 80;

/**
 * Uso de usuarios frente al tope del plan. `usedUsers` viene de un caché de unos 30 s: es orientación, no una garantía; quien decide
 * al crear es el servidor (`PLAN_LIMIT_REACHED`). Los planes ilimitados muestran solo el conteo, sin barra ni avisos.
 */
export function UsersQuotaBanner({ entitlement, canManageBilling }: { entitlement: Entitlement; canManageBilling: boolean }) {
  const t = useTranslations('admin.users');
  const { usedUsers: used, maxUsers: max } = entitlement;
  if (max === null) return <p className="text-sm text-fg-muted">{t('quotaUnlimited', { used })}</p>;
  const full = used >= max;
  const near = !full && used * 100 >= max * NEAR_PCT;
  return (
    <div className="grid gap-5">
      <QuotaBar value={used} max={max} label={t('quotaLabel')} valueText={t('quotaOf', { used, max })} statusText={full ? t('quotaFull') : t('quotaNear')} hideStatus />
      {near ? <Alert tone="warning" title={t('quotaNear')}>{t('quotaNearBody', { max })}</Alert> : null}
      {full ? (
        <Alert tone="warning" action={canManageBilling ? <Link href="/admin/billing">{t('seePlans')}</Link> : undefined}>
          <p>{t('quotaFull')}</p>
          {canManageBilling ? null : <p className="mt-2">{t('askAdmin')}</p>}
        </Alert>
      ) : null}
    </div>
  );
}
