import { renderWithProviders as render } from '@/test/render';
import * as UI from '@/components/ui';
import { GALLERY } from './registry';

const SUBPARTS = new Set(['DialogTrigger', 'DialogClose', 'DialogContent', 'DialogFooter', 'AlertDialogTrigger', 'AlertDialogContent', 'SheetTrigger', 'SheetClose', 'SheetContent',
  'DropdownMenuTrigger', 'DropdownMenuContent', 'DropdownMenuItem', 'DropdownMenuSeparator', 'DropdownMenuLabel',
  'DropdownMenuSub', 'DropdownMenuSubTrigger', 'DropdownMenuSubContent', 'DropdownMenuCheckboxItem', 'DropdownMenuRadioGroup', 'DropdownMenuRadioItem', 'PopoverTrigger', 'PopoverContent',
  'TabsList', 'TabsTrigger', 'TabsContent', 'TableHeader', 'TableBody', 'TableRow', 'TableHead', 'TableCell', 'TableEmpty', 'TableRowToggle',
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

it('the gallery never loads third-party content: every iframe points to *.invalid or localhost, and the VideoFrame renders one', () => {
  const hosts: string[] = [];
  let videoTitle: string | null = null;
  for (const entry of GALLERY) {
    const { container, unmount } = render(<>{entry.render()}</>);
    container.querySelectorAll('iframe').forEach((f) => {
      hosts.push(new URL(f.getAttribute('src') ?? 'about:blank', 'http://localhost').hostname);
      if (entry.name === 'VideoFrame') videoTitle = f.getAttribute('title');
    });
    unmount();
  }
  expect(hosts.length).toBeGreaterThan(0);
  expect(hosts.filter((h) => h !== 'localhost' && !h.endsWith('.invalid'))).toEqual([]);
  expect(videoTitle).toBe('Reproductor de ejemplo');
});
