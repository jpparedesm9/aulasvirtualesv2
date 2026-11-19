'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, Dialog, DialogContent, DialogFooter, EmptyState, Field, Select, Skeleton, Table, TableBody,
  TableCell, TableHead, TableHeader, TableRow, Textarea, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useDiscardInboxEvent, useLinkInboxEvent, usePagoPluxInbox, useReleaseInboxIntent } from '@/lib/platform-pagoplux/hooks';
import { pagoPluxInboxKey } from '@/lib/platform-pagoplux/keys';
import {
  NOTE_MAX, PAGOPLUX_PAID_STATE, type InboxCandidate, type InboxEvent, type InboxIntent, type PagoPluxInbox,
} from '@/lib/platform-pagoplux/types';
import { checkFreeText } from '@/lib/platform-withdrawals/validate';

type Translate = ReturnType<typeof useTranslations>;
const SEPARATOR = ' · ';

/**
 * Bandeja «PagoPlux» del portal (spec 2026-11-18 §8): avisos de pago sin pedido, pedidos en revisión y, solo para leer, pedidos
 * atascados (reclamados sin aviso o liquidándose sin terminar) y avisos con un estado distinto de PAGADO, más los que llegaron con
 * credenciales válidas pero ilegibles (cuarentena), con resalte si su pedido ya está cobrado. Una persona decide cada caso: vincular el
 * aviso a su pedido (el backend revalida el importe y liquida), descartarlo con una nota o liberar la transacción de un pedido que tomó la
 * de otro pagador. Solo muestra los campos que devuelve el API (nunca datos del pagador). Un fallo de carga muestra el error con reintento,
 * nunca el texto de «bandeja vacía».
 */
export function InboxView({ initial }: { initial: PagoPluxInbox }) {
  const t = useTranslations('platformPagoPluxInbox');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const qc = useQueryClient();
  const query = usePagoPluxInbox(initial);
  const link = useLinkInboxEvent();
  const discard = useDiscardInboxEvent();
  const release = useReleaseInboxIntent();
  const [linking, setLinking] = useState<InboxEvent | null>(null);
  const [discarding, setDiscarding] = useState<InboxEvent | null>(null);
  const [releasing, setReleasing] = useState<InboxIntent | null>(null);
  const data = query.data;
  const usd = (cents: number) => formatUsd(cents, locale);
  const when = (iso: string) => f.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' });
  /** Un 409 (o un fallo a medias) significa que la bandeja ya cambió: se vuelve a leer para que no muestre lo ya tratado. */
  const refresh = () => { void qc.invalidateQueries({ queryKey: pagoPluxInboxKey }); };

  const submitLink = async (event: InboxEvent, intentId: string) => {
    try {
      const result = await link.mutateAsync({ eventId: event.id, intentId });
      toast(result?.status === 'PAID' ? { title: t('linkedPaid'), tone: 'success' } : { title: t('linkedOther', { status: result?.status ?? '' }), tone: 'info' });
      setLinking(null);
    } catch (e) {
      refresh();
      throw e;
    }
  };
  const submitDiscard = async (event: InboxEvent, note: string) => {
    try {
      await discard.mutateAsync({ eventId: event.id, note });
      toast({ title: t('discarded'), tone: 'success' });
      setDiscarding(null);
    } catch (e) {
      refresh();
      throw e;
    }
  };
  const confirmRelease = async () => {
    if (!releasing) return;
    await release.mutateAsync(releasing.id);
    toast({ title: t('released'), tone: 'success' });
    setReleasing(null);
  };
  const onReleaseError = (e: unknown) => {
    if (isApiError(e) && (e.status === 409 || e.status === 404)) {
      // el pedido ya no está en revisión o ya no tiene transacción: la acción no aplica, se cierra y la bandeja se corrige sola
      setReleasing(null);
      refresh();
      toast({ title: t('errReleaseConflict'), tone: 'danger' });
      return;
    }
    toast({ title: isApiError(e) && e.status === 429 ? te('rateLimited') : te('generic'), tone: 'danger' });
  };

  if (query.isError) {
    return (
      <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => { void query.refetch(); }}>{tc('retry')}</Button>}>
        {isApiError(query.error) && (query.error.status === 429 || query.error.code === 'RATE_LIMITED') ? te('rateLimited') : t('loadError')}
      </Alert>
    );
  }
  if (!data) {
    return (
      <div role="status" aria-busy="true" className="grid gap-4">
        <span className="sr-only">{tc('loading')}</span>
        {Array.from({ length: 4 }, (_, i) => <Skeleton key={i} variant="rect" className="h-11" />)}
      </div>
    );
  }
  // un backend anterior al cambio aún no manda la lista: el resto de la bandeja se ve igual
  const otherStates = data.otherStates ?? [];
  if (data.events.length === 0 && data.intents.length === 0 && data.stuck.length === 0 && otherStates.length === 0) {
    return <EmptyState illustration="success" title={t('empty')} description={t('emptyBody')} />;
  }

  return (
    <div className="grid gap-9">
      <section aria-labelledby="pp-inbox-events" className="grid gap-5">
        <div className="grid gap-2">
          <h2 id="pp-inbox-events" className="text-lg font-semibold tracking-tight text-fg-primary">{t('eventsTitle')}</h2>
          <p className="text-sm text-fg-muted">{t('eventsDescription')}</p>
        </div>
        {data.events.length === 0 ? <p className="text-sm text-fg-muted">{t('eventsEmpty')}</p> : (
          <Table aria-labelledby="pp-inbox-events">
            <TableHeader>
              <TableRow>
                <TableHead>{t('colTransaction')}</TableHead><TableHead>{t('colAmount')}</TableHead><TableHead>{t('colState')}</TableHead>
                <TableHead>{t('colCard')}</TableHead><TableHead>{t('colDate')}</TableHead>
                <TableHead><span className="sr-only">{t('colActions')}</span></TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {data.events.map((e) => (
                <TableRow key={e.id}>
                  <TableCell rowHeader className="font-mono text-xs">{e.transactionId}</TableCell>
                  <TableCell className="tabular-nums">{usd(e.amountCents)}</TableCell>
                  <TableCell>
                    <Badge tone={e.state === PAGOPLUX_PAID_STATE ? 'success' : 'neutral'}>{e.state}</Badge>
                    {e.note ? <span className="block text-xs text-fg-muted">{e.note}</span> : null}
                  </TableCell>
                  <TableCell>{e.cardIssuer ?? '—'}</TableCell>
                  <TableCell>{when(e.paidAt ?? e.receivedAt)}</TableCell>
                  <TableCell>
                    <div className="flex flex-wrap justify-end gap-3">
                      {e.state === PAGOPLUX_PAID_STATE ? (
                        <Button variant="secondary" size="sm" onClick={() => setLinking(e)}>{t('link')}<span className="sr-only"> {e.transactionId}</span></Button>
                      ) : null}
                      <Button variant="secondary" size="sm" onClick={() => setDiscarding(e)}>{t('discard')}<span className="sr-only"> {e.transactionId}</span></Button>
                    </div>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </section>

      <section aria-labelledby="pp-inbox-intents" className="grid gap-5">
        <div className="grid gap-2">
          <h2 id="pp-inbox-intents" className="text-lg font-semibold tracking-tight text-fg-primary">{t('intentsTitle')}</h2>
          <p className="text-sm text-fg-muted">{t('intentsDescription')}</p>
        </div>
        {data.intents.length === 0 ? <p className="text-sm text-fg-muted">{t('intentsEmpty')}</p> : (
          <Table aria-labelledby="pp-inbox-intents">
            <TableHeader>
              <TableRow>
                <TableHead>{t('colReference')}</TableHead><TableHead>{t('colPurpose')}</TableHead><TableHead>{t('colAmount')}</TableHead>
                <TableHead>{t('colTenant')}</TableHead><TableHead>{t('colNote')}</TableHead>
                <TableHead><span className="sr-only">{t('colActions')}</span></TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {data.intents.map((i) => (
                <TableRow key={i.id}>
                  <TableCell rowHeader className="font-mono text-xs">{i.purposeRef ?? '—'}</TableCell>
                  <TableCell>{t(`purposes.${i.purpose}`)}</TableCell>
                  <TableCell className="tabular-nums">{usd(i.amountCents)}</TableCell>
                  <TableCell>{i.tenantSlug ? <span className="font-mono text-xs">{i.tenantSlug}</span> : <span className="text-fg-muted">{t('tenantGone')}</span>}</TableCell>
                  <TableCell className="font-mono text-xs">{i.note ?? '—'}</TableCell>
                  <TableCell>
                    <div className="flex justify-end">
                      {i.transactionId ? (
                        <Button variant="secondary" size="sm" onClick={() => setReleasing(i)}>{t('release')}<span className="sr-only"> {i.purposeRef ?? i.id}</span></Button>
                      ) : null}
                    </div>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </section>

      <section aria-labelledby="pp-inbox-stuck" className="grid gap-5">
        <div className="grid gap-2">
          <h2 id="pp-inbox-stuck" className="text-lg font-semibold tracking-tight text-fg-primary">{t('stuckTitle')}</h2>
          <p className="text-sm text-fg-muted">{t('stuckDescription')}</p>
        </div>
        {data.stuck.length === 0 ? <p className="text-sm text-fg-muted">{t('stuckEmpty')}</p> : (
          <Table aria-labelledby="pp-inbox-stuck">
            <TableHeader>
              <TableRow>
                <TableHead>{t('colReference')}</TableHead><TableHead>{t('colPurpose')}</TableHead><TableHead>{t('colAmount')}</TableHead>
                <TableHead>{t('colTenant')}</TableHead><TableHead>{t('colState')}</TableHead><TableHead>{t('colSince')}</TableHead>
                <TableHead>{t('colNote')}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {data.stuck.map((i) => (
                <TableRow key={i.id}>
                  <TableCell rowHeader className="font-mono text-xs">{i.purposeRef ?? '—'}</TableCell>
                  <TableCell>{t(`purposes.${i.purpose}`)}</TableCell>
                  <TableCell className="tabular-nums">{usd(i.amountCents)}</TableCell>
                  <TableCell>{i.tenantSlug ? <span className="font-mono text-xs">{i.tenantSlug}</span> : <span className="text-fg-muted">{t('tenantGone')}</span>}</TableCell>
                  <TableCell><Badge tone="warning">{t(`statuses.${i.status}`)}</Badge></TableCell>
                  <TableCell>{when(i.since)}</TableCell>
                  <TableCell className="font-mono text-xs">{i.note ?? '—'}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </section>

      <section aria-labelledby="pp-inbox-other" className="grid gap-5">
        <div className="grid gap-2">
          <h2 id="pp-inbox-other" className="text-lg font-semibold tracking-tight text-fg-primary">{t('otherTitle')}</h2>
          <p className="text-sm text-fg-muted">{t('otherDescription')}</p>
        </div>
        {otherStates.length === 0 ? <p className="text-sm text-fg-muted">{t('otherEmpty')}</p> : (
          <Table aria-labelledby="pp-inbox-other">
            <TableHeader>
              <TableRow>
                <TableHead>{t('colTransaction')}</TableHead><TableHead>{t('colAmount')}</TableHead><TableHead>{t('colState')}</TableHead>
                <TableHead>{t('colKind')}</TableHead><TableHead>{t('colNote')}</TableHead><TableHead>{t('colOrder')}</TableHead><TableHead>{t('colDate')}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {otherStates.map((n) => (
                <TableRow key={`${n.kind}-${n.id}`}>
                  <TableCell rowHeader className="font-mono text-xs">{n.transactionId ?? <span className="font-sans text-fg-muted">{t('noTransaction')}</span>}</TableCell>
                  <TableCell className="tabular-nums">{n.amountCents === null ? '—' : usd(n.amountCents)}</TableCell>
                  <TableCell>{n.state ? <Badge tone="neutral">{n.state}</Badge> : '—'}</TableCell>
                  <TableCell><Badge tone={n.kind === 'QUARANTINE' ? 'warning' : 'neutral'}>{t(`kinds.${n.kind}`)}</Badge></TableCell>
                  <TableCell>
                    {n.reason ? <span className="block">{t(`reasons.${n.reason}`)}</span> : '—'}
                    {n.failingFields && n.failingFields.length > 0 ? (
                      <span className="block font-mono text-xs text-fg-muted">{t('failingFields', { fields: n.failingFields.join(', ') })}</span>
                    ) : null}
                  </TableCell>
                  <TableCell>
                    {n.intentStatus ? (
                      <>
                        <Badge tone={n.intentPaid ? 'danger' : 'neutral'} dot={n.intentPaid}>{t(`statuses.${n.intentStatus}`)}</Badge>
                        {n.intentPaid ? <span className="mt-2 block text-xs font-medium text-status-danger-fg">{t('paidOrderWarning')}</span> : null}
                      </>
                    ) : n.kind === 'QUARANTINE' && n.state === PAGOPLUX_PAID_STATE ? (
                      // el aviso de pago que no se pudo leer ni aplicar (PagoPlux recibió un 200 y no reintenta): el rastro más probable de un cobro sin asentar
                      <>
                        <Badge tone="danger" dot>{t('unappliedBadge')}</Badge>
                        <span className="mt-2 block text-xs font-medium text-status-danger-fg">{t('unappliedPayment')}</span>
                      </>
                    ) : <span className="text-fg-muted">{n.kind === 'EVENT' ? t('noOrder') : '—'}</span>}
                  </TableCell>
                  <TableCell>{when(n.receivedAt)}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </section>

      <Dialog open={linking !== null} onOpenChange={(o) => { if (!o && !link.isPending) setLinking(null); }}>
        {linking ? (
          <LinkDialogContent event={linking} intents={data.intents} amount={usd(linking.amountCents)} pending={link.isPending} when={when}
            onSubmit={(intentId) => submitLink(linking, intentId)} onCancel={() => setLinking(null)} />
        ) : null}
      </Dialog>
      <Dialog open={discarding !== null} onOpenChange={(o) => { if (!o && !discard.isPending) setDiscarding(null); }}>
        {discarding ? (
          <DiscardDialogContent event={discarding} amount={usd(discarding.amountCents)} pending={discard.isPending}
            onSubmit={(note) => submitDiscard(discarding, note)} onCancel={() => setDiscarding(null)} />
        ) : null}
      </Dialog>
      <AlertDialog open={releasing !== null} onOpenChange={(o) => { if (!o) setReleasing(null); }}>
        {releasing ? (
          <AlertDialogContent title={t('releaseTitle')} description={t('releaseBody', { transaction: releasing.transactionId ?? '', reference: releasing.purposeRef ?? releasing.id })}
            confirmLabel={t('release')} cancelLabel={tc('cancel')} onConfirm={confirmRelease} onError={onReleaseError} />
        ) : null}
      </AlertDialog>
    </div>
  );
}

/** Mensaje en el propio diálogo de lo que falló al llamar al backend (`link`/`discard`); `conflict` es el texto del 409 (o del 404: ya no existe). */
function failureMessage(e: unknown, te: Translate, conflict: string): string {
  if (!isApiError(e)) return te('network');
  if (e.status === 409 || e.status === 404) return conflict;
  if (e.status === 429) return te('rateLimited');
  return te('generic');
}

interface LinkDialogProps {
  event: InboxEvent; intents: InboxIntent[]; amount: string; pending: boolean; when: (iso: string) => string;
  onSubmit: (intentId: string) => Promise<void>; onCancel: () => void;
}

/**
 * «Vincular a pedido»: solo se ofrecen los pedidos que el backend puede aceptar (`PaymentIntentStore.assignTransaction`): los candidatos que
 * el backend calcula para el aviso (mismo importe, abiertos —pendientes, reclamados, caducados o en revisión—, sin otra transacción y
 * creados antes del pago) más los pedidos en revisión por el mismo importe y SIN otra transacción (la propia del aviso también vale), sin
 * repetir ninguno. Un pedido que ya tiene otra transacción siempre da 409; se vuelve vinculable con «Liberar». El backend revalida
 * igualmente. El estado se reinicia en cada apertura porque el contenido se monta al abrir.
 */
function LinkDialogContent({ event, intents, amount, pending, when, onSubmit, onCancel }: LinkDialogProps) {
  const t = useTranslations('platformPagoPluxInbox');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const [intentId, setIntentId] = useState('');
  const [error, setError] = useState<string | null>(null);
  const reviewable = intents.filter((i) => i.amountCents === event.amountCents && (i.transactionId === null || i.transactionId === event.transactionId));
  const candidates: (InboxCandidate | InboxIntent)[] = [...(event.candidates ?? []), ...reviewable].filter((i, n, all) => all.findIndex((x) => x.id === i.id) === n);
  const label = (i: InboxCandidate | InboxIntent) =>
    [i.tenantSlug ?? t('tenantGone'), t(`purposes.${i.purpose}`), i.purposeRef, t(`statuses.${i.status}`), when(i.createdAt)].filter(Boolean).join(SEPARATOR);
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!intentId || pending) return;
    setError(null);
    try { await onSubmit(intentId); } catch (e) { setError(failureMessage(e, te, t('errLinkConflict'))); }
  };
  return (
    <DialogContent title={t('linkTitle')} description={t('linkBody', { transaction: event.transactionId, amount })}
      onEscapeKeyDown={(e) => { if (pending) e.preventDefault(); }} onInteractOutside={(e) => { if (pending) e.preventDefault(); }}>
      <form noValidate onSubmit={(e) => { void submit(e); }} className="grid gap-6">
        {candidates.length === 0 ? <Alert tone="warning">{t('linkNoCandidates', { amount })}</Alert> : (
          <Field htmlFor="pp-link-intent" label={t('linkIntent')} help={t('linkIntentHelp', { amount })}>
            <Select id="pp-link-intent" value={intentId} placeholder={t('linkIntentPlaceholder')} disabled={pending}
              onValueChange={(v) => { setIntentId(v); setError(null); }} options={candidates.map((i) => ({ value: i.id, label: label(i) }))} />
          </Field>
        )}
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <DialogFooter className="mt-0">
          <Button variant="secondary" disabled={pending} onClick={onCancel}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending} disabled={!intentId}>{t('linkSubmit')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}

interface DiscardDialogProps { event: InboxEvent; amount: string; pending: boolean; onSubmit: (note: string) => Promise<void>; onCancel: () => void }

/** «Descartar con nota»: la nota es obligatoria (el botón queda apagado mientras esté vacía) y se valida con las reglas del servidor. */
function DiscardDialogContent({ event, amount, pending, onSubmit, onCancel }: DiscardDialogProps) {
  const t = useTranslations('platformPagoPluxInbox');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const [note, setNote] = useState('');
  const [fieldError, setFieldError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (pending) return;
    const check = checkFreeText(note, NOTE_MAX);
    if (!check.ok) {
      setFieldError(check.error === 'required' ? t('errNoteRequired') : check.error === 'tooLong' ? t('errNoteTooLong', { max: NOTE_MAX }) : t('errNoteChars'));
      return;
    }
    setFieldError(null);
    setError(null);
    try { await onSubmit(check.value); } catch (e) { setError(failureMessage(e, te, t('errDiscardConflict'))); }
  };
  return (
    <DialogContent title={t('discardTitle')} description={t('discardBody', { transaction: event.transactionId, amount })}
      onEscapeKeyDown={(e) => { if (pending) e.preventDefault(); }} onInteractOutside={(e) => { if (pending) e.preventDefault(); }}>
      <form noValidate onSubmit={(e) => { void submit(e); }} className="grid gap-6">
        <Field htmlFor="pp-discard-note" label={t('discardNote')} help={t('discardNoteHelp', { max: NOTE_MAX })} error={fieldError ?? undefined}>
          <Textarea id="pp-discard-note" maxLength={NOTE_MAX} value={note} disabled={pending} onChange={(ev) => { setNote(ev.target.value); setFieldError(null); }} />
        </Field>
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <DialogFooter className="mt-0">
          <Button variant="secondary" disabled={pending} onClick={onCancel}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending} disabled={note.trim() === ''}>{t('discardSubmit')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}
