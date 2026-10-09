'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Switch, Textarea, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { PlatformHoldDto } from '@/lib/api/types';
import { unsafeMarkdownLinks } from '@/lib/site/safe-url';

const MAX_MESSAGE = 2000;
const codePoints = (s: string) => { let n = 0; for (const _ of s) n++; return n; };

/** Retención de plataforma de una institución (spec portada/mantenimiento §6). `initial` es null si no se pudo cargar: la ficha sigue y la tarjeta avisa. */
export function TenantMaintenanceCard({ tenantId, initial }: { tenantId: string; initial: PlatformHoldDto | null }) {
  const t = useTranslations('platformMaintenance');
  const { toast } = useToast();
  const uid = useId();
  const [saved, setSaved] = useState(initial);
  const [hold, setHold] = useState(initial?.hold ?? false);
  const [message, setMessage] = useState(initial?.message ?? '');
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const header = <CardHeader><CardTitle>{t('title')}</CardTitle><CardDescription>{t('body')}</CardDescription></CardHeader>;
  if (!saved) return <Card>{header}<CardContent><Alert tone="danger">{t('loadError')}</Alert></CardContent></Card>;

  const text = message.trim();
  const fieldError = !hold ? undefined : codePoints(text) > MAX_MESSAGE ? t('tooLong', { max: MAX_MESSAGE }) : unsafeMarkdownLinks(text).length > 0 ? t('unsafe') : undefined;
  const dirty = hold !== saved.hold || text !== (saved.message ?? '');

  const submit = async () => {
    if (pending || fieldError || !dirty) return;
    setPending(true);
    setError(null);
    try {
      const result = await api.put<PlatformHoldDto>(`platform/tenants/${encodeURIComponent(tenantId)}/maintenance`, { hold, message: text === '' ? null : text });
      setSaved(result);
      setHold(result.hold);
      setMessage(result.message ?? '');
      toast({ title: t(result.hold !== saved.hold ? (result.hold ? 'heldToast' : 'releasedToast') : 'savedToast'), tone: 'success' });
    } catch (e) {
      setError(isApiError(e) && e.status === 422 && /unsafe/.test(e.message) ? t('unsafe') : isApiError(e) && e.status === 422 && /too long/.test(e.message) ? t('tooLong', { max: MAX_MESSAGE }) : t('saveError'));
    } finally {
      setPending(false);
    }
  };

  return (
    <Card>
      {header}
      <CardContent>
        <form noValidate className="grid gap-6" onSubmit={(e) => { e.preventDefault(); void submit(); }}>
          <Switch id={`${uid}-hold`} checked={hold} label={t('toggle')} aria-describedby={`${uid}-hold-help`} onCheckedChange={(v) => { setHold(v); setError(null); }} />
          <p id={`${uid}-hold-help`} className="text-sm text-fg-muted">{t('toggleHelp')}</p>
          <Field htmlFor={`${uid}-message`} label={t('messageLabel')} help={t('messageHelp', { max: MAX_MESSAGE })} error={fieldError}>
            <Textarea id={`${uid}-message`} rows={4} value={message} onChange={(e) => { setMessage(e.target.value); setError(null); }} />
            <p className="text-right text-xs text-fg-muted">{t('counter', { count: codePoints(message), max: MAX_MESSAGE })}</p>
          </Field>
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <div><Button type="submit" loading={pending} disabled={!dirty || pending || !!fieldError}>{pending ? t('saving') : t('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
