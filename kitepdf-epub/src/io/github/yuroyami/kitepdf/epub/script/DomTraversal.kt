package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] with `MutationObserver` (DOM Standard, 4.3), and with `NodeFilter`,
 * `NodeIterator` and `TreeWalker` (6) (#1262). The host keeps the records, and the reference of a node
 * iterator, as [TreeChanges] follows the changes of the tree.
 */
internal const val DOM_PRELUDE_TRAVERSAL: String = """/* ---- mutation observers, of the DOM Standard, 4.3 (#1262) ---- */
// This part gives a document methods, so its prototype is here before the part that fills it.
Document.prototype = ObjectCreate(Node.prototype);
var mutationStates = new WeakMap(), mutationObservers = new Map(), mutationObserverCount = 0, mutationsQueued = false;
function mutationState(o) {
  var s = o !== null && typeof o === 'object' ? WeakMapGet(mutationStates, o) : undefined;
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
/* After a change of the tree: a microtask hands out the records it made, if it made any. */
function treeChanged() {
  if (mutationsQueued || !K.waitingObservers().length) return;
  mutationsQueued = true;
  microtask(notifyObservers);
}
function notifyObservers() {
  mutationsQueued = false;
  var ids = K.waitingObservers();
  for (var i = 0; i < ids.length; i++) {
    var s = MapGet(mutationObservers, ids[i]), batch = K.takeRecords(ids[i], true);
    if (s === undefined || !batch[1]) { if (batch[1]) K.untrack([batch[0]]); continue; }
    var records = mutationRecords(batch);
    try { ReflectApply(s.callback, s.self, [records, s.self]); } catch (e) { report(e); }
  }
}
/* MutationRecord, which reads its attributes from the host's record on the first use, and makes its node lists when
   they are first read: a script that changes a tree 20,000 times has as many records, and reads few of them. The host
   holds the records of one batch, and their nodes, until the script let every one of them go. */
var MutationRecord = abstractInterface('MutationRecord'), mutationRecordStates = new WeakMap();
(function (names) {
  function member(name, at) {
    def(MutationRecord.prototype, name, function () {
      var s = this !== null && typeof this === 'object' ? WeakMapGet(mutationRecordStates, this) : undefined;
      if (s === undefined) throw new TypeError('Illegal invocation');
      var raw = s.raw;
      if (raw === null) raw = s.raw = K.record(s.batch.id, s.index);
      var v = raw[at];
      if (at === 2 || at === 3) return s[name] || (s[name] = v.length ? makeList(NodeList.prototype, STATIC, heldSource(v, s.batch)) : s.batch.none || (s.batch.none = staticNodes([])));
      return v == null ? null : at === 1 || at === 4 || at === 5 ? wrap(v) : v;
    });
  }
  for (var i = 0; i < names.length; i++) member(names[i], i);
})(['type', 'target', 'addedNodes', 'removedNodes', 'previousSibling', 'nextSibling', 'attributeName', 'attributeNamespace', 'oldValue']);
defineInterface(MutationRecord, 'MutationRecord');
/* The source of a list of [items] that keeps [batch], and so the nodes, for as long as the list lives. */
function heldSource(items, batch) { return function () { return batch ? items : null; }; }
function mutationRecords(taken) {
  var out = [], batch = { __proto__: null, id: taken[0], none: null };
  if (taken[1]) track(batch, batch.id);
  for (var i = 0; i < taken[1]; i++) {
    var o = ObjectCreate(MutationRecord.prototype);
    WeakMapSet(mutationRecordStates, o, { __proto__: null, batch: batch, index: i, raw: null });
    ArrayPush(out, o);
  }
  return out;
}
function MutationObserver(callback) {
  needNew(this, MutationObserver, 'MutationObserver', function (o) { return WeakMapHas(mutationStates, o); });
  needArgs(arguments, 1, "Failed to construct 'MutationObserver'");
  if (typeof callback !== 'function') throw new TypeError("Failed to construct 'MutationObserver': parameter 1 is not of type 'Function'.");
  WeakMapSet(mutationStates, this, { __proto__: null, id: ++mutationObserverCount, self: this, callback: callback });
}
defineInterface(MutationObserver, 'MutationObserver', null, 1);
MutationObserver.prototype.observe = function (target, options) {
  var s = mutationState(this), what = "Failed to execute 'observe' on 'MutationObserver'";
  needArgs(arguments, 1, what);
  if (!isNode(target)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  if (options === undefined || options === null) options = { __proto__: null };
  if (typeof options !== 'object' && typeof options !== 'function') throw new TypeError(what + ": The provided value is not of type 'MutationObserverInit'.");
  var filter = options.attributeFilter;
  if (filter !== undefined) filter = idlSequence(filter, domString, what);
  var oldAttributes = options.attributeOldValue, attributes = options.attributes, oldData = options.characterDataOldValue,
    data = options.characterData, childList = !!options.childList, subtree = !!options.subtree;
  if (attributes === undefined) attributes = oldAttributes !== undefined || filter !== undefined;
  if (data === undefined) data = oldData !== undefined;
  if (!childList && !attributes && !data) {
    throw new TypeError(what + ": The options object must set at least one of 'attributes', 'characterData', or 'childList' to true.");
  }
  if (oldAttributes && !attributes) throw new TypeError(what + ": The options object may only set 'attributeOldValue' to true when 'attributes' is true or not present.");
  if (filter !== undefined && !attributes) throw new TypeError(what + ": The options object may only set 'attributeFilter' when 'attributes' is true or not present.");
  if (oldData && !data) throw new TypeError(what + ": The options object may only set 'characterDataOldValue' to true when 'characterData' is true or not present.");
  MapSet(mutationObservers, s.id, s);
  K.observe(s.id, target.__id, childList, !!attributes, !!data, subtree, !!oldAttributes, !!oldData, filter === undefined ? null : filter);
};
MutationObserver.prototype.disconnect = function () {
  var s = mutationState(this);
  K.disconnect(s.id);
  MapDelete(mutationObservers, s.id);
};
MutationObserver.prototype.takeRecords = function () { return mutationRecords(K.takeRecords(mutationState(this).id, false)); };

/* ---- traversal, of the DOM Standard, 6 (#1262) ---- */
var NodeFilter = function () { illegal('NodeFilter'); };
constants(NodeFilter, ['FILTER_ACCEPT', 'FILTER_REJECT', 'FILTER_SKIP'], 1);
constants(NodeFilter, ['SHOW_ALL'], 4294967295);
(function (names) {
  for (var i = 0; i < names.length; i++) constants(NodeFilter, [names[i]], MathPow(2, i));
})(['SHOW_ELEMENT', 'SHOW_ATTRIBUTE', 'SHOW_TEXT', 'SHOW_CDATA_SECTION', 'SHOW_ENTITY_REFERENCE', 'SHOW_ENTITY',
  'SHOW_PROCESSING_INSTRUCTION', 'SHOW_COMMENT', 'SHOW_DOCUMENT', 'SHOW_DOCUMENT_TYPE', 'SHOW_DOCUMENT_FRAGMENT', 'SHOW_NOTATION']);
defineInterface(NodeFilter, 'NodeFilter');
var ACCEPT = 1, REJECT = 2, SKIP = 3;
/* The state that createNodeIterator and createTreeWalker share: the root, what to show and the filter. */
function traversalState(args, what) {
  needArgs(args, 1, what);
  if (!isNode(args[0])) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  var filter = args[2] === undefined ? null : args[2];
  if (filter !== null && typeof filter !== 'object' && typeof filter !== 'function') throw new TypeError(what + ": parameter 3 is not of type 'NodeFilter'.");
  return { __proto__: null, root: args[0], show: args[1] === undefined ? 4294967295 : unsignedLong(args[1]), filter: filter, active: false };
}
/* What the filter of [s] says to the node [id], of 6, "filter". */
function filterNode(s, id) {
  if (s.active) throw new DOMException('The filter of the traversal is running already.', 'InvalidStateError');
  if (!(s.show & (1 << (K.kind(id) - 1)))) return SKIP;
  var f = s.filter, r;
  if (f === null) return ACCEPT;
  s.active = true;
  try {
    if (typeof f === 'function') r = ReflectApply(f, undefined, [wrap(id)]);
    else {
      var accept = f.acceptNode;
      if (typeof accept !== 'function') throw new TypeError("NodeFilter object is not callable and has no 'acceptNode' method.");
      r = ReflectApply(accept, f, [wrap(id)]);
    }
    return unsignedLong(r) % 65536;
  } finally { s.active = false; }
}
/* What the host still follows for a script's object, let go once the engine collected the object. */
var goneTrackers = [];
var trackers = FinalizationRegistryCtor ? new FinalizationRegistryCtor(function (id) { ArrayPush(goneTrackers, id); }) : null;
/* Tells the host of the objects that went, at the start of each task and before another is made. */
function dropTrackers() { if (goneTrackers.length) { var gone = goneTrackers; goneTrackers = []; K.untrack(gone); } }
function track(o, id) {
  dropTrackers();
  if (trackers !== null) RegistryRegister(trackers, o, id);
}
var nodeIterators = new WeakMap(), NodeIterator = abstractInterface('NodeIterator');
function iteratorState(o) {
  var s = o !== null && typeof o === 'object' ? WeakMapGet(nodeIterators, o) : undefined;
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
function traverse(s, forward) {
  var at = K.walk(s.id), node = at[0], before = at[1], rootNode = s.root.__id;
  for (;;) {
    if (forward ? !before : before) {
      node = forward ? K.following(node, rootNode, false) : K.preceding(node, rootNode);
      if (node == null) return null;
    } else before = !forward;
    if (filterNode(s, node) === ACCEPT) break;
  }
  K.setWalk(s.id, node, before);
  return wrap(node);
}
def(NodeIterator.prototype, 'root', function () { return iteratorState(this).root; });
def(NodeIterator.prototype, 'referenceNode', function () { return wrap(K.walk(iteratorState(this).id)[0]); });
def(NodeIterator.prototype, 'pointerBeforeReferenceNode', function () { return K.walk(iteratorState(this).id)[1]; });
def(NodeIterator.prototype, 'whatToShow', function () { return iteratorState(this).show; });
def(NodeIterator.prototype, 'filter', function () { return iteratorState(this).filter; });
NodeIterator.prototype.nextNode = function () { return traverse(iteratorState(this), true); };
NodeIterator.prototype.previousNode = function () { return traverse(iteratorState(this), false); };
NodeIterator.prototype.detach = function () { iteratorState(this); };
defineInterface(NodeIterator, 'NodeIterator');
Document.prototype.createNodeIterator = function (root, whatToShow, filter) {
  idOf(this);
  var s = traversalState(arguments, "Failed to execute 'createNodeIterator' on 'Document'"), o = ObjectCreate(NodeIterator.prototype);
  s.id = K.newWalk(s.root.__id);
  WeakMapSet(nodeIterators, o, s);
  track(o, s.id);
  return o;
};
var treeWalkers = new WeakMap(), TreeWalker = abstractInterface('TreeWalker');
function walkerState(o) {
  var s = o !== null && typeof o === 'object' ? WeakMapGet(treeWalkers, o) : undefined;
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
def(TreeWalker.prototype, 'root', function () { return walkerState(this).root; });
def(TreeWalker.prototype, 'whatToShow', function () { return walkerState(this).show; });
def(TreeWalker.prototype, 'filter', function () { return walkerState(this).filter; });
def(TreeWalker.prototype, 'currentNode', function () { return walkerState(this).current; }, function (v) {
  var s = walkerState(this);
  if (!isNode(v)) throw new TypeError("Failed to set the 'currentNode' property on 'TreeWalker': Failed to convert value to 'Node'.");
  s.current = v;
});
/* The walker is at the node [id] now. */
function walkTo(s, id) { s.current = wrap(id); return s.current; }
/* The first child of the walker's node that it shows, or the last, with those of a skipped node in its place. */
function walkChildren(s, last) {
  var current = s.current.__id, rootNode = s.root.__id, node = K.child(current, last, false);
  while (node != null) {
    var r = filterNode(s, node);
    if (r === ACCEPT) return walkTo(s, node);
    if (r === SKIP) {
      var child = K.child(node, last, false);
      if (child != null) { node = child; continue; }
    }
    while (node != null) {
      var sibling = siblingId(node, last ? -1 : 1, false);
      if (sibling != null) { node = sibling; break; }
      var parent = K.parent(node);
      if (parent == null || parent === rootNode || parent === current) return null;
      node = parent;
    }
  }
  return null;
}
function walkSiblings(s, step) {
  var node = s.current.__id, rootNode = s.root.__id;
  if (node === rootNode) return null;
  for (;;) {
    var sibling = siblingId(node, step, false);
    while (sibling != null) {
      node = sibling;
      var r = filterNode(s, node);
      if (r === ACCEPT) return walkTo(s, node);
      sibling = K.child(node, step < 0, false);
      if (r === REJECT || sibling == null) sibling = siblingId(node, step, false);
    }
    node = K.parent(node);
    if (node == null || node === rootNode || filterNode(s, node) === ACCEPT) return null;
  }
}
TreeWalker.prototype.parentNode = function () {
  var s = walkerState(this), node = s.current.__id, rootNode = s.root.__id;
  while (node != null && node !== rootNode) {
    node = K.parent(node);
    if (node != null && filterNode(s, node) === ACCEPT) return walkTo(s, node);
  }
  return null;
};
TreeWalker.prototype.firstChild = function () { return walkChildren(walkerState(this), false); };
TreeWalker.prototype.lastChild = function () { return walkChildren(walkerState(this), true); };
TreeWalker.prototype.previousSibling = function () { return walkSiblings(walkerState(this), -1); };
TreeWalker.prototype.nextSibling = function () { return walkSiblings(walkerState(this), 1); };
TreeWalker.prototype.previousNode = function () {
  var s = walkerState(this), node = s.current.__id, rootNode = s.root.__id;
  while (node !== rootNode) {
    var sibling = siblingId(node, -1, false);
    while (sibling != null) {
      node = sibling;
      var r = filterNode(s, node), child;
      while (r !== REJECT && (child = K.child(node, true, false)) != null) { node = child; r = filterNode(s, node); }
      if (r === ACCEPT) return walkTo(s, node);
      sibling = siblingId(node, -1, false);
    }
    if (node === rootNode) return null;
    var parent = K.parent(node);
    if (parent == null) return null;
    node = parent;
    if (filterNode(s, node) === ACCEPT) return walkTo(s, node);
  }
  return null;
};
TreeWalker.prototype.nextNode = function () {
  var s = walkerState(this), node = s.current.__id, rootNode = s.root.__id, r = ACCEPT;
  for (;;) {
    var child;
    while (r !== REJECT && (child = K.child(node, false, false)) != null) {
      node = child;
      r = filterNode(s, node);
      if (r === ACCEPT) return walkTo(s, node);
    }
    node = K.following(node, rootNode, true);
    if (node == null) return null;
    r = filterNode(s, node);
    if (r === ACCEPT) return walkTo(s, node);
  }
};
defineInterface(TreeWalker, 'TreeWalker');
Document.prototype.createTreeWalker = function (root, whatToShow, filter) {
  idOf(this);
  var s = traversalState(arguments, "Failed to execute 'createTreeWalker' on 'Document'"), o = ObjectCreate(TreeWalker.prototype);
  s.current = s.root;
  WeakMapSet(treeWalkers, o, s);
  return o;
};
"""
