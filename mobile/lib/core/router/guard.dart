/// File: guard.dart
///
/// Which screen the app opens on, and which ones depend on the session. Screens
/// never decide this themselves.
library;

import '../session/account.dart';
import '../session/accounts_controller.dart';
import 'routes.dart';

/// Function: startLocation
///
/// Where the app opens: with no institution, on connecting one; with a single
/// one that has a session, on its home; otherwise on the list.
String startLocation(AccountsState s) => switch (s.accounts) {
  [] => Routes.connect,
  [Account(status: AccountStatus.signedIn)] => Routes.home,
  _ => Routes.institutions,
};

/// Function: guard
///
/// Parameters:
///
///    location - Path about to be shown.
///    s - The saved accounts.
///
/// Returns:
///
///    Path to show instead, or null to let `location` through.
String? guard(String location, AccountsState s) {
  final active = s.active;
  final signedIn = active?.status == AccountStatus.signedIn;
  return switch (location) {
    Routes.home when !signedIn =>
      active == null ? startLocation(s) : Routes.login,
    Routes.login when active == null => startLocation(s),
    Routes.login when signedIn => Routes.home,
    _ => null,
  };
}
