/// File: institutions_screen.dart
///
/// The institutions saved on the phone: entering one, adding another and
/// removing one.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../../../core/l10n/gen/app_localizations.dart';
import '../../../core/router/routes.dart';
import '../../../core/session/account.dart';
import '../../../core/session/accounts_controller.dart';
import '../../../core/session/session_manager.dart';
import '../../../core/theme/app_colors.dart';
import '../../../core/widgets/institution_logo.dart';
import '../../../core/widgets/primary_button.dart';

/// Class: InstitutionsScreen
///
/// The screen at `Routes.institutions`: one row per institution, saying who is
/// signed in to it.
class InstitutionsScreen extends ConsumerWidget {
  const InstitutionsScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final accounts = ref.watch(accountsProvider.select((s) => s.accounts));
    final l10n = AppLocalizations.of(context);
    return Scaffold(
      appBar: AppBar(
        title: Text(l10n.institutionsTitle),
        actions: [
          IconButton(
            key: const Key('settings-button'),
            tooltip: l10n.settingsTitle,
            icon: const Icon(Icons.settings_outlined),
            onPressed: () => context.push(Routes.settings),
          ),
        ],
      ),
      body: SafeArea(
        child: ListView.builder(
          padding: const EdgeInsets.symmetric(vertical: 8),
          // One more for the button that follows the last institution.
          itemCount: accounts.length + 1,
          itemBuilder: (context, index) => index < accounts.length
              ? _InstitutionRow(accounts[index])
              : Padding(
                  padding: const EdgeInsets.all(16),
                  child: PrimaryButton(
                    key: const Key('add-institution'),
                    label: l10n.addInstitution,
                    onPressed: () => context.push(Routes.connect),
                  ),
                ),
        ),
      ),
    );
  }
}

/// One saved institution. Tapping it enters; its menu removes it.
class _InstitutionRow extends ConsumerWidget {
  const _InstitutionRow(this.account);

  final Account account;

  Future<void> _open(BuildContext context, WidgetRef ref) async {
    final router = GoRouter.of(context);
    await ref.read(accountsProvider.notifier).select(account.id);
    // Without a session, the router shows its login instead.
    router.go(Routes.home);
  }

  /// Asks, and if the person agrees, signs out and forgets the institution.
  Future<void> _remove(BuildContext context, WidgetRef ref) async {
    // All taken before the first await: the row is gone once removed.
    final router = GoRouter.of(context);
    final session = ref.read(sessionManagerProvider);
    final container = ProviderScope.containerOf(context, listen: false);
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) {
        final l10n = AppLocalizations.of(context);
        return AlertDialog(
          scrollable: true,
          content: Text(l10n.removeConfirm(account.institutionName)),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(context).pop(false),
              child: Text(l10n.cancel),
            ),
            TextButton(
              onPressed: () => Navigator.of(context).pop(true),
              child: Text(l10n.remove),
            ),
          ],
        );
      },
    );
    if (confirmed != true) return;
    await session.removeAccount(account.id);
    if (container.read(accountsProvider).accounts.isEmpty) {
      router.go(Routes.connect);
    }
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = AppLocalizations.of(context);
    final status = switch (account.status) {
      AccountStatus.signedIn => account.userName,
      AccountStatus.expired => l10n.sessionExpired,
      AccountStatus.signedOut => l10n.signedOut,
    };
    return ListTile(
      key: Key('row-${account.id}'),
      // The name is read from the title.
      leading: ExcludeSemantics(
        child: InstitutionLogo(
          name: account.institutionName,
          logoUrl: account.logoUrl,
          size: 48,
        ),
      ),
      title: Text(account.institutionName),
      subtitle: status == null
          ? null
          : Text(
              status,
              style: account.status == AccountStatus.expired
                  ? TextStyle(color: context.colors.warning)
                  : null,
            ),
      trailing: PopupMenuButton<void>(
        key: Key('menu-${account.id}'),
        tooltip: l10n.institutionOptions(account.institutionName),
        itemBuilder: (_) => [
          PopupMenuItem<void>(
            onTap: () => _remove(context, ref),
            child: Text(l10n.removeInstitution),
          ),
        ],
      ),
      onTap: () => _open(context, ref),
    );
  }
}
