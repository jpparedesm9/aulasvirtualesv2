'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { Alert, Button, Card, CardContent, CardHeader, Field, PasswordInput, useToast } from '@/components/ui';
import { api, useApiQuery } from '@/lib/api/hooks';
import { enrolErrorMessage } from '@/lib/api/enrol-errors';
import type { SelfOption } from '@/lib/api/types';

export function SelfEnrolCard({ courseId, initial }: { courseId: string; initial: SelfOption[] }) {
  const t = useTranslations('enrol');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const qc = useQueryClient();
  const router = useRouter();
  const { data: options = initial } = useApiQuery<SelfOption[]>(['self-enrol', courseId], `tenant/courses/${courseId}/self-enrol`, { initialData: initial });
  const [keys, setKeys] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);

  const enrolled = options.some((o) => o.enrolled);
  const available = options.filter((o) => !o.enrolled);
  if (options.length === 0) return null;

  const refresh = async () => {
    await qc.invalidateQueries({ queryKey: ['self-enrol', courseId] });
    router.refresh();
  };
  const join = async (o: SelfOption) => {
    setBusy(o.methodId); setError(null);
    try {
      await api.post(`tenant/courses/${courseId}/self-enrol`, { methodId: o.methodId, key: keys[o.methodId] || undefined });
      toast({ title: t('selfJoined'), tone: 'success' });
      await refresh();
    } catch (e) { setError(enrolErrorMessage(e, t, te('generic'))); } finally { setBusy(null); }
  };
  const leave = async () => {
    setBusy('leave'); setError(null);
    try {
      await api.delete(`tenant/courses/${courseId}/self-enrol`);
      toast({ title: t('selfLeft'), tone: 'success' });
      await refresh();
    } catch (e) { setError(enrolErrorMessage(e, t, te('generic'))); } finally { setBusy(null); }
  };

  return (
    <Card>
      <CardHeader><h2 className="text-base font-semibold tracking-tight text-fg-primary">{enrolled ? t('selfEnrolled') : t('selfTitle')}</h2></CardHeader>
      <CardContent className="grid gap-6">
        {error ? <Alert tone="danger">{error}</Alert> : null}
        {enrolled ? (
          <div><Button variant="secondary" loading={busy === 'leave'} onClick={leave}>{t('selfLeave')}</Button></div>
        ) : (
          <>
            <p className="text-fg-muted">{t('selfBody')}</p>
            {available.map((o) => (
              <form key={o.methodId} className="grid gap-5 sm:max-w-sm" onSubmit={(ev) => { ev.preventDefault(); void join(o); }}>
                {o.requiresKey ? (
                  <Field htmlFor={`se-key-${o.methodId}`} label={o.name || t('selfKey')}>
                    <PasswordInput id={`se-key-${o.methodId}`} autoComplete="off" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')}
                      value={keys[o.methodId] ?? ''} onChange={(e) => setKeys((k) => ({ ...k, [o.methodId]: e.target.value }))} />
                  </Field>
                ) : null}
                {o.full ? <Alert tone="warning">{t('selfFull')}</Alert> : !o.open ? <Alert tone="warning">{t('selfClosed')}</Alert> : null}
                <div><Button type="submit" disabled={o.full || !o.open} loading={busy === o.methodId}>{t('selfJoin')}</Button></div>
              </form>
            ))}
          </>
        )}
      </CardContent>
    </Card>
  );
}
