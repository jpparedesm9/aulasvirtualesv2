'use client';
import dynamic from 'next/dynamic';

export const LazyCreateBackupDialog = dynamic(() => import('./create-backup-dialog').then((m) => m.CreateBackupDialog), { loading: () => null });
export const LazyRestoreDialog = dynamic(() => import('./restore-dialog').then((m) => m.RestoreDialog), { loading: () => null });
export const LazyImportBackupDialog = dynamic(() => import('./import-backup-dialog').then((m) => m.ImportBackupDialog), { loading: () => null });
