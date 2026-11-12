'use client';
import { Plus, X } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Badge, Button, FormMessage, IconButton, Input, RadioGroup, Switch, useToast } from '@/components/ui';
import { signInFieldErrors } from '@/lib/sign-in/api';
import { useUpdateSignIn } from '@/lib/sign-in/hooks';
import type { SignInFieldError, SignInProvider, Signup } from '@/lib/sign-in/types';

const SIGNUPS: Signup[] = ['ANYONE', 'DOMAINS', 'NONE'];
const SIGNUP_KEY = { ANYONE: 'signupAnyone', DOMAINS: 'signupDomains', NONE: 'signupNone' } as const;
const REASONS = ['required', 'too_many', 'invalid', 'wildcard', 'public_mail', 'not_available'] as const;
type Reason = (typeof REASONS)[number];

const section = 'rounded-xl bg-bg-surface p-7 ring-1 ring-inset ring-border-subtle';
const clean = (rows: string[]) => rows.map((d) => d.trim()).filter(Boolean);
/** El servidor normaliza (recorta y pasa a minúsculas) antes de validar: así se reconoce la fila de un error por dominio. */
const key = (d: string) => d.trim().toLowerCase();

/** «Inicio de sesión»: usuario y contraseña, siempre activo, y por cada proveedor externo su interruptor, quién puede crear cuenta y los dominios. */
export function SignInForm({ initial }: { initial: SignInProvider[] }) {
  const t = useTranslations('admin.signIn');
  return (
    <div className="grid max-w-2xl gap-7">
      <section aria-labelledby="sign-in-local" className={section}>
        <div className="flex flex-wrap items-center justify-between gap-4">
          <h2 id="sign-in-local" className="text-sm font-semibold text-fg-primary">{t('localTitle')}</h2>
          <Badge tone="success" dot>{t('localAlways')}</Badge>
        </div>
        <p className="mt-3 text-sm text-fg-muted">{t('localHelp')}</p>
      </section>
      {initial.map((p) => <ProviderCard key={p.provider} initial={p} />)}
    </div>
  );
}

function ProviderCard({ initial }: { initial: SignInProvider }) {
  const t = useTranslations('admin.signIn');
  const te = useTranslations('errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const update = useUpdateSignIn();
  const uid = useId();
  const provider = initial.provider;
  const name = t(`provider.${provider}`);
  const [saved, setSaved] = useState(initial);
  const [enabled, setEnabled] = useState(initial.enabled);
  const [signup, setSignup] = useState<Signup>(initial.signup);
  const [rows, setRows] = useState<string[]>(initial.domains.length ? initial.domains : ['']);
  const [errors, setErrors] = useState<SignInFieldError[]>([]);
  const [failed, setFailed] = useState(false);

  const message = (reason: string) => ((REASONS as readonly string[]).includes(reason) ? t(`errors.${reason as Reason}`) : te('generic'));
  const rowError = (d: string) => errors.find((e) => e.field === 'domains' && e.domain !== undefined && e.domain === key(d) && d.trim() !== '');
  const listError = errors.find((e) => e.field === 'domains' && e.domain === undefined);
  const signupError = errors.find((e) => e.field === 'signup');
  const providerError = errors.find((e) => e.field === 'provider' || e.field === 'enabled');

  const save = async () => {
    setFailed(false);
    const domains = clean(rows);
    // Desactivar no toca la configuración guardada; activar o cambiar manda lo del formulario. `DOMAINS` sin dominios ni se envía.
    if (enabled && signup === 'DOMAINS' && domains.length === 0) { setErrors([{ field: 'domains', reason: 'required' }]); return; }
    const input = enabled ? { enabled, signup, domains: signup === 'DOMAINS' ? domains : [] } : { enabled, signup: saved.signup, domains: saved.domains };
    try {
      const result = await update.mutateAsync({ provider, input });
      setErrors([]);
      setSaved(result);
      setEnabled(result.enabled); setSignup(result.signup); setRows(result.domains.length ? result.domains : ['']);
      toast({ title: t('saved'), tone: 'success' });
    } catch (e) {
      const fieldErrors = signInFieldErrors(e);
      setErrors(fieldErrors);
      setFailed(fieldErrors.length === 0);
    }
  };
  const setRow = (i: number, v: string) => setRows((r) => r.map((x, j) => (j === i ? v : x)));

  return (
    <section aria-labelledby={`${uid}-title`} className={section}>
      <h2 id={`${uid}-title`} className="mb-6 text-sm font-semibold text-fg-primary">{name}</h2>
      <div className="grid gap-7">
        {failed ? <Alert tone="danger">{te('generic')}</Alert> : null}
        {providerError ? <Alert tone="danger">{message(providerError.reason)}</Alert> : null}
        <div className="grid gap-3">
          <Switch id={`${uid}-enabled`} checked={enabled} onCheckedChange={setEnabled} disabled={!initial.available && !enabled} label={t('enable', { provider: name })}
            aria-describedby={initial.available ? undefined : `${uid}-unavailable`} />
          {initial.available ? null : <p id={`${uid}-unavailable`} className="text-sm text-fg-muted">{t('notAvailable')}</p>}
        </div>
        {initial.available && enabled ? (
          <>
            <div className="grid gap-4">
              <p id={`${uid}-signup`} className="text-sm font-medium text-fg-default">{t('signupLegend')}</p>
              <RadioGroup aria-labelledby={`${uid}-signup`} value={signup} onValueChange={(v) => setSignup(v as Signup)}
                options={SIGNUPS.map((s) => ({ value: s, label: t(SIGNUP_KEY[s], { provider: name }) }))} />
              {signupError ? <FormMessage tone="error">{t('signupInvalid')}</FormMessage> : null}
              <p className="text-xs text-fg-muted">{t('signupHelp')}</p>
            </div>
            {signup === 'DOMAINS' ? (
              <fieldset className="grid gap-4" aria-describedby={`${uid}-domains-help`}>
                <legend className="mb-3 text-sm font-medium text-fg-default">{t('domainsLegend')}</legend>
                <p id={`${uid}-domains-help`} className="text-xs text-fg-muted">{t('domainsHelp')}</p>
                {rows.map((d, i) => {
                  const err = rowError(d);
                  const errId = `${uid}-domain-${i}-error`;
                  return (
                    <div key={i} className="grid gap-2">
                      <div className="flex items-center gap-3">
                        <Input value={d} onChange={(e) => setRow(i, e.target.value)} aria-label={t('domainLabel', { n: i + 1 })} placeholder={t('domainPlaceholder')}
                          autoComplete="off" autoCapitalize="none" spellCheck={false} invalid={Boolean(err)} aria-describedby={err ? errId : undefined} />
                        <IconButton label={t('removeDomain', { n: i + 1 })} variant="ghost" onClick={() => setRows((r) => (r.length > 1 ? r.filter((_, j) => j !== i) : ['']))}>
                          <X className="size-icon" strokeWidth={1.75} aria-hidden />
                        </IconButton>
                      </div>
                      {err ? <FormMessage id={errId} tone="error">{message(err.reason)}</FormMessage> : null}
                    </div>
                  );
                })}
                {listError ? <FormMessage tone="error">{message(listError.reason)}</FormMessage> : null}
                <div><Button variant="secondary" size="sm" leading={<Plus className="size-icon" strokeWidth={1.75} aria-hidden />} onClick={() => setRows((r) => [...r, ''])}>{t('addDomain')}</Button></div>
              </fieldset>
            ) : null}
          </>
        ) : null}
        <div><Button loading={update.isPending} disabled={!initial.available && !saved.enabled} onClick={() => void save()}>{tc('save')}</Button></div>
      </div>
    </section>
  );
}
