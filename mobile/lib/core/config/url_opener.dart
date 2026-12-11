/// File: url_opener.dart
///
/// Opening web pages outside the app, behind a provider so tests can replace it.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:url_launcher/url_launcher.dart';

/// Type: UrlOpener
///
/// Opens a URL in the system browser; completes with false when it could not.
typedef UrlOpener = Future<bool> Function(Uri url);

/// Variable: urlOpenerProvider
///
/// The `UrlOpener` the app uses.
final urlOpenerProvider = Provider<UrlOpener>(
  (ref) =>
      (url) => launchUrl(url, mode: LaunchMode.externalApplication),
);
