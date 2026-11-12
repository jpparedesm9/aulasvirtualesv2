'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Button, Skeleton, useToast, Widget } from '@/components/ui';
import { useIdentities, useRemoveIdentity } from '@/lib/sign-in/hooks';
import type { ExternalIdentity } from '@/lib/sign-in/types';

const KNOWN = ['google', 'microsoft'];

/**
 * «Cuentas vinculadas»: los vínculos de una cuenta con Google y Microsoft, con «Quitar» tras una confirmación. Sin `userId` son los de la
 * persona que mira (perfil); con `userId`, los de esa cuenta (ficha del usuario, `users:manage`). Quitar un vínculo no toca la contraseña
 * ni la sesión, y se permite aunque la cuenta no tenga contraseña: el diálogo dice cómo se vuelve a entrar.
 */
export function LinkedAccounts({ userId }: { userId?: string }) {
  const t = useTranslations('auth.linkedAccounts');
  const te = useTranslations('errors');
  const tc = useTranslations('common');
  const format = useFormatter();
  const { toast } = useToast();
  const { data, isError, isPending, isFetching, refetch } = useIdentities(userId);
  const remove = useRemoveIdentity(userId);
  const [removing, setRemoving] = useState<ExternalIdentity | null>(null);
  const name = (provider: string) => (KNOWN.includes(provider) ? t(`provider.${provider as 'google' | 'microsoft'}`) : provider);
  const date = (iso: string) => <time dateTime={iso}>{format.dateTime(new Date(iso), { dateStyle: 'medium' })}</time>;
  return (
    <Widget title={t('title')}>
      {data ? (
        <div className="flex flex-col gap-5">
          {isError ? <Alert tone="warning">{t('refetchError')}</Alert> : null}
          {data.length === 0 ? (
            <div className="grid gap-2 text-sm text-fg-muted">
              <p>{userId ? t('emptyAdmin') : t('emptyMine')}</p>
              {userId ? null : <p>{t('emptyHint')}</p>}
            </div>
          ) : (
            <ul className="grid gap-5">
              {data.map((l) => (
                <li key={l.provider} className="flex flex-col gap-4 rounded-lg border border-border-subtle p-6 sm:flex-row sm:items-center sm:justify-between">
                  <div className="grid min-w-0 gap-1">
                    <p className="text-sm font-medium text-fg-primary">{name(l.provider)}</p>
                    <p className="text-sm text-fg-default [overflow-wrap:anywhere]">{l.emailAtLink}</p>
                    <p className="text-xs text-fg-muted">{t('linkedOn')} {date(l.linkedAt)} · {l.lastUsedAt ? <>{t('lastUsed')} {date(l.lastUsedAt)}</> : t('neverUsed')}</p>
                  </div>
                  <Button variant="secondary" size="sm" aria-label={t('removeLabel', { provider: name(l.provider) })} onClick={() => setRemoving(l)}>{t('remove')}</Button>
                </li>
              ))}
            </ul>
          )}
        </div>
      ) : isError ? (
        <Alert tone="danger" action={<Button size="sm" variant="secondary" loading={isFetching} onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('error')}</Alert>
      ) : isPending ? (
        <div role="status" aria-label={tc('loading')} className="grid gap-5"><Skeleton variant="rect" className="h-20" /></div>
      ) : null}
      <AlertDialog open={removing !== null} onOpenChange={(o) => { if (!o) setRemoving(null); }}>
        {removing ? (
          <AlertDialogContent tone="danger" title={t('confirmTitle', { provider: name(removing.provider) })} confirmLabel={t('confirm')} cancelLabel={tc('cancel')}
            description={<>
              <p className="[overflow-wrap:anywhere]">{t('confirmEmail', { email: removing.emailAtLink })}</p>
              <p className="mt-3">{t(userId ? 'confirmBodyAdmin' : 'confirmBodyMine', { provider: name(removing.provider) })}</p>
            </>}
            onConfirm={async () => { await remove.mutateAsync(removing.provider); toast({ title: t('removed'), tone: 'success' }); setRemoving(null); }}
            onError={() => toast({ title: te('generic'), tone: 'danger' })} />
        ) : null}
      </AlertDialog>
    </Widget>
  );
}
