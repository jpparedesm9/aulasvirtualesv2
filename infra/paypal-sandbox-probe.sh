#!/usr/bin/env bash
# Sonda del sandbox de PayPal: comprueba lo que el código supone de PayPal y no se puede probar contra FakePayPal
# (ADR-0121 y backlog «Sandbox de PayPal antes de desplegar»). SOLO sandbox; macOS (date -v) con curl y jq.
#
# Pide el Client ID y el Secret por teclado (el Secret sin eco) o los toma de PAYPAL_CLIENT_ID / PAYPAL_CLIENT_SECRET.
# No los guarda ni los imprime; tampoco pasan por la línea de órdenes de curl (van por -K desde stdin).
# La salida no lleva secretos: se puede pegar tal cual.
#
#   ./infra/paypal-sandbox-probe.sh list
#       Ids (I-…) de las suscripciones activadas en los últimos 7 días, según los webhooks (el portal no los muestra).
#
#   ./infra/paypal-sandbox-probe.sh check I-XXXXXXXXXXXX
#       Lee la suscripción, sus transacciones de los últimos 35 días y los webhooks PAYMENT.SALE.COMPLETED/REFUNDED/REVERSED.
#       RESULTADO ventana-35-dias: PayPal acepta la ventana que usa el repaso.
#       RESULTADO id-venta: el id de cada transacción es el id de venta (resource.id) que trae el webhook.
#       Estado de cada venta en GET /v1/payments/sale/{id} (el repaso de reembolsos perdidos, ADR-0122, espera «refunded»
#       tras un reembolso total). RESULTADO estado-venta: lo comprueba si alguna transacción figura reembolsada.
#
#   ./infra/paypal-sandbox-probe.sh daily-plan
#       Crea un producto, un plan diario de 1 USD y una suscripción, e imprime el enlace para aprobarla con una cuenta buyer.
#       Sirve para ver si PayPal cobra la renovación antes de next_billing_time (posible doble cobro de la sucesora).
#
#   ./infra/paypal-sandbox-probe.sh cancel I-XXXXXXXXXXXX
#       Cancela una suscripción de prueba creada con daily-plan. Se niega si su plan no es diario (no toca planes reales).
set -euo pipefail

API=https://api-m.sandbox.paypal.com
# Solo para probar la sonda contra un servidor falso local; nunca otra cosa que 127.0.0.1.
if [[ -n ${PAYPAL_PROBE_API:-} ]]; then
  [[ $PAYPAL_PROBE_API == http://127.0.0.1:* ]] || { echo "PAYPAL_PROBE_API solo admite http://127.0.0.1:<puerto>"; exit 1; }
  API=$PAYPAL_PROBE_API
fi
command -v jq >/dev/null || { echo "Falta jq"; exit 1; }

usage() { sed -n '2,24p' "$0" | sed 's/^# \{0,1\}//'; exit 2; }

ask_creds() {
  : "${PAYPAL_CLIENT_ID:=}" "${PAYPAL_CLIENT_SECRET:=}"
  [[ -n $PAYPAL_CLIENT_ID ]] || read -r -p "Client ID (sandbox): " PAYPAL_CLIENT_ID
  [[ -n $PAYPAL_CLIENT_SECRET ]] || { read -r -s -p "Secret (sandbox, no se muestra): " PAYPAL_CLIENT_SECRET; echo; }
}

token() {
  local body
  body=$(curl -sS --max-time 30 -K - -d grant_type=client_credentials "$API/v1/oauth2/token" \
    <<<"user = \"$PAYPAL_CLIENT_ID:$PAYPAL_CLIENT_SECRET\"")
  TOKEN=$(jq -r '.access_token // empty' <<<"$body" 2>/dev/null || true)
  [[ -n $TOKEN ]] || { echo "PayPal rechazó las credenciales: $(jq -r '.error_description // .error // "sin detalle"' <<<"$body" 2>/dev/null)"; exit 1; }
}

# call MÉTODO RUTA [JSON] → deja CODE y BODY
call() {
  local out
  if [[ $# -ge 3 ]]; then
    out=$(curl -sS --max-time 30 -X "$1" -w '\n%{http_code}' -K - -H 'Content-Type: application/json' -d "$3" "$API$2" \
      <<<"header = \"Authorization: Bearer $TOKEN\"")
  else
    out=$(curl -sS --max-time 30 -X "$1" -w '\n%{http_code}' -K - "$API$2" <<<"header = \"Authorization: Bearer $TOKEN\"")
  fi
  CODE=${out##*$'\n'}
  BODY=${out%$'\n'*}
}

detail() { jq -c '.details // .message // .' <<<"$BODY" 2>/dev/null || printf '%s' "$BODY" | head -c 300; }

check() {
  local sub=$1 to from tx sales ev
  call GET "/v1/billing/subscriptions/$sub"
  [[ $CODE == 200 ]] || { echo "No se pudo leer la suscripción $sub (HTTP $CODE): $(detail)"; exit 1; }
  echo "== Suscripción $sub (consultada $(date -u +%Y-%m-%dT%H:%M:%SZ))"
  jq -r '"estado: \(.status)\nplan: \(.plan_id)\nstart_time: \(.start_time)\nnext_billing_time: \(.billing_info.next_billing_time // "-")\nlast_payment: \(.billing_info.last_payment.time // "-") \(.billing_info.last_payment.amount.value // "") \(.billing_info.last_payment.amount.currency_code // "")\nciclos: \([.billing_info.cycle_executions[]? | "\(.tenure_type) completados=\(.cycles_completed)"] | join(", "))"' <<<"$BODY"

  to=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  from=$(date -u -v-35d +%Y-%m-%dT%H:%M:%SZ)
  # Los eventos de webhook no admiten 35 días de búsqueda ("Search duration exceeds max interval"): 7 bastan para un pago de prueba.
  evfrom=$(date -u -v-7d +%Y-%m-%dT%H:%M:%SZ)
  call GET "/v1/billing/subscriptions/$sub/transactions?start_time=$from&end_time=$to"
  echo
  echo "== Transacciones, ventana de 35 días: HTTP $CODE"
  if [[ $CODE != 200 ]]; then echo "RESULTADO ventana-35-dias: FALLA $(detail)"; exit 1; fi
  echo "RESULTADO ventana-35-dias: OK"
  jq -r '.transactions[]? | "  \(.id)  \(.status)  \(.time)  \(.amount_with_breakdown.gross_amount.value) \(.amount_with_breakdown.gross_amount.currency_code)  comisión \(.amount_with_breakdown.fee_amount.value // "-")"' <<<"$BODY"
  tx=$(jq -r '[.transactions[]?.id] | join(" ")' <<<"$BODY")
  TXBODY=$BODY

  call GET "/v1/notifications/webhooks-events?event_type=PAYMENT.SALE.COMPLETED&page_size=100&start_time=$evfrom&end_time=$to"
  echo
  echo "== Webhooks PAYMENT.SALE.COMPLETED de esta suscripción: HTTP $CODE"
  [[ $CODE == 200 ]] || { echo "RESULTADO id-venta: SIN DATOS (no se pudieron leer los eventos: $(detail))"; return; }
  jq -r --arg s "$sub" '.events[]? | select(.resource.billing_agreement_id == $s) | "  evento \(.id)  venta \(.resource.id)  \(.resource.state // .resource.status // "-")  \(.create_time)"' <<<"$BODY"
  sales=$(jq -r --arg s "$sub" '[.events[]? | select(.resource.billing_agreement_id == $s) | .resource.id] | unique | join(" ")' <<<"$BODY")
  if [[ -z $sales ]]; then
    echo "RESULTADO id-venta: SIN DATOS (ningún webhook de venta todavía; ¿webhook registrado? espera unos minutos y repite)"
  else
    local missing="" s
    for s in $sales; do [[ " $tx " == *" $s "* ]] || missing+=" $s"; done
    if [[ -z $missing ]]; then echo "RESULTADO id-venta: OK (todas las ventas del webhook aparecen con el mismo id en transacciones)"
    else echo "RESULTADO id-venta: FALLA (ventas del webhook sin transacción con el mismo id:$missing)"; fi
  fi

  if [[ -n $tx ]]; then
    echo
    echo "== Estado de cada venta (GET /v1/payments/sale/{id})"
    local t st refunded_tx mismatch=""
    refunded_tx=$(jq -r '[.transactions[]? | select(.status == "REFUNDED" or .status == "PARTIALLY_REFUNDED") | .id] | join(" ")' <<<"$TXBODY")
    for t in $tx; do
      call GET "/v1/payments/sale/$t"
      if [[ $CODE == 200 ]]; then st=$(jq -r '.state // "-"' <<<"$BODY"); else st="HTTP $CODE $(detail)"; fi
      echo "  $t  $st"
      [[ " $refunded_tx " == *" $t "* && $st != refunded && $st != partially_refunded ]] && mismatch+=" $t"
    done
    if [[ -z $refunded_tx ]]; then echo "RESULTADO estado-venta: SIN DATOS (ninguna venta reembolsada todavía)"
    elif [[ -z $mismatch ]]; then echo "RESULTADO estado-venta: OK (las ventas reembolsadas responden refunded/partially_refunded)"
    else echo "RESULTADO estado-venta: FALLA (reembolsadas en transacciones pero no en la venta:$mismatch)"; fi
  fi

  for ev in PAYMENT.SALE.REFUNDED PAYMENT.SALE.REVERSED; do
    call GET "/v1/notifications/webhooks-events?event_type=$ev&page_size=100&start_time=$evfrom&end_time=$to"
    [[ $CODE == 200 ]] || continue
    echo
    echo "== Webhooks $ev ligados a estas ventas (forma del recurso)"
    jq -r --arg s "$sub" --arg sales " $sales " '.events[]?
      | ((.resource.sale_id // .resource.id) // "~") as $r
      | select(.resource.billing_agreement_id == $s or ($sales | contains(" " + $r + " ")))
      | "  evento \(.id)  \(.create_time)\n    claves: \(.resource | keys | join(","))\n    id=\(.resource.id) sale_id=\(.resource.sale_id // "-") billing_agreement_id=\(.resource.billing_agreement_id // "-") importe=\(.resource.amount.total // .resource.amount.value // "-") estado=\(.resource.state // .resource.status // "-")"' <<<"$BODY"
  done
}

list() {
  local to from
  to=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  from=$(date -u -v-7d +%Y-%m-%dT%H:%M:%SZ)
  call GET "/v1/notifications/webhooks-events?event_type=BILLING.SUBSCRIPTION.ACTIVATED&page_size=100&start_time=$from&end_time=$to"
  [[ $CODE == 200 ]] || { echo "No se pudieron leer los eventos (HTTP $CODE): $(detail)"; exit 1; }
  echo "== Suscripciones activadas en los últimos 7 días (la más reciente primero)"
  jq -r '[.events[]? | {t: .create_time, id: .resource.id, plan: .resource.plan_id}] | sort_by(.t) | reverse | .[]
    | "  \(.id)  activada \(.t)  plan \(.plan)"' <<<"$BODY"
}

daily_plan() {
  local product plan
  call POST /v1/catalogs/products '{"name":"Sonda Aulas Virtuales (sandbox)","type":"SERVICE","category":"SOFTWARE"}'
  [[ $CODE == 201 ]] || { echo "No se pudo crear el producto (HTTP $CODE): $(detail)"; exit 1; }
  product=$(jq -r .id <<<"$BODY")
  call POST /v1/billing/plans "$(jq -nc --arg p "$product" '{product_id:$p, name:"Sonda diaria 1 USD", status:"ACTIVE",
    billing_cycles:[{frequency:{interval_unit:"DAY",interval_count:1}, tenure_type:"REGULAR", sequence:1, total_cycles:0,
                     pricing_scheme:{fixed_price:{value:"1",currency_code:"USD"}}}],
    payment_preferences:{auto_bill_outstanding:true, payment_failure_threshold:1}}')"
  [[ $CODE == 201 ]] || { echo "No se pudo crear el plan (HTTP $CODE): $(detail)"; exit 1; }
  plan=$(jq -r .id <<<"$BODY")
  call POST /v1/billing/subscriptions "$(jq -nc --arg p "$plan" '{plan_id:$p, application_context:{brand_name:"Sonda",
    user_action:"SUBSCRIBE_NOW", return_url:"https://example.com/aprobada", cancel_url:"https://example.com/cancelada"}}')"
  [[ $CODE == 201 ]] || { echo "No se pudo crear la suscripción (HTTP $CODE): $(detail)"; exit 1; }
  echo "producto: $product"
  echo "plan: $plan"
  echo "suscripción: $(jq -r .id <<<"$BODY")"
  echo "aprobar en: $(jq -r '.links[] | select(.rel=="approve") | .href' <<<"$BODY")"
  echo
  echo "Abre el enlace en una ventana privada, entra con una cuenta buyer (personal) del sandbox y aprueba."
  echo "Luego: check <suscripción> enseguida (anota next_billing_time) y otra vez a las 24-48 h."
}

[[ $# -ge 1 ]] || usage
cancel_daily() {
  local sub=$1 plan unit st
  call GET "/v1/billing/subscriptions/$sub"
  [[ $CODE == 200 ]] || { echo "No se pudo leer $sub: HTTP $CODE $(detail)"; exit 1; }
  st=$(jq -r '.status' <<<"$BODY"); plan=$(jq -r '.plan_id' <<<"$BODY")
  call GET "/v1/billing/plans/$plan"
  [[ $CODE == 200 ]] || { echo "No se pudo leer el plan $plan: HTTP $CODE $(detail)"; exit 1; }
  unit=$(jq -r '[.billing_cycles[]? | select(.tenure_type == "REGULAR") | .frequency.interval_unit] | first // "-"' <<<"$BODY")
  if [[ $unit != DAY ]]; then echo "NO se cancela $sub: su plan $plan es de periodo $unit, no diario (solo se cancelan las de daily-plan)"; exit 1; fi
  if [[ $st == CANCELLED ]]; then echo "$sub ya estaba CANCELLED"; return; fi
  call POST "/v1/billing/subscriptions/$sub/cancel" '{"reason":"Fin de la prueba de la sonda"}'
  [[ $CODE == 204 ]] || { echo "PayPal no la canceló: HTTP $CODE $(detail)"; exit 1; }
  call GET "/v1/billing/subscriptions/$sub"
  echo "$sub (plan diario $plan): estado ahora $(jq -r '.status' <<<"$BODY")"
}

case $1 in
  check) [[ $# -eq 2 && $2 == I-* ]] || usage; ask_creds; token; check "$2" ;;
  list) ask_creds; token; list ;;
  daily-plan) ask_creds; token; daily_plan ;;
  cancel) [[ $# -eq 2 && $2 == I-* ]] || usage; ask_creds; token; cancel_daily "$2" ;;
  *) usage ;;
esac
