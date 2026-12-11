/// File: main.dart
///
/// Entry point.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import 'app.dart';
import 'core/storage/prefs.dart';

/// Function: main
///
/// Starts the app. Only the preferences are read before the first frame: nothing
/// waits for the network. Riverpod's automatic retry is off: a failed request is
/// shown to the person, who decides whether to try again.
Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final prefs = await SharedPrefs.open();
  runApp(
    ProviderScope(
      retry: (_, _) => null,
      overrides: [prefsProvider.overrideWithValue(prefs)],
      child: const AulasApp(),
    ),
  );
}
