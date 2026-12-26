package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] for the animations of an SVG (#1378): the clock of `SVGSVGElement`
 * (SVG 2, 5.11.2), `SVGAnimationElement` and its events (SVG Animations 2, 2.17 and 2.18), and what
 * `animVal` answers. [SvgMotionHost] knows the times and the values.
 */
internal const val DOM_PRELUDE_MOTION: String = """/* ---- the animations of an SVG, of SVG Animations 2 (#1378) ---- */
(function (p) {
  function clock(svg) { return idOf(wrap(idOf(svg))); }
  p.getCurrentTime = function () { return K.motion('time', clock(this)); };
  p.setCurrentTime = function (seconds) {
    svgArgs(arguments, 1, 'setCurrentTime', 'SVGSVGElement');
    K.motion('seek', clock(this), svgNumber(seconds, "Failed to execute 'setCurrentTime' on 'SVGSVGElement'"));
  };
  p.pauseAnimations = function () { K.motion('pause', clock(this)); };
  p.unpauseAnimations = function () { K.motion('unpause', clock(this)); };
  p.animationsPaused = function () { return K.motion('paused', clock(this)); };
})(SVG_TYPES.svg.prototype);
(function (p) {
  var T = 'SVGAnimationElement';
  function at(op, method) {
    p[method] = function (offset) {
      var id = idOf(this);
      svgArgs(arguments, 1, method, T);
      K.motion(op, id, svgNumber(offset, "Failed to execute '" + method + "' on '" + T + "'"));
    };
  }
  p.beginElement = function () { K.motion('begin', idOf(this), 0); };
  p.endElement = function () { K.motion('end', idOf(this), 0); };
  at('begin', 'beginElementAt');
  at('end', 'endElementAt');
  p.getCurrentTime = function () { return K.motion('time', idOf(this)); };
  p.getStartTime = function () {
    var t = K.motion('start', idOf(this));
    if (t == null) throw svgError("Failed to execute 'getStartTime' on 'SVGAnimationElement': No current interval.", 'InvalidStateError');
    return t;
  };
  p.getSimpleDuration = function () {
    var t = K.motion('simple', idOf(this));
    if (t == null) throw svgError("Failed to execute 'getSimpleDuration' on 'SVGAnimationElement': No simple duration defined.", 'NotSupportedError');
    return t;
  };
  def(p, 'targetElement', function () {
    var id = idOf(this), href = hrefOf(id);
    if (href == null) { var up = K.parent(id); return up != null && namespaceOfId(up) === SVG_NS ? wrap(up) : null; }
    var found = StringSubstring(href, 0, 1) === '#' ? K.byId(StringSubstring(href, 1)) : null;
    return found == null ? null : wrap(found);
  });
  defineHandlers(p, ['begin', 'end', 'repeat']);
})(SVG_PARENTS.N.prototype);
/* What happened to the animations since the last pump, three entries for each: the element, the name of the event and the count of a repeat. */
hostEntry('__kite_motion', function (list) {
  return begin((function* () {
    for (var i = 0; i < list.length; i += 3) {
      var event = new UIEvent(list[i + 1], { __proto__: null, view: global, detail: list[i + 2] });
      trustEvent(event);
      for (var a = dispatchSteps(wrap(list[i]), event); !GeneratorNext(a).done;) yield;
    }
  })());
});
"""
