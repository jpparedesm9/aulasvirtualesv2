'use client';
import dynamic from 'next/dynamic';

export const LazyCategoryDialog = dynamic(() => import('./category-dialog').then((m) => m.CategoryDialog), { loading: () => null });
