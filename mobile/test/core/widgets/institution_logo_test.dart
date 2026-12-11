/// File: institution_logo_test.dart
///
/// The tile of an institution: its logo, or its initials when there is none to
/// show.
library;

import 'dart:convert';

import 'package:app/core/network/logo_store.dart';
import 'package:app/core/theme/app_colors.dart';
import 'package:app/core/theme/theme.dart';
import 'package:app/core/widgets/institution_logo.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_svg/flutter_svg.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

/// A 1×1 PNG.
final _png = base64Decode(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGA'
  'WjR9awAAAABJRU5ErkJggg==',
);

void main() {
  test('initials', () {
    expect(initials('Colegio San Marcos'), 'CS');
    expect(initials('Academia'), 'AC');
    expect(initials('  unidad   educativa  '), 'UE');
    expect(initials('Ñandú'), 'ÑA');
    expect(initials('X'), 'X');
    expect(initials('   '), '');
  });

  Future<void> show(
    WidgetTester t, {
    String? logoUrl = 'https://cdn.test/l.png',
    LogoImage? image,
    Brightness brightness = Brightness.light,
  }) async {
    await t.pumpWidget(
      ProviderScope(
        overrides: [logoStoreProvider.overrideWithValue(_FixedStore(image))],
        child: MaterialApp(
          theme: buildTheme(brightness),
          home: Center(
            child: InstitutionLogo(
              name: 'Colegio San Marcos',
              logoUrl: logoUrl,
            ),
          ),
        ),
      ),
    );
    // Images are decoded outside the fake clock of the test.
    await t.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 50)),
    );
    await t.pumpAndSettle();
  }

  testWidgets('without an address: initials', (t) async {
    await show(t, logoUrl: null);
    expect(find.text('CS'), findsOneWidget);
  });

  testWidgets('when it cannot be loaded: initials', (t) async {
    await show(t);
    expect(find.text('CS'), findsOneWidget);
  });

  testWidgets('a picture is decoded no wider than it is shown', (t) async {
    await show(t, image: LogoImage(_png, isSvg: false));
    expect(find.text('CS'), findsNothing);
    final provider = t.widget<Image>(find.byType(Image)).image;
    expect(provider, isA<ResizeImage>());
    expect(
      (provider as ResizeImage).width,
      (64 * t.view.devicePixelRatio).round(),
    );
  });

  testWidgets('bytes that are not a picture: initials', (t) async {
    // An ICO or a PDF, which the upload of logos accepts.
    await show(t, image: LogoImage(utf8.encode('%PDF-1.7'), isSvg: false));
    expect(find.text('CS'), findsOneWidget);
  });

  testWidgets('an SVG is drawn', (t) async {
    final svg = utf8.encode(
      '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 2 2">'
      '<rect width="2" height="2"/></svg>',
    );
    await show(t, image: LogoImage(svg, isSvg: true));
    expect(find.byType(SvgPicture), findsOneWidget);
    expect(find.text('CS'), findsNothing);
  });

  testWidgets('a broken SVG: initials', (t) async {
    await show(t, image: LogoImage(utf8.encode('not xml <'), isSvg: true));
    expect(find.text('CS'), findsOneWidget);
  });

  testWidgets('the tile stays light in dark mode', (t) async {
    await show(t, logoUrl: null, brightness: Brightness.dark);
    final tile = t.widget<Container>(
      find.descendant(
        of: find.byType(InstitutionLogo),
        matching: find.byType(Container),
      ),
    );
    expect((tile.decoration! as BoxDecoration).color, AppColors.dark.logoCard);
    expect(t.widget<Text>(find.text('CS')).style!.color, AppColors.light.ink);
    expect(t.getSize(find.byType(InstitutionLogo)), const Size(64, 64));
  });
}

/// Always gives the same logo, without a network or a disk.
class _FixedStore implements LogoStore {
  _FixedStore(this.image);

  final LogoImage? image;

  @override
  Future<LogoImage?> load(String url) async => image;
}
