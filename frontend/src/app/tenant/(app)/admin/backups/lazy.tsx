'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

export const LazyCreateBackupDialog = dynamic(() => import('./create-backup-dialog').then((m) => m.CreateBackupDialog), { loading: () => <DialogLoading /> });
export const LazyRestoreDialog = dynamic(() => import('./restore-dialog').then((m) => m.RestoreDialog), { loading: () => <DialogLoading /> });
export const LazyImportBackupDialog = dynamic(() => import('./import-backup-dialog').then((m) => m.ImportBackupDialog), { loading: () => <DialogLoading /> });
