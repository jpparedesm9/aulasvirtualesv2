'use client';
import dynamic from 'next/dynamic';

export const LazyCohortDialog = dynamic(() => import('./cohort-dialog').then((m) => m.CohortDialog), { loading: () => null });
export const LazyAddMembersDialog = dynamic(() => import('./add-members-dialog').then((m) => m.AddMembersDialog), { loading: () => null });
