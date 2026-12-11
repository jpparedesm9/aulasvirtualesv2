/// File: main.dart
///
/// Entry point.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import 'app.dart';

/// Function: main
///
/// Starts the app. Riverpod's automatic retry is off: a failed request is shown
/// to the person, who decides whether to try again.
void main() {
  runApp(ProviderScope(retry: (_, _) => null, child: const AulasApp()));
}
