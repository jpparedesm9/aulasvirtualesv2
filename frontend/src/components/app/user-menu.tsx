'use client';
import { ChevronDown, LogOut, User } from 'lucide-react';
import { AppLink } from '@/components/ui/app-link';
import { DataSaverMenuControl } from './data-saver-menu-control';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { useTranslations } from 'next-intl';
import { Avatar, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from '@/components/ui';

export function UserMenu({ user, onLogout, profileHref = '/profile' }: { user: { name: string; email: string; avatarUrl?: string | null }; onLogout?: () => void; profileHref?: string | null }) {
  const t = useTranslations('nav');
  return (
    <DropdownMenu>
      <DropdownMenuTrigger className="flex items-center gap-4 rounded-md p-2 pr-4 text-sm hover:bg-fill-subtle focus-visible:focus-ring">
        <Avatar name={user.name} src={user.avatarUrl} size="md" seed={user.email} />
        <span className="hidden max-w-32 truncate font-medium text-fg-primary sm:inline">{user.name}</span>
        <ChevronDown className="size-icon-sm text-fg-subtle" strokeWidth={1.75} aria-hidden />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end">
        <DropdownMenuLabel>{user.email}</DropdownMenuLabel>
        {/* Solo el shell de la institución tiene perfil (el de la plataforma pasa `null`): «Mis notas» y «Mis certificados» cuelgan de él. */}
        {profileHref ? [[profileHref, 'profile'], [`${profileHref}/grades`, 'myGrades'], [`${profileHref}/certificates`, 'myCertificates']].map(([href, key]) => (
          <DropdownMenuItem key={key} asChild><AppLink href={href!}><User aria-hidden />{t(key as 'profile')}<LinkPendingReporter /></AppLink></DropdownMenuItem>
        )) : null}
        <DropdownMenuSeparator />
        <DataSaverMenuControl />
        <DropdownMenuSeparator />
        <DropdownMenuItem tone="danger" onSelect={() => onLogout?.()}><LogOut aria-hidden />{t('logout')}</DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
