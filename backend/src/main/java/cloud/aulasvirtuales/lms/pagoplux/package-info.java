/**
 * Group: Módulo PagoPlux
 *
 * PagoPlux: pedidos de pago, avisos recibidos del webhook, correlación y liquidación, ajustes de portal {@code pagoplux.*} y bandeja de
 * revisión (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.1). No importa {@code billing} ni {@code membership}: estos
 * implementan o consumen la SPI de la raíz, y solo los tipos de la raíz son API del módulo.
 */
@org.springframework.modulith.ApplicationModule(displayName = "PagoPlux")
package cloud.aulasvirtuales.lms.pagoplux;
