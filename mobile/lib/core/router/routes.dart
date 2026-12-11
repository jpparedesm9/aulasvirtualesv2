/// File: routes.dart
///
/// Route paths. They live in `core` so that a feature can navigate to a screen
/// of another feature without importing it.
library;

/// Class: Routes
///
/// Paths of every screen of the app.
abstract final class Routes {
  static const connect = '/connect';
  static const scan = '/connect/scan';
  static const login = '/login';
  static const institutions = '/institutions';
  static const home = '/home';
  static const settings = '/settings';
}
