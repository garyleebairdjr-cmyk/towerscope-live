// Reading and summarising the CSV export. No page code here, so it can be tested with Node.
(function (root) {
  'use strict';

  /** Splits CSV text into rows, with quoted fields. */
  function parseCsv(text) {
    var rows = [], row = [], cur = '', quoted = false;
    if (text.charCodeAt(0) === 0xFEFF) text = text.slice(1);
    for (var i = 0; i < text.length; i++) {
      var c = text[i];
      if (quoted) {
        if (c === '"') { if (text[i + 1] === '"') { cur += '"'; i++; } else quoted = false; }
        else cur += c;
      } else if (c === '"') quoted = true;
      else if (c === ',') { row.push(cur); cur = ''; }
      else if (c === '\n' || c === '\r') {
        if (c === '\r' && text[i + 1] === '\n') i++;
        row.push(cur); cur = '';
        if (row.length > 1 || row[0] !== '') rows.push(row);
        row = [];
      } else cur += c;
    }
    if (cur !== '' || row.length) { row.push(cur); rows.push(row); }
    return rows;
  }

  function num(v) {
    if (v === undefined || v.trim() === '') return null;
    var n = Number(v);
    return isFinite(n) ? n : null;
  }

  /** The export's records. Throws an Error with a plain message when this isn't an export. */
  function readExport(text) {
    var rows = parseCsv(text);
    var head = (rows.shift() || []).map(function (h) { return h.trim(); });
    var at = {};
    head.forEach(function (h, i) { at[h] = i; });
    ['time_utc', 'kind', 'latitude', 'longitude'].forEach(function (k) {
      if (!(k in at)) throw new Error("This doesn't look like a TowerScope export: the " + k + ' column is missing.');
    });
    var out = { records: [], noPlace: 0, unreadable: 0 };
    rows.forEach(function (r) {
      function get(k) { return k in at ? r[at[k]] : undefined; }
      var t = Date.parse(get('time_utc') || '');
      var kind = get('kind');
      if (isNaN(t) || ['signal', 'speed_test', 'no_service'].indexOf(kind) < 0) { out.unreadable++; return; }
      var lat = num(get('latitude')), lon = num(get('longitude'));
      var placed = lat !== null && lon !== null && Math.abs(lat) <= 85 && Math.abs(lon) <= 180;
      if (!placed) out.noPlace++;
      out.records.push({
        t: t, kind: kind, lat: placed ? lat : null, lon: placed ? lon : null,
        hour: num(get('local_hour')), cell: get('cell') || '', radio: get('radio') || '',
        dbm: num(get('signal_dbm')), sinr: num(get('sinr_db')),
        down: num(get('download_mbps')), up: num(get('upload_mbps')), ping: num(get('ping_ms')),
        cellular: get('cellular') === 'yes'
      });
    });
    out.records.sort(function (a, b) { return a.t - b.t; });
    joinSignals(out.records);
    return out;
  }

  var JOIN_MS = 5 * 60 * 1000;

  /** Older exports don't hold the signal during a speed test; use the nearest reading of the same cell within 5 minutes. */
  function joinSignals(records) {
    var signals = records.filter(function (r) { return r.kind === 'signal' && r.dbm !== null; });
    records.forEach(function (r) {
      if (r.kind !== 'speed_test' || !r.cellular || r.dbm !== null || !r.cell) return;
      var lo = 0, hi = signals.length;
      while (lo < hi) { var m = (lo + hi) >> 1; if (signals[m].t < r.t - JOIN_MS) lo = m + 1; else hi = m; }
      var best = null;
      for (; lo < signals.length && signals[lo].t <= r.t + JOIN_MS; lo++) {
        var s = signals[lo];
        if (s.cell === r.cell && (!best || Math.abs(s.t - r.t) < Math.abs(best.t - r.t))) best = s;
      }
      if (best) { r.dbm = best.dbm; r.radio = r.radio || best.radio; r.joined = true; }
    });
  }

  /** RSRP, so comparable with the thresholds below; 2G and 3G figures aren't. */
  function isRsrp(r) { return r.radio === 'LTE' || r.radio === 'NR'; }

  var SIGNAL_STEPS = [
    { min: -80, label: 'Excellent' }, { min: -90, label: 'Good' }, { min: -100, label: 'Fair' },
    { min: -110, label: 'Weak' }, { min: -Infinity, label: 'Very weak' }
  ];
  var SPEED_STEPS = [{ min: 100 }, { min: 25 }, { min: 5 }, { min: 1 }, { min: 0 }];
  function step(steps, v) { for (var i = 0; i < steps.length; i++) if (v >= steps[i].min) return i; return steps.length - 1; }

  function slowDespiteSignal(r, goodDbm, slowMbps) {
    if (r.kind !== 'speed_test' || !r.cellular || r.down === null || r.dbm === null || !isRsrp(r)) return null;
    if (r.dbm < goodDbm) return null;
    return r.down < slowMbps;
  }

  /** The tower (site) a cell belongs to. LTE fixes the split; the 5G one is a common assumption. */
  function site(cellKey) {
    var p = cellKey.split(':');
    if (p.length !== 5 || !/^\d+$/.test(p[4])) return null;
    var net = p[1] + '-' + (p[2].length < 2 ? '0' + p[2] : p[2]), id = Number(p[4]);
    if (p[0] === 'LTE') return 'LTE ' + net + ' tower ' + Math.floor(id / 256);
    if (p[0] === 'NR') return '5G ' + net + ' tower ' + Math.floor(id / 4096) + ' (likely)';
    return p[0] + ' ' + net + ' cell ' + id;
  }

  function median(xs) {
    if (!xs.length) return null;
    var s = xs.slice().sort(function (a, b) { return a - b; }), m = s.length >> 1;
    return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
  }

  /** Towers by number of signal readings, most first. */
  function towers(records) {
    var by = {};
    records.forEach(function (r) {
      var s = site(r.cell);
      if (!s) return;
      var t = by[s] || (by[s] = { name: s, n: 0, dbm: [], down: [] });
      if (r.kind === 'signal') { t.n++; if (r.dbm !== null && isRsrp(r)) t.dbm.push(r.dbm); }
      if (r.kind === 'speed_test' && r.cellular && r.down !== null) t.down.push(r.down);
    });
    return Object.keys(by).map(function (k) {
      var t = by[k];
      return { name: t.name, readings: t.n, dbm: median(t.dbm), tests: t.down.length, down: median(t.down) };
    }).sort(function (a, b) { return b.readings - a.readings || (a.name < b.name ? -1 : 1); });
  }

  /** Made-up readings along a few streets, so the page can be tried without an export. */
  function demo(now) {
    var seed = 7;
    function rnd() { seed = (seed * 16807) % 2147483647; return seed / 2147483647; }
    var lines = ['time_utc,local_hour,kind,latitude,longitude,cell,radio,signal_dbm,sinr_db,rsrq_db,download_mbps,upload_mbps,ping_ms,cellular,phone'];
    var sites = [[0.004, -0.006, 84090], [-0.006, 0.005, 84117], [0.009, 0.010, 84203], [-0.011, -0.010, 84260]];
    for (var i = 0; i < 900; i++) {
      var ew = i % 2 === 0, street = (Math.floor(rnd() * 9) - 4) * 0.003, along = (rnd() - 0.5) * 0.028;
      var la = (ew ? street : along) + (rnd() - 0.5) * 0.0002, lo = (ew ? along : street) * 1.3 + (rnd() - 0.5) * 0.0002;
      var t = new Date(now - Math.floor(rnd() * 60 * 86400000)).toISOString().slice(0, 19) + 'Z';
      var best = null;
      sites.forEach(function (s) { var d = Math.hypot(la - s[0], (lo - s[1]) * 0.75); if (!best || d < best.d) best = { d: d, id: s[2] }; });
      var dbm = Math.round(-68 - 22 * Math.log10(1 + best.d / 0.0012) * 1.6 + (rnd() - 0.5) * 10);
      var P = (40 + la).toFixed(6) + ',' + (-100 + lo).toFixed(6), cell = 'LTE:999:99:1:' + (best.id * 256 + 1 + i % 3);
      var hole = Math.hypot(la + 0.009, lo - 0.016) < 0.004;
      if (hole) lines.push(t + ',12,no_service,' + P + ',,,,,,,,,,Demo phone');
      else if (i % 9 === 0) {
        var busy = best.id === 84117, down = Math.max(0.4, (busy ? 5 : 70) * (0.5 + rnd()) * Math.max(0.15, (dbm + 122) / 45));
        lines.push(t + ',18,speed_test,' + P + ',' + cell + ',LTE,' + dbm + ',,,' + down.toFixed(1) + ',8.0,35.0,yes,Demo phone');
      } else lines.push(t + ',12,signal,' + P + ',' + cell + ',LTE,' + dbm + ',,,,,,,Demo phone');
    }
    return lines.join('\n');
  }

  var api = {
    parseCsv: parseCsv, readExport: readExport, isRsrp: isRsrp, SIGNAL_STEPS: SIGNAL_STEPS, SPEED_STEPS: SPEED_STEPS,
    step: step, slowDespiteSignal: slowDespiteSignal, site: site, median: median, towers: towers, demo: demo
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.TowerData = api;
})(this);
