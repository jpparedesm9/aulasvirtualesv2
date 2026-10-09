'use client';
import { useLinkStatus } from 'next/link';
import { useEffect } from 'react';
import { beginNavigation } from './pending';

/** Registra la navegación pendiente de un enlace en las señales globales (`useLinkStatus` exige estar DENTRO del <Link>). */
export function useReportLinkPending(): boolean {
  const { pending } = useLinkStatus();
  useEffect(() => (pending ? beginNavigation() : undefined), [pending]);
  return pending;
}

/** Hijo invisible para cualquier `<NextLink>`: alimenta la barra y el esqueleto de NavigationFeedback (ver ADR-0029). */
export function LinkPendingReporter() {
  useReportLinkPending();
  return null;
}
