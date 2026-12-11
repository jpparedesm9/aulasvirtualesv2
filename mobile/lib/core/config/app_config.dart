/// File: app_config.dart
///
/// Values fixed when the app is compiled.
library;

import 'package:flutter/foundation.dart';

/// Class: AppConfig
///
/// Compile-time configuration, overridable with `--dart-define`.
abstract final class AppConfig {
  /// Constant: baseDomain
  ///
  /// Domain that completes an institution address typed as a single label
  /// (`micolegio`). Override with `--dart-define=BASE_DOMAIN=...`.
  static const baseDomain = String.fromEnvironment(
    'BASE_DOMAIN',
    defaultValue: 'aulasvirtuales.cloud',
  );

  /// Constant: allowHttp
  ///
  /// Whether plain `http` may be used, for a local stack. Needs
  /// `--dart-define=ALLOW_HTTP=true` *and* a debug build: release builds speak
  /// `https` only, whatever is defined.
  static const allowHttp = kDebugMode && bool.fromEnvironment('ALLOW_HTTP');

  /// Constant: callbackScheme
  ///
  /// URL scheme through which Google and Microsoft sign-in return to the app.
  /// It has to match the scheme configured in the backend.
  static const callbackScheme = 'aulasvirtuales';
}
