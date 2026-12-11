/// File: sso_callback.dart
///
/// The address through which a Google or Microsoft sign-in returns to the app:
/// `aulasvirtuales://sso?pase=…` or `aulasvirtuales://sso?error=CODE`.
library;

import '../../../core/config/app_config.dart';

/// Function: parseSsoCallback
///
/// Reads the address the sign-in returned to.
///
/// Parameters:
///
///    uri - The address.
///
/// Returns:
///
///    The pass or the reason of the refusal. Both are null when the address is
///    not a return of the sign-in or carries neither.
({String? pass, String? error}) parseSsoCallback(Uri uri) {
  const nothing = (pass: null, error: null);
  if (!uri.isScheme(AppConfig.callbackScheme) || uri.host != 'sso') {
    return nothing;
  }
  final Map<String, String> query;
  try {
    query = uri.queryParameters;
  } on FormatException {
    return nothing;
  }
  String? value(String name) => switch (query[name]) {
    final String text when text.isNotEmpty => text,
    _ => null,
  };
  return (pass: value('pase'), error: value('error'));
}
