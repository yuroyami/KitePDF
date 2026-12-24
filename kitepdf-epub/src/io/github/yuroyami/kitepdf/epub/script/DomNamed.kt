package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] that gives a script the elements of the chapter by their names (#1263):
 * as properties of the document (HTML, 3.1.7) and as globals (HTML, 7.2.2.3).
 */
internal const val DOM_PRELUDE_NAMED: String = """/* ---- names of elements on the document and the window (#1263) ----
   A Proxy would name them all with no list, but the engine asks a Proxy in the prototype chain of
   the global for the value of a name alone, so a name that nothing has would read as undefined in
   place of a ReferenceError. So each name that the markup or a script gave gets an accessor, which
   looks when it is read: on the named properties object of the window, and on the document only for
   the names that HTML, 3.1.7, gives it. The document is a scope of every on attribute, where a name
   of its own hides the global one. */
var knownNames = new Map(), DOCUMENT_NAME = 1, WINDOW_NAME = 0;
/* What [name] names there: an element, the window of a frame, a collection of several, or undefined. */
function namedValue(name, where) {
  var entry = MapGet(knownNames, name), v = K.version();
  if (entry === undefined) MapSet(knownNames, name, entry = { __proto__: null, versions: [-1, -1], values: [undefined, undefined] });
  if (entry.versions[where] === v) return entry.values[where];
  var ids = K.named(name, where === DOCUMENT_NAME), value;
  if (ids.length === 1) value = isHtml(ids[0], 'iframe') && K.attr(ids[0], 'name') === name ? frameWindow(wrap(ids[0])) : wrap(ids[0]);
  else if (ids.length > 1) value = liveElements(function () { return K.named(name, where === DOCUMENT_NAME); });
  entry.versions[where] = v;
  entry.values[where] = value;
  return value;
}
/* The getter and the setter of [name] on the window in one function, told apart by their arguments. A
   chapter can have an id for each of its words, so it is a method, which has no prototype object, and
   all that it does is shared. */
function windowAccessor(name) { return { __proto__: null, of() { return windowName(name, arguments); } }.of; }
function windowName(name, args) {
  if (args.length === 0) return namedValue(name, WINDOW_NAME);
  // An assignment makes a global of its own, which wins from then on.
  ObjectDefineProperty(global, name, { __proto__: null, value: args[0], writable: true, enumerable: true, configurable: true });
}
/* Gives [name] its accessor on the window, once: a name that EventTarget or a member of the window has stays that member. */
function noteName(name) {
  if (ReflectHas(WindowProperties, name)) return;
  var accessor = windowAccessor(name);
  ObjectDefineProperty(WindowProperties, name, { __proto__: null, configurable: true, enumerable: false, get: accessor, set: accessor });
}
/* The names that the scope of an on attribute passes over on the document: those that name nothing now. */
var documentUnscopables = ObjectCreate(null);
/* Gives [name] its accessor on the document, before the document's members ([LegacyOverrideBuiltIns]), but for this DOM's own. */
function noteDocumentName(name) {
  if (StringSubstring(name, 0, 2) === '__' || ObjectHasOwn(document, name)) return;
  var members = HTML_DOCUMENT ? HTMLDocument.prototype : XMLDocument.prototype;
  ObjectDefineProperty(document, name, { __proto__: null, configurable: true, enumerable: false,
    get: function () { var v = namedValue(name, DOCUMENT_NAME); return v === undefined ? receiverGet(members, name, document) : v; },
    set: function (v) {
      if (namedValue(name, DOCUMENT_NAME) !== undefined) return;
      if (ReflectHas(members, name)) { ReflectSet(members, name, v, document); return; }
      ObjectDefineProperty(document, name, { __proto__: null, value: v, writable: true, enumerable: true, configurable: true });
      ObjectDefineProperty(documentUnscopables, name, { __proto__: null, value: false });
    }
  });
  ObjectDefineProperty(documentUnscopables, name, { __proto__: null, configurable: true,
    get: function () { return namedValue(name, DOCUMENT_NAME) === undefined && !ReflectHas(members, name); } });
}
/* Notes the names that the markup and the scripts gave since the last call. */
function noteNames() {
  var list = K.newNames(), i;
  for (i = 0; i < list.length; i++) noteName(list[i]);
  list = K.newDocumentNames();
  for (i = 0; i < list.length; i++) noteDocumentName(list[i]);
}
"""
