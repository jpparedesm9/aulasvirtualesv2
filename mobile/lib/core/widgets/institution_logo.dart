/// File: institution_logo.dart
///
/// The tile that stands for an institution: its logo, the only color on the
/// screen, or its initials.
library;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_svg/flutter_svg.dart';
import 'package:material_ui/material_ui.dart';

import '../network/logo_store.dart';
import '../theme/app_colors.dart';

/// The logo at an address; dropped when no screen shows it, so that one that
/// failed is asked for again later.
final _logoProvider = FutureProvider.autoDispose.family<LogoImage?, String>(
  (ref, url) => ref.watch(logoStoreProvider).load(url),
);

/// Function: initials
///
/// The letters that stand for a name without a logo: the first of its first two
/// words, or the first two of its only word.
String initials(String name) {
  final words = name.trim().split(RegExp(r'\s+'));
  final letters = switch (words) {
    [final only] => only.characters.take(2).toString(),
    [final first, final second, ...] =>
      '${first.characters.first}${second.characters.first}',
    _ => '',
  };
  return letters.toUpperCase();
}

/// Class: InstitutionLogo
///
/// A square tile, light in both themes so that a dark logo does not vanish. It
/// shows the initials when there is no logo, when it cannot be loaded, or when
/// the file is not an image this app can draw. While it loads it stays blank.
class InstitutionLogo extends ConsumerWidget {
  const InstitutionLogo({
    super.key,
    required this.name,
    this.logoUrl,
    this.size = 64,
  });

  /// Variable: name
  ///
  /// Name of the institution, also what a screen reader says.
  final String name;

  /// Variable: logoUrl
  ///
  /// Address of the logo, when it has one.
  final String? logoUrl;

  /// Variable: size
  ///
  /// Width and height of the tile.
  final double size;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final fallback = Center(
      child: Text(
        initials(name),
        // Part of a drawing of fixed size, not text to read.
        textScaler: TextScaler.noScaling,
        style: TextStyle(
          // The tile is light in dark mode too, so its ink is the light one.
          color: AppColors.light.ink,
          fontSize: size / 3,
          fontWeight: FontWeight.w600,
        ),
      ),
    );
    final url = logoUrl;
    final content = url == null
        ? fallback
        : switch (ref.watch(_logoProvider(url))) {
            AsyncData(:final value?) => _picture(context, value, fallback),
            AsyncData() || AsyncError() => fallback,
            _ => null,
          };

    return Semantics(
      label: name,
      image: true,
      excludeSemantics: true,
      child: Container(
        width: size,
        height: size,
        padding: EdgeInsets.all(size / 10),
        decoration: BoxDecoration(
          color: context.colors.logoCard,
          border: Border.all(color: context.colors.border),
          borderRadius: BorderRadius.circular(size / 6),
        ),
        child: content,
      ),
    );
  }

  Widget _picture(
    BuildContext context,
    LogoImage image,
    Widget fallback,
  ) => SizedBox.expand(
    child: image.isSvg
        ? SvgPicture.memory(image.bytes, errorBuilder: (_, _, _) => fallback)
        : Image.memory(
            image.bytes,
            fit: BoxFit.contain,
            // The server sends it full size: decode only what is shown.
            cacheWidth: (size * MediaQuery.devicePixelRatioOf(context)).round(),
            errorBuilder: (_, _, _) => fallback,
          ),
  );
}
