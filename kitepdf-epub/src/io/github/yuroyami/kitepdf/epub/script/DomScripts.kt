package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] that runs the script elements a script inserts (#935), as the steps
 * of HTML, 4.12.1.1, "prepare the script element", run them. The host runs the script elements
 * the markup holds, in its own order: these are the others.
 */
internal const val DOM_PRELUDE_SCRIPTS: String = """/* ---- scripts that a script inserts, of HTML 4.12.1.1 (#935) ----
   A script element runs once: its number goes into startedScripts when it starts. The parser's
   own scripts, which the host runs, are marked as they are found, and so are the scripts that
   markup parsing made, which never run (HTML, 8.4: innerHTML and its kin). Any other script
   element runs when it is connected to the book's document with a src or some text: an inline
   one at once, one with a src in a task, as an async script, with load or error after it. */
var startedScripts = new Map(), scriptLoads = [];
/* A call of eval by another name evaluates in the global scope, as a script element does. */
var globalEval = global.eval;
/* How many script elements scripts made: until one did, an insertion has none to look for. */
var scriptsMade = 0;
/* The script elements at and under [id], in tree order, not looking inside one. The host walks
   the tree, in one call where a walk here cost four for each node (#955). */
function scriptElementsAt(id) { return K.scripts(id); }
/* Marks the scripts that markup parsing put at and under [id], and in the templates there, as started, so none of them runs. */
function markMarkupScripts(id) {
  noteNames();
  var list = K.scripts(id, true);
  for (var i = 0; i < list.length; i++) if (!MapHas(startedScripts, list[i])) MapSet(startedScripts, list[i], true);
}
/* A copy of the node [id]. A script element in it has started when the one it is a copy of has, and
   else runs once it is connected, as the script of a template does (HTML, 4.12.1; #1275). */
function cloneNodeOf(id, deep) {
  var copy = K.clone(id, deep);
  if (K.child(copy, false, false) == null && !(K.kind(copy) === 1 && (isHtml(copy, 'script') || isHtml(copy, 'template')))) return copy;
  var made = K.scripts(copy, true);
  if (!made.length) return copy;
  var from = K.scripts(id, true);
  for (var i = 0; i < made.length; i++) {
    WeakMapSet(forceAsync, wrap(made[i]), true);
    if (MapHas(startedScripts, from[i])) MapSet(startedScripts, made[i], true); else scriptsMade++;
  }
  return copy;
}
/* Prepares each script element at and under [id] that has not started (HTML, 4.12.1.1). */
function prepareScriptsAt(list) {
  for (var i = 0; i < list.length; i++) prepareScript(list[i]);
}
/* The address of a script element's file: HTML's src, and the href or xlink:href of an SVG one (SVG 2, 15.4). */
function scriptAddress(id) { return namespaceOfId(id) === SVG_NS ? hrefOf(id) : K.attr(id, 'src'); }
function isScript(id) { var n = nameOf(id); return n.local === 'script' && (n.ns === XHTML_NS || n.ns === SVG_NS); }
function prepareScript(id) {
  if (MapHas(startedScripts, id) || ownerDocId(id) !== rootId || !K.connected(id)) return;
  var src = scriptAddress(id);
  // Without a src and without text it waits: a src set later, or text put in, prepares it then.
  if (src == null && K.text(id) === '') return;
  // A data block does not run, and stays unstarted, as the parser's do.
  var kind = K.scriptKind(id);
  if (kind == null) return;
  MapSet(startedScripts, id, true);
  if (src == null && kind === 'importmap') { addImportMap(id); return; }
  if (src == null && kind === 'classic') { runScriptCode(id, K.scriptSource(id)); return; }
  var load = { __proto__: null, id: id, kind: kind, done: false };
  ArrayPush(scriptLoads, load);
  queueTask(function* () { for (var g = scriptLoadSteps(load); !GeneratorNext(g).done;) yield; });
}
/* The task that runs a script element's src, and fires load, or error when the book has no such file. */
function* scriptLoadSteps(load) {
  if (load.done) return;
  load.done = true;
  var i = ArrayIndexOf(scriptLoads, load);
  if (i >= 0) listRemoveAt(scriptLoads, i);
  if (load.kind !== 'classic') {
    for (var m = load.kind === 'module' ? moduleSteps(load.id) : importMapSteps(load.id); !GeneratorNext(m).done;) yield;
    return;
  }
  var code = K.scriptSource(load.id);
  if (code != null) runScriptCode(load.id, code);
  var event = new Event(code != null ? 'load' : 'error');
  trustEvent(event);
  for (var g = dispatchSteps(wrap(load.id), event); !GeneratorNext(g).done;) yield;
}
/* Evaluates [code], a name and a source, as the script [id] runs it: currentScript is [id] meanwhile. */
function runScriptCode(id, code) {
  if (code == null) return;
  var before = document.__script;
  hidden(document, '__script', wrap(id));
  try { tracked(evaluateScript(code[0], code[1])); } catch (e) { report(e, code[0]); } finally { hidden(document, '__script', before); }
}
/* A path that import() takes starts from the file that has the call, which the engine knows of a
   script that the host evaluates. That cannot pause on the web, so only a script with an import() runs so (#1458). */
function evaluateScript(name, source) {
  if (importModule === null || !ReflectApply(RegExpExec, RE_IMPORT, [source])) return globalEval(source);
  var thrown = K.evaluate(name, source), SyntaxErrorType = ERROR_TYPES.SyntaxError;
  if (thrown == null) return K.result();
  throw thrown.length > 1 ? new SyntaxErrorType(thrown[1]) : thrown[0];
}
/* Runs every script load still waiting, as the window's load event waits for them (HTML, 4.12.1.1). */
function* pendingScriptSteps() {
  while (scriptLoads.length) for (var g = scriptLoadSteps(scriptLoads[0]); !GeneratorNext(g).done;) yield;
}
/* The scripts the parser found in the markup, which the host runs itself. */
hostEntry('__kite_parser_scripts', function (ids) {
  for (var i = 0; i < ids.length; i++) MapSet(startedScripts, ids[i], true);
});
"""

/** The part of [DOM_PRELUDE] that runs the module scripts and reads the import maps (#1458). */
internal const val DOM_PRELUDE_MODULES: String = """/* ---- module scripts, of HTML 4.12.1.1 and 8.1.4.3 (#1458) ----
   A module script runs by an import() of a module that the host makes for it, which says that it
   starts and then imports the script. So a file that is missing, which stops the graph before it
   runs, is told from an error that a module throws. */
var importModule = K.runsModules() ? globalEval('(function (name) { return import(name); })') : null;
/* What is known of each module script that is on its way, by the number that the host gave it. */
var moduleRuns = new Map();
hostEntry('__kite_module_started', function (number) {
  var run = MapGet(moduleRuns, number);
  if (run !== undefined) run.started = true;
});
/* Runs the module script [id] in the promise jobs of its first step, and then fires load, or error when it did not load. */
function* moduleSteps(id) {
  var number = K.moduleEntry(id), run = { __proto__: null, started: false, missing: number == null };
  if (number != null) {
    MapSet(moduleRuns, number, run);
    PromiseThen(importModule(K.moduleName(number)), undefined, function (e) {
      var message = isA(e, TypeError) ? '' + e.message : '';
      if (run.started || !K.moduleRefused(message)) { report(e); return; }
      run.missing = true;
      K.error(message);
    });
    yield;
    MapDelete(moduleRuns, number);
  }
  if (!run.missing && scriptAddress(id) == null) return;
  var event = new Event(run.missing ? 'error' : 'load');
  trustEvent(event);
  for (var g = dispatchSteps(wrap(id), event); !GeneratorNext(g).done;) yield;
}
/* Reads the import map in the text of the script [id]. */
function addImportMap(id) {
  var wrong;
  try { wrong = K.importMap(JSONParse(K.text(id))); } catch (e) { report(e); return; }
  if (wrong != null) report(new TypeError(wrong));
}
/* An import map is inline: one with a src fires error (HTML, 4.12.1.1). */
function* importMapSteps(id) {
  if (scriptAddress(id) == null) { addImportMap(id); return; }
  var event = new Event('error');
  trustEvent(event);
  for (var g = dispatchSteps(wrap(id), event); !GeneratorNext(g).done;) yield;
}
hostEntry('__kite_module', function (id) { return begin(moduleSteps(id)); });
hostEntry('__kite_import_map', function (id) { return begin(importMapSteps(id)); });
"""
