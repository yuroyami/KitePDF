package io.github.yuroyami.kitepdf.epub.script

/**
 * The part of [DOM_PRELUDE] that tells the window and the host of a promise that was rejected with
 * no handler to take it (HTML, 8.1.4.7; #1267).
 *
 * The event needs the promise, and an engine tells only the reason, so this DOM watches the
 * promises it sees: what `then`, `catch`, `finally` and the functions of `Promise` answer, what a
 * callback or a script ends with, and what the DOM itself makes. For one of an `async` function or
 * of `new Promise` that a script drops without any of these, the engine gives the reason, and the
 * event has a promise of its own that is rejected with it.
 */
internal const val DOM_PRELUDE_REJECTIONS: String = """/* ---- unhandled rejections, of HTML 8.1.4.7 (#1267) ---- */

var PromiseRejectionEvent = subEvent(Event, 'PromiseRejectionEvent', function (init) {
  if (init.promise === undefined) throw new TypeError("Failed to construct 'PromiseRejectionEvent': required member promise is undefined.");
  this.promise = init.promise; this.reason = init.reason;
}, 2);
var PromisePrototype = Promise.prototype;
/* What is known of a promise: whether something handles it, and whether the window heard that nothing did. */
var promiseStates = new WeakMap();
/* The rejected promises that had no handler when they were rejected. */
var unhandled = [];
/* True while the window hears of them, when one more waits for a task of its own. */
var tellingRejections = false;
/* The state of the promise that the last script of the markup ended with, until the window heard of the rejections after it. */
var ended = null;
/* True while this DOM itself takes a promise's outcome, which handles nothing. */
var watching = false;
function promiseState(p) {
  var s = WeakMapGet(promiseStates, p);
  if (s === undefined) WeakMapSet(promiseStates, p, s = { __proto__: null, promise: null, reason: undefined, handled: false, watched: false, told: false });
  return s;
}
/* A script, or the engine for it, takes the outcome of [p]. */
function promiseHandled(p) {
  if (watching || p === null || (typeof p !== 'object' && typeof p !== 'function') || p === PromisePrototype) return;
  var s = promiseState(p);
  if (s.handled) return;
  s.handled = true;
  if (!s.told) return;
  var reason = s.reason;
  queueTask(function* () { for (var g = dispatchSteps(global, rejectionEvent('rejectionhandled', p, reason, false)); !GeneratorNext(g).done;) yield; });
}
/* Watches [p] when it is a promise of the engine's own class, and answers it. */
function tracked(p) {
  if (p === null || typeof p !== 'object' || ObjectGetPrototypeOf(p) !== PromisePrototype) return p;
  var s = promiseState(p);
  if (s.watched || s.handled) return p;
  s.watched = true;
  watching = true;
  try {
    PromiseThen(p, undefined, function (reason) {
      if (s.handled) return;
      s.promise = p;
      s.reason = reason;
      ArrayPush(unhandled, s);
      if (tellingRejections) queueTask(rejectionSteps); else K.rejected();
    });
  } catch (ignored) {} finally { watching = false; }
  return p;
}
function rejectionEvent(type, promise, reason, cancelable) {
  var event = new PromiseRejectionEvent(type, { __proto__: null, cancelable: cancelable, promise: promise, reason: reason });
  trustEvent(event);
  return event;
}
/* The state of a promise that the engine saw rejected with [reason] and this DOM did not see: another
   one stands for it. */
function unseenRejection(reason) {
  var p = new Promise(function (resolve, reject) { reject(reason); });
  watching = true;
  try { PromiseThen(p, undefined, function () {}); } finally { watching = false; }
  var s = promiseState(p);
  s.promise = p;
  s.reason = reason;
  return s;
}
/* Tells the window, the console and the host of each promise that still has no handler. The host
   lists it whether or not the book handles the event, which keeps it out of the console alone. */
function* rejectionSteps() {
  var list = unhandled;
  unhandled = [];
  tellingRejections = true;
  try {
    var unseen = K.unseenRejections();
    for (var u = 0; u < unseen.length; u++) {
      // The engine told of the promise that the script ended with before this DOM took it.
      if (ended !== null && !ended.handled && ended.promise !== null && ended.reason === unseen[u]) ended = null;
      else ArrayPush(list, unseenRejection(unseen[u]));
    }
    ended = null;
    for (var i = 0; i < list.length; i++) {
      var s = list[i], p = s.promise, text;
      s.promise = null;
      if (s.handled) continue;
      s.told = true;
      try { text = errorText(s.reason); } catch (ignored) { text = 'Error'; }
      try { K.error('unhandled rejection: ' + text); } catch (ignored) {}
      var event = rejectionEvent('unhandledrejection', p, s.reason, true);
      for (var g = dispatchSteps(global, event); !GeneratorNext(g).done;) yield;
      if (!eventState(event).defaultPrevented) K.console('error', 'Uncaught (in promise) ' + text);
    }
  } finally { tellingRejections = false; }
}
hostEntry('__kite_rejections', function () { return begin(rejectionSteps()); });
/* The promise that a script of the markup ended with. */
hostEntry('__kite_result', function () {
  var p = tracked(K.result());
  ended = promiseState(p);
});

function replacePromiseMethod(owner, name, fn, count) {
  ObjectDefineProperty(fn, 'name', { __proto__: null, value: name, configurable: true });
  ObjectDefineProperty(fn, 'length', { __proto__: null, value: count, configurable: true });
  ObjectDefineProperty(owner, name, { __proto__: null, value: fn, writable: true, enumerable: false, configurable: true });
}
/* An engine may seal its built-ins, as one for the scripts of a PDF does. Its promises then stay as they
   are, and this DOM watches only what the scripts and the callbacks end with. */
if (ObjectGetOwnPropertyDescriptor(PromisePrototype, 'constructor').configurable) watchPromises();
function watchPromises() {
  /* An await reads the constructor of the promise it waits for and calls no then, so reading it is
     what tells that a script handles the promise. */
  ObjectDefineProperty(PromisePrototype, 'constructor', { __proto__: null, enumerable: false, configurable: true,
    get: function () { promiseHandled(this); return Promise; },
    set: function (v) { ObjectDefineProperty(this, 'constructor', { __proto__: null, value: v, writable: true, enumerable: this !== PromisePrototype, configurable: true }); } });
  replacePromiseMethod(PromisePrototype, 'then', function (onFulfilled, onRejected) {
    promiseHandled(this);
    return tracked(PromiseThen(this, onFulfilled, onRejected));
  }, 2);
  /* What Promise.resolve answers when it is given a promise is that promise, which nothing handled by it. */
  replacePromiseMethod(Promise, 'resolve', function (v) {
    var outer = watching;
    watching = true;
    try { return ReflectApply(PromiseResolve, this, [v]); } finally { watching = outer; }
  }, 1);
  (function (names) {
    function track(name) {
      var f = Promise[name];
      if (typeof f === 'function') replacePromiseMethod(Promise, name, function () { return tracked(ReflectApply(f, this, arguments)); }, f.length);
    }
    for (var i = 0; i < names.length; i++) track(names[i]);
  })(['reject', 'all', 'allSettled', 'any', 'race', 'try']);
  if (typeof PromiseWithResolvers === 'function') {
    replacePromiseMethod(Promise, 'withResolvers', function () {
      var r = ReflectApply(PromiseWithResolvers, this, []);
      tracked(r.promise);
      return r;
    }, 0);
  }
}
"""
