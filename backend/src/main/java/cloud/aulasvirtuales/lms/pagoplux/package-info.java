/**
 * Group: PagoPlux Module
 *
 * PagoPlux: payment orders, notices received from the webhook, correlation and settlement, {@code pagoplux.*} portal settings and review
 * inbox (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.1). It does not import {@code billing} or {@code membership}: those
 * implement or consume the root's SPI, and only the root's types are the module's API.
 */
@org.springframework.modulith.ApplicationModule(displayName = "PagoPlux")
package cloud.aulasvirtuales.lms.pagoplux;
