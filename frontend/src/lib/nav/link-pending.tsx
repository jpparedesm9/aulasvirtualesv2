'use client';
import { useLinkStatus } from 'next/link';
import { useEffect } from 'react';
import { beginNavigation } from './pending';

/**
 * Function: useReportLinkPending
 *
 * Registra la navegación pendiente de un enlace en las señales globales (`useLinkStatus` exige estar DENTRO del <Link>).
 *
 * Returns:
 *
 *    `true` mientras el enlace navega.
 */
export function useReportLinkPending(): boolean {
  const { pending } = useLinkStatus();
  useEffect(() => (pending ? beginNavigation() : undefined), [pending]);
  return pending;
}

/**
 * Function: LinkPendingReporter
 *
 * Hijo invisible para cualquier `<NextLink>`: alimenta la barra y el esqueleto de NavigationFeedback (ver ADR-0029).
 */
export function LinkPendingReporter() {
  useReportLinkPending();
  return null;
}
