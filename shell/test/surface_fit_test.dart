import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:free_player/core/player/surface_fit.dart';

void main() {
  const phoneLandscape = Size(2248, 1080);
  const sixteenNine = Size(1920, 1080);
  const portrait = Size(1080, 1920);

  test('contain never crops, even for landscape video in landscape', () {
    expect(
      fitForSurface(sixteenNine, phoneLandscape, BoxFit.contain),
      BoxFit.contain,
    );
    expect(
      fitForSurface(portrait, phoneLandscape, BoxFit.contain),
      BoxFit.contain,
    );
  });

  test('feed cover fills a landscape viewport', () {
    expect(fitForSurface(sixteenNine, phoneLandscape, BoxFit.cover),
        BoxFit.cover);
    expect(fitForSurface(portrait, phoneLandscape, BoxFit.cover),
        BoxFit.contain);
  });

  test('portrait viewport crops portrait video but fits landscape', () {
    const phonePortrait = Size(1080, 2248);
    expect(fitForSurface(portrait, phonePortrait, BoxFit.cover), BoxFit.cover);
    expect(fitForSurface(sixteenNine, phonePortrait, BoxFit.cover),
        BoxFit.contain);
  });

  test('unknown sizes keep the requested fit', () {
    expect(fitForSurface(Size.zero, phoneLandscape, BoxFit.cover),
        BoxFit.cover);
  });
}
