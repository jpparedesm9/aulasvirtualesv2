'use client';
import { AlertTriangle } from 'lucide-react';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useId, useState, useSyncExternalStore } from 'react';
import { Alert, Badge, Button, Card, Checkbox, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, Switch, Tabs, TabsContent, TabsList, TabsTrigger, Textarea, useToast } from '@/components/ui';
import { MaintenanceScreen } from '@/components/site/maintenance-screen';
import { api } from '@/lib/api/client';
import type { MaintenanceView } from '@/lib/api/types';
import { Markdown } from '@/lib/site/markdown';
import { revalidateSite } from '@/lib/site/revalidate';
import { localeName } from '../site/properties/context';
import {
  codePoints, fromView, isDirty, mapServerError, MAX_MESSAGE, MAX_TITLE, statusOf, toBody, toInstant, validate,
  type Errors, type FormState,
} from './maintenance-model';

export interface MaintenanceFormProps { initial: MaintenanceView; defaultLocale: string; locales: readonly string[]; /** El rol del usuario tiene `tenant:maintenance:bypass`: sigue entrando durante el mantenimiento. */ canBypass: boolean }

const TONE = { inactive: 'neutral', active: 'warning', scheduled: 'info', expired: 'neutral', platform: 'danger' } as const;
const noop = () => () => undefined;
/** Falso en el servidor y en la hidratación: las fechas locales y la zona horaria solo existen en el navegador. */
const useHydrated = () => useSyncExternalStore(noop, () => true, () => false);

function useNow(everyMs = 30_000): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), everyMs);
    return () => clearInterval(id);
  }, [everyMs]);
  return now;
}

export function MaintenanceForm(props: MaintenanceFormProps) {
  // Los valores `datetime-local` dependen de la zona horaria del navegador: se pinta tras montar para no desajustar la hidratación.
  return useHydrated() ? <FormBody {...props} /> : null;
}

function FormBody({ initial, defaultLocale, locales: given, canBypass }: MaintenanceFormProps) {
  const t = useTranslations('admin.maintenance');
  const f = useFormatter();
  const uiLocale = useLocale();
  const router = useRouter();
  const { toast } = useToast();
  const uid = useId();
  const locales = given.includes(defaultLocale) ? given : [defaultLocale, ...given];
  const [saved, setSaved] = useState(initial);
  const [state, setState] = useState<FormState>(() => fromView(initial));
  const [locale, setLocale] = useState(defaultLocale);
  const [attempted, setAttempted] = useState(false);
  const [serverErrors, setServerErrors] = useState<Errors>({});
  const [general, setGeneral] = useState(false);
  const [pending, setPending] = useState(false);
  const [confirmed, setConfirmed] = useState(false);
  const now = useNow();
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;

  const edit = (patch: Partial<FormState>) => { setState((s) => ({ ...s, ...patch, ...(patch.endsAt === '' ? { showEndsAt: false } : {}) })); setServerErrors({}); setGeneral(false); setConfirmed(false); };
  const editText = (field: 'title' | 'message', value: string) => edit({ [field]: { ...state[field], [locale]: value } });

  const clientErrors = validate(state, defaultLocale, locales, attempted, saved);
  const errors: Errors = { ...serverErrors, ...clientErrors };
  const message = (key: string): string | undefined => {
    const code = errors[key];
    if (!code) return undefined;
    return t(`errors.${code}`, { max: key.startsWith('title') ? MAX_TITLE : MAX_MESSAGE });
  };
  const dirty = isDirty(state, fromView(saved), locales);
  const status = statusOf(state, saved.platformHold, now, saved);
  const statusLabel = status.kind === 'scheduled'
    ? t('status.scheduled', { date: f.dateTime(status.at, { year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', timeZone: zone, timeZoneName: 'short' }) })
    : t(`status.${status.kind}`);
  const lockout = !canBypass && statusOf(state, false, now, saved).kind === 'active';
  const needsConfirm = lockout && !confirmed;
  const hasErrors = Object.keys(validate(state, defaultLocale, locales, true, saved)).length > 0;

  const submit = async () => {
    setAttempted(true);
    if (hasErrors || pending || needsConfirm) return;
    setPending(true);
    setServerErrors({});
    setGeneral(false);
    try {
      const result = await api.put<MaintenanceView>('tenant/site/maintenance', toBody(state, locales, saved));
      setSaved(result);
      setState(fromView(result));
      setAttempted(false);
      setConfirmed(false);
      toast({ title: t('saved'), tone: 'success' });
      await revalidateSite();
      router.refresh();
    } catch (e) {
      const mapped = mapServerError(e);
      if (mapped) setServerErrors(mapped); else setGeneral(true);
    } finally {
      setPending(false);
    }
  };

  const title = state.title[locale] ?? '';
  const text = state.message[locale] ?? '';
  const endsIso = toInstant(state.endsAt, saved.endsAt);
  const fallback = (m: Record<string, string>) => (m[locale] ?? '').trim() || (m[defaultLocale] ?? '').trim();
  // Espejo del backend: durante una retención con mensaje, el público ve el título neutro y el mensaje de la plataforma, sin fin
  // estimado; sin mensaje de plataforma, los textos de la institución.
  const holdText = saved.platformHold && (saved.platformHoldMessage ?? '').trim() !== '' ? saved.platformHoldMessage! : null;
  const previewTitle = holdText !== null ? '' : fallback(state.title);
  const previewMessage = holdText ?? fallback(state.message);
  const hasEnd = state.endsAt !== '' && !clientErrors['endsAt'] && !saved.platformHold;
  const fields = (
    <div className="grid gap-6">
      <Field htmlFor={`${uid}-title`} label={t('titleLabel')} help={t('titleHelp', { max: MAX_TITLE })} error={message(`title.${locale}`)}
        required={state.enabled && locale === defaultLocale}>
        <Input id={`${uid}-title`} lang={locale} value={title} onChange={(e) => editText('title', e.target.value)} />
      </Field>
      <Field htmlFor={`${uid}-message`} label={t('messageLabel')} help={t('messageHelp')} error={message(`message.${locale}`)}
        required={state.enabled && locale === defaultLocale}>
        <Textarea id={`${uid}-message`} lang={locale} rows={6} value={text} onChange={(e) => editText('message', e.target.value)} />
        <p className="text-right text-xs text-fg-muted">{t('counter', { count: codePoints(text), max: MAX_MESSAGE })}</p>
      </Field>
    </div>
  );
  const hasLocaleError = (code: string) => Object.keys(errors).some((k) => k.endsWith(`.${code}`));

  return (
    <div className="grid gap-7 lg:grid-cols-2 lg:items-start">
      <form noValidate className="grid gap-7" onSubmit={(e) => { e.preventDefault(); void submit(); }}>
        <Card>
          <CardHeader>
            <div className="flex flex-wrap items-center justify-between gap-4">
              <CardTitle>{t('statusLabel')}</CardTitle>
              <Badge tone={TONE[status.kind]} dot data-testid="maintenance-status">{statusLabel}</Badge>
            </div>
            <CardDescription>{t('enableHelp')}</CardDescription>
          </CardHeader>
          <CardContent className="grid gap-5">
            {saved.platformHold ? (
              <Alert tone="warning">
                <p id={`${uid}-hold`}>{t('platformHoldNotice')}</p>
                {saved.platformHoldMessage ? (
                  <div className="mt-3 border-l-2 border-border-default pl-5">
                    <p className="text-xs font-medium">{t('platformHoldMessage')}</p>
                    <Markdown source={saved.platformHoldMessage} locale={uiLocale} className="text-sm" />
                  </div>
                ) : null}
              </Alert>
            ) : null}
            {canBypass ? <p className="text-sm text-fg-muted">{t('bypassInfo')}</p> : null}
            {lockout ? (
              <Alert tone="warning">
                <p>{t('lockoutWarning')}</p>
                <Checkbox id={`${uid}-confirm`} checked={confirmed} onCheckedChange={setConfirmed} label={t('lockoutConfirm')} className="mt-3" />
              </Alert>
            ) : null}
            <Switch id={`${uid}-enabled`} checked={state.enabled} disabled={saved.platformHold} label={t('enable')} aria-describedby={saved.platformHold ? `${uid}-hold` : undefined}
              onCheckedChange={(v) => edit({ enabled: v })} />
          </CardContent>
        </Card>

        <Card>
          <CardHeader><CardTitle>{t('textsTitle')}</CardTitle></CardHeader>
          <CardContent>
            {locales.length < 2 ? fields : (
              <Tabs value={locale} onValueChange={setLocale}>
                <TabsList aria-label={t('localeTabs')}>
                  {locales.map((code) => (
                    <TabsTrigger key={code} value={code} lang={code} className="gap-3">
                      {localeName(code)}
                      {hasLocaleError(code) ? <><AlertTriangle aria-hidden strokeWidth={1.75} className="size-icon text-status-danger-fg" /><span className="sr-only">{t('localeMissing')}</span></> : null}
                    </TabsTrigger>
                  ))}
                </TabsList>
                <TabsContent value={locale}>{fields}</TabsContent>
              </Tabs>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader><CardTitle>{t('scheduleTitle')}</CardTitle><CardDescription>{t('scheduleHelp', { zone })}</CardDescription></CardHeader>
          <CardContent className="grid gap-6">
            <div className="grid gap-6 sm:grid-cols-2">
              <Field htmlFor={`${uid}-starts`} label={t('startsAt', { zone })} error={message('startsAt')}>
                <Input id={`${uid}-starts`} type="datetime-local" value={state.startsAt} onChange={(e) => edit({ startsAt: e.target.value })} />
              </Field>
              <Field htmlFor={`${uid}-ends`} label={t('endsAt', { zone })} error={message('endsAt')}>
                <Input id={`${uid}-ends`} type="datetime-local" value={state.endsAt} onChange={(e) => edit({ endsAt: e.target.value })} />
              </Field>
            </div>
            <div className="grid gap-3">
              <Switch id={`${uid}-show`} checked={state.showEndsAt} disabled={state.endsAt === ''} label={t('showEndsAt')}
                aria-describedby={`${uid}-show-help`} onCheckedChange={(v) => edit({ showEndsAt: v })} />
              <p id={`${uid}-show-help`} className="text-xs text-fg-muted">{state.endsAt === '' ? t('showEndsAtNeedsEnd') : t('showEndsAtHelp')}</p>
            </div>
          </CardContent>
        </Card>

        {general ? <Alert tone="danger">{t('errors.generic')}</Alert> : null}
        {attempted && Object.keys(clientErrors).length > 0 ? <Alert tone="danger">{t('review')}</Alert> : null}
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending} disabled={!dirty || pending || needsConfirm}>{pending ? t('saving') : t('save')}</Button>
          {!dirty && !pending ? <span className="text-xs text-fg-muted">{t('unchanged')}</span> : null}
        </div>
      </form>

      <section aria-label={t('previewTitle')} className="grid gap-4 lg:sticky lg:top-[calc(var(--topbar-height)+var(--spacing-8))]">
        <div><h2 className="text-base font-semibold tracking-tight text-fg-primary">{t('previewTitle')}</h2><p className="mt-1 text-sm text-fg-muted">{t('previewHelp')}</p></div>
        {/* La vista previa es inerte: ni se puede enfocar ni navegar (el botón «Comprobar de nuevo» es un enlace a «/»). */}
        <div inert onClickCapture={(e) => { if ((e.target as HTMLElement).closest('a')) e.preventDefault(); }}
          className="overflow-hidden rounded-xl bg-bg-surface ring-1 ring-inset ring-border-subtle">
          <MaintenanceScreen title={previewTitle} message={previewMessage} endsAt={state.showEndsAt && hasEnd ? endsIso : null} />
        </div>
      </section>
    </div>
  );
}
