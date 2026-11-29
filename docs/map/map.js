(function () {
  'use strict';
  var D = window.TowerData;
  function $(id) { return document.getElementById(id); }

  // Good and bad are opposites around "fair", so signal uses two hues with a gray middle. Checked against the light map.
  var SIGNAL = ['#0f4a96', '#519ced', '#9a9a94', '#ec7b7b', '#b01f24'];
  var SPEED = ['#0e3d7e', '#1b64be', '#257de0', '#519ced', '#84b9f3'];
  var SPEED_LABELS = ['100 Mbps or more', '25 to 100', '5 to 25', '1 to 5', 'Under 1'];
  var TOWER = ['#257de0', '#f47230', '#00b894']; // only three stay distinguishable when any two can touch
  var GRAY = '#8a8a86', BAD = '#b01f24';
  var MAX_BYTES = 50 * 1024 * 1024, BIN_PX = 14;

  var data = null, ranked = [], highlight = null, map = null, layer = null, tiles = null, renderer = null;

  function status(text) { $('status').textContent = text; }

  function open(text, name) {
    var d;
    try { d = D.readExport(text); } catch (e) { status(e.message); return; }
    var placed = d.records.filter(function (r) { return r.lat !== null; });
    if (!placed.length) {
      status(d.records.length ? 'None of these readings has a location. In the app, choose Exact or Approximate under History & patterns.'
        : 'No readings found in this file.');
      return;
    }
    data = placed; highlight = null; ranked = D.towers(placed);
    var skipped = [];
    if (d.noPlace) skipped.push(d.noPlace + ' without a location');
    if (d.unreadable) skipped.push(d.unreadable + ' unreadable');
    status(name + ': ' + placed.length + ' readings on the map' + (skipped.length ? ' (left out: ' + skipped.join(', ') + ')' : '') + '.');
    $('main').hidden = false;
    makeMap();
    map.invalidateSize();
    map.fitBounds(L.latLngBounds(placed.map(function (r) { return [r.lat, r.lon]; })), { padding: [24, 24], maxZoom: 17, animate: false });
    draw();
  }

  function makeMap() {
    if (map) return;
    map = L.map('map', { preferCanvas: true, maxZoom: 19, worldCopyJump: false });
    map.attributionControl.setPrefix(false);
    L.control.scale().addTo(map);
    renderer = L.canvas({ padding: 0.2, tolerance: 6 });
    layer = L.layerGroup().addTo(map);
    map.on('moveend', function () { if (data) drawDots(); });
  }

  function inDates() {
    var days = Number($('days').value);
    if (!days) return data;
    // Counted back from the newest reading, so an old export still shows something.
    var last = data.reduce(function (m, r) { return Math.max(m, r.t); }, 0);
    return data.filter(function (r) { return r.t >= last - days * 86400000; });
  }

  function opts() {
    var good = parseFloat($('good').value), slow = parseFloat($('slow').value);
    return { good: isFinite(good) ? good : -95, slow: isFinite(slow) ? slow : 10 };
  }

  /** Which records a view shows. */
  function chosen(view) {
    var o = opts(), all = inDates();
    return all.filter(function (r) {
      if (highlight && D.site(r.cell) !== highlight) return false;
      switch (view) {
        case 'signal': return r.kind === 'signal' && r.dbm !== null && D.isRsrp(r);
        case 'tower': return r.kind === 'signal' && D.site(r.cell) !== null;
        case 'speed': return r.kind === 'speed_test' && r.cellular && r.down !== null;
        case 'slow': return D.slowDespiteSignal(r, o.good, o.slow) !== null;
        default: return r.kind === 'no_service';
      }
    });
  }

  function towerColor(name) {
    if (highlight) return TOWER[0];
    var i = ranked.findIndex(function (t) { return t.name === name; });
    return i >= 0 && i < TOWER.length ? TOWER[i] : GRAY;
  }

  /** Color, shape and lines of text for one group of readings. */
  function describe(view, rs) {
    var o = opts(), head, color, shape = 'dot', lines = [];
    if (view === 'signal') {
      var m = D.median(rs.map(function (r) { return r.dbm; })), i = D.step(D.SIGNAL_STEPS, m);
      color = SIGNAL[i]; head = Math.round(m) + ' dBm'; lines.push(D.SIGNAL_STEPS[i].label);
    } else if (view === 'tower') {
      var n = {};
      rs.forEach(function (r) { var s = D.site(r.cell); n[s] = (n[s] || 0) + 1; });
      var names = Object.keys(n).sort(function (a, b) { return n[b] - n[a]; });
      color = towerColor(names[0]); head = names[0];
      if (names.length > 1) lines.push('and ' + (names.length - 1) + ' other tower' + (names.length > 2 ? 's' : ''));
    } else if (view === 'speed') {
      var d = D.median(rs.map(function (r) { return r.down; })), k = D.step(D.SPEED_STEPS, d);
      color = SPEED[k]; head = d.toFixed(1) + ' Mbps down';
    } else if (view === 'slow') {
      var bad = rs.filter(function (r) { return D.slowDespiteSignal(r, o.good, o.slow); });
      color = bad.length ? BAD : GRAY; shape = bad.length ? 'square' : 'dot';
      head = bad.length + ' of ' + rs.length + ' tests slow';
      lines.push('Typical ' + D.median(rs.map(function (r) { return r.down; })).toFixed(1) + ' Mbps at ' +
        Math.round(D.median(rs.map(function (r) { return r.dbm; }))) + ' dBm');
    } else { color = BAD; shape = 'square'; head = 'No service'; }
    lines.push(rs.length + (view === 'speed' || view === 'slow' ? ' test' : ' reading') + (rs.length === 1 ? '' : 's'));
    var a = new Date(rs[0].t).toLocaleDateString(), b = new Date(rs[rs.length - 1].t).toLocaleDateString();
    lines.push(a === b ? a : a + ' to ' + b);
    return { color: color, shape: shape, head: head, lines: lines };
  }

  function card(x) {
    var el = document.createElement('div'), b = document.createElement('b');
    b.textContent = x.head; el.appendChild(b);
    x.lines.forEach(function (l) { var p = document.createElement('div'); p.textContent = l; el.appendChild(p); });
    return el;
  }

  function drawDots() {
    var view = $('view').value, z = map.getZoom(), view4 = map.getBounds().pad(0.2), bins = new Map();
    chosen(view).forEach(function (r) {
      if (!view4.contains([r.lat, r.lon])) return;
      var p = map.project([r.lat, r.lon], z), k = Math.floor(p.x / BIN_PX) + ':' + Math.floor(p.y / BIN_PX);
      var b = bins.get(k);
      if (b) b.push(r); else bins.set(k, [r]);
    });
    layer.clearLayers();
    bins.forEach(function (rs) {
      var x = describe(view, rs);
      var lat = D.median(rs.map(function (r) { return r.lat; })), lon = D.median(rs.map(function (r) { return r.lon; }));
      var style = { renderer: renderer, color: '#ffffff', weight: 1.5, fillColor: x.color, fillOpacity: 1 }, mark;
      if (x.shape === 'square') {
        var c = map.project([lat, lon], z);
        mark = L.rectangle([map.unproject(c.subtract([6, 6]), z), map.unproject(c.add([6, 6]), z)], style);
      } else { style.radius = 6; mark = L.circleMarker([lat, lon], style); }
      mark.bindTooltip(function () { return card(x); }, { sticky: true });
      mark.bindPopup(function () { return card(x); });
      layer.addLayer(mark);
    });
    document.body.dataset.marks = String(bins.size);
  }

  function legendItem(color, label, square) {
    var li = document.createElement('li'), ns = 'http://www.w3.org/2000/svg', svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('width', 18); svg.setAttribute('height', 18); svg.setAttribute('aria-hidden', 'true');
    var m = document.createElementNS(ns, square ? 'rect' : 'circle');
    var at = square ? { x: 3, y: 3, width: 12, height: 12 } : { cx: 9, cy: 9, r: 6 };
    Object.keys(at).forEach(function (k) { m.setAttribute(k, at[k]); });
    m.setAttribute('fill', color); svg.appendChild(m); li.appendChild(svg);
    li.appendChild(document.createTextNode(label));
    $('legend').appendChild(li);
  }

  function drawLegend(view, shown) {
    var o = opts();
    $('legend').textContent = '';
    if (view === 'signal') D.SIGNAL_STEPS.forEach(function (s, i) {
      legendItem(SIGNAL[i], s.label + (isFinite(s.min) ? ' (' + s.min + ' dBm or better)' : ' (under -110 dBm)'));
    });
    else if (view === 'speed') SPEED_LABELS.forEach(function (l, i) { legendItem(SPEED[i], l); });
    else if (view === 'tower') {
      if (highlight) legendItem(TOWER[0], highlight);
      else {
        ranked.slice(0, TOWER.length).forEach(function (t, i) { legendItem(TOWER[i], t.name); });
        if (ranked.length > TOWER.length) legendItem(GRAY, 'Other towers');
      }
    } else if (view === 'slow') {
      legendItem(BAD, 'Slow at least once, with good signal', true);
      legendItem(GRAY, 'Good signal and not slow');
    } else legendItem(BAD, 'No service', true);
    var what = { signal: 'signal readings', tower: 'readings with a tower', speed: 'mobile speed tests', slow: 'speed tests with good signal', none: 'no-service notes' }[view];
    var text = shown ? shown + ' ' + what + ' shown' : 'No ' + what + ' to show';
    if (highlight) text += ' for ' + highlight;
    text += '.';
    if (view === 'none' && !shown && !highlight) text += ' Older versions of the app don\'t record these, so this doesn\'t mean there was service everywhere.';
    if (view === 'slow' && shown) text += ' Good signal with slow speed often means a busy tower, but one test proves little.';
    $('note').textContent = text;
  }

  function drawTowers() {
    var body = $('towers');
    body.textContent = '';
    D.towers(inDates()).slice(0, 50).forEach(function (t) {
      var tr = document.createElement('tr'), td = document.createElement('td'), b = document.createElement('button');
      b.type = 'button'; b.textContent = t.name; b.setAttribute('aria-pressed', String(t.name === highlight));
      b.addEventListener('click', function () { highlight = highlight === t.name ? null : t.name; draw(); });
      td.appendChild(b); tr.appendChild(td);
      [t.readings, t.dbm === null ? '—' : Math.round(t.dbm) + ' dBm', t.tests, t.down === null ? '—' : t.down.toFixed(1) + ' Mbps'].forEach(function (v) {
        var c = document.createElement('td'); c.textContent = v; tr.appendChild(c);
      });
      body.appendChild(tr);
    });
  }

  function draw() {
    if (!data) return;
    var view = $('view').value;
    $('slowOpts').hidden = view !== 'slow';
    drawDots(); drawLegend(view, chosen(view).length); drawTowers();
  }

  function setTiles(on) {
    if (on && !tiles) tiles = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19, attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
    });
    if (!map || !tiles) return;
    if (on) tiles.addTo(map); else map.removeLayer(tiles);
    $('tileNote').textContent = on ? 'OpenStreetMap can see which area you\'re looking at. Your readings aren\'t sent.'
      : 'The street map is off. Turning it on loads pictures from OpenStreetMap, which tells OpenStreetMap the area you\'re looking at. Your readings aren\'t sent.';
  }

  function readFile(f) {
    if (!f) return;
    if (f.size > MAX_BYTES) { status('That file is too big for an export.'); return; }
    status('Reading…');
    f.text().then(function (t) { open(t, f.name); }, function () { status("Couldn't read that file."); });
  }

  $('file').addEventListener('change', function () { readFile(this.files[0]); this.value = ''; });
  $('demo').addEventListener('click', function () { open(D.demo(Date.now()), 'Made-up data'); });
  ['days', 'view', 'good', 'slow'].forEach(function (id) { $(id).addEventListener('change', draw); });
  $('tiles').addEventListener('change', function () { setTiles(this.checked); });
  $('tiles').checked = false;
  document.addEventListener('dragover', function (e) { e.preventDefault(); document.body.classList.add('drag'); });
  document.addEventListener('dragleave', function (e) { if (!e.relatedTarget) document.body.classList.remove('drag'); });
  document.addEventListener('drop', function (e) { e.preventDefault(); document.body.classList.remove('drag'); readFile(e.dataTransfer.files[0]); });
})();
