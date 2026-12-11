/// File: home_screen.dart
///
/// The home of the signed-in institution. For now it greets the person and says
/// what will come.
library;

import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../../core/l10n/gen/app_localizations.dart';
import '../../../core/router/routes.dart';
import '../../../core/session/account.dart';
import '../../../core/session/accounts_controller.dart';
import '../../../core/session/brand_refresh.dart';
import '../../../core/session/session_manager.dart';
import '../../../core/theme/app_colors.dart';
import '../../../core/widgets/institution_logo.dart';

/// Class: HomeScreen
///
/// The screen at `Routes.home`, for the active account. It paints what is saved
/// at once and brings the name and logo up to date behind.
class HomeScreen extends ConsumerStatefulWidget {
  const HomeScreen({super.key});

  @override
  ConsumerState<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends ConsumerState<HomeScreen> {
  @override
  void initState() {
    super.initState();
    final account = ref.read(accountsProvider).active;
    if (account != null) ref.read(brandRefresherProvider).refresh(account);
  }

  void _signOut(Account account) {
    final session = ref.read(sessionManagerProvider);
    // Left first, or the router would show the login when the session ends. The
    // server is not waited for.
    context.go(Routes.institutions);
    unawaited(session.signOut(account.id));
  }

  @override
  Widget build(BuildContext context) {
    final account = ref.watch(accountsProvider.select((s) => s.active));
    // The router is about to leave: there is no institution to show.
    if (account == null) return const Scaffold();
    final l10n = AppLocalizations.of(context);
    return Scaffold(
      appBar: AppBar(
        leading: Center(
          child: InstitutionLogo(
            name: account.institutionName,
            logoUrl: account.logoUrl,
            size: 40,
          ),
        ),
        title: Text(l10n.homeTitle),
      ),
      body: SafeArea(
        // Scrolls with a large font.
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(24),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              if (account.userName case final name?)
                Text(
                  l10n.greeting(name),
                  style: Theme.of(context).textTheme.headlineSmall,
                ),
              const SizedBox(height: 16),
              DecoratedBox(
                decoration: BoxDecoration(
                  color: context.colors.surfaceAlt,
                  border: Border.all(color: context.colors.border),
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Padding(
                  padding: const EdgeInsets.all(24),
                  child: Text(
                    l10n.comingSoon,
                    textAlign: TextAlign.center,
                    style: TextStyle(color: context.colors.inkMuted),
                  ),
                ),
              ),
              const SizedBox(height: 32),
              OutlinedButton(
                key: const Key('switch-institution'),
                style: OutlinedButton.styleFrom(
                  minimumSize: const Size(48, 48),
                ),
                onPressed: () => context.go(Routes.institutions),
                child: Text(l10n.switchInstitution),
              ),
              const SizedBox(height: 8),
              TextButton(
                key: const Key('sign-out'),
                onPressed: () => _signOut(account),
                child: Text(l10n.signOut),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
