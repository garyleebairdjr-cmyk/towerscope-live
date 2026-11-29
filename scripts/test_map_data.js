// node scripts/test_map_data.js
const assert = require('assert');
const D = require('../docs/map/data.js');
const H = 'time_utc,local_hour,kind,latitude,longitude,cell,radio,signal_dbm,sinr_db,rsrq_db,download_mbps,upload_mbps,ping_ms,cellular,phone';
const NEW = H + ',timing_advance,timing_advance_us,channel,gps_accuracy_m';
assert.deepStrictEqual(D.parseCsv('﻿a,b\r\n"x, ""y""","1\n2"\n'), [['a', 'b'], ['x, "y"', '1\n2']]);
assert.throws(() => D.readExport('name,age\nx,1'), /time_utc/);
assert.throws(() => D.readExport(''), /doesn't look like/);
const old = D.readExport([H,
  '2026-11-01T10:00:00Z,10,signal,40.1,-100.1,LTE:310:260:1:21527043,LTE,-85,,,,,,,"Acme, Inc"',
  '2026-11-01T10:02:00Z,10,speed_test,40.1,-100.1,LTE:310:260:1:21527043,,,,,3.5,1.0,40,yes,P',
  '2026-11-01T11:00:00Z,10,speed_test,40.1,-100.1,LTE:310:260:1:21527043,,,,,3.5,1.0,40,yes,P',
  '2026-11-01T10:02:00Z,10,speed_test,40.1,-100.1,,,,,,3.5,1.0,40,no,P',
  '2026-11-01T10:00:00Z,10,signal,,,LTE:310:260:1:5,LTE,-90,,,,,,,P',
  '2026-11-01T10:00:00Z,10,signal,99,500,LTE:310:260:1:5,LTE,-90,,,,,,,P',
  'bad,row'].join('\n'));
assert.strictEqual(old.unreadable, 1);
assert.strictEqual(old.noPlace, 2);
const tests = old.records.filter(r => r.kind === 'speed_test');
assert.deepStrictEqual(tests.map(r => r.dbm).sort(), [-85, null, null].sort());
assert.strictEqual(tests.filter(r => D.slowDespiteSignal(r, -95, 10) === true).length, 1);
assert.strictEqual(tests.filter(r => D.slowDespiteSignal(r, -80, 10) !== null).length, 0);
const nu = D.readExport([NEW,
  '2026-11-01T10:00:00Z,10,no_service,40.1,-100.1,,,,,,,,,,P,,,,12',
  '2026-11-01T10:02:00Z,10,speed_test,40.1,-100.1,LTE:310:260:1:21527043,LTE,-97,4,-12,3.5,1.0,40,yes,P,,,,9'].join('\n'));
assert.strictEqual(nu.records[0].kind, 'no_service');
assert.strictEqual(nu.records[1].dbm, -97);
assert.strictEqual(D.site('LTE:310:260:1:21527043'), 'LTE 310-260 tower 84090');
assert.strictEqual(D.site('LTE:pci1:ch2'), null);
assert.strictEqual(D.site(''), null);
assert.deepStrictEqual([-80, -81, -100, -111].map(v => D.step(D.SIGNAL_STEPS, v)), [0, 1, 2, 4]);
assert.strictEqual(D.median([3, 1, 2, 10]), 2.5);
const demo = D.readExport(D.demo(Date.UTC(2026, 10, 28)));
assert.strictEqual(demo.unreadable + demo.noPlace, 0);
assert(demo.records.some(r => r.kind === 'no_service') && demo.records.some(r => D.slowDespiteSignal(r, -95, 10)));
assert.strictEqual(D.towers(demo.records).length, 4);
console.log('map data: all checks passed');
