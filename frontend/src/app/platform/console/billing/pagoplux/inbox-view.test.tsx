import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { formatUsd } from '@/lib/billing/money';
import type { InboxCandidate, InboxEvent, InboxIntent, PagoPluxInbox, StuckIntent } from '@/lib/platform-pagoplux/types';
import { InboxView } from './inbox-view';

const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
const T1 = '00000000-0000-4000-8000-0000000000a1';
const T2 = '00000000-0000-4000-8000-0000000000b2';

const event = (over: Partial<InboxEvent>): InboxEvent => ({
  id: 'ev-1', transactionId: 'TX-1001', state: 'PAGADO', amountCents: 2_500, cardIssuer: 'VISA', cardType: 'CREDITO', tipoPago: 'TC', voucher: 'V-1',
  paidAt: '2026-11-10T15:00:00Z', receivedAt: '2026-11-10T15:00:05Z', note: null, candidates: [], ...over,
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
};
const EMPTY: PagoPluxInbox = { events: [], intents: [], stuck: [] };
const AFTER: PagoPluxInbox = { events: [INBOX.events[1]!], intents: INBOX.intents, stuck: [] };
/** Candidato que el backend calcula para un aviso (`UnmatchedEvent.candidates`): la misma forma, sin transacción ni nota. */
const candidate = (over: Partial<InboxCandidate>): InboxCandidate => ({
  id: 'in-5', tenantId: T1, tenantSlug: 'academia-c', purpose: 'MEMBERSHIP', purposeRef: 'M-11', amountCents: 2_500, status: 'PENDING',
  createdAt: '2026-11-10T14:50:00Z', ...over,
});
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
    render(<InboxView initial={{ events: [event({})], intents: [INBOX.intents[0]!], stuck: [] }} />);
    await userEvent.click(screen.getByRole('button', { name: /Vincular/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/que se pueda vincular/)).toBeInTheDocument();
    expect(within(dialog).getByText(/libérala antes con «Liberar»/)).toBeInTheDocument();
    expect(within(dialog).queryByRole('combobox')).toBeNull();
    expect(within(dialog).getByRole('button', { name: 'Vincular' })).toBeDisabled();
  });

  it('explains there is nothing to link to when no order in review has the same amount', async () => {
    const lonely: PagoPluxInbox = { events: [event({ amountCents: 7_000 })], intents: INBOX.intents, stuck: [] };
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
    mockBackend(() => new Response(null, { status: 200 }), { events: INBOX.events, intents: INBOX.intents.slice(1), stuck: [] });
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
    render(<InboxView initial={{ events: [], intents: INBOX.intents, stuck: [] }} />);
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

  it('lists stuck orders read only, oldest first as the backend sends them', async () => {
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
    // solo lectura: ninguna acción
    expect(within(table).queryAllByRole('button')).toHaveLength(0);
    await expectNoA11yViolations(container);
  });

  it('says there are no stuck orders when only that list is empty, and is not empty when only stuck orders remain', () => {
    const { unmount } = render(<InboxView initial={INBOX} />);
    expect(screen.getByText('No hay pedidos atascados.')).toBeInTheDocument();
    unmount();
    render(<InboxView initial={{ events: [], intents: [], stuck: [stuck({})] }} />);
    expect(screen.queryByText('La bandeja está vacía')).toBeNull();
    expect(screen.getByRole('table', { name: 'Pedidos atascados' })).toBeInTheDocument();
    expect(screen.getByText('No hay avisos sin casar.')).toBeInTheDocument();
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
});
