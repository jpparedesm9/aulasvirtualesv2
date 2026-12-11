/// File: app_router.dart
///
/// Maps each path of `Routes` to its screen. Like `app.dart` and `main.dart`, it
/// is composition: it may import both `core` and `features`, and `core` never
/// imports it.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import 'core/l10n/gen/app_localizations.dart';
import 'core/router/guard.dart';
import 'core/router/routes.dart';
import 'core/session/accounts_controller.dart';
import 'core/widgets/institution_logo.dart';
import 'features/institutions/presentation/connect_screen.dart';
import 'features/institutions/presentation/scan_screen.dart';

/// Function: buildRouter
///
/// The router of the app. `guard` has the last word on every location, and is
/// asked again whenever the saved accounts change, so a session that ends takes
/// the person off the screens that need it.
///
/// Parameters:
///
///    ref - Where the accounts are read from; the router is disposed with it.
///    initialLocation - Path to open on; by default `startLocation`.
///
/// Returns:
///
///    The router.
GoRouter buildRouter(Ref ref, {String? initialLocation}) {
  final accountsChanged = ValueNotifier(0);
  ref.listen(accountsProvider, (_, _) => accountsChanged.value++);
  final router = GoRouter(
    initialLocation:
        initialLocation ?? startLocation(ref.read(accountsProvider)),
    refreshListenable: accountsChanged,
    redirect: (context, state) =>
        guard(state.uri.path, ref.read(accountsProvider)),
    routes: [
      GoRoute(
        path: Routes.connect,
        builder: (context, state) => const ConnectScreen(),
      ),
      GoRoute(
        path: Routes.scan,
        builder: (context, state) => const ScanScreen(),
      ),
      GoRoute(
        path: Routes.login,
        builder: (context, state) => const _LoginPlaceholder(),
      ),
      for (final (path, title) in <(String, String Function(AppLocalizations))>[
        (Routes.home, (l10n) => l10n.homeTitle),
        (Routes.institutions, (l10n) => l10n.institutionsTitle),
        (Routes.settings, (l10n) => l10n.settingsTitle),
      ])
        GoRoute(
          path: path,
          builder: (context, state) =>
              _Placeholder(title(AppLocalizations.of(context))),
        ),
    ],
  );
  ref.onDispose(() {
    router.dispose();
    accountsChanged.dispose();
  });
  return router;
}

/// Variable: initialLocationProvider
///
/// Path the app opens on instead of `startLocation`. Tests override it.
final initialLocationProvider = Provider<String?>((_) => null);

/// Variable: routerProvider
///
/// The router of the app.
final routerProvider = Provider<GoRouter>(
  (ref) =>
      buildRouter(ref, initialLocation: ref.watch(initialLocationProvider)),
);

/// Stands in for the login screen: it shows which institution was connected.
class _LoginPlaceholder extends ConsumerWidget {
  const _LoginPlaceholder();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final account = ref.watch(accountsProvider).active;
    return Scaffold(
      body: account == null
          ? null
          : Center(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  InstitutionLogo(
                    name: account.institutionName,
                    logoUrl: account.logoUrl,
                  ),
                  const SizedBox(height: 16),
                  Text(account.institutionName),
                ],
              ),
            ),
    );
  }
}

/// Stands in until the real screen exists.
class _Placeholder extends StatelessWidget {
  const _Placeholder(this.title);

  final String title;

  @override
  Widget build(BuildContext context) => Scaffold(
    // Gives a way back from a screen that was pushed.
    appBar: AppBar(),
    body: Center(child: Text(title)),
  );
}
