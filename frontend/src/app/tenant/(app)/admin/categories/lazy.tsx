'use client';
import dynamic from 'next/dynamic';
import { DialogLoading } from '@/components/ui/dialog-loading';

export const LazyCategoryDialog = dynamic(() => import('./category-dialog').then((m) => m.CategoryDialog), { loading: () => <DialogLoading /> });
