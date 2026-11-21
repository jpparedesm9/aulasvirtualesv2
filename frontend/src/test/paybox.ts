/**
 * Lo que el Paybox real entrega a `onAuthorize` tras un cobro aprobado, tal como se capturó en el sandbox de PagoPlux el 2026-11-21 (sin los
 * valores personales): el `id_transaccion` es el UUID del aviso y va dentro de `detail`, NO en el nivel superior. Las pruebas que simulan un
 * pago usan esta forma; una respuesta plana pasaba en verde y el Paybox real nunca la mandaba.
 */
export function payboxSucceeded(id: string, detail: Record<string, unknown> = {}) {
  return {
    code: 0,
    description: 'Transacción procesada correctamente.',
    status: 'succeeded',
    detail: { id_transaccion: id, state: 'PAGADO', tipoPago: 'TARJETA', amount: 7, ...detail },
  };
}
