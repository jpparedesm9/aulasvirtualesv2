import 'package:app/core/theme/app_colors.dart';
import 'package:app/core/theme/theme.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

void main() {
  test('themes are neutral: the action color is gray in both modes', () {
    for (final b in Brightness.values) {
      final c = buildTheme(b).extension<AppColors>()!.action;
      expect((c.r - c.g).abs() < 0.03 && (c.g - c.b).abs() < 0.03, isTrue);
    }
  });
}
