/// File: app_colors.dart
///
/// The color tokens of the app. This folder is the only place with literal
/// colors; widgets read them through `context.colors`.
library;

import 'package:material_ui/material_ui.dart';

/// Class: AppColors
///
/// Semantic colors for one brightness. The palette is neutral on purpose, so
/// that no institution logo clashes with it; red, amber and green are reserved
/// for states.
@immutable
class AppColors extends ThemeExtension<AppColors> {
  const AppColors({
    required this.surface,
    required this.surfaceAlt,
    required this.ink,
    required this.inkMuted,
    required this.border,
    required this.action,
    required this.onAction,
    required this.danger,
    required this.warning,
    required this.success,
    required this.logoCard,
  });

  /// Screen background.
  final Color surface;

  /// Background of blocks that stand out from `surface`.
  final Color surfaceAlt;

  /// Main text.
  final Color ink;

  /// Secondary text.
  final Color inkMuted;

  /// Outlines and dividers.
  final Color border;

  /// The one primary button of a screen.
  final Color action;

  /// Text on `action`.
  final Color onAction;

  /// Errors.
  final Color danger;

  /// Warnings, such as an expired session.
  final Color warning;

  /// Success.
  final Color success;

  /// Tile behind an institution logo. Light in both brightnesses, so a dark
  /// logo does not vanish in dark mode.
  final Color logoCard;

  /// Constant: light
  static const light = AppColors(
    surface: Color(0xFFFFFFFF),
    surfaceAlt: Color(0xFFF4F4F5),
    ink: Color(0xFF18181B),
    inkMuted: Color(0xFF52525B),
    border: Color(0xFFD4D4D8),
    action: Color(0xFF18181B),
    onAction: Color(0xFFFFFFFF),
    danger: Color(0xFFB42318),
    warning: Color(0xFF93610A),
    success: Color(0xFF067647),
    logoCard: Color(0xFFFFFFFF),
  );

  /// Constant: dark
  static const dark = AppColors(
    surface: Color(0xFF121214),
    surfaceAlt: Color(0xFF1C1C1F),
    ink: Color(0xFFF4F4F5),
    inkMuted: Color(0xFFA1A1AA),
    border: Color(0xFF3F3F46),
    action: Color(0xFFF4F4F5),
    onAction: Color(0xFF18181B),
    danger: Color(0xFFFDA29B),
    warning: Color(0xFFFEC84B),
    success: Color(0xFF75E0A7),
    logoCard: Color(0xFFFFFFFF),
  );

  @override
  AppColors copyWith({
    Color? surface,
    Color? surfaceAlt,
    Color? ink,
    Color? inkMuted,
    Color? border,
    Color? action,
    Color? onAction,
    Color? danger,
    Color? warning,
    Color? success,
    Color? logoCard,
  }) => AppColors(
    surface: surface ?? this.surface,
    surfaceAlt: surfaceAlt ?? this.surfaceAlt,
    ink: ink ?? this.ink,
    inkMuted: inkMuted ?? this.inkMuted,
    border: border ?? this.border,
    action: action ?? this.action,
    onAction: onAction ?? this.onAction,
    danger: danger ?? this.danger,
    warning: warning ?? this.warning,
    success: success ?? this.success,
    logoCard: logoCard ?? this.logoCard,
  );

  @override
  AppColors lerp(AppColors? other, double t) {
    if (other == null) return this;
    return AppColors(
      surface: Color.lerp(surface, other.surface, t)!,
      surfaceAlt: Color.lerp(surfaceAlt, other.surfaceAlt, t)!,
      ink: Color.lerp(ink, other.ink, t)!,
      inkMuted: Color.lerp(inkMuted, other.inkMuted, t)!,
      border: Color.lerp(border, other.border, t)!,
      action: Color.lerp(action, other.action, t)!,
      onAction: Color.lerp(onAction, other.onAction, t)!,
      danger: Color.lerp(danger, other.danger, t)!,
      warning: Color.lerp(warning, other.warning, t)!,
      success: Color.lerp(success, other.success, t)!,
      logoCard: Color.lerp(logoCard, other.logoCard, t)!,
    );
  }
}

/// Function: colors
///
/// The `AppColors` of the current theme. Needs a theme made by `buildTheme`.
extension AppColorsContext on BuildContext {
  AppColors get colors => Theme.of(this).extension<AppColors>()!;
}
