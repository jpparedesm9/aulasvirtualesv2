/**
 * Group: Módulo Retiros
 *
 * Retiros: solicitudes de la institución, comisión, aprobación manual del superadmin y panel de pagos del portal (spec cobros C). Este
 * módulo no expone API en su raíz: todo vive en {@code internal} y solo conoce el libro mayor de {@code membership} por su API pública.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Retiros")
package cloud.aulasvirtuales.lms.withdrawal;
