package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] for the SVG DOM of SVG 2 (#1377): the geometry methods, which ask the
 * host's [SvgHost], and the objects that reflect an attribute, such as `SVGAnimatedLength` and
 * `SVGTransformList`, which write their changes back to it.
 */
internal const val DOM_PRELUDE_SVG: String = """/* ---- the SVG DOM, of SVG 2 (#1377) ----
   A point, matrix, rectangle, number, length or transform that a list or an attribute holds has an
   [on] function in its state, which writes the change back. The state of a detached one has none. */
function svgStates() { return new WeakMap(); }
function stateIn(map, o) {
  var s = o !== null && typeof o === 'object' ? WeakMapGet(map, o) : undefined;
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
function touch(s) { if (s.on) { var on = s.on; on(); } }
function svgError(message, name) { return new DOMException(message, name); }
/* A float argument of Web IDL, which must be finite. */
function svgNumber(v, what) {
  var n = +v;
  if (n !== n || n === Infinity || n === -Infinity) throw new TypeError(what + ': The provided float value is non-finite.');
  return n;
}
function svgArgs(args, count, method, name) { needArgs(args, count, "Failed to execute '" + method + "' on '" + name + "'"); }
function attrOr(el, attr, fallback) { var v = K.attr(el.__id, attr); return v == null ? fallback : v; }
function svgDefine(name, setup) {
  var I = abstractInterface(name);
  setup(I.prototype, I);
  return defineInterface(I, name);
}

/* SVGNumber, SVGLength and SVGAngle. */
var svgNumbers = svgStates();
var SVGNumber = svgDefine('SVGNumber', function (p) {
  def(p, 'value', function () { return stateIn(svgNumbers, this).value; }, function (v) {
    var s = stateIn(svgNumbers, this);
    s.value = svgNumber(v, "Failed to set the 'value' property on 'SVGNumber'");
    touch(s);
  });
});
function newSvgNumber(v) { var o = ObjectCreate(SVGNumber.prototype); WeakMapSet(svgNumbers, o, { __proto__: null, value: v, on: null }); return o; }

/* The units by their numbers in SVGLength, 1 to 10, and how many pixels an absolute one has. */
var LENGTH_UNITS = ['', '', '%', 'em', 'ex', 'px', 'cm', 'mm', 'in', 'pt', 'pc'];
var UNIT_PIXELS = [0, 1, 0, 0, 0, 1, 96 / 2.54, 96 / 25.4, 96, 96 / 72, 16];
/* The number and the unit of [text], or null when it is no length. A unit SVGLength has no number for is 0. */
function parseLength(text) {
  var m = K.svg('quantity', text);
  if (m == null) return null;
  var unit = m[1], at = unit === '' ? 1 : ArrayIndexOf(LENGTH_UNITS, unit);
  return { __proto__: null, n: m[0], type: at < 0 ? 0 : at, unit: unit };
}
/* A length's state: the element and the direction, x, y or o, that its relative units refer to, and its value [n] of [type]. */
var svgLengths = svgStates();
function lengthState(o) { var s = stateIn(svgLengths, o); if (s.sync) { var sync = s.sync; sync(); } return s; }
/* What one unit [type] of the length [s] is in user units. */
function unitSize(s, type) {
  if (UNIT_PIXELS[type]) return UNIT_PIXELS[type];
  var u = s.el ? K.svg('units', s.el.__id) : null;
  if (u == null) u = [16, 0, 0];
  if (type === 3) return u[0];
  if (type === 4) return u[0] / 2;
  if (type === 2) return (s.dir === 'x' ? u[1] : s.dir === 'y' ? u[2] : MathSqrt((u[1] * u[1] + u[2] * u[2]) / 2)) / 100;
  if (s.unit === 'rem') return 16;
  if (s.unit === 'vw' || s.unit === 'vh') return K.viewport()[s.unit === 'vw' ? 0 : 1] / 100;
  return 1;
}
function lengthText(s) { return s.n + (s.type === 0 ? s.unit : LENGTH_UNITS[s.type]); }
function unitArg(v, what) {
  var t = unsignedLong(v);
  if (t < 1 || t > 10) throw svgError(what + ': The unit type provided (' + t + ') is not supported.', 'NotSupportedError');
  return t;
}
var SVGLength = svgDefine('SVGLength', function (p, I) {
  constants(I, ['SVG_LENGTHTYPE_UNKNOWN', 'SVG_LENGTHTYPE_NUMBER', 'SVG_LENGTHTYPE_PERCENTAGE', 'SVG_LENGTHTYPE_EMS', 'SVG_LENGTHTYPE_EXS',
    'SVG_LENGTHTYPE_PX', 'SVG_LENGTHTYPE_CM', 'SVG_LENGTHTYPE_MM', 'SVG_LENGTHTYPE_IN', 'SVG_LENGTHTYPE_PT', 'SVG_LENGTHTYPE_PC'], 0);
  def(p, 'unitType', function () { return lengthState(this).type; });
  def(p, 'value', function () { var s = lengthState(this); return s.n * unitSize(s, s.type); }, function (v) {
    var s = lengthState(this), n = svgNumber(v, "Failed to set the 'value' property on 'SVGLength'"), size = unitSize(s, s.type);
    // A value in a unit that is worth nothing here is kept as a number.
    if (s.type === 0 || !size) { s.type = 1; s.n = n; } else s.n = n / size;
    touch(s);
  });
  def(p, 'valueInSpecifiedUnits', function () { return lengthState(this).n; }, function (v) {
    var s = lengthState(this);
    s.n = svgNumber(v, "Failed to set the 'valueInSpecifiedUnits' property on 'SVGLength'");
    touch(s);
  });
  def(p, 'valueAsString', function () { return lengthText(lengthState(this)); }, function (v) {
    var s = lengthState(this), r = parseLength(domString(v));
    if (r === null) throw svgError("Failed to set the 'valueAsString' property on 'SVGLength': The value provided ('" + v + "') is invalid.", 'SyntaxError');
    s.n = r.n; s.type = r.type; s.unit = r.unit;
    touch(s);
  });
  p.newValueSpecifiedUnits = function (unitType, valueInSpecifiedUnits) {
    svgArgs(arguments, 2, 'newValueSpecifiedUnits', 'SVGLength');
    var s = lengthState(this), what = "Failed to execute 'newValueSpecifiedUnits' on 'SVGLength'", t = unitArg(unitType, what);
    s.n = svgNumber(valueInSpecifiedUnits, what); s.type = t;
    touch(s);
  };
  p.convertToSpecifiedUnits = function (unitType) {
    svgArgs(arguments, 1, 'convertToSpecifiedUnits', 'SVGLength');
    var s = lengthState(this), t = unitArg(unitType, "Failed to execute 'convertToSpecifiedUnits' on 'SVGLength'"), size = unitSize(s, t);
    if (!size) throw svgError("Failed to execute 'convertToSpecifiedUnits' on 'SVGLength': Could not resolve relative length.", 'NotSupportedError');
    if (t !== s.type) { s.n = s.n * unitSize(s, s.type) / size; s.type = t; }
    touch(s);
  };
});
function newSvgLength(el, dir, text) {
  var o = ObjectCreate(SVGLength.prototype), r = parseLength(text) || { __proto__: null, n: 0, type: 1, unit: '' };
  WeakMapSet(svgLengths, o, { __proto__: null, el: el, dir: dir, n: r.n, type: r.type, unit: r.unit, on: null, sync: null });
  return o;
}
var svgAngles = svgStates(), ANGLE_UNITS = ['', '', 'deg', 'rad', 'grad'], ANGLE_DEGREES = [1, 1, 1, 180 / MathPI, 0.9];
function parseAngle(text) {
  var m = K.svg('quantity', text);
  if (m == null) return null;
  if (m[1] === 'turn') return { __proto__: null, n: m[0] * 360, type: 2 };
  var at = m[1] === '' ? 1 : ArrayIndexOf(ANGLE_UNITS, m[1]);
  return at < 0 ? null : { __proto__: null, n: m[0], type: at };
}
function angleState(o) { var s = stateIn(svgAngles, o); if (s.sync) { var sync = s.sync; sync(); } return s; }
function angleType(v, what) {
  var t = unsignedLong(v);
  if (t < 1 || t > 4) throw svgError(what + ': The unit type provided (' + t + ') is not supported.', 'NotSupportedError');
  return t;
}
var SVGAngle = svgDefine('SVGAngle', function (p, I) {
  constants(I, ['SVG_ANGLETYPE_UNKNOWN', 'SVG_ANGLETYPE_UNSPECIFIED', 'SVG_ANGLETYPE_DEG', 'SVG_ANGLETYPE_RAD', 'SVG_ANGLETYPE_GRAD'], 0);
  def(p, 'unitType', function () { return angleState(this).type; });
  def(p, 'value', function () { var s = angleState(this); return s.n * ANGLE_DEGREES[s.type]; }, function (v) {
    var s = angleState(this);
    s.n = svgNumber(v, "Failed to set the 'value' property on 'SVGAngle'") / ANGLE_DEGREES[s.type];
    touch(s);
  });
  def(p, 'valueInSpecifiedUnits', function () { return angleState(this).n; }, function (v) {
    var s = angleState(this);
    s.n = svgNumber(v, "Failed to set the 'valueInSpecifiedUnits' property on 'SVGAngle'");
    touch(s);
  });
  def(p, 'valueAsString', function () { var s = angleState(this); return s.n + ANGLE_UNITS[s.type]; }, function (v) {
    var s = angleState(this), r = parseAngle(domString(v));
    if (r === null) throw svgError("Failed to set the 'valueAsString' property on 'SVGAngle': The value provided ('" + v + "') is invalid.", 'SyntaxError');
    s.n = r.n; s.type = r.type;
    touch(s);
  });
  p.newValueSpecifiedUnits = function (unitType, valueInSpecifiedUnits) {
    svgArgs(arguments, 2, 'newValueSpecifiedUnits', 'SVGAngle');
    var s = angleState(this), what = "Failed to execute 'newValueSpecifiedUnits' on 'SVGAngle'", t = angleType(unitType, what);
    s.n = svgNumber(valueInSpecifiedUnits, what); s.type = t;
    touch(s);
  };
  p.convertToSpecifiedUnits = function (unitType) {
    svgArgs(arguments, 1, 'convertToSpecifiedUnits', 'SVGAngle');
    var s = angleState(this), t = angleType(unitType, "Failed to execute 'convertToSpecifiedUnits' on 'SVGAngle'");
    s.n = s.n * ANGLE_DEGREES[s.type] / ANGLE_DEGREES[t]; s.type = t;
    touch(s);
  };
});
function newSvgAngle() { var o = ObjectCreate(SVGAngle.prototype); WeakMapSet(svgAngles, o, { __proto__: null, n: 0, type: 1, on: null, sync: null }); return o; }

/* SVGTransform: one function of a transform list. Its matrix is an object that a script may change, which makes it a matrix(). */
var svgTransforms = svgStates(), TRANSFORM_NAMES = ['', 'matrix', 'translate', 'scale', 'rotate', 'skewX', 'skewY'];
function matrixEntries(s) { return matrixOf(s.matrix).m; }
function setEntries(s, a, b, c, d, e, f) { var m = matrixOf(s.matrix); m.m = matrix2d(a, b, c, d, e, f); m.is2D = true; }
function newSvgTransform(type, m) {
  var o = ObjectCreate(SVGTransform.prototype), s = { __proto__: null, type: type, matrix: newMatrix(DOMMatrix, m, true), angle: 0, cx: 0, cy: 0, on: null };
  matrixOf(s.matrix).on = function () { s.type = 1; s.angle = 0; touch(s); };
  WeakMapSet(svgTransforms, o, s);
  return o;
}
function transformText(s) {
  var m = matrixEntries(s), a;
  if (s.type === 2) a = [m[12], m[13]];
  else if (s.type === 3) a = [m[0], m[5]];
  else if (s.type === 4) a = s.cx || s.cy ? [s.angle, s.cx, s.cy] : [s.angle];
  else if (s.type === 5 || s.type === 6) a = [s.angle];
  else a = [m[0], m[1], m[4], m[5], m[12], m[13]];
  return (TRANSFORM_NAMES[s.type] || 'matrix') + '(' + ArrayJoin(a, ' ') + ')';
}
function setRotate(s, angle, cx, cy) {
  var sc = sinCosDegrees(angle), sin = sc[0], cos = sc[1];
  s.type = 4; s.angle = angle; s.cx = cx; s.cy = cy;
  setEntries(s, cos, sin, -sin, cos, cx - cos * cx + sin * cy, cy - sin * cx - cos * cy);
}
function setSkew(s, type, angle) {
  var t = MathTan(angle * MathPI / 180);
  s.type = type; s.angle = angle;
  setEntries(s, 1, type === 6 ? t : 0, type === 5 ? t : 0, 1, 0, 0);
}
var SVGTransform = svgDefine('SVGTransform', function (p, I) {
  constants(I, ['SVG_TRANSFORM_UNKNOWN', 'SVG_TRANSFORM_MATRIX', 'SVG_TRANSFORM_TRANSLATE', 'SVG_TRANSFORM_SCALE', 'SVG_TRANSFORM_ROTATE',
    'SVG_TRANSFORM_SKEWX', 'SVG_TRANSFORM_SKEWY'], 0);
  def(p, 'type', function () { return stateIn(svgTransforms, this).type; });
  def(p, 'matrix', function () { return stateIn(svgTransforms, this).matrix; });
  def(p, 'angle', function () { return stateIn(svgTransforms, this).angle; });
  function method(name, count, run) {
    p[name] = function () {
      svgArgs(arguments, count, name, 'SVGTransform');
      var s = stateIn(svgTransforms, this), a = [];
      for (var i = 0; i < count; i++) ArrayPush(a, svgNumber(arguments[i], "Failed to execute '" + name + "' on 'SVGTransform'"));
      run(s, a);
      touch(s);
    };
  }
  method('setTranslate', 2, function (s, a) { s.type = 2; s.angle = 0; setEntries(s, 1, 0, 0, 1, a[0], a[1]); });
  method('setScale', 2, function (s, a) { s.type = 3; s.angle = 0; setEntries(s, a[0], 0, 0, a[1], 0, 0); });
  method('setRotate', 3, function (s, a) { setRotate(s, a[0], a[1], a[2]); });
  method('setSkewX', 1, function (s, a) { setSkew(s, 5, a[0]); });
  method('setSkewY', 1, function (s, a) { setSkew(s, 6, a[0]); });
  p.setMatrix = function (matrix) {
    var s = stateIn(svgTransforms, this), m = matrixFromInit(matrix, "Failed to execute 'setMatrix' on 'SVGTransform'").m;
    s.type = 1; s.angle = 0;
    setEntries(s, m[0], m[1], m[4], m[5], m[12], m[13]);
    touch(s);
  };
});
function transformFromMatrix(matrix, what) {
  var m = matrixFromInit(matrix, what).m;
  return newSvgTransform(1, matrix2d(m[0], m[1], m[4], m[5], m[12], m[13]));
}
/* [text] from its first character on that is neither white space nor a comma. */
function skipSeparators(text) {
  var i = 0;
  while (i < text.length && StringIndexOf(' \t\n\r\f,', StringCharAt(text, i)) >= 0) i++;
  return StringSubstring(text, i);
}
/* The functions of a transform attribute, or none when one of them is not valid (SVG 2, 8.5). */
function parseTransforms(text) {
  var out = [], parts = splitOn(text, ')');
  for (var i = 0; i + 1 < parts.length; i++) {
    var part = skipSeparators(parts[i]), at = StringIndexOf(part, '('), name = at < 0 ? '' : StringTrim(StringSubstring(part, 0, at));
    var type = ArrayIndexOf(TRANSFORM_NAMES, name), a = type > 0 ? K.svg('numbers', StringSubstring(part, at + 1)) : [], n = a.length;
    if (type <= 0 || (type === 1 ? n !== 6 : type === 4 ? n !== 1 && n !== 3 : type > 4 ? n !== 1 : n !== 1 && n !== 2)) return [];
    var t = newSvgTransform(type, matrix2d(1, 0, 0, 1, 0, 0)), s = WeakMapGet(svgTransforms, t);
    if (type === 1) setEntries(s, a[0], a[1], a[2], a[3], a[4], a[5]);
    else if (type === 2) setEntries(s, 1, 0, 0, 1, a[0], n > 1 ? a[1] : 0);
    else if (type === 3) setEntries(s, a[0], 0, 0, n > 1 ? a[1] : a[0], 0, 0);
    else if (type === 4) setRotate(s, a[0], n > 1 ? a[1] : 0, n > 1 ? a[2] : 0);
    else setSkew(s, type, a[0]);
    ArrayPush(out, t);
  }
  return StringTrim(parts[parts.length - 1]) === '' ? out : [];
}

/* ---- the lists, of SVG 2, 4.5.1 ----
   A list reads its attribute again when that changed since, and writes it after each change to
   the list or to an item in it. An item that another list holds comes in as a copy. */
var svgLists = svgStates();
/* What each kind of list holds: [state] the state of an item, or null for a string; [read] the items
   of an attribute's text; [write] an item's text; [copy] a new item like another. */
var POINT_KIND = { __proto__: null, name: 'SVGPoint', join: ' ',
  state: function (o) { return pointOf(o); },
  read: function (text) { var n = K.svg('numbers', text), out = []; for (var i = 0; i + 1 < n.length; i += 2) ArrayPush(out, newPoint(DOMPoint, n[i], n[i + 1], 0, 1)); return out; },
  write: function (o) { var s = pointOf(o); return s.x + ' ' + s.y; },
  copy: function (o) { var s = pointOf(o); return newPoint(DOMPoint, s.x, s.y, 0, 1); } };
var NUMBER_KIND = { __proto__: null, name: 'SVGNumber', join: ' ',
  state: function (o) { return stateIn(svgNumbers, o); },
  read: function (text) { return listMap(K.svg('numbers', text), newSvgNumber); },
  write: function (o) { return '' + stateIn(svgNumbers, o).value; },
  copy: function (o) { return newSvgNumber(stateIn(svgNumbers, o).value); } };
var LENGTH_KIND = { __proto__: null, name: 'SVGLength', join: ' ',
  state: function (o) { return stateIn(svgLengths, o); },
  read: function (text, l) {
    var parts = asciiTokens(ArrayJoin(splitOn(text, ','), ' ')), out = [];
    for (var i = 0; i < parts.length; i++) { if (parseLength(parts[i]) === null) return []; ArrayPush(out, newSvgLength(l.el, l.dir, parts[i])); }
    return out;
  },
  write: function (o) { return lengthText(stateIn(svgLengths, o)); },
  copy: function (o, l) { return newSvgLength(l.el, l.dir, lengthText(lengthState(o))); } };
var TRANSFORM_KIND = { __proto__: null, name: 'SVGTransform', join: ' ',
  state: function (o) { return stateIn(svgTransforms, o); },
  read: parseTransforms,
  write: function (o) { return transformText(stateIn(svgTransforms, o)); },
  copy: function (o) {
    var s = stateIn(svgTransforms, o), t = newSvgTransform(s.type, copyEntries(matrixEntries(s))), c = WeakMapGet(svgTransforms, t);
    c.angle = s.angle; c.cx = s.cx; c.cy = s.cy;
    return t;
  } };
var STRING_KIND = { __proto__: null, name: 'String', join: ' ', state: null, read: asciiTokens, write: function (o) { return o; }, copy: function (o) { return o; } };
function writeList(l) {
  l.text = ArrayJoin(listMap(l.items, l.kind.write), l.kind.join);
  setAttr(l.el, l.attr, l.text);
}
function holdItem(l, item) {
  if (l.kind.state === null) return domString(item);
  var kind = l.kind, state = kind.state, copy = kind.copy, s;
  try { s = state(item); } catch (e) { throw new TypeError("parameter 1 is not of type '" + kind.name + "'."); }
  if (s.on) { item = copy(item, l); s = state(item); }
  if (kind === LENGTH_KIND) { s.el = l.el; s.dir = l.dir; }
  s.on = function () { writeList(l); };
  return item;
}
function dropItem(l, item) { if (l.kind.state !== null) { var state = l.kind.state; state(item).on = null; } }
function syncList(l) {
  var text = K.attr(l.el.__id, l.attr), kind = l.kind, read = kind.read;
  if (text == null) text = '';
  if (text === l.text) return l.items;
  for (var i = 0; i < l.items.length; i++) dropItem(l, l.items[i]);
  l.text = text;
  l.items = listMap(read(text, l), function (item) { return holdItem(l, item); });
  return l.items;
}
function svgList(o) { var l = stateIn(svgLists, o); syncList(l); return l; }
function listIndex(l, v, method, name) {
  var i = unsignedLong(v);
  if (i >= l.items.length) {
    throw svgError("Failed to execute '" + method + "' on '" + name + "': The index provided (" + i + ') is greater than the maximum bound (' + (l.items.length - 1) + ').', 'IndexSizeError');
  }
  return i;
}
function listInterface(name) {
  return svgDefine(name, function (p) {
    def(p, 'length', function () { return svgList(this).items.length; });
    def(p, 'numberOfItems', function () { return svgList(this).items.length; });
    p.clear = function () {
      var l = svgList(this);
      for (var i = 0; i < l.items.length; i++) dropItem(l, l.items[i]);
      l.items = [];
      writeList(l);
    };
    p.initialize = function (newItem) {
      svgArgs(arguments, 1, 'initialize', name);
      var l = svgList(this), item = holdItem(l, newItem);
      for (var i = 0; i < l.items.length; i++) dropItem(l, l.items[i]);
      l.items = [item];
      writeList(l);
      return item;
    };
    p.getItem = function (index) { svgArgs(arguments, 1, 'getItem', name); var l = svgList(this); return l.items[listIndex(l, index, 'getItem', name)]; };
    p.insertItemBefore = function (newItem, index) {
      svgArgs(arguments, 2, 'insertItemBefore', name);
      var l = svgList(this), at = MathMin(unsignedLong(index), l.items.length), item = holdItem(l, newItem);
      for (var i = l.items.length; i > at; i--) l.items[i] = l.items[i - 1];
      l.items[at] = item;
      writeList(l);
      return item;
    };
    p.replaceItem = function (newItem, index) {
      svgArgs(arguments, 2, 'replaceItem', name);
      var l = svgList(this), at = listIndex(l, index, 'replaceItem', name), item = holdItem(l, newItem);
      dropItem(l, l.items[at]);
      l.items[at] = item;
      writeList(l);
      return item;
    };
    p.removeItem = function (index) {
      svgArgs(arguments, 1, 'removeItem', name);
      var l = svgList(this), at = listIndex(l, index, 'removeItem', name), item = l.items[at];
      dropItem(l, item);
      listRemoveAt(l.items, at);
      writeList(l);
      return item;
    };
    p.appendItem = function (newItem) {
      svgArgs(arguments, 1, 'appendItem', name);
      var l = svgList(this), item = holdItem(l, newItem);
      ArrayPush(l.items, item);
      writeList(l);
      return item;
    };
    iterableList(p, false);
  });
}
var SVGPointList = listInterface('SVGPointList'), SVGNumberList = listInterface('SVGNumberList'), SVGLengthList = listInterface('SVGLengthList');
var SVGStringList = listInterface('SVGStringList'), SVGTransformList = listInterface('SVGTransformList');
SVGTransformList.prototype.createSVGTransformFromMatrix = function (matrix) {
  stateIn(svgLists, this);
  return transformFromMatrix(matrix, "Failed to execute 'createSVGTransformFromMatrix' on 'SVGTransformList'");
};
SVGTransformList.prototype.consolidate = function () {
  var l = svgList(this);
  if (!l.items.length) return null;
  var m = copyEntries(IDENTITY_MATRIX);
  for (var i = 0; i < l.items.length; i++) { m = matrixMultiply(m, matrixEntries(stateIn(svgTransforms, l.items[i]))); dropItem(l, l.items[i]); }
  l.items = [holdItem(l, newSvgTransform(1, m))];
  writeList(l);
  return l.items[0];
};
/* The one list object of the attribute [attr] of [el]. */
function attrList(el, attr, I, kind, dir) {
  return cachedList(el, 'svg ' + attr, function () {
    var l = { __proto__: null, el: el, attr: attr, kind: kind, dir: dir, items: [], text: '' };
    var list = makeList(I.prototype, ALWAYS, function () { return syncList(l); }, null);
    WeakMapSet(svgLists, list, l);
    listState(list).setIndex = function (i, v) { syncList(l); var at = listIndex(l, i, 'replaceItem', kind.name + 'List'), item = holdItem(l, v); dropItem(l, l.items[at]); l.items[at] = item; writeList(l); };
    return list;
  });
}

/* SVGPreserveAspectRatio. */
var svgRatios = svgStates(), RATIO_NAMES = ['', 'none'];
(function (parts) { for (var y = 0; y < 3; y++) for (var x = 0; x < 3; x++) ArrayPush(RATIO_NAMES, 'x' + parts[x] + 'Y' + parts[y]); })(['Min', 'Mid', 'Max']);
function ratioOf(o) {
  var s = stateIn(svgRatios, o), t = asciiTokens(attrOr(s.el, 'preserveAspectRatio', '')), at = ArrayIndexOf(RATIO_NAMES, t.length ? t[0] : 'xMidYMid');
  // Past the end of an array, a read finds what a script put on Array.prototype.
  return at < 1 ? [6, 1] : [at, t.length > 1 && t[1] === 'slice' ? 2 : 1];
}
function writeRatio(o, r) { setAttr(stateIn(svgRatios, o).el, 'preserveAspectRatio', RATIO_NAMES[r[0]] + ' ' + (r[1] === 2 ? 'slice' : 'meet')); }
var SVGPreserveAspectRatio = svgDefine('SVGPreserveAspectRatio', function (p, I) {
  constants(I, ['SVG_PRESERVEASPECTRATIO_UNKNOWN', 'SVG_PRESERVEASPECTRATIO_NONE', 'SVG_PRESERVEASPECTRATIO_XMINYMIN', 'SVG_PRESERVEASPECTRATIO_XMIDYMIN',
    'SVG_PRESERVEASPECTRATIO_XMAXYMIN', 'SVG_PRESERVEASPECTRATIO_XMINYMID', 'SVG_PRESERVEASPECTRATIO_XMIDYMID', 'SVG_PRESERVEASPECTRATIO_XMAXYMID',
    'SVG_PRESERVEASPECTRATIO_XMINYMAX', 'SVG_PRESERVEASPECTRATIO_XMIDYMAX', 'SVG_PRESERVEASPECTRATIO_XMAXYMAX'], 0);
  constants(I, ['SVG_MEETORSLICE_UNKNOWN', 'SVG_MEETORSLICE_MEET', 'SVG_MEETORSLICE_SLICE'], 0);
  def(p, 'align', function () { return ratioOf(this)[0]; }, function (v) {
    var n = unsignedLong(v);
    if (n < 1 || n > 10) throw svgError("Failed to set the 'align' property on 'SVGPreserveAspectRatio': The alignment provided is invalid.", 'NotSupportedError');
    writeRatio(this, [n, ratioOf(this)[1]]);
  });
  def(p, 'meetOrSlice', function () { return ratioOf(this)[1]; }, function (v) {
    var n = unsignedLong(v);
    if (n < 1 || n > 2) throw svgError("Failed to set the 'meetOrSlice' property on 'SVGPreserveAspectRatio': The meetOrSlice provided is invalid.", 'NotSupportedError');
    writeRatio(this, [ratioOf(this)[0], n]);
  });
});

/* ---- the animated values, of SVG 2, 4.5.4 ----
   Nothing animates here yet, so animVal is what baseVal is, as SVG 2 has it: the same object for a value that is one. */
var svgAnimated = svgStates();
function animatedInterface(name) {
  return svgDefine(name, function (p) {
    function get() { var s = stateIn(svgAnimated, this), g = s.get; return g(s.el, s.attr, s.extra); }
    def(p, 'baseVal', get, function (v) { var s = stateIn(svgAnimated, this), set = s.set; if (set) set(s.el, s.attr, s.extra, v); });
    def(p, 'animVal', get);
  });
}
var ANIMATED = ObjectCreate(null);
(function (names) { for (var i = 0; i < names.length; i++) ANIMATED[names[i]] = animatedInterface('SVGAnimated' + names[i]); })(['Length', 'LengthList',
  'Number', 'NumberList', 'Integer', 'Boolean', 'Enumeration', 'Angle', 'Rect', 'PreserveAspectRatio', 'TransformList']);
/* An object that mirrors an attribute: made once, read again when the attribute's text changed, and written back by [write]. */
function mirrored(el, attr, make, state, read, write) {
  return cachedList(el, 'svg ' + attr, function () {
    var o = make(), s = state(o), text;
    s.sync = function () { var now = K.attr(el.__id, attr); if (now == null) now = null; if (now !== text) { text = now; read(s, now); } };
    s.on = function () { text = write(s); setAttr(el, attr, text); };
    var sync = s.sync;
    sync();
    return o;
  });
}
var TYPES = {
  __proto__: null,
  /* A length: the direction, then the value without the attribute. */
  L: ['Length', function (el, attr, x) {
    return mirrored(el, attr, function () { return newSvgLength(el, StringCharAt(x, 0), ''); }, function (o) { return WeakMapGet(svgLengths, o); },
      function (s, text) { var r = (text === null ? null : parseLength(text)) || parseLength(StringSubstring(x, 1)); s.n = r.n; s.type = r.type; s.unit = r.unit; }, lengthText);
  }],
  I: ['LengthList', function (el, attr, x) { return attrList(el, attr, SVGLengthList, LENGTH_KIND, x); }],
  D: ['NumberList', function (el, attr) { return attrList(el, attr, SVGNumberList, NUMBER_KIND); }],
  T: ['TransformList', function (el, attr) { return attrList(el, attr, SVGTransformList, TRANSFORM_KIND); }],
  /* A number: which one of the attribute's, then the value without it. */
  N: ['Number', function (el, attr, x) {
    var n = K.svg('numbers', attrOr(el, attr, '')), at = +StringCharAt(x, 0);
    return n.length ? n[at < n.length ? at : n.length - 1] : +StringSubstring(x, 1);
  }, function (el, attr, x, v) {
    var n = K.svg('numbers', attrOr(el, attr, '')), at = +StringCharAt(x, 0), value = svgNumber(v, "Failed to set the 'baseVal' property on 'SVGAnimatedNumber'");
    if (!at && n.length < 2) { setAttr(el, attr, '' + value); return; }
    setAttr(el, attr, at ? (n.length ? n[0] : 0) + ' ' + value : value + ' ' + n[1]);
  }],
  B: ['Boolean', function (el, attr) { return K.attr(el.__id, attr) === 'true'; }, function (el, attr, x, v) { setAttr(el, attr, v ? 'true' : 'false'); }],
  /* An enumeration: the names of its values from 1 on, then the number of the default when it is not the first. */
  E: ['Enumeration', function (el, attr, x) { var names = splitOn(x, '|'), at = ArrayIndexOf(names, attrOr(el, attr, null)); return at >= 0 ? at + 1 : names.length > 2 && names[2] === '2' ? 2 : 1; },
    function (el, attr, x, v) {
      var names = splitOn(x, '|'), n = unsignedLong(v);
      if (n < 1 || n > names.length || names[n - 1] === '2') throw new TypeError("Failed to set the 'baseVal' property on 'SVGAnimatedEnumeration': The enumeration value provided (" + n + ') is invalid.');
      setAttr(el, attr, names[n - 1]);
    }],
  V: ['Rect', function (el, attr) {
    return mirrored(el, attr, function () { return newRect(DOMRect, 0, 0, 0, 0); }, rectOf0, function (s, text) {
      var n = text === null ? [] : K.svg('numbers', text), ok = n.length === 4 && n[2] >= 0 && n[3] >= 0;
      s.x = ok ? n[0] : 0; s.y = ok ? n[1] : 0; s.width = ok ? n[2] : 0; s.height = ok ? n[3] : 0;
    }, function (s) { return s.x + ' ' + s.y + ' ' + s.width + ' ' + s.height; });
  }],
  P: ['PreserveAspectRatio', function (el) {
    return cachedList(el, 'svg ratio', function () { var o = ObjectCreate(SVGPreserveAspectRatio.prototype); WeakMapSet(svgRatios, o, { __proto__: null, el: el }); return o; });
  }],
  /* The angle and the type of a marker's orient attribute (SVG 2, 11.6.2). */
  A: ['Angle', function (el, attr) {
    return mirrored(el, attr, newSvgAngle, function (o) { return WeakMapGet(svgAngles, o); }, function (s, text) {
      var r = text === null ? null : parseAngle(text); s.n = r ? r.n : 0; s.type = r ? r.type : 1;
    }, function (s) { return s.n + ANGLE_UNITS[s.type]; });
  }],
  O: ['Enumeration', function (el, attr) { var v = attrOr(el, attr, ''); return v === 'auto' ? 1 : v === 'auto-start-reverse' ? 3 : 2; },
    function (el, attr, x, v) { var n = unsignedLong(v); if (n < 1 || n > 3) throw new TypeError('The enumeration value provided is invalid.'); setAttr(el, attr, n === 1 ? 'auto' : n === 3 ? 'auto-start-reverse' : '0'); }]
};
function rectOf0(o) { return WeakMapGet(rects, o); }
/* Gives [p] the attributes of [spec]: tokens of a property name, its type above, what the type
   takes and, when another, the attribute's name, with a colon between. */
function svgAttributes(p, spec) {
  var all = asciiTokens(spec);
  for (var i = 0; i < all.length; i++) (function (parts) {
    var name = parts[0], type = TYPES[StringCharAt(parts[1], 0)], extra = StringSubstring(parts[1], 1), attr = parts[2] || name;
    def(p, name, function () {
      var el = wrap(idOf(this));
      return cachedList(el, 'animated ' + name, function () {
        var o = ObjectCreate(ANIMATED[type[0]].prototype);
        WeakMapSet(svgAnimated, o, { __proto__: null, el: el, attr: attr, extra: extra, get: type[1], set: type[2] || null });
        return o;
      });
    });
  })(splitOn(all[i], ':'));
}
(function () {
  function on(names, spec) { var all = asciiTokens(names); for (var i = 0; i < all.length; i++) svgAttributes(SVG_TYPES[all[i]].prototype, spec); }
  var box = 'x:Lx0 y:Ly0 width:Lx0 height:Ly0', UNITS = 'EuserSpaceOnUse|objectBoundingBox', BOX = UNITS + '|2';
  svgAttributes(SVGGraphicsElement.prototype, 'transform:T');
  svgAttributes(SVGGeometryElement.prototype, 'pathLength:N00');
  svgAttributes(SVGTextContentElement.prototype, 'textLength:Lx0 lengthAdjust:Espacing|spacingAndGlyphs');
  svgAttributes(SVG_PARENTS.P.prototype, 'x:Ix y:Iy dx:Ix dy:Iy rotate:D');
  on('svg', 'x:Lx0 y:Ly0 width:Lx100% height:Ly100%');
  on('svg symbol marker pattern view', 'viewBox:V preserveAspectRatio:P');
  on('image', 'preserveAspectRatio:P');
  on('rect image use foreignObject pattern', box);
  on('rect', 'rx:Lx0 ry:Ly0');
  on('circle', 'cx:Lx0 cy:Ly0 r:Lo0');
  on('ellipse', 'cx:Lx0 cy:Ly0 rx:Lx0 ry:Ly0');
  on('line', 'x1:Lx0 y1:Ly0 x2:Lx0 y2:Ly0');
  on('linearGradient', 'x1:Lx0% y1:Ly0% x2:Lx100% y2:Ly0%');
  on('radialGradient', 'cx:Lx50% cy:Ly50% r:Lo50% fx:Lx50% fy:Ly50% fr:Lo0%');
  svgAttributes(SVG_PARENTS.R.prototype, 'gradientUnits:' + BOX + ' gradientTransform:T spreadMethod:Epad|reflect|repeat');
  on('stop', 'offset:N00');
  on('clipPath', 'clipPathUnits:' + UNITS);
  on('mask filter', 'x:Lx-10% y:Ly-10% width:Lx120% height:Ly120%');
  on('mask', 'maskUnits:' + BOX + ' maskContentUnits:' + UNITS);
  on('pattern', 'patternUnits:' + BOX + ' patternContentUnits:' + UNITS + ' patternTransform:T');
  on('filter', 'filterUnits:' + BOX + ' primitiveUnits:' + UNITS);
  on('marker', 'refX:Lx0 refY:Ly0 markerWidth:Lx3 markerHeight:Ly3 markerUnits:EuserSpaceOnUse|strokeWidth|2 orientAngle:A:orient orientType:O:orient');
  on('textPath', 'startOffset:Lx0 method:Ealign|stretch spacing:Eauto|exact');
  on('feBlend feColorMatrix feComponentTransfer feComposite feConvolveMatrix feDiffuseLighting feDisplacementMap feDropShadow feFlood feGaussianBlur ' +
    'feImage feMerge feMorphology feOffset feSpecularLighting feTile feTurbulence', 'x:Lx0% y:Ly0% width:Lx100% height:Ly100%');
  on('feGaussianBlur feDropShadow', 'stdDeviationX:N00:stdDeviation stdDeviationY:N10:stdDeviation');
  on('feOffset feDropShadow', 'dx:N00 dy:N00');
  on('feColorMatrix', 'values:D');
  on('feMorphology', 'radiusX:N00:radius radiusY:N10:radius');
  on('feTurbulence', 'baseFrequencyX:N00:baseFrequency baseFrequencyY:N10:baseFrequency seed:N00');
  on('feComposite', 'k1:N00 k2:N00 k3:N00 k4:N00');
  on('feDisplacementMap', 'scale:N00');
})();
var SVGUnitTypes = svgDefine('SVGUnitTypes', function (p, I) { constants(I, ['SVG_UNIT_TYPE_UNKNOWN', 'SVG_UNIT_TYPE_USERSPACEONUSE', 'SVG_UNIT_TYPE_OBJECTBOUNDINGBOX'], 0); });
constants(SVG_PARENTS.R, ['SVG_SPREADMETHOD_UNKNOWN', 'SVG_SPREADMETHOD_PAD', 'SVG_SPREADMETHOD_REFLECT', 'SVG_SPREADMETHOD_REPEAT'], 0);
constants(SVG_TYPES.marker, ['SVG_MARKERUNITS_UNKNOWN', 'SVG_MARKERUNITS_USERSPACEONUSE', 'SVG_MARKERUNITS_STROKEWIDTH'], 0);
constants(SVG_TYPES.marker, ['SVG_MARKER_ORIENT_UNKNOWN', 'SVG_MARKER_ORIENT_AUTO', 'SVG_MARKER_ORIENT_ANGLE'], 0);
constants(SVG_TYPES.textPath, ['TEXTPATH_METHODTYPE_UNKNOWN', 'TEXTPATH_METHODTYPE_ALIGN', 'TEXTPATH_METHODTYPE_STRETCH'], 0);
constants(SVG_TYPES.textPath, ['TEXTPATH_SPACINGTYPE_UNKNOWN', 'TEXTPATH_SPACINGTYPE_AUTO', 'TEXTPATH_SPACINGTYPE_EXACT'], 0);

/* ---- the geometry ---- */
(function (p) {
  function matrix(m) { return m == null ? null : newMatrix(DOMMatrix, matrix2d(m[0], m[1], m[2], m[3], m[4], m[5]), true); }
  /* The box, whose options say which parts count (SVG 2, 8.10): fill alone unless a script asks. */
  p.getBBox = function (options) {
    var id = idOf(this), o = options == null ? null : options, r;
    if (o !== null && typeof o !== 'object' && typeof o !== 'function') throw new TypeError("Failed to execute 'getBBox' on 'SVGGraphicsElement': The provided value is not of type 'SVGBoundingBoxOptions'.");
    r = o === null ? K.svg('bbox', id, true, false, false, false)
      : K.svg('bbox', id, o.fill === undefined || !!o.fill, !!o.stroke, !!o.markers, !!o.clipped);
    return r == null ? newRect(DOMRect, 0, 0, 0, 0) : newRect(DOMRect, r[0], r[1], r[2], r[3]);
  };
  p.getCTM = function () { return matrix(K.svg('ctm', idOf(this))); };
  p.getScreenCTM = function () { return matrix(K.svg('screen', idOf(this))); };
  function viewport(farthest) {
    return function () {
      var id = idOf(this), found = null;
      for (var at = svgAncestor(id); at != null; at = svgAncestor(at)) { found = at; if (!farthest) break; }
      return wrap(found);
    };
  }
  def(p, 'nearestViewportElement', viewport(false));
  def(p, 'farthestViewportElement', viewport(true));
  function strings(name) { def(p, name, function () { return attrList(wrap(idOf(this)), name, SVGStringList, STRING_KIND); }); }
  strings('requiredExtensions');
  strings('systemLanguage');
})(SVGGraphicsElement.prototype);
(function (p) {
  p.getTotalLength = function () { return K.svg('length', idOf(this)); };
  p.getPointAtLength = function (distance) {
    svgArgs(arguments, 1, 'getPointAtLength', 'SVGGeometryElement');
    var id = idOf(this), r = K.svg('point', id, svgNumber(distance, "Failed to execute 'getPointAtLength' on 'SVGGeometryElement'"));
    if (r == null) throw svgError("Failed to execute 'getPointAtLength' on 'SVGGeometryElement': The element's path is empty.", 'InvalidStateError');
    return newPoint(DOMPoint, r[0], r[1], 0, 1);
  };
  function inside(method, op) {
    p[method] = function (point) {
      var id = idOf(this), q = pointOf(pointFromInit(DOMPoint, point, "Failed to execute '" + method + "' on 'SVGGeometryElement'"));
      return q.x === q.x && q.y === q.y && K.svg(op, id, q.x, q.y);
    };
  }
  inside('isPointInFill', 'fill');
  inside('isPointInStroke', 'stroke');
})(SVGGeometryElement.prototype);
(function (p) {
  var T = 'SVGTextContentElement';
  function indexError(method, i, count) {
    return svgError("Failed to execute '" + method + "' on '" + T + "': The index provided (" + i + ') is greater than or equal to the maximum bound (' + count + ').', 'IndexSizeError');
  }
  p.getNumberOfChars = function () { return K.svg('chars', idOf(this)); };
  p.getComputedTextLength = function () { return K.svg('advance', idOf(this), 0, 2147483647); };
  p.getSubStringLength = function (charnum, nchars) {
    svgArgs(arguments, 2, 'getSubStringLength', T);
    var id = idOf(this), from = unsignedLong(charnum), count = unsignedLong(nchars), all = K.svg('chars', id);
    if (from >= all) throw indexError('getSubStringLength', from, all);
    return K.svg('advance', id, from, count);
  };
  p.selectSubString = function () { idOf(this); };
  function place(method, make) {
    p[method] = function (charnum) {
      svgArgs(arguments, 1, method, T);
      var id = idOf(this), i = unsignedLong(charnum), all = K.svg('chars', id);
      if (i >= all) throw indexError(method, i, all);
      return make(K.svg('char', id, i));
    };
  }
  place('getStartPositionOfChar', function (c) { return newPoint(DOMPoint, c[0], c[1], 0, 1); });
  place('getEndPositionOfChar', function (c) { return newPoint(DOMPoint, c[2], c[3], 0, 1); });
  place('getExtentOfChar', function (c) { return newRect(DOMRect, c[4], c[5], c[6], c[7]); });
  place('getRotationOfChar', function (c) { return c[8]; });
  p.getCharNumAtPosition = function (point) {
    var id = idOf(this), q = pointOf(pointFromInit(DOMPoint, point, "Failed to execute 'getCharNumAtPosition' on '" + T + "'"));
    return K.svg('charAt', id, q.x, q.y);
  };
})(SVGTextContentElement.prototype);
(function (names) {
  for (var i = 0; i < names.length; i++) {
    var p = SVG_TYPES[names[i]].prototype;
    def(p, 'points', function () { return attrList(wrap(idOf(this)), 'points', SVGPointList, POINT_KIND); });
    def(p, 'animatedPoints', function () { return attrList(wrap(idOf(this)), 'points', SVGPointList, POINT_KIND); });
  }
})(['polygon', 'polyline']);

/* SVGSVGElement, of SVG 2, 5.11.2, with the clock that a document's animations will run on. */
(function (p, I) {
  var clocks = new WeakMap(), started = K.now();
  function clockOf(el) {
    var c = WeakMapGet(clocks, el);
    if (c === undefined) { c = { __proto__: null, base: started, paused: null }; WeakMapSet(clocks, el, c); }
    return c;
  }
  function clock(svg) { return clockOf(wrap(idOf(svg))); }
  p.getCurrentTime = function () { var c = clock(this); return ((c.paused === null ? K.now() : c.paused) - c.base) / 1000; };
  p.setCurrentTime = function (seconds) {
    svgArgs(arguments, 1, 'setCurrentTime', 'SVGSVGElement');
    var c = clock(this);
    c.base = (c.paused === null ? K.now() : c.paused) - svgNumber(seconds, "Failed to execute 'setCurrentTime' on 'SVGSVGElement'") * 1000;
  };
  p.pauseAnimations = function () { var c = clock(this); if (c.paused === null) c.paused = K.now(); };
  p.unpauseAnimations = function () { var c = clock(this); if (c.paused !== null) { c.base += K.now() - c.paused; c.paused = null; } };
  p.animationsPaused = function () { return clock(this).paused !== null; };
  /* The page is drawn once a script returns, so nothing is held back or asked for. */
  p.suspendRedraw = function () { idOf(this); return 1; };
  p.unsuspendRedraw = function () { idOf(this); };
  p.unsuspendRedrawAll = function () { idOf(this); };
  p.forceRedraw = function () { idOf(this); };
  p.deselectAll = function () { idOf(this); };
  var scales = new WeakMap();
  def(p, 'currentScale', function () { var v = WeakMapGet(scales, wrap(idOf(this))); return v === undefined ? 1 : v; },
    function (v) { WeakMapSet(scales, wrap(idOf(this)), svgNumber(v, "Failed to set the 'currentScale' property on 'SVGSVGElement'")); });
  def(p, 'currentTranslate', function () { return cachedList(wrap(idOf(this)), 'svg translate', function () { return newPoint(DOMPoint, 0, 0, 0, 1); }); });
  p.createSVGNumber = function () { idOf(this); return newSvgNumber(0); };
  p.createSVGLength = function () { return newSvgLength(wrap(idOf(this)), 'o', '0'); };
  p.createSVGAngle = function () { idOf(this); return newSvgAngle(); };
  p.createSVGPoint = function () { idOf(this); return newPoint(DOMPoint, 0, 0, 0, 1); };
  p.createSVGMatrix = function () { idOf(this); return newMatrix(DOMMatrix, copyEntries(IDENTITY_MATRIX), true); };
  p.createSVGRect = function () { idOf(this); return newRect(DOMRect, 0, 0, 0, 0); };
  p.createSVGTransform = function () { idOf(this); return newSvgTransform(1, copyEntries(IDENTITY_MATRIX)); };
  p.createSVGTransformFromMatrix = function (matrix) { idOf(this); return transformFromMatrix(matrix, "Failed to execute 'createSVGTransformFromMatrix' on 'SVGSVGElement'"); };
  p.getElementById = function (elementId) {
    var key = domString(elementId), found = descendants(idOf(this), function (id) { return K.attr(id, 'id') === key; });
    return found.length ? wrap(found[0]) : null;
  };
  function within(svg, rect, enclosed, reference) {
    var r = rectOf(rect);
    return K.svg('in', idOf(svg), r.x, r.y, r.width, r.height, enclosed, reference == null ? null : idOf(reference));
  }
  p.getIntersectionList = function (rect, reference) { return staticNodes(within(this, rect, false, reference)); };
  p.getEnclosureList = function (rect, reference) { return staticNodes(within(this, rect, true, reference)); };
  function check(method, enclosed) {
    p[method] = function (element, rect) { return ArrayIndexOf(within(this, rect, enclosed, element), idOf(element)) >= 0; };
  }
  check('checkIntersection', false);
  check('checkEnclosure', true);
  constants(I, ['SVG_ZOOMANDPAN_UNKNOWN', 'SVG_ZOOMANDPAN_DISABLE', 'SVG_ZOOMANDPAN_MAGNIFY'], 0);
})(SVG_TYPES.svg.prototype, SVG_TYPES.svg);
(function (names) {
  /* The attributes that are plain strings of the element. */
  for (var i = 0; i < names.length; i++) (function (parts) {
    def(SVG_TYPES[parts[0]].prototype, parts[1], function () { return attrOr(wrap(idOf(this)), parts[1], ''); }, function (v) { setAttr(wrap(idOf(this)), parts[1], domString(v)); });
  })(splitOn(names[i], '.'));
})(['script.type', 'style.type', 'style.media', 'style.title', 'a.rel', 'a.type', 'a.hreflang']);
animatedInterfaceString(SVG_TYPES.a.prototype, 'target');
function animatedInterfaceString(p, name) { def(p, name, function () { return animatedString(wrap(idOf(this)), name); }); }
"""
