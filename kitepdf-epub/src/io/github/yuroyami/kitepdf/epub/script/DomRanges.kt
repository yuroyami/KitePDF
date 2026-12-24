package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] with `Range` (DOM Standard, 5) and its additions in DOM Parsing and
 * Serialization and CSSOM View (#1262). The host keeps the two points of each range, which the
 * changes of the tree move, as [TreeChanges] has it.
 */
internal const val DOM_PRELUDE_RANGE: String = """/* ---- ranges, of the DOM Standard, 5 (#1262) ---- */
var rangeIds = new WeakMap(), AbstractRange = abstractInterface('AbstractRange');
function rangeId(r) {
  var id = r !== null && typeof r === 'object' ? WeakMapGet(rangeIds, r) : undefined;
  if (id === undefined) throw new TypeError('Illegal invocation');
  return id;
}
/* The points of the range [r]: the start node, as an id, the start offset, the end node and the end offset. */
function rangePoints(r) { return K.range(rangeId(r)); }
function Range() {
  needNew(this, Range, 'Range', function (o) { return WeakMapHas(rangeIds, o); });
  makeRange(this, rootId, 0);
}
Range.prototype = ObjectCreate(AbstractRange.prototype);
function makeRange(o, node, offset) {
  var id = K.newRange(node, offset);
  WeakMapSet(rangeIds, o, id);
  track(o, id);
  return o;
}
def(AbstractRange.prototype, 'startContainer', function () { return wrap(rangePoints(this)[0]); });
def(AbstractRange.prototype, 'startOffset', function () { return rangePoints(this)[1]; });
def(AbstractRange.prototype, 'endContainer', function () { return wrap(rangePoints(this)[2]); });
def(AbstractRange.prototype, 'endOffset', function () { return rangePoints(this)[3]; });
def(AbstractRange.prototype, 'collapsed', function () { var p = rangePoints(this); return p[0] === p[2] && p[1] === p[3]; });
defineInterface(AbstractRange, 'AbstractRange');
defineInterface(Range, 'Range', AbstractRange, 0);
constants(Range, ['START_TO_START', 'START_TO_END', 'END_TO_END', 'END_TO_START'], 0);
Document.prototype.createRange = function () { return makeRange(ObjectCreate(Range.prototype), idOf(this), 0); };
/* Whether [node] is [ancestor] or in it, as ids. */
function holds(ancestor, node) {
  for (var t = node; t != null; t = K.parent(t)) if (t === ancestor) return true;
  return false;
}
function commonAncestor(a, b) { for (var c = a; !holds(c, b);) c = K.parent(c); return c; }
def(Range.prototype, 'commonAncestorContainer', function () { var p = rangePoints(this); return wrap(commonAncestor(p[0], p[2])); });
function rangeWhat(name) { return "Failed to execute '" + name + "' on 'Range'"; }
/* [node] and [offset] as a place in the tree, checked as "set the start or end" does. */
function rangePlace(node, offset, what) {
  if (!isNode(node)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  var at = unsignedLong(offset), id = node.__id;
  if (K.kind(id) === 10) throw new DOMException(what + ': The node provided is a document type.', 'InvalidNodeTypeError');
  if (at > K.length(id)) throw new DOMException(what + ': The offset ' + at + " is larger than the node's length (" + K.length(id) + ').', 'IndexSizeError');
  return [id, at];
}
/* The parent of [node] as an id, or an InvalidNodeTypeError. */
function rangeParent(node, what) {
  if (!isNode(node)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  var p = K.parent(node.__id);
  if (p == null) throw new DOMException(what + ': the given Node has no parent.', 'InvalidNodeTypeError');
  return p;
}
Range.prototype.setStart = function (node, offset) {
  var id = rangeId(this), what = rangeWhat('setStart');
  needArgs(arguments, 2, what);
  var p = rangePlace(node, offset, what);
  K.setRange(id, false, p[0], p[1]);
};
Range.prototype.setEnd = function (node, offset) {
  var id = rangeId(this), what = rangeWhat('setEnd');
  needArgs(arguments, 2, what);
  var p = rangePlace(node, offset, what);
  K.setRange(id, true, p[0], p[1]);
};
(function (names) {
  function member(name, end, after) {
    Range.prototype[name] = function (node) {
      var id = rangeId(this), what = rangeWhat(name);
      needArgs(arguments, 1, what);
      var p = rangeParent(node, what);
      K.setRange(id, end, p, K.index(node.__id) + after);
    };
  }
  for (var i = 0; i < names.length; i++) member(names[i], i > 1, i % 2);
})(['setStartBefore', 'setStartAfter', 'setEndBefore', 'setEndAfter']);
Range.prototype.collapse = function (toStart) {
  var id = rangeId(this), p = K.range(id);
  if (toStart) K.setRange(id, true, p[0], p[1]); else K.setRange(id, false, p[2], p[3]);
};
/* Puts the range [id] around the node [node] of [parent]. */
function selectId(id, parent, node) {
  var at = K.index(node);
  K.setRange(id, false, parent, at);
  K.setRange(id, true, parent, at + 1);
}
Range.prototype.selectNode = function (node) {
  var id = rangeId(this), what = rangeWhat('selectNode');
  needArgs(arguments, 1, what);
  selectId(id, rangeParent(node, what), node.__id);
};
Range.prototype.selectNodeContents = function (node) {
  var id = rangeId(this), what = rangeWhat('selectNodeContents');
  needArgs(arguments, 1, what);
  var p = rangePlace(node, 0, what);
  K.setRange(id, false, p[0], 0);
  K.setRange(id, true, p[0], K.length(p[0]));
};
Range.prototype.compareBoundaryPoints = function (how, sourceRange) {
  var what = rangeWhat('compareBoundaryPoints'), mine = rangePoints(this);
  needArgs(arguments, 2, what);
  var h = unsignedLong(how) % 65536;
  if (sourceRange === null || typeof sourceRange !== 'object' || !WeakMapHas(rangeIds, sourceRange)) throw new TypeError(what + ": parameter 2 is not of type 'Range'.");
  if (h > 3) throw new DOMException(what + ': The comparison method provided must be one of the constants of Range.', 'NotSupportedError');
  var other = rangePoints(sourceRange);
  if (rootOf(mine[0]) !== rootOf(other[0])) throw new DOMException(what + ': The two Ranges are in different trees.', 'WrongDocumentError');
  var a = h === 0 || h === 3 ? 0 : 2, b = h === 0 || h === 1 ? 0 : 2;
  return K.comparePoints(mine[a], mine[a + 1], other[b], other[b + 1]);
};
Range.prototype.cloneRange = function () {
  var p = rangePoints(this), copy = makeRange(ObjectCreate(Range.prototype), p[0], p[1]);
  K.setRange(rangeId(copy), true, p[2], p[3]);
  return copy;
};
Range.prototype.detach = function () { rangeId(this); };
/* -1, 0 or 1 as a place is before, in or after the range with the points [p]. */
function placeInRange(p, node, at) {
  if (K.comparePoints(node, at, p[0], p[1]) < 0) return -1;
  return K.comparePoints(node, at, p[2], p[3]) > 0 ? 1 : 0;
}
Range.prototype.isPointInRange = function (node, offset) {
  var p = rangePoints(this), what = rangeWhat('isPointInRange');
  needArgs(arguments, 2, what);
  if (!isNode(node)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  if (rootOf(node.__id) !== rootOf(p[0])) return false;
  var at = rangePlace(node, offset, what);
  return placeInRange(p, at[0], at[1]) === 0;
};
Range.prototype.comparePoint = function (node, offset) {
  var p = rangePoints(this), what = rangeWhat('comparePoint');
  needArgs(arguments, 2, what);
  if (!isNode(node)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  if (rootOf(node.__id) !== rootOf(p[0])) throw new DOMException(what + ': The node provided and the Range are not in the same tree.', 'WrongDocumentError');
  var at = rangePlace(node, offset, what);
  return placeInRange(p, at[0], at[1]);
};
Range.prototype.intersectsNode = function (node) {
  var p = rangePoints(this), what = rangeWhat('intersectsNode');
  needArgs(arguments, 1, what);
  if (!isNode(node)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  var id = node.__id, parent = K.parent(id);
  if (rootOf(id) !== rootOf(p[0])) return false;
  if (parent == null) return true;
  var at = K.index(id);
  return K.comparePoints(parent, at, p[2], p[3]) < 0 && K.comparePoints(parent, at + 1, p[0], p[1]) > 0;
};
Range.prototype.toString = function () { return K.rangeText(rangeId(this)); };
/* Where the range with the points [p] collapses to once what it holds is gone. */
function pointAfterRemoval(p) {
  if (holds(p[0], p[2])) return [p[0], p[1]];
  var ref = p[0], parent;
  while ((parent = K.parent(ref)) != null && !holds(parent, p[2])) ref = parent;
  return [parent, K.index(ref) + 1];
}
Range.prototype.deleteContents = function () {
  var id = rangeId(this), p = K.range(id), start = p[0], from = p[1], end = p[2], to = p[3];
  if (start === end && from === to) return;
  if (start === end && isCharacterData(start)) { K.replaceData(start, from, to - from, ''); return; }
  var gone = K.contained(id), at = pointAfterRemoval(p);
  if (isCharacterData(start)) K.replaceData(start, from, K.length(start) - from, '');
  for (var i = 0; i < gone.length; i++) K.remove(K.parent(gone[i]), gone[i]);
  if (isCharacterData(end)) K.replaceData(end, 0, to, '');
  K.setRange(id, false, at[0], at[1]);
  K.setRange(id, true, at[0], at[1]);
};
/* A copy of the character data node [id] with only its data from [from] to [to], in [fragment]. */
function copyData(fragment, id, from, to) {
  var copy = K.clone(id, false);
  K.setText(copy, StringSubstring(K.text(id), from, to));
  K.insert(fragment, copy, null);
}
/* Moves what the range [id] holds into a new fragment, or copies it with [copy], of 5.5, "extract" and "clone the contents". */
function rangeContents(id, copy, what) {
  var p = K.range(id), start = p[0], from = p[1], end = p[2], to = p[3];
  var fragment = madeBy(ownerDocId(start), K.createFragment()), out = fragment.__id;
  if (start === end && from === to) return fragment;
  if (start === end && isCharacterData(start)) {
    copyData(out, start, from, to);
    if (!copy) K.replaceData(start, from, to - from, '');
    return fragment;
  }
  var common = commonAncestor(start, end), first = null, last = null, i;
  if (!holds(start, end)) for (first = start; K.parent(first) !== common;) first = K.parent(first);
  if (!holds(end, start)) for (last = end; K.parent(last) !== common;) last = K.parent(last);
  var whole = listFilter(K.contained(id), function (n) { return K.parent(n) === common; });
  for (i = 0; i < whole.length; i++) {
    if (K.kind(whole[i]) === 10) throw new DOMException(what + ': The range holds a document type.', 'HierarchyRequestError');
  }
  var at = copy ? null : pointAfterRemoval(p);
  /* The part of the child [node] of the common ancestor between two places, in a shallow copy of it. */
  function part(node, a, aOffset, b, bOffset) {
    var shell = K.clone(node, false), inner = K.newRange(a, aOffset);
    K.insert(out, shell, null);
    K.setRange(inner, true, b, bOffset);
    try { K.insert(shell, rangeContents(inner, copy, what).__id, null); } finally { K.untrack([inner]); }
  }
  if (first !== null) {
    if (isCharacterData(first)) {
      var length = K.length(first);
      copyData(out, first, from, length);
      if (!copy) K.replaceData(first, from, length - from, '');
    } else part(first, start, from, first, K.length(first));
  }
  for (i = 0; i < whole.length; i++) check(K.insert(out, copy ? cloneNodeOf(whole[i], true) : whole[i], null), what);
  if (last !== null) {
    if (isCharacterData(last)) {
      copyData(out, last, 0, to);
      if (!copy) K.replaceData(last, 0, to, '');
    } else part(last, last, 0, end, to);
  }
  if (!copy) {
    K.setRange(id, false, at[0], at[1]);
    K.setRange(id, true, at[0], at[1]);
  }
  return fragment;
}
Range.prototype.extractContents = function () { return rangeContents(rangeId(this), false, rangeWhat('extractContents')); };
Range.prototype.cloneContents = function () {
  var fragment = rangeContents(rangeId(this), true, rangeWhat('cloneContents'));
  startParsedImages(fragment.__id);
  return fragment;
};
function insertIntoRange(id, node, what) {
  var p = K.range(id), start = p[0], offset = p[1], kind = K.kind(start);
  if (kind === 7 || kind === 8 || (isText(kind) && K.parent(start) == null) || start === node.__id) {
    throw new DOMException(what + ': The range starts in a node that cannot hold the new one.', 'HierarchyRequestError');
  }
  var ref = isText(kind) ? start : childIds(start)[offset], parent = ref == null ? start : K.parent(ref);
  if (ref === undefined) ref = null;
  check(K.insertError(parent, node.__id, ref), what);
  if (isText(kind)) ref = splitTextAt(start, offset);
  if (ref === node.__id) ref = siblingId(ref, 1, false);
  var old = K.parent(node.__id);
  if (old != null) removeNode(old, node, what);
  var at = (ref == null ? K.length(parent) : K.index(ref)) + (K.kind(node.__id) === 11 ? K.length(node.__id) : 1);
  insertNode(parent, node, wrap(ref), what);
  p = K.range(id);
  if (p[0] === p[2] && p[1] === p[3]) K.setRange(id, true, parent, at);
}
function isText(kind) { return kind === 3 || kind === 4; }
Range.prototype.insertNode = function (node) {
  var id = rangeId(this), what = rangeWhat('insertNode');
  needArgs(arguments, 1, what);
  if (!isNode(node)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  insertIntoRange(id, node, what);
};
Range.prototype.surroundContents = function (newParent) {
  var id = rangeId(this), what = rangeWhat('surroundContents'), p = K.range(id);
  needArgs(arguments, 1, what);
  if (!isNode(newParent)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  function partial(from, other) {
    for (var t = from; t != null && !holds(t, other); t = K.parent(t)) {
      if (!isText(K.kind(t))) throw new DOMException(what + ': The Range has partially selected a non-Text node.', 'InvalidStateError');
    }
  }
  partial(p[0], p[2]);
  partial(p[2], p[0]);
  var kind = K.kind(newParent.__id);
  if (kind === 9 || kind === 10 || kind === 11) throw new DOMException(what + ': The node provided cannot surround contents.', 'InvalidNodeTypeError');
  var fragment = rangeContents(id, false, what);
  if (K.child(newParent.__id, false, false) != null) K.replaceAll(newParent.__id, null);
  insertIntoRange(id, newParent, what);
  insertNode(newParent.__id, fragment, null, what);
  selectId(id, K.parent(newParent.__id), newParent.__id);
};
/* createContextualFragment, of DOM Parsing and Serialization: its scripts run once they are inserted. */
Range.prototype.createContextualFragment = function (string) {
  var what = rangeWhat('createContextualFragment'), start = rangePoints(this)[0], kind = K.kind(start);
  needArgs(arguments, 1, what);
  var html = domString(string), docId = ownerDocId(start), context = kind === 1 ? start : isCharacterData(start) ? K.parent(start) : null;
  if (context != null && K.kind(context) !== 1) context = null;
  if (context != null && isHtmlDocument(docId) && isHtml(context, 'html')) context = null;
  var made = K.parseFragment(context, html, !isHtmlDocument(docId));
  checkMarkup(made[1], what);
  noteNames();
  scriptsMade += K.scripts(made[0]).length;
  startParsedImages(made[0]);
  return madeBy(docId, made[0]);
};
/* The boxes that the range selects, in CSS pixels, of CSSOM View, 8: those of its elements, and the parts of the lines of its text. */
function rangeBoxes(r) { return listMap(K.rangeRects(rangeId(r)), function (b) { return newRect(DOMRect, b[0], b[1], b[2], b[3]); }); }
Range.prototype.getClientRects = function () { return makeList(DOMRectList.prototype, STATIC, fixedSource(rangeBoxes(this)), null); };
Range.prototype.getBoundingClientRect = function () {
  var boxes = K.rangeRects(rangeId(this)), left = Infinity, top = Infinity, right = -Infinity, bottom = -Infinity;
  for (var i = 0; i < boxes.length; i++) {
    var b = boxes[i];
    if (!b[2] && !b[3]) continue;
    left = MathMin(left, b[0]); top = MathMin(top, b[1]); right = MathMax(right, b[0] + b[2]); bottom = MathMax(bottom, b[1] + b[3]);
  }
  if (left <= right) return newRect(DOMRect, left, top, right - left, bottom - top);
  return boxes.length ? newRect(DOMRect, boxes[0][0], boxes[0][1], 0, 0) : newRect(DOMRect, 0, 0, 0, 0);
};
"""
