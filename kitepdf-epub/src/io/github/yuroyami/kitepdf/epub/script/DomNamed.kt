package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] that gives a script the elements of the chapter by their names (#1263):
 * as properties of the document (HTML, 3.1.7) and as globals (HTML, 7.2.2.3).
 */
internal const val DOM_PRELUDE_NAMED: String = """/* ---- names of elements on the document and the window (#1263) ----
   A Proxy would name them all with no list, but the engine asks a Proxy in the prototype chain of
   the global for the value of a name alone, so a name that nothing has would read as undefined in
   place of a ReferenceError. So each id and name that the markup or a script gave gets an accessor,
   on the named properties object of the window and on the document, which looks when it is read. */
var knownNames = new Map(), DOCUMENT_NAME = 1, WINDOW_NAME = 0;
/* What [name] names there: an element, the window of a frame, a collection of several, or undefined. */
function namedValue(name, where) {
  var entry = MapGet(knownNames, name), v = K.version();
  if (entry.versions[where] === v) return entry.values[where];
  var ids = K.named(name, where === DOCUMENT_NAME), value;
  if (ids.length === 1) value = isHtml(ids[0], 'iframe') && K.attr(ids[0], 'name') === name ? frameWindow(wrap(ids[0])) : wrap(ids[0]);
  else if (ids.length > 1) value = liveElements(function () { return K.named(name, where === DOCUMENT_NAME); });
  entry.versions[where] = v;
  entry.values[where] = value;
  return value;
}
/* Gives [name] its accessors, once: a name that EventTarget or a member of the window has stays that member. */
function noteName(name) {
  if (typeof name !== 'string' || name === '' || MapHas(knownNames, name)) return;
  MapSet(knownNames, name, { __proto__: null, versions: [-1, -1], values: [undefined, undefined] });
  if (!ReflectHas(EventTarget.prototype, name)) {
    ObjectDefineProperty(WindowProperties, name, { __proto__: null, configurable: true, enumerable: false,
      get: function () { return namedValue(name, WINDOW_NAME); },
      // An assignment makes a global of its own, which wins from then on.
      set: function (v) { ObjectDefineProperty(global, name, { __proto__: null, value: v, writable: true, enumerable: true, configurable: true }); }
    });
  }
  // A named property of the document comes before its members ([LegacyOverrideBuiltIns]), but for this DOM's own.
  if (StringSubstring(name, 0, 2) !== '__' && !ObjectHasOwn(document, name)) {
    ObjectDefineProperty(document, name, { __proto__: null, configurable: true, enumerable: false,
      get: function () { var v = namedValue(name, DOCUMENT_NAME); return v === undefined ? receiverGet(HTML_DOCUMENT ? HTMLDocument.prototype : XMLDocument.prototype, name, document) : v; },
      set: function (v) {
        if (namedValue(name, DOCUMENT_NAME) !== undefined) return;
        var p = HTML_DOCUMENT ? HTMLDocument.prototype : XMLDocument.prototype;
        if (ReflectHas(p, name)) ReflectSet(p, name, v, document);
        else ObjectDefineProperty(document, name, { __proto__: null, value: v, writable: true, enumerable: true, configurable: true });
      }
    });
  }
}
/* Notes the ids and names of the markup that was parsed since the last call. */
function noteNames() { var list = K.newNames(); for (var i = 0; i < list.length; i++) noteName(list[i]); }
"""
