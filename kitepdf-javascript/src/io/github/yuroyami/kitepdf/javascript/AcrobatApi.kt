package io.github.yuroyami.kitepdf.javascript

/**
 * The objects a PDF's scripts expect, written in JavaScript and evaluated once per runner.
 *
 * A PDF script is written against Acrobat's JavaScript API, and in practice against the part of
 * it that Chrome's PDF engine implements. That engine puts the document's own members on the
 * global object, so a file may say `getField("total")` or `this.getField("total")` and both have
 * to work. This source builds that surface on top of a small set of Kotlin functions bound under
 * `__kite`, so the engine itself stays a plain JavaScript engine with no knowledge of PDF.
 *
 * Keeping the object model here rather than in Kotlin has one more reason: the compatibility
 * rules of these objects are quirky, they are easier to read as the scripts see them, and the
 * same source runs on any engine that can bind a handful of functions.
 *
 * Plain ES5 on purpose: a document script may run on an engine without newer syntax.
 */
internal object AcrobatApi {

    /** The core objects: the document, fields, the event, `app`, `util`, `color` and `console`. */
    val SOURCE: String = """
(function () {
  'use strict';

  var host = __kite;

  /* ─── util ────────────────────────────────────────────────────────────── */

  // A document whose timers are all taken gets -1 from the host, and the set fails here (#959).
  function timerId(id) {
    if (id < 0) throw new RangeError('app: a document may set at most 1000 timers');
    return id;
  }
  function pad(n, width) {
    var s = String(n);
    while (s.length < width) s = '0' + s;
    return s;
  }

  var MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July',
    'August', 'September', 'October', 'November', 'December'];
  var DAYS = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];

  /** The date formats printd takes as a number, from the Acrobat reference. */
  var NUMBERED_DATE_FORMATS = ['D:yyyymmddHHMMss', 'yyyy.mm.dd HH:MM:ss', 'm/d/yy h:MM:ss tt'];

  function formatDate(format, date) {
    var out = '';
    var i = 0;
    while (i < format.length) {
      var ch = format.charAt(i);
      var run = ch;
      while (i + run.length < format.length && format.charAt(i + run.length) === ch) run += ch;
      var handled = true;
      switch (run) {
        case 'yyyy': out += pad(date.getFullYear(), 4); break;
        case 'yy': out += pad(date.getFullYear() % 100, 2); break;
        case 'mmmm': out += MONTHS[date.getMonth()]; break;
        case 'mmm': out += MONTHS[date.getMonth()].substring(0, 3); break;
        case 'mm': out += pad(date.getMonth() + 1, 2); break;
        case 'm': out += String(date.getMonth() + 1); break;
        case 'dddd': out += DAYS[date.getDay()]; break;
        case 'ddd': out += DAYS[date.getDay()].substring(0, 3); break;
        case 'dd': out += pad(date.getDate(), 2); break;
        case 'd': out += String(date.getDate()); break;
        case 'HH': out += pad(date.getHours(), 2); break;
        case 'H': out += String(date.getHours()); break;
        case 'hh': out += pad(((date.getHours() + 11) % 12) + 1, 2); break;
        case 'h': out += String(((date.getHours() + 11) % 12) + 1); break;
        case 'MM': out += pad(date.getMinutes(), 2); break;
        case 'M': out += String(date.getMinutes()); break;
        case 'ss': out += pad(date.getSeconds(), 2); break;
        case 's': out += String(date.getSeconds()); break;
        case 'tt': out += date.getHours() < 12 ? 'am' : 'pm'; break;
        case 't': out += date.getHours() < 12 ? 'a' : 'p'; break;
        default: handled = false;
      }
      if (handled) {
        i += run.length;
      } else {
        out += ch;
        i += 1;
      }
    }
    return out;
  }

  /** A two-digit year below 50 is in this century and one from 50 up in the last, as in MuPDF and pdf.js (#1279). */
  function fullYear(digits) {
    var year = parseInt(digits, 10);
    return digits.length > 2 ? year : year < 50 ? 2000 + year : 1900 + year;
  }

  /** The month whose name starts with the three or more letters of [name], or -1. */
  function monthIndex(name) {
    var text = String(name).toLowerCase();
    if (text.length >= 3) {
      for (var mi = 0; mi < MONTHS.length; mi++) if (MONTHS[mi].toLowerCase().indexOf(text) === 0) return mi;
    }
    return -1;
  }

  /**
   * The local date of its parts, or null when no such day or time exists. The Date constructor carries
   * an overflow into the next unit, so month 13 became January of the next year (#1251).
   */
  function localDate(y, m, d, H, Min, S, pm) {
    if (pm !== null) {
      if (H > 12) return null;
      H = H % 12 + (pm ? 12 : 0);
    }
    if (m < 0 || m > 11 || H > 23 || Min > 59 || S > 59) return null;
    var date = new Date(2000, 0, 1, H, Min, S);
    date.setFullYear(y, m, d);
    return date.getFullYear() === y && date.getMonth() === m && date.getDate() === d ? date : null;
  }

  /**
   * The scan half: reads a date written in one of the formats above. Null when the whole text does not
   * have the shape of the format, and false when it has but no such date exists.
   */
  function scanDate(format, text) {
    var order = [];
    var pattern = '';
    var i = 0;
    while (i < format.length) {
      var ch = format.charAt(i);
      var run = ch;
      while (i + run.length < format.length && format.charAt(i + run.length) === ch) run += ch;
      var known = true;
      switch (run) {
        case 'yyyy': case 'yy':
          // A reader may write a year either way, but where the next digits follow at once only the
          // width of the format tells them apart.
          var next = format.charAt(i + run.length);
          pattern += /[A-Za-z]/.test(next) ? '(\\d{' + run.length + '})' : '(\\d{4}|\\d{2})';
          order.push('y');
          break;
        case 'mmmm': pattern += '([A-Za-z]+)'; order.push('mname'); break;
        case 'mmm': pattern += '([A-Za-z]{3})'; order.push('mname'); break;
        case 'mm': case 'm': pattern += '(\\d{1,2})'; order.push('m'); break;
        case 'dd': case 'd': pattern += '(\\d{1,2})'; order.push('d'); break;
        case 'HH': case 'H': case 'hh': case 'h': pattern += '(\\d{1,2})'; order.push('H'); break;
        case 'MM': case 'M': pattern += '(\\d{1,2})'; order.push('Min'); break;
        case 'ss': case 's': pattern += '(\\d{1,2})'; order.push('S'); break;
        case 'tt': pattern += '([AaPp][Mm])'; order.push('ampm'); break;
        case 't': pattern += '([AaPp])'; order.push('ampm'); break;
        case 'dddd': case 'ddd': pattern += '[A-Za-z]+'; break;
        default: known = false;
      }
      if (known) {
        i += run.length;
      } else {
        pattern += run.replace(/[.*+?^$\{\}()|\[\]\\]/g, '\\$&');
        i += run.length;
      }
    }
    // A PDF date may end with its offset from UTC (ISO 32000-1, 7.9.4), as Doc.modDate gives it.
    if (format.indexOf('D:') === 0) pattern += "(?:Z(?:00'?(?:00'?)?)?|[+-]\\d{2}'?(?:\\d{2}'?)?)?";
    var match = new RegExp('^\\s*' + pattern + '\\s*$').exec(String(text));
    if (!match) return null;
    var now = new Date();
    var parts = { y: now.getFullYear(), m: 0, d: 1, H: 0, Min: 0, S: 0, pm: null };
    for (var k = 0; k < order.length; k++) {
      var v = match[k + 1];
      switch (order[k]) {
        case 'y': parts.y = fullYear(v); break;
        case 'm': parts.m = parseInt(v, 10) - 1; break;
        case 'mname': parts.m = monthIndex(v); break;
        case 'd': parts.d = parseInt(v, 10); break;
        case 'H': parts.H = parseInt(v, 10); break;
        case 'Min': parts.Min = parseInt(v, 10); break;
        case 'S': parts.S = parseInt(v, 10); break;
        case 'ampm': parts.pm = String(v).toLowerCase().charAt(0) === 'p'; break;
      }
    }
    return localDate(parts.y, parts.m, parts.d, parts.H, parts.Min, parts.S, parts.pm) || false;
  }

  /** A time of day after a date, and the end of the text. */
  var TIME_AND_END = '(?:,?[T\\s]+(\\d{1,2}):(\\d{2})(?::(\\d{2})(?:\\.\\d+)?)?\\s*(?:([AaPp])[Mm]?)?)?\\s*$';

  /**
   * Reads a date that a reader wrote in another usual way than [format]: 2024-01-15, 1/15/2024 or 1-15-2024
   * with the day and the month in the order of the format, or with the name of the month. Each is a local date.
   * The parser of the engine reads the first one as midnight UTC, the day before west of UTC (#1259),
   * and carries an overflow into the next unit, so it gets only a text with a time zone, such as the
   * text of a Date object.
   */
  function scanUsualDate(format, text) {
    var m;
    // A format of a time alone takes a text with a time of day, whatever date is with it.
    if (!/[ymd]/.test(format)) {
      if (!/\d:\d{2}/.test(text)) return null;
      if ((m = /^\s*(\d{1,2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?\s*(?:([AaPp])[Mm]?)?\s*$/.exec(text))) {
        return localDate(new Date().getFullYear(), 0, 1, parseInt(m[1], 10), parseInt(m[2], 10), parseInt(m[3] || '0', 10),
          m[4] ? m[4].toLowerCase() === 'p' : null);
      }
    }
    function build(y, month, d) {
      return localDate(fullYear(y), month, parseInt(d, 10), parseInt(m[4] || '0', 10), parseInt(m[5] || '0', 10),
        parseInt(m[6] || '0', 10), m[7] ? m[7].toLowerCase() === 'p' : null);
    }
    var week = '^\\s*(?:[A-Za-z]+\\.?,?\\s+)?';
    if ((m = new RegExp('^\\s*(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})' + TIME_AND_END).exec(text))) return build(m[1], m[2] - 1, m[3]);
    if ((m = new RegExp('^\\s*(\\d{1,2})[-/](\\d{1,2})[-/](\\d{4}|\\d{2})' + TIME_AND_END).exec(text))) {
      var plain = format.replace(/d{3,}/g, '');
      var dayFirst = plain.indexOf('d') >= 0 && plain.indexOf('d') < plain.indexOf('m');
      return dayFirst ? build(m[3], m[2] - 1, m[1]) : build(m[3], m[1] - 1, m[2]);
    }
    if ((m = new RegExp(week + '([A-Za-z]{3,})\\.?\\s+(\\d{1,2}),?\\s+(\\d{4}|\\d{2})' + TIME_AND_END).exec(text))) return build(m[3], monthIndex(m[1]), m[2]);
    if ((m = new RegExp(week + '(\\d{1,2})[\\s-]+([A-Za-z]{3,})\\.?,?[\\s-]+(\\d{4}|\\d{2})' + TIME_AND_END).exec(text))) return build(m[3], monthIndex(m[2]), m[1]);
    if ((m = /^\s*([A-Za-z]{3,})\.?[\s-]+(\d{4})\s*$/.exec(text))) return build(m[2], monthIndex(m[1]), '1');
    if (/\d:\d{2}.*(?:[\d\s](?:Z|GMT|UTC)\b|\d[+-]\d{2}:?\d{2}\s*$)/.test(text)) {
      var date = new Date(text);
      return isNaN(date.getTime()) ? null : date;
    }
    return null;
  }

  var util = {
    /** printf, with the %d, %f, %s and %x conversions Acrobat documents. */
    printf: function (format) {
      var args = Array.prototype.slice.call(arguments, 1);
      var next = 0;
      return String(format).replace(
        /%(,[0-4])?([+ 0#]*)(\d*)(?:\.(\d+))?([dfsxX])/g,
        function (whole, sep, flags, width, precision, kind) {
          var arg = args[next++];
          var out;
          // The Acrobat reference: d and x truncate, and x is unsigned hexadecimal, as PDFium's ToInt32
          // and swprintf give it; f with no precision prints six decimals, as C does (#763).
          if (kind === 'd') {
            out = String(Math.trunc(Number(arg)) || 0);
          } else if (kind === 'f') {
            var digits = precision === undefined ? 6 : parseInt(precision, 10);
            out = Number(arg).toFixed(digits);
          } else if (kind === 'x' || kind === 'X') {
            out = ((Number(arg) | 0) >>> 0).toString(16);
            if (kind === 'X') out = out.toUpperCase();
          } else {
            out = arg === undefined ? '' : String(arg);
          }
          if (sep && (kind === 'd' || kind === 'f')) out = groupThousands(out, sep.charAt(1));
          // The sign, or the 0x of the # flag, comes before the zeros, as in C (#1266).
          var prefix = '';
          if (kind === 'd' || kind === 'f') {
            if (out.charAt(0) === '-') { prefix = '-'; out = out.substring(1); }
            else if (flags.indexOf('+') >= 0) prefix = '+';
            else if (flags.indexOf(' ') >= 0) prefix = ' ';
          } else if (kind !== 's' && flags.indexOf('#') >= 0 && out !== '0') {
            prefix = '0' + kind;
          }
          var w = parseInt(width || '0', 10);
          if (flags.indexOf('0') >= 0 && (kind !== 'f' || isFinite(Number(arg)))) {
            while (prefix.length + out.length < w) out = '0' + out;
          }
          out = prefix + out;
          while (out.length < w) out = ' ' + out;
          return out;
        }
      );
    },
    printd: function (format, date, xfaPicture) {
      var d = date === undefined ? new Date() : date;
      if (!(d instanceof Date)) d = new Date(d);
      var f = typeof format === 'number' ? NUMBERED_DATE_FORMATS[format] || NUMBERED_DATE_FORMATS[0] : format;
      return formatDate(String(f), d);
    },
    printx: function (mask, value) {
      var text = String(value === undefined ? '' : value);
      var out = '';
      var vi = 0;
      var mode = 0; // 0 none, 1 upper, 2 lower
      for (var i = 0; i < String(mask).length; i++) {
        var m = String(mask).charAt(i);
        var ch = vi < text.length ? text.charAt(vi) : '';
        switch (m) {
          case '?': if (ch !== '') { out += apply(ch); vi++; } break;
          case 'X':
            while (vi < text.length && !/[0-9a-zA-Z]/.test(text.charAt(vi))) vi++;
            if (vi < text.length) { out += apply(text.charAt(vi)); vi++; }
            break;
          case 'A':
            while (vi < text.length && !/[a-zA-Z]/.test(text.charAt(vi))) vi++;
            if (vi < text.length) { out += apply(text.charAt(vi)); vi++; }
            break;
          case '9':
            while (vi < text.length && !/[0-9]/.test(text.charAt(vi))) vi++;
            if (vi < text.length) { out += text.charAt(vi); vi++; }
            break;
          case '*':
            while (vi < text.length) { out += apply(text.charAt(vi)); vi++; }
            break;
          case '\\': i++; if (i < String(mask).length) out += String(mask).charAt(i); break;
          case '>': mode = 1; break;
          case '<': mode = 2; break;
          case '=': mode = 0; break;
          default: out += m;
        }
      }
      function apply(c) { return mode === 1 ? c.toUpperCase() : mode === 2 ? c.toLowerCase() : c; }
      return out;
    },
    scand: function (format, text) {
      var f = typeof format === 'number' ? NUMBERED_DATE_FORMATS[format] || NUMBERED_DATE_FORMATS[0] : format;
      var parsed = scanDate(String(f), text);
      // A date that has the shape of the format and does not exist gets no second reading (#1251).
      return (parsed === null ? scanUsualDate(String(f), String(text)) : parsed) || null;
    },
    byteToChar: function (code) { return String.fromCharCode(Number(code) & 0xff); },
    iconStreamFromIcon: function () { return null; },
    stringFromStream: function () { return ''; },
    streamFromString: function (s) { return String(s); },
  };

  // The nDecSep flag of util.printf: 0 comma groups and a period, 1 no groups and a period, 2 period
  // groups and a comma, 3 no groups and a comma, 4 apostrophe groups and a period (#761).
  function groupThousands(text, separator) {
    var sep = separator === '1' || separator === '3' ? '' : separator === '2' ? '.' : separator === '4' ? "'" : ',';
    var mark = separator === '2' || separator === '3' ? ',' : '.';
    var sign = '';
    var body = text;
    if (body.charAt(0) === '-' || body.charAt(0) === '+') { sign = body.charAt(0); body = body.substring(1); }
    var dot = body.indexOf('.');
    var whole = dot < 0 ? body : body.substring(0, dot);
    var rest = dot < 0 ? '' : mark + body.substring(dot + 1);
    if (sep !== '') {
      var grouped = '';
      for (var i = 0; i < whole.length; i++) {
        if (i > 0 && (whole.length - i) % 3 === 0) grouped += sep;
        grouped += whole.charAt(i);
      }
      whole = grouped;
    }
    return sign + whole + rest;
  }

  /* ─── color ───────────────────────────────────────────────────────────── */

  var color = {
    transparent: ['T'], black: ['G', 0], white: ['G', 1], gray: ['G', 0.5], dkGray: ['G', 0.25],
    ltGray: ['G', 0.75], red: ['RGB', 1, 0, 0], green: ['RGB', 0, 1, 0], blue: ['RGB', 0, 0, 1],
    cyan: ['CMYK', 1, 0, 0, 0], magenta: ['CMYK', 0, 1, 0, 0], yellow: ['CMYK', 0, 0, 1, 0],
    equal: function (a, b) {
      if (!a || !b || a[0] !== b[0] || a.length !== b.length) return false;
      for (var i = 1; i < a.length; i++) if (Number(a[i]) !== Number(b[i])) return false;
      return true;
    },
    convert: function (value, space) {
      if (!value || value[0] === space) return value;
      var rgb = toRgb(value);
      if (space === 'RGB') return rgb;
      if (space === 'G') return ['G', 0.3 * rgb[1] + 0.59 * rgb[2] + 0.11 * rgb[3]];
      if (space === 'CMYK') {
        var k = 1 - Math.max(rgb[1], Math.max(rgb[2], rgb[3]));
        if (k >= 1) return ['CMYK', 0, 0, 0, 1];
        return ['CMYK', (1 - rgb[1] - k) / (1 - k), (1 - rgb[2] - k) / (1 - k), (1 - rgb[3] - k) / (1 - k), k];
      }
      if (space === 'T') return ['T'];
      return value;
    },
  };

  function toRgb(value) {
    switch (value[0]) {
      case 'RGB': return value;
      case 'G': return ['RGB', Number(value[1]), Number(value[1]), Number(value[1])];
      case 'CMYK':
        return ['RGB',
          1 - Math.min(1, Number(value[1]) + Number(value[4])),
          1 - Math.min(1, Number(value[2]) + Number(value[4])),
          1 - Math.min(1, Number(value[3]) + Number(value[4]))];
      default: return ['RGB', 0, 0, 0];
    }
  }

  /* ─── Field ───────────────────────────────────────────────────────────── */

  /** The display values of `field.display` (Acrobat: visible, hidden, noView, noPrint). */
  var display = { visible: 0, hidden: 1, noView: 2, noPrint: 3 };

  /** A field of the form, or widget [widget] of it when that is given, as getField('name.1') asks for (#1256). */
  function Field(name, widget) {
    this.__name = name;
    this.__widget = widget === undefined ? -1 : widget;
  }

  function defineFieldProp(prop, reader, writer) {
    Object.defineProperty(Field.prototype, prop, {
      get: function () { return reader(this.__name, this.__widget); },
      set: writer ? function (v) { writer(this.__name, v, this.__widget); } : function () {},
      enumerable: true,
      configurable: true,
    });
  }

  // The widget, or -1 for the whole field, picks the box that a place, a caption or a visibility is about.
  function fieldProp(name, prop, widget) { return host.fieldProp(name, prop, widget === undefined ? -1 : widget); }
  function setFieldProp(name, prop, value, widget) { host.setFieldProp(name, prop, value, widget === undefined ? -1 : widget); }

  defineFieldProp('value',
    function (n) {
      var raw = host.fieldProp(n, 'value');
      var type = host.fieldProp(n, 'type');
      if (Array.isArray(raw)) return raw;
      if (type === 'text' || type === 'combobox' || type === 'listbox') {
        var asNumber = Number(raw);
        // A text field whose value looks like a number reads as one, which is what every
        // calculation script relies on.
        if (raw !== '' && raw !== null && !isNaN(asNumber)) return asNumber;
      }
      return raw === null ? '' : raw;
    },
    function (n, v) {
      setFieldProp(n, 'value', Array.isArray(v) ? v.map(String) : (v === null || v === undefined ? '' : String(v)));
    });
  defineFieldProp('valueAsString', function (n) {
    var v = host.fieldProp(n, 'value');
    return v === null ? '' : String(v);
  });
  defineFieldProp('name', function (n, w) { return w < 0 ? n : n + '.' + w; });
  defineFieldProp('type', function (n) { return fieldProp(n, 'type'); });
  defineFieldProp('page', function (n, w) { return fieldProp(n, 'page', w); });
  defineFieldProp('rect', function (n, w) { return fieldProp(n, 'rect', w); },
    function (n, v, w) { setFieldProp(n, 'rect', v, w); });
  defineFieldProp('readonly', function (n) { return !!fieldProp(n, 'readonly'); },
    function (n, v) { setFieldProp(n, 'readonly', !!v); });
  defineFieldProp('required', function (n) { return !!fieldProp(n, 'required'); },
    function (n, v) { setFieldProp(n, 'required', !!v); });
  defineFieldProp('hidden', function (n, w) { return !!fieldProp(n, 'hidden', w); },
    function (n, v, w) { setFieldProp(n, 'hidden', !!v, w); });
  defineFieldProp('display',
    function (n, w) { return fieldProp(n, 'hidden', w) ? display.hidden : display.visible; },
    function (n, v, w) { setFieldProp(n, 'hidden', Number(v) === display.hidden || Number(v) === display.noView, w); });
  defineFieldProp('doc', function () { return globalThis; });
  defineFieldProp('numItems', function (n) { return fieldProp(n, 'numItems'); });
  defineFieldProp('defaultValue', function (n) { return fieldProp(n, 'defaultValue'); });
  defineFieldProp('multiline', function (n) { return !!fieldProp(n, 'multiline'); });
  defineFieldProp('charLimit', function (n) { return fieldProp(n, 'charLimit'); });
  defineFieldProp('borderStyle', function (n, w) { return fieldProp(n, 'borderStyle', w); },
    function (n, v, w) { setFieldProp(n, 'borderStyle', String(v), w); });
  defineFieldProp('lineWidth', function (n) { return fieldProp(n, 'lineWidth'); },
    function (n, v) { setFieldProp(n, 'lineWidth', Number(v)); });
  defineFieldProp('print', function (n) { return !!fieldProp(n, 'print'); },
    function (n, v) { setFieldProp(n, 'print', !!v); });
  defineFieldProp('delay', function () { return false; }, function () {});
  defineFieldProp('currentValueIndices',
    function (n) { return fieldProp(n, 'currentValueIndices'); },
    function (n, v) { setFieldProp(n, 'currentValueIndices', v); });
  defineFieldProp('strokeColor', function (n) { return fieldProp(n, 'strokeColor') || color.transparent; },
    function (n, v) { setFieldProp(n, 'strokeColor', v); });
  defineFieldProp('fillColor', function (n) { return fieldProp(n, 'fillColor') || color.transparent; },
    function (n, v) { setFieldProp(n, 'fillColor', v); });
  defineFieldProp('textColor', function (n) { return fieldProp(n, 'textColor') || color.black; },
    function (n, v) { setFieldProp(n, 'textColor', v); });
  defineFieldProp('textSize', function (n) { return fieldProp(n, 'textSize'); },
    function (n, v) { setFieldProp(n, 'textSize', Number(v)); });
  defineFieldProp('alignment', function (n) { return fieldProp(n, 'alignment'); });
  defineFieldProp('comb', function (n) { return !!fieldProp(n, 'comb'); });
  defineFieldProp('editable', function (n) { return !!fieldProp(n, 'editable'); });
  defineFieldProp('multipleSelection', function (n) { return !!fieldProp(n, 'multipleSelection'); });
  defineFieldProp('commitOnSelChange', function (n) { return !!fieldProp(n, 'commitOnSelChange'); });
  defineFieldProp('password', function (n) { return !!fieldProp(n, 'password'); });
  defineFieldProp('userName', function (n) { return fieldProp(n, 'userName'); });

  // The rest of the Field surface. A script reads these far more often than it writes them, and
  // one missing name stops the script at its first line, so each answers what PDFium answers for
  // a field that carries nothing of its own.
  var fieldDefaults = {
    buttonAlignX: 50, buttonAlignY: 50, buttonFitBounds: false, buttonPosition: 0,
    buttonScaleHow: 0, buttonScaleWhen: 0, calcOrderIndex: -1, commitOnSelChange: false,
    defaultStyle: null, doNotScroll: false, doNotSpellCheck: false, exportValues: [],
    fileSelect: false, highlight: 'invert', multipleSelection: false, radiosInUnison: false,
    richText: false, richValue: [], rotation: 0, style: 'check', submitName: '',
    textFont: 'Helv', source: null,
  };
  for (var defaultName in fieldDefaults) {
    (function (prop, value) {
      Object.defineProperty(Field.prototype, prop, {
        get: function () { return value; },
        set: function () {},
        enumerable: true,
        configurable: true,
      });
    })(defaultName, fieldDefaults[defaultName]);
  }

  Field.prototype.setFocus = function () { host.action('setFocus', { field: this.__name }); };
  Field.prototype.browseForFileToSubmit = function () {};
  Field.prototype.buttonGetIcon = function () { return null; };
  Field.prototype.buttonImportIcon = function () { return 1; };
  Field.prototype.buttonSetIcon = function () {};
  Field.prototype.signatureGetModifications = function () { return ''; };
  Field.prototype.signatureGetSeedValue = function () { return null; };
  Field.prototype.signatureSetSeedValue = function () {};
  Field.prototype.signatureSign = function () { return false; };
  // The box methods take the 0-based index of one check box or radio button of the field (#1247).
  function boxIndex(field, widget) { return field.__widget >= 0 ? field.__widget : Math.trunc(Number(widget)) || 0; }
  Field.prototype.checkThisBox = function (widget, on) {
    host.checkBox(this.__name, boxIndex(this, widget), on === undefined ? true : !!on);
  };
  Field.prototype.isBoxChecked = function (widget) { return !!host.boxState(this.__name, boxIndex(this, widget), false); };
  Field.prototype.isDefaultChecked = function (widget) { return !!host.boxState(this.__name, boxIndex(this, widget), true); };
  // The default of a field is part of the file, so this answers for a box that exists and changes nothing.
  Field.prototype.defaultIsChecked = function (widget) { return host.boxState(this.__name, boxIndex(this, widget), true) != null; };
  // The terminal fields under a field with kids, or the field alone (#753).
  Field.prototype.getArray = function () {
    var names = host.fieldKids(this.__name);
    var out = [];
    for (var i = 0; i < names.length; i++) out.push(names[i] === this.__name ? this : new Field(names[i]));
    return out;
  };
  Field.prototype.getItemAt = function (index, exportValue) {
    return host.itemAt(this.__name, Number(index), exportValue === undefined ? true : !!exportValue);
  };
  Field.prototype.setItems = function (items) { host.setItems(this.__name, items); };
  Field.prototype.clearItems = function () { host.setItems(this.__name, []); };
  Field.prototype.insertItemAt = function (name, exportValue, index) {
    host.insertItem(this.__name, String(name), exportValue === undefined ? String(name) : String(exportValue),
      index === undefined ? 0 : Number(index));
  };
  Field.prototype.deleteItemAt = function (index) { host.deleteItem(this.__name, Number(index)); };
  Field.prototype.buttonGetCaption = function () { return fieldProp(this.__name, 'caption', this.__widget); };
  Field.prototype.buttonSetCaption = function (caption) {
    setFieldProp(this.__name, 'caption', String(caption), this.__widget);
  };
  Field.prototype.getLock = function () { return null; };
  Field.prototype.setLock = function () {};
  Field.prototype.signatureInfo = function () { return {}; };
  Field.prototype.signatureValidate = function () { return 0; };
  Field.prototype.setAction = function () {};
  Field.prototype.toString = function () { return '[object Field]'; };

  /* ─── app ─────────────────────────────────────────────────────────────── */

  var app = {
    viewerType: 'KitePDF',
    viewerVersion: host.docProp('viewerVersion'),
    viewerVariation: 'Reader',
    formsVersion: 8,
    language: host.docProp('language'),
    platform: host.docProp('platform'),
    plugIns: [],
    activeDocs: [],
    calculate: true,
    fullscreen: false,
    fs: { isFullScreen: false },
    media: {},
    monitors: [],
    numPlugIns: 0,
    runtimeHighlight: false,
    thermometer: {
      begin: function () {}, end: function () {}, text: '', value: 0, duration: 0, cancelled: false,
    },
    toolbar: false,
    alert: function (message, icon, type, title) {
      var options = message;
      if (message === null || typeof message !== 'object') {
        options = { cMsg: message, nIcon: icon, nType: type, cTitle: title };
      }
      return host.alert({
        message: options.cMsg === undefined ? '' : String(options.cMsg),
        icon: Number(options.nIcon || 0),
        type: Number(options.nType || 0),
        title: options.cTitle === undefined ? '' : String(options.cTitle),
      });
    },
    beep: function () { host.action('beep', {}); },
    response: function (question) {
      var options = question;
      if (question === null || typeof question !== 'object') {
        options = { cQuestion: question, cTitle: arguments[1], cDefault: arguments[2] };
      }
      return host.response({
        question: options.cQuestion === undefined ? '' : String(options.cQuestion),
        title: options.cTitle === undefined ? '' : String(options.cTitle),
        defaultValue: options.cDefault === undefined ? '' : String(options.cDefault),
        password: !!options.bPassword,
      });
    },
    setInterval: function (code, period) {
      return { __timer: timerId(host.setTimer(String(code), Number(period === undefined ? 1000 : period), true)) };
    },
    setTimeOut: function (code, delay) {
      return { __timer: timerId(host.setTimer(String(code), Number(delay === undefined ? 1000 : delay), false)) };
    },
    clearInterval: function (timer) { if (timer) host.clearTimer(timer.__timer); },
    clearTimeOut: function (timer) { if (timer) host.clearTimer(timer.__timer); },
    launchURL: function (url, newFrame) { host.action('launchURL', { url: String(url), newFrame: !!newFrame }); },
    mailMsg: function () { host.action('mailMsg', {}); },
    execMenuItem: function (item) { host.action('execMenuItem', { item: String(item) }); },
    execDialog: function () { return 'cancel'; },
    goBack: function () { host.action('goBack', {}); },
    goForward: function () { host.action('goForward', {}); },
    newDoc: function () { return null; },
    openDoc: function () { return null; },
    popUpMenu: function () { return null; },
    popUpMenuEx: function () { return null; },
    getNthPlugInName: function () { return ''; },
    getPath: function () { return ''; },
    addToolButton: function () {},
    removeToolButton: function () {},
    trustedFunction: function (f) { return f; },
    trustPropagatorFunction: function (f) { return f; },
    beginPriv: function () {},
    endPriv: function () {},
  };

  /* ─── console ─────────────────────────────────────────────────────────── */

  var console_ = {
    println: function (text) { host.console(text === undefined ? '' : String(text)); },
    clear: function () {}, show: function () {}, hide: function () {},
  };

  /* ─── the document, whose members are globals ─────────────────────────── */

  function getField(name) {
    if (name === undefined || name === null) return null;
    var full = String(name);
    var found = host.findField(full);
    return found ? new Field(found[0], found[1]) : null;
  }

  var doc = {
    getField: getField,
    getNthFieldName: function (index) { return host.nthFieldName(Number(index)); },
    calculateNow: function () { host.action('calculateNow', {}); },
    resetForm: function (names) { host.action('resetForm', { fields: names || null }); },
    submitForm: function (options) {
      var o = (options === null || typeof options !== 'object') ? { cURL: options } : options;
      host.action('submitForm', { url: String(o.cURL === undefined ? '' : o.cURL) });
    },
    mailForm: function () { host.action('mailForm', {}); },
    mailDoc: function () { host.action('mailDoc', {}); },
    print: function () { host.action('print', {}); },
    closeDoc: function () { host.action('closeDoc', {}); },
    saveAs: function () { host.action('saveAs', {}); },
    gotoNamedDest: function (name) { host.action('gotoNamedDest', { name: String(name) }); },
    getPageNumWords: function (page) { return host.pageWordCount(Number(page)); },
    getPageNthWord: function (page, index) {
      return host.pageWord(Number(page === undefined ? 0 : page), Number(index === undefined ? 0 : index));
    },
    getPageNthWordQuads: function (page, index) {
      var q = host.wordQuads(Number(page === undefined ? 0 : page), Number(index === undefined ? 0 : index));
      return q.length ? [q] : [];
    },
    getPageBox: function (which, page) { return host.pageBox(String(which || 'Crop'), Number(page || 0)); },
    getAnnots: function (o) {
      var page = (o !== null && typeof o === 'object') ? o.nPage : o;
      return host.annots(page === undefined || page === null ? -1 : Number(page)).map(function (a) {
        return Object.freeze({ type: a[0], rect: a[1], page: a[2], name: a[3], contents: a[4], author: a[5], modDate: a[6], hidden: a[7] });
      });
    },
    getAnnot: function (page, name) {
      var all = this.getAnnots({ nPage: Number(page === undefined ? 0 : page) });
      for (var i = 0; i < all.length; i++) if (all[i].name === String(name)) return all[i];
      return null;
    },
    getOCGs: function () {
      return host.ocgs().map(function (g) { return Object.freeze({ name: g[0], state: g[1], initState: g[1] }); });
    },
    getLinks: function (page, coords) {
      var links = host.links(Number(page === undefined ? 0 : page)).map(function (l) {
        return Object.freeze({ rect: l[0], borderColor: l[1] == null ? ['T'] : ['RGB'].concat(l[1]) });
      });
      if (!coords || coords.length < 4) return links;
      var x1 = Math.min(coords[0], coords[2]), x2 = Math.max(coords[0], coords[2]);
      var y1 = Math.min(coords[1], coords[3]), y2 = Math.max(coords[1], coords[3]);
      return links.filter(function (l) { return l.rect[0] < x2 && l.rect[2] > x1 && l.rect[1] < y2 && l.rect[3] > y1; });
    },
    addField: function () { return null; },
    removeField: function () {},
    addAnnot: function () { return null; },
    addLink: function () { return null; },
    addIcon: function () {},
    getIcon: function () { return null; },
    removeIcon: function () {},
    importAnFDF: function () { return false; },
    exportAsFDF: function () { return ''; },
    exportAsText: function () { return ''; },
    deletePages: function () {}, insertPages: function () {}, replacePages: function () {},
    extractPages: function () { return null; },
    createDataObject: function () {},
    getPrintParams: function () { return { firstPage: 0, lastPage: host.docProp('numPages') - 1 }; },
    syncAnnotScan: function () {},
    spellDictionaryOrder: [], spellLanguageOrder: [],
    ADBE: null, Collab: { addStateModel: function () {}, removeStateModel: function () {} },
    external: false, dirty: false, delay: false, isModal: false, noautocomplete: false,
    layout: 'SinglePage', media: {}, mouseX: 0, mouseY: 0, zoomType: 'FitPage', zoom: 100,
    viewState: null, selectedAnnots: [], icons: null, hidden: false, xfa: null,
    hostContainer: null, innerAppWindowRect: [0, 0, 0, 0], innerDocWindowRect: [0, 0, 0, 0],
    outerAppWindowRect: [0, 0, 0, 0], outerDocWindowRect: [0, 0, 0, 0], pageWindowRect: [0, 0, 0, 0],
    requiresFullSave: false, securityHandler: null, sounds: [], templates: [],
    dataObjects: [], bookmarkRoot: null, calculate: true, disclosed: false,
  };

  /** The read-only facts about the file, asked of the host each time. */
  var docReadOnly = ['numPages', 'pageNum', 'numFields', 'title', 'author', 'subject', 'keywords',
    'creator', 'producer', 'creationDate', 'modDate', 'documentFileName', 'path', 'URL', 'baseURL',
    'filesize', 'permStatusReady', 'security'];
  for (var i = 0; i < docReadOnly.length; i++) {
    (function (prop) {
      Object.defineProperty(doc, prop, {
        get: function () { return host.docProp(prop); },
        set: function (v) { if (prop === 'pageNum') host.action('gotoPage', { page: Number(v) }); },
        enumerable: true, configurable: true,
      });
    })(docReadOnly[i]);
  }

  Object.defineProperty(doc, 'info', {
    get: function () { return host.docProp('info'); }, enumerable: true, configurable: true,
  });

  /* ─── binding it all onto the global object ───────────────────────────── */

  // Chrome's PDF engine makes the document the global object, so a file written for it says
  // getField(...) with no receiver. Acrobat's own documents say this.getField(...), and at the
  // top level `this` is the global object, so putting the members here serves both.
  var g = globalThis;
  for (var key in doc) g[key] = doc[key];
  var docProps = Object.getOwnPropertyNames(doc);
  for (var p = 0; p < docProps.length; p++) {
    var name = docProps[p];
    var descriptor = Object.getOwnPropertyDescriptor(doc, name);
    if (descriptor.get) Object.defineProperty(g, name, descriptor);
  }
  g.app = app;
  g.util = util;
  g.color = color;
  g.console = console_;
  g.display = display;
  g.font = { Cour: 'Cour', Helv: 'Helv', Times: 'Times', TimesB: 'TimesB', ZapfD: 'ZapfD' };
  g.border = { s: 's', d: 'd', b: 'b', i: 'i', u: 'u' };
  g.position = { textOnly: 0, iconOnly: 1, iconTextV: 2, textIconV: 3, iconTextH: 4, textIconH: 5, overlay: 6 };
  g.scaleHow = { proportional: 0, anamorphic: 1 };
  g.scaleWhen = { always: 0, never: 1, tooBig: 2, tooSmall: 3 };
  g.style = { ch: 'check', cr: 'cross', di: 'diamond', ci: 'circle', st: 'star', sq: 'square' };
  g.zoomtype = { none: 'NoVary', fitP: 'FitPage', fitW: 'FitWidth', fitH: 'FitHeight', fitV: 'FitVisibleWidth', pref: 'Preferred', refW: 'ReflowWidth' };
  g.global = { setPersistent: function () {}, subscribe: function () {} };
  g.identity = { name: '', corporation: '', email: '' };
  g.security = {};
  g.Doc = doc;
  g.Field = Field;
  // The event a script sees outside any trigger. A file that reads event.value at the top level
  // of its document script must find the same shape it finds inside one.
  function emptyEvent() {
    return {
      name: 'Open', type: 'Doc', rc: true, willCommit: true, value: '', change: '',
      changeEx: undefined, commitKey: 0, fieldFull: false, keyDown: false, modifier: false,
      richChange: [], richChangeEx: [], richValue: [], selEnd: 0, selStart: 0, shift: false,
      source: null, target: null, targetName: '',
    };
  }
  g.event = emptyEvent();

  // Doc.calculate and app.calculate: false stops every calculation of the document, as PDFium's
  // EnableCalculate and pdf.js's doc.calculate do. The runner asks before each calculate script (#781).
  g.__kiteCalculateOn = function () { return g.calculate !== false && g.app.calculate !== false; };

  // A promise that a script ended with and that is rejected: nothing took it, as the script kept no
  // hold of the one it ended with (#1267). The built-ins are read-only here, so this then is the engine's.
  g.__kiteWatchResult = function () {
    var result = host.result();
    Promise.prototype.then.call(result, undefined, function (e) {
      var text = 'Error';
      try { text = e && e.name && e.message !== undefined ? e.name + ': ' + e.message : String(e); } catch (ignored) {}
      host.rejected(text);
    });
  };

  /** Builds the event object for one trigger, runs [body], and reports what the script left. */
  g.__kiteEvent = function (info, body) {
    var previous = g.event;
    var ev = emptyEvent();
    var built = {
      name: info.name, type: info.type, rc: true, willCommit: !!info.willCommit,
      value: info.value === undefined ? '' : info.value,
      change: info.change === undefined ? '' : info.change,
      changeEx: info.changeEx === undefined ? undefined : info.changeEx,
      selStart: info.selStart === undefined ? 0 : info.selStart,
      selEnd: info.selEnd === undefined ? 0 : info.selEnd,
      commitKey: info.commitKey === undefined ? 0 : info.commitKey,
      fieldFull: false, keyDown: false, modifier: false, shift: !!info.shift,
      richChange: [], richChangeEx: [], richValue: [],
      source: info.field ? getField(info.field) : null,
      target: info.field ? getField(info.field) : null,
      targetName: info.field === undefined ? '' : info.field,
    };
    for (var key in built) ev[key] = built[key];
    if (info.source) {
      // A calculation names the field that started it, which is seldom its target (#1254). The host
      // hears that a script asked, since each field that changed then needs a round of its own (#1269).
      var source = getField(info.source);
      Object.defineProperty(ev, 'source', {
        enumerable: true, configurable: true,
        get: function () { host.sourceRead(); return source; },
        set: function (v) { source = v; },
      });
    }
    g.event = ev;
    try {
      body();
    } finally {
      // The result goes to the host even when the script threw, because a script that fails
      // half way still leaves the value it set, which is what Acrobat shows.
      var result = {
        rc: ev.rc === undefined ? true : !!ev.rc,
        value: ev.value === undefined ? '' : String(ev.value),
        change: ev.change === undefined ? '' : String(ev.change),
      };
      host.eventResult(result);
      g.event = previous;
    }
  };
})();
"""
}
