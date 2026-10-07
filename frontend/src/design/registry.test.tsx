import { renderWithProviders as render } from '@/test/render';
import * as UI from '@/components/ui';
import { GALLERY } from './registry';

const SUBPARTS = new Set(['DialogTrigger', 'DialogClose', 'DialogContent', 'DialogFooter', 'AlertDialogTrigger', 'AlertDialogContent', 'SheetTrigger', 'SheetClose', 'SheetContent',
  'DropdownMenuTrigger', 'DropdownMenuContent', 'DropdownMenuItem', 'DropdownMenuSeparator', 'DropdownMenuLabel', 'PopoverTrigger', 'PopoverContent',
  'TabsList', 'TabsTrigger', 'TabsContent', 'TableHeader', 'TableBody', 'TableRow', 'TableHead', 'TableCell', 'TableEmpty',
  'CardHeader', 'CardTitle', 'CardDescription', 'CardContent', 'CardFooter', 'AvatarGroup']);

it('every exported component has a gallery entry', () => {
  const exported = Object.keys(UI).filter((k) => /^[A-Z]/.test(k) && !/Provider$|ClassName$|Variants$/.test(k) && !SUBPARTS.has(k));
  const covered = new Set(GALLERY.map((g) => g.name));
  expect(exported.filter((k) => !covered.has(k))).toEqual([]);
});

it('every gallery entry renders without throwing', () => {
  for (const entry of GALLERY) {
    const { unmount } = render(<>{entry.render()}</>);
    unmount();
  }
});
