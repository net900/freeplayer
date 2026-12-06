import 'package:flutter/widgets.dart';

/// Chooses how a decoded picture fills its pane.
///
/// The policy is per surface, not per engine: the short-drama feed wants
/// full-bleed cards (`cover`), while the player must never crop the frame
/// (`contain`). Some episodes are landscape and the phone is in landscape too,
/// so an engine-level default cannot serve both.
BoxFit fitForSurface(Size video, Size view, BoxFit fit) {
  // `contain` is an explicit instruction: never crop, whatever the shapes.
  // The landscape branch below used to pick `cover` here, which made a 16:9
  // stream run off a 20:9 phone window.
  if (fit == BoxFit.contain) return BoxFit.contain;
  if (video.width <= 0 ||
      video.height <= 0 ||
      view.width <= 0 ||
      view.height <= 0) {
    return fit;
  }
  final videoLandscape = video.width / video.height >= 1.2;
  final viewLandscape = view.width > view.height;
  if (viewLandscape) {
    return videoLandscape ? BoxFit.cover : BoxFit.contain;
  }
  return videoLandscape ? BoxFit.contain : BoxFit.cover;
}
