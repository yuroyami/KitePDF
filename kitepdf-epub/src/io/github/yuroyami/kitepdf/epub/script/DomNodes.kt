package io.github.yuroyami.kitepdf.epub.script

/**
 * The nodes of [DOM_PRELUDE]: the names of elements, `Node`, `CharacterData`, `Text` and `Element`, attributes and style declarations.
 */
internal const val DOM_PRELUDE_NODES: String = """/* ---- names, of the DOM Standard, 4.9 (#541) ----
   An element has a namespace, a prefix and a local name, which the host keeps, since the parser's
   tag is lowercased and has no prefix. Its qualified name is the prefix and the local name, and
   its tagName that name, uppercased for an HTML element of an HTML document. A chapter served as
   text/html is an HTML document, and one served as XHTML an XML document, as in a browser. */
var XHTML_NS = 'http://www.w3.org/1999/xhtml', SVG_NS = 'http://www.w3.org/2000/svg', MATHML_NS = 'http://www.w3.org/1998/Math/MathML',
  XML_NS = 'http://www.w3.org/XML/1998/namespace', XMLNS_NS = 'http://www.w3.org/2000/xmlns/';
var CONTENT_TYPE = K.contentType(), HTML_DOCUMENT = CONTENT_TYPE === 'text/html';
var elementNames = new Map();
function nameOf(id) {
  var n = MapGet(elementNames, id);
  if (n === undefined) {
    var parts = K.name(id), qualified = parts[1] == null ? parts[2] : parts[1] + ':' + parts[2];
    n = { __proto__: null, ns: parts[0], prefix: parts[1], local: parts[2], qualified: qualified, upper: null };
    MapSet(elementNames, id, n);
  }
  return n;
}
/* The documents a script made, by id, each with whether it is an HTML document and its content
   type; the node document of a node one of them made while no tree holds the node; and how many
   documents there are besides the chapter's. */
var madeDocuments = new Map(), nodeDocuments = new Map(), madeDocumentCount = 0;
/* The node document of [id], as an id: the document its tree is in, or else the one that made it. */
function ownerDocId(id) {
  if (!madeDocumentCount) return rootId;
  var root = rootOf(id);
  if (K.kind(root) === 9) return root;
  var d = MapGet(nodeDocuments, root);
  return d === undefined ? rootId : d;
}
function isHtmlDocument(docId) { return docId === rootId ? HTML_DOCUMENT : MapGet(madeDocuments, docId).html; }
function documentContentType(docId) { return docId === rootId ? CONTENT_TYPE : MapGet(madeDocuments, docId).contentType; }
/* The tagName of the element [id]: its qualified name, uppercased for an HTML element of an HTML document. */
function tagNameOf(id) {
  var n = nameOf(id);
  if (n.ns !== XHTML_NS || !isHtmlDocument(ownerDocId(id))) return n.qualified;
  return n.upper === null ? (n.upper = asciiUpperCase(n.qualified)) : n.upper;
}
function namespaceOfId(id) { return nameOf(id).ns; }
/* The names that HTML keeps from a custom element, though they are valid otherwise. */
var RESERVED_NAMES = nameSet(['annotation-xml', 'color-profile', 'font-face', 'font-face-src', 'font-face-uri', 'font-face-format',
  'font-face-name', 'missing-glyph']);
/* Whether [name] is a valid custom element name, of HTML, 4.13.2. */
function isCustomName(name) {
  return StringIndexOf(name, '-') > 0 && RegExpTest(RE_CUSTOM_ELEMENT, name) && !RESERVED_NAMES[name];
}
/* [name] as the local name of an element, or an InvalidCharacterError. */
function validLocalName(name, what) {
  if (!RegExpTest(RE_ELEMENT_NAME, name)) {
    throw new DOMException(what + ": The tag name provided ('" + name + "') is not a valid name.", 'InvalidCharacterError');
  }
  return name;
}
/* The namespace, prefix and local name of [qualifiedName] in [ns], by validate and extract of the DOM
   Standard, 1.4, for an attribute when [attribute], whose local name is any but a few characters. */
function extractName(ns, qualifiedName, what, attribute) {
  ns = ns == null || ns === '' ? null : domString(ns);
  var prefix = null, local = qualifiedName, colon = StringIndexOf(qualifiedName, ':');
  if (colon >= 0) {
    prefix = StringSubstring(qualifiedName, 0, colon);
    local = StringSubstring(qualifiedName, colon + 1);
    if (!prefix.length || hasAsciiSpace(prefix) || StringIndexOf(prefix, '/') >= 0 || StringIndexOf(prefix, '>') >= 0 || StringIndexOf(prefix, '\0') >= 0) {
      throw new DOMException(what + ": The qualified name provided ('" + qualifiedName + "') contains the invalid prefix '" + prefix + "'.", 'InvalidCharacterError');
    }
  }
  if (attribute) validAttributeName(local, what); else validLocalName(local, what);
  function namespaceError(message) { throw new DOMException(what + ': ' + message, 'NamespaceError'); }
  if (prefix !== null && ns === null) namespaceError("The namespace URI provided ('') is not valid for the qualified name provided ('" + qualifiedName + "').");
  if (prefix === 'xml' && ns !== XML_NS) namespaceError("The prefix 'xml' is only for the namespace '" + XML_NS + "'.");
  if ((qualifiedName === 'xmlns' || prefix === 'xmlns') !== (ns === XMLNS_NS)) {
    namespaceError("The name 'xmlns' and its prefix go with the namespace '" + XMLNS_NS + "' alone.");
  }
  return { __proto__: null, ns: ns, prefix: prefix, local: local };
}
/* A new element of the name [n], as an id. */
function createElementId(n) { return K.create(n.local, n.ns, n.prefix); }
/* The document's base URL, of HTML, 2.4.1: the href of its first base element, resolved against
   its URL, or else its URL. */
var baseCache = { __proto__: null, version: -1, location: '', url: '' };
function documentBase() {
  var v = K.version(), loc = K.location();
  if (baseCache.version !== v || baseCache.location !== loc) {
    var url = loc, bases = queryAll(rootId, 'base[href]');
    for (var i = 0; i < bases.length; i++) {
      if (nameOf(bases[i]).ns !== XHTML_NS) continue;
      var u = parseUrl(K.attr(bases[i], 'href'), loc);
      if (u != null) url = u[0];
      break;
    }
    baseCache.version = v; baseCache.location = loc; baseCache.url = url;
  }
  return baseCache.url;
}

/* ---- nodes ---- */

function Node() { illegal('Node'); }
Node.prototype = ObjectCreate(EventTarget.prototype);
constants(Node, ['ELEMENT_NODE', 'ATTRIBUTE_NODE', 'TEXT_NODE', 'CDATA_SECTION_NODE', 'ENTITY_REFERENCE_NODE', 'ENTITY_NODE',
  'PROCESSING_INSTRUCTION_NODE', 'COMMENT_NODE', 'DOCUMENT_NODE', 'DOCUMENT_TYPE_NODE', 'DOCUMENT_FRAGMENT_NODE', 'NOTATION_NODE'], 1);
(function (names) {
  for (var i = 0; i < names.length; i++) constants(Node, [names[i]], MathPow(2, i));
})(['DOCUMENT_POSITION_DISCONNECTED', 'DOCUMENT_POSITION_PRECEDING', 'DOCUMENT_POSITION_FOLLOWING', 'DOCUMENT_POSITION_CONTAINS',
  'DOCUMENT_POSITION_CONTAINED_BY', 'DOCUMENT_POSITION_IMPLEMENTATION_SPECIFIC']);
def(Node.prototype, 'nodeType', function () { return K.kind(idOf(this)); });
def(Node.prototype, 'nodeName', function () {
  var id = idOf(this), kind = K.kind(id);
  return kind === 1 ? tagNameOf(id) : kind === 3 ? '#text' : kind === 4 ? '#cdata-section' : kind === 7 ? K.target(id) : kind === 8 ? '#comment' :
    kind === 9 ? '#document' : kind === 10 ? K.doctype(id)[0] : kind === 11 ? '#document-fragment' : '';
});
def(Node.prototype, 'baseURI', function () { idOf(this); return documentBase(); });
def(Node.prototype, 'parentNode', function () { return wrap(K.parent(idOf(this))); });
def(Node.prototype, 'parentElement', function () { var p = K.parent(idOf(this)); return p == null || K.kind(p) !== 1 ? null : wrap(p); });
/* The ids of the children of [id], which a text node has none of. */
function childIds(id) { return K.children(id) || []; }
def(Node.prototype, 'childNodes', function () {
  var id = idOf(this);
  return cachedList(this, 'childNodes', function () { return liveNodes(function () { return childIds(id); }); });
});
def(Node.prototype, 'firstChild', function () { return wrap(K.child(idOf(this), false, false)); });
def(Node.prototype, 'lastChild', function () { return wrap(K.child(idOf(this), true, false)); });
/* The sibling after [id], or before it for a [step] of -1, an element if [elementsOnly], as an id, or null. */
function siblingId(id, step, elementsOnly) { return K.sibling(id, step > 0, elementsOnly); }
def(Node.prototype, 'nextSibling', function () { return wrap(siblingId(idOf(this), 1, false)); });
def(Node.prototype, 'previousSibling', function () { return wrap(siblingId(idOf(this), -1, false)); });
def(Node.prototype, 'ownerDocument', function () { var id = idOf(this); return K.kind(id) === 9 ? null : wrap(ownerDocId(id)); });
def(Node.prototype, 'isConnected', function () { return K.connected(idOf(this)); });
/* Whether [id] is a document or a document type, whose text content is null. */
function hasNoText(id) { var kind = K.kind(id); return kind === 9 || kind === 10; }
def(Node.prototype, 'textContent', function () { var id = idOf(this); return hasNoText(id) ? null : K.text(id); },
  function (v) { var id = idOf(this); if (!hasNoText(id)) K.setText(id, v == null ? '' : domString(v)); });
/* Whether [id] is a CharacterData node: a text node, a CDATA section, a processing instruction or a comment. */
function isCharacterData(id) { var kind = K.kind(id); return kind === 3 || kind === 4 || kind === 7 || kind === 8; }
def(Node.prototype, 'nodeValue', function () { return isCharacterData(idOf(this)) ? K.text(this.__id) : null; },
  function (v) { if (isCharacterData(idOf(this))) K.setText(this.__id, v == null ? '' : domString(v)); });
Node.prototype.hasChildNodes = function () { return K.child(idOf(this), false, false) != null; };
Node.prototype.appendChild = function (child) { return insertNode(idOf(this), child, null, 'appendChild'); };
Node.prototype.insertBefore = function (child, ref) { return insertNode(idOf(this), child, ref, 'insertBefore'); };
Node.prototype.removeChild = function (child) { return removeNode(idOf(this), child, 'removeChild'); };
Node.prototype.replaceChild = function (child, old) {
  check(K.replace(idOf(this), idOf(child), idOf(old)), 'replaceChild');
  return old;
};
Node.prototype.cloneNode = function (deep) {
  var copy = cloneNodeOf(idOf(this), !!deep);
  startParsedImages(copy);
  return wrap(copy);
};
Node.prototype.contains = function (other) {
  if (other == null) return false;
  var self = idOf(this);
  for (var t = idOf(other); t != null; t = K.parent(t)) if (t === self) return true;
  return false;
};
Node.prototype.isSameNode = function (other) { return this === other; };
Node.prototype.compareDocumentPosition = function (other) {
  needArgs(arguments, 1, "Failed to execute 'compareDocumentPosition' on 'Node'");
  return K.position(idOf(this), idOf(other));
};
Node.prototype.isEqualNode = function (other) {
  needArgs(arguments, 1, "Failed to execute 'isEqualNode' on 'Node'");
  var id = idOf(this);
  return other == null ? false : K.equal(id, idOf(other));
};
/* The element whose declarations are in force at [id], of the DOM Standard, 4.4, or null. */
function namespaceElement(id) {
  if (id === null) return null;
  var kind = K.kind(id);
  if (kind === 1) return id;
  if (kind === 9) return documentElementId(id);
  if (kind === 10 || kind === 11) return null;
  var p = K.parent(id);
  return p != null && K.kind(p) === 1 ? p : null;
}
/* The node [o] as an id for the lookup of a namespace, which for an attribute is its element, or null. */
function namespaceId(o) {
  var s = o !== null && typeof o === 'object' ? WeakMapGet(attrs, o) : undefined;
  return s === undefined ? idOf(o) : s.owner ? s.owner.__id : null;
}
/* The namespace that [prefix], or null for the default one, stands for at [id] ("locate a namespace"). */
function locateNamespace(id, prefix) {
  if (namespaceElement(id) == null) return null;
  if (prefix === 'xml') return XML_NS;
  if (prefix === 'xmlns') return XMLNS_NS;
  for (var e = namespaceElement(id); e != null && K.kind(e) === 1; e = K.parent(e)) {
    var n = nameOf(e);
    if (n.ns != null && (n.prefix == null ? null : n.prefix) === prefix) return n.ns;
    var v = prefix === null ? K.attrNS(e, XMLNS_NS, 'xmlns') : K.attrNS(e, XMLNS_NS, prefix);
    if (v != null) return v === '' ? null : v;
  }
  return null;
}
Node.prototype.lookupNamespaceURI = function (prefix) {
  needArgs(arguments, 1, "Failed to execute 'lookupNamespaceURI' on 'Node'");
  return locateNamespace(namespaceId(this), prefix == null || prefix === '' ? null : domString(prefix));
};
Node.prototype.isDefaultNamespace = function (namespace) {
  needArgs(arguments, 1, "Failed to execute 'isDefaultNamespace' on 'Node'");
  return locateNamespace(namespaceId(this), null) === (namespace == null || namespace === '' ? null : domString(namespace));
};
Node.prototype.lookupPrefix = function (namespace) {
  needArgs(arguments, 1, "Failed to execute 'lookupPrefix' on 'Node'");
  var id = namespaceId(this);
  if (namespace == null || namespace === '') return null;
  var ns = domString(namespace);
  for (var e = namespaceElement(id); e != null && K.kind(e) === 1; e = K.parent(e)) {
    var n = nameOf(e);
    if (n.ns === ns && n.prefix != null) return n.prefix;
    var list = K.attrList(e);
    for (var i = 0; i < list.length; i += 4) if (list[i + 1] === 'xmlns' && list[i + 3] === ns) return list[i + 2];
  }
  return null;
};
Node.prototype.normalize = function () { K.normalize(idOf(this)); };
Node.prototype.getRootNode = function () { var t = idOf(this), p; while ((p = K.parent(t)) != null) t = p; return wrap(t); };
defineInterface(Node, 'Node', EventTarget);

/* The nodes of a call such as append(), a string made a text node, as the DOM converts them. */
function nodesFrom(args) {
  var out = [];
  for (var i = 0; i < args.length; i++) ArrayPush(out, isNode(args[i]) ? args[i] : textNode(args[i]));
  return out;
}
/* [nodes] as one node, of the DOM Standard, 4.2.6: the node itself, or a fragment that holds them all,
   so the checks of an insert run once for all of them (#604). */
function convertNodes(nodes, what) {
  if (nodes.length === 1) return nodes[0];
  var fragment = wrap(K.createFragment());
  for (var i = 0; i < nodes.length; i++) insertNode(fragment.__id, nodes[i], null, what);
  return fragment;
}
/* The nearest sibling of [id] in the direction [step] that is none of [nodes], as an id, or null. */
function viableSibling(id, step, nodes) {
  var ids = listMap(nodes, function (n) { return n.__id; });
  for (var s = siblingId(id, step, false); s != null; s = siblingId(s, step, false)) if (ArrayIndexOf(ids, s) < 0) return s;
  return null;
}
function ChildNode(proto) {
  proto.remove = function () { var p = K.parent(idOf(this)); if (p != null) K.remove(p, this.__id); };
  proto.before = function () {
    var id = idOf(this), p = K.parent(id); if (p == null) return;
    var nodes = nodesFrom(arguments), previous = viableSibling(id, -1, nodes), node = convertNodes(nodes, 'before');
    var ref = previous == null ? K.child(p, false, false) : siblingId(previous, 1, false);
    insertNode(p, node, wrap(ref == null ? null : ref), 'before');
  };
  proto.after = function () {
    var id = idOf(this), p = K.parent(id); if (p == null) return;
    var nodes = nodesFrom(arguments), next = viableSibling(id, 1, nodes);
    insertNode(p, convertNodes(nodes, 'after'), wrap(next), 'after');
  };
  proto.replaceWith = function () {
    var id = idOf(this), p = K.parent(id); if (p == null) return;
    var nodes = nodesFrom(arguments), next = viableSibling(id, 1, nodes), node = convertNodes(nodes, 'replaceWith');
    if (K.parent(id) === p) check(K.replace(p, idOf(node), id), 'replaceWith');
    else insertNode(p, node, wrap(next), 'replaceWith');
  };
}
function appendNodes(id, args, what) { insertNode(id, convertNodes(nodesFrom(args), what), null, what); }
/* The elements under [id] whose qualified name is [name], of the DOM Standard, 4.4: in an HTML
   document, an HTML element matches the name lowercased. A plain name is looked up by the host's
   selectors, whose type selector finds every element of that name and more, and the rest among
   every element. */
function byTagName(id, name) {
  if (name === '*') return queryAll(id, '*');
  var lower = asciiLowerCase(name), html = isHtmlDocument(ownerDocId(id));
  var found = RegExpTest(RE_TYPE_NAME, name) ? queryAll(id, name) : queryAll(id, '*');
  return listFilter(found, function (e) {
    var n = nameOf(e);
    return html && n.ns === XHTML_NS ? n.qualified === lower : n.qualified === name;
  });
}
function byTagNameNS(id, ns, local) {
  ns = ns == null || ns === '' ? null : domString(ns);
  return listFilter(queryAll(id, '*'), function (e) {
    var n = nameOf(e);
    return (ns === '*' || n.ns === ns) && (local === '*' || n.local === local);
  });
}
/* The elements under [id] whose classes hold every one of [names], in tree order. */
function byClassNames(id, names) {
  var wanted = tokenSet(names);
  if (!wanted.length) return [];
  return listFilter(queryAll(id, '*'), function (e) {
    var have = asciiTokens(K.attr(e, 'class') || '');
    for (var j = 0; j < wanted.length; j++) if (ArrayIndexOf(have, wanted[j]) < 0) return false;
    return true;
  });
}
function ParentNode(proto, iface) {
  def(proto, 'children', function () {
    var id = idOf(this);
    return cachedList(this, 'children', function () { return liveElements(function () { return elementIds(id); }); });
  });
  def(proto, 'childElementCount', function () { return elementIds(idOf(this)).length; });
  def(proto, 'firstElementChild', function () { return wrap(K.child(idOf(this), false, true)); });
  def(proto, 'lastElementChild', function () { return wrap(K.child(idOf(this), true, true)); });
  proto.append = function () { appendNodes(idOf(this), arguments, 'append'); };
  proto.prepend = function () {
    var id = idOf(this), node = convertNodes(nodesFrom(arguments), 'prepend');
    insertNode(id, node, wrap(K.child(id, false, false)), 'prepend');
  };
  proto.replaceChildren = function () {
    var id = idOf(this), node = convertNodes(nodesFrom(arguments), 'replaceChildren');
    check(K.insertError(id, node.__id, null), 'replaceChildren');
    insertNode(id, node, null, 'replaceChildren', true);
  };
  proto.querySelector = function (selectors) {
    var id = idOf(this), what = "Failed to execute 'querySelector' on '" + iface + "'";
    return wrap(queryFirst(id, selectorsArg(arguments, what), what));
  };
  proto.querySelectorAll = function (selectors) {
    var id = idOf(this), what = "Failed to execute 'querySelectorAll' on '" + iface + "'";
    return staticNodes(queryAll(id, selectorsArg(arguments, what), what));
  };
  proto.getElementsByTagName = function (name) {
    var id = idOf(this), n = domString(name);
    return cachedList(this, 'tag ' + n, function () { return liveElements(function () { return byTagName(id, n); }); });
  };
  proto.getElementsByTagNameNS = function (ns, localName) {
    var id = idOf(this), n = ns == null ? null : domString(ns), local = domString(localName);
    return cachedList(this, 'tagNS ' + n + ' ' + local, function () { return liveElements(function () { return byTagNameNS(id, n, local); }); });
  };
  proto.getElementsByClassName = function (names) {
    var id = idOf(this), n = domString(names);
    return cachedList(this, 'class ' + n, function () { return liveElements(function () { return byClassNames(id, n); }); });
  };
}

/* CharacterData, of the DOM Standard, 4.10, and Text and Comment, which a script may construct. */
function CharacterData() { illegal('CharacterData'); }
CharacterData.prototype = ObjectCreate(Node.prototype);
def(CharacterData.prototype, 'data', function () { return K.text(idOf(this)); }, function (v) { K.setText(idOf(this), v == null ? '' : domString(v)); });
def(CharacterData.prototype, 'length', function () { return K.text(idOf(this)).length; });
/* The data of [node] with [count] code units at [offset] replaced by [data], of the DOM Standard, 4.10. */
function replaceData(node, offset, count, data, what) {
  var id = idOf(node), text = K.text(id), at = unsignedLong(offset);
  if (at > text.length) throw new DOMException(what + ': The offset ' + at + ' is greater than the length ' + text.length + '.', 'IndexSizeError');
  K.replaceData(id, at, MathMin(text.length - at, unsignedLong(count)), data);
}
CharacterData.prototype.substringData = function (offset, count) {
  var text = K.text(idOf(this)), at = unsignedLong(offset);
  if (at > text.length) throw new DOMException("Failed to execute 'substringData' on 'CharacterData': The offset " + at + ' is greater than the length ' + text.length + '.', 'IndexSizeError');
  return StringSubstring(text, at, MathMin(text.length, at + unsignedLong(count)));
};
CharacterData.prototype.appendData = function (data) { var id = idOf(this); K.replaceData(id, K.length(id), 0, domString(data)); };
CharacterData.prototype.insertData = function (offset, data) { replaceData(this, offset, 0, domString(data), "Failed to execute 'insertData' on 'CharacterData'"); };
CharacterData.prototype.deleteData = function (offset, count) { replaceData(this, offset, count, '', "Failed to execute 'deleteData' on 'CharacterData'"); };
CharacterData.prototype.replaceData = function (offset, count, data) { replaceData(this, offset, count, domString(data), "Failed to execute 'replaceData' on 'CharacterData'"); };
ChildNode(CharacterData.prototype);
defineInterface(CharacterData, 'CharacterData', Node);
function Text(data) {
  needNew(this, Text, 'Text', isNode);
  return textNode(arguments.length && data !== undefined ? domString(data) : '');
}
Text.prototype = ObjectCreate(CharacterData.prototype);
def(Text.prototype, 'wholeText', function () { return K.wholeText(idOf(this)); });
/* Splits the text node [id] before the code unit [offset], and answers the new node, as an id (#1262). */
function splitTextAt(id, offset) {
  var docId = ownerDocId(id), made = K.splitText(id, offset);
  if (docId !== rootId) MapSet(nodeDocuments, made, docId);
  return made;
}
Text.prototype.splitText = function (offset) {
  var id = idOf(this), what = "Failed to execute 'splitText' on 'Text'";
  needArgs(arguments, 1, what);
  var at = unsignedLong(offset), length = K.length(id);
  if (at > length) throw new DOMException(what + ': The offset ' + at + " is larger than the Text node's length.", 'IndexSizeError');
  return wrap(splitTextAt(id, at));
};
defineInterface(Text, 'Text', CharacterData, 0);
function Comment(data) {
  needNew(this, Comment, 'Comment', isNode);
  return wrap(K.createComment(arguments.length && data !== undefined ? domString(data) : ''));
}
Comment.prototype = ObjectCreate(CharacterData.prototype);
defineInterface(Comment, 'Comment', CharacterData, 0);
/* CDATASection, ProcessingInstruction and DocumentType, of the DOM Standard, 4.11, 4.13 and 4.6,
   which an XML parse makes (#543). */
function CDATASection() { illegal('CDATASection'); }
CDATASection.prototype = ObjectCreate(Text.prototype);
defineInterface(CDATASection, 'CDATASection', Text);
function ProcessingInstruction() { illegal('ProcessingInstruction'); }
ProcessingInstruction.prototype = ObjectCreate(CharacterData.prototype);
def(ProcessingInstruction.prototype, 'target', function () { return K.target(idOf(this)); });
defineInterface(ProcessingInstruction, 'ProcessingInstruction', CharacterData);
function DocumentType() { illegal('DocumentType'); }
DocumentType.prototype = ObjectCreate(Node.prototype);
def(DocumentType.prototype, 'name', function () { return K.doctype(idOf(this))[0]; });
def(DocumentType.prototype, 'publicId', function () { return K.doctype(idOf(this))[1]; });
def(DocumentType.prototype, 'systemId', function () { return K.doctype(idOf(this))[2]; });
ChildNode(DocumentType.prototype);
defineInterface(DocumentType, 'DocumentType', Node);

/* ---- elements ---- */

function Element() { illegal('Element'); }
Element.prototype = ObjectCreate(Node.prototype);
ChildNode(Element.prototype);
ParentNode(Element.prototype, 'Element');
def(Element.prototype, 'tagName', function () { return tagNameOf(idOf(this)); });
def(Element.prototype, 'localName', function () { return nameOf(idOf(this)).local; });
def(Element.prototype, 'namespaceURI', function () { return nameOf(idOf(this)).ns; });
def(Element.prototype, 'prefix', function () { return nameOf(idOf(this)).prefix; });
/* ---- attributes, of the DOM Standard, 4.9 (#545) ----
   An attribute has a namespace, a prefix and a local name, which the host keeps with the case the
   document's parser or a script gave them. The host answers an attribute by its namespace and
   local name, '' standing for no namespace and no prefix, and the first by its qualified name, as
   [namespace, prefix, local name, value]. */
/* [ns] as the host takes a namespace: '' for none, which the empty string means too. */
function nsKey(ns) { return ns == null ? '' : domString(ns); }
/* [name] as the methods that take a qualified name compare it: lowercased on an HTML element of an HTML document. */
function attrQualifiedName(el, name) {
  var n = domString(name), id = idOf(el);
  return namespaceOfId(id) === XHTML_NS && isHtmlDocument(ownerDocId(id)) ? asciiLowerCase(n) : n;
}
/* [name], or an InvalidCharacterError when it is no valid attribute name. */
function validAttributeName(name, what) {
  if (!RegExpTest(RE_ATTRIBUTE_NAME, name)) throw new DOMException(what + ": '" + name + "' is not a valid attribute name.", 'InvalidCharacterError');
  return name;
}
/* The first attribute of [el] whose qualified name is [name], or null. */
function attrNamed(el, name) { return K.attrNamed(idOf(el), attrQualifiedName(el, name)); }
/* The attribute of [el] in [ns] of the local name [local], or null. */
function attrEntry(el, ns, local) {
  var list = K.attrList(idOf(el));
  for (var i = 0; i < list.length; i += 4) if (list[i] === ns && list[i + 2] === local) return [ns, list[i + 1], local, list[i + 3]];
  return null;
}
function getAttr(el, name) { var a = attrNamed(el, name); return a == null ? null : a[3]; }
/* Sets [el]'s attribute [local] in no namespace to [value], as HTML's reflection does. */
function setAttr(el, local, value) {
  settle(el);
  K.setAttr(idOf(el), local, domString(value));
  attributeChanged(el, local, true);
}
/* Sets [el]'s attribute [local] in [ns]: one it has keeps its prefix unless [replace], and a new one has [prefix]. */
function setAttrNS(el, ns, prefix, local, value, replace) {
  settle(el);
  K.setAttrNS(idOf(el), ns, prefix, local, value, !!replace);
  if (ns === '') attributeChanged(el, local, true);
}
function removeAttr(el, local) { removeAttrNS(el, '', local); }
/* Takes [el]'s attribute [local] in [ns] off, and its Attr with it, which keeps its value. */
function removeAttrNS(el, ns, local) {
  var id = idOf(el);
  if (K.attrNS(id, ns, local) == null) return;
  settle(el);
  detachCachedAttr(el, ns, local);
  K.removeAttrNS(id, ns, local);
  if (ns === '') attributeChanged(el, local, false);
}
Element.prototype.getAttribute = function (qualifiedName) {
  needArgs(arguments, 1, "Failed to execute 'getAttribute' on 'Element'");
  return getAttr(this, qualifiedName);
};
Element.prototype.getAttributeNS = function (namespace, localName) {
  needArgs(arguments, 2, "Failed to execute 'getAttributeNS' on 'Element'");
  var v = K.attrNS(idOf(this), nsKey(namespace), domString(localName));
  return v == null ? null : v;
};
Element.prototype.setAttribute = function (qualifiedName, value) {
  var what = "Failed to execute 'setAttribute' on 'Element'";
  needArgs(arguments, 2, what);
  var n = attrQualifiedName(this, validAttributeName(domString(qualifiedName), what)), v = domString(value);
  var a = K.attrNamed(idOf(this), n);
  if (a == null) setAttr(this, n, v); else setAttrNS(this, a[0], a[1], a[2], v);
};
Element.prototype.setAttributeNS = function (namespace, qualifiedName, value) {
  var what = "Failed to execute 'setAttributeNS' on 'Element'";
  needArgs(arguments, 3, what);
  var n = extractName(namespace, domString(qualifiedName), what, true);
  setAttrNS(this, nsKey(n.ns), n.prefix === null ? '' : n.prefix, n.local, domString(value));
};
Element.prototype.removeAttribute = function (qualifiedName) {
  needArgs(arguments, 1, "Failed to execute 'removeAttribute' on 'Element'");
  var a = attrNamed(this, qualifiedName);
  if (a != null) removeAttrNS(this, a[0], a[2]);
};
Element.prototype.removeAttributeNS = function (namespace, localName) {
  needArgs(arguments, 2, "Failed to execute 'removeAttributeNS' on 'Element'");
  removeAttrNS(this, nsKey(namespace), domString(localName));
};
Element.prototype.hasAttribute = function (qualifiedName) {
  needArgs(arguments, 1, "Failed to execute 'hasAttribute' on 'Element'");
  return attrNamed(this, qualifiedName) != null;
};
Element.prototype.hasAttributeNS = function (namespace, localName) {
  needArgs(arguments, 2, "Failed to execute 'hasAttributeNS' on 'Element'");
  return K.attrNS(idOf(this), nsKey(namespace), domString(localName)) != null;
};
Element.prototype.hasAttributes = function () { return K.attrNames(idOf(this)).length > 0; };
Element.prototype.getAttributeNames = function () { return listSlice(K.attrNames(idOf(this))); };
Element.prototype.toggleAttribute = function (qualifiedName, force) {
  var what = "Failed to execute 'toggleAttribute' on 'Element'";
  needArgs(arguments, 1, what);
  var n = attrQualifiedName(this, validAttributeName(domString(qualifiedName), what)), a = K.attrNamed(idOf(this), n);
  if (a == null) {
    if (force === undefined || force) { setAttr(this, n, ''); return true; }
    return false;
  }
  if (force === undefined || !force) { removeAttrNS(this, a[0], a[2]); return false; }
  return true;
};
def(Element.prototype, 'attributes', function () { idOf(this); return attributesOf(this); });
Element.prototype.getAttributeNode = function (qualifiedName) {
  needArgs(arguments, 1, "Failed to execute 'getAttributeNode' on 'Element'");
  return namedAttr(wrap(idOf(this)), qualifiedName);
};
Element.prototype.getAttributeNodeNS = function (namespace, localName) {
  needArgs(arguments, 2, "Failed to execute 'getAttributeNodeNS' on 'Element'");
  var el = wrap(idOf(this)), a = attrEntry(el, nsKey(namespace), domString(localName));
  return a == null ? null : attrNode(el, a);
};
Element.prototype.setAttributeNode = function (attr) {
  var what = "Failed to execute 'setAttributeNode' on 'Element'";
  needArgs(arguments, 1, what);
  return setAttrNode(wrap(idOf(this)), attrArg(attr, what), what);
};
Element.prototype.setAttributeNodeNS = function (attr) {
  var what = "Failed to execute 'setAttributeNodeNS' on 'Element'";
  needArgs(arguments, 1, what);
  return setAttrNode(wrap(idOf(this)), attrArg(attr, what), what);
};
Element.prototype.removeAttributeNode = function (attr) {
  var what = "Failed to execute 'removeAttributeNode' on 'Element'";
  needArgs(arguments, 1, what);
  var el = wrap(idOf(this)), s = attrOfNode(attrArg(attr, what));
  if (s.owner !== el) throw new DOMException(what + ': The node provided is owned by another element.', 'NotFoundError');
  removeAttrNS(el, s.ns, s.local);
  return attr;
};
/* The IDL attribute [prop] that reflects the content attribute [attr] as a string. */
function reflect(proto, prop, attr) {
  def(proto, prop, function () { var v = K.attr(idOf(this), attr); return v == null ? '' : v; }, function (v) { setAttr(this, attr, domString(v)); });
}
reflect(Element.prototype, 'id', 'id');
reflect(Element.prototype, 'className', 'class');
reflect(Element.prototype, 'slot', 'slot');
/* classList, whose setter sets its value ([PutForwards=value]). */
def(Element.prototype, 'classList', function () { idOf(this); return tokenList(this, 'class'); },
  function (v) { idOf(this); tokenList(this, 'class').value = v; });
Element.prototype.matches = function (selectors) {
  var id = idOf(this), what = "Failed to execute 'matches' on 'Element'";
  return matchesId(id, selectorsArg(arguments, what), what);
};
/* An alias of matches, which browsers keep, and which names itself in its errors. */
Element.prototype.webkitMatchesSelector = function (selectors) {
  var id = idOf(this), what = "Failed to execute 'webkitMatchesSelector' on 'Element'";
  return matchesId(id, selectorsArg(arguments, what), what);
};
Element.prototype.closest = function (selectors) {
  var id = idOf(this), what = "Failed to execute 'closest' on 'Element'";
  return wrap(closestId(id, selectorsArg(arguments, what), what));
};
/* In an XML document, markup goes in and out as XML, as in a browser, and markup that is not
   well-formed is refused with a SyntaxError (DOM Parsing and Serialization, 2.3; #548). */
function inXmlDocument(id) { return !isHtmlDocument(ownerDocId(id)); }
function checkMarkup(error, what) {
  if (error === 'SyntaxError') throw new DOMException(what + ': The provided markup is invalid XML, and therefore cannot be inserted into an XML document.', error);
  if (error === 'NamespaceError') throw new DOMException(what + ': An attribute of the provided markup is in a namespace prefix that is not declared.', error);
  check(error, what);
}
def(Element.prototype, 'innerHTML', function () {
  var id = idOf(this);
  return inXmlDocument(id) ? K.xml(id, true) : K.html(id, false);
}, function (v) {
  var id = idOf(this);
  checkMarkup(K.setHtml(id, v == null ? '' : String(v), inXmlDocument(id)), "Failed to set the 'innerHTML' property on 'Element'");
  markMarkupScripts(id);
  startParsedImages(id);
});
def(Element.prototype, 'outerHTML', function () {
  var id = idOf(this);
  return inXmlDocument(id) ? K.xml(id, false) : K.html(id, true);
}, function (v) {
  var id = idOf(this), p = K.parent(id); if (p == null) return;
  var what = "Failed to set the 'outerHTML' property on 'Element'";
  if (K.kind(p) === 9) check('NoModificationAllowedError', what);
  var made = K.parseFragment(K.kind(p) === 1 ? p : null, v == null ? '' : String(v), inXmlDocument(id));
  checkMarkup(made[1], what);
  markMarkupScripts(made[0]);
  startParsedImages(made[0]);
  check(K.replace(p, made[0], id), what);
});
var ADJACENT_POSITIONS = nameSet(['beforebegin', 'afterbegin', 'beforeend', 'afterend']);
Element.prototype.insertAdjacentHTML = function (position, html) {
  var id = idOf(this), what = "Failed to execute 'insertAdjacentHTML' on 'Element'";
  position = String(position);
  if (!ADJACENT_POSITIONS[StringToLowerCase(position)]) {
    throw new DOMException(what + ": The value provided ('" + position + "') is not one of 'beforeBegin', 'afterBegin', 'beforeEnd', or 'afterEnd'.", 'SyntaxError');
  }
  checkMarkup(K.insertHtml(id, position, String(html), inXmlDocument(id)), what);
  markMarkupScripts(K.parent(id) == null ? id : K.parent(id));
  startParsedImages(K.parent(id) == null ? id : K.parent(id));
};
/* Puts [node] at [position] of [el], as insertAdjacentElement does; null where el has no parent to put it by. */
function insertAdjacent(el, position, node, what) {
  var id = idOf(el), p = K.parent(id);
  switch (StringToLowerCase(String(position))) {
    case 'beforebegin': if (p == null) return null; insertNode(p, node, el, what); break;
    case 'afterbegin': insertNode(id, node, wrap(K.child(id, false, false)), what); break;
    case 'beforeend': insertNode(id, node, null, what); break;
    case 'afterend': if (p == null) return null; insertNode(p, node, wrap(siblingId(id, 1, false)), what); break;
    default: throw new DOMException('not a position: ' + position, 'SyntaxError');
  }
  return node;
}
Element.prototype.insertAdjacentElement = function (position, el) { return insertAdjacent(this, position, el, 'insertAdjacentElement'); };
Element.prototype.insertAdjacentText = function (position, text) { insertAdjacent(this, position, textNode(text), 'insertAdjacentText'); };
def(Element.prototype, 'nextElementSibling', function () { return wrap(siblingId(idOf(this), 1, true)); });
def(Element.prototype, 'previousElementSibling', function () { return wrap(siblingId(idOf(this), -1, true)); });
/* The box of [el], in CSS pixels, as [x, y, width, height]. */
function boxOf(el) { return K.rect(idOf(el)) || [0, 0, 0, 0]; }
Element.prototype.getBoundingClientRect = function () { var r = boxOf(this); return newRect(DOMRect, r[0], r[1], r[2], r[3]); };
Element.prototype.getClientRects = function () {
  var r = boxOf(this);
  return makeList(DOMRectList.prototype, STATIC, fixedSource(r[2] || r[3] ? [newRect(DOMRect, r[0], r[1], r[2], r[3])] : []), null);
};
def(Element.prototype, 'clientLeft', function () { return MathRound(K.clientOrigin(idOf(this))[0]); });
def(Element.prototype, 'clientTop', function () { return MathRound(K.clientOrigin(idOf(this))[1]); });
def(Element.prototype, 'clientWidth', function () { return MathRound(boxOf(this)[2]); });
def(Element.prototype, 'clientHeight', function () { return MathRound(boxOf(this)[3]); });
def(Element.prototype, 'scrollWidth', function () { return MathRound(boxOf(this)[2]); });
def(Element.prototype, 'scrollHeight', function () { return MathRound(boxOf(this)[3]); });
def(Element.prototype, 'scrollTop', function () { return 0; }, function () {});
def(Element.prototype, 'scrollLeft', function () { return 0; }, function () {});
Element.prototype.scrollIntoView = function () {};
Element.prototype.scrollTo = function () {};
/* A promise that is already fulfilled, made by the Promise this DOM took. */
function resolved(v) { return new Promise(function (resolve) { resolve(v); }); }
/* A promise that is already rejected with [e], made the same way. */
function rejected(e) { return new Promise(function (resolve, reject) { reject(e); }); }
Element.prototype.animate = function () { return { finished: resolved(), cancel: function () {}, play: function () {}, pause: function () {} }; };
defineInterface(Element, 'Element', Node);

/* True when [s] holds ASCII whitespace, which no token of a DOMTokenList may. */
function hasAsciiSpace(s) {
  for (var i = 0; i < s.length; i++) {
    var c = StringCharCodeAt(s, i);
    if (c === 32 || c === 9 || c === 10 || c === 12 || c === 13) return true;
  }
  return false;
}

/* ---- CSSStyleDeclaration, of CSSOM, 6.6 ----
   The declarations of an element's style attribute, or the computed values of its properties. A
   declaration is a legacy platform object of Web IDL, 3.9, whose indices name its properties; a
   CSS property, in camel case or dashed, comes before what the object inherits, as an attribute of
   the interface would, and any other key is a plain property of the object, as in a browser. */
/* A property name as CSSOM takes it: lowercased, but for a custom property. */
function propertyName(name) { name = domString(name); return StringSubstring(name, 0, 2) === '--' ? name : asciiLowerCase(name); }
function parseStyle(text) {
  var out = [];
  var parts = [], depth = 0, quote = '', start = 0;
  for (var i = 0; i < text.length; i++) {
    var c = StringCharAt(text, i);
    if (quote) { if (c === quote) quote = ''; }
    else if (c === '"' || c === "'") quote = c;
    else if (c === '(') depth++;
    else if (c === ')') depth--;
    else if (c === ';' && depth === 0) { ArrayPush(parts, StringSubstring(text, start, i)); start = i + 1; }
  }
  ArrayPush(parts, StringSubstring(text, start));
  for (var j = 0; j < parts.length; j++) {
    var colon = StringIndexOf(parts[j], ':');
    if (colon < 0) continue;
    var name = propertyName(StringTrim(StringSubstring(parts[j], 0, colon)));
    var value = StringTrim(StringSubstring(parts[j], colon + 1));
    var important = RegExpTest(RE_IMPORTANT, value);
    if (important) value = StringTrim(RegExpReplace(RE_IMPORTANT, value, ''));
    if (name.length) ArrayPush(out, { __proto__: null, name: name, value: value, important: important });
  }
  return out;
}
var CSSStyleDeclaration = abstractInterface('CSSStyleDeclaration');
var styles = new WeakMap(), inlineStyles = new WeakMap();
function styleState(o) {
  var s = o !== null && typeof o === 'object' ? WeakMapGet(styles, o) : undefined;
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
/* The declarations of [s]: a computed style lists none, as the host answers it a property at a time. */
function styleDecls(s) { return s.computed ? [] : parseStyle(K.attr(idOf(s.el), 'style') || ''); }
function writeStyle(s, decls) {
  var text = '';
  for (var i = 0; i < decls.length; i++) text += (i ? ' ' : '') + decls[i].name + ': ' + decls[i].value + (decls[i].important ? ' !important' : '') + ';';
  if (text.length) K.setAttr(idOf(s.el), 'style', text); else K.removeAttr(idOf(s.el), 'style');
}
function styleValue(s, name) {
  if (s.computed) return K.computed(idOf(s.el), name) || '';
  var d = styleDecls(s);
  for (var i = d.length - 1; i >= 0; i--) if (d[i].name === name) return cssValue(d[i].value);
  return '';
}
function stylePriority(s, name) {
  var d = styleDecls(s);
  for (var i = d.length - 1; i >= 0; i--) if (d[i].name === name) return d[i].important ? 'important' : '';
  return '';
}
function writable(s, what) {
  if (s.computed) {
    throw new DOMException("Failed to execute '" + what + "' on 'CSSStyleDeclaration': These styles are computed, and therefore read-only.", 'NoModificationAllowedError');
  }
}
/* Whether [name] is a property a declaration takes: a custom property or a CSS property it knows. */
function knownProperty(name) { return StringSubstring(name, 0, 2) === '--' || cssProperty(name) !== null; }
function removeStyle(s, name) {
  writable(s, 'removeProperty');
  var old = styleValue(s, name);
  var d = styleDecls(s), kept = listFilter(d, function (x) { return x.name !== name; });
  if (kept.length !== d.length) writeStyle(s, kept);
  return old;
}
function setStyle(s, name, value, priority) {
  writable(s, 'setProperty');
  if (!knownProperty(name)) return;
  var v = value === null ? '' : domString(value);
  if (v === '') { removeStyle(s, name); return; }
  var p = priority === undefined ? '' : domString(priority);
  if (p !== '' && asciiLowerCase(p) !== 'important') return;
  var d = listFilter(styleDecls(s), function (x) { return x.name !== name; });
  ArrayPush(d, { __proto__: null, name: name, value: v, important: p !== '' });
  writeStyle(s, d);
}
(function (p) {
  def(p, 'cssText', function () { var s = styleState(this); return s.computed ? '' : K.attr(idOf(s.el), 'style') || ''; }, function (v) {
    var s = styleState(this);
    writable(s, 'cssText');
    var text = v === null ? '' : domString(v);
    if (text === '') K.removeAttr(idOf(s.el), 'style'); else K.setAttr(idOf(s.el), 'style', text);
  });
  def(p, 'length', function () { return styleDecls(styleState(this)).length; });
  def(p, 'parentRule', function () { styleState(this); return null; });
  def(p, 'cssFloat', function () { return styleValue(styleState(this), 'float'); }, function (v) { setStyle(styleState(this), 'float', v, ''); });
  p.item = function (index) { var d = styleDecls(styleState(this)), i = unsignedLong(index); return i < d.length ? d[i].name : ''; };
  p.getPropertyValue = function (property) { return styleValue(styleState(this), propertyName(property)); };
  p.getPropertyPriority = function (property) { return stylePriority(styleState(this), propertyName(property)); };
  p.setProperty = function (property, value, priority) {
    var s = styleState(this);
    writable(s, 'setProperty');
    setStyle(s, propertyName(property), value, priority);
  };
  p.removeProperty = function (property) {
    var s = styleState(this);
    writable(s, 'removeProperty');
    var name = propertyName(property);
    return knownProperty(name) ? removeStyle(s, name) : '';
  };
})(CSSStyleDeclaration.prototype);
defineInterface(CSSStyleDeclaration, 'CSSStyleDeclaration');
var STYLE_HANDLER = {
  __proto__: null,
  get: function (t, key, receiver) {
    if (typeof key === 'string' && !ObjectHasOwn(t, key)) {
      var s = WeakMapGet(styles, t), i = arrayIndex(key);
      if (i >= 0) { var d = styleDecls(s); return i < d.length ? d[i].name : undefined; }
      var name = cssProperty(key);
      if (name !== null) return styleValue(s, name);
    }
    return receiverGet(t, key, receiver);
  },
  set: function (t, key, value) {
    if (typeof key === 'string' && !ObjectHasOwn(t, key)) {
      if (arrayIndex(key) >= 0) return false;
      var name = cssProperty(key);
      if (name !== null) { setStyle(WeakMapGet(styles, t), name, value, ''); return true; }
    }
    return ReflectSet(t, key, value);
  },
  has: function (t, key) {
    if (typeof key === 'string') {
      var i = arrayIndex(key);
      if (i >= 0) return i < styleDecls(WeakMapGet(styles, t)).length;
      if (cssProperty(key) !== null) return true;
    }
    return ReflectHas(t, key);
  },
  ownKeys: function (t) {
    var d = styleDecls(WeakMapGet(styles, t)), out = [], own = ReflectOwnKeys(t);
    for (var i = 0; i < d.length; i++) ArrayPush(out, String(i));
    for (var j = 0; j < own.length; j++) ArrayPush(out, own[j]);
    return out;
  },
  getOwnPropertyDescriptor: function (t, key) {
    var i = arrayIndex(key);
    if (i >= 0) {
      var d = styleDecls(WeakMapGet(styles, t));
      return i < d.length ? { __proto__: null, value: d[i].name, writable: false, enumerable: true, configurable: true } : undefined;
    }
    return ObjectGetOwnPropertyDescriptor(t, key);
  },
  defineProperty: function (t, key, desc) { return arrayIndex(key) >= 0 ? false : ReflectDefineProperty(t, key, ownDescriptor(desc)); },
  deleteProperty: function (t, key) {
    var i = arrayIndex(key);
    return i >= 0 ? i >= styleDecls(WeakMapGet(styles, t)).length : ReflectDeleteProperty(t, key);
  },
  preventExtensions: function () { return false; }
};
/* A style declaration of [el]: its style attribute's, or its computed one for [computed]. */
function makeStyle(el, computed) {
  var t = ObjectCreate(CSSStyleDeclaration.prototype), p = new Proxy(t, STYLE_HANDLER), s = { __proto__: null, el: el, computed: computed };
  WeakMapSet(styles, t, s);
  WeakMapSet(styles, p, s);
  return p;
}
function styleOf(el) {
  var style = WeakMapGet(inlineStyles, el);
  if (style === undefined) { style = makeStyle(el, false); WeakMapSet(inlineStyles, el, style); }
  return style;
}
"""

/**
 * The lists of [DOM_PRELUDE] (#542): `NodeList`, `HTMLCollection`, `DOMTokenList`, `Attr` and `NamedNodeMap`, and the rectangles of Geometry Interfaces.
 */
internal const val DOM_PRELUDE_COLLECTIONS: String = """/* ---- lists (#542) ----
   A NodeList, an HTMLCollection and the other lists of the DOM are legacy platform objects of Web
   IDL, 3.9: a proxy over an object of the list's interface answers an array index with an item,
   and a list with named properties a name with one too. A live list reads its items again from
   its source once the host's count of the changes to the tree moved, so a script that holds one
   sees the tree as it is now; a static list keeps the items it was made with. */
var lists = new WeakMap();
var STATIC = 0, LIVE = 1, ALWAYS = 2;
/* The number an array index names, or -1 for any other key. */
function arrayIndex(key) {
  if (typeof key !== 'string') return -1;
  var n = +key;
  return n >= 0 && n < 4294967295 && MathFloor(n) === n && String(n) === key ? n : -1;
}
function listState(o) {
  var s = o !== null && typeof o === 'object' ? WeakMapGet(lists, o) : undefined;
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
/* The items of a list as its source answers them: node ids, or the values themselves. */
function listItems(s) {
  if (s.items === null || s.mode === ALWAYS || (s.mode === LIVE && s.version !== K.version())) {
    var source = s.source;
    if (s.mode === LIVE) s.version = K.version();
    s.items = source();
  }
  return s.items;
}
function listItem(s, i) {
  var items = listItems(s), w = s.wrap;
  if (i >= items.length) return undefined;
  return w === null ? items[i] : w(items[i]);
}
/* The item a list names [key] with, or undefined. */
function listNamed(s, key) {
  var named = s.named;
  return named === null || typeof key !== 'string' || key === '' ? undefined : named(listItems(s), key);
}
var LIST_HANDLER = {
  __proto__: null,
  get: function (t, key, receiver) {
    var s = WeakMapGet(lists, t), i = arrayIndex(key);
    if (i >= 0) return listItem(s, i);
    if (s.named !== null && !ReflectHas(t, key)) {
      var n = listNamed(s, key);
      if (n !== undefined) return n;
    }
    return receiverGet(t, key, receiver);
  },
  set: function (t, key, value) {
    var s = WeakMapGet(lists, t), i = arrayIndex(key), setIndex = s.setIndex;
    if (i >= 0) {
      if (setIndex === null) return false;
      setIndex(i, value);
      return true;
    }
    if (s.named !== null && !ReflectHas(t, key) && listNamed(s, key) !== undefined) return false;
    return ReflectSet(t, key, value);
  },
  has: function (t, key) {
    var s = WeakMapGet(lists, t), i = arrayIndex(key);
    if (i >= 0) return i < listItems(s).length;
    if (s.named !== null && !ReflectHas(t, key) && listNamed(s, key) !== undefined) return true;
    return ReflectHas(t, key);
  },
  ownKeys: function (t) {
    var s = WeakMapGet(lists, t), items = listItems(s), out = [], names = s.names;
    for (var i = 0; i < items.length; i++) ArrayPush(out, String(i));
    if (names !== null) {
      var all = names(items);
      for (var j = 0; j < all.length; j++) if (!ReflectHas(t, all[j])) ArrayPush(out, all[j]);
    }
    var own = ReflectOwnKeys(t);
    for (var k = 0; k < own.length; k++) ArrayPush(out, own[k]);
    return out;
  },
  getOwnPropertyDescriptor: function (t, key) {
    var s = WeakMapGet(lists, t), i = arrayIndex(key);
    if (i >= 0) {
      if (i >= listItems(s).length) return undefined;
      return { __proto__: null, value: listItem(s, i), writable: s.setIndex !== null, enumerable: true, configurable: true };
    }
    if (s.named !== null && !ReflectHas(t, key)) {
      var n = listNamed(s, key);
      if (n !== undefined) return { __proto__: null, value: n, writable: false, enumerable: false, configurable: true };
    }
    return ObjectGetOwnPropertyDescriptor(t, key);
  },
  defineProperty: function (t, key, desc) {
    var s = WeakMapGet(lists, t), i = arrayIndex(key), setIndex = s.setIndex;
    if (i >= 0) {
      if (setIndex === null || !ObjectHasOwn(desc, 'value') || ObjectHasOwn(desc, 'get') || ObjectHasOwn(desc, 'set')) return false;
      setIndex(i, desc.value);
      return true;
    }
    if (s.named !== null && !ObjectHasOwn(t, key) && listNamed(s, key) !== undefined) return false;
    return ReflectDefineProperty(t, key, ownDescriptor(desc));
  },
  deleteProperty: function (t, key) {
    var s = WeakMapGet(lists, t), i = arrayIndex(key);
    if (i >= 0) return i >= listItems(s).length;
    if (s.named !== null && !ReflectHas(t, key) && listNamed(s, key) !== undefined) return false;
    return ReflectDeleteProperty(t, key);
  },
  preventExtensions: function () { return false; }
};
/* A list of [proto]'s interface whose items [source] answers, kept as they are for STATIC, read
   again after a change to the tree for LIVE, and on each use for ALWAYS. [wrapItem] makes an
   item of what the source answers (a node of an id unless given), [named] answers the item of a
   name and [names] the names a list has, for one with named properties. */
function makeList(proto, mode, source, wrapItem, named, names) {
  var t = ObjectCreate(proto);
  var s = { __proto__: null, mode: mode, source: source, wrap: wrapItem === undefined ? wrap : wrapItem,
    named: named || null, names: names || null, items: null, version: -1, setIndex: null, owner: null };
  var p = new Proxy(t, LIST_HANDLER);
  WeakMapSet(lists, t, s);
  WeakMapSet(lists, p, s);
  return p;
}
function fixedSource(items) { return function () { return items; }; }
/* The members of an iterable list, of Web IDL, 3.7.8: the methods of Array.prototype. */
function iterableList(proto, forEachToo) {
  if (forEachToo) {
    proto.entries = ArrayEntries; proto.keys = ArrayKeys; proto.values = ArrayValues; proto.forEach = ArrayForEach;
  }
  ObjectDefineProperty(proto, SymbolIterator, { __proto__: null, value: ArrayValues, writable: true, configurable: true });
}
function listLength(proto) { def(proto, 'length', function () { return listItems(listState(this)).length; }); }
function listItemMethod(proto) {
  proto.item = function (index) { var v = listItem(listState(this), unsignedLong(index)); return v === undefined ? null : v; };
}

/* NodeList, of the DOM Standard, 4.2.10.1. */
var NodeList = abstractInterface('NodeList');
listLength(NodeList.prototype);
listItemMethod(NodeList.prototype);
iterableList(NodeList.prototype, true);
defineInterface(NodeList, 'NodeList');
/* A static NodeList of [ids]. */
function staticNodes(ids) { return makeList(NodeList.prototype, STATIC, fixedSource(listSlice(ids || []))); }
/* A live NodeList of what [source] answers. */
function liveNodes(source) { return makeList(NodeList.prototype, LIVE, source); }

/* HTMLCollection, of the DOM Standard, 4.2.10.2: its named properties are the ids of its elements
   and the names of those in the HTML namespace. */
var HTMLCollection = abstractInterface('HTMLCollection');
listLength(HTMLCollection.prototype);
listItemMethod(HTMLCollection.prototype);
HTMLCollection.prototype.namedItem = function (name) { var v = listNamed(listState(this), domString(name)); return v === undefined ? null : v; };
iterableList(HTMLCollection.prototype, false);
defineInterface(HTMLCollection, 'HTMLCollection');
function namedElement(ids, key) {
  for (var i = 0; i < ids.length; i++) {
    if (K.attr(ids[i], 'id') === key || (K.attr(ids[i], 'name') === key && namespaceOfId(ids[i]) === XHTML_NS)) return wrap(ids[i]);
  }
  return undefined;
}
function collectionNames(ids) {
  var out = [];
  for (var i = 0; i < ids.length; i++) {
    var id = K.attr(ids[i], 'id'), name = K.attr(ids[i], 'name');
    if (id && ArrayIndexOf(out, id) < 0) ArrayPush(out, id);
    if (name && namespaceOfId(ids[i]) === XHTML_NS && ArrayIndexOf(out, name) < 0) ArrayPush(out, name);
  }
  return out;
}
/* A live HTMLCollection of the elements [source] answers, as ids. */
function liveElements(source, proto) { return makeList(proto || HTMLCollection.prototype, LIVE, source, wrap, namedElement, collectionNames); }
/* The collection a [key] of [owner] answers each time, made the first time by [make]. */
var listCaches = new WeakMap();
function cachedList(owner, key, make) {
  var cache = WeakMapGet(listCaches, owner);
  if (cache === undefined) { cache = ObjectCreate(null); WeakMapSet(listCaches, owner, cache); }
  return cache[key] || (cache[key] = make());
}

/* The elements under [id] in tree order, as ids, that [keep] keeps, or all of them. */
function descendants(id, keep) {
  var all = queryAll(id, '*');
  return keep ? listFilter(all, keep) : all;
}

/* ---- DOMTokenList, of the DOM Standard, 4.2.10.3 ----
   The tokens of an element's attribute as an ordered set, a live list whose changes write the
   attribute back. One element has one list for each attribute. */
var DOMTokenList = abstractInterface('DOMTokenList');
function tokenState(list) {
  var s = listState(list);
  if (s.owner === null) throw new TypeError('Illegal invocation');
  return s;
}
/* The ordered set of the tokens of [value], of the DOM Standard, 4.2.10.3. */
function tokenSet(value) {
  var all = asciiTokens(value || ''), out = [];
  for (var i = 0; i < all.length; i++) if (ArrayIndexOf(out, all[i]) < 0) ArrayPush(out, all[i]);
  return out;
}
function validToken(t) {
  t = domString(t);
  if (!t.length) throw new DOMException('The token provided must not be empty.', 'SyntaxError');
  if (hasAsciiSpace(t)) throw new DOMException("The token provided ('" + t + "') contains HTML space characters, which are not valid in tokens.", 'InvalidCharacterError');
  return t;
}
/* The update steps: the set written back, unless the element has no such attribute and the set is empty. */
function writeTokens(s, items) {
  var el = s.owner;
  if (K.attr(idOf(el), s.attr) == null && !items.length) return;
  setAttr(el, s.attr, ArrayJoin(items, ' '));
}
function tokensOf(s) { return listSlice(listItems(s)); }
listLength(DOMTokenList.prototype);
listItemMethod(DOMTokenList.prototype);
DOMTokenList.prototype.contains = function (token) { return ArrayIndexOf(listItems(tokenState(this)), domString(token)) >= 0; };
DOMTokenList.prototype.add = function () {
  var s = tokenState(this), add = [];
  for (var i = 0; i < arguments.length; i++) ArrayPush(add, validToken(arguments[i]));
  var items = tokensOf(s);
  for (var j = 0; j < add.length; j++) if (ArrayIndexOf(items, add[j]) < 0) ArrayPush(items, add[j]);
  writeTokens(s, items);
};
DOMTokenList.prototype.remove = function () {
  var s = tokenState(this), remove = [];
  for (var i = 0; i < arguments.length; i++) ArrayPush(remove, validToken(arguments[i]));
  writeTokens(s, listFilter(tokensOf(s), function (t) { return ArrayIndexOf(remove, t) < 0; }));
};
DOMTokenList.prototype.toggle = function (token, force) {
  var s = tokenState(this), t = validToken(token), items = tokensOf(s), has = ArrayIndexOf(items, t) >= 0;
  if (has) {
    if (force === undefined || !force) { writeTokens(s, listFilter(items, function (x) { return x !== t; })); return false; }
    return true;
  }
  if (force === undefined || force) { ArrayPush(items, t); writeTokens(s, items); return true; }
  return false;
};
DOMTokenList.prototype.replace = function (token, newToken) {
  var s = tokenState(this), a = validToken(token), b = validToken(newToken), items = tokensOf(s);
  if (ArrayIndexOf(items, a) < 0) return false;
  var out = [];
  for (var i = 0; i < items.length; i++) {
    var t = items[i] === a || items[i] === b ? b : items[i];
    if (ArrayIndexOf(out, t) < 0) ArrayPush(out, t);
  }
  writeTokens(s, out);
  return true;
};
DOMTokenList.prototype.supports = function (token) {
  var s = tokenState(this), supported = s.supported;
  if (supported === null) throw new TypeError("Failed to execute 'supports' on 'DOMTokenList': DOMTokenList has no supported tokens.");
  return supported[asciiLowerCase(domString(token))] === true;
};
def(DOMTokenList.prototype, 'value', function () { var s = tokenState(this); return K.attr(idOf(s.owner), s.attr) || ''; },
  function (v) { var s = tokenState(this); setAttr(s.owner, s.attr, domString(v)); });
DOMTokenList.prototype.toString = function () { var s = tokenState(this); return K.attr(idOf(s.owner), s.attr) || ''; };
iterableList(DOMTokenList.prototype, true);
defineInterface(DOMTokenList, 'DOMTokenList');
/* The DOMTokenList of [el]'s [attr], whose supported tokens are [supported], or none. */
function tokenList(el, attr, supported) {
  return cachedList(el, 'tokens ' + attr, function () {
    var list = makeList(DOMTokenList.prototype, LIVE, function () { return tokenSet(K.attr(el.__id, attr)); }, null);
    var s = WeakMapGet(lists, list);
    s.owner = el; s.attr = attr; s.supported = supported || null;
    return list;
  });
}

/* ---- Attr and NamedNodeMap, of the DOM Standard, 4.9.1 and 4.9.2 ----
   An attribute of an element is one Attr while it is there; one that was taken off, or made by
   createAttribute, keeps its name and value for itself. An Attr keeps its namespace and prefix as
   the host does, '' for none (#545). */
var attrs = new WeakMap();
var Attr = abstractInterface('Attr', Node);
function attrOfNode(a) {
  var s = a !== null && typeof a === 'object' ? WeakMapGet(attrs, a) : undefined;
  if (s === undefined) throw new TypeError('Illegal invocation');
  return s;
}
/* [a] as an argument of the type Attr, or a TypeError. */
function attrArg(a, what) {
  if (a === null || typeof a !== 'object' || WeakMapGet(attrs, a) === undefined) throw new TypeError(what + ": parameter 1 is not of type 'Attr'.");
  return a;
}
function newAttr(ns, prefix, local, value, owner) {
  var a = ObjectCreate(Attr.prototype);
  WeakMapSet(attrs, a, { __proto__: null, ns: ns, prefix: prefix, local: local, value: value, owner: owner });
  return a;
}
function attrQualified(s) { return s.prefix === '' ? s.local : s.prefix + ':' + s.local; }
/* The Attr of [el]'s attribute [entry], as the host answers one, which it has. */
var attrNodes = new WeakMap();
function attrNodeCache(el) {
  var cache = WeakMapGet(attrNodes, el);
  if (cache === undefined) { cache = ObjectCreate(null); WeakMapSet(attrNodes, el, cache); }
  return cache;
}
function attrNode(el, entry) {
  var cache = attrNodeCache(el), key = entry[0] + '\u0000' + entry[2], a = cache[key];
  if (a && attrOfNode(a).owner === el) { attrOfNode(a).prefix = entry[1]; return a; }
  return (cache[key] = newAttr(entry[0], entry[1], entry[2], null, el));
}
function attrValue(s) { if (s.owner === null) return s.value; var v = K.attrNS(s.owner.__id, s.ns, s.local); return v == null ? s.value || '' : v; }
/* Takes [a] off its element, keeping its value. */
function detachAttr(a) {
  var s = attrOfNode(a);
  if (s.owner === null) return;
  s.value = attrValue(s);
  var cache = attrNodeCache(s.owner), key = s.ns + '\u0000' + s.local;
  if (cache[key] === a) cache[key] = undefined;
  s.owner = null;
}
/* Takes the Attr of [el]'s attribute [local] in [ns] off, if one was made, before the attribute goes. */
function detachCachedAttr(el, ns, local) {
  var cache = WeakMapGet(attrNodes, el), a = cache === undefined ? undefined : cache[ns + '\u0000' + local];
  if (a) detachAttr(a);
}
def(Attr.prototype, 'name', function () { return attrQualified(attrOfNode(this)); });
def(Attr.prototype, 'localName', function () { return attrOfNode(this).local; });
def(Attr.prototype, 'nodeName', function () { return attrQualified(attrOfNode(this)); });
def(Attr.prototype, 'namespaceURI', function () { var ns = attrOfNode(this).ns; return ns === '' ? null : ns; });
def(Attr.prototype, 'prefix', function () { var p = attrOfNode(this).prefix; return p === '' ? null : p; });
def(Attr.prototype, 'ownerElement', function () { return attrOfNode(this).owner; });
def(Attr.prototype, 'specified', function () { attrOfNode(this); return true; });
def(Attr.prototype, 'nodeType', function () { attrOfNode(this); return 2; });
function attrText(name) {
  def(Attr.prototype, name, function () { return attrValue(attrOfNode(this)); }, function (v) {
    var s = attrOfNode(this), value = v === null && name !== 'value' ? '' : domString(v);
    if (s.owner === null) s.value = value; else setAttrNS(s.owner, s.ns, s.prefix, s.local, value);
  });
}
attrText('value'); attrText('nodeValue'); attrText('textContent');
def(Attr.prototype, 'ownerDocument', function () { attrOfNode(this); return document; });
def(Attr.prototype, 'parentNode', function () { attrOfNode(this); return null; });
def(Attr.prototype, 'parentElement', function () { attrOfNode(this); return null; });
def(Attr.prototype, 'childNodes', function () { attrOfNode(this); return cachedList(this, 'childNodes', function () { return staticNodes([]); }); });
def(Attr.prototype, 'firstChild', function () { attrOfNode(this); return null; });
def(Attr.prototype, 'lastChild', function () { attrOfNode(this); return null; });
def(Attr.prototype, 'previousSibling', function () { attrOfNode(this); return null; });
def(Attr.prototype, 'nextSibling', function () { attrOfNode(this); return null; });
def(Attr.prototype, 'isConnected', function () { var s = attrOfNode(this); return s.owner !== null && K.connected(s.owner.__id); });
Attr.prototype.hasChildNodes = function () { attrOfNode(this); return false; };
Attr.prototype.cloneNode = function () { var s = attrOfNode(this); return newAttr(s.ns, s.prefix, s.local, attrValue(s), null); };
Attr.prototype.isSameNode = function (other) { attrOfNode(this); return this === other; };
Attr.prototype.contains = function (other) { attrOfNode(this); return this === other; };
Attr.prototype.getRootNode = function () { attrOfNode(this); return this; };
defineInterface(Attr, 'Attr', Node);

var NamedNodeMap = abstractInterface('NamedNodeMap');
listLength(NamedNodeMap.prototype);
listItemMethod(NamedNodeMap.prototype);
function mapOwner(map) {
  var s = listState(map);
  if (s.owner === null) throw new TypeError('Illegal invocation');
  return s.owner;
}
/* The Attr of [el]'s first attribute of the qualified name [name], or null when it has none. */
function namedAttr(el, name) { var a = attrNamed(el, name); return a == null ? null : attrNode(el, a); }
/* Takes the attribute [entry] of [el] off, as removeNamedItem and removeNamedItemNS do, and answers its Attr. */
function removeAttrEntry(el, entry) {
  var a = attrNode(el, entry);
  removeAttrNS(el, entry[0], entry[2]);
  return a;
}
NamedNodeMap.prototype.getNamedItem = function (qualifiedName) {
  needArgs(arguments, 1, "Failed to execute 'getNamedItem' on 'NamedNodeMap'");
  return namedAttr(mapOwner(this), qualifiedName);
};
NamedNodeMap.prototype.getNamedItemNS = function (namespace, localName) {
  needArgs(arguments, 2, "Failed to execute 'getNamedItemNS' on 'NamedNodeMap'");
  var el = mapOwner(this), a = attrEntry(el, nsKey(namespace), domString(localName));
  return a == null ? null : attrNode(el, a);
};
NamedNodeMap.prototype.setNamedItem = function (attr) {
  var what = "Failed to execute 'setNamedItem' on 'NamedNodeMap'";
  needArgs(arguments, 1, what);
  return setAttrNode(mapOwner(this), attrArg(attr, what), what);
};
NamedNodeMap.prototype.setNamedItemNS = function (attr) {
  var what = "Failed to execute 'setNamedItemNS' on 'NamedNodeMap'";
  needArgs(arguments, 1, what);
  return setAttrNode(mapOwner(this), attrArg(attr, what), what);
};
NamedNodeMap.prototype.removeNamedItem = function (qualifiedName) {
  var what = "Failed to execute 'removeNamedItem' on 'NamedNodeMap'";
  needArgs(arguments, 1, what);
  var el = mapOwner(this), a = attrNamed(el, qualifiedName);
  if (a == null) throw new DOMException(what + ": No item with name '" + domString(qualifiedName) + "' was found.", 'NotFoundError');
  return removeAttrEntry(el, a);
};
NamedNodeMap.prototype.removeNamedItemNS = function (namespace, localName) {
  var what = "Failed to execute 'removeNamedItemNS' on 'NamedNodeMap'";
  needArgs(arguments, 2, what);
  var el = mapOwner(this), ns = nsKey(namespace), local = domString(localName), a = attrEntry(el, ns, local);
  if (a == null) throw new DOMException(what + ": No item with namespace '" + ns + "' and local name '" + local + "' was found.", 'NotFoundError');
  return removeAttrEntry(el, a);
};
iterableList(NamedNodeMap.prototype, false);
defineInterface(NamedNodeMap, 'NamedNodeMap');
/* Sets the attribute [attr] stands for on [el], in place of the one of its namespace and local name,
   and answers the Attr it replaced, or null (DOM Standard, 4.9: set an attribute). */
function setAttrNode(el, attr, what) {
  var s = attrOfNode(attr);
  if (s.owner !== null && s.owner !== el) throw new DOMException(what + ': The node provided is an attribute node that is already an attribute of another Element; attribute nodes must be explicitly cloned.', 'InUseAttributeError');
  var entry = attrEntry(el, s.ns, s.local), old = entry == null ? null : attrNode(el, entry);
  if (old === attr) return attr;
  var value = attrValue(s);
  if (old !== null) detachAttr(old);
  setAttrNS(el, s.ns, s.prefix, s.local, value, true);
  attrNodeCache(el)[s.ns + '\u0000' + s.local] = attr;
  s.owner = el;
  return old;
}
/* The attributes of [el], as the host lists them, each [namespace, prefix, local name, value]. */
function attrEntries(el) {
  var list = K.attrList(el.__id), out = [];
  for (var i = 0; i < list.length; i += 4) ArrayPush(out, [list[i], list[i + 1], list[i + 2], list[i + 3]]);
  return out;
}
/* The names of the named properties of [el]'s NamedNodeMap (DOM Standard, 4.9.1): the qualified names of
   [entries], once each, less those with an uppercase ASCII letter on an HTML element of an HTML document. */
function attrPropertyNames(el, entries) {
  var id = el.__id, lower = namespaceOfId(id) === XHTML_NS && isHtmlDocument(ownerDocId(id)), out = [];
  for (var i = 0; i < entries.length; i++) {
    var e = entries[i], q = e[1] === '' ? e[2] : e[1] + ':' + e[2];
    if (lower && RegExpTest(RE_ASCII_UPPER, q)) continue;
    if (ArrayIndexOf(out, q) < 0) ArrayPush(out, q);
  }
  return out;
}
function attributesOf(el) {
  return cachedList(el, 'attributes', function () {
    var map = makeList(NamedNodeMap.prototype, LIVE, function () { return attrEntries(el); },
      function (entry) { return attrNode(el, entry); },
      function (entries, key) { return ArrayIndexOf(attrPropertyNames(el, entries), key) >= 0 ? namedAttr(el, key) : undefined; },
      function (entries) { return attrPropertyNames(el, entries); });
    WeakMapGet(lists, map).owner = el;
    return map;
  });
}

/* ---- DOMRectReadOnly, DOMRect and DOMRectList, of Geometry Interfaces ---- */
var rects = new WeakMap();
function rectOf(r) {
  var d = r !== null && typeof r === 'object' ? WeakMapGet(rects, r) : undefined;
  if (d === undefined) throw new TypeError('Illegal invocation');
  return d;
}
function initRect(self, ctor, name, args) {
  if (!isA(self, ctor) || WeakMapHas(rects, self)) throw new TypeError("Failed to construct '" + name + "': Please use the 'new' operator, this DOM object constructor cannot be called as a function.");
  WeakMapSet(rects, self, { __proto__: null, x: args.length > 0 && args[0] !== undefined ? +args[0] : 0,
    y: args.length > 1 && args[1] !== undefined ? +args[1] : 0, width: args.length > 2 && args[2] !== undefined ? +args[2] : 0,
    height: args.length > 3 && args[3] !== undefined ? +args[3] : 0 });
}
function DOMRectReadOnly() { initRect(this, DOMRectReadOnly, 'DOMRectReadOnly', arguments); }
function DOMRect() { initRect(this, DOMRect, 'DOMRect', arguments); }
DOMRect.prototype = ObjectCreate(DOMRectReadOnly.prototype);
(function (names) {
  for (var i = 0; i < names.length; i++) (function (n) {
    def(DOMRectReadOnly.prototype, n, function () { return rectOf(this)[n]; });
    def(DOMRect.prototype, n, function () { return rectOf(this)[n]; }, function (v) { rectOf(this)[n] = +v; });
  })(names[i]);
})(['x', 'y', 'width', 'height']);
def(DOMRectReadOnly.prototype, 'top', function () { var r = rectOf(this); return MathMin(r.y, r.y + r.height); });
def(DOMRectReadOnly.prototype, 'right', function () { var r = rectOf(this); return MathMax(r.x, r.x + r.width); });
def(DOMRectReadOnly.prototype, 'bottom', function () { var r = rectOf(this); return MathMax(r.y, r.y + r.height); });
def(DOMRectReadOnly.prototype, 'left', function () { var r = rectOf(this); return MathMin(r.x, r.x + r.width); });
DOMRectReadOnly.prototype.toJSON = function () {
  var r = rectOf(this);
  return { x: r.x, y: r.y, width: r.width, height: r.height, top: MathMin(r.y, r.y + r.height), right: MathMax(r.x, r.x + r.width),
    bottom: MathMax(r.y, r.y + r.height), left: MathMin(r.x, r.x + r.width) };
};
function rectFrom(ctor, other) {
  var o = other == null ? { __proto__: null } : other, r = ObjectCreate(ctor.prototype);
  WeakMapSet(rects, r, { __proto__: null, x: o.x === undefined ? 0 : +o.x, y: o.y === undefined ? 0 : +o.y,
    width: o.width === undefined ? 0 : +o.width, height: o.height === undefined ? 0 : +o.height });
  return r;
}
/* A new rectangle of [ctor]'s interface. */
function newRect(ctor, x, y, width, height) {
  var r = ObjectCreate(ctor.prototype);
  WeakMapSet(rects, r, { __proto__: null, x: +x, y: +y, width: +width, height: +height });
  return r;
}
DOMRectReadOnly.fromRect = function (other) { return rectFrom(DOMRectReadOnly, other); };
DOMRect.fromRect = function (other) { return rectFrom(DOMRect, other); };
defineInterface(DOMRectReadOnly, 'DOMRectReadOnly');
defineInterface(DOMRect, 'DOMRect', DOMRectReadOnly);
var DOMRectList = abstractInterface('DOMRectList');
listLength(DOMRectList.prototype);
listItemMethod(DOMRectList.prototype);
iterableList(DOMRectList.prototype, false);
defineInterface(DOMRectList, 'DOMRectList');
"""
