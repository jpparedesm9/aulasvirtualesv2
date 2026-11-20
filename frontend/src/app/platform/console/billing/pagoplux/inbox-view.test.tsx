import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { formatUsd } from '@/lib/billing/money';
import type { InboxCandidate, InboxEvent, InboxIntent, OtherStateNotice, PagoPluxInbox, StuckIntent } from '@/lib/platform-pagoplux/types';
import { InboxView } from './inbox-view';

const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
const T1 = '00000000-0000-4000-8000-0000000000a1';
const T2 = '00000000-0000-4000-8000-0000000000b2';

const event = (over: Partial<InboxEvent>): InboxEvent => ({
  id: 'ev-1', transactionId: 'TX-1001', state: 'PAGADO', amountCents: 2_500, cardIssuer: 'VISA', cardType: 'CREDITO', tipoPago: 'TC', voucher: 'V-1',
  paidAt: '2026-11-10T15:00:00Z', receivedAt: '2026-11-10T15:00:05Z', note: null, registered: false, candidates: [], ...over,
});
const intent = (over: Partial<InboxIntent>): InboxIntent => ({
  id: 'in-1', tenantId: T1, tenantSlug: 'instituto-a', purpose: 'PLAN', purposeRef: 'PRO_50', amountCents: 2_500, status: 'REVIEW', transactionId: 'TX-2002',
  note: 'AMOUNT_MISMATCH', createdAt: '2026-11-09T09:00:00Z', ...over,
});
/**
 * Pedidos en REVIEW de la bandeja (el aviso TX-1001 es de 25,00):
 *  - in-1: mismo importe pero ya tiene OTRA transacción (TX-2002): el backend siempre responde 409, no es vinculable hasta liberarlo;
 *  - in-2: la forma «liberado» (sin transacción): vinculable;
 *  - in-3: otro importe: no es vinculable;
 *  - in-4: ya tiene la transacción de este mismo aviso: vinculable.
 */
const INBOX: PagoPluxInbox = {
  events: [event({}), event({ id: 'ev-2', transactionId: 'TX-1002', state: 'RECHAZADO', amountCents: 900, cardIssuer: null, paidAt: null, receivedAt: '2026-11-11T08:00:00Z' })],
  intents: [
    intent({}),
    intent({ id: 'in-2', tenantId: T2, tenantSlug: 'colegio-b', purpose: 'PACK', purposeRef: 'PACK_100', transactionId: null, note: 'RELEASED' }),
    intent({ id: 'in-3', tenantSlug: null, purpose: 'MEMBERSHIP', purposeRef: 'M-7', amountCents: 900, transactionId: 'TX-3003', note: null }),
    // misma transacción que el aviso TX-1001: el backend lo acepta (SAME_CLAIM)
    intent({ id: 'in-4', tenantId: T2, tenantSlug: 'liceo-d', purpose: 'MEMBERSHIP', purposeRef: 'M-9', transactionId: 'TX-1001', note: 'TRANSACTION_TAKEN' }),
  ],
  stuck: [],
  otherStates: [],
};
const EMPTY: PagoPluxInbox = { events: [], intents: [], stuck: [], otherStates: [] };
const AFTER: PagoPluxInbox = { events: [INBOX.events[1]!], intents: INBOX.intents, stuck: [], otherStates: [] };
/** Candidato que el backend calcula para un aviso (`UnmatchedEvent.candidates`): la misma forma, sin transacción ni nota. */
const candidate = (over: Partial<InboxCandidate>): InboxCandidate => ({
  id: 'in-5', tenantId: T1, tenantSlug: 'academia-c', purpose: 'MEMBERSHIP', purposeRef: 'M-11', amountCents: 2_500, status: 'PENDING',
  createdAt: '2026-11-10T14:50:00Z', ...over,
});
/** Fila de «Avisos con otro estado»: por defecto un aviso guardado (`EVENT`) sin pedido; la cuarentena la sobrescribe con `kind` y `reason`. */
const other = (over: Partial<OtherStateNotice>): OtherStateNotice => ({
  kind: 'EVENT', id: 'os-1', receivedAt: '2026-11-12T10:00:00Z', transactionId: 'TX-5001', state: 'ANULADO', amountCents: 2_500, reason: null, failingFields: null,
  intentStatus: null, intentPaid: false, ...over,
});
/**
 * - os-1: aviso ANULADO cuyo pedido ya está PAID (se resalta); os-2: RECHAZADO con el pedido SETTLING (se resalta);
 * - os-3: ANULADO con el pedido en REVIEW (sin resaltar); os-4: DEVUELTO sin pedido;
 * - os-5: cuarentena de un PAGADO con el importe mal formado (posible pago sin aplicar: se resalta); os-6: cuarentena de un cuerpo que no es JSON
 *   (no se pudo leer nada); os-7: cuarentena con otro estado legible (ANULADO: sin resaltar).
 */
const OTHER_STATES: OtherStateNotice[] = [
  other({ intentStatus: 'PAID', intentPaid: true }),
  other({ id: 'os-2', transactionId: 'TX-5002', state: 'RECHAZADO', amountCents: 900, intentStatus: 'SETTLING', intentPaid: true, receivedAt: '2026-11-12T09:00:00Z' }),
  other({ id: 'os-3', transactionId: 'TX-5003', intentStatus: 'REVIEW', receivedAt: '2026-11-11T09:00:00Z' }),
  other({ id: 'os-4', transactionId: 'TX-5004', state: 'DEVUELTO', amountCents: 1_200, receivedAt: '2026-11-10T09:00:00Z' }),
  other({ kind: 'QUARANTINE', id: 'os-5', transactionId: 'TX-5005', state: 'PAGADO', amountCents: 700, reason: 'INVALID_FIELDS', failingFields: ['amount', 'fecha'],
    receivedAt: '2026-11-09T09:00:00Z' }),
  other({ kind: 'QUARANTINE', id: 'os-6', transactionId: null, state: null, amountCents: null, reason: 'NOT_JSON', failingFields: [], receivedAt: '2026-11-08T09:00:00Z' }),
  other({ kind: 'QUARANTINE', id: 'os-7', transactionId: 'TX-5007', state: 'ANULADO', amountCents: null, reason: 'INVALID_FIELDS', failingFields: ['amount'],
    receivedAt: '2026-10-01T09:00:00Z' }),
];
const stuck = (over: Partial<StuckIntent>): StuckIntent => ({
  id: 'st-1', tenantId: T1, tenantSlug: 'instituto-a', purpose: 'PLAN', purposeRef: 'BASIC:MONTHLY', amountCents: 2_500, status: 'CLAIMED',
  transactionId: 'TX-4004', note: null, createdAt: '2026-11-10T14:00:00Z', since: '2026-11-10T14:05:00Z', ...over,
});

interface Call { url: string; method: string; body: unknown }
let calls: Call[];
const writes = () => calls.filter((c) => c.method !== 'GET');
const reads = () => calls.filter((c) => c.method === 'GET');
const conflict = () => Response.json({ status: 409, code: 'CONFLICT', title: 'Conflict' }, { status: 409 });

/** El POST responde `onPost`; el GET devuelve la bandeja anterior hasta el primer POST y `after` desde entonces. */
function mockBackend(onPost: (url: string) => Response | Promise<Response>, after: PagoPluxInbox = AFTER) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET', body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined });
    if (init?.method === 'POST') return onPost(String(input));
    return Response.json(writes().length > 0 ? after : INBOX);
  });
}

describe('InboxView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    calls = [];
    mockBackend(() => new Response(null, { status: 200 }));
  });

  it('listsUnmatchedEventsAndReviewIntents', async () => {
    const { container } = render(<InboxView initial={INBOX} />);
    const events = screen.getByRole('table', { name: 'Avisos sin casar' });
    const a = within(events).getByRole('row', { name: /TX-1001/ });
    expect(within(a).getByText(usd(2_500))).toBeInTheDocument();
    expect(within(a).getByText('PAGADO')).toBeInTheDocument();
    expect(within(a).getByText('VISA')).toBeInTheDocument();
    expect(within(a).getByText(/10 nov 2026/)).toBeInTheDocument();
    const b = within(events).getByRole('row', { name: /TX-1002/ });
    expect(within(b).getByText('RECHAZADO')).toBeInTheDocument();
    expect(within(b).getByText(/11 nov 2026/)).toBeInTheDocument();   // sin fecha de pago: la de recepción
    // solo un aviso PAGADO se puede vincular; todos se pueden descartar
    expect(within(a).getByRole('button', { name: /Vincular/ })).toBeInTheDocument();
    expect(within(b).queryByRole('button', { name: /Vincular/ })).toBeNull();
    expect(within(b).getByRole('button', { name: /Descartar/ })).toBeInTheDocument();

    const intents = screen.getByRole('table', { name: 'Pedidos en revisión' });
    const p = within(intents).getByRole('row', { name: /PRO_50/ });
    expect(within(p).getByText('Plan de la institución')).toBeInTheDocument();
    expect(within(p).getByText(usd(2_500))).toBeInTheDocument();
    expect(within(p).getByText('instituto-a')).toBeInTheDocument();
    expect(within(p).getByText('AMOUNT_MISMATCH')).toBeInTheDocument();
    expect(within(within(intents).getByRole('row', { name: /PACK_100/ })).getByText('Paquete de créditos')).toBeInTheDocument();
    const gone = within(intents).getByRole('row', { name: /M-7/ });
    expect(within(gone).getByText('Membresía')).toBeInTheDocument();
    expect(within(gone).getByText('Ya no existe')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('only offers to release an order that holds a transaction', () => {
    render(<InboxView initial={INBOX} />);
    const intents = screen.getByRole('table', { name: 'Pedidos en revisión' });
    expect(within(within(intents).getByRole('row', { name: /PRO_50/ })).getByRole('button', { name: /Liberar/ })).toBeInTheDocument();
    expect(within(within(intents).getByRole('row', { name: /PACK_100/ })).queryByRole('button', { name: /Liberar/ })).toBeNull();
  });

  it('linkActionCallsEndpointAndRefreshes', async () => {
    mockBackend(() => Response.json({ intentId: 'in-2', eventId: 'ev-1', status: 'PAID' }));
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Vincular el aviso a un pedido' });
    expect(within(dialog).getByRole('button', { name: 'Vincular' })).toBeDisabled();   // hasta elegir un pedido
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Pedido' }));
    expect(await screen.findAllByRole('option')).toHaveLength(2);
    await userEvent.click(screen.getByRole('option', { name: /colegio-b/ }));
    expect(writes()).toHaveLength(0);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vincular' }));
    await waitFor(() => expect(writes()).toEqual([{ url: '/bff/platform/pagoplux/inbox/events/ev-1/link', method: 'POST', body: { intentId: 'in-2' } }]));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(await screen.findByText('Aviso vinculado: el pedido quedó pagado.')).toBeInTheDocument();
    // la bandeja se volvió a pedir y el aviso ya no está
    await waitFor(() => expect(reads().length).toBeGreaterThan(0));
    await waitFor(() => expect(screen.queryByRole('row', { name: /TX-1001/ })).toBeNull());
    expect(screen.getByRole('row', { name: /TX-1002/ })).toBeInTheDocument();
  });

  it('says when the linked order did not end up paid', async () => {
    mockBackend(() => Response.json({ intentId: 'in-2', eventId: 'ev-1', status: 'SETTLING' }));
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Pedido' }));
    await userEvent.click(await screen.findByRole('option', { name: /colegio-b/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vincular' }));
    expect(await screen.findByText(/el pedido sigue en estado SETTLING/)).toBeInTheDocument();
  });

  it('only offers the orders the backend can take: same amount and free, or already holding this very transaction', async () => {
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Pedido' }));
    const options = await screen.findAllByRole('option');
    expect(options.map((o) => o.textContent)).toEqual([expect.stringContaining('colegio-b'), expect.stringContaining('liceo-d')]);
    // in-1 tiene el mismo importe pero otra transacción (TX-2002): siempre 409 hasta que se libere; in-3 es de otro importe
    expect(screen.queryByRole('option', { name: /instituto-a/ })).toBeNull();
    expect(screen.queryByRole('option', { name: /M-7/ })).toBeNull();
    expect(within(dialog).getByText(/libérala antes con «Liberar»/)).toBeInTheDocument();
  });

  it('says an order holding another transaction must be released first when it is the only one with the same amount', async () => {
    render(<InboxView initial={{ events: [event({})], intents: [INBOX.intents[0]!], stuck: [], otherStates: [] }} />);
    await userEvent.click(screen.getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/que se pueda vincular/)).toBeInTheDocument();
    expect(within(dialog).getByText(/libérala antes con «Liberar»/)).toBeInTheDocument();
    expect(within(dialog).queryByRole('combobox')).toBeNull();
    expect(within(dialog).getByRole('button', { name: 'Vincular' })).toBeDisabled();
  });

  it('explains there is nothing to link to when no order in review has the same amount', async () => {
    const lonely: PagoPluxInbox = { events: [event({ amountCents: 7_000 })], intents: INBOX.intents, stuck: [], otherStates: [] };
    render(<InboxView initial={lonely} />);
    await userEvent.click(screen.getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/No hay ningún pedido abierto por/)).toBeInTheDocument();
    expect(within(dialog).queryByRole('combobox')).toBeNull();
    expect(within(dialog).getByRole('button', { name: 'Vincular' })).toBeDisabled();
  });

  it('linkConflictShowsMessage', async () => {
    mockBackend(() => conflict());
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Pedido' }));
    await userEvent.click(await screen.findByRole('option', { name: /colegio-b/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vincular' }));
    // mensaje en el propio diálogo, que sigue abierto; no hay aviso de éxito y la bandeja se vuelve a pedir
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(/No se pudo vincular/);
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.queryByText(/Aviso vinculado/)).toBeNull();
    await waitFor(() => expect(reads().length).toBeGreaterThan(0));
    // elegir otro pedido limpia el mensaje
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Pedido' }));
    await userEvent.click(await screen.findByRole('option', { name: /liceo-d/ }));
    expect(within(dialog).queryByRole('alert')).toBeNull();
  });

  it('discardRequiresNote', async () => {
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Descartar/ }));
    const dialog = await screen.findByRole('dialog', { name: 'Descartar el aviso' });
    const submit = within(dialog).getByRole('button', { name: 'Descartar' });
    const note = within(dialog).getByRole('textbox', { name: /Nota/ });
    expect(submit).toBeDisabled();
    await userEvent.type(note, '   ');
    expect(submit).toBeDisabled();
    expect(writes()).toHaveLength(0);
    await userEvent.type(note, 'Pago duplicado, ya reembolsado en PagoPlux');
    expect(submit).toBeEnabled();
    await userEvent.click(submit);
    await waitFor(() => expect(writes()).toEqual([{
      url: '/bff/platform/pagoplux/inbox/events/ev-1/discard', method: 'POST', body: { note: 'Pago duplicado, ya reembolsado en PagoPlux' },
    }]));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(await screen.findByText('Aviso descartado')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('row', { name: /TX-1001/ })).toBeNull());
  });

  it('rejects a note with control characters before sending it', async () => {
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Descartar/ }));
    const dialog = await screen.findByRole('dialog');
    // Enter en un textarea mete un salto de línea (U+000A): el backend rechaza los caracteres de control, así que se avisa antes de enviar
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Nota/ }), 'uno{Enter}dos');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Descartar' }));
    expect(await within(dialog).findByText('La nota no puede llevar saltos de línea ni caracteres de control.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('a 409 on discard says so inside the dialog and reads the inbox again', async () => {
    mockBackend(() => conflict());
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Descartar/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByRole('textbox', { name: /Nota/ }), 'No era nuestro');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Descartar' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(/ya no se puede descartar/);
    expect(screen.queryByText('Aviso descartado')).toBeNull();
    await waitFor(() => expect(reads().length).toBeGreaterThan(0));
  });

  it('releasing an order asks first, calls the endpoint and reads the inbox again', async () => {
    mockBackend(() => new Response(null, { status: 200 }), { events: INBOX.events, intents: INBOX.intents.slice(1), stuck: [], otherStates: [] });
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /PRO_50/ })).getByRole('button', { name: /Liberar/ }));
    const dialog = await screen.findByRole('alertdialog');
    expect(writes()).toHaveLength(0);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Liberar' }));
    await waitFor(() => expect(writes()).toEqual([{ url: '/bff/platform/pagoplux/inbox/intents/in-1/release', method: 'POST', body: undefined }]));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(await screen.findByText('Transacción liberada')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('row', { name: /PRO_50/ })).toBeNull());
  });

  it('a 409 on release closes the dialog, says why and reads the inbox again', async () => {
    mockBackend(() => conflict());
    render(<InboxView initial={INBOX} />);
    await userEvent.click(within(screen.getByRole('row', { name: /PRO_50/ })).getByRole('button', { name: /Liberar/ }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Liberar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(await screen.findByText(/ya no está en revisión/)).toBeInTheDocument();
    await waitFor(() => expect(reads().length).toBeGreaterThan(0));
  });

  it('emptyState', async () => {
    const { container } = render(<InboxView initial={EMPTY} />);
    expect(screen.getByText('La bandeja está vacía')).toBeInTheDocument();
    expect(screen.queryByRole('table')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('says which list is empty when only one is', () => {
    render(<InboxView initial={{ events: [], intents: INBOX.intents, stuck: [], otherStates: [] }} />);
    expect(screen.getByText('No hay avisos sin casar.')).toBeInTheDocument();
    expect(screen.getByRole('table', { name: 'Pedidos en revisión' })).toBeInTheDocument();
    expect(screen.queryByText('La bandeja está vacía')).toBeNull();
  });

  it('offers the backend candidates of the notice (open orders of any state) together with the reviewable ones, without repeating any', async () => {
    // el caso principal: el aviso quedó sin casar porque hay varios pedidos PENDING iguales (o ninguno con la identificación del aviso)
    const withCandidates: PagoPluxInbox = {
      ...INBOX,
      events: [event({ candidates: [candidate({}), candidate({ id: 'in-6', tenantSlug: 'academia-c', purposeRef: 'M-12', status: 'EXPIRED' }),
        // in-2 también está en «Pedidos en revisión»: se ofrece una sola vez
        candidate({ id: 'in-2', tenantId: T2, tenantSlug: 'colegio-b', purpose: 'PACK', purposeRef: 'PACK_100', status: 'REVIEW' })] }), INBOX.events[1]!],
    };
    mockBackend(() => Response.json({ intentId: 'in-5', eventId: 'ev-1', status: 'PAID' }));
    render(<InboxView initial={withCandidates} />);
    await userEvent.click(within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Pedido' }));
    const options = await screen.findAllByRole('option');
    expect(options.map((o) => o.textContent)).toEqual([
      expect.stringContaining('M-11'), expect.stringContaining('M-12'), expect.stringContaining('PACK_100'), expect.stringContaining('liceo-d'),
    ]);
    expect(options[0]).toHaveTextContent(/academia-c.*Membresía.*M-11.*Pendiente/);
    expect(options[1]).toHaveTextContent(/Caducado/);
    await userEvent.click(screen.getByRole('option', { name: /M-11/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vincular' }));
    await waitFor(() => expect(writes()).toEqual([{ url: '/bff/platform/pagoplux/inbox/events/ev-1/link', method: 'POST', body: { intentId: 'in-5' } }]));
    expect(await screen.findByText('Aviso vinculado: el pedido quedó pagado.')).toBeInTheDocument();
  });

  it('a 409 when linking a backend candidate says so inside the dialog and reads the inbox again', async () => {
    mockBackend(() => conflict());
    render(<InboxView initial={{ ...INBOX, events: [event({ candidates: [candidate({})] })] }} />);
    await userEvent.click(screen.getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Pedido' }));
    await userEvent.click(await screen.findByRole('option', { name: /M-11/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Vincular' }));
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(/No se pudo vincular/);
    await waitFor(() => expect(reads().length).toBeGreaterThan(0));
  });

  it('lists stuck orders oldest first as the backend sends them, with an action only on the claimed one', async () => {
    const withStuck: PagoPluxInbox = {
      ...INBOX,
      stuck: [stuck({}), stuck({ id: 'st-2', tenantSlug: null, purpose: 'MEMBERSHIP', purposeRef: 'M-20', amountCents: 900, status: 'SETTLING',
        note: 'java.lang.IllegalStateException', since: '2026-11-09T10:00:00Z' })],
    };
    const { container } = render(<InboxView initial={withStuck} />);
    const table = screen.getByRole('table', { name: 'Pedidos atascados' });
    const claimed = within(table).getByRole('row', { name: /BASIC:MONTHLY/ });
    expect(within(claimed).getByText('Reclamado')).toBeInTheDocument();
    expect(within(claimed).getByText('instituto-a')).toBeInTheDocument();
    expect(within(claimed).getByText(usd(2_500))).toBeInTheDocument();
    expect(within(claimed).getByText(/10 nov 2026/)).toBeInTheDocument();
    const settling = within(table).getByRole('row', { name: /M-20/ });
    expect(within(settling).getByText('Liquidándose')).toBeInTheDocument();
    expect(within(settling).getByText('Ya no existe')).toBeInTheDocument();
    expect(within(settling).getByText('java.lang.IllegalStateException')).toBeInTheDocument();
    // la única acción es «Enviar a revisión» y solo en el reclamado: el que se está liquidando no la tiene
    expect(within(table).getAllByRole('button')).toHaveLength(1);
    expect(within(claimed).getByRole('button', { name: /Enviar a revisión/ })).toBeInTheDocument();
    expect(within(settling).queryByRole('button')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('says there are no stuck orders when only that list is empty, and is not empty when only stuck orders remain', () => {
    const { unmount } = render(<InboxView initial={INBOX} />);
    expect(screen.getByText('No hay pedidos atascados.')).toBeInTheDocument();
    unmount();
    render(<InboxView initial={{ events: [], intents: [], stuck: [stuck({})], otherStates: [] }} />);
    expect(screen.queryByText('La bandeja está vacía')).toBeNull();
    expect(screen.getByRole('table', { name: 'Pedidos atascados' })).toBeInTheDocument();
    expect(screen.getByText('No hay avisos sin casar.')).toBeInTheDocument();
  });

  it('rendersTheOtherStatesTableWithHighlightForPaidIntents', async () => {
    const { container } = render(<InboxView initial={{ ...INBOX, otherStates: OTHER_STATES }} />);
    expect(screen.getByRole('heading', { level: 2, name: 'Avisos con otro estado' })).toBeInTheDocument();
    const table = screen.getByRole('table', { name: 'Avisos con otro estado' });
    const warning = 'Pedido ya cobrado: revísalo en el panel de PagoPlux.';
    const unapplied = 'Posible pago sin aplicar: compruébalo en el panel de PagoPlux.';

    // aviso guardado con el pedido ya pagado: resaltado con insignia y con texto, no solo con color
    const paid = within(table).getByRole('row', { name: /TX-5001/ });
    expect(within(paid).getByText(usd(2_500))).toBeInTheDocument();
    expect(within(paid).getByText('ANULADO')).toBeInTheDocument();
    expect(within(paid).getByText('Aviso')).toBeInTheDocument();
    expect(within(paid).getByText(/12 nov 2026/)).toBeInTheDocument();
    expect(within(paid).getByText('Pagado').closest('[data-tone]')).toHaveAttribute('data-tone', 'danger');
    expect(within(paid).getByText(warning)).toBeInTheDocument();
    // el pedido liquidándose también
    const settling = within(table).getByRole('row', { name: /TX-5002/ });
    expect(within(settling).getByText('RECHAZADO')).toBeInTheDocument();
    expect(within(settling).getByText(usd(900))).toBeInTheDocument();
    expect(within(settling).getByText('Liquidándose').closest('[data-tone]')).toHaveAttribute('data-tone', 'danger');
    expect(within(settling).getByText(warning)).toBeInTheDocument();
    // un pedido en revisión o ningún pedido: sin resaltar
    const review = within(table).getByRole('row', { name: /TX-5003/ });
    expect(within(review).getByText('En revisión').closest('[data-tone]')).toHaveAttribute('data-tone', 'neutral');
    expect(within(review).queryByText(warning)).toBeNull();
    const noOrder = within(table).getByRole('row', { name: /TX-5004/ });
    expect(within(noOrder).getByText('DEVUELTO')).toBeInTheDocument();
    expect(within(noOrder).getByText('Sin pedido')).toBeInTheDocument();
    expect(within(noOrder).queryByText(warning)).toBeNull();
    expect(within(table).getAllByText(warning)).toHaveLength(2);

    // cuarentena: el motivo en palabras y los nombres de los campos que fallan
    const quarantined = within(table).getByRole('row', { name: /TX-5005/ });
    expect(within(quarantined).getByText('Cuarentena')).toBeInTheDocument();
    expect(within(quarantined).getByText('PAGADO')).toBeInTheDocument();
    expect(within(quarantined).getByText(usd(700))).toBeInTheDocument();
    expect(within(quarantined).getByText('Campos ausentes o con un formato inválido')).toBeInTheDocument();
    expect(within(quarantined).getByText('Campos: amount, fecha')).toBeInTheDocument();
    expect(within(quarantined).queryByText(warning)).toBeNull();
    // un PAGADO en cuarentena es el posible pago sin aplicar: insignia y texto propios (distintos del aviso del pedido ya cobrado)
    expect(within(quarantined).getByText('Sin aplicar').closest('[data-tone]')).toHaveAttribute('data-tone', 'danger');
    expect(within(quarantined).getByText(unapplied)).toBeInTheDocument();
    // ilegible: no se pudo leer ni la transacción, ni el estado, ni el importe
    const unreadable = within(table).getAllByRole('row').find((r) => within(r).queryByText('El cuerpo no es JSON'))!;
    expect(within(unreadable).getByText('Cuarentena')).toBeInTheDocument();
    expect(within(unreadable).queryByText(/Campos:/)).toBeNull();
    expect(within(unreadable).getAllByText('—').length).toBeGreaterThanOrEqual(3);
    expect(within(unreadable).getByText(/8 nov 2026/)).toBeInTheDocument();
    expect(within(unreadable).queryByText(unapplied)).toBeNull();
    // la celda que nombra la fila nunca queda vacía ni con un guion: sin transacción dice «Sin transacción»
    expect(within(unreadable).getByRole('rowheader')).toHaveTextContent('Sin transacción');
    for (const header of within(table).getAllByRole('rowheader')) {
      expect(header.textContent?.trim()).toBeTruthy();
      expect(header.textContent?.trim()).not.toBe('—');
    }
    // solo un PAGADO en cuarentena se resalta como posible pago sin aplicar: ni otro estado en cuarentena ni un aviso guardado
    const otherQuarantine = within(table).getByRole('row', { name: /TX-5007/ });
    expect(within(otherQuarantine).getByText('Cuarentena')).toBeInTheDocument();
    expect(within(otherQuarantine).queryByText(unapplied)).toBeNull();
    expect(within(otherQuarantine).queryByText('Sin aplicar')).toBeNull();
    expect(within(table).getAllByText(unapplied)).toHaveLength(1);
    for (const stored of [paid, settling, review, noOrder]) expect(within(stored).queryByText(unapplied)).toBeNull();

    // «Registrar aviso» solo en la fila PAGADO de cuarentena y «Descartar» en cada fila de cuarentena (3), nunca en un aviso guardado; el orden es el del backend y las otras listas siguen a la vista
    expect(within(table).getAllByRole('button')).toHaveLength(4);
    expect(within(table).getAllByRole('button', { name: /Registrar aviso/ })).toHaveLength(1);
    expect(within(quarantined).getByRole('button', { name: /Registrar aviso/ })).toBeInTheDocument();
    expect(within(table).getAllByRole('button', { name: /Descartar/ })).toHaveLength(3);
    for (const stored of [paid, settling, review, noOrder]) expect(within(stored).queryByRole('button')).toBeNull();
    const rows = within(table).getAllByRole('row').slice(1);
    expect(rows).toHaveLength(OTHER_STATES.length);
    expect(rows[0]).toHaveTextContent('TX-5001');
    expect(rows[5]).toHaveTextContent('El cuerpo no es JSON');
    expect(rows[6]).toHaveTextContent('TX-5007');
    expect(screen.getByRole('table', { name: 'Avisos sin casar' })).toBeInTheDocument();
    expect(screen.getByRole('table', { name: 'Pedidos en revisión' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('explains every reason of the quarantine in words', () => {
    const reasons: OtherStateNotice['reason'][] = ['EMPTY_BODY', 'BODY_TOO_LARGE', 'NOT_JSON', 'NOT_AN_OBJECT', 'INVALID_FIELDS'];
    render(<InboxView initial={{ ...INBOX, otherStates: reasons.map((reason, n) => other({ kind: 'QUARANTINE', id: `q-${n}`, transactionId: null, state: null, amountCents: null, reason, failingFields: [] })) }} />);
    const table = screen.getByRole('table', { name: 'Avisos con otro estado' });
    for (const text of ['El cuerpo llegó vacío', 'El cuerpo es mayor que 16 KiB', 'El cuerpo no es JSON', 'El cuerpo no es un objeto JSON', 'Campos ausentes o con un formato inválido']) {
      expect(within(table).getByText(text)).toBeInTheDocument();
    }
  });

  it('emptyStateForOtherStates', async () => {
    // la lista vacía lo dice sin quitar las demás ni mostrar «bandeja vacía»
    const { container, unmount } = render(<InboxView initial={INBOX} />);
    expect(screen.getByText('No hay avisos con otro estado.')).toBeInTheDocument();
    expect(screen.queryByRole('table', { name: 'Avisos con otro estado' })).toBeNull();
    expect(screen.getByRole('heading', { level: 2, name: 'Avisos con otro estado' })).toBeInTheDocument();
    expect(screen.getByRole('table', { name: 'Avisos sin casar' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
    unmount();
    // solo con avisos con otro estado la bandeja no está vacía; con las cuatro listas vacías sí
    const { unmount: unmountOther } = render(<InboxView initial={{ ...EMPTY, otherStates: [other({})] }} />);
    expect(screen.queryByText('La bandeja está vacía')).toBeNull();
    expect(screen.getByRole('table', { name: 'Avisos con otro estado' })).toBeInTheDocument();
    expect(screen.getByText('No hay avisos sin casar.')).toBeInTheDocument();
    unmountOther();
    render(<InboxView initial={EMPTY} />);
    expect(screen.getByText('La bandeja está vacía')).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Avisos con otro estado' })).toBeNull();
  });

  it('copes with a backend that does not send the list yet', () => {
    // el despliegue del frontend puede adelantarse al del backend: sin la lista, las demás siguen a la vista
    render(<InboxView initial={{ ...INBOX, otherStates: undefined as unknown as OtherStateNotice[] }} />);
    expect(screen.getByText('No hay avisos con otro estado.')).toBeInTheDocument();
    expect(screen.getByRole('table', { name: 'Avisos sin casar' })).toBeInTheDocument();
  });

  it('shows a retryable error, not the empty state, when the inbox cannot be loaded', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }));
    render(<InboxView initial={undefined as unknown as PagoPluxInbox} />);
    expect(await screen.findByText('No se pudo cargar la bandeja.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
    expect(screen.queryByText('La bandeja está vacía')).toBeNull();
  });

  it('keeps the dialogs free of accessibility violations and gives the focus back to the button that opened them', async () => {
    render(<InboxView initial={INBOX} />);
    const opener = within(screen.getByRole('row', { name: /TX-1001/ })).getByRole('button', { name: /Descartar/ });
    await userEvent.click(opener);
    const dialog = await screen.findByRole('dialog');
    await expectNoA11yViolations(dialog);
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await waitFor(() => expect(opener).toHaveFocus());
    expect(writes()).toHaveLength(0);
  });

  describe('«Registrar aviso» (cuarentena PAGADO)', () => {
    const WITH_OTHER: PagoPluxInbox = { ...INBOX, otherStates: OTHER_STATES };
    const registerUrl = '/bff/platform/pagoplux/inbox/quarantine/os-5/register';
    const row = (name: RegExp) => screen.getByRole('row', { name });
    /** Abre el diálogo desde la fila `TX-5005` (cuarentena PAGADO, 7,00 USD) y devuelve el diálogo y sus tres campos. */
    async function openRegister() {
      await userEvent.click(within(row(/TX-5005/)).getByRole('button', { name: /Registrar aviso/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Registrar el aviso de pago' });
      return {
        dialog,
        transaction: within(dialog).getByRole('textbox', { name: /Id de la transacción/ }),
        amount: within(dialog).getByRole('textbox', { name: /Importe/ }),
        note: within(dialog).getByRole('textbox', { name: /Nota/ }),
        submit: within(dialog).getByRole('button', { name: 'Registrar aviso' }),
      };
    }
    const registered = 'Aviso registrado: ya está en «Avisos sin casar».';
    const alreadyRegistered = 'Esa transacción ya tenía un aviso de pago registrado: no se creó otro y la fila de cuarentena quedó resuelta. '
      + 'Ese aviso puede estar ya cerrado o liquidado: comprueba en «Avisos sin casar» o en la base que es el mismo cobro.';
    const amountInvalid = 'Escribe un importe mayor que 0, con punto o coma y hasta dos decimales, sin separador de miles.';

    it('showsRegisterOnlyOnPaidQuarantineRows', async () => {
      // un aviso guardado nunca llega PAGADO, pero el botón mira también el origen y no solo el estado
      const rows = [...OTHER_STATES, other({ id: 'os-8', transactionId: 'TX-5008', state: 'PAGADO' })];
      const { container } = render(<InboxView initial={{ ...INBOX, otherStates: rows }} />);
      const table = screen.getByRole('table', { name: 'Avisos con otro estado' });
      expect(within(table).getByRole('columnheader', { name: 'Acciones' })).toBeInTheDocument();
      const registerButtons = within(table).getAllByRole('button', { name: /Registrar aviso/ });
      expect(registerButtons).toHaveLength(1);
      expect(within(row(/TX-5005/)).getByRole('button', { name: /^Registrar aviso\s*TX-5005$/ })).toBe(registerButtons[0]);
      // cuarentena de otro estado, cuarentena sin nada legible, avisos guardados (también uno PAGADO): ninguno lo ofrece
      for (const tx of [/TX-5001/, /TX-5002/, /TX-5003/, /TX-5004/, /TX-5007/, /TX-5008/]) expect(within(row(tx)).queryByRole('button', { name: /Registrar aviso/ })).toBeNull();
      const unreadable = within(table).getAllByRole('row').find((r) => within(r).queryByText('El cuerpo no es JSON'))!;
      expect(within(unreadable).queryByRole('button', { name: /Registrar aviso/ })).toBeNull();
      // un aviso guardado no tiene ninguna acción; las filas de cuarentena solo «Descartar» (y la PAGADO, además, «Registrar aviso»)
      for (const tx of [/TX-5001/, /TX-5002/, /TX-5003/, /TX-5004/, /TX-5008/]) expect(within(row(tx)).queryByRole('button')).toBeNull();
      expect(within(unreadable).getAllByRole('button').map((b) => b.textContent?.trim())).toEqual([expect.stringMatching(/^Descartar/)]);
      await expectNoA11yViolations(container);
    });

    it('registerDialogPrefillsAndPostsCents', async () => {
      // 12,50 y 12.50 son el mismo importe; la nota viaja recortada
      for (const typed of ['12,50', '12.50']) {
        calls = [];
        mockBackend(() => Response.json({ eventId: 'ev-9', created: true }));
        const { unmount } = render(<InboxView initial={WITH_OTHER} />);
        const { dialog, transaction, amount, note, submit } = await openRegister();
        // avisa de que hay que comprobar el id y el importe dos veces contra el panel y de que un registro equivocado se deshace con «Anular registro»
        expect(dialog).toHaveAccessibleDescription(/Comprueba dos veces el id de la transacción y el importe contra el panel de PagoPlux antes de registrar/);
        expect(dialog).toHaveAccessibleDescription(/lo deshaces con «Anular registro»/);
        // se abre con lo que se pudo leer de la fila: el id y el importe (7,00)
        expect(transaction).toHaveValue('TX-5005');
        expect(amount).toHaveValue('7.00');
        expect(note).toHaveValue('');
        await userEvent.clear(amount);
        await userEvent.type(amount, typed);
        await userEvent.type(note, '  Confirmado en el panel de PagoPlux  ');
        expect(writes()).toHaveLength(0);
        await userEvent.click(submit);
        await waitFor(() => expect(writes()).toEqual([{
          url: registerUrl, method: 'POST', body: { transactionId: 'TX-5005', amountCents: 1_250, note: 'Confirmado en el panel de PagoPlux' },
        }]));
        await waitFor(() => expect(dialog).not.toBeInTheDocument());
        expect(await screen.findByText(registered)).toBeInTheDocument();
        await waitFor(() => expect(reads().length).toBeGreaterThan(0));
        await waitFor(() => expect(screen.queryByRole('row', { name: /TX-5005/ })).toBeNull());
        unmount();
      }
      // el aviso ya existía: otro mensaje, y el diálogo también se cierra
      calls = [];
      mockBackend(() => Response.json({ eventId: 'ev-1', created: false }));
      render(<InboxView initial={WITH_OTHER} />);
      const { note, submit } = await openRegister();
      await userEvent.type(note, 'Ya estaba en el panel');
      await userEvent.click(submit);
      expect(await screen.findByText(alreadyRegistered)).toBeInTheDocument();
      expect(screen.queryByText(registered)).toBeNull();
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    });

    it('registerDialogPrefillsWhatTheRowCouldNotRead', async () => {
      // un PAGADO en cuarentena puede llegar sin id ni importe: los campos quedan vacíos para que la persona los copie del panel
      const bare = other({ kind: 'QUARANTINE', id: 'os-9', transactionId: null, state: 'PAGADO', amountCents: null, reason: 'INVALID_FIELDS', failingFields: ['amount'] });
      render(<InboxView initial={{ ...INBOX, otherStates: [bare] }} />);
      await userEvent.click(screen.getByRole('button', { name: /Registrar aviso/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Registrar el aviso de pago' });
      expect(within(dialog).getByRole('textbox', { name: /Id de la transacción/ })).toHaveValue('');
      expect(within(dialog).getByRole('textbox', { name: /Importe/ })).toHaveValue('');
    });

    it('registerDialogValidatesBeforeCalling', async () => {
      render(<InboxView initial={WITH_OTHER} />);
      const { dialog, transaction, amount, note, submit } = await openRegister();
      // todo vacío: un mensaje por campo, cada campo marcado, y ninguna llamada
      await userEvent.clear(transaction);
      await userEvent.clear(amount);
      await userEvent.click(submit);
      expect(await within(dialog).findByText('Escribe el id de la transacción.')).toBeInTheDocument();
      expect(within(dialog).getByText('Escribe el importe.')).toBeInTheDocument();
      expect(within(dialog).getByText('Escribe una nota.')).toBeInTheDocument();
      for (const field of [transaction, amount, note]) expect(field).toHaveAttribute('aria-invalid', 'true');
      expect(writes()).toHaveLength(0);

      // importes que el backend rechazaría: cero, con separador de miles, texto, negativo y por encima de lo que cabe en un entero de 32 bits
      for (const bad of ['0', '0,00', '1,234', 'doce', '-5']) {
        await userEvent.clear(amount);
        await userEvent.type(amount, bad);
        await userEvent.click(submit);
        expect(await within(dialog).findByText(amountInvalid)).toBeInTheDocument();
        expect(amount).toHaveAttribute('aria-invalid', 'true');
      }
      await userEvent.clear(amount);
      await userEvent.type(amount, '21474836.48');
      await userEvent.click(submit);
      expect(await within(dialog).findByText(/El importe no puede pasar de/)).toBeInTheDocument();
      expect(within(dialog).queryByText(amountInvalid)).toBeNull();

      // id con un carácter invisible (espacio de ancho cero) o demasiado largo: no se compara con el del panel
      fireEvent.change(transaction, { target: { value: 'TX\u200b5005' } });
      await userEvent.click(submit);
      expect(await within(dialog).findByText(/Hasta 128 caracteres, sin caracteres de control ni invisibles/)).toBeInTheDocument();
      fireEvent.change(transaction, { target: { value: 'A'.repeat(129) } });
      await userEvent.click(submit);
      expect(await within(dialog).findByText(/Hasta 128 caracteres, sin caracteres de control ni invisibles/)).toBeInTheDocument();

      // nota de más de 500 caracteres (la pegó algo que ignora `maxLength`) o con un salto de línea
      fireEvent.change(note, { target: { value: 'x'.repeat(501) } });
      await userEvent.click(submit);
      expect(await within(dialog).findByText('Hasta 500 caracteres.')).toBeInTheDocument();
      fireEvent.change(note, { target: { value: '' } });
      await userEvent.type(note, 'uno{Enter}dos');
      await userEvent.click(submit);
      expect(await within(dialog).findByText('La nota no puede llevar saltos de línea ni caracteres de control.')).toBeInTheDocument();
      expect(writes()).toHaveLength(0);

      // corregir un campo quita su mensaje
      await userEvent.clear(note);
      expect(within(dialog).queryByText('La nota no puede llevar saltos de línea ni caracteres de control.')).toBeNull();

      // con todo corregido se envía una sola vez; 21474836.47 es el mayor importe que cabe (Integer.MAX_VALUE centavos)
      fireEvent.change(transaction, { target: { value: '  TX-5005  ' } });
      await userEvent.clear(amount);
      await userEvent.type(amount, '21474836.47');
      await userEvent.type(note, 'Confirmado');
      await userEvent.click(submit);
      await waitFor(() => expect(writes()).toEqual([{ url: registerUrl, method: 'POST', body: { transactionId: 'TX-5005', amountCents: 2_147_483_647, note: 'Confirmado' } }]));
    });

    it('registerDialogShowsConflictOn409And404', async () => {
      for (const status of [409, 404]) {
        calls = [];
        mockBackend(() => Response.json({ status, code: status === 409 ? 'CONFLICT' : 'NOT_FOUND', title: 'x' }, { status }));
        const { unmount } = render(<InboxView initial={WITH_OTHER} />);
        const { dialog, note, submit } = await openRegister();
        await userEvent.type(note, 'Confirmado');
        await userEvent.click(submit);
        // mensaje en el propio diálogo, que sigue abierto; ni éxito ni cierre, y la bandeja se vuelve a pedir
        expect(await within(dialog).findByRole('alert')).toHaveTextContent(/La fila ya no se puede registrar/);
        expect(screen.getByRole('dialog')).toBeInTheDocument();
        expect(screen.queryByText(registered)).toBeNull();
        await waitFor(() => expect(reads().length).toBeGreaterThan(0));
        unmount();
      }
    });

    it('registerDialogMarksTheFieldTheBackendRejected', async () => {
      for (const [field, text] of [['amountCents', amountInvalid], ['transactionId', 'Hasta 128 caracteres, sin caracteres de control ni invisibles.'], ['note', 'La nota no puede llevar saltos de línea ni caracteres de control.']] as const) {
        calls = [];
        mockBackend(() => Response.json({ status: 422, code: 'VALIDATION', title: 'x', field }, { status: 422 }));
        const { unmount } = render(<InboxView initial={WITH_OTHER} />);
        const { dialog, note, submit } = await openRegister();
        await userEvent.type(note, 'Confirmado');
        await userEvent.click(submit);
        // el rechazo del servidor cae en su campo y no en un error genérico; una validación rechazada no cambia la bandeja: no se relee
        expect(await within(dialog).findByText(text)).toBeInTheDocument();
        expect(within(dialog).queryByText('Algo ha fallado. Inténtalo de nuevo.')).toBeNull();
        expect(reads()).toHaveLength(0);
        unmount();
      }
    });

    it('registerDialogShowsAGenericMessageForOtherFailures', async () => {
      mockBackend(() => Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }));
      render(<InboxView initial={WITH_OTHER} />);
      const { dialog, note, submit } = await openRegister();
      await userEvent.type(note, 'Confirmado');
      await userEvent.click(submit);
      expect(await within(dialog).findByRole('alert')).toHaveTextContent('Algo ha fallado. Inténtalo de nuevo.');
      expect(screen.getByRole('dialog')).toBeInTheDocument();
    });

    it('registerDialogStaysOpenWhileTheRequestIsPending', async () => {
      let answer!: () => void;
      mockBackend(() => new Promise<Response>((resolve) => { answer = () => resolve(Response.json({ eventId: 'ev-9', created: true })); }));
      render(<InboxView initial={WITH_OTHER} />);
      const { dialog, transaction, note, submit } = await openRegister();
      await userEvent.type(note, 'Confirmado');
      await userEvent.click(submit);
      await waitFor(() => expect(writes()).toHaveLength(1));
      // mientras envía: Escape y clic fuera no lo cierran, y los campos no se pueden editar
      await userEvent.keyboard('{Escape}');
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(transaction).toBeDisabled();
      expect(note).toBeDisabled();
      answer();
      await waitFor(() => expect(dialog).not.toBeInTheDocument());
      expect(await screen.findByText(registered)).toBeInTheDocument();
    });

    it('registerDialogResetsOnEveryOpeningAndGivesTheFocusBack', async () => {
      render(<InboxView initial={WITH_OTHER} />);
      const opener = within(row(/TX-5005/)).getByRole('button', { name: /Registrar aviso/ });
      await userEvent.click(opener);
      const first = await screen.findByRole('dialog', { name: 'Registrar el aviso de pago' });
      await expectNoA11yViolations(first);
      await userEvent.clear(within(first).getByRole('textbox', { name: /Id de la transacción/ }));
      await userEvent.type(within(first).getByRole('textbox', { name: /Id de la transacción/ }), 'OTRA');
      await userEvent.type(within(first).getByRole('textbox', { name: /Nota/ }), 'algo');
      await userEvent.keyboard('{Escape}');
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      await waitFor(() => expect(opener).toHaveFocus());
      // la siguiente vez vuelve a empezar desde los datos de la fila
      const { transaction, amount, note } = await openRegister();
      expect(transaction).toHaveValue('TX-5005');
      expect(amount).toHaveValue('7.00');
      expect(note).toHaveValue('');
      expect(writes()).toHaveLength(0);
    });

    it('showsTheNoteOfARegisteredNoticeWhereItIsLinked', () => {
      // el aviso creado por «Registrar aviso» sale en «Avisos sin casar» con su nota: «Vincular a pedido» lo liquida como a cualquier otro
      render(<InboxView initial={{ ...INBOX, events: [event({ note: 'REGISTRADO: Confirmado en el panel de PagoPlux', registered: true })] }} />);
      const registeredRow = row(/TX-1001/);
      expect(within(registeredRow).getByText('REGISTRADO: Confirmado en el panel de PagoPlux')).toBeInTheDocument();
      expect(within(registeredRow).getByRole('button', { name: /Vincular/ })).toBeInTheDocument();
    });

    it('anUnknownQuarantineReasonStillRenders', () => {
      // un motivo que el backend no reconoce llega como UNKNOWN: se muestra una etiqueta genérica, no la clave en bruto
      const unknown = other({ kind: 'QUARANTINE', id: 'q-x', transactionId: null, state: null, amountCents: null, reason: 'UNKNOWN', failingFields: [] });
      render(<InboxView initial={{ ...INBOX, otherStates: [unknown] }} />);
      const table = screen.getByRole('table', { name: 'Avisos con otro estado' });
      expect(within(table).getByText('Motivo no reconocido')).toBeInTheDocument();
      expect(within(table).queryByText(/UNKNOWN/)).toBeNull();
      // sin estado no se puede registrar, pero la fila se puede descartar
      expect(within(table).queryByRole('button', { name: /Registrar aviso/ })).toBeNull();
      expect(within(table).getByRole('button', { name: /Descartar/ })).toBeInTheDocument();
    });
  });

  describe('«Enviar a revisión» (pedido reclamado y atascado)', () => {
    const WITH_STUCK: PagoPluxInbox = {
      ...INBOX,
      stuck: [stuck({}), stuck({ id: 'st-2', tenantSlug: null, purpose: 'MEMBERSHIP', purposeRef: 'M-20', amountCents: 900, status: 'SETTLING', note: 'java.lang.IllegalStateException', since: '2026-11-09T10:00:00Z' })],
    };
    const reviewUrl = '/bff/platform/pagoplux/inbox/intents/st-1/review';
    async function openReview() {
      await userEvent.click(within(screen.getByRole('row', { name: /BASIC:MONTHLY/ })).getByRole('button', { name: /Enviar a revisión/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Enviar el pedido a revisión' });
      return { dialog, note: within(dialog).getByRole('textbox', { name: /Nota/ }), submit: within(dialog).getByRole('button', { name: 'Enviar a revisión' }) };
    }

    it('showsSendToReviewOnlyOnClaimedStuckRows', async () => {
      const { container } = render(<InboxView initial={WITH_STUCK} />);
      const table = screen.getByRole('table', { name: 'Pedidos atascados' });
      expect(within(table).getByRole('columnheader', { name: 'Acciones' })).toBeInTheDocument();
      const claimed = within(table).getByRole('row', { name: /BASIC:MONTHLY/ });
      expect(within(claimed).getByRole('button', { name: /^Enviar a revisión\s*BASIC:MONTHLY$/ })).toBeInTheDocument();
      // un pedido liquidándose nunca se manda a revisión (el backend tampoco lo admite: 409)
      expect(within(within(table).getByRole('row', { name: /M-20/ })).queryByRole('button')).toBeNull();
      expect(within(table).getAllByRole('button')).toHaveLength(1);
      await expectNoA11yViolations(container);
    });

    it('sendToReviewPostsTheNote', async () => {
      mockBackend(() => new Response(null, { status: 200 }), { ...AFTER, stuck: [WITH_STUCK.stuck[1]!] });
      render(<InboxView initial={WITH_STUCK} />);
      const { dialog, note, submit } = await openReview();
      // el diálogo explica qué cambia: deja de bloquear pagos nuevos de la referencia, conserva la transacción y un PAGADO posterior aún lo liquida
      expect(within(dialog).getByText(/deja de bloquear nuevos pagos de la misma referencia/)).toBeInTheDocument();
      expect(within(dialog).getByText(/conserva su transacción/)).toBeInTheDocument();
      expect(within(dialog).getByText(/ese aviso todavía lo liquida/)).toBeInTheDocument();
      expect(within(dialog).getByText(/cuando el pago no está llegando/)).toBeInTheDocument();
      // la nota es obligatoria: el botón espera a que haya texto y no envía nada con espacios
      expect(submit).toBeDisabled();
      await userEvent.type(note, '   ');
      expect(submit).toBeDisabled();
      expect(writes()).toHaveLength(0);
      await userEvent.type(note, 'Sin cobro en el panel de PagoPlux   ');
      expect(submit).toBeEnabled();
      await userEvent.click(submit);
      await waitFor(() => expect(writes()).toEqual([{ url: reviewUrl, method: 'POST', body: { note: 'Sin cobro en el panel de PagoPlux' } }]));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(await screen.findByText('Pedido enviado a revisión')).toBeInTheDocument();
      // la bandeja se relee: el pedido ya no está atascado
      await waitFor(() => expect(reads().length).toBeGreaterThan(0));
      await waitFor(() => expect(screen.queryByRole('row', { name: /BASIC:MONTHLY/ })).toBeNull());
    });

    it('sendToReviewRejectsAControlCharacterBeforeSending', async () => {
      render(<InboxView initial={WITH_STUCK} />);
      const { dialog, note, submit } = await openReview();
      await userEvent.type(note, 'uno{Enter}dos');
      await userEvent.click(submit);
      expect(await within(dialog).findByText('La nota no puede llevar saltos de línea ni caracteres de control.')).toBeInTheDocument();
      expect(writes()).toHaveLength(0);
    });

    it('sendToReviewConflictClosesAndRefreshes', async () => {
      for (const status of [409, 404]) {
        calls = [];
        mockBackend(() => Response.json({ status, code: status === 409 ? 'CONFLICT' : 'NOT_FOUND', title: 'x' }, { status }));
        const { unmount } = render(<InboxView initial={WITH_STUCK} />);
        const { note, submit } = await openReview();
        await userEvent.type(note, 'Sin cobro');
        await userEvent.click(submit);
        // el pedido ya no es un reclamado atascado (le llegó su aviso, ya se liquida...): se cierra, se avisa y la bandeja se corrige sola
        await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
        expect(await screen.findByText(/El pedido ya no está reclamado y atascado/)).toBeInTheDocument();
        expect(screen.queryByText('Pedido enviado a revisión')).toBeNull();
        await waitFor(() => expect(reads().length).toBeGreaterThan(0));
        unmount();
      }
    });

    it('sendToReviewKeepsTheDialogOpenWithAMessageOnOtherFailures', async () => {
      mockBackend(() => Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }));
      render(<InboxView initial={WITH_STUCK} />);
      const { dialog, note, submit } = await openReview();
      await userEvent.type(note, 'Sin cobro');
      await userEvent.click(submit);
      expect(await within(dialog).findByRole('alert')).toHaveTextContent('Algo ha fallado. Inténtalo de nuevo.');
      expect(screen.getByRole('dialog')).toBeInTheDocument();
    });

    it('sendToReviewDialogIsAccessibleAndGivesTheFocusBack', async () => {
      render(<InboxView initial={WITH_STUCK} />);
      const opener = within(screen.getByRole('row', { name: /BASIC:MONTHLY/ })).getByRole('button', { name: /Enviar a revisión/ });
      await userEvent.click(opener);
      const dialog = await screen.findByRole('dialog', { name: 'Enviar el pedido a revisión' });
      await expectNoA11yViolations(dialog);
      await userEvent.type(within(dialog).getByRole('textbox', { name: /Nota/ }), 'algo');
      await userEvent.keyboard('{Escape}');
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      await waitFor(() => expect(opener).toHaveFocus());
      // la siguiente vez la nota vuelve vacía
      const { note } = await openReview();
      expect(note).toHaveValue('');
      expect(writes()).toHaveLength(0);
    });
  });

  describe('«Descartar» una fila de cuarentena', () => {
    /** os-5 PAGADO, os-6 sin nada legible, os-7 ANULADO y os-8 sin estado con un motivo que el backend ya no reconoce: todas de cuarentena. */
    const QUARANTINE_ROWS: OtherStateNotice[] = [
      ...OTHER_STATES,
      other({ kind: 'QUARANTINE', id: 'os-8', transactionId: null, state: null, amountCents: null, reason: 'UNKNOWN', failingFields: [], receivedAt: '2026-11-07T09:00:00Z' }),
    ];
    const WITH_QUARANTINE: PagoPluxInbox = { ...INBOX, otherStates: QUARANTINE_ROWS };
    const discardUrl = '/bff/platform/pagoplux/inbox/quarantine/os-5/discard';
    const row = (name: RegExp) => screen.getByRole('row', { name });
    const discarded = 'Fila de cuarentena descartada';
    const strongWarning = /Descártala solo si el panel de PagoPlux confirma que no hubo ningún cobro/;
    /** Abre el diálogo desde la fila indicada (por defecto la `TX-5005`, PAGADO) y devuelve el diálogo, su nota y su botón. */
    async function openDiscard(from: HTMLElement = row(/TX-5005/)) {
      await userEvent.click(within(from).getByRole('button', { name: /Descartar/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Descartar la fila de cuarentena' });
      return { dialog, note: within(dialog).getByRole('textbox', { name: /Nota/ }), submit: within(dialog).getByRole('button', { name: 'Descartar' }) };
    }
    const rowWith = (text: string) => within(screen.getByRole('table', { name: 'Avisos con otro estado' })).getAllByRole('row').find((r) => within(r).queryByText(text))!;

    it('showsDiscardOnEveryQuarantineRowButNotOnStoredNotices', async () => {
      const { container } = render(<InboxView initial={WITH_QUARANTINE} />);
      const table = screen.getByRole('table', { name: 'Avisos con otro estado' });
      const rows = within(table).getAllByRole('row').slice(1);
      expect(rows).toHaveLength(QUARANTINE_ROWS.length);
      // cada fila de cuarentena, sea cual sea su estado (PAGADO, otro, ninguno) o su motivo (también UNKNOWN), se puede descartar
      const quarantined = rows.filter((r) => within(r).queryByText('Cuarentena'));
      expect(quarantined).toHaveLength(4);
      for (const r of quarantined) expect(within(r).getAllByRole('button', { name: /^Descartar/ })).toHaveLength(1);
      expect(within(row(/TX-5005/)).getByRole('button', { name: /^Descartar\s*TX-5005$/ })).toBeInTheDocument();
      expect(within(rowWith('El cuerpo no es JSON')).getByRole('button', { name: /^Descartar/ })).toBeInTheDocument();
      expect(within(rowWith('Motivo no reconocido')).getByRole('button', { name: /^Descartar/ })).toBeInTheDocument();
      expect(within(row(/TX-5007/)).getByRole('button', { name: /^Descartar\s*TX-5007$/ })).toBeInTheDocument();
      // un aviso guardado (otro estado, con o sin pedido) ya está en «Avisos sin casar» o casado: no tiene acción aquí
      for (const tx of [/TX-5001/, /TX-5002/, /TX-5003/, /TX-5004/]) expect(within(row(tx)).queryByRole('button')).toBeNull();
      // «Registrar aviso» sigue solo en la PAGADO; en total: 4 «Descartar» y 1 «Registrar aviso»
      expect(within(table).getAllByRole('button', { name: /^Descartar/ })).toHaveLength(4);
      expect(within(table).getAllByRole('button', { name: /Registrar aviso/ })).toHaveLength(1);
      expect(within(table).getAllByRole('button')).toHaveLength(5);
      await expectNoA11yViolations(container);
    });

    it('discardQuarantineDialogPostsTheTrimmedNoteAndRefreshes', async () => {
      mockBackend(() => new Response(null, { status: 200 }), { ...INBOX, otherStates: QUARANTINE_ROWS.filter((n) => n.id !== 'os-5') });
      render(<InboxView initial={WITH_QUARANTINE} />);
      const { note, submit } = await openDiscard();
      // la nota es obligatoria: el botón espera a que haya texto y no envía nada con espacios
      expect(submit).toBeDisabled();
      await userEvent.type(note, '   ');
      expect(submit).toBeDisabled();
      expect(writes()).toHaveLength(0);
      await userEvent.type(note, '  Sin cobro en el panel de PagoPlux  ');
      expect(submit).toBeEnabled();
      await userEvent.click(submit);
      await waitFor(() => expect(writes()).toEqual([{ url: discardUrl, method: 'POST', body: { note: 'Sin cobro en el panel de PagoPlux' } }]));
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      expect(await screen.findByText(discarded)).toBeInTheDocument();
      // la bandeja se relee: la fila ya no está y las demás siguen
      await waitFor(() => expect(reads().length).toBeGreaterThan(0));
      await waitFor(() => expect(screen.queryByRole('row', { name: /TX-5005/ })).toBeNull());
      expect(row(/TX-5007/)).toBeInTheDocument();
    });

    it('discardQuarantineValidatesTheNoteBeforeCalling', async () => {
      render(<InboxView initial={WITH_QUARANTINE} />);
      const { dialog, note, submit } = await openDiscard();
      // vacía (el botón la frena; el formulario enviado de otra forma, también)
      expect(submit).toBeDisabled();
      fireEvent.submit(note.closest('form')!);
      expect(await within(dialog).findByText('Escribe una nota.')).toBeInTheDocument();
      expect(note).toHaveAttribute('aria-invalid', 'true');
      // de más de 500 caracteres (la pegó algo que ignora `maxLength`)
      fireEvent.change(note, { target: { value: 'x'.repeat(501) } });
      expect(within(dialog).queryByText('Escribe una nota.')).toBeNull();   // teclear quita el mensaje
      await userEvent.click(submit);
      expect(await within(dialog).findByText('Hasta 500 caracteres.')).toBeInTheDocument();
      // con un salto de línea
      fireEvent.change(note, { target: { value: '' } });
      await userEvent.type(note, 'uno{Enter}dos');
      await userEvent.click(submit);
      expect(await within(dialog).findByText('La nota no puede llevar saltos de línea ni caracteres de control.')).toBeInTheDocument();
      expect(writes()).toHaveLength(0);
      // el límite exacto sí se envía
      fireEvent.change(note, { target: { value: 'x'.repeat(500) } });
      await userEvent.click(submit);
      await waitFor(() => expect(writes()).toEqual([{ url: discardUrl, method: 'POST', body: { note: 'x'.repeat(500) } }]));
    });

    it('discardOfAPaidQuarantineRowShowsTheStrongWarning', async () => {
      render(<InboxView initial={WITH_QUARANTINE} />);
      const shortText = /sin crear ningún aviso ni tocar ningún pedido/;
      // PAGADO: el aviso fuerte (solo si el panel confirma que NO hubo cobro; si lo hubo, «Registrar aviso») y que el dinero queda sin traza
      const { dialog } = await openDiscard();
      const warning = within(dialog).getByText(strongWarning);
      expect(warning).toHaveTextContent(/Si hubo un cobro, no la descartes: usa «Registrar aviso»/);
      expect(warning).toHaveTextContent(/sin ninguna traza en el portal/);
      expect(warning.closest('[data-tone]')).toHaveAttribute('data-tone', 'warning');
      expect(dialog).toHaveAccessibleDescription(shortText);
      await userEvent.keyboard('{Escape}');
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      // otro estado legible, sin estado y con un motivo desconocido: sin el aviso fuerte (las dos últimas llevan el intermedio, ver abajo)
      for (const from of [() => row(/TX-5007/), () => rowWith('El cuerpo no es JSON'), () => rowWith('Motivo no reconocido')]) {
        const { dialog: short } = await openDiscard(from());
        expect(within(short).queryByText(strongWarning)).toBeNull();
        expect(within(short).queryByText(/Registrar aviso/)).toBeNull();
        expect(short).toHaveAccessibleDescription(shortText);
        await userEvent.keyboard('{Escape}');
        await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      }
      expect(writes()).toHaveLength(0);
    });

    it('discardOfAQuarantineRowWithoutAStateShowsTheIntermediateHint', async () => {
      render(<InboxView initial={WITH_QUARANTINE} />);
      const unreadableHint = /El aviso no se pudo leer: podría corresponder a un cobro\. Comprueba el panel de PagoPlux antes de descartarlo\./;
      // sin estado legible (cuerpo que no es JSON, motivo desconocido): puede ser un cobro, así que lleva el aviso intermedio y no el fuerte
      for (const from of [() => rowWith('El cuerpo no es JSON'), () => rowWith('Motivo no reconocido')]) {
        const { dialog } = await openDiscard(from());
        const hint = within(dialog).getByText(unreadableHint);
        expect(hint.closest('[data-tone]')).toHaveAttribute('data-tone', 'info');
        expect(within(dialog).queryByText(strongWarning)).toBeNull();
        expect(within(dialog).queryByText(/Registrar aviso/)).toBeNull();
        await userEvent.keyboard('{Escape}');
        await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      }
      // PAGADO: sigue con el aviso fuerte (R4) y sin el intermedio
      const { dialog: paid } = await openDiscard();
      expect(within(paid).getByText(strongWarning).closest('[data-tone]')).toHaveAttribute('data-tone', 'warning');
      expect(within(paid).queryByText(unreadableHint)).toBeNull();
      await userEvent.keyboard('{Escape}');
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      // estado legible que no es PAGADO (ANULADO): ninguno de los dos
      const { dialog: readable } = await openDiscard(row(/TX-5007/));
      expect(within(readable).queryByText(unreadableHint)).toBeNull();
      expect(within(readable).queryByText(strongWarning)).toBeNull();
      expect(writes()).toHaveLength(0);
    });

    it('discardQuarantineConflictAndNotFoundCloseAndRefresh', async () => {
      for (const status of [409, 404]) {
        calls = [];
        mockBackend(() => Response.json({ status, code: status === 409 ? 'CONFLICT' : 'NOT_FOUND', title: 'x' }, { status }));
        const { unmount } = render(<InboxView initial={WITH_QUARANTINE} />);
        const { dialog, note, submit } = await openDiscard();
        await userEvent.type(note, 'No era un cobro');
        await userEvent.click(submit);
        // otra persona ya la resolvió (o no existe): mensaje en el propio diálogo, ningún aviso de éxito y la bandeja se relee
        expect(await within(dialog).findByRole('alert')).toHaveTextContent(/La fila ya no se puede descartar: ya se resolvió o ya no existe/);
        expect(screen.queryByText(discarded)).toBeNull();
        await waitFor(() => expect(reads().length).toBeGreaterThan(0));
        unmount();
      }
    });

    it('discardQuarantineShowsAGenericMessageForOtherFailures', async () => {
      mockBackend(() => Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }));
      render(<InboxView initial={WITH_QUARANTINE} />);
      const { dialog, note, submit } = await openDiscard();
      await userEvent.type(note, 'No era un cobro');
      await userEvent.click(submit);
      expect(await within(dialog).findByRole('alert')).toHaveTextContent('Algo ha fallado. Inténtalo de nuevo.');
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(screen.queryByText(discarded)).toBeNull();
    });

    it('discardQuarantineDialogStaysOpenWhileTheRequestIsPending', async () => {
      let answer!: () => void;
      mockBackend(() => new Promise<Response>((resolve) => { answer = () => resolve(new Response(null, { status: 200 })); }));
      render(<InboxView initial={WITH_QUARANTINE} />);
      const { dialog, note, submit } = await openDiscard();
      await userEvent.type(note, 'No era un cobro');
      await userEvent.click(submit);
      await waitFor(() => expect(writes()).toHaveLength(1));
      // mientras envía: Escape no lo cierra y la nota no se puede editar
      await userEvent.keyboard('{Escape}');
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(note).toBeDisabled();
      answer();
      await waitFor(() => expect(dialog).not.toBeInTheDocument());
      expect(await screen.findByText(discarded)).toBeInTheDocument();
    });

    it('discardQuarantineDialogResetsOnEveryOpeningAndGivesTheFocusBack', async () => {
      render(<InboxView initial={WITH_QUARANTINE} />);
      const opener = within(row(/TX-5005/)).getByRole('button', { name: /Descartar/ });
      const { dialog, note } = await openDiscard();
      await expectNoA11yViolations(dialog);
      await userEvent.type(note, 'algo');
      await userEvent.keyboard('{Escape}');
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      await waitFor(() => expect(opener).toHaveFocus());
      // la siguiente vez la nota vuelve vacía
      expect((await openDiscard()).note).toHaveValue('');
      expect(writes()).toHaveLength(0);
    });
  });

  describe('«Anular registro» de un aviso registrado', () => {
    const REGISTERED = event({ registered: true, note: 'REGISTRADO: Confirmado en el panel de PagoPlux' });
    const WITH_REGISTERED: PagoPluxInbox = { ...INBOX, events: [REGISTERED, event({ id: 'ev-2', transactionId: 'TX-1002' })], otherStates: [] };
    /** Tras anular: el aviso ya no existe y su fila de cuarentena vuelve a «Avisos con otro estado». */
    const BACK: PagoPluxInbox = {
      ...INBOX, events: [WITH_REGISTERED.events[1]!],
      otherStates: [other({ kind: 'QUARANTINE', id: 'os-5', transactionId: 'TX-5005', state: 'PAGADO', amountCents: 700, reason: 'INVALID_FIELDS', failingFields: ['amount'] })],
    };
    const annulUrl = '/bff/platform/pagoplux/inbox/events/ev-1/annul';
    const annulled = 'Registro anulado: la fila volvió a «Avisos con otro estado» y se puede registrar de nuevo.';
    const row = (name: RegExp) => screen.getByRole('row', { name });
    async function openAnnul() {
      await userEvent.click(within(row(/TX-1001/)).getByRole('button', { name: /Anular registro/ }));
      const dialog = await screen.findByRole('alertdialog', { name: '¿Anular el registro del aviso?' });
      return { dialog, confirm: within(dialog).getByRole('button', { name: 'Anular registro' }) };
    }

    it('registeredUnmatchedNoticesOfferAnnulInsteadOfDiscard', async () => {
      const { container } = render(<InboxView initial={WITH_REGISTERED} />);
      const registered = row(/TX-1001/);
      // un aviso registrado a mano: «Vincular» y «Anular registro»; «Descartar» ya no (el backend lo rechaza con 409)
      expect(within(registered).getByRole('button', { name: /^Vincular\s*TX-1001$/ })).toBeInTheDocument();
      expect(within(registered).getByRole('button', { name: /^Anular registro\s*TX-1001$/ })).toBeInTheDocument();
      expect(within(registered).queryByRole('button', { name: /Descartar/ })).toBeNull();
      expect(within(registered).getAllByRole('button')).toHaveLength(2);
      // uno que no se registró a mano (el del webhook) conserva «Descartar» y no se puede anular
      const plain = row(/TX-1002/);
      expect(within(plain).getByRole('button', { name: /^Vincular\s*TX-1002$/ })).toBeInTheDocument();
      expect(within(plain).getByRole('button', { name: /^Descartar\s*TX-1002$/ })).toBeInTheDocument();
      expect(within(plain).queryByRole('button', { name: /Anular registro/ })).toBeNull();
      await expectNoA11yViolations(container);
    });

    it('aNoticeFromABackendThatDoesNotSendRegisteredKeepsDiscard', () => {
      // el frontend puede desplegarse antes que el backend: sin `registered` el aviso se trata como no registrado
      const old = { ...event({}), registered: undefined } as unknown as InboxEvent;
      render(<InboxView initial={{ ...INBOX, events: [old] }} />);
      expect(within(row(/TX-1001/)).getByRole('button', { name: /Descartar/ })).toBeInTheDocument();
      expect(within(row(/TX-1001/)).queryByRole('button', { name: /Anular registro/ })).toBeNull();
    });

    it('annulConfirmsThenCallsTheApiAndRefreshes', async () => {
      mockBackend(() => new Response(null, { status: 200 }), BACK);
      render(<InboxView initial={WITH_REGISTERED} />);
      const { dialog, confirm } = await openAnnul();
      // confirmación sin campo de nota: el aviso se borra, su fila vuelve a «Avisos con otro estado» y se registra de nuevo con los datos correctos
      expect(within(dialog).queryByRole('textbox')).toBeNull();
      expect(dialog).toHaveAccessibleDescription(/El aviso TX-1001 por/);
      expect(dialog).toHaveAccessibleDescription(/se borra de «Avisos sin casar»/);
      expect(dialog).toHaveAccessibleDescription(/su fila de cuarentena vuelve a «Avisos con otro estado»/);
      expect(dialog).toHaveAccessibleDescription(/registrarla de nuevo con los datos correctos/);
      expect(dialog).toHaveAccessibleDescription(/No liquida nada ni toca ningún pedido/);
      expect(writes()).toHaveLength(0);
      await userEvent.click(confirm);
      await waitFor(() => expect(writes()).toEqual([{ url: annulUrl, method: 'POST', body: undefined }]));
      await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
      expect(await screen.findByText(annulled)).toBeInTheDocument();
      // la bandeja se relee: el aviso ya no está y su fila vuelve, lista para «Registrar aviso»
      await waitFor(() => expect(reads().length).toBeGreaterThan(0));
      await waitFor(() => expect(screen.queryByRole('row', { name: /TX-1001/ })).toBeNull());
      expect(within(await screen.findByRole('row', { name: /TX-5005/ })).getByRole('button', { name: /Registrar aviso/ })).toBeInTheDocument();
    });

    it('annulCancelCallsNothingAndGivesTheFocusBack', async () => {
      render(<InboxView initial={WITH_REGISTERED} />);
      const opener = within(row(/TX-1001/)).getByRole('button', { name: /Anular registro/ });
      const { dialog } = await openAnnul();
      await expectNoA11yViolations(dialog);
      await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
      await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
      await waitFor(() => expect(opener).toHaveFocus());
      expect(writes()).toHaveLength(0);
    });

    it('annulConflictClosesAndRefreshes', async () => {
      // 409: ya no se puede anular (vinculado, cerrado, real o sin fila de origen); 404: ya no existe (otra persona lo anuló)
      for (const status of [409, 404]) {
        calls = [];
        mockBackend(() => Response.json({ status, code: status === 409 ? 'CONFLICT' : 'NOT_FOUND', title: 'x' }, { status }));
        const { unmount } = render(<InboxView initial={WITH_REGISTERED} />);
        const { confirm } = await openAnnul();
        await userEvent.click(confirm);
        await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
        const toast = await screen.findByText(/El aviso ya no se puede anular/);
        expect(toast).toBeInTheDocument();
        expect(screen.queryByText(annulled)).toBeNull();
        await waitFor(() => expect(reads().length).toBeGreaterThan(0));
        // el único 409 realista es NO_SOURCE (registrado antes de v2.16.0 o con la versión anterior): el texto lo dice y manda a la receta SQL del runbook
        expect(toast).toHaveTextContent(/ya se vinculó a un pedido o se cerró/);
        expect(toast).toHaveTextContent(/no tiene fila de origen \(se registró antes de v2\.16\.0 o con la versión anterior\)/);
        expect(toast).toHaveTextContent(/receta SQL de docs\/deploy\.md §54\.9/);
        // y ya no culpa a «Registrar aviso»: es falso para un aviso que sí creó
        expect(toast).not.toHaveTextContent(/no lo creó «Registrar aviso»/);
        unmount();
      }
    });

    it('annulKeepsTheDialogOpenWithAMessageOnOtherFailures', async () => {
      mockBackend(() => Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }));
      render(<InboxView initial={WITH_REGISTERED} />);
      const { confirm } = await openAnnul();
      await userEvent.click(confirm);
      expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
      expect(screen.getByRole('alertdialog')).toBeInTheDocument();
      expect(screen.queryByText(annulled)).toBeNull();
    });

    it('theRegisterDialogNoLongerSaysNoticesCannotBeCorrected', async () => {
      render(<InboxView initial={{ ...INBOX, otherStates: OTHER_STATES }} />);
      await userEvent.click(within(row(/TX-5005/)).getByRole('button', { name: /Registrar aviso/ }));
      const dialog = await screen.findByRole('dialog', { name: 'Registrar el aviso de pago' });
      // ya no es verdad que no se pueda corregir: se comprueba dos veces y un registro equivocado se deshace con «Anular registro»
      expect(dialog).not.toHaveAccessibleDescription(/no se pueden corregir/);
      expect(dialog).toHaveAccessibleDescription(/Comprueba dos veces el id de la transacción y el importe contra el panel de PagoPlux/);
      expect(dialog).toHaveAccessibleDescription(/lo deshaces con «Anular registro» en «Avisos sin casar» y vuelves a registrar la fila con los datos correctos/);
      // y solo mientras el aviso siga sin vincular: vinculado a un pedido ya no se anula (409)
      expect(dialog).toHaveAccessibleDescription(/si te equivocas, mientras no se haya vinculado a un pedido, lo deshaces con «Anular registro»/);
    });
  });
});
