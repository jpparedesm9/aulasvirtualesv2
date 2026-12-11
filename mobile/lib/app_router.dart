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
import 'core/router/routes.dart';

/// Variable: routerProvider
///
/// The router of the app. For now it has a single placeholder route.
final routerProvider = Provider<GoRouter>((ref) {
  final router = GoRouter(
    initialLocation: Routes.connect,
    routes: [
      GoRoute(
        path: Routes.connect,
        builder: (context, state) => const _PlaceholderScreen(),
      ),
    ],
  );
  ref.onDispose(router.dispose);
  return router;
});

/// Stands in until the real screens exist.
class _PlaceholderScreen extends StatelessWidget {
  const _PlaceholderScreen();

  @override
  Widget build(BuildContext context) =>
      Scaffold(body: Center(child: Text(AppLocalizations.of(context).appName)));
}
