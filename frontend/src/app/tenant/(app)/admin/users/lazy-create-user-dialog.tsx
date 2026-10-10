'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

/** react-hook-form + zod + Select + Checkbox pesan ≈ 45 KB gzip: el diálogo se importa al abrirlo por primera vez. */
export const LazyCreateUserDialog = dynamic(() => import('./create-user-dialog').then((m) => m.CreateUserDialog), { loading: () => <DialogLoading /> });
