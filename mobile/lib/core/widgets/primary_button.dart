/// File: primary_button.dart
///
/// The main action of a screen.
library;

import 'package:material_ui/material_ui.dart';

/// Class: PrimaryButton
///
/// A filled button, one per screen. While `busy` it shows a spinner in place of
/// its label and ignores taps.
class PrimaryButton extends StatelessWidget {
  const PrimaryButton({
    super.key,
    required this.label,
    required this.onPressed,
    this.busy = false,
  });

  /// Variable: label
  ///
  /// What the button does.
  final String label;

  /// Variable: onPressed
  ///
  /// Called on tap; null disables the button.
  final VoidCallback? onPressed;

  /// Variable: busy
  ///
  /// Whether the action is under way.
  final bool busy;

  @override
  Widget build(BuildContext context) => FilledButton(
    onPressed: busy ? null : onPressed,
    child: busy
        ? SizedBox.square(
            dimension: 20,
            child: CircularProgressIndicator(
              strokeWidth: 2,
              semanticsLabel: label,
            ),
          )
        : Text(label),
  );
}
