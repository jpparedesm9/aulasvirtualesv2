'use client';
import { useLinkStatus } from 'next/link';
import { useEffect } from 'react';
import { beginNavigation } from './pending';

/**
 * Function: useReportLinkPending
 *
 * Registers the pending navigation of a link in the global signals (`useLinkStatus` must be called INSIDE the <Link>).
 *
 * Returns:
 *
 *    `true` while the link is navigating.
 */
export function useReportLinkPending(): boolean {
  const { pending } = useLinkStatus();
  useEffect(() => (pending ? beginNavigation() : undefined), [pending]);
  return pending;
}

/**
 * Function: LinkPendingReporter
 *
 * Invisible child for any `<NextLink>`: feeds the NavigationFeedback bar and skeleton (see ADR-0029).
 */
export function LinkPendingReporter() {
  useReportLinkPending();
  return null;
}
