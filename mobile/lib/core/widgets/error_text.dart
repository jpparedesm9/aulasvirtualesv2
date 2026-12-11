/// File: error_text.dart
///
/// An error shown next to what caused it.
library;

import 'package:material_ui/material_ui.dart';

import '../theme/app_colors.dart';

/// Class: ErrorText
///
/// A message in the danger color, announced by screen readers when it appears.
class ErrorText extends StatelessWidget {
  const ErrorText(this.message, {super.key});

  /// Variable: message
  ///
  /// Already translated.
  final String message;

  @override
  Widget build(BuildContext context) => Semantics(
    liveRegion: true,
    child: Text(
      message,
      style: Theme.of(context).textTheme.bodyMedium
          ?.copyWith(color: context.colors.danger),
    ),
  );
}
