package io.github.yuroyami.kitepdf.epub.script

/**
 * The DOM a chapter's scripts see (#41), written in JavaScript over the host functions that
 * [io.github.yuroyami.kitepdf.epub.EpubScriptSession] defines under `__kite`: each node is a
 * number there, and an object here. It runs before the chapter's own scripts, in the global
 * scope that is their `window`.
 *
 * Written in the JavaScript every engine of the library runs: functions, prototypes and
 * generators, no `class`, no `async`. The source is kept in parts joined at run time, since a
 * JVM class file holds no string constant over 64 KB.
 */
internal val DOM_PRELUDE: String = buildString {
    append(DOM_PRELUDE_HEAD)
    append(DOM_PRELUDE_HEAD_EVENTS)
    append(DOM_PRELUDE_NODES)
    append(DOM_PRELUDE_COLLECTIONS)
    append(DOM_PRELUDE_URL)
    append(DOM_PRELUDE_ENCODING)
    append(DOM_PRELUDE_FILE)
    append(DOM_PRELUDE_ABORT)
    append(DOM_PRELUDE_MESSAGING)
    append(DOM_PRELUDE_STREAMS)
    append(DOM_PRELUDE_STREAMS_WRITABLE)
    append(DOM_PRELUDE_STREAMS_TRANSFER)
    append(DOM_PRELUDE_WINDOWS)
    append(DOM_PRELUDE_GEOMETRY)
    append(DOM_PRELUDE_REFLECTION)
    append(DOM_PRELUDE_ELEMENTS)
    append(DOM_PRELUDE_SCRIPTS)
    append(DOM_PRELUDE_MODULES)
    append(DOM_PRELUDE_ERRORS)
    append(DOM_PRELUDE_REJECTIONS)
    append(DOM_PRELUDE_NAMED)
    append(DOM_PRELUDE_TRAVERSAL)
    append(DOM_PRELUDE_RANGE)
    append(DOM_PRELUDE_FORMS)
    append(DOM_PRELUDE_SVG)
    append(DOM_PRELUDE_MOTION)
    append(DOM_PRELUDE_CANVAS)
    append(DOM_PRELUDE_TAIL)
}

/**
 * The first part of [DOM_PRELUDE]: the built-ins it takes, its helpers, the interface objects of Web IDL, events and event handlers.
 */
private const val DOM_PRELUDE_HEAD: String = """(function (global) {
/* ---- the built-ins the DOM calls (#540) ----
   A browser's DOM is native code, so a page that patches a built-in changes its own code and not
   the DOM. This DOM is JavaScript in the book's realm, so it takes the built-ins it calls here,
   before any script of the book runs, and calls a method uncurried: ArrayPush(list, x) where a
   script writes list.push(x). The global constructors are shadowed by the values they have now.
   A regular expression keeps its own exec and flags, so the methods that run it find no patch;
   the steps of a generator run through GeneratorNext, not yield*; and an object whose missing
   keys matter, a descriptor, a proxy's handler or a table, has no prototype. The methods that
   build an array through its constructor's species, as slice, filter, map, splice and concat
   do, are not called at all. Below this part the DOM calls a method only of the host's table K,
   and DomPreludeSourceTest reads the source to keep it so. What the engine calls by itself stays
   open to a book: KiteJS takes the prototype of a literal from the global binding of its
   constructor (kitejs#77) and reads a string `this` back through String.prototype.toString
   (kitejs#78). */
var String = global.String, Number = global.Number, Error = global.Error, TypeError = global.TypeError,
  RangeError = global.RangeError, Map = global.Map, WeakMap = global.WeakMap, Proxy = global.Proxy,
  Uint8Array = global.Uint8Array, Promise = global.Promise, Function = global.Function,
  parseInt = global.parseInt, isNaN = global.isNaN, isFinite = global.isFinite;
var uncurry = Function.prototype.bind.bind(Function.prototype.call);
function getter(proto, name) { var d = Object.getOwnPropertyDescriptor(proto, name); return d && d.get ? uncurry(d.get) : null; }
var ReflectApply = Reflect.apply, ReflectOwnKeys = Reflect.ownKeys, ReflectSet = Reflect.set,
  ReflectHas = Reflect.has, ReflectDefineProperty = Reflect.defineProperty, ReflectDeleteProperty = Reflect.deleteProperty;
var ObjectCreate = Object.create, ObjectDefineProperty = Object.defineProperty, ObjectFreeze = Object.freeze,
  ObjectGetOwnPropertyDescriptor = Object.getOwnPropertyDescriptor, ObjectGetPrototypeOf = Object.getPrototypeOf,
  ObjectKeys = Object.keys, ObjectSetPrototypeOf = Object.setPrototypeOf, ObjectHasOwn = uncurry(Object.prototype.hasOwnProperty);
var MathCeil = Math.ceil, MathFloor = Math.floor, MathMax = Math.max, MathMin = Math.min, MathRound = Math.round, MathPow = Math.pow;
var MathSin = Math.sin, MathCos = Math.cos, MathTan = Math.tan, MathAtan2 = Math.atan2, MathSqrt = Math.sqrt, MathPI = Math.PI;
var ArrayIndexOf = uncurry(Array.prototype.indexOf), ArrayJoin = uncurry(Array.prototype.join),
  ArrayPush = uncurry(Array.prototype.push), ArrayPop = uncurry(Array.prototype.pop), ArrayShift = uncurry(Array.prototype.shift), ArraySort = uncurry(Array.prototype.sort);
/* The iteration methods of Array.prototype, which Web IDL makes the methods of an iterable list such as a NodeList. */
var ArrayValues = Array.prototype[Symbol.iterator], ArrayEntries = Array.prototype.entries, ArrayKeys = Array.prototype.keys,
  ArrayForEach = Array.prototype.forEach;
var StringCharAt = uncurry(String.prototype.charAt), StringCharCodeAt = uncurry(String.prototype.charCodeAt),
  StringFromCharCode = String.fromCharCode, StringIndexOf = uncurry(String.prototype.indexOf),
  StringSubstring = uncurry(String.prototype.substring), StringToLowerCase = uncurry(String.prototype.toLowerCase),
  StringToUpperCase = uncurry(String.prototype.toUpperCase), StringTrim = uncurry(String.prototype.trim);
var RegExpExec = RegExp.prototype.exec, RegExpReplace = uncurry(RegExp.prototype[Symbol.replace]),
  RegExpTest = uncurry(RegExp.prototype.test), RegExpCtor = RegExp;
var MapGet = uncurry(Map.prototype.get), MapHas = uncurry(Map.prototype.has), MapSet = uncurry(Map.prototype.set);
var WeakMapGet = uncurry(WeakMap.prototype.get), WeakMapHas = uncurry(WeakMap.prototype.has), WeakMapSet = uncurry(WeakMap.prototype.set),
  WeakMapDelete = uncurry(WeakMap.prototype["delete"]);
var TypedArrayPrototype = Object.getPrototypeOf(Uint8Array.prototype);
var TypedArrayBuffer = getter(TypedArrayPrototype, 'buffer'), TypedArrayByteLength = getter(TypedArrayPrototype, 'byteLength'),
  TypedArrayByteOffset = getter(TypedArrayPrototype, 'byteOffset'), TypedArrayLength = getter(TypedArrayPrototype, 'length'),
  TypedArrayTag = getter(TypedArrayPrototype, Symbol.toStringTag), TypedArraySet = uncurry(TypedArrayPrototype.set);
var DataViewBuffer = getter(DataView.prototype, 'buffer'), DataViewByteLength = getter(DataView.prototype, 'byteLength'),
  DataViewByteOffset = getter(DataView.prototype, 'byteOffset');
var ArrayBufferByteLength = getter(ArrayBuffer.prototype, 'byteLength'), ArrayBufferIsView = ArrayBuffer.isView,
  SharedArrayBufferByteLength = typeof SharedArrayBuffer === 'function' ? getter(SharedArrayBuffer.prototype, 'byteLength') : null;
var GeneratorNext = uncurry(Object.getPrototypeOf(Object.getPrototypeOf((function* () {})())).next);
var IteratorPrototype = Object.getPrototypeOf(Object.getPrototypeOf([][Symbol.iterator]()));
var FunctionHasInstance = uncurry(Function.prototype[Symbol.hasInstance]);
var JSONStringify = JSON.stringify, JSONParse = JSON.parse, DateNow = Date.now, MapDelete = uncurry(Map.prototype['delete']);
var SymbolHasInstance = Symbol.hasInstance, SymbolIsConcatSpreadable = Symbol.isConcatSpreadable,
  BigIntCtor = typeof BigInt === 'function' ? BigInt : null;
var ErrorCaptureStackTrace = typeof Error.captureStackTrace === 'function' ? Error.captureStackTrace : null;
var SymbolIterator = Symbol.iterator, SymbolToStringTag = typeof Symbol.toStringTag === 'symbol' ? Symbol.toStringTag : null,
  SymbolUnscopables = typeof Symbol.unscopables === 'symbol' ? Symbol.unscopables : null;
/* What structured cloning reads of a value and makes of it (#534). */
var ObjectCtor = Object, ArrayIsArray = Array.isArray, ObjectToString = uncurry(Object.prototype.toString),
  BooleanValueOf = uncurry(Boolean.prototype.valueOf), NumberValueOf = uncurry(Number.prototype.valueOf),
  StringValueOf = uncurry(String.prototype.valueOf), SymbolValueOf = uncurry(Symbol.prototype.valueOf),
  SymbolToString = uncurry(Symbol.prototype.toString), FunctionToString = uncurry(Function.prototype.toString),
  BigIntValueOf = typeof BigInt === 'function' ? uncurry(BigInt.prototype.valueOf) : null,
  DateCtor = Date, DateGetTime = uncurry(Date.prototype.getTime), RegExpCtor = RegExp, RegExpPrototype = RegExp.prototype,
  RegExpSource = getter(RegExp.prototype, 'source'), SetCtor = Set, SetAdd = uncurry(Set.prototype.add),
  SetSize = getter(Set.prototype, 'size'), SetValues = uncurry(Set.prototype.values), MapSize = getter(Map.prototype, 'size'),
  MapEntries = uncurry(Map.prototype.entries), MapIteratorNext = uncurry(Object.getPrototypeOf(new Map().entries()).next),
  SetIteratorNext = uncurry(Object.getPrototypeOf(new Set().values()).next),
  ArrayBufferCtor = ArrayBuffer, ArrayBufferResizable = getter(ArrayBuffer.prototype, 'resizable'),
  ArrayBufferMaxByteLength = getter(ArrayBuffer.prototype, 'maxByteLength'), ArrayBufferDetached = getter(ArrayBuffer.prototype, 'detached'),
  ArrayBufferTransfer = typeof ArrayBuffer.prototype.transfer === 'function' ? uncurry(ArrayBuffer.prototype.transfer) : null,
  DataViewCtor = DataView, WeakSetHas = typeof WeakSet === 'function' ? uncurry(WeakSet.prototype.has) : null,
  WeakRefDeref = typeof WeakRef === 'function' ? uncurry(WeakRef.prototype.deref) : null,
  WeakRefCtor = typeof WeakRef === 'function' ? WeakRef : null,
  RegistryUnregister = typeof FinalizationRegistry === 'function' ? uncurry(FinalizationRegistry.prototype.unregister) : null,
  RegistryRegister = typeof FinalizationRegistry === 'function' ? uncurry(FinalizationRegistry.prototype.register) : null,
  FinalizationRegistryCtor = typeof FinalizationRegistry === 'function' ? FinalizationRegistry : null,
  ErrorIsError = typeof Error.isError === 'function' ? Error.isError : null;
/* The flags of a regular expression, each by the getter that checks it is one. */
var REGEXP_FLAGS = (function (names) {
  var out = [];
  for (var i = 0; i < names.length; i += 2) { var g = getter(RegExp.prototype, names[i]); if (g) out.push([g, names[i + 1]]); }
  return out;
})(['hasIndices', 'd', 'global', 'g', 'ignoreCase', 'i', 'multiline', 'm', 'dotAll', 's', 'unicode', 'u', 'unicodeSets', 'v', 'sticky', 'y']);
var TYPED_ARRAYS = (function (names) {
  var out = Object.create(null);
  for (var i = 0; i < names.length; i++) if (typeof global[names[i]] === 'function') out[names[i]] = global[names[i]];
  return out;
})(['Int8Array', 'Uint8Array', 'Uint8ClampedArray', 'Int16Array', 'Uint16Array', 'Int32Array', 'Uint32Array', 'Float16Array',
  'Float32Array', 'Float64Array', 'BigInt64Array', 'BigUint64Array']);
var ERROR_TYPES = { __proto__: null, Error: Error, EvalError: EvalError, RangeError: RangeError, ReferenceError: ReferenceError,
  SyntaxError: SyntaxError, TypeError: TypeError, URIError: URIError };
/* What the streams call of a promise, and the prototype their async iterator inherits (#536). An
   engine without async generators gets a prototype whose Symbol.asyncIterator answers this. */
var PromiseThen = uncurry(Promise.prototype.then), PromiseResolve = Promise.resolve, PromiseWithResolvers = Promise.withResolvers,
  SymbolAsyncIterator = typeof Symbol.asyncIterator === 'symbol' ? Symbol.asyncIterator : null;
var AsyncIteratorPrototype = (function () {
  try { return Object.getPrototypeOf(Object.getPrototypeOf(new Function('return async function* () {}')().prototype)); } catch (e) {}
  var proto = {};
  if (SymbolAsyncIterator) Object.defineProperty(proto, SymbolAsyncIterator, { __proto__: null, value: function () { return this; }, writable: true, configurable: true });
  return proto;
})();
/* Whether [v] is an instance of [ctor] by its prototype chain, whatever Symbol.hasInstance of ctor says. */
function isA(v, ctor) { return FunctionHasInstance(ctor, v); }
/* A regular expression that runs on the built-ins taken above, whatever a script does to RegExp.prototype. */
function hardened(re) {
  ObjectDefineProperty(re, 'exec', { __proto__: null, value: RegExpExec });
  ObjectDefineProperty(re, 'flags', { __proto__: null, value: re.flags });
  return re;
}
/* The regular expressions of the DOM. */
var RE_UPPER = hardened(/[A-Z]/g), RE_ASCII_UPPER = hardened(/[A-Z]/), RE_VENDOR = hardened(/^(webkit|moz|ms|o)-/), RE_VENDOR_ANY = hardened(/^-(webkit|moz|ms|o|epub)-/),
  RE_BARE_FRACTION = hardened(/(^|[\s,(\/+*-])\.(\d)/g), RE_DASHED = hardened(/-([a-z])/g), RE_ERROR_CODE = hardened(/(\w+) (\d+)/g),
  RE_SPACE = hardened(/\s/), RE_DIGITS = hardened(/^\d+$/),
  RE_PREFIX = hardened(/^.*:/), RE_WHITESPACE_RUN = hardened(/\s+/g), RE_QUOTE = hardened(/"/g), RE_EPUB_SCHEME = hardened(/^epub:\/\//),
  // A place in an error's stack: "at f (file:line:column)" or "at file:line:column".
  RE_FRAME = hardened(/(?:\(|\bat )([^()\n]*):(\d+):(\d+)\)?$/),
  // An import() of a script, or text that looks like one.
  RE_IMPORT = hardened(/\bimport\s*\(/),
  RE_FRAGMENT = hardened(/#.*/), RE_CRLF = hardened(/\r\n?/g), RE_PRINTABLE = hardened(/^[\x20-\x7E]*$/), RE_CAPITAL = hardened(/^[A-Z]/),
  RE_TYPE_NAME = hardened(/^[A-Za-z][A-Za-z0-9-]*$/), RE_ATTRIBUTE_NAME = hardened(/^[^\0\t\n\f\r \/>=]+$/),
  RE_CUSTOM_ELEMENT = hardened(/^[a-z](?:[-.0-9_a-z\u00B7\u00C0-\u00D6\u00D8-\u00F6\u00F8-\u037D\u037F-\u1FFF\u200C\u200D\u203F\u2040\u2070-\u218F\u2C00-\u2FEF\u3001-\uD7FF\uF900-\uFDCF\uFDF0-\uFFFD]|[\uD800-\uDB7F][\uDC00-\uDFFF])*$/),
  RE_ELEMENT_NAME = hardened(/^(?:[A-Za-z][^\0\t\n\f\r />]*|[:_\u0080-\uFFFF][-.0-9:A-Z_a-z\u0080-\uFFFF]*)$/),
  RE_XML_NAME = hardened(/^(?:[:A-Z_a-z\u00C0-\u00D6\u00D8-\u00F6\u00F8-\u02FF\u0370-\u037D\u037F-\u1FFF\u200C\u200D\u2070-\u218F\u2C00-\u2FEF\u3001-\uD7FF\uF900-\uFDCF\uFDF0-\uFFFD]|[\uD800-\uDB7F][\uDC00-\uDFFF])(?:[-.0-9:A-Z_a-z\u00B7\u00C0-\u00D6\u00D8-\u00F6\u00F8-\u037D\u037F-\u1FFF\u200C\u200D\u203F\u2040\u2070-\u218F\u2C00-\u2FEF\u3001-\uD7FF\uF900-\uFDCF\uFDF0-\uFFFD]|[\uD800-\uDB7F][\uDC00-\uDFFF])*$/),
  RE_DOCTYPE_NAME = hardened(/^[^\0\t\n\f\r >]*$/);
/* The host's functions, in a table of the DOM's own, and the global that held them gone, so a
   script neither replaces nor calls one. Those that change the tree tell the mutation observers. */
var K = (function (host) {
  var table = ObjectCreate(null), names = ReflectOwnKeys(host);
  function changing(f) {
    return function () {
      var r = ReflectApply(f, undefined, arguments);
      if (mutationObserverCount) treeChanged();
      return r;
    };
  }
  for (var i = 0; i < names.length; i++) table[names[i]] = host[names[i]];
  var changes = ['insert', 'replace', 'replaceAll', 'remove', 'setText', 'replaceData', 'splitText', 'normalize', 'setHtml', 'insertHtml', 'write',
    'setAttr', 'setAttrNS', 'removeAttr', 'removeAttrNS'];
  // What a script writes outside its engine has a limit for the whole book, and a call past it writes nothing.
  function limited(f, name) {
    return function () {
      var r = ReflectApply(f, undefined, arguments);
      if (r === '\u0000quota') throw new QuotaExceededError("The scripts of the book hold more memory outside their engine than the app allows.");
      return r;
    };
  }
  for (var c = 0; c < changes.length; c++) table[changes[c]] = changing(host[changes[c]]);
  var writes = host.writes();
  for (var w = 0; w < writes.length; w++) table[writes[w]] = limited(table[writes[w]]);
  return ObjectFreeze(table);
})(global.__kite);
delete global.__kite;
/* ---- end of the built-ins ---- */

/* The parts of a list, from [from] on, in a new array, which no species constructor makes. */
function listSlice(list, from) {
  var out = [];
  for (var i = from || 0; i < list.length; i++) ArrayPush(out, list[i]);
  return out;
}
function listFilter(list, keep) {
  var out = [];
  for (var i = 0; i < list.length; i++) if (keep(list[i], i)) ArrayPush(out, list[i]);
  return out;
}
function listMap(list, f) {
  var out = [];
  for (var i = 0; i < list.length; i++) ArrayPush(out, f(list[i], i));
  return out;
}
function listRemoveAt(list, at) {
  for (var i = at + 1; i < list.length; i++) list[i - 1] = list[i];
  list.length--;
}
/* The parts of a string between the occurrences of [separator]. */
function splitOn(s, separator) {
  var out = [], from = 0;
  for (var at = StringIndexOf(s, separator); at >= 0; at = StringIndexOf(s, separator, from)) {
    ArrayPush(out, StringSubstring(s, from, at));
    from = at + separator.length;
  }
  ArrayPush(out, StringSubstring(s, from));
  return out;
}
/* The tokens of a string split on ASCII whitespace, as the DOM's ordered set parser splits them. */
function asciiTokens(s) {
  var out = [], start = -1;
  for (var i = 0; i <= s.length; i++) {
    var c = i < s.length ? StringCharCodeAt(s, i) : 32;
    var space = c === 32 || c === 9 || c === 10 || c === 12 || c === 13;
    if (space && start >= 0) { ArrayPush(out, StringSubstring(s, start, i)); start = -1; }
    else if (!space && start < 0) start = i;
  }
  return out;
}

var wrappers = new Map();
/* A node's wrapper lives while the document holds the node or the script holds a wrapper of its tree,
   as in a browser (#885). Every wrapper starts in [wrappers]. A sweep, run once as many wrappers
   were made as were alive after the last one, asks the host which wrapped nodes are outside every
   document and in which tree. Their wrappers move to [weakWrappers] and each tree's share one group,
   which each of them holds and which holds them all, so one held wrapper keeps the whole tree's,
   with their expandos and listeners. When the script holds none of them, the group goes and the
   registry queues its ids for [releaseNodes]. An insertion makes the parent's and the child's
   wrappers strong again at once, since the document may now hold them. */
var weakWrappers = new Map();
// Each group's held value is a record of its ids, which a later sweep marks dead when it regroups them.
// No unregister token: an engine may hold a token strongly, and the group must be free to go.
// The ids of the groups that went wait in [goneIds] and reach the host in batches: one host call each would
// cost the engine a handle each.
var goneIds = [];
var nodeGroups = WeakRefCtor && FinalizationRegistryCtor ? new FinalizationRegistryCtor(function (held) {
  if (held.dead) return;
  for (var i = 0; i < held.ids.length; i++) ArrayPush(goneIds, held.ids[i]);
  if (goneIds.length >= 1024) releaseNodes();
}) : null;
var wrappedSinceSweep = 0, sweepAfter = 1024;
function lookup(id) {
  var w = MapGet(wrappers, id);
  if (w !== undefined) return w;
  var r = MapGet(weakWrappers, id);
  if (r === undefined) return undefined;
  w = WeakRefDeref(r);
  if (w === undefined) MapDelete(weakWrappers, id);
  return w;
}
function groupHolder(w) { return WeakMapGet(formTargets, w) || w; }
/* [w] now belongs to [group], or to none, with [held] the record the registry hands back when it goes.
   A tree of one node needs no group: the wrapper itself is watched, so it goes as soon as the script
   drops it, with no cycle for the engine to find. */
function joinGroup(w, group, held) {
  var holder = groupHolder(w), old = holder.__nodeHeld;
  if (old && old !== held) old.dead = true;
  hidden(holder, '__nodeHeld', held);
  hidden(holder, '__nodeGroup', group);
}
function strengthen(w) {
  if (w === undefined || w === null || nodeGroups === null) return;
  var id = w.__id;
  if (MapGet(wrappers, id) === w) return;
  MapSet(wrappers, id, w);
  MapDelete(weakWrappers, id);
}
function sweepNodes() {
  wrappedSinceSweep = 0;
  if (goneIds.length > 0) releaseNodes();
  var ids = [], ws = [], it, step;
  it = MapEntries(wrappers);
  while (!(step = MapIteratorNext(it)).done) { ArrayPush(ids, step.value[0]); ArrayPush(ws, step.value[1]); }
  it = MapEntries(weakWrappers);
  while (!(step = MapIteratorNext(it)).done) {
    var held = WeakRefDeref(step.value[1]);
    if (held !== undefined && MapGet(wrappers, step.value[0]) === undefined) { ArrayPush(ids, step.value[0]); ArrayPush(ws, held); }
  }
  var trees = K.sweep(ids), groups = [];
  for (var i = 0; i < ids.length; i++) {
    var id = ids[i], w = ws[i], t = trees[i];
    if (t < 0) {
      joinGroup(w, null, null);
      MapSet(wrappers, id, w);
      MapDelete(weakWrappers, id);
      continue;
    }
    var group = groups[t];
    if (group === undefined) { group = { __proto__: null, wrappers: [], held: { __proto__: null, ids: [], dead: false } }; groups[t] = group; }
    ArrayPush(group.wrappers, w);
    ArrayPush(group.held.ids, id);
    MapDelete(wrappers, id);
    MapSet(weakWrappers, id, new WeakRefCtor(w));
  }
  for (var g = 0; g < groups.length; g++) {
    var made = groups[g];
    if (made === undefined) continue;
    if (made.wrappers.length === 1) {
      joinGroup(made.wrappers[0], null, made.held);
      RegistryRegister(nodeGroups, made.wrappers[0], made.held);
    } else {
      for (var k = 0; k < made.wrappers.length; k++) joinGroup(made.wrappers[k], made, made.held);
      RegistryRegister(nodeGroups, made, made.held);
    }
  }
  ids = null; ws = null; groups = null;
  // The weak ones wait for the engine and are not counted, or one slow collection would space the sweeps out.
  sweepAfter = MathMax(1024, MapSize(wrappers));
}
/* The script holds no wrapper of the nodes in [goneIds] any more. The host forgets a tree of them once
   no wrapper of any node in it is alive, since a live one could still reach the rest. */
function releaseNodes() {
  var ids = goneIds;
  goneIds = [];
  var trees = K.trees(ids), purge = [];
  for (var t = 0; t < trees.length; t++) {
    var tree = trees[t], live = false;
    for (var i = 0; i < tree.length && !live; i++) live = lookup(tree[i]) !== undefined;
    if (live) continue;
    for (var j = 0; j < tree.length; j++) {
      var id = tree[j];
      MapDelete(weakWrappers, id);
      if (typeof elementNames !== 'undefined') MapDelete(elementNames, id);
      if (typeof nodeDocuments !== 'undefined') MapDelete(nodeDocuments, id);
      if (typeof imageRequests !== 'undefined') MapDelete(imageRequests, id);
    }
    ArrayPush(purge, tree[0]);
  }
  if (purge.length > 0) K.purge(purge);
}
"""

/**
 * The second part of the head of [DOM_PRELUDE], split from [DOM_PRELUDE_HEAD] so that neither
 * constant passes 64 KB: wrapping nodes, events and event handlers.
 */
private const val DOM_PRELUDE_HEAD_EVENTS: String = """/* The object under each form's proxy. */
var formTargets = new WeakMap();
var rootId = K.root();

function def(proto, name, get, set) {
  ObjectDefineProperty(proto, name, { __proto__: null, get: get, set: set, configurable: true, enumerable: true });
}
function hidden(obj, name, value) {
  ObjectDefineProperty(obj, name, { __proto__: null, value: value, writable: true, configurable: true, enumerable: false });
}
function kebab(name) {
  if (name === 'cssFloat') return 'float';
  var out = RegExpReplace(RE_UPPER, String(name), function (c) { return '-' + StringToLowerCase(c); });
  if (RegExpTest(RE_VENDOR, out)) out = '-' + out;
  return out;
}
/* The properties a style declaration answers, as a browser's does: any other name is not CSS. */
var CSS_PROPERTIES = ObjectCreate(null);
(function (names) { for (var i = 0; i < names.length; i++) if (names[i]) CSS_PROPERTIES[names[i]] = true; })(splitOn('align-content align-items align-self all animation animation-delay animation-direction ' +
  'animation-duration animation-fill-mode animation-iteration-count animation-name ' +
  'animation-play-state animation-timing-function appearance aspect-ratio backface-visibility ' +
  'background background-attachment background-blend-mode background-clip background-color ' +
  'background-image background-origin background-position background-position-x ' +
  'background-position-y background-repeat background-size block-size border border-block ' +
  'border-block-color border-block-end border-block-end-color border-block-end-style ' +
  'border-block-end-width border-block-start border-block-start-color border-block-start-style ' +
  'border-block-start-width border-block-style border-block-width border-bottom border-bottom-color ' +
  'border-bottom-left-radius border-bottom-right-radius border-bottom-style border-bottom-width ' +
  'border-collapse border-color border-end-end-radius border-end-start-radius border-image ' +
  'border-image-outset border-image-repeat border-image-slice border-image-source ' +
  'border-image-width border-inline border-inline-color border-inline-end border-inline-end-color ' +
  'border-inline-end-style border-inline-end-width border-inline-start border-inline-start-color ' +
  'border-inline-start-style border-inline-start-width border-inline-style border-inline-width ' +
  'border-left border-left-color border-left-style border-left-width border-radius border-right ' +
  'border-right-color border-right-style border-right-width border-spacing border-start-end-radius ' +
  'border-start-start-radius border-style border-top border-top-color border-top-left-radius ' +
  'border-top-right-radius border-top-style border-top-width border-width bottom ' +
  'box-decoration-break box-shadow box-sizing break-after break-before break-inside caption-side ' +
  'caret-color clear clip clip-path clip-rule color color-interpolation color-interpolation-filters ' +
  'color-scheme column-count column-fill column-gap column-rule column-rule-color column-rule-style ' +
  'column-rule-width column-span column-width columns contain content content-visibility ' +
  'counter-increment counter-reset counter-set cursor cx cy d direction display dominant-baseline ' +
  'empty-cells fill fill-opacity fill-rule filter flex flex-basis flex-direction flex-flow ' +
  'flex-grow flex-shrink flex-wrap float flood-color flood-opacity font font-family ' +
  'font-feature-settings font-kerning font-size font-size-adjust font-stretch font-style ' +
  'font-synthesis font-variant font-variant-caps font-variant-east-asian font-variant-ligatures ' +
  'font-variant-numeric font-variation-settings font-weight gap grid grid-area grid-auto-columns ' +
  'grid-auto-flow grid-auto-rows grid-column grid-column-end grid-column-gap grid-column-start ' +
  'grid-gap grid-row grid-row-end grid-row-gap grid-row-start grid-template grid-template-areas ' +
  'grid-template-columns grid-template-rows hanging-punctuation height hyphens image-orientation ' +
  'image-rendering inline-size inset inset-block inset-block-end inset-block-start inset-inline ' +
  'inset-inline-end inset-inline-start isolation justify-content justify-items justify-self left ' +
  'letter-spacing lighting-color line-break line-height list-style list-style-image ' +
  'list-style-position list-style-type margin margin-block margin-block-end margin-block-start ' +
  'margin-bottom margin-inline margin-inline-end margin-inline-start margin-left margin-right ' +
  'margin-top marker marker-end marker-mid marker-start mask mask-clip mask-composite mask-image ' +
  'mask-mode mask-origin mask-position mask-repeat mask-size mask-type max-block-size max-height ' +
  'max-inline-size max-width min-block-size min-height min-inline-size min-width mix-blend-mode ' +
  'object-fit object-position opacity order orphans outline outline-color outline-offset ' +
  'outline-style outline-width overflow overflow-wrap overflow-x overflow-y padding padding-block ' +
  'padding-block-end padding-block-start padding-bottom padding-inline padding-inline-end ' +
  'padding-inline-start padding-left padding-right padding-top page-break-after page-break-before ' +
  'page-break-inside paint-order perspective perspective-origin place-content place-items ' +
  'place-self pointer-events position quotes r resize right rotate row-gap ruby-align ruby-position ' +
  'rx ry scale scroll-behavior shape-image-threshold shape-margin shape-outside shape-rendering ' +
  'stop-color stop-opacity stroke stroke-dasharray stroke-dashoffset stroke-linecap stroke-linejoin ' +
  'stroke-miterlimit stroke-opacity stroke-width tab-size table-layout text-align text-align-last ' +
  'text-anchor text-combine-upright text-decoration text-decoration-color text-decoration-line ' +
  'text-decoration-style text-decoration-thickness text-emphasis text-emphasis-color ' +
  'text-emphasis-position text-emphasis-style text-indent text-justify text-orientation ' +
  'text-overflow text-rendering text-shadow text-transform text-underline-offset ' +
  'text-underline-position top touch-action transform transform-box transform-origin ' +
  'transform-style transition transition-delay transition-duration transition-property ' +
  'transition-timing-function translate unicode-bidi user-select vector-effect vertical-align ' +
  'visibility white-space widows width will-change word-break word-spacing word-wrap writing-mode x ' +
  'y z-index zoom ', ' '));
/* The CSS property a style declaration's key names, or null for a key that names none. */
function cssProperty(key) {
  var name = StringIndexOf(key, '-') >= 0 ? StringToLowerCase(key) : kebab(key);
  var bare = RegExpReplace(RE_VENDOR_ANY, name, '');
  return CSS_PROPERTIES[bare] === true ? name : null;
}
/* A declared value as a browser gives it back: a number keeps its leading zero, so `.5` reads `0.5`. */
function cssValue(value) {
  return RegExpReplace(RE_BARE_FRACTION, String(value), '$10.$2');
}
function camel(name) {
  return RegExpReplace(RE_DASHED, String(name), function (m, c) { return StringToUpperCase(c); });
}
/* A value as a WebIDL DOMString. */
function domString(v) {
  if (typeof v === 'symbol') throw new TypeError('Cannot convert a Symbol value to a string');
  return String(v);
}
/* A string with its ASCII letters lowercased, or uppercased, and no other letter changed, as the
   DOM and HTML change case (Infra, 4.7). */
function asciiCase(s, from, to) {
  var out = '', start = 0;
  for (var i = 0; i < s.length; i++) {
    var c = StringCharCodeAt(s, i);
    if (c >= from && c <= from + 25) {
      out += StringSubstring(s, start, i) + StringFromCharCode(c - from + to);
      start = i + 1;
    }
  }
  return start ? out + StringSubstring(s, start) : s;
}
function asciiLowerCase(s) { return asciiCase(s, 65, 97); }
function asciiUpperCase(s) { return asciiCase(s, 97, 65); }
/* A value as a WebIDL unsigned long, and as a long, of Web IDL, 3.2.4: the number, truncated and
   wrapped around 2 to the 32nd. */
function unsignedLong(v) {
  var x = +v;
  if (x !== x || x === Infinity || x === -Infinity) return 0;
  x = x < 0 ? MathCeil(x) : MathFloor(x);
  x = x % 4294967296;
  return x < 0 ? x + 4294967296 : x + 0;
}
function webIdlLong(v) { var x = unsignedLong(v); return x >= 2147483648 ? x - 4294967296 : x; }
/* A value as a WebIDL double, which no infinity or NaN is. */
function webIdlDouble(v, what) {
  var x = +v;
  if (!isFinite(x)) throw new TypeError(what + ': The provided double value is non-finite.');
  return x;
}
/* Throws, as a call of [what] with fewer than [count] arguments does. */
function needArgs(args, count, what) {
  if (args.length < count) {
    throw new TypeError(what + ': ' + count + ' argument' + (count > 1 ? 's' : '') + ' required, but only ' + args.length + ' present.');
  }
}

/* ---- interface objects, of Web IDL, 3.7 (#538) ----
   An interface is a function named after it, whose prototype property, which a script cannot
   replace, holds the members of the interface and its class string, and whose own prototype is
   the interface it inherits from. Each one is a property of the global that a for-in does not
   see. An interface without a constructor throws when called. */
var INTERFACES = [];
/* Makes [ctor] the interface object [name], which inherits from [parent] when given, and whose
   length is [length], or the count of its parameters. */
function defineInterface(ctor, name, parent, length) {
  var proto = ctor.prototype;
  ObjectDefineProperty(ctor, 'name', { __proto__: null, value: name, configurable: true });
  if (length !== undefined) ObjectDefineProperty(ctor, 'length', { __proto__: null, value: length, configurable: true });
  if (parent) {
    if (ObjectGetPrototypeOf(ctor) !== parent) ObjectSetPrototypeOf(ctor, parent);
    if (ObjectGetPrototypeOf(proto) !== parent.prototype) ObjectSetPrototypeOf(proto, parent.prototype);
  }
  ObjectDefineProperty(proto, 'constructor', { __proto__: null, value: ctor, writable: true, enumerable: false, configurable: true });
  if (SymbolToStringTag) ObjectDefineProperty(proto, SymbolToStringTag, { __proto__: null, value: name, configurable: true });
  ObjectDefineProperty(ctor, 'prototype', { __proto__: null, writable: false, enumerable: false, configurable: false });
  ArrayPush(INTERFACES, { __proto__: null, name: name, ctor: ctor });
  return ctor;
}
/* Makes [proto] the prototype of the interface object [ctor], named [name]. */
function interfaceProto(ctor, proto, name) {
  ctor.prototype = proto;
  defineInterface(ctor, name);
}
/* An interface object without a constructor, whose prototype inherits from [parent]'s. */
function abstractInterface(name, parent) {
  var I = function () { illegal(name); };
  I.prototype = ObjectCreate(parent ? parent.prototype : ObjectGetPrototypeOf({}));
  return I;
}
function illegal(name) { throw new TypeError("Failed to construct '" + name + "': Illegal constructor"); }
/* Throws unless [self] is the object that new made for [ctor], as a constructor called without
   new does; [made] tells an object it made already. */
function needNew(self, ctor, name, made) {
  if (!isA(self, ctor) || self === global || made(self)) {
    throw new TypeError("Failed to construct '" + name + "': Please use the 'new' operator, this DOM object constructor cannot be called as a function.");
  }
}
/* The constants [names] of an interface, numbered from [first], on its interface object and its prototype. */
function constants(ctor, names, first) {
  for (var i = 0; i < names.length; i++) {
    if (!names[i]) continue;
    var d = { __proto__: null, value: first + i, writable: false, enumerable: true, configurable: false };
    ObjectDefineProperty(ctor, names[i], d);
    ObjectDefineProperty(ctor.prototype, names[i], d);
  }
}

/* DOMException, of Web IDL, 3.14 (#530). An instance is an Error underneath, so it has what
   the engine gives an Error, and its stack starts where the script made it, as in a browser.
   Its name and message live in a weak map that the getters of the prototype read. A call
   without new is told apart as one whose this is no fresh object of the class. */
var exceptions = new WeakMap();
var DOM_ERROR_CODES = ObjectCreate(null);
RegExpReplace(RE_ERROR_CODE, 'IndexSizeError 1 HierarchyRequestError 3 WrongDocumentError 4 InvalidCharacterError 5 ' +
  'NoModificationAllowedError 7 NotFoundError 8 NotSupportedError 9 InUseAttributeError 10 ' +
  'InvalidStateError 11 SyntaxError 12 InvalidModificationError 13 NamespaceError 14 ' +
  'InvalidAccessError 15 TypeMismatchError 17 SecurityError 18 NetworkError 19 AbortError 20 ' +
  'URLMismatchError 21 QuotaExceededError 22 TimeoutError 23 InvalidNodeTypeError 24 ' +
  'DataCloneError 25', function (m, name, code) { DOM_ERROR_CODES[name] = +code; });
function newException(self, ctor, message, name) {
  var e = new Error();
  ObjectSetPrototypeOf(e, ObjectGetPrototypeOf(self));
  if (ErrorCaptureStackTrace) ErrorCaptureStackTrace(e, ctor);
  WeakMapSet(exceptions, e, { name: name, message: message });
  return e;
}
function DOMException() {
  if (!isA(this, DOMException) || WeakMapHas(exceptions, this)) throw new TypeError("Failed to construct 'DOMException': Please use the 'new' operator.");
  var message = arguments.length > 0 && arguments[0] !== undefined ? domString(arguments[0]) : '';
  var name = arguments.length > 1 && arguments[1] !== undefined ? domString(arguments[1]) : 'Error';
  return newException(this, DOMException, message, name);
}
function exceptionOf(e) {
  var data = WeakMapGet(exceptions, e);
  if (data === undefined) throw new TypeError('Illegal invocation');
  return data;
}
interfaceProto(DOMException, ObjectCreate(Error.prototype), 'DOMException');
def(DOMException.prototype, 'name', function () { return exceptionOf(this).name; });
def(DOMException.prototype, 'message', function () { return exceptionOf(this).message; });
def(DOMException.prototype, 'code', function () { var c = DOM_ERROR_CODES[exceptionOf(this).name]; return c === undefined ? 0 : c; });
(function (names) {
  for (var i = 0; i < names.length; i++) {
    ObjectDefineProperty(DOMException, names[i], { __proto__: null, value: i + 1, enumerable: true });
    ObjectDefineProperty(DOMException.prototype, names[i], { __proto__: null, value: i + 1, enumerable: true });
  }
})(['INDEX_SIZE_ERR', 'DOMSTRING_SIZE_ERR', 'HIERARCHY_REQUEST_ERR', 'WRONG_DOCUMENT_ERR', 'INVALID_CHARACTER_ERR',
  'NO_DATA_ALLOWED_ERR', 'NO_MODIFICATION_ALLOWED_ERR', 'NOT_FOUND_ERR', 'NOT_SUPPORTED_ERR', 'INUSE_ATTRIBUTE_ERR',
  'INVALID_STATE_ERR', 'SYNTAX_ERR', 'INVALID_MODIFICATION_ERR', 'NAMESPACE_ERR', 'INVALID_ACCESS_ERR',
  'VALIDATION_ERR', 'TYPE_MISMATCH_ERR', 'SECURITY_ERR', 'NETWORK_ERR', 'ABORT_ERR', 'URL_MISMATCH_ERR',
  'QUOTA_EXCEEDED_ERR', 'TIMEOUT_ERR', 'INVALID_NODE_TYPE_ERR', 'DATA_CLONE_ERR']);

/* QuotaExceededError, the DOMException that Web IDL derives for a quota (3.14.3), whose name
   gives code 22. */
var quotas = new WeakMap();
/* A member of the options as a WebIDL double, or null when it is missing. */
function quotaMember(options, key) {
  var v = options == null ? undefined : options[key];
  if (v === undefined) return null;
  v = +v;
  if (!isFinite(v)) throw new TypeError("Failed to construct 'QuotaExceededError': The provided " + key + " is not a finite number.");
  return v;
}
function QuotaExceededError() {
  if (!isA(this, QuotaExceededError) || WeakMapHas(exceptions, this)) throw new TypeError("Failed to construct 'QuotaExceededError': Please use the 'new' operator.");
  var message = arguments.length > 0 && arguments[0] !== undefined ? domString(arguments[0]) : '';
  var options = arguments[1];
  if (options != null && typeof options !== 'object' && typeof options !== 'function') {
    throw new TypeError("Failed to construct 'QuotaExceededError': The options are not an object.");
  }
  // The dictionary is converted whole, its members in lexicographic order, before any step runs.
  var quota = quotaMember(options, 'quota');
  var requested = quotaMember(options, 'requested');
  if ((quota !== null && quota < 0) || (requested !== null && requested < 0)) {
    throw new RangeError("Failed to construct 'QuotaExceededError': A quota or a requested amount is negative.");
  }
  if (quota !== null && requested !== null && requested < quota) {
    throw new RangeError("Failed to construct 'QuotaExceededError': The requested amount is less than the quota.");
  }
  var e = newException(this, QuotaExceededError, message, 'QuotaExceededError');
  WeakMapSet(quotas, e, { quota: quota, requested: requested });
  return e;
}
function quotaOf(e) {
  var data = WeakMapGet(quotas, e);
  if (data === undefined) throw new TypeError('Illegal invocation');
  return data;
}
ObjectSetPrototypeOf(QuotaExceededError, DOMException);
interfaceProto(QuotaExceededError, ObjectCreate(DOMException.prototype), 'QuotaExceededError');
def(QuotaExceededError.prototype, 'quota', function () { return quotaOf(this).quota; });
def(QuotaExceededError.prototype, 'requested', function () { return quotaOf(this).requested; });

function check(error, what) {
  if (error != null) throw new DOMException(what + ': ' + error, error);
}

/* A node's id in the host, for a wrapper this DOM made; anything else is no node. */
function isNode(v) {
  return v !== null && typeof v === 'object' && typeof v.__id === 'number' && lookup(v.__id) === v;
}
function idOf(node) {
  if (!isNode(node)) throw new TypeError('parameter is not a Node');
  return node.__id;
}
/* The node of the host's [id], made the first time with the prototype of its interface. A form
   is a proxy, whose controls are its named and indexed properties. */
function wrap(id) {
  if (id == null) return null;
  var w = lookup(id);
  if (w) return w;
  var kind = K.kind(id), proto;
  if (kind === 1) proto = protoFor(id);
  else if (kind === 3) proto = Text.prototype;
  else if (kind === 4) proto = CDATASection.prototype;
  else if (kind === 7) proto = ProcessingInstruction.prototype;
  else if (kind === 8) proto = Comment.prototype;
  else if (kind === 10) proto = DocumentType.prototype;
  else if (kind === 11) proto = DocumentFragment.prototype;
  else if (id === rootId) proto = HTML_DOCUMENT ? HTMLDocument.prototype : XMLDocument.prototype;
  else { proto = MapGet(documentProtos, id); if (proto === undefined) proto = XMLDocument.prototype; }
  w = ObjectCreate(proto);
  ObjectDefineProperty(w, '__id', { __proto__: null, value: id });
  if (proto === HTMLFormElement.prototype) {
    var target = w;
    w = new Proxy(target, FORM_HANDLER);
    WeakMapSet(formTargets, w, target);
  }
  MapSet(wrappers, id, w);
  if (nodeGroups !== null && ++wrappedSinceSweep >= sweepAfter) sweepNodes();
  return w;
}
function listenersOf(t) {
  if (!t.__listeners) hidden(t, '__listeners', ObjectCreate(null));
  return t.__listeners;
}
/* What the DOM's own algorithms do to the tree, on ids, where a script calls the methods. */
function textNode(data) { return wrap(K.createText(String(data))); }
/* Puts [node] into [parentId] before [before], or in place of all its children with [replacing]. */
function insertNode(parentId, node, before, what, replacing) {
  // The script elements it brings, found before a fragment gives its children away (#935).
  var scripts = scriptsMade > 0 ? scriptElementsAt(idOf(node)) : null;
  // The document may hold them now, so their wrappers stop being weak until the next sweep (#885).
  strengthen(lookup(parentId));
  strengthen(node);
  if (K.kind(idOf(node)) === 11) { var moving = K.children(idOf(node)); if (moving) for (var m = 0; m < moving.length; m++) strengthen(lookup(moving[m])); }
  if (replacing) K.replaceAll(parentId, idOf(node));
  else check(K.insert(parentId, idOf(node), before == null ? null : idOf(before)), what);
  if (scripts !== null) prepareScriptsAt(scripts);
  // Text put into a script element that waited without any prepares it.
  if (K.kind(parentId) === 1 && isHtml(parentId, 'script')) prepareScript(parentId);
  return node;
}
function removeNode(parentId, node, what) { check(K.remove(parentId, idOf(node)), what); return node; }
function elementIds(id) { return K.elements(id); }
/* The elements at and below [id] that the selector list [selectors] matches, all of them or the
   first. A list that does not parse throws the SyntaxError of a call of [what], or of no call
   when the prelude asks itself. */
function queryAll(id, selectors, what) {
  var found = K.query(id, selectors, true);
  if (found == null) throw invalidSelector(selectors, what);
  return found;
}
function queryFirst(id, selectors, what) {
  var found = K.query(id, selectors, false);
  if (found == null) throw invalidSelector(selectors, what);
  return found.length ? found[0] : null;
}
function matchesId(id, selectors, what) {
  var r = K.matches(id, selectors);
  if (r == null) throw invalidSelector(selectors, what);
  return r;
}
/* The element at [id] or its nearest ancestor that matches [selectors], with [id] as :scope, or null. */
function closestId(id, selectors, what) {
  var found = K.closest(id, selectors);
  if (found == null) throw invalidSelector(selectors, what);
  return found.length ? found[0] : null;
}
function invalidSelector(selectors, what) {
  return new DOMException((what ? what + ': ' : '') + "'" + selectors + "' is not a valid selector.", 'SyntaxError');
}
/* The selector list a script hands [what], which takes one, as a DOMString (Web IDL 3.2.10). */
function selectorsArg(args, what) {
  needArgs(args, 1, what);
  if (typeof args[0] === 'symbol') throw new TypeError(what + ': Cannot convert a Symbol value to a string');
  return String(args[0]);
}
function attrOf(el, name) { return K.attr(idOf(el), name); }
function tagOf(el) { return K.kind(idOf(el)) === 1 ? K.tag(el.__id) : ''; }

/* ---- events ---- */

/* The handlers of an animation element of SVG, by the names of their events (SVG Animations 2, 2.17), and the way back. */
var MOTION_EVENT = { __proto__: null, begin: 'beginEvent', end: 'endEvent', repeat: 'repeatEvent' };
var MOTION_HANDLER = { __proto__: null, beginEvent: 'begin', endEvent: 'end', repeatEvent: 'repeat' };
/* The host wakes for the events of animations only once somebody listens for one. */
function hearMotion(type) { if (MOTION_HANDLER[type]) K.motion('hear'); }
/* Adds a listener, unless one with the same callback and capture is there; answers its entry, or null. */
function addListener(t, type, fn, capture, once, passive) {
  settleTarget(t);
  hearMotion(type);
  var all = listenersOf(t);
  if (type === 'change') watchQuery(t);
  var entries = all[type] || (all[type] = []);
  for (var i = 0; i < entries.length; i++) if (entries[i].fn === fn && entries[i].capture === capture) return null;
  var entry = { __proto__: null, fn: fn, handler: null, capture: capture, once: once, passive: !!passive, removed: false };
  ArrayPush(entries, entry);
  return entry;
}
function removeListener(t, type, fn, capture) {
  var entries = listenersOf(t)[type];
  if (!entries) return;
  for (var i = 0; i < entries.length; i++) {
    if (entries[i].fn === fn && entries[i].capture === capture) { removeEntry(t, type, entries[i]); return; }
  }
}
function removeEntry(t, type, entry) {
  var entries = listenersOf(t)[type], at = entries ? ArrayIndexOf(entries, entry) : -1;
  entry.removed = true;
  if (at >= 0) listRemoveAt(entries, at);
}
/* EventTarget, of the DOM Standard, 2.7, which a script may construct. */
function EventTarget() {
  needNew(this, EventTarget, 'EventTarget', function (t) { return isNode(t) || ObjectHasOwn(t, '__listeners'); });
  hidden(this, '__listeners', ObjectCreate(null));
}
/* The members of the options are read in their lexicographic order, before the steps run. A
   listener added with a signal goes when the signal aborts, and an aborted one adds nothing (#607). */
EventTarget.prototype.addEventListener = function (type, fn, options) {
  var capture = options === true, once = false, passive = false, signal;
  if (options && typeof options === 'object') {
    capture = !!options.capture;
    once = !!options.once;
    passive = !!options.passive;
    signal = options.signal;
    if (signal !== undefined && !isSignal(signal)) {
      throw new TypeError("Failed to execute 'addEventListener' on 'EventTarget': Failed to read the 'signal' property from 'AddEventListenerOptions': Failed to convert value to 'AbortSignal'.");
    }
  }
  if (fn == null) return;
  if (signal !== undefined && signalState(signal).aborted) return;
  var t = this, name = String(type), entry = addListener(t, name, fn, capture, once, passive);
  if (entry !== null && signal !== undefined) addAbortAlgorithm(signal, function () { if (!entry.removed) removeEntry(t, name, entry); });
};
EventTarget.prototype.removeEventListener = function (type, fn, options) {
  var capture = options === true || !!(options && typeof options === 'object' && options.capture);
  removeListener(this, String(type), fn, capture);
};
EventTarget.prototype.dispatchEvent = function (event) {
  if (!isA(event, Event) || !eventMade(event)) throw new TypeError("Failed to execute 'dispatchEvent' on 'EventTarget': parameter 1 is not of type 'Event'.");
  var s = eventState(event);
  // DOM Standard, 2.7: an event whose dispatch flag is set, or that was never initialized, throws.
  if (s.dispatching || !s.initialized) throw new DOMException("Failed to execute 'dispatchEvent' on 'EventTarget': The event is already being dispatched.", 'InvalidStateError');
  s.isTrusted = false;
  // A MouseEvent named click runs the activation behavior, whoever dispatches it (DOM Standard, 2.9; #1274).
  if (s.type === 'click' && isA(event, MouseEvent) && isNode(this)) drain(activateSteps(this, event, false, true));
  else dispatch(this, event);
  return !s.defaultPrevented;
};
defineInterface(EventTarget, 'EventTarget');

/* An event, of the DOM Standard, 2.2, whose constructor takes its type and then a dictionary.
   Its state lives in a weak map that the read-only getters of the prototype read, as for a
   DOMException, so a script neither sees it among the event's own properties nor writes it.
   isTrusted is [LegacyUnforgeable], an own accessor of each event and its one own property (#876). */
var eventStates = new WeakMap();
function eventMade(e) { return WeakMapHas(eventStates, e); }
function eventState(e) {
  var s = WeakMapGet(eventStates, e);
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
/* Marks [e] as the reading system's own, an event a script did not make. */
function trustEvent(e, trusted) { eventState(e).isTrusted = trusted !== false; return e; }
function isTrustedOf() { return eventState(this).isTrusted; }
function Event(type, init) {
  needNew(this, Event, 'Event', eventMade);
  needArgs(arguments, 1, "Failed to construct 'Event'");
  init = init || { __proto__: null };
  WeakMapSet(eventStates, this, {
    __proto__: null, type: String(type), bubbles: !!init.bubbles, cancelable: !!init.cancelable, composed: !!init.composed,
    defaultPrevented: false, target: null, currentTarget: null, eventPhase: 0, isTrusted: false, timeStamp: K.now(),
    stop: false, stopNow: false, dispatching: false, initialized: true, passive: false, path: [],
  });
  ObjectDefineProperty(this, 'isTrusted', { __proto__: null, get: isTrustedOf, enumerable: true, configurable: false });
}
constants(Event, ['NONE', 'CAPTURING_PHASE', 'AT_TARGET', 'BUBBLING_PHASE'], 0);
function preventDefaultOf(event) { var s = eventState(event); if (s.cancelable && !s.passive) s.defaultPrevented = true; }
/* initEvent does nothing while the event is dispatched (DOM Standard, 2.2). */
function initEventOf(event, type, bubbles, cancelable) {
  var s = eventState(event);
  if (s.dispatching) return;
  s.initialized = true; s.stop = false; s.stopNow = false; s.defaultPrevented = false; s.isTrusted = false; s.target = null;
  s.type = String(type); s.bubbles = !!bubbles; s.cancelable = !!cancelable;
}
Event.prototype.preventDefault = function () { preventDefaultOf(this); };
Event.prototype.stopPropagation = function () { eventState(this).stop = true; };
Event.prototype.stopImmediatePropagation = function () { var s = eventState(this); s.stop = true; s.stopNow = true; };
Event.prototype.initEvent = function (type, bubbles, cancelable) { initEventOf(this, type, bubbles, cancelable); };
/* The targets of the dispatch at hand, and none before or after it (DOM Standard, 2.2). */
Event.prototype.composedPath = function () { return listSlice(eventState(this).path); };
function eventGetter(name) { def(Event.prototype, name, function () { return eventState(this)[name]; }); }
eventGetter('type'); eventGetter('target'); eventGetter('currentTarget'); eventGetter('eventPhase'); eventGetter('bubbles');
eventGetter('cancelable'); eventGetter('defaultPrevented'); eventGetter('composed'); eventGetter('timeStamp');
def(Event.prototype, 'srcElement', function () { return eventState(this).target; });
def(Event.prototype, 'returnValue', function () { return !eventState(this).defaultPrevented; }, function (v) { if (!v) preventDefaultOf(this); });
def(Event.prototype, 'cancelBubble', function () { return eventState(this).stop; }, function (v) { if (v) eventState(this).stop = true; });
defineInterface(Event, 'Event', null, 1);

/* The interface [name] of an event that inherits from [parent], whose dictionary [fill] reads,
   and whose constructor needs [count] arguments, one unless the dictionary is required. */
function subEvent(parent, name, fill, count) {
  var E = function (type, init) {
    needNew(this, E, name, eventMade);
    needArgs(arguments, count || 1, "Failed to construct '" + name + "'");
    init = init || { __proto__: null };
    ReflectApply(parent, this, [type, init]);
    ReflectApply(fill, this, [init]);
  };
  E.prototype = ObjectCreate(parent.prototype);
  return defineInterface(E, name, parent, count || 1);
}
var UIEvent = subEvent(Event, 'UIEvent', function (init) { this.view = init.view || null; this.detail = init.detail || 0; });
var MouseEvent = subEvent(UIEvent, 'MouseEvent', function (init) {
  this.clientX = init.clientX || 0; this.clientY = init.clientY || 0;
  this.screenX = init.screenX || 0; this.screenY = init.screenY || 0;
  this.pageX = init.pageX === undefined ? this.clientX : init.pageX; this.pageY = init.pageY === undefined ? this.clientY : init.pageY;
  this.offsetX = init.offsetX || 0; this.offsetY = init.offsetY || 0;
  this.button = init.button || 0; this.buttons = init.buttons || 0;
  this.ctrlKey = !!init.ctrlKey; this.shiftKey = !!init.shiftKey; this.altKey = !!init.altKey; this.metaKey = !!init.metaKey;
  this.relatedTarget = init.relatedTarget || null;
});
MouseEvent.prototype.getModifierState = function () { return false; };
var PointerEvent = subEvent(MouseEvent, 'PointerEvent', function (init) {
  this.pointerId = init.pointerId || 0; this.pointerType = init.pointerType || '';
  this.isPrimary = !!init.isPrimary; this.width = init.width || 1; this.height = init.height || 1; this.pressure = init.pressure || 0;
});
var KeyboardEvent = subEvent(UIEvent, 'KeyboardEvent', function (init) {
  this.key = init.key || ''; this.code = init.code || ''; this.keyCode = init.keyCode || 0; this.which = this.keyCode;
  this.ctrlKey = !!init.ctrlKey; this.shiftKey = !!init.shiftKey; this.altKey = !!init.altKey; this.metaKey = !!init.metaKey;
  this.repeat = !!init.repeat;
});
var FocusEvent = subEvent(UIEvent, 'FocusEvent', function (init) { this.relatedTarget = init.relatedTarget || null; });
var InputEvent = subEvent(UIEvent, 'InputEvent', function (init) { this.data = init.data === undefined ? null : init.data; this.inputType = init.inputType || ''; });
var CustomEvent = subEvent(Event, 'CustomEvent', function (init) { this.detail = init.detail === undefined ? null : init.detail; });
CustomEvent.prototype.initCustomEvent = function (type, bubbles, cancelable, detail) { initEventOf(this, type, bubbles, cancelable); this.detail = detail; };
/* HashChangeEvent and PopStateEvent, of HTML, 7.4.6.4, which a move to another fragment fires (#550). */
var HashChangeEvent = subEvent(Event, 'HashChangeEvent', function (init) {
  this.oldURL = init.oldURL === undefined ? '' : usv(init.oldURL); this.newURL = init.newURL === undefined ? '' : usv(init.newURL);
});
var PopStateEvent = subEvent(Event, 'PopStateEvent', function (init) {
  this.state = init.state === undefined ? null : init.state; this.hasUAVisualTransition = !!init.hasUAVisualTransition;
});
/* No touch event reaches a book, so there is no TouchEvent, no ontouchstart and no touch point, as in
   a browser without touch. A script that asks for one of them first then listens for a click (#1277). */

function parentTarget(t) {
  if (t === global) return null;
  if (t === document) return global;
  if (!isNode(t)) return null;
  var p = K.parent(t.__id);
  return p == null ? null : wrap(p);
}
/* Dispatch, and whatever else runs a script's callbacks for the reading system, is a generator
   that yields after each callback (#535). The host runs what the reading system starts, a tap or
   a task, one callback to a call, so the promise jobs of a callback run before the next one, as
   HTML runs a microtask checkpoint once a callback it invoked returns. A script's own
   dispatchEvent or click() runs the same steps at once, as in a browser, where the jobs of its
   listeners wait until the script is done. One generator runs another's steps by a loop over
   GeneratorNext, where yield* would call the next of the generator prototype (#540). */
/* The event's dispatch flag is set while its steps run, and the flags of a stop go once they
   end (DOM Standard, 2.9). [shownTarget], when given, is the target the event names, as the
   load event of a window names its document (HTML, 8.4.1, the legacy target override flag).
   The capture listeners of the whole path run first, from the window down to the target, and then
   the others from the target up, so on the target too a capture listener runs before the rest (#1246). */
function* dispatchSteps(target, event, shownTarget) {
  var s = eventState(event);
  s.dispatching = true;
  s.target = shownTarget || target;
  var path = [];
  for (var t = target; t; t = parentTarget(t)) ArrayPush(path, t);
  s.path = path;
  for (var i = path.length - 1; i >= 0 && !s.stop; i--) {
    s.eventPhase = i === 0 ? 2 : 1;
    for (var a = invokeSteps(path[i], event, true); !GeneratorNext(a).done;) yield;
  }
  for (var j = 0; j < (s.bubbles ? path.length : 1) && !s.stop; j++) {
    s.eventPhase = j === 0 ? 2 : 3;
    for (var b = invokeSteps(path[j], event, false); !GeneratorNext(b).done;) yield;
  }
  s.path = [];
  s.eventPhase = 0;
  s.currentTarget = null;
  s.dispatching = false;
  s.stop = false;
  s.stopNow = false;
  // An animation can wait for the event (SMIL 3, 5.4.1), whatever a listener did with it.
  if (target !== global && isNode(target) && namespaceOfId(target.__id) === SVG_NS) K.motion('event', target.__id, s.type, s.bubbles);
  return !s.defaultPrevented;
}
/* Runs the listeners of [t] for [event], the capture ones or the others. */
function* invokeSteps(t, event, capture) {
  var s = eventState(event);
  s.currentTarget = t;
  settleTarget(t);
  var entries = listSlice(listenersOf(t)[s.type] || []);
  for (var i = 0; i < entries.length && !s.stopNow; i++) {
    var l = entries[i];
    if (l.removed || l.capture !== capture) continue;
    if (l.once) removeListener(t, s.type, l.fn, l.capture);
    s.passive = l.passive;
    if (l.handler !== null) runHandler(t, event); else call(l.fn, t, event);
    s.passive = false;
    yield;
  }
}
/* Runs steps through to their end at once, and answers what they return. */
function drain(steps) {
  for (;;) {
    var r = GeneratorNext(steps);
    if (r.done) return r.value;
  }
}
function dispatch(target, event) { return drain(dispatchSteps(target, event)); }
/* A listener's callback: a function, or an object whose handleEvent is read when the event comes. */
function call(fn, t, event) {
  try {
    if (typeof fn === 'function') return tracked(ReflectApply(fn, t, [event]));
    var handle = fn ? fn.handleEvent : undefined;
    if (typeof handle === 'function') return tracked(ReflectApply(handle, fn, [event]));
  } catch (e) { report(e); }
  return undefined;
}

/* ---- event handlers ----
   An event handler is an entry of its target's list of event listeners (HTML, 8.1.8.1), at the
   place it took when it was first set: setting it again keeps the place, and setting it to null
   takes it out. Its value is a function, an object, null, or RAW, the code of the content
   attribute of its element, compiled when the handler is read. A content attribute sets its
   handler when it is set, and the markup's attributes when the parser reaches their element: the
   reading system reaches the elements before each script as that script is about to run, and the
   rest before DOMContentLoaded, so a script adds its listeners ahead of the handlers of the
   markup after it (#539). An element a script made has its attributes from the start. */
var GLOBAL_HANDLERS = splitOn('abort animationcancel animationend animationiteration animationstart auxclick beforeinput ' +
  'beforematch beforetoggle blur cancel canplay canplaythrough change click close command contextlost contextmenu ' +
  'contextrestored copy cuechange cut dblclick drag dragend dragenter dragleave dragover dragstart drop durationchange ' +
  'emptied ended error focus formdata gotpointercapture input invalid keydown keypress keyup load loadeddata ' +
  'loadedmetadata loadstart lostpointercapture mousedown mouseenter mouseleave mousemove mouseout mouseover mouseup paste ' +
  'pause play playing pointercancel pointerdown pointerenter pointerleave pointermove pointerout pointerover ' +
  'pointerrawupdate pointerup progress ratechange reset resize scroll scrollend securitypolicyviolation seeked seeking ' +
  'select selectionchange selectstart slotchange stalled submit suspend timeupdate toggle ' +
  'transitioncancel transitionend transitionrun transitionstart volumechange waiting webkitanimationend ' +
  'webkitanimationiteration webkitanimationstart webkittransitionend wheel', ' ');
var WINDOW_HANDLER_NAMES = 'afterprint beforeprint beforeunload hashchange languagechange message messageerror offline ' +
  'online pagehide pagereveal pageshow pageswap popstate rejectionhandled storage unhandledrejection unload';
var WINDOW_HANDLERS = splitOn(WINDOW_HANDLER_NAMES, ' ');
/* The handlers of a body element that are its window's: the window-reflecting set and WindowEventHandlers. */
var BODY_WINDOW_HANDLERS = splitOn('blur error focus load resize scroll ' + WINDOW_HANDLER_NAMES, ' ');
function nameSet(names) {
  var out = ObjectCreate(null);
  for (var i = 0; i < names.length; i++) out[names[i]] = true;
  return out;
}
var IS_GLOBAL_HANDLER = nameSet(GLOBAL_HANDLERS), BODY_TO_WINDOW = nameSet(BODY_WINDOW_HANDLERS);
var RAW = ObjectFreeze(ObjectCreate(null));
/* The markup's elements with handler attributes, in tree order, and how many of them the parser reached. */
var markup = [], markupReached = 0, pendingIds = ObjectCreate(null), reachedIds = ObjectCreate(null);

/* The target whose handler [type] a content attribute of [el] sets: its window for a window
   handler of a body element, or null when [type] names no handler of an element. */
function handlerTarget(el, type) {
  if (tagOf(el) === 'body' && BODY_TO_WINDOW[type]) return global;
  if (MOTION_EVENT[type]) return isNode(el) && isA(el, SVG_PARENTS.N) ? el : null;
  return IS_GLOBAL_HANDLER[type] ? el : null;
}
function handlerState(t, type, make) {
  var all = t.__handlers;
  if (!all) {
    if (!make) return null;
    all = ObjectCreate(null);
    hidden(t, '__handlers', all);
  }
  if (!all[type] && make) all[type] = { __proto__: null, value: null, source: null, entry: null };
  return all[type] || null;
}
/* Sets the handler [type] of [t] to [value], RAW for the content attribute of [source]; null takes it out of the list. */
function setHandler(t, type, value, source) {
  var st = handlerState(t, type, true);
  st.value = value;
  st.source = source;
  var name = MOTION_EVENT[type] || type;
  hearMotion(name);
  if (value === null) {
    if (st.entry) removeEntry(t, name, st.entry);
    st.entry = null;
  } else if (!st.entry) {
    st.entry = { __proto__: null, fn: null, handler: type, capture: false, once: false, passive: false, removed: false };
    var all = listenersOf(t);
    if (name === 'change') watchQuery(t);
    ArrayPush(all[name] || (all[name] = []), st.entry);
  }
}
/* The parser reaches [el]: each handler attribute it has sets its handler. */
function reach(el) {
  var id = el.__id;
  reachedIds[id] = true;
  pendingIds[id] = false;
  var names = plainAttrNames(id);
  for (var i = 0; i < names.length; i++) handlerAttributeChanged(el, names[i], true);
}
/* Reaches [el], unless it is an element of the markup that the parser has yet to reach. A node
   that is no element has no handler attributes, and is marked reached as it is. */
function settle(el) {
  if (!el || !isNode(el) || reachedIds[el.__id] || pendingIds[el.__id]) return;
  if (K.kind(el.__id) === 1) reach(el); else reachedIds[el.__id] = true;
}
/* Settles what sets the handlers of [t]: the body element for the window. */
function settleTarget(t) { settle(t === global ? bodyOf(rootId) : t); }
/* The parser reaches the first [count] elements of the markup with handler attributes. */
function reachMarkup(count) {
  for (; markupReached < count && markupReached < markup.length; markupReached++) {
    var id = markup[markupReached];
    if (pendingIds[id] && !reachedIds[id]) reach(wrap(id));
  }
}
/* The local names of the attributes of [id] in no namespace, in order: those HTML gives a meaning (#545). */
function plainAttrNames(id) {
  var list = K.attrList(id), out = [];
  for (var i = 0; i < list.length; i += 4) if (list[i] === '') ArrayPush(out, list[i + 2]);
  return out;
}
/* A content attribute [name] of [el] in no namespace was set, or removed: a handler attribute sets its handler. */
function attributeChanged(el, name, set) {
  // Setting or removing the nonce attribute sets the element's nonce (HTML, 2.6.3), and setting
  // async ends the forced async of a script element a script made (HTML, 4.12.1).
  if (set && (name === 'id' || name === 'name')) noteNames();
  if (name === 'nonce') WeakMapSet(nonces, el, set ? K.attr(el.__id, 'nonce') : '');
  if (name === 'async' && set) WeakMapSet(forceAsync, el, false);
  // Setting the src of a script element that waited without one prepares it (#935).
  if (set && (name === 'src' || name === 'href') && isScript(el.__id)) prepareScript(el.__id);
  if (name === 'type') inputTypeChanged(el);
  if (name === 'src' && isImageElement(el.__id) && ownerDocId(el.__id) === rootId) {
    var r = MapGet(imageRequests, el.__id);
    if (r === undefined) imageRequest(el.__id); else updateImageData(el.__id, r, true);
  }
  handlerAttributeChanged(el, name, set);
}
function handlerAttributeChanged(el, name, set) {
  if (StringSubstring(name, 0, 2) !== 'on') return;
  var type = StringSubstring(name, 2), t = handlerTarget(el, type);
  if (t) setHandler(t, type, set ? RAW : null, el);
}
/* The current value of the handler [type] of [t]: RAW compiles the attribute of its element, in
   the scopes HTML gives it, which for an element's handler are the document, the element's form
   owner and the element, whose properties name variables of the code. */
function handlerValue(t, type) {
  var st = handlerState(t, type, false), source;
  if (st && st.value !== RAW) return st.value;
  if (st) source = st.source;
  else if (t === global) source = BODY_TO_WINDOW[type] ? bodyOf(rootId) : null;
  else source = isNode(t) && K.kind(t.__id) === 1 && handlerTarget(t, type) === t ? t : null;
  if (!source) return null;
  var key = 'on' + type, code = K.attr(source.__id, key);
  if (code == null) return null;
  if (!source.__compiled) hidden(source, '__compiled', ObjectCreate(null));
  var cached = source.__compiled[key];
  if (cached && cached.code === code) return cached.fn;
  var fn = null;
  try {
    if (t === global) {
      fn = type === 'error' ? new Function('event', 'source', 'lineno', 'colno', 'error', code) : new Function('event', code);
    } else {
      var scoped = new Function('__kiteDocument', '__kiteForm', '__kiteScope',
        'with (__kiteDocument) { with (__kiteForm) { with (__kiteScope) { return function (event) {' + (namespaceOfId(source.__id) === SVG_NS ? 'var evt = event;' : '') + '\n' + code + '\n}; } } }');
      fn = ReflectApply(scoped, null, [document, formScope(formOwnerOf(source)), source]);
    }
  } catch (e) { report(e); }
  source.__compiled[key] = { __proto__: null, code: code, fn: fn };
  return fn;
}
/* The value of [key] along the prototype chain of [t], a getter run on [receiver]: OrdinaryGet of
   ECMAScript, 10.1.8.1, for a proxy's get trap. Reflect.get would do, but that of KiteJS 0.2.0
   answers a key that nothing has with an object of its own, not undefined, and runs a getter on
   [t] alone. */
function receiverGet(t, key, receiver) {
  for (var o = t; o !== null; o = ObjectGetPrototypeOf(o)) {
    var d = ObjectGetOwnPropertyDescriptor(o, key);
    if (d === undefined) continue;
    if (ObjectHasOwn(d, 'value')) return d.value;
    return d.get === undefined ? undefined : ReflectApply(d.get, receiver, []);
  }
  return undefined;
}
/* The fields of the property descriptor [desc] that a defineProperty trap is handed, in an object
   of their own: the engine makes it an ordinary object (ECMAScript, 10.5.6), so a get or a value
   that a book adds to Object.prototype would join it on its way to Reflect.defineProperty. */
function ownDescriptor(desc) {
  var d = { __proto__: null };
  if (ObjectHasOwn(desc, 'value')) d.value = desc.value;
  if (ObjectHasOwn(desc, 'writable')) d.writable = desc.writable;
  if (ObjectHasOwn(desc, 'get')) d.get = desc.get;
  if (ObjectHasOwn(desc, 'set')) d.set = desc.set;
  if (ObjectHasOwn(desc, 'enumerable')) d.enumerable = desc.enumerable;
  if (ObjectHasOwn(desc, 'configurable')) d.configurable = desc.configurable;
  return d;
}
/* Sets a property as an assignment on [receiver] does, its target being [t]. */
function receiverSet(t, key, value, receiver) {
  for (var o = t; o !== null; o = ObjectGetPrototypeOf(o)) {
    var d = ObjectGetOwnPropertyDescriptor(o, key);
    if (d === undefined) continue;
    if (ObjectHasOwn(d, 'value')) {
      if (!d.writable) return false;
      break;
    }
    if (d.set === undefined) return false;
    ReflectApply(d.set, receiver, [value]);
    return true;
  }
  return ReflectSet(t, key, value);
}
/* Whether the engine's with statement binds a name by asking the object whether it has it, as
   an object environment record does (ECMAScript, 9.1.1.2.1), and not by reading it: one that reads
   it finds every name in a form's proxy, which answers undefined for a name it lacks. */
var WITH_ASKS_HAS = (function () {
  var probe = new Proxy(ObjectCreate(null), { __proto__: null, get: function () { return 1; } });
  try { return ReflectApply(new Function('probe', 'outer', 'with (probe) { return outer; }'), null, [probe, 0]) === 0; } catch (e) { return false; }
})();
/* The scope of a handler for its element's form owner [form]: the form, whose controls are named
   properties, or its object alone, without them, on an engine whose with reads every name. */
function formScope(form) {
  if (form === null) return ObjectCreate(null);
  return WITH_ASKS_HAS ? form : WeakMapGet(formTargets, form);
}
var FORM_ASSOCIATED = nameSet(['button', 'fieldset', 'img', 'input', 'object', 'output', 'select', 'textarea']);
function formOwnerOf(el) { return FORM_ASSOCIATED[tagOf(el)] ? formOf(el) : null; }
/* Runs the handler of [t] for [event], as the listener HTML makes of a handler: a value that
   cannot be called does nothing, and an answer of false cancels the event. The window's onerror
   takes the five parts of an error, and cancels it with true (HTML, 8.1.8.1; #1281). */
function runHandler(t, event) {
  var h = handlerValue(t, MOTION_HANDLER[event.type] || event.type), r;
  if (typeof h !== 'function') return;
  if (t === global && event.type === 'error' && isA(event, ErrorEvent)) {
    try { r = ReflectApply(h, t, [event.message, event.filename, event.lineno, event.colno, event.error]); } catch (e) { report(e); return; }
    if (r === true) preventDefaultOf(event);
    return;
  }
  try { r = tracked(ReflectApply(h, t, [event])); } catch (e) { report(e); return; }
  if (r === false) preventDefaultOf(event);
}
/* The IDL attributes of the handlers [types] on [proto], which are the window's for [toWindow]. */
function defineHandlers(proto, types, toWindow) {
  for (var i = 0; i < types.length; i++) defineHandler(proto, types[i], toWindow);
}
function defineHandler(proto, type, toWindow) {
  def(proto, 'on' + type, function () {
    return handlerValue(toWindow ? global : this, type);
  }, function (v) {
    var t = toWindow ? global : this;
    settleTarget(t);
    // An object is kept, callable or not, and anything else is null ([LegacyTreatNonObjectAsNull]).
    setHandler(t, type, v !== null && (typeof v === 'object' || typeof v === 'function') ? v : null, null);
  });
}

"""

/**
 * The `URL` and `URLSearchParams` of [DOM_PRELUDE], of the WHATWG URL Standard (#520), over
 * [WhatwgUrl]: the host parses and serializes, and the list of a `URLSearchParams` lives here.
 */
private const val DOM_PRELUDE_URL: String = """/* ---- URL and URLSearchParams, of the URL Standard (#520) ---- */

/* A value as a WebIDL USVString: a lone surrogate becomes U+FFFD. */
function usv(v) {
  if (typeof v === 'symbol') throw new TypeError('Cannot convert a Symbol value to a string');
  var s = String(v), out = '', from = 0;
  for (var i = 0; i < s.length; i++) {
    var c = StringCharCodeAt(s, i);
    if (c < 0xD800 || c > 0xDFFF) continue;
    if (c <= 0xDBFF && i + 1 < s.length) {
      var d = StringCharCodeAt(s, i + 1);
      if (d >= 0xDC00 && d <= 0xDFFF) { i++; continue; }
    }
    out += StringSubstring(s, from, i) + '�';
    from = i + 1;
  }
  return from ? out + StringSubstring(s, from) : s;
}
/* A WebIDL sequence, from what the iterator of an object gives, each value converted as it
   comes. [method] is the iterator's method where a union has read it already, as WebIDL reads
   it once; the iterator's next is read once too, and each step's done and value as they come. */
function idlSequence(v, convert, what, method) {
  if (v === null || (typeof v !== 'object' && typeof v !== 'function')) throw new TypeError(what + ': The provided value cannot be converted to a sequence.');
  if (method === undefined) method = v[SymbolIterator];
  if (typeof method !== 'function') throw new TypeError(what + ': The object must have a callable @@iterator property.');
  var it = ReflectApply(method, v, []);
  if (it === null || (typeof it !== 'object' && typeof it !== 'function')) throw new TypeError(what + ': The iterator is not an object.');
  var next = it.next, out = [];
  for (;;) {
    var step = ReflectApply(next, it, []);
    if (step === null || (typeof step !== 'object' && typeof step !== 'function')) throw new TypeError(what + ': The iterator result is not an object.');
    if (step.done) return out;
    ArrayPush(out, convert(step.value));
  }
}
/* A string without its first character when that is [c]. */
function withoutLead(s, c) { return StringCharAt(s, 0) === c ? StringSubstring(s, 1) : s; }
/* The name-value pairs of an application/x-www-form-urlencoded string. */
function formList(text) {
  var flat = text == null || text === '' ? [] : K.formParse(text), out = [];
  for (var i = 0; i + 1 < flat.length; i += 2) ArrayPush(out, [flat[i], flat[i + 1]]);
  return out;
}

/* The URL class. Its record is the host's: __parts holds what the host answers of it, as
   href, origin, protocol, username, password, host, hostname, port, pathname, search, hash,
   then the raw query. */
function parseUrl(url, base) { return K.url(usv(url), base === undefined ? null : usv(base)); }
function initUrl(u, parts) {
  hidden(u, '__parts', parts);
  var params = ObjectCreate(SP);
  hidden(params, '__list', formList(parts[11]));
  hidden(params, '__url', u);
  hidden(u, '__params', params);
  return u;
}
function URL(url, base) {
  if (!isA(this, URL)) throw new TypeError("Failed to construct 'URL': Please use the 'new' operator.");
  needArgs(arguments, 1, "Failed to construct 'URL'");
  var parts = parseUrl(url, base);
  if (parts == null) throw new TypeError("Failed to construct 'URL': Invalid URL");
  initUrl(this, parts);
}
var UP = URL.prototype;
function urlOf(u) {
  if (u == null || typeof u !== 'object' || !u.__parts) throw new TypeError('Illegal invocation');
  return u;
}
function setUrlPart(u, name, value) {
  var v = usv(value), parts = K.urlSet(u.__parts[0], name, v);
  if (parts == null) {
    if (name === 'href') throw new TypeError("Failed to set the 'href' property on 'URL': Invalid URL");
    return;
  }
  u.__parts = parts;
  if (name === 'href') u.__params.__list = formList(parts[11]);
  if (name === 'search') u.__params.__list = v === '' ? [] : formList(withoutLead(v, '?'));
}
function urlPart(name, i) {
  def(UP, name, function () { return urlOf(this).__parts[i]; },
    name === 'origin' ? undefined : function (v) { setUrlPart(urlOf(this), name, v); });
}
(function (names) { for (var i = 0; i < names.length; i++) urlPart(names[i], i); })(
  ['href', 'origin', 'protocol', 'username', 'password', 'host', 'hostname', 'port', 'pathname', 'search', 'hash']);
def(UP, 'searchParams', function () { return urlOf(this).__params; });
UP.toJSON = function () { return urlOf(this).__parts[0]; };
UP.toString = function () { return urlOf(this).__parts[0]; };
URL.canParse = function (url, base) {
  needArgs(arguments, 1, "Failed to execute 'canParse' on 'URL'");
  return parseUrl(url, base) != null;
};
URL.parse = function (url, base) {
  needArgs(arguments, 1, "Failed to execute 'parse' on 'URL'");
  var parts = parseUrl(url, base);
  return parts == null ? null : initUrl(ObjectCreate(UP), parts);
};

/* The URLSearchParams class: a list of name-value pairs that writes itself back to the query
   of the URL it belongs to, if any. */
function paramsOf(p) {
  if (p == null || typeof p !== 'object' || !p.__list) throw new TypeError('Illegal invocation');
  return p;
}
function URLSearchParams(init) {
  var what = "Failed to construct 'URLSearchParams'";
  if (!isA(this, URLSearchParams)) throw new TypeError(what + ": Please use the 'new' operator.");
  var out = [];
  if (init !== null && (typeof init === 'object' || typeof init === 'function')) {
    var method = init[SymbolIterator];
    if (method != null) {
      /* A sequence of sequences, converted whole before the pairs are checked. */
      var pairs = idlSequence(init, function (pair) { return idlSequence(pair, usv, what); }, what, method);
      for (var p = 0; p < pairs.length; p++) {
        if (pairs[p].length !== 2) throw new TypeError(what + ': Sequence initializer must only contain pair elements');
        ArrayPush(out, pairs[p]);
      }
    } else {
      /* A WebIDL record: two keys that are one scalar value string keep the place of the
         first and the value of the last. */
      var keys = ReflectOwnKeys(init), at = new Map();
      for (var i = 0; i < keys.length; i++) {
        var d = ObjectGetOwnPropertyDescriptor(init, keys[i]);
        if (!d || !d.enumerable) continue;
        var key = usv(keys[i]), value = usv(init[keys[i]]);
        if (MapHas(at, key)) out[MapGet(at, key)][1] = value;
        else { MapSet(at, key, out.length); ArrayPush(out, [key, value]); }
      }
    }
  } else if (init !== undefined) {
    out = formList(withoutLead(usv(init), '?'));
  }
  hidden(this, '__list', out);
  hidden(this, '__url', null);
}
var SP = URLSearchParams.prototype;
function serializeParams(pairs) {
  var flat = [];
  for (var i = 0; i < pairs.length; i++) ArrayPush(flat, pairs[i][0], pairs[i][1]);
  return K.formSerialize(flat);
}
/* The update steps: the URL's query becomes the serialized list, or null when that is empty. */
function updateParams(p) {
  var u = p.__url;
  if (!u) return;
  var parts = K.urlSet(u.__parts[0], 'query', serializeParams(p.__list));
  if (parts != null) u.__parts = parts;
}
SP.append = function (name, value) {
  needArgs(arguments, 2, "Failed to execute 'append' on 'URLSearchParams'");
  var p = paramsOf(this);
  ArrayPush(p.__list, [usv(name), usv(value)]);
  updateParams(p);
};
SP['delete'] = function (name, value) {
  needArgs(arguments, 1, "Failed to execute 'delete' on 'URLSearchParams'");
  var p = paramsOf(this), n = usv(name), v = value === undefined ? undefined : usv(value);
  p.__list = listFilter(p.__list, function (e) { return !(e[0] === n && (v === undefined || e[1] === v)); });
  updateParams(p);
};
SP.get = function (name) {
  needArgs(arguments, 1, "Failed to execute 'get' on 'URLSearchParams'");
  var pairs = paramsOf(this).__list, n = usv(name);
  for (var i = 0; i < pairs.length; i++) if (pairs[i][0] === n) return pairs[i][1];
  return null;
};
SP.getAll = function (name) {
  needArgs(arguments, 1, "Failed to execute 'getAll' on 'URLSearchParams'");
  var pairs = paramsOf(this).__list, n = usv(name), out = [];
  for (var i = 0; i < pairs.length; i++) if (pairs[i][0] === n) ArrayPush(out, pairs[i][1]);
  return out;
};
SP.has = function (name, value) {
  needArgs(arguments, 1, "Failed to execute 'has' on 'URLSearchParams'");
  var pairs = paramsOf(this).__list, n = usv(name), v = value === undefined ? undefined : usv(value);
  for (var i = 0; i < pairs.length; i++) if (pairs[i][0] === n && (v === undefined || pairs[i][1] === v)) return true;
  return false;
};
SP.set = function (name, value) {
  needArgs(arguments, 2, "Failed to execute 'set' on 'URLSearchParams'");
  var p = paramsOf(this), n = usv(name), v = usv(value), found = false;
  p.__list = listFilter(p.__list, function (e) {
    if (e[0] !== n) return true;
    if (found) return false;
    found = true;
    e[1] = v;
    return true;
  });
  if (!found) ArrayPush(p.__list, [n, v]);
  updateParams(p);
};
/* A stable sort by name, in code units: an insertion sort, which keeps equal names in place. */
SP.sort = function () {
  var p = paramsOf(this), pairs = listSlice(p.__list);
  for (var i = 1; i < pairs.length; i++) {
    var e = pairs[i], j = i - 1;
    for (; j >= 0 && pairs[j][0] > e[0]; j--) pairs[j + 1] = pairs[j];
    pairs[j + 1] = e;
  }
  p.__list = pairs;
  updateParams(p);
};
SP.toString = function () { return serializeParams(paramsOf(this).__list); };
def(SP, 'size', function () { return paramsOf(this).__list.length; });
SP.forEach = function (callback, thisArg) {
  needArgs(arguments, 1, "Failed to execute 'forEach' on 'URLSearchParams'");
  if (typeof callback !== 'function') throw new TypeError("Failed to execute 'forEach' on 'URLSearchParams': The callback provided as parameter 1 is not a function.");
  var p = paramsOf(this);
  for (var i = 0; i < p.__list.length; i++) ReflectApply(callback, thisArg, [p.__list[i][1], p.__list[i][0], p]);
};
/* The iterators of a pair iterable, live over the list as WebIDL's are. */
function ParamsIterator(p, kind) { hidden(this, '__p', p); hidden(this, '__kind', kind); hidden(this, '__at', 0); }
ParamsIterator.prototype = ObjectCreate(IteratorPrototype);
hidden(ParamsIterator.prototype, 'next', function () {
  var pairs = this.__p.__list;
  if (this.__at >= pairs.length) return { value: undefined, done: true };
  var e = pairs[this.__at++];
  return { value: this.__kind === 'keys' ? e[0] : this.__kind === 'values' ? e[1] : [e[0], e[1]], done: false };
});
SP.entries = function () { return new ParamsIterator(paramsOf(this), 'entries'); };
SP.keys = function () { return new ParamsIterator(paramsOf(this), 'keys'); };
SP.values = function () { return new ParamsIterator(paramsOf(this), 'values'); };
hidden(SP, SymbolIterator, SP.entries);
if (SymbolToStringTag) {
  ObjectDefineProperty(UP, SymbolToStringTag, { __proto__: null, value: 'URL', configurable: true });
  ObjectDefineProperty(SP, SymbolToStringTag, { __proto__: null, value: 'URLSearchParams', configurable: true });
  ObjectDefineProperty(ParamsIterator.prototype, SymbolToStringTag, { __proto__: null, value: 'URLSearchParams Iterator', configurable: true });
}
defineInterface(URL, 'URL', null, 1);
defineInterface(URLSearchParams, 'URLSearchParams', null, 0);
"""

/**
 * The part of [DOM_PRELUDE] for bytes and text: TextEncoder, TextDecoder, atob and btoa.
 */
private const val DOM_PRELUDE_ENCODING: String = """/* ---- TextEncoder and TextDecoder of the Encoding Standard, atob and btoa of HTML (#532) ---- */

/* A WebIDL dictionary argument: undefined and null are empty, and anything else must be an object. */
function idlDictionary(v, what, type) {
  if (v === undefined || v === null) return { __proto__: null };
  if (typeof v !== 'object' && typeof v !== 'function') throw new TypeError(what + ": The provided value is not of type '" + type + "'.");
  return v;
}
/* True when [v] has the internal slots that the byteLength getter [length] reads, as WebIDL
   tells a buffer. */
function isBuffer(v, length) {
  if (!length || v === null || typeof v !== 'object') return false;
  try { length(v); return true; } catch (e) { return false; }
}
/* A Uint8Array over the bytes of a WebIDL AllowSharedBufferSource, or null for any other value.
   A detached buffer holds no bytes. */
function bufferView(v) {
  try {
    if (ArrayBufferIsView(v)) {
      if (TypedArrayTag(v) === undefined) return new Uint8Array(DataViewBuffer(v), DataViewByteOffset(v), DataViewByteLength(v));
      return new Uint8Array(TypedArrayBuffer(v), TypedArrayByteOffset(v), TypedArrayByteLength(v));
    }
    if (isBuffer(v, ArrayBufferByteLength) || isBuffer(v, SharedArrayBufferByteLength)) return new Uint8Array(v);
  } catch (e) {
    return new Uint8Array(0);
  }
  return null;
}
/* The bytes of [view] from [from] to [to] in a Uint8Array of their own. A typed array's slice
   would make it through the species of the view's constructor. */
function bytesCopy(view, from, to) {
  var out = new Uint8Array(to - from);
  TypedArraySet(out, bytesView(view, from, to));
  return out;
}
/* A Uint8Array over the bytes of [view] from [from] to [to], as subarray gives it without the
   species of the view's constructor. */
function bytesView(view, from, to) {
  return new Uint8Array(TypedArrayBuffer(view), TypedArrayByteOffset(view) + from, to - from);
}
/* Bytes as a string with a code unit for each byte, as readAsBinaryString and a message give them. */
function byteString(view) {
  var out = '';
  for (var i = 0, n = TypedArrayLength(view); i < n; i += 8192) {
    var codes = [], end = MathMin(n, i + 8192);
    for (var j = i; j < end; j++) codes[j - i] = view[j];
    out += ReflectApply(StringFromCharCode, null, codes);
  }
  return out;
}
/* The bytes of a string that byteString made. */
function bytesOf(s) {
  var out = new Uint8Array(s.length);
  for (var i = 0; i < s.length; i++) out[i] = StringCharCodeAt(s, i);
  return out;
}

/* TextDecoder. Its decoder lives in the host, which hands back the state it keeps between two
   calls of a stream; that state, the encoding and the options live in a weak map. */
var textDecoders = new WeakMap();
function textDecoderOf(d) {
  var data = WeakMapGet(textDecoders, d);
  if (data === undefined) throw new TypeError('Illegal invocation');
  return data;
}
function TextDecoder() {
  if (!isA(this, TextDecoder) || WeakMapHas(textDecoders, this)) throw new TypeError("Failed to construct 'TextDecoder': Please use the 'new' operator.");
  var label = arguments.length > 0 && arguments[0] !== undefined ? domString(arguments[0]) : 'utf-8';
  // The members of a dictionary are read in lexicographic order.
  var options = idlDictionary(arguments[1], "Failed to construct 'TextDecoder'", 'TextDecoderOptions');
  var fatal = !!options.fatal;
  var ignoreBOM = !!options.ignoreBOM;
  var encoding = K.encoding(label);
  if (encoding == null || encoding === 'replacement') {
    throw new RangeError("Failed to construct 'TextDecoder': The encoding label provided ('" + label + "') is invalid.");
  }
  WeakMapSet(textDecoders, this, { encoding: encoding, fatal: fatal, ignoreBOM: ignoreBOM, state: null, doNotFlush: false });
}
interfaceProto(TextDecoder, {}, 'TextDecoder');
def(TextDecoder.prototype, 'encoding', function () { return StringToLowerCase(textDecoderOf(this).encoding); });
def(TextDecoder.prototype, 'fatal', function () { return textDecoderOf(this).fatal; });
def(TextDecoder.prototype, 'ignoreBOM', function () { return textDecoderOf(this).ignoreBOM; });
/* The input is converted before the options and its bytes copied after them, as WebIDL and the
   method's steps order it, so a getter of the options that detaches the buffer empties it. */
TextDecoder.prototype.decode = function () {
  var d = textDecoderOf(this), input = arguments[0], view = null;
  if (input !== undefined) {
    view = bufferView(input);
    if (view === null) throw new TypeError("Failed to execute 'decode' on 'TextDecoder': The provided value is not of type '(ArrayBuffer or ArrayBufferView)'.");
  }
  var stream = !!idlDictionary(arguments[1], "Failed to execute 'decode' on 'TextDecoder'", 'TextDecodeOptions').stream;
  if (!d.doNotFlush) d.state = null;
  d.doNotFlush = stream;
  var result = K.decode(d.encoding, d.fatal, d.ignoreBOM, d.state, view, !stream);
  d.state = listSlice(result, 1);
  if (result[0] == null) {
    // A fatal error drops the bytes after it, as browsers do; ISO-2022-JP alone keeps the mode it switched to.
    if (d.encoding !== 'ISO-2022-JP') d.state = null;
    throw new TypeError("Failed to execute 'decode' on 'TextDecoder': The encoded data was not valid.");
  }
  return result[0];
};

/* TextEncoder, which encodes UTF-8 alone. */
var textEncoders = new WeakMap();
function textEncoderOf(e) {
  if (!WeakMapHas(textEncoders, e)) throw new TypeError('Illegal invocation');
}
function TextEncoder() {
  if (!isA(this, TextEncoder) || WeakMapHas(textEncoders, this)) throw new TypeError("Failed to construct 'TextEncoder': Please use the 'new' operator.");
  WeakMapSet(textEncoders, this, true);
}
interfaceProto(TextEncoder, {}, 'TextEncoder');
def(TextEncoder.prototype, 'encoding', function () { textEncoderOf(this); return 'utf-8'; });
TextEncoder.prototype.encode = function () {
  textEncoderOf(this);
  var input = arguments[0];
  return K.encode(input === undefined ? '' : usv(input));
};
TextEncoder.prototype.encodeInto = function (source, destination) {
  textEncoderOf(this);
  needArgs(arguments, 2, "Failed to execute 'encodeInto' on 'TextEncoder'");
  var text = usv(source);
  if (TypedArrayTag(destination) !== 'Uint8Array') {
    throw new TypeError("Failed to execute 'encodeInto' on 'TextEncoder': parameter 2 is not of type 'Uint8Array'.");
  }
  var result = K.encodeInto(text, TypedArrayLength(destination)), bytes = result[1];
  var written = TypedArrayLength(bytes);
  // A detached destination has room for nothing, and set would throw where nothing is written.
  if (written > 0) TypedArraySet(destination, bytes);
  return { read: result[0], written: written };
};

/* atob and btoa, of the HTML Standard: forgiving base64 between bytes and a string of them. */
function atob(data) {
  needArgs(arguments, 1, "Failed to execute 'atob' on 'Window'");
  var out = K.atob(domString(data));
  if (out == null) throw new DOMException("Failed to execute 'atob' on 'Window': The string to be decoded is not correctly encoded.", 'InvalidCharacterError');
  return out;
}
function btoa(data) {
  needArgs(arguments, 1, "Failed to execute 'btoa' on 'Window'");
  var out = K.btoa(domString(data));
  if (out == null) throw new DOMException("Failed to execute 'btoa' on 'Window': The string to be encoded contains characters outside of the Latin1 range.", 'InvalidCharacterError');
  return out;
}
"""

/**
 * The part of [DOM_PRELUDE] for files: Blob, File, FileReader, ProgressEvent and blob URLs.
 */
private const val DOM_PRELUDE_FILE: String = """/* ---- Blob, File, FileReader and blob URLs, of the File API (#533) ---- */

/* A blob's bytes and type live in a weak map that the methods read, so no script reaches them,
   and a blob never changes; a file's name and time live in another. */
var blobs = new WeakMap();
var files = new WeakMap();
function blobOf(b, what) {
  var data = WeakMapGet(blobs, b);
  if (data === undefined) throw new TypeError(what ? what + ": parameter 1 is not of type 'Blob'." : 'Illegal invocation');
  return data;
}
/* A BlobPart, a union of a buffer or a view, a Blob and a USVString: the bytes of a blob or a
   view over those of a buffer, which the constructor copies once every argument is converted,
   or else a string. */
function blobPart(v) {
  if (v !== null && typeof v === 'object') {
    var data = WeakMapGet(blobs, v);
    if (data !== undefined) return data.bytes;
    if (isBuffer(v, ArrayBufferByteLength) || ArrayBufferIsView(v)) return bufferView(v);
  }
  return usv(v);
}
/* The members of a BlobPropertyBag, in the lexicographic order WebIDL reads them in. */
function blobOptions(v, what) {
  var bag = idlDictionary(v, what, 'BlobPropertyBag');
  var endings = bag.endings;
  endings = endings === undefined ? 'transparent' : domString(endings);
  if (endings !== 'transparent' && endings !== 'native') {
    throw new TypeError(what + ": The provided value '" + endings + "' is not a valid enum value of type EndingType.");
  }
  var type = bag.type;
  return { bag: bag, endings: endings, type: type === undefined ? '' : domString(type) };
}
/* A blob's type: printable ASCII in lower case, or else empty. */
function blobType(t) {
  return RegExpTest(RE_PRINTABLE, t) ? StringToLowerCase(t) : '';
}
/* The bytes of the parts, joined: a string as UTF-8, its line breaks made the platform's own
   for endings "native". The reading system is its own platform, a line feed on every host. */
function joinParts(parts, endings) {
  var chunks = [], total = 0;
  for (var i = 0; i < parts.length; i++) {
    var p = parts[i];
    if (typeof p === 'string') p = K.encode(endings === 'native' ? RegExpReplace(RE_CRLF, p, '\n') : p);
    ArrayPush(chunks, p);
    total += TypedArrayLength(p);
  }
  var out = new Uint8Array(total), at = 0;
  for (var j = 0; j < chunks.length; j++) { TypedArraySet(out, chunks[j], at); at += TypedArrayLength(chunks[j]); }
  return out;
}
/* The whole of [bytes] in an ArrayBuffer of its own. */
function bufferOf(bytes) { return TypedArrayBuffer(bytesCopy(bytes, 0, TypedArrayLength(bytes))); }
/* A WebIDL [Clamp] long long: NaN is 0, and the rest is clamped and rounds half to even. */
function clampLongLong(v) {
  var x = +v;
  if (x !== x) return 0;
  x = MathMin(MathMax(x, -9223372036854775808), 9223372036854775807);
  var f = MathFloor(x), d = x - f;
  return d > 0.5 || (d === 0.5 && f % 2 !== 0) ? f + 1 : f;
}
/* A WebIDL long long: NaN and the infinities are 0, and the rest truncates toward zero and wraps. */
function longLong(v) {
  var x = +v;
  if (x !== x || x === Infinity || x === -Infinity) return 0;
  x = (x < 0 ? MathCeil(x) : MathFloor(x)) % 18446744073709551616;
  if (x >= 9223372036854775808) x -= 18446744073709551616;
  else if (x < -9223372036854775808) x += 18446744073709551616;
  return x;
}

function Blob() {
  if (!isA(this, Blob) || WeakMapHas(blobs, this)) {
    throw new TypeError("Failed to construct 'Blob': Please use the 'new' operator, this DOM object constructor cannot be called as a function.");
  }
  var what = "Failed to construct 'Blob'";
  var parts = arguments.length > 0 && arguments[0] !== undefined ? idlSequence(arguments[0], blobPart, what) : [];
  var options = blobOptions(arguments[1], what);
  WeakMapSet(blobs, this, { bytes: joinParts(parts, options.endings), type: blobType(options.type) });
}
interfaceProto(Blob, {}, 'Blob');
def(Blob.prototype, 'size', function () { return TypedArrayLength(blobOf(this).bytes); });
def(Blob.prototype, 'type', function () { return blobOf(this).type; });
Blob.prototype.slice = function (start, end, contentType) {
  var data = blobOf(this), size = TypedArrayLength(data.bytes);
  var from = start === undefined ? 0 : clampLongLong(start);
  var to = end === undefined ? size : clampLongLong(end);
  var type = contentType === undefined ? '' : blobType(domString(contentType));
  from = from < 0 ? MathMax(size + from, 0) : MathMin(from, size);
  to = to < 0 ? MathMax(size + to, 0) : MathMin(to, size);
  var out = ObjectCreate(Blob.prototype);
  WeakMapSet(blobs, out, { bytes: bytesView(data.bytes, from, MathMax(from, to)), type: type });
  return out;
};
/* What text(), arrayBuffer() and bytes() answer: a promise that a task of the event loop
   fulfils, as a browser reads the blob's stream in parallel and queues a task with its bytes. */
function readBlob(self, packageBytes) {
  var data;
  try { data = blobOf(self); } catch (e) { return tracked(rejected(e)); }
  return new Promise(function (resolve) {
    queueTask(function* () { resolve(packageBytes(data.bytes)); });
  });
}
function utf8Text(bytes) { return K.decode('UTF-8', false, false, null, bytes, true)[0]; }
Blob.prototype.text = function () { return readBlob(this, utf8Text); };
Blob.prototype.arrayBuffer = function () { return readBlob(this, bufferOf); };
Blob.prototype.bytes = function () { return readBlob(this, function (bytes) { return bytesCopy(bytes, 0, TypedArrayLength(bytes)); }); };

/* File: a Blob with a name and a time. Its options read lastModified after the members of a
   BlobPropertyBag, as WebIDL reads an inherited dictionary's members first. */
function File(fileBits, fileName) {
  if (!isA(this, File) || WeakMapHas(blobs, this)) {
    throw new TypeError("Failed to construct 'File': Please use the 'new' operator, this DOM object constructor cannot be called as a function.");
  }
  var what = "Failed to construct 'File'";
  needArgs(arguments, 2, what);
  var parts = idlSequence(fileBits, blobPart, what);
  var name = usv(fileName);
  var options = blobOptions(arguments[2], what);
  var lastModified = options.bag.lastModified;
  lastModified = lastModified === undefined ? DateNow() : longLong(lastModified);
  WeakMapSet(blobs, this, { bytes: joinParts(parts, options.endings), type: blobType(options.type) });
  WeakMapSet(files, this, { name: name, lastModified: lastModified });
}
function fileOf(f) {
  var data = WeakMapGet(files, f);
  if (data === undefined) throw new TypeError('Illegal invocation');
  return data;
}
ObjectSetPrototypeOf(File, Blob);
interfaceProto(File, ObjectCreate(Blob.prototype), 'File');
def(File.prototype, 'name', function () { return fileOf(this).name; });
def(File.prototype, 'lastModified', function () { return fileOf(this).lastModified; });
def(File.prototype, 'webkitRelativePath', function () { fileOf(this); return ''; });

/* ProgressEvent, of XMLHttpRequest, which a FileReader fires. */
function progressNumber(v) {
  if (v === undefined) return 0;
  var x = +v;
  if (x !== x || x === Infinity || x === -Infinity) throw new TypeError('The provided double value is non-finite.');
  return x;
}
var ProgressEvent = subEvent(Event, 'ProgressEvent', function (init) {
  this.lengthComputable = !!init.lengthComputable;
  this.loaded = progressNumber(init.loaded);
  this.total = progressNumber(init.total);
});

/* FileReader. Its state lives in a weak map. A read queues each of its events in a task of its
   own, as the File API reads a blob's stream in parallel: loadstart, then progress once the
   bytes are read, where there are any, then load and loadend. abort() takes the read's tasks
   that have not run off the queue. */
var readers = new WeakMap();
function readerOf(r) {
  var s = WeakMapGet(readers, r);
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
function FileReader() {
  if (!isA(this, FileReader) || WeakMapHas(readers, this)) {
    throw new TypeError("Failed to construct 'FileReader': Please use the 'new' operator, this DOM object constructor cannot be called as a function.");
  }
  WeakMapSet(readers, this, { state: 0, result: null, error: null, read: 0, loaded: 0, total: 0 });
}
ObjectSetPrototypeOf(FileReader, EventTarget);
interfaceProto(FileReader, ObjectCreate(EventTarget.prototype), 'FileReader');
(function (names) {
  for (var i = 0; i < names.length; i++) {
    ObjectDefineProperty(FileReader, names[i], { __proto__: null, value: i, enumerable: true });
    ObjectDefineProperty(FileReader.prototype, names[i], { __proto__: null, value: i, enumerable: true });
  }
})(['EMPTY', 'LOADING', 'DONE']);
def(FileReader.prototype, 'readyState', function () { return readerOf(this).state; });
def(FileReader.prototype, 'result', function () { return readerOf(this).result; });
def(FileReader.prototype, 'error', function () { return readerOf(this).error; });
defineHandlers(FileReader.prototype, ['loadstart', 'progress', 'load', 'abort', 'error', 'loadend']);
function progressOf(type, s) {
  var e = new ProgressEvent(type, { __proto__: null, lengthComputable: true, loaded: s.loaded, total: s.total });
  trustEvent(e);
  return e;
}
/* The result of a read: the bytes as the method packages them. */
function packageData(data, kind, label) {
  var bytes = data.bytes;
  if (kind === 'buffer') return bufferOf(bytes);
  if (kind === 'binary') return byteString(bytes);
  if (kind === 'text') return K.blobText(bytes, label === undefined ? null : label, data.type);
  return 'data:' + (data.type || 'application/octet-stream') + ';base64,' + K.base64(bytes);
}
function startRead(reader, args, kind, method) {
  var s = readerOf(reader);
  var what = "Failed to execute '" + method + "' on 'FileReader'";
  needArgs(args, 1, what);
  var data = blobOf(args[0], what);
  var label = kind === 'text' && args[1] !== undefined ? domString(args[1]) : undefined;
  if (s.state === 1) throw new DOMException(what + ': The object is already busy reading Blobs.', 'InvalidStateError');
  s.state = 1;
  s.result = null;
  s.error = null;
  s.loaded = 0;
  s.total = TypedArrayLength(data.bytes);
  var read = ++s.read;
  function task(steps) {
    var t = function* () { if (s.read === read) for (var g = steps(); !GeneratorNext(g).done;) yield; };
    t.owner = s;
    queueTask(t);
  }
  function fire(type) { return dispatchSteps(reader, progressOf(type, s)); }
  task(function* () { for (var g = fire('loadstart'); !GeneratorNext(g).done;) yield; });
  if (s.total > 0) task(function* () { s.loaded = s.total; for (var g = fire('progress'); !GeneratorNext(g).done;) yield; });
  task(function* () {
    s.loaded = s.total;
    s.state = 2;
    s.result = packageData(data, kind, label);
    for (var g = fire('load'); !GeneratorNext(g).done;) yield;
    if (s.state !== 1) for (var h = fire('loadend'); !GeneratorNext(h).done;) yield;
  });
}
FileReader.prototype.readAsArrayBuffer = function (blob) { startRead(this, arguments, 'buffer', 'readAsArrayBuffer'); };
FileReader.prototype.readAsBinaryString = function (blob) { startRead(this, arguments, 'binary', 'readAsBinaryString'); };
FileReader.prototype.readAsText = function (blob) { startRead(this, arguments, 'text', 'readAsText'); };
FileReader.prototype.readAsDataURL = function (blob) { startRead(this, arguments, 'dataurl', 'readAsDataURL'); };
FileReader.prototype.abort = function () {
  var s = readerOf(this);
  if (s.state !== 1) {
    s.result = null;
    return;
  }
  s.state = 2;
  s.result = null;
  s.read++;
  dropTasks(s);
  dispatch(this, progressOf('abort', s));
  if (s.state !== 1) dispatch(this, progressOf('loadend', s));
};

/* Blob URLs. The store is the book's, on the host, so the reader loads a blob URL that an image,
   a style sheet or a font names as it loads a file of the book. */
URL.createObjectURL = function (obj) {
  var what = "Failed to execute 'createObjectURL' on 'URL'";
  needArgs(arguments, 1, what);
  var data = blobOf(obj, what);
  return K.blobUrl(data.bytes, data.type);
};
URL.revokeObjectURL = function (url) {
  needArgs(arguments, 1, "Failed to execute 'revokeObjectURL' on 'URL'");
  K.revokeBlobUrl(usv(url));
};
"""

/**
 * The rest of [DOM_PRELUDE]: activation, the document, the window and what the host calls.
 */
private const val DOM_PRELUDE_TAIL: String = """/* ---- activation: what a click does once its listeners ran ---- */

function fireEvent(target, event) { return dispatch(target, event); }
function control(el) {
  for (var t = el.__id; t != null && K.kind(t) === 1; t = K.parent(t)) {
    var tag = K.tag(t);
    if (tag === 'input' || tag === 'button' || tag === 'select' || tag === 'textarea' || tag === 'summary') return wrap(t);
    if (tag === 'label') return wrap(t);
    if (tag === 'a' && hrefOf(t) != null) return wrap(t);
  }
  return null;
}
/**
 * A click on [target], with the activation of the control it lands in: a check box or a radio
 * button changes before the listeners run and changes back when one cancels the click, then
 * reports `input` and `change`; a label clicks its control; a summary opens its details; a
 * submit button submits its form. A link opens only for a [synthetic] click, since the viewer
 * follows the links of a reader's tap itself. The steps read the controls' state and run the
 * DOM's own click, as a browser's activation behavior does, whatever a script made of the
 * properties and methods of the elements. A click that a script [dispatched] reaches the
 * listeners of a disabled control too, which it does not activate, and one that does not
 * bubble activates its target alone.
 */
function* activateSteps(target, click, trusted, dispatched) {
  var c = isNode(target) && K.kind(target.__id) === 1 ? control(target) : null;
  if (dispatched && c !== target && !eventState(click).bubbles) c = null;
  var tag = c ? K.tag(c.__id) : '';
  if ((tag === 'input' || tag === 'button' || tag === 'select' || tag === 'textarea') && disabledOf(c)) {
    if (!dispatched) return false;
    c = null;
    tag = '';
  }
  var undo = null;
  if (tag === 'input' && (inputType(c) === 'checkbox' || inputType(c) === 'radio')) {
    var was = checkedOf(c), group = [];
    if (inputType(c) === 'radio') {
      group = radioGroup(c);
      setChecked(c, true);
    } else {
      setChecked(c, !was);
    }
    undo = function () { setChecked(c, was); for (var j = 0; j < group.length; j++) setChecked(group[j], true); };
  }
  trustEvent(click, trusted);
  var g = dispatchSteps(target, click), r;
  while (!(r = GeneratorNext(g)).done) yield;
  if (!r.value) { if (undo) undo(); return true; }
  if (undo) {
    for (var a = dispatchSteps(c, new InputEvent('input', { __proto__: null, bubbles: true })); !GeneratorNext(a).done;) yield;
    for (var b = dispatchSteps(c, new Event('change', { __proto__: null, bubbles: true })); !GeneratorNext(b).done;) yield;
  } else if (tag === 'label') {
    var labelled = labelControl(c);
    if (labelled && labelled !== target && !isInclusiveAncestor(labelled.__id, target.__id)) {
      for (var l = clickSteps(labelled); !GeneratorNext(l).done;) yield;
    }
  } else if (tag === 'summary') {
    var details = K.parent(c.__id);
    if (details != null && K.kind(details) === 1 && K.tag(details) === 'details' && queryFirst(details, 'summary') === c.__id) {
      if (K.attr(details, 'open') != null) K.removeAttr(details, 'open'); else K.setAttr(details, 'open', '');
      for (var t = dispatchSteps(wrap(details), new Event('toggle')); !GeneratorNext(t).done;) yield;
    }
  } else if ((tag === 'button' || tag === 'input') && formOf(c) && isSubmitButton(c.__id)) {
    for (var s = submitSteps(formOf(c), c); !GeneratorNext(s).done;) yield;
  } else if (tag === 'button' && formOf(c) && buttonType(c) === 'reset') {
    for (var e = resetSteps(formOf(c)); !GeneratorNext(e).done;) yield;
  } else if (tag === 'a' && !trusted) {
    var from = K.navigate(hrefOf(c.__id));
    if (from != null) for (var h = fragmentSteps(from); !GeneratorNext(h).done;) yield;
  }
  return false;
}
function activate(target, click, trusted) { return drain(activateSteps(target, click, trusted)); }

/* ---- the document ---- */

/* Document, of the DOM Standard, 4.5, which a script may construct, and XMLDocument and
   HTMLDocument, which it may not. The chapter is an HTMLDocument when it was served as text/html
   and an XMLDocument when served as XHTML, as a browser makes them (#541). */
var documentProtos = new Map();
/* Records the document [id] that a script made, of the interface whose prototype is [proto]. */
function madeDocument(id, proto, html, contentType) {
  MapSet(documentProtos, id, proto);
  MapSet(madeDocuments, id, { __proto__: null, html: html, contentType: contentType });
  madeDocumentCount++;
  return wrap(id);
}
function Document() {
  needNew(this, Document, 'Document', isNode);
  return madeDocument(K.createDocument(), ObjectGetPrototypeOf(this), false, 'application/xml');
}
ParentNode(Document.prototype, 'Document');
defineHandlers(Document.prototype, GLOBAL_HANDLERS);
defineHandlers(Document.prototype, ['readystatechange', 'visibilitychange']);
/* The first child of [parent] that is an HTML element named [local], as an id, or null. */
function childByTag(parent, local) {
  if (parent == null) return null;
  var c = elementIds(parent);
  for (var i = 0; i < c.length; i++) if (isHtml(c[i], local)) return c[i];
  return null;
}
function documentElementId(doc) { var c = K.child(doc, false, true); return c == null ? null : c; }
/* The html element of a document, as an id: its document element when that is one. */
function htmlElementOf(doc) { var e = documentElementId(doc); return e != null && isHtml(e, 'html') ? e : null; }
function headOf(doc) { return wrap(childByTag(htmlElementOf(doc), 'head')); }
function bodyOf(doc) {
  var html = htmlElementOf(doc), c = html == null ? [] : elementIds(html);
  for (var i = 0; i < c.length; i++) if (isHtml(c[i], 'body') || isHtml(c[i], 'frameset')) return wrap(c[i]);
  return null;
}
/* The node [id] that the document [docId] made, which is that document's until a tree holds it. */
function madeBy(docId, id) {
  if (docId !== rootId) MapSet(nodeDocuments, id, docId);
  var node = wrap(id);
  // A script element that the parser did not make runs as if async until its async is set (HTML, 4.12.1).
  if (K.kind(id) === 1 && isScript(id)) { WeakMapSet(forceAsync, node, true); scriptsMade++; }
  return node;
}
def(Document.prototype, 'documentElement', function () { return wrap(documentElementId(idOf(this))); });
/* The document element when it is an svg (SVG 2, 5.11.1). */
def(Document.prototype, 'rootElement', function () {
  var id = documentElementId(idOf(this)), n = id == null ? null : nameOf(id);
  return n !== null && n.ns === SVG_NS && n.local === 'svg' ? wrap(id) : null;
});
def(Document.prototype, 'head', function () { return headOf(idOf(this)); });
def(Document.prototype, 'body', function () { return bodyOf(idOf(this)); });
def(Document.prototype, 'title', function () {
  var t = queryFirst(idOf(this), 'title');
  return t == null ? '' : StringTrim(RegExpReplace(RE_WHITESPACE_RUN, K.text(t), ' '));
}, function (v) {
  var id = idOf(this), t = queryFirst(id, 'title');
  if (t == null) {
    var h = childByTag(htmlElementOf(id), 'head');
    if (h == null) return;
    t = htmlElementId('title');
    check(K.insert(h, t, null), 'title');
  }
  K.setText(t, domString(v));
});
def(Document.prototype, 'dir', function () {
  var html = htmlElementOf(idOf(this));
  return html == null ? '' : enumState(ENUMS.dir, K.attr(html, 'dir'));
}, function (v) { var html = htmlElementOf(idOf(this)); if (html != null) setAttr(wrap(html), 'dir', domString(v)); });
/* The colors of the body element that a document reflects, of HTML, 16.3.6. */
(function (pairs) {
  for (var i = 0; i < pairs.length; i += 2) (function (prop, attr) {
    def(Document.prototype, prop, function () {
      var body = bodyOf(idOf(this)), v = body === null || !isHtml(body.__id, 'body') ? null : K.attr(body.__id, attr);
      return v == null ? '' : v;
    }, function (v) {
      var body = bodyOf(idOf(this));
      if (body !== null && isHtml(body.__id, 'body')) setAttr(body, attr, v === null ? '' : domString(v));
    });
  })(pairs[i], pairs[i + 1]);
})(['fgColor', 'text', 'linkColor', 'link', 'vlinkColor', 'vlink', 'alinkColor', 'alink', 'bgColor', 'bgcolor']);
def(Document.prototype, 'readyState', function () { return this.__ready || 'loading'; });
def(Document.prototype, 'defaultView', function () { return idOf(this) === rootId ? global : null; });
def(Document.prototype, 'location', function () { return idOf(this) === rootId ? location : null; }, function (v) { if (idOf(this) === rootId) navigate(v); });
def(Document.prototype, 'URL', function () { return idOf(this) === rootId ? K.location() : 'about:blank'; });
def(Document.prototype, 'documentURI', function () { return idOf(this) === rootId ? K.location() : 'about:blank'; });
def(Document.prototype, 'domain', function () { idOf(this); return originHost; }, function () { idOf(this); });
def(Document.prototype, 'referrer', function () { idOf(this); return ''; });
def(Document.prototype, 'lastModified', function () { idOf(this); return '01/01/1970 00:00:00'; });
function utf8() { idOf(this); return 'UTF-8'; }
def(Document.prototype, 'characterSet', utf8);
def(Document.prototype, 'charset', utf8);
def(Document.prototype, 'inputEncoding', utf8);
def(Document.prototype, 'contentType', function () { return documentContentType(idOf(this)); });
// The mode that the document type, or its lack, set when an HTML parser made the document (#546).
def(Document.prototype, 'compatMode', function () { return K.quirks(idOf(this)) ? 'BackCompat' : 'CSS1Compat'; });
def(Document.prototype, 'doctype', function () {
  var c = childIds(idOf(this));
  for (var i = 0; i < c.length; i++) if (K.kind(c[i]) === 10) return wrap(c[i]);
  return null;
});
def(Document.prototype, 'designMode', function () { idOf(this); return 'off'; }, function () { idOf(this); });
def(Document.prototype, 'visibilityState', function () { idOf(this); return 'visible'; });
def(Document.prototype, 'hidden', function () { idOf(this); return false; });
def(Document.prototype, 'activeElement', function () { return idOf(this) === rootId ? this.__active || bodyOf(rootId) : null; });
def(Document.prototype, 'currentScript', function () { return this.__script || null; });
def(Document.prototype, 'implementation', function () {
  var id = idOf(this);
  return cachedList(this, 'implementation', function () { var i = ObjectCreate(DOMImplementation.prototype); WeakMapSet(implementations, i, id); return i; });
});
/* The book's cookies, which a document that a script made does not have (HTML, 3.1.4; #1250). */
def(Document.prototype, 'cookie', function () { return idOf(this) === rootId ? K.cookie(DateNow()) : ''; },
  function (v) { var line = domString(v); if (idOf(this) === rootId) K.setCookie(line, DateNow()); });
/* The live collections of a document, of HTML, 3.1.3: the HTML elements [selector] matches that [keep] keeps. */
function documentCollection(prop, selector, keep) {
  def(Document.prototype, prop, function () {
    var id = idOf(this);
    return cachedList(this, prop, function () {
      return liveElements(function () { return listFilter(queryAll(id, selector), function (e) { return nameOf(e).ns === XHTML_NS && (!keep || keep(e)); }); });
    });
  });
}
documentCollection('images', 'img');
documentCollection('embeds', 'embed');
documentCollection('plugins', 'embed');
documentCollection('links', 'a[href], area[href]');
documentCollection('forms', 'form');
documentCollection('scripts', 'script');
documentCollection('anchors', 'a[name]');
def(Document.prototype, 'applets', function () { idOf(this); return cachedList(this, 'applets', function () { return liveElements(function () { return []; }); }); });
/* A CSS string of [value], for a selector that matches an attribute's value. */
function selectorString(value) { return '"' + RegExpReplace(RE_QUOTE, String(value), '\\"') + '"'; }
Document.prototype.getElementById = function (elementId) {
  var id = idOf(this), v = domString(elementId);
  return wrap(id === rootId ? K.byId(v) : queryFirst(id, '[id=' + selectorString(v) + ']'));
};
Document.prototype.getElementsByName = function (name) {
  var id = idOf(this), n = domString(name);
  return cachedList(this, 'name ' + n, function () {
    return liveNodes(function () { return listFilter(queryAll(id, '[name]'), function (e) { return K.attr(e, 'name') === n && nameOf(e).ns === XHTML_NS; }); });
  });
};
Document.prototype.createElement = function (localName) {
  var docId = idOf(this), what = "Failed to execute 'createElement' on 'Document'";
  needArgs(arguments, 1, what);
  var local = validLocalName(domString(localName), what), html = isHtmlDocument(docId);
  if (html) local = asciiLowerCase(local);
  var ns = html || documentContentType(docId) === 'application/xhtml+xml' ? XHTML_NS : null;
  return madeBy(docId, createElementId({ __proto__: null, ns: ns, prefix: null, local: local }));
};
Document.prototype.createElementNS = function (namespace, qualifiedName) {
  var docId = idOf(this), what = "Failed to execute 'createElementNS' on 'Document'";
  needArgs(arguments, 2, what);
  return madeBy(docId, createElementId(extractName(namespace, domString(qualifiedName), what)));
};
Document.prototype.createTextNode = function (data) {
  needArgs(arguments, 1, "Failed to execute 'createTextNode' on 'Document'");
  return madeBy(idOf(this), K.createText(domString(data)));
};
Document.prototype.createComment = function (data) {
  needArgs(arguments, 1, "Failed to execute 'createComment' on 'Document'");
  return madeBy(idOf(this), K.createComment(domString(data)));
};
/* createProcessingInstruction and createCDATASection, of the DOM Standard, 4.5 (#546). */
Document.prototype.createProcessingInstruction = function (target, data) {
  var what = "Failed to execute 'createProcessingInstruction' on 'Document'", id = idOf(this);
  needArgs(arguments, 2, what);
  var t = domString(target), d = domString(data);
  if (!RegExpTest(RE_XML_NAME, t)) throw new DOMException(what + ": The target provided ('" + t + "') is not a valid name.", 'InvalidCharacterError');
  if (StringIndexOf(d, '?>') >= 0) throw new DOMException(what + ": The data provided ('" + d + "') contains '?>'.", 'InvalidCharacterError');
  return madeBy(id, K.createInstruction(t, d));
};
Document.prototype.createCDATASection = function (data) {
  var what = "Failed to execute 'createCDATASection' on 'Document'", id = idOf(this);
  needArgs(arguments, 1, what);
  var d = domString(data);
  if (isHtmlDocument(id)) throw new DOMException(what + ': This operation is not supported for HTML documents.', 'NotSupportedError');
  if (StringIndexOf(d, ']]>') >= 0) throw new DOMException(what + ": String cannot contain ']]>' since that is the end delimiter of a CData section.", 'InvalidCharacterError');
  return madeBy(id, K.createCdata(d));
};
Document.prototype.createDocumentFragment = function () { return madeBy(idOf(this), K.createFragment()); };
Document.prototype.createAttribute = function (localName) {
  var what = "Failed to execute 'createAttribute' on 'Document'", id = idOf(this);
  needArgs(arguments, 1, what);
  var name = domString(localName);
  if (!RegExpTest(RE_ATTRIBUTE_NAME, name)) throw new DOMException(what + ": The localName provided ('" + name + "') contains an invalid character.", 'InvalidCharacterError');
  return newAttr('', '', isHtmlDocument(id) ? asciiLowerCase(name) : name, '', null);
};
Document.prototype.createAttributeNS = function (namespace, qualifiedName) {
  var what = "Failed to execute 'createAttributeNS' on 'Document'";
  idOf(this);
  needArgs(arguments, 2, what);
  var n = extractName(namespace, domString(qualifiedName), what, true);
  return newAttr(nsKey(n.ns), n.prefix === null ? '' : n.prefix, n.local, '', null);
};
/* The interfaces createEvent makes, by the names of DOM Standard, 4.5, in lower case. */
var EVENT_INTERFACES = {
  __proto__: null, event: Event, events: Event, htmlevents: Event, svgevents: Event, uievent: UIEvent, uievents: UIEvent,
  mouseevent: MouseEvent, mouseevents: MouseEvent, keyboardevent: KeyboardEvent, focusevent: FocusEvent, customevent: CustomEvent,
  hashchangeevent: HashChangeEvent
};
Document.prototype.createEvent = function (interfaceName) {
  idOf(this);
  var name = domString(interfaceName), E = EVENT_INTERFACES[asciiLowerCase(name)];
  if (E === undefined) throw new DOMException("Failed to execute 'createEvent' on 'Document': The provided event type ('" + name + "') is invalid.", 'NotSupportedError');
  return new E('');
};
Document.prototype.hasFocus = function () { return idOf(this) === rootId; };
/* What document.write() writes: after the running script, or else at the end of the body. */
function writeHtml(doc, html) {
  var at = doc.__script;
  // A script element that the writing script writes runs, as the parser would run it (#935).
  if (at) { K.write(at.__id, html); noteNames(); prepareScriptsAt(scriptElementsAt(rootId)); return; }
  var body = bodyOf(idOf(doc));
  if (body !== null) { check(K.insertHtml(body.__id, 'beforeend', html), 'write'); markMarkupScripts(body.__id); startParsedImages(body.__id); }
}
/* HTML, 8.4: an XML document, such as an XHTML chapter, refuses to be written, opened or closed (#603). */
function htmlOnly(doc, method, what) {
  if (!isHtmlDocument(idOf(doc))) {
    throw new DOMException("Failed to execute '" + method + "' on 'Document': Only HTML documents support " + what + '().', 'InvalidStateError');
  }
}
Document.prototype.write = function () { htmlOnly(this, 'write', 'write'); writeHtml(this, ArrayJoin(listMap(arguments, domString), '')); };
Document.prototype.writeln = function () { htmlOnly(this, 'writeln', 'write'); writeHtml(this, ArrayJoin(listMap(arguments, domString), '') + '\n'); };
Document.prototype.open = function () { htmlOnly(this, 'open', 'open'); return this; };
Document.prototype.close = function () { htmlOnly(this, 'close', 'close'); };
/* The elements at a point of the window, in CSS pixels, the topmost first (CSSOM View, 5): on a page
   of several, those of the first page with something there. */
function pointIds(doc, args, method) {
  var id = idOf(doc), what = "Failed to execute '" + method + "' on 'Document'";
  needArgs(args, 2, what);
  var x = webIdlDouble(args[0], what), y = webIdlDouble(args[1], what);
  return id === rootId ? K.fromPoint(x, y) : [];
}
Document.prototype.elementFromPoint = function (x, y) { var ids = pointIds(this, arguments, 'elementFromPoint'); return ids.length ? wrap(ids[0]) : null; };
Document.prototype.elementsFromPoint = function (x, y) { return listMap(pointIds(this, arguments, 'elementsFromPoint'), wrap); };
Document.prototype.execCommand = function () { idOf(this); return false; };
Document.prototype.queryCommandSupported = function () { idOf(this); return false; };
Document.prototype.getSelection = function () { return idOf(this) === rootId ? selection : null; };
Document.prototype.importNode = function (node, deep) {
  var copy = madeBy(idOf(this), cloneNodeOf(idOf(node), !!deep));
  startParsedImages(copy.__id);
  return copy;
};
Document.prototype.adoptNode = function (node) {
  var docId = idOf(this), id = idOf(node);
  if (K.kind(id) === 9) throw new DOMException("Failed to execute 'adoptNode' on 'Document': The node provided is a document, which may not be adopted.", 'NotSupportedError');
  var p = K.parent(id);
  if (p != null) K.remove(p, id);
  return madeBy(docId, id);
};
defineInterface(Document, 'Document', Node, 0);
var XMLDocument = abstractInterface('XMLDocument', Document);
defineInterface(XMLDocument, 'XMLDocument', Document);
var HTMLDocument = abstractInterface('HTMLDocument', Document);
defineInterface(HTMLDocument, 'HTMLDocument', Document);

/* DOMImplementation, of the DOM Standard, 4.5.1. */
var implementations = new WeakMap();
var DOMImplementation = abstractInterface('DOMImplementation');
function implementationOf(i) {
  var id = i !== null && typeof i === 'object' ? WeakMapGet(implementations, i) : undefined;
  if (id === undefined) throw new TypeError('Illegal invocation');
  return id;
}
DOMImplementation.prototype.createDocumentType = function (qualifiedName, publicId, systemId) {
  var docId = implementationOf(this), what = "Failed to execute 'createDocumentType' on 'DOMImplementation'";
  needArgs(arguments, 3, what);
  var name = domString(qualifiedName);
  if (!RegExpTest(RE_DOCTYPE_NAME, name)) throw new DOMException(what + ": The qualified name provided ('" + name + "') contains an invalid character.", 'InvalidCharacterError');
  return madeBy(docId, K.createDoctype(name, domString(publicId), domString(systemId)));
};
DOMImplementation.prototype.createDocument = function (namespace, qualifiedName, doctype) {
  implementationOf(this);
  var what = "Failed to execute 'createDocument' on 'DOMImplementation'";
  needArgs(arguments, 2, what);
  var ns = namespace == null || namespace === '' ? null : domString(namespace), q = qualifiedName === null ? '' : domString(qualifiedName);
  if (doctype != null && !isA(doctype, DocumentType)) throw new TypeError(what + ": parameter 3 is not of type 'DocumentType'.");
  var name = q === '' ? null : extractName(ns, q, what);
  var doc = madeDocument(K.createDocument(), XMLDocument.prototype, false,
    ns === XHTML_NS ? 'application/xhtml+xml' : ns === SVG_NS ? 'image/svg+xml' : 'application/xml');
  if (doctype != null) insertNode(doc.__id, madeBy(doc.__id, idOf(doctype)), null, what);
  if (name !== null) insertNode(doc.__id, madeBy(doc.__id, createElementId(name)), null, what);
  return doc;
};
DOMImplementation.prototype.createHTMLDocument = function (title) {
  implementationOf(this);
  var doc = madeDocument(K.createDocument(), HTMLDocument.prototype, true, 'text/html'), id = doc.__id;
  function element(parent, local) { var e = htmlElementId(local); MapSet(nodeDocuments, e, id); check(K.insert(parent, e, null), 'createHTMLDocument'); return e; }
  var doctype = K.createDoctype('html', '', '');
  MapSet(nodeDocuments, doctype, id);
  check(K.insert(id, doctype, null), 'createHTMLDocument');
  var html = element(id, 'html'), head = element(html, 'head');
  if (title !== undefined) K.setText(element(head, 'title'), domString(title));
  element(html, 'body');
  return doc;
};
DOMImplementation.prototype.hasFeature = function () { implementationOf(this); return true; };
defineInterface(DOMImplementation, 'DOMImplementation');

/* DOMParser, of HTML 8.5.1 (#543): a document of its own for a string of markup. Its scripts do
   not run. XML that is not well-formed gives a document of one parsererror element. */
function DOMParser() {
  if (!isA(this, DOMParser)) throw new TypeError("Failed to construct 'DOMParser': Please use the 'new' operator, this DOM object constructor cannot be called as a function.");
}
DOMParser.prototype.parseFromString = function (string, type) {
  var what = "Failed to execute 'parseFromString' on 'DOMParser'";
  if (!isA(this, DOMParser)) throw new TypeError('Illegal invocation');
  needArgs(arguments, 2, what);
  var markup = domString(string), t = domString(type), html = t === 'text/html';
  if (!html && t !== 'text/xml' && t !== 'application/xml' && t !== 'application/xhtml+xml' && t !== 'image/svg+xml') {
    throw new TypeError(what + ": The provided value '" + t + "' is not a valid enum value of type DOMParserSupportedType.");
  }
  return madeDocument(K.parseDocument(markup, !html), html ? HTMLDocument.prototype : XMLDocument.prototype, html, t);
};
defineInterface(DOMParser, 'DOMParser', undefined, 0);

/* XMLSerializer, of DOM Parsing and Serialization, 3.3 (#543). */
function XMLSerializer() {
  if (!isA(this, XMLSerializer)) throw new TypeError("Failed to construct 'XMLSerializer': Please use the 'new' operator, this DOM object constructor cannot be called as a function.");
}
XMLSerializer.prototype.serializeToString = function (root) {
  var what = "Failed to execute 'serializeToString' on 'XMLSerializer'";
  if (!isA(this, XMLSerializer)) throw new TypeError('Illegal invocation');
  needArgs(arguments, 1, what);
  if (root !== null && typeof root === 'object' && WeakMapGet(attrs, root) !== undefined) return '';
  if (!isNode(root)) throw new TypeError(what + ": parameter 1 is not of type 'Node'.");
  return K.xml(root.__id);
};
defineInterface(XMLSerializer, 'XMLSerializer', undefined, 0);

/* DocumentFragment, of the DOM Standard, 4.7, which a script may construct. */
function DocumentFragment() {
  needNew(this, DocumentFragment, 'DocumentFragment', isNode);
  return wrap(K.createFragment());
}
DocumentFragment.prototype = ObjectCreate(Node.prototype);
ParentNode(DocumentFragment.prototype, 'DocumentFragment');
DocumentFragment.prototype.getElementById = function (elementId) { return wrap(queryFirst(idOf(this), '[id=' + selectorString(domString(elementId)) + ']')); };
defineInterface(DocumentFragment, 'DocumentFragment', Node, 0);

var document = wrap(rootId);

/* ---- the window ---- */

/* Location, of HTML, 7.10.5, whose members are the instance's own ([LegacyUnforgeable]). */
var Location = abstractInterface('Location');
defineInterface(Location, 'Location');
var location = ObjectCreate(Location.prototype);
/* A URL of the chapter with a fragment moves within it at once, and the host answers the URL before the move (#550). */
function navigate(v) {
  var old = K.navigate(usv(v));
  if (old != null) for (var g = fragmentSteps(old); !GeneratorNext(g).done;);
}
def(location, 'href', function () { return K.location(); }, navigate);
def(location, 'protocol', function () { return 'epub:'; });
/* The book's origin, the same in each of its chapters (#500). */
var origin = K.origin();
var originHost = RegExpReplace(RE_EPUB_SCHEME, origin, '');
def(location, 'host', function () { return originHost; });
def(location, 'hostname', function () { return originHost; });
def(location, 'port', function () { return ''; });
def(location, 'origin', function () { return origin; });
def(location, 'pathname', function () { return RegExpReplace(RE_FRAGMENT, StringSubstring(K.location(), origin.length), ''); });
def(location, 'search', function () { return ''; });
def(location, 'hash', function () {
  var url = K.location(), at = StringIndexOf(url, '#');
  return at < 0 || at === url.length - 1 ? '' : StringSubstring(url, at);
}, function (v) {
  var url = K.hashUrl(usv(v));
  if (url != null) navigate(url);
});
hidden(location, 'assign', function (url) { navigate(url); });
hidden(location, 'replace', function (url) { navigate(url); });
hidden(location, 'reload', function () {});
hidden(location, 'toString', function () { return K.location(); });

/* Storage, of HTML, 12.2.1: a legacy platform object of Web IDL, 3.9, whose keys are its named
   properties, which an assignment sets whatever the object inherits. */
var Storage = abstractInterface('Storage');
var storageKinds = new WeakMap();
function storageKind(s) {
  var k = s !== null && typeof s === 'object' ? WeakMapGet(storageKinds, s) : undefined;
  if (k === undefined) throw new TypeError('Illegal invocation');
  return k;
}
function storageGet(kind, key) { var v = K.storage(kind, 'get', key, null); return v == null ? null : v; }
function storageSet(kind, key, value) {
  if (K.storage(kind, 'set', key, value) == 'quota') {
    throw new QuotaExceededError("Failed to execute 'setItem' on 'Storage': Setting the value of '" + key + "' exceeded the quota.");
  }
}
function storageRemove(kind, key) { K.storage(kind, 'remove', key, null); }
function storageLength(kind) { return +K.storage(kind, 'length', null, null); }
function storageKey(kind, i) { var v = K.storage(kind, 'key', String(i), null); return v == null ? null : v; }
function storageKeys(kind) { var out = [], n = storageLength(kind); for (var i = 0; i < n; i++) ArrayPush(out, storageKey(kind, i)); return out; }
Storage.prototype.getItem = function (key) { var k = storageKind(this); needArgs(arguments, 1, "Failed to execute 'getItem' on 'Storage'"); return storageGet(k, domString(key)); };
Storage.prototype.setItem = function (key, value) { var k = storageKind(this); needArgs(arguments, 2, "Failed to execute 'setItem' on 'Storage'"); storageSet(k, domString(key), domString(value)); };
Storage.prototype.removeItem = function (key) { var k = storageKind(this); needArgs(arguments, 1, "Failed to execute 'removeItem' on 'Storage'"); storageRemove(k, domString(key)); };
Storage.prototype.clear = function () { K.storage(storageKind(this), 'clear', null, null); };
Storage.prototype.key = function (index) { var k = storageKind(this); needArgs(arguments, 1, "Failed to execute 'key' on 'Storage'"); return storageKey(k, unsignedLong(index)); };
def(Storage.prototype, 'length', function () { return storageLength(storageKind(this)); });
defineInterface(Storage, 'Storage');
/* The value of the named property [key] of a storage, or undefined where the object has a property of that name. */
function storageNamed(t, key) { return typeof key === 'string' && !ReflectHas(t, key) ? storageGet(WeakMapGet(storageKinds, t), key) : null; }
var STORAGE_HANDLER = {
  __proto__: null,
  get: function (t, key, receiver) { var v = storageNamed(t, key); return v !== null ? v : receiverGet(t, key, receiver); },
  set: function (t, key, value) {
    if (typeof key !== 'string') return ReflectSet(t, key, value);
    storageSet(WeakMapGet(storageKinds, t), key, domString(value));
    return true;
  },
  has: function (t, key) { return storageNamed(t, key) !== null || ReflectHas(t, key); },
  ownKeys: function (t) {
    var out = storageKeys(WeakMapGet(storageKinds, t)), own = ReflectOwnKeys(t);
    for (var i = 0; i < own.length; i++) ArrayPush(out, own[i]);
    return out;
  },
  getOwnPropertyDescriptor: function (t, key) {
    if (typeof key === 'string' && !ObjectHasOwn(t, key)) {
      var v = storageGet(WeakMapGet(storageKinds, t), key);
      if (v !== null) return { __proto__: null, value: v, writable: true, enumerable: true, configurable: true };
    }
    return ObjectGetOwnPropertyDescriptor(t, key);
  },
  defineProperty: function (t, key, desc) {
    var d = ownDescriptor(desc);
    if (typeof key !== 'string') return ReflectDefineProperty(t, key, d);
    if (ObjectHasOwn(d, 'get') || ObjectHasOwn(d, 'set')) return false;
    storageSet(WeakMapGet(storageKinds, t), key, domString(d.value));
    return true;
  },
  deleteProperty: function (t, key) {
    if (storageNamed(t, key) === null) return ReflectDeleteProperty(t, key);
    storageRemove(WeakMapGet(storageKinds, t), key);
    return true;
  },
  preventExtensions: function () { return false; }
};
function storage(kind) {
  var t = ObjectCreate(Storage.prototype), p = new Proxy(t, STORAGE_HANDLER);
  WeakMapSet(storageKinds, t, kind);
  WeakMapSet(storageKinds, p, kind);
  return p;
}

/* The event loop (#535). A task is a function that makes the steps it runs, such as a timer's
   callback or the events of a FileReader. A pump queues the timers that fell due, then runs the
   tasks queued by then and the animation frames after them, and the host takes each callback in
   a call of its own. A task queued meanwhile waits for the next pump. */
var timers = [];
var frames = [];
var tasks = [];
var nextTimer = 1;
/* The animation frames being run, whose callbacks a callback before them can still cancel. */
var running = [];
/* The pump's time, which a frame callback is given and from which an interval counts. */
var pumpNow = 0;
function timersChanged() { K.timers(timers.length + frames.length + tasks.length); }
function queueTask(task) {
  ArrayPush(tasks, task);
  timersChanged();
}
/* Takes the tasks of [owner] that have not run off the queue, as abort() of a FileReader does. */
function dropTasks(owner) {
  for (var i = tasks.length - 1; i >= 0; i--) if (tasks[i].owner === owner) listRemoveAt(tasks, i);
  timersChanged();
}
function schedule(fn, ms, args, repeat) {
  if (typeof fn !== 'function') { var code = String(fn); fn = new Function(code); }
  ms = Number(ms) || 0;
  if (ms < 0) ms = 0;
  var t = { id: nextTimer++, due: K.now() + ms, fn: fn, args: args, every: repeat ? MathMax(ms, 1) : 0, queued: false };
  ArrayPush(timers, t);
  timersChanged();
  return t.id;
}
function clearTimer(id) {
  for (var i = 0; i < timers.length; i++) if (timers[i].id === id) { listRemoveAt(timers, i); timersChanged(); return; }
}
/* Calls a callback of a timer or a frame, and reports what it throws. */
function callBack(fn, self, args) {
  try { tracked(ReflectApply(fn, self, args)); } catch (e) { report(e); }
}
/* The task of a timer that fell due. A timer cleared since does not run, as HTML checks the map
   of active timers when the task runs. */
function timerTask(t) {
  return function* () {
    t.queued = false;
    var at = ArrayIndexOf(timers, t);
    if (at < 0) return;
    if (t.every) t.due = pumpNow + t.every; else listRemoveAt(timers, at);
    if (t.steps) {
      var make = t.steps;
      for (var g = make(); !GeneratorNext(g).done;) yield;
      return;
    }
    callBack(t.fn, global, t.args);
    yield;
  };
}
/* A timer of the reading system, whose task runs the generator that [steps] makes, after [ms]. */
function scheduleSteps(steps, ms) {
  ArrayPush(timers, { id: nextTimer++, due: K.now() + ms, fn: null, steps: steps, args: [], every: 0, queued: false });
  timersChanged();
}
function* frameSteps() {
  running = frames;
  frames = [];
  for (var i = 0; i < running.length; i++) {
    if (running[i].cancelled) continue;
    callBack(running[i].fn, global, [pumpNow]);
    yield;
  }
  running = [];
}
function requestFrame(fn) {
  var id = nextTimer++;
  ArrayPush(frames, { id: id, fn: fn, cancelled: false });
  timersChanged();
  return id;
}
function cancelFrame(id) {
  for (var i = 0; i < running.length; i++) if (running[i].id === id) running[i].cancelled = true;
  for (var j = 0; j < frames.length; j++) if (frames[j].id === id) { listRemoveAt(frames, j); timersChanged(); return; }
}
/* Queues [fn] as a microtask. A promise resolved with a thenable calls the thenable's then in a
   job of its own, so no then or species of Promise.prototype, which a script can replace, takes
   part. */
function microtask(fn) {
  new Promise(function (resolve) { resolve({ __proto__: null, then: function () { try { tracked(fn()); } catch (e) { report(e); } } }); });
}

/* What the host is running: the steps of a tap, of the load events or of the task at hand. Each
   call of step() runs them to their next callback and answers MORE, or, once they are done,
   what they returned. During a pump, the tasks it counted run one after the other, then the
   frames. */
var MORE = 'more';
var current = null;
var budget = 0;
var framesDue = false;
var outcome;
function step() {
  dropTrackers();
  for (;;) {
    if (!current) {
      if (budget > 0 && tasks.length) {
        budget--;
        current = ArrayShift(tasks)();
      } else if (framesDue) {
        budget = 0;
        framesDue = false;
        current = frameSteps();
      } else {
        budget = 0;
        timersChanged();
        return outcome;
      }
    }
    var r;
    try { r = GeneratorNext(current); } catch (e) { report(e); r = { done: true, value: undefined }; }
    if (!r.done) return MORE;
    current = null;
    outcome = r.value;
  }
}
function begin(steps) {
  current = steps;
  reporting = false;
  budget = 0;
  framesDue = false;
  outcome = undefined;
  return step();
}

/* What the console prints of its arguments from [from] on. */
function consoleText(args, from) {
  var parts = [];
  for (var i = from; i < args.length; i++) {
    var a = args[i];
    try { ArrayPush(parts, typeof a === 'string' ? a : isA(a, Error) ? String(a) : JSONStringify(a)); } catch (e) { ArrayPush(parts, String(a)); }
  }
  return ArrayJoin(parts, ' ');
}
var console = {};
function consoleLevel(level) { console[level] = function () { K.console(level, consoleText(arguments, 0)); }; }
(function (levels) { for (var i = 0; i < levels.length; i++) consoleLevel(levels[i]); })(['log', 'info', 'warn', 'error', 'debug', 'trace']);
console.dir = console.log;
console.table = console.log;
console.assert = function (ok) {
  if (!ok) K.console('error', 'Assertion failed:' + (arguments.length > 1 ? ' ' + consoleText(arguments, 1) : ''));
};
console.group = console.groupCollapsed = console.groupEnd = console.time = console.timeEnd = console.count = function () {};

/*
 * What a book's scripts ask of the reading system (EPUB Reading Systems 3.3, appendix B). A
 * chapter's scripts change its tree and its styles, which is laid out again, and a tap reaches
 * them as mouse events; no touch or key event reaches them. A feature this does not know
 * answers undefined. `name` and `version` are deprecated, and there is no version to give.
 */
var features = { __proto__: null, 'dom-manipulation': true, 'layout-changes': true, 'spine-scripting': true,
  'mouse-events': true, 'touch-events': false, 'keyboard-events': false };
var readingSystem = {
  name: 'KitePDF', version: '',
  hasFeature: function (feature) { return features[String(feature)]; }
};
ObjectFreeze(readingSystem);
/* The interface of an object of the window, whose members [members] defines on its prototype,
   and the one object of it that the window holds. */
function windowObject(name, parent, members) {
  var I = abstractInterface(name, parent);
  members(I.prototype, I);
  defineInterface(I, name, parent);
  var o = ObjectCreate(I.prototype);
  if (parent === EventTarget) hidden(o, '__listeners', ObjectCreate(null));
  return o;
}
/* A getter of a fixed value on [p], which checks that its this is an object of the interface. */
function fixed(I, name, value) { def(I.prototype, name, function () { if (!isA(this, I)) throw new TypeError('Illegal invocation'); return value; }); }
var LANGUAGES = ObjectFreeze(['en']);
var navigator = windowObject('Navigator', null, function (p, I) {
  var values = ['userAgent', 'KitePDF', 'appCodeName', 'Mozilla', 'appName', 'Netscape', 'appVersion', '', 'platform', '', 'product', 'Gecko',
    'productSub', '20030107', 'vendor', '', 'vendorSub', '', 'language', 'en', 'languages', LANGUAGES, 'onLine', false, 'cookieEnabled', true,
    'maxTouchPoints', 0, 'hardwareConcurrency', 1, 'pdfViewerEnabled', false, 'webdriver', false, 'doNotTrack', null];
  for (var i = 0; i < values.length; i += 2) fixed(I, values[i], values[i + 1]);
  p.javaEnabled = function () { return false; };
});
ObjectDefineProperty(navigator, 'epubReadingSystem', { __proto__: null, value: readingSystem, enumerable: true });
var viewport = K.viewport();
var screen = windowObject('Screen', EventTarget, function (p, I) {
  function size(name, at) { def(p, name, function () { if (!isA(this, I)) throw new TypeError('Illegal invocation'); return viewport[at]; }); }
  size('width', 0); size('height', 1); size('availWidth', 0); size('availHeight', 1);
  var values = ['availLeft', 0, 'availTop', 0, 'colorDepth', 24, 'pixelDepth', 24];
  for (var i = 0; i < values.length; i += 2) fixed(I, values[i], values[i + 1]);
});
var history = windowObject('History', null, function (p, I) {
  fixed(I, 'length', 1);
  fixed(I, 'state', null);
  def(p, 'scrollRestoration', function () { return 'auto'; }, function () {});
  p.back = p.forward = p.go = p.pushState = p.replaceState = function () {};
});
var performance = windowObject('Performance', EventTarget, function (p, I) {
  p.now = function () { return K.now(); };
  fixed(I, 'timeOrigin', 0);
  p.mark = p.measure = p.clearMarks = p.clearMeasures = function () {};
  p.getEntries = p.getEntriesByName = p.getEntriesByType = function () { return []; };
  p.toJSON = function () { return { timeOrigin: 0 }; };
});
var selection = windowObject('Selection', null, function (p, I) {
  var values = ['anchorNode', null, 'anchorOffset', 0, 'focusNode', null, 'focusOffset', 0, 'isCollapsed', true, 'rangeCount', 0, 'type', 'None',
    'direction', 'none'];
  for (var i = 0; i < values.length; i += 2) fixed(I, values[i], values[i + 1]);
  p.toString = function () { return ''; };
  p.removeAllRanges = p.empty = p.addRange = p.removeRange = p.collapse = p.collapseToStart = p.collapseToEnd = p.extend =
    p.selectAllChildren = p.deleteFromDocument = p.setBaseAndExtent = p.setPosition = p.modify = function () {};
  p.containsNode = function () { return false; };
  p.getRangeAt = function (index) {
    throw new DOMException("Failed to execute 'getRangeAt' on 'Selection': " + unsignedLong(index) + ' is not a valid index.', 'IndexSizeError');
  };
});
/* MediaQueryList, of CSSOM View, 4.2: a media query list on the window, which the host reads as it reads @media (#1261). */
var mediaQueries = new WeakMap(), watchedQueries = [];
var MediaQueryList = abstractInterface('MediaQueryList', EventTarget);
function mediaState(m) {
  var s = m !== null && typeof m === 'object' ? WeakMapGet(mediaQueries, m) : undefined;
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
def(MediaQueryList.prototype, 'media', function () { return mediaState(this).media; });
def(MediaQueryList.prototype, 'matches', function () { return K.media(mediaState(this).media); });
/* Keeps a list that something listens to for a change, which a window of another size may bring. */
function watchQuery(t) { if (WeakMapHas(mediaQueries, t) && ArrayIndexOf(watchedQueries, t) < 0) ArrayPush(watchedQueries, t); }
/* Fires change at each list whose answer is another one now, of CSSOM View, 4.2.1, in the order the lists were first listened to. */
function* mediaSteps() {
  var lists = listSlice(watchedQueries);
  for (var i = 0; i < lists.length; i++) {
    var s = mediaState(lists[i]), now = K.media(s.media);
    if (now === s.last) continue;
    s.last = now;
    var event = new MediaQueryListEvent('change', { __proto__: null, media: s.media, matches: now });
    trustEvent(event);
    for (var g = dispatchSteps(lists[i], event); !GeneratorNext(g).done;) yield;
  }
}
var MediaQueryListEvent = subEvent(Event, 'MediaQueryListEvent', function (init) {
  this.media = init.media === undefined ? '' : domString(init.media); this.matches = !!init.matches;
});
MediaQueryList.prototype.addListener = function (callback) { if (callback != null) addListener(this, 'change', callback, false, false); };
MediaQueryList.prototype.removeListener = function (callback) { if (callback != null) removeListener(this, 'change', callback, false); };
defineHandlers(MediaQueryList.prototype, ['change']);
defineInterface(MediaQueryList, 'MediaQueryList', EventTarget);
function matchMedia(query) {
  needArgs(arguments, 1, "Failed to execute 'matchMedia' on 'Window'");
  var m = ObjectCreate(MediaQueryList.prototype);
  hidden(m, '__listeners', ObjectCreate(null));
  var media = K.mediaText(domString(query));
  WeakMapSet(mediaQueries, m, { __proto__: null, media: media, last: K.media(media) });
  return m;
}
/* getComputedStyle of the window, of CSSOM, 9: the computed style of an element, which the host answers. */
function computedStyle(el) {
  needArgs(arguments, 1, "Failed to execute 'getComputedStyle' on 'Window'");
  return makeStyle(wrap(idOf(el)), true);
}

/* Window, of HTML, 7.2: the global's prototype, with the named properties object between it and
   EventTarget. The members of a [Global] interface are the global's own. */
var Window = abstractInterface('Window', EventTarget);
defineInterface(Window, 'Window', EventTarget);
var WindowProperties = ObjectCreate(EventTarget.prototype);
if (SymbolToStringTag) ObjectDefineProperty(WindowProperties, SymbolToStringTag, { __proto__: null, value: 'WindowProperties', configurable: true });
ObjectSetPrototypeOf(Window.prototype, WindowProperties);
ObjectSetPrototypeOf(global, Window.prototype);

var api = {
  // The window around a frame is another window's proxy, so a frame's scripts cannot reach the chapter (#528, #613).
  window: global, self: global, top: windowProxy(WINDOW_IDS[2]), parent: windowProxy(WINDOW_IDS[1]) || global, frames: global,
  opener: null, frameElement: null, origin: origin,
  document: document, location: location, console: console, atob: atob, btoa: btoa,
  navigator: navigator, clientInformation: navigator, screen: screen, history: history, performance: performance,
  innerWidth: viewport[0], innerHeight: viewport[1], outerWidth: viewport[0], outerHeight: viewport[1],
  devicePixelRatio: 1, scrollX: 0, scrollY: 0, pageXOffset: 0, pageYOffset: 0, screenX: 0, screenY: 0, screenLeft: 0, screenTop: 0,
  name: '', status: '', closed: false, isSecureContext: true, crossOriginIsolated: false,
  localStorage: storage('local'), sessionStorage: storage('session'),
  setTimeout: function (fn, ms) { return schedule(fn, ms, listSlice(arguments, 2), false); },
  setInterval: function (fn, ms) { return schedule(fn, ms, listSlice(arguments, 2), true); },
  clearTimeout: clearTimer, clearInterval: clearTimer,
  requestAnimationFrame: requestFrame,
  cancelAnimationFrame: cancelFrame,
  queueMicrotask: function (fn) { microtask(fn); },
  reportError: function (e) { needArgs(arguments, 1, "Failed to execute 'reportError' on 'Window'"); report(e); },
  alert: function (message) { K.console('alert', message === undefined ? '' : String(message)); },
  confirm: function (message) { K.console('confirm', message === undefined ? '' : String(message)); return false; },
  prompt: function (message) { K.console('prompt', message === undefined ? '' : String(message)); return null; },
  getComputedStyle: computedStyle,
  matchMedia: matchMedia,
  getSelection: function () { return selection; },
  scrollTo: function () {}, scrollBy: function () {}, scroll: function () {}, print: function () {}, focus: function () {}, blur: function () {},
  stop: function () {}, moveTo: function () {}, moveBy: function () {}, resizeTo: function () {}, resizeBy: function () {},
  open: function (url) { if (url) navigate(url); return null; },
  close: function () {},
  postMessage: postMessage,
  structuredClone: structuredClone
};
(function (names) { for (var i = 0; i < names.length; i++) global[names[i]] = api[names[i]]; })(ObjectKeys(api));
if (SymbolUnscopables) ObjectDefineProperty(document, SymbolUnscopables, { __proto__: null, value: documentUnscopables, configurable: true });
noteNames();
/* The interface objects, and the constructors such as Image, are properties of the global that a
   for-in does not see, as Web IDL, 3.7, defines them. */
(function () {
  for (var i = 0; i < INTERFACES.length; i++) hidden(global, INTERFACES[i].name, INTERFACES[i].ctor);
  hidden(global, 'webkitURL', URL);
  hidden(global, 'WebKitCSSMatrix', DOMMatrix);
  // SVG 2, 4.5.3 and 8.13: the SVG names of these are other names for them.
  hidden(global, 'SVGMatrix', DOMMatrix);
  hidden(global, 'SVGPoint', DOMPoint);
  hidden(global, 'SVGRect', DOMRect);
})();
hidden(global, '__listeners', ObjectCreate(null));
/* The number of the window's frames, a replaceable attribute (HTML, 7.2.1). */
ObjectDefineProperty(global, 'length', { __proto__: null, enumerable: true, configurable: true,
  get: function () { return K.windowLength(WINDOW_IDS[0]); },
  set: function (v) { ObjectDefineProperty(global, 'length', { __proto__: null, value: v, writable: true, enumerable: true, configurable: true }); } });
defineHandlers(global, GLOBAL_HANDLERS);
defineHandlers(global, WINDOW_HANDLERS);

/* ---- what the host calls ---- */

/* An entry point of the host: a property of the global that no script replaces or deletes, and
   that a declaration of a script with its name cannot shadow. */
function hostEntry(name, fn) {
  ObjectDefineProperty(global, name, { __proto__: null, value: fn, writable: false, enumerable: false, configurable: false });
}
/* The markup's elements with handler attributes, in tree order, for the parser to reach (#539). */
hostEntry('__kite_markup', function (ids) {
  for (var i = 0; i < ids.length; i++) { ArrayPush(markup, ids[i]); pendingIds[ids[i]] = true; }
});
/* The script about to run, or null once it ran, and how many of those elements come before its end. */
hostEntry('__kite_current', function (id, reached) {
  dropTrackers();
  if (reached != null) reachMarkup(reached);
  hidden(document, '__script', id == null ? null : wrap(id));
});
/* Each of these starts what the reading system runs and answers as step() does; the host calls
   __kite_step() for the rest while the answer is MORE (#535). */
function* loadedSteps() {
  reachMarkup(markup.length);
  hidden(document, '__ready', 'interactive');
  for (var a = dispatchSteps(document, new Event('readystatechange')); !GeneratorNext(a).done;) yield;
  for (var b = dispatchSteps(document, new Event('DOMContentLoaded', { __proto__: null, bubbles: true })); !GeneratorNext(b).done;) yield;
  // The fragment's element becomes the target once the document is parsed, before it completes, as in Blink (#550).
  K.indicate();
  // The images of the document load before the window does (HTML, 8.4.7).
  startParsedImages(rootId);
  for (var f = pendingImageSteps(); !GeneratorNext(f).done;) yield;
  // So do the scripts that scripts inserted (#935).
  for (var sc = pendingScriptSteps(); !GeneratorNext(sc).done;) yield;
  // So do its frames, whose documents loaded first (HTML, 4.8.5).
  for (var h = frameLoadSteps(); !GeneratorNext(h).done;) yield;
  document.__ready = 'complete';
  for (var c = dispatchSteps(document, new Event('readystatechange')); !GeneratorNext(c).done;) yield;
  // Each outermost svg has a load event of its own, which a script's onload on it waits for (SVG 2, 15.6).
  var svgs = queryAll(rootId, 'svg');
  for (var s = 0; s < svgs.length; s++) {
    if (namespaceOfId(svgs[s]) !== SVG_NS || svgAncestor(svgs[s]) != null) continue;
    for (var l = dispatchSteps(wrap(svgs[s]), new Event('load')); !GeneratorNext(l).done;) yield;
  }
  for (var d = dispatchSteps(global, new Event('load'), document); !GeneratorNext(d).done;) yield;
  for (var e = dispatchSteps(global, new Event('pageshow')); !GeneratorNext(e).done;) yield;
}
function* tapSteps(id, x, y) {
  var target = wrap(id);
  var init = { __proto__: null, bubbles: true, cancelable: true, composed: true, view: global, detail: 1, clientX: x, clientY: y,
    screenX: x, screenY: y, button: 0, buttons: 1, pointerId: 1, pointerType: 'touch', isPrimary: true };
  function trusted(e) { trustEvent(e); return dispatchSteps(target, e); }
  for (var a = trusted(new PointerEvent('pointerdown', init)); !GeneratorNext(a).done;) yield;
  var b = trusted(new MouseEvent('mousedown', init)), pressed;
  while (!(pressed = GeneratorNext(b)).done) yield;
  // The tap focuses the control it lands in by the focusing steps, not by a focus() a script may have replaced.
  // A listener that prevents the press keeps the focus where it is (UI Events, 3.4.1; #1425).
  var c = target === document ? null : control(target);
  // A label gives the focus to its control, and a tap beside every control takes it away.
  if (c && isHtml(c.__id, 'label')) c = labelControl(c);
  if (pressed.value) for (var f = c ? focusSteps(c) : blurSteps(); !GeneratorNext(f).done;) yield;
  init.buttons = 0;
  for (var d = trusted(new PointerEvent('pointerup', init)); !GeneratorNext(d).done;) yield;
  for (var e = trusted(new MouseEvent('mouseup', init)); !GeneratorNext(e).done;) yield;
  var g = activateSteps(target, new MouseEvent('click', init), true), r;
  while (!(r = GeneratorNext(g)).done) yield;
  return r.value;
}
hostEntry('__kite_step', step);
hostEntry('__kite_loaded', function () { return begin(loadedSteps()); });
/* A move to another fragment of the chapter, which the URL and the target have taken (HTML, 7.4.6.4,
   #550): popstate at once, then hashchange as a task when the fragment changed. */
function* fragmentSteps(oldURL) {
  var newURL = K.location();
  var pop = new PopStateEvent('popstate', { __proto__: null, state: null });
  trustEvent(pop);
  for (var a = dispatchSteps(global, pop); !GeneratorNext(a).done;) yield;
  if (fragmentOf(oldURL) === fragmentOf(newURL)) return;
  queueTask(function* () {
    var change = new HashChangeEvent('hashchange', { __proto__: null, oldURL: oldURL, newURL: newURL });
    trustEvent(change);
    for (var b = dispatchSteps(global, change); !GeneratorNext(b).done;) yield;
  });
}
/* The fragment of a URL with its #, or null for a URL without one. */
function fragmentOf(url) {
  var at = StringIndexOf(url, '#');
  return at < 0 ? null : StringSubstring(url, at);
}
/* The host moved the window to another layout of the book: a window of another size takes the size
   and gets a resize event (CSSOM View, 13.1; #1271). A script that gave innerWidth a value of its own keeps it. */
function* resizeSteps() {
  var size = K.viewport(), before = [viewport[0], viewport[1]];
  if (size[0] === before[0] && size[1] === before[1]) return;
  viewport[0] = size[0];
  viewport[1] = size[1];
  var names = ['innerWidth', 'innerHeight', 'outerWidth', 'outerHeight'];
  for (var i = 0; i < names.length; i++) if (global[names[i]] === before[i % 2]) global[names[i]] = viewport[i % 2];
  var event = new UIEvent('resize', { __proto__: null, view: global });
  trustEvent(event);
  for (var g = dispatchSteps(global, event); !GeneratorNext(g).done;) yield;
  for (var m = mediaSteps(); !GeneratorNext(m).done;) yield;
}
hostEntry('__kite_resize', function () { return begin(resizeSteps()); });
hostEntry('__kite_fragment', function (oldURL) { return begin(fragmentSteps(oldURL)); });
/* The control with the focus, by its id, or nothing (#1280). */
hostEntry('__kite_active', function () { return document.__active ? document.__active.__id : ''; });
hostEntry('__kite_type', function () { return begin(typeSteps()); });
hostEntry('__kite_choose', function () { return begin(chooseSteps()); });
hostEntry('__kite_blur', function () { return begin(blurSteps()); });
hostEntry('__kite_tap', function (id, x, y) { return begin(tapSteps(id, x, y)); });
/* Queues the timers due by [now], in the order they fell due, and runs what is queued. */
hostEntry('__kite_pump', function (now) {
  pumpNow = now;
  var due = listFilter(timers, function (t) { return t.due <= now && !t.queued; });
  ArraySort(due, function (a, b) { return a.due - b.due || a.id - b.id; });
  for (var i = 0; i < due.length; i++) {
    due[i].queued = true;
    ArrayPush(tasks, timerTask(due[i]));
  }
  current = null;
  reporting = false;
  budget = tasks.length;
  framesDue = true;
  outcome = undefined;
  return step();
});
/* Milliseconds until the next pump has work: 0 for a task or a frame waiting, -1 for nothing. */
hostEntry('__kite_wait', function () {
  if (tasks.length || frames.length) return 0;
  if (!timers.length) return -1;
  var next = Infinity;
  for (var k = 0; k < timers.length; k++) if (timers[k].due < next) next = timers[k].due;
  return MathMax(0, next - K.now());
});
})(this);
"""
