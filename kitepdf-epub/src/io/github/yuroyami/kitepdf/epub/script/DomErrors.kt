package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] that reports an error no script caught (HTML, 8.1.4.3; #1281): to the
 * host, which lists it, and to the window as an `error` event, whose handler gets five arguments.
 */
internal const val DOM_PRELUDE_ERRORS: String = """/* ---- uncaught errors, of HTML 8.1.4.3 (#1281) ---- */

var ErrorEvent = subEvent(Event, 'ErrorEvent', function (init) {
  this.message = init.message === undefined ? '' : domString(init.message); this.filename = init.filename === undefined ? '' : usv(init.filename);
  this.lineno = init.lineno >>> 0; this.colno = init.colno >>> 0; this.error = init.error;
});
/* True while the window hears of an error: one that a handler of it throws goes to the host alone. */
var reporting = false;
/* An error as text, with its name when it has one. */
function errorText(e) { return e && e.name && e.message !== undefined ? e.name + ': ' + e.message : String(e); }
/* The file, line and column where [e] was made, outside this DOM: [file] and [line] and [column] when its stack does not say. */
function errorPlace(e, file, line, column) {
  var at = { __proto__: null, file: file, line: line || 0, column: column || 0 }, stack;
  try { stack = e !== null && typeof e === 'object' ? e.stack : undefined; } catch (ignored) {}
  if (typeof stack !== 'string') return at;
  var frames = splitOn(stack, '\n');
  for (var i = 0; i < frames.length; i++) {
    var m = ReflectApply(RegExpExec, RE_FRAME, [frames[i]]);
    if (m === null || m[1] === 'kitepdf-dom.js') continue;
    // Code of eval and of a Function has no file of its own.
    if (StringCharAt(m[1], 0) !== '<') at.file = m[1];
    at.line = +m[2];
    at.column = +m[3];
    break;
  }
  return at;
}
/* Fires the error event of [e] at the window, and answers nothing: the host lists the error whether or not the book handles it. */
function* errorSteps(e, file, line, column, unparsed) {
  if (reporting) return;
  reporting = true;
  // A source that did not parse has its place from the host: the stack of [e] says where this DOM made it.
  var at = unparsed ? { __proto__: null, file: file, line: line, column: column } : errorPlace(e, file, line, column), text;
  try { text = errorText(e); } catch (ignored) { text = 'Error'; }
  // A file of the book, by its path or as the URL that a module has, or the text of the chapter's own script, whose lines count from its start.
  var path = at.file ? RegExpReplace(RE_FRAGMENT, at.file, '') : '';
  var event = new ErrorEvent('error', { __proto__: null, cancelable: true, message: 'Uncaught ' + text,
    filename: path ? (StringIndexOf(path, origin + '/') === 0 ? path : origin + '/' + path) : RegExpReplace(RE_FRAGMENT, K.location(), ''), lineno: at.line, colno: at.column, error: e });
  trustEvent(event);
  try { for (var g = dispatchSteps(global, event); !GeneratorNext(g).done;) yield; } finally { reporting = false; }
}
/* Reports [e], which a callback or a script of [file] threw: the host lists it, and the window hears of it. */
function report(e, file) {
  try { K.error(errorText(e)); } catch (ignored) {}
  try { drain(errorSteps(e, file)); } catch (ignored) {}
}
/* What a script of the markup threw, which the host listed already. One that did not parse threw nothing a script can hold. */
hostEntry('__kite_script_error', function () {
  var at = K.thrownAt(), SyntaxErrorType = ERROR_TYPES.SyntaxError, unparsed = at[0] === 'SyntaxError' && at[5];
  return begin(errorSteps(unparsed ? new SyntaxErrorType(at[1]) : K.thrown(), at[2], at[3], at[4], unparsed));
});
"""
