/// File: theme.dart
///
/// Light and dark Material themes built from the `AppColors` tokens.
library;

import 'package:material_ui/material_ui.dart';

import 'app_colors.dart';

/// Function: buildTheme
///
/// Builds the theme for one brightness, with the system font.
///
/// Every color role that Material would otherwise derive on its own is mapped to
/// a neutral token, so no tint shows up in menus, sheets or selections.
///
/// Parameters:
///
///    brightness - Light or dark.
///
/// Returns:
///
///    The theme, carrying its `AppColors` as an extension.
ThemeData buildTheme(Brightness brightness) {
  final c = brightness == Brightness.dark ? AppColors.dark : AppColors.light;
  final scheme = ColorScheme(
    brightness: brightness,
    primary: c.action,
    onPrimary: c.onAction,
    primaryContainer: c.surfaceAlt,
    onPrimaryContainer: c.ink,
    secondary: c.action,
    onSecondary: c.onAction,
    secondaryContainer: c.surfaceAlt,
    onSecondaryContainer: c.ink,
    error: c.danger,
    onError: c.surface,
    surface: c.surface,
    onSurface: c.ink,
    onSurfaceVariant: c.inkMuted,
    surfaceContainerLowest: c.surface,
    surfaceContainerLow: c.surfaceAlt,
    surfaceContainer: c.surfaceAlt,
    surfaceContainerHigh: c.surfaceAlt,
    surfaceContainerHighest: c.surfaceAlt,
    surfaceTint: Colors.transparent,
    outline: c.border,
    outlineVariant: c.border,
  );

  return ThemeData(
    colorScheme: scheme,
    scaffoldBackgroundColor: c.surface,
    filledButtonTheme: FilledButtonThemeData(
      style: FilledButton.styleFrom(
        backgroundColor: c.action,
        foregroundColor: c.onAction,
        // Minimum touch target.
        minimumSize: const Size(48, 48),
      ),
    ),
    extensions: [c],
  );
}
