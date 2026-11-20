'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useState, type FormEvent, type ReactNode } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, Dialog, DialogContent, DialogFooter, EmptyState, Field, Input, Select, Skeleton, Table,
  TableBody, TableCell, TableHead, TableHeader, TableRow, Textarea, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd, parseUsdToCents } from '@/lib/billing/money';
import { centsToUsd } from '@/lib/platform-billing/format';
import {
  useAnnulRegisteredNotice, useDiscardInboxEvent, useDiscardQuarantineNotice, useLinkInboxEvent, usePagoPluxInbox, useRegisterQuarantineNotice,
  useReleaseInboxIntent, useSendIntentToReview,
} from '@/lib/platform-pagoplux/hooks';
import { pagoPluxInboxKey } from '@/lib/platform-pagoplux/keys';
import {
  AMOUNT_CENTS_MAX, NOTE_MAX, PAGOPLUX_PAID_STATE, TRANSACTION_ID_MAX, type InboxCandidate, type InboxEvent, type InboxIntent, type OtherStateNotice,
  type PagoPluxInbox, type RegisterNoticeBody, type StuckIntent,
} from '@/lib/platform-pagoplux/types';
import { checkFreeText, type FreeTextResult } from '@/lib/platform-withdrawals/validate';

type Translate = ReturnType<typeof useTranslations>;
const SEPARATOR = ' · ';

/**
 * Bandeja «PagoPlux» del portal (spec 2026-11-18 §8): avisos de pago sin pedido, pedidos en revisión, pedidos atascados (reclamados sin aviso
 * o liquidándose sin terminar) y avisos con un estado distinto de PAGADO, más los que llegaron con credenciales válidas pero ilegibles
 * (cuarentena), con resalte si su pedido ya está cobrado. Una persona decide cada caso: vincular el aviso a su pedido (el backend revalida el
 * importe y liquida), descartarlo con una nota, liberar la transacción de un pedido que tomó la de otro pagador, registrar como aviso sin
 * casar un PAGADO de cuarentena (con el id y el importe que ella confirma en el panel de PagoPlux; no liquida nada), deshacer ese registro con
 * «Anular registro» si se tecleó mal (borra el aviso y devuelve su fila a «Avisos con otro estado»), descartar con una nota cualquier fila de
 * cuarentena que no corresponde a un cobro real o mandar a revisión un pedido reclamado que se quedó sin aviso (deja de bloquear pagos nuevos,
 * conserva su transacción). Ninguna de esas acciones da acceso por sí sola: solo «Vincular» liquida. Solo muestra los campos que devuelve el
 * API (nunca datos del pagador). Un fallo de carga muestra el error con reintento, nunca el texto de «bandeja vacía».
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
  const register = useRegisterQuarantineNotice();
  const review = useSendIntentToReview();
  const discardQuarantine = useDiscardQuarantineNotice();
  const annul = useAnnulRegisteredNotice();
  const [linking, setLinking] = useState<InboxEvent | null>(null);
  const [discarding, setDiscarding] = useState<InboxEvent | null>(null);
  const [releasing, setReleasing] = useState<InboxIntent | null>(null);
  const [registering, setRegistering] = useState<OtherStateNotice | null>(null);
  const [reviewing, setReviewing] = useState<StuckIntent | null>(null);
  const [discardingQuarantine, setDiscardingQuarantine] = useState<OtherStateNotice | null>(null);
  const [annulling, setAnnulling] = useState<InboxEvent | null>(null);
  const data = query.data;
  const usd = (cents: number) => formatUsd(cents, locale);
  const when = (iso: string) => f.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' });
  /** Cómo se nombra una fila de «Avisos con otro estado» en el texto oculto de sus botones: su transacción o, si no se pudo leer, «Sin transacción». */
  const noticeName = (n: OtherStateNotice) => n.transactionId ?? t('noTransaction');
  /** Un 409 (o un fallo a medias) significa que la bandeja ya cambió: se vuelve a leer para que no muestre lo ya tratado. */
  const refresh = () => { void qc.invalidateQueries({ queryKey: pagoPluxInboxKey }); };
  /** Un 422 (un dato mal tecleado) no cambia la bandeja: se corrige en el diálogo sin releerla; cualquier otro fallo sí puede haberla cambiado. */
  const refreshUnlessRejected = (e: unknown) => { if (!(isApiError(e) && e.status === 422)) refresh(); };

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
  const submitRegister = async (notice: OtherStateNotice, body: RegisterNoticeBody) => {
    try {
      const result = await register.mutateAsync({ noticeId: notice.id, ...body });
      // `created = false`: esa transacción ya tenía un aviso PAGADO; no se duplicó y la fila se resolvió igual, y la persona debe saberlo
      toast(result?.created === false ? { title: t('registeredExisting'), tone: 'info' } : { title: t('registered'), tone: 'success' });
      setRegistering(null);
    } catch (e) {
      refreshUnlessRejected(e);
      throw e;
    }
  };
  const submitDiscardQuarantine = async (notice: OtherStateNotice, note: string) => {
    try {
      await discardQuarantine.mutateAsync({ noticeId: notice.id, note });
      toast({ title: t('discardQuarantined'), tone: 'success' });
      setDiscardingQuarantine(null);
    } catch (e) {
      // 409 (ya resuelta) y 404 (ya no existe) llegan al diálogo como mensaje: la bandeja ya cambió y se relee
      refreshUnlessRejected(e);
      throw e;
    }
  };
  const submitReview = async (intent: StuckIntent, note: string) => {
    try {
      await review.mutateAsync({ intentId: intent.id, note });
      toast({ title: t('sentToReview'), tone: 'success' });
      setReviewing(null);
    } catch (e) {
      if (isApiError(e) && (e.status === 409 || e.status === 404)) {
        // el pedido ya no es un reclamado atascado (llegó su aviso, se está liquidando, ya está en revisión...): la acción no aplica, se cierra y la bandeja se corrige sola
        setReviewing(null);
        refresh();
        toast({ title: t('errReviewConflict'), tone: 'danger' });
        return;
      }
      refreshUnlessRejected(e);
      throw e;
    }
  };
  const confirmRelease = async () => {
    if (!releasing) return;
    await release.mutateAsync(releasing.id);
    toast({ title: t('released'), tone: 'success' });
    setReleasing(null);
  };
  const confirmAnnul = async () => {
    if (!annulling) return;
    await annul.mutateAsync(annulling.id);
    toast({ title: t('annulled'), tone: 'success' });
    setAnnulling(null);
  };
  /** Fallo de una confirmación sin campos (liberar, anular): un 409/404 significa que la acción ya no aplica, se cierra, se avisa y la bandeja se corrige sola; el resto deja el diálogo abierto con un aviso. */
  const onConfirmError = (e: unknown, close: () => void, conflict: string) => {
    if (isApiError(e) && (e.status === 409 || e.status === 404)) {
      close();
      refresh();
      toast({ title: conflict, tone: 'danger' });
      return;
    }
    toast({ title: isApiError(e) && e.status === 429 ? te('rateLimited') : te('generic'), tone: 'danger' });
  };
  // liberar: el pedido ya no está en revisión o ya no tiene transacción; anular: el aviso ya no existe (otra persona lo anuló) o no se puede anular (vinculado, cerrado, real o sin fila de origen)
  const onReleaseError = (e: unknown) => onConfirmError(e, () => setReleasing(null), t('errReleaseConflict'));
  const onAnnulError = (e: unknown) => onConfirmError(e, () => setAnnulling(null), t('errAnnulConflict'));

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
                      {e.registered ? (
                        // un aviso registrado a mano no se descarta (el backend responde 409): se anula y la fila se registra de nuevo con los datos correctos
                        <Button variant="secondary" size="sm" onClick={() => setAnnulling(e)}>{t('annul')}<span className="sr-only"> {e.transactionId}</span></Button>
                      ) : (
                        <Button variant="secondary" size="sm" onClick={() => setDiscarding(e)}>{t('discard')}<span className="sr-only"> {e.transactionId}</span></Button>
                      )}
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
                <TableHead><span className="sr-only">{t('colActions')}</span></TableHead>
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
                  <TableCell>
                    <div className="flex justify-end">
                      {/* solo un reclamado sin aviso: uno que se está liquidando o ya pagado nunca retrocede (el backend responde 409) */}
                      {i.status === 'CLAIMED' ? (
                        <Button variant="secondary" size="sm" onClick={() => setReviewing(i)}>{t('sendToReview')}<span className="sr-only"> {i.purposeRef ?? i.id}</span></Button>
                      ) : null}
                    </div>
                  </TableCell>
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
                <TableHead><span className="sr-only">{t('colActions')}</span></TableHead>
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
                  <TableCell>
                    <div className="flex flex-wrap justify-end gap-3">
                      {/* solo el PAGADO de cuarentena: el único rastro de un cobro que no se aplicó; un aviso guardado ya está en «Avisos sin casar» o casado */}
                      {n.kind === 'QUARANTINE' && n.state === PAGOPLUX_PAID_STATE ? (
                        <Button variant="secondary" size="sm" onClick={() => setRegistering(n)}>{t('register')}<span className="sr-only"> {noticeName(n)}</span></Button>
                      ) : null}
                      {/* toda fila de cuarentena, sea cual sea su estado o su motivo, se puede cerrar con una nota; un aviso guardado no tiene acción aquí */}
                      {n.kind === 'QUARANTINE' ? (
                        <Button variant="secondary" size="sm" onClick={() => setDiscardingQuarantine(n)}>{t('discard')}<span className="sr-only"> {noticeName(n)}</span></Button>
                      ) : null}
                    </div>
                  </TableCell>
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
      <Dialog open={registering !== null} onOpenChange={(o) => { if (!o && !register.isPending) setRegistering(null); }}>
        {registering ? (
          <RegisterDialogContent notice={registering} pending={register.isPending}
            onSubmit={(body) => submitRegister(registering, body)} onCancel={() => setRegistering(null)} />
        ) : null}
      </Dialog>
      <Dialog open={discardingQuarantine !== null} onOpenChange={(o) => { if (!o && !discardQuarantine.isPending) setDiscardingQuarantine(null); }}>
        {discardingQuarantine ? (
          <DiscardQuarantineDialogContent notice={discardingQuarantine} pending={discardQuarantine.isPending}
            onSubmit={(note) => submitDiscardQuarantine(discardingQuarantine, note)} onCancel={() => setDiscardingQuarantine(null)} />
        ) : null}
      </Dialog>
      <Dialog open={reviewing !== null} onOpenChange={(o) => { if (!o && !review.isPending) setReviewing(null); }}>
        {reviewing ? (
          <ReviewDialogContent intent={reviewing} amount={usd(reviewing.amountCents)} pending={review.isPending}
            onSubmit={(note) => submitReview(reviewing, note)} onCancel={() => setReviewing(null)} />
        ) : null}
      </Dialog>
      <AlertDialog open={annulling !== null} onOpenChange={(o) => { if (!o) setAnnulling(null); }}>
        {annulling ? (
          <AlertDialogContent title={t('annulTitle')} description={t('annulBody', { transaction: annulling.transactionId, amount: usd(annulling.amountCents) })}
            confirmLabel={t('annul')} cancelLabel={tc('cancel')} onConfirm={confirmAnnul} onError={onAnnulError} />
        ) : null}
      </AlertDialog>
      <AlertDialog open={releasing !== null} onOpenChange={(o) => { if (!o) setReleasing(null); }}>
        {releasing ? (
          <AlertDialogContent title={t('releaseTitle')} description={t('releaseBody', { transaction: releasing.transactionId ?? '', reference: releasing.purposeRef ?? releasing.id })}
            confirmLabel={t('release')} cancelLabel={tc('cancel')} onConfirm={confirmRelease} onError={onReleaseError} />
        ) : null}
      </AlertDialog>
    </div>
  );
}

/** Mensaje en el propio diálogo de lo que falló al llamar al backend (vincular, descartar un aviso o una fila de cuarentena, registrar, enviar a revisión); `conflict` es el texto del 409 (o del 404: ya no existe). */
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

/** Mensaje por campo de lo que `checkFreeText` rechazó en una nota (las mismas reglas del servidor). */
function noteProblem(check: Extract<FreeTextResult, { ok: false }>, t: Translate): string {
  return check.error === 'required' ? t('errNoteRequired') : check.error === 'tooLong' ? t('errNoteTooLong', { max: NOTE_MAX }) : t('errNoteChars');
}

interface NoteDialogProps {
  /** Prefijo de los `id` del campo (cada diálogo tiene el suyo: el lector de pantalla y las pruebas lo distinguen). */
  idPrefix: string; title: string; description: string; label: string; help: string; submitLabel: string;
  /** Texto del 409/404 que se muestra en el propio diálogo. */
  conflict: string;
  /** Aviso adicional sobre el formulario (cuándo usar la acción) y su tono (`warning` para lo que puede dejar un cobro sin traza). */
  hint?: ReactNode; hintTone?: 'info' | 'warning';
  pending: boolean; onSubmit: (note: string) => Promise<void>; onCancel: () => void;
}

/**
 * Diálogo de una acción que pide solo una nota («Descartar» un aviso o una fila de cuarentena y «Enviar a revisión»): la nota es obligatoria
 * (el botón queda apagado mientras esté vacía) y se valida con las reglas del servidor antes de enviar. El estado se reinicia en cada apertura
 * porque el contenido se monta al abrir; Escape y el clic fuera no lo cierran mientras envía.
 */
function NoteDialogContent({ idPrefix, title, description, label, help, submitLabel, conflict, hint, hintTone = 'info', pending, onSubmit, onCancel }: NoteDialogProps) {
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
      setFieldError(noteProblem(check, t));
      return;
    }
    setFieldError(null);
    setError(null);
    try { await onSubmit(check.value); } catch (e) { setError(failureMessage(e, te, conflict)); }
  };
  return (
    <DialogContent title={title} description={description}
      onEscapeKeyDown={(e) => { if (pending) e.preventDefault(); }} onInteractOutside={(e) => { if (pending) e.preventDefault(); }}>
      <form noValidate onSubmit={(e) => { void submit(e); }} className="grid gap-6">
        {hint ? <Alert tone={hintTone}>{hint}</Alert> : null}
        <Field htmlFor={`${idPrefix}-note`} label={label} help={help} error={fieldError ?? undefined}>
          <Textarea id={`${idPrefix}-note`} maxLength={NOTE_MAX} value={note} disabled={pending} onChange={(ev) => { setNote(ev.target.value); setFieldError(null); }} />
        </Field>
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <DialogFooter className="mt-0">
          <Button variant="secondary" disabled={pending} onClick={onCancel}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending} disabled={note.trim() === ''}>{submitLabel}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}

interface DiscardDialogProps { event: InboxEvent; amount: string; pending: boolean; onSubmit: (note: string) => Promise<void>; onCancel: () => void }

/** «Descartar con nota»: cierra el aviso sin liquidar nada. */
function DiscardDialogContent({ event, amount, pending, onSubmit, onCancel }: DiscardDialogProps) {
  const t = useTranslations('platformPagoPluxInbox');
  return (
    <NoteDialogContent idPrefix="pp-discard" title={t('discardTitle')} description={t('discardBody', { transaction: event.transactionId, amount })}
      label={t('discardNote')} help={t('discardNoteHelp', { max: NOTE_MAX })} submitLabel={t('discardSubmit')} conflict={t('errDiscardConflict')}
      pending={pending} onSubmit={onSubmit} onCancel={onCancel} />
  );
}

interface DiscardQuarantineDialogProps { notice: OtherStateNotice; pending: boolean; onSubmit: (note: string) => Promise<void>; onCancel: () => void }

/**
 * «Descartar» una fila de cuarentena: la cierra con una nota sin crear ningún aviso ni tocar pedidos. Una fila PAGADO es el rastro de un posible
 * cobro, y descartarla por error deja ese dinero sin traza: lleva un aviso fuerte (descartar solo si el panel de PagoPlux confirma que NO hubo
 * cobro; si lo hubo, «Registrar aviso»). Una fila sin estado legible (cuerpo ilegible o sin `state`) también puede ser un cobro: lleva un aviso
 * intermedio (comprobar el panel antes de descartar), sin la advertencia fuerte, que sigue siendo solo de las PAGADO. Una fila con otro estado
 * legible muestra solo el texto corto. El 409/404 llega como mensaje en este diálogo (la fila ya se resolvió o ya no existe) y quien lo abre
 * relee la bandeja.
 */
function DiscardQuarantineDialogContent({ notice, pending, onSubmit, onCancel }: DiscardQuarantineDialogProps) {
  const t = useTranslations('platformPagoPluxInbox');
  const paid = notice.state === PAGOPLUX_PAID_STATE;
  const unreadable = !notice.state;
  return (
    <NoteDialogContent idPrefix="pp-discard-quarantine" title={t('discardQuarantineTitle')} description={t('discardQuarantineBody', { row: notice.transactionId ?? t('noTransaction') })}
      hint={paid ? t('discardQuarantinePaidHint') : unreadable ? t('discardQuarantineUnreadableHint') : undefined} hintTone={paid ? 'warning' : 'info'}
      label={t('discardNote')} help={t('discardQuarantineNoteHelp', { max: NOTE_MAX })} submitLabel={t('discardSubmit')} conflict={t('errDiscardQuarantineConflict')}
      pending={pending} onSubmit={onSubmit} onCancel={onCancel} />
  );
}

interface ReviewDialogProps { intent: StuckIntent; amount: string; pending: boolean; onSubmit: (note: string) => Promise<void>; onCancel: () => void }

/**
 * «Enviar a revisión»: un pedido reclamado que no recibe su aviso. Explica qué cambia (deja de bloquear pagos nuevos de la misma referencia,
 * conserva su transacción y un aviso PAGADO posterior aún lo liquida) y cuándo usarla (cuando el pago no está llegando). El 409/404 lo
 * resuelve quien abre el diálogo (cierra, relee y avisa), así que `conflict` solo cubre el caso improbable de que llegue hasta aquí.
 */
function ReviewDialogContent({ intent, amount, pending, onSubmit, onCancel }: ReviewDialogProps) {
  const t = useTranslations('platformPagoPluxInbox');
  return (
    <NoteDialogContent idPrefix="pp-review" title={t('reviewTitle')} description={t('reviewBody', { reference: intent.purposeRef ?? intent.id, amount })}
      hint={t('reviewHint')} label={t('reviewNote')} help={t('reviewNoteHelp', { max: NOTE_MAX })} submitLabel={t('reviewSubmit')}
      conflict={t('errReviewConflict')} pending={pending} onSubmit={onSubmit} onCancel={onCancel} />
  );
}

/** Controles, caracteres de formato Unicode (espacio de ancho cero, marcas de dirección...) y separadores de línea y de párrafo: no se ven y harían que el id no coincida con el del panel. */
const HIDDEN_CHARACTERS = /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u;

type RegisterField = 'transactionId' | 'amount' | 'note';
type RegisterErrors = Partial<Record<RegisterField, string>>;
/** Propiedad `field` del 422 del backend → campo del formulario (el importe viaja como `amountCents`). */
const SERVER_FIELDS = new Map<string, RegisterField>([['transactionId', 'transactionId'], ['amountCents', 'amount'], ['note', 'note']]);

/** Lo que dice un campo rechazado, sea por la comprobación local o por el 422 del servidor tras haberla pasado. */
function registerRejection(field: RegisterField, t: Translate): string {
  return field === 'transactionId' ? t('errTransactionInvalid', { max: TRANSACTION_ID_MAX }) : field === 'amount' ? t('errAmountInvalid') : t('errNoteChars');
}

/**
 * Valida lo que se teclea en «Registrar aviso» con las reglas del backend (R5): el id recortado, de 1 a 128 caracteres y sin invisibles; el
 * importe en dólares → centavos enteros de 1 a `Integer.MAX_VALUE` (sin separador de miles: `1,234` no es 1234); la nota de 1 a 500. Devuelve
 * el cuerpo listo para enviar o un mensaje por campo; en ningún caso llama al backend.
 */
function checkRegister(input: { transactionId: string; amount: string; note: string }, t: Translate, locale: string):
  { ok: true; body: RegisterNoticeBody } | { ok: false; errors: RegisterErrors } {
  const errors: RegisterErrors = {};
  const transactionId = input.transactionId.trim();
  if (!transactionId) errors.transactionId = t('errTransactionRequired');
  else if (transactionId.length > TRANSACTION_ID_MAX || HIDDEN_CHARACTERS.test(transactionId)) errors.transactionId = registerRejection('transactionId', t);
  let amountCents: number | null = null;
  if (input.amount.trim() === '') errors.amount = t('errAmountRequired');
  else {
    const parsed = parseUsdToCents(input.amount);
    if (parsed === null || parsed <= 0) errors.amount = registerRejection('amount', t);
    else if (parsed > AMOUNT_CENTS_MAX) errors.amount = t('errAmountTooBig', { max: formatUsd(AMOUNT_CENTS_MAX, locale) });
    else amountCents = parsed;
  }
  const note = checkFreeText(input.note, NOTE_MAX);
  if (!note.ok) errors.note = noteProblem(note, t);
  if (errors.transactionId || amountCents === null || !note.ok) return { ok: false, errors };
  return { ok: true, body: { transactionId, amountCents, note: note.value } };
}

interface RegisterDialogProps { notice: OtherStateNotice; pending: boolean; onSubmit: (body: RegisterNoticeBody) => Promise<void>; onCancel: () => void }

/**
 * «Registrar aviso»: crea un aviso PAGADO sin casar a partir de una fila de cuarentena con el id de la transacción y el importe que la
 * persona confirma en el panel de PagoPlux (se ofrecen los que se pudieron leer de la fila). No liquida nada: después hay que vincularlo a su
 * pedido. El importe se teclea en dólares y viaja en centavos enteros (`parseUsdToCents`, sin coma flotante); cada campo se valida antes de
 * enviar y un 422 con `field` marca el campo que rechazó el servidor. El estado se reinicia en cada apertura (el contenido se monta al abrir).
 */
function RegisterDialogContent({ notice, pending, onSubmit, onCancel }: RegisterDialogProps) {
  const t = useTranslations('platformPagoPluxInbox');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const locale = useLocale();
  const [transactionId, setTransactionId] = useState(notice.transactionId ?? '');
  const [amount, setAmount] = useState(notice.amountCents === null ? '' : centsToUsd(notice.amountCents));
  const [note, setNote] = useState('');
  const [errors, setErrors] = useState<RegisterErrors>({});
  const [error, setError] = useState<string | null>(null);
  const clearError = (field: RegisterField) => setErrors((prev) => ({ ...prev, [field]: undefined }));

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (pending) return;
    const checked = checkRegister({ transactionId, amount, note }, t, locale);
    if (!checked.ok) {
      setErrors(checked.errors);
      return;
    }
    setErrors({});
    setError(null);
    try {
      await onSubmit(checked.body);
    } catch (e) {
      const field = isApiError(e) && e.status === 422 && typeof e.problem?.field === 'string' ? SERVER_FIELDS.get(e.problem.field) : undefined;
      if (field) setErrors({ [field]: registerRejection(field, t) });
      else setError(failureMessage(e, te, t('errRegisterConflict')));
    }
  };
  return (
    <DialogContent title={t('registerTitle')} description={t('registerBody')}
      onEscapeKeyDown={(e) => { if (pending) e.preventDefault(); }} onInteractOutside={(e) => { if (pending) e.preventDefault(); }}>
      <form noValidate onSubmit={(e) => { void submit(e); }} className="grid gap-6">
        <Field htmlFor="pp-register-transaction" label={t('registerTransaction')} help={t('registerTransactionHelp', { max: TRANSACTION_ID_MAX })}
          error={errors.transactionId} required requiredLabel={tc('required')}>
          <Input id="pp-register-transaction" autoComplete="off" spellCheck={false} value={transactionId} disabled={pending}
            onChange={(ev) => { setTransactionId(ev.target.value); clearError('transactionId'); }} />
        </Field>
        <Field htmlFor="pp-register-amount" label={t('registerAmount')} help={t('registerAmountHelp')} error={errors.amount} required requiredLabel={tc('required')}>
          <Input id="pp-register-amount" inputMode="decimal" autoComplete="off" value={amount} disabled={pending}
            onChange={(ev) => { setAmount(ev.target.value); clearError('amount'); }} />
        </Field>
        <Field htmlFor="pp-register-note" label={t('registerNote')} help={t('registerNoteHelp', { max: NOTE_MAX })} error={errors.note} required requiredLabel={tc('required')}>
          <Textarea id="pp-register-note" maxLength={NOTE_MAX} value={note} disabled={pending} onChange={(ev) => { setNote(ev.target.value); clearError('note'); }} />
        </Field>
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <DialogFooter className="mt-0">
          <Button variant="secondary" disabled={pending} onClick={onCancel}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending}>{t('registerSubmit')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}
