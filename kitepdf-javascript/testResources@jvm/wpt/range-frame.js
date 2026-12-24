/* A stand-in for the frames that the tests of dom/ranges load Range-test-iframe.html into, as a chapter
   makes no frame of a page that is not in the book. An iframe made by createElement is a div, whose
   contentDocument is a document of its own and whose contentWindow is an object that holds what the scripts
   of the frame's page, in rangeFrameCode, put on their window. A src runs them, and load comes in a task.
   Not a file of web-platform-tests. */
(function () {
  var createElement = document.createElement;
  document.createElement = function (name) {
    var el = createElement.apply(document, arguments);
    if (name !== 'iframe') return el;
    var frameDocument = document.implementation.createHTMLDocument('');
    // The body of the frame's page holds two scripts with a line break around each, which the ranges count.
    frameDocument.body.innerHTML = '\n<script></scr' + 'ipt>\n<script></scr' + 'ipt>\n';
    var frameWindow = { DOMException: DOMException, document: frameDocument, location: { hash: '', search: '' } };
    Object.defineProperty(el, 'contentDocument', { value: frameDocument });
    Object.defineProperty(el, 'contentWindow', { value: frameWindow });
    Object.defineProperty(el, 'src', { set: function () {
      new Function('window', 'document', 'location', rangeFrameCode + '\nwindow.setupRangeTests = setupRangeTests; window.run = run; run();')(
        frameWindow, frameDocument, frameWindow.location);
      setTimeout(function () { el.onload(); }, 0);
    } });
    return el;
  };
})();
