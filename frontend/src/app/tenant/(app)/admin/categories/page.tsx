import type { CategoryDto } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { CategoriesView } from './categories-view';

export default async function CategoriesPage() {
  const { access } = await requireCapability('/admin/categories', 'category:manage');
  const categories = await serverApi<CategoryDto[]>('/api/tenant/categories', access);
  return <CategoriesView initial={categories} />;
}
