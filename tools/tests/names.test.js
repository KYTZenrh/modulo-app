// Web UI display-name cleanup (assets/web/names.js) against the shared vectors also used by Kotlin.
'use strict';
const test = require('node:test');
const assert = require('node:assert');
const N = require('../../app/src/main/assets/web/names.js');
const V = require('./artist-names.vectors.json');

test('display vectors (shared with ArtistNamesTest.kt)', () => {
  assert.ok(V.display.length >= 15);
  for (const c of V.display) assert.strictEqual(N.display(c.artist, c.title), c.expect, JSON.stringify(c));
});

test('date vectors', () => {
  for (const c of V.dateLike) assert.strictEqual(N.isDateLike(c.value), c.expect, c.value);
});

test('artistOf falls back to a non-date subtitle', () => {
  assert.strictEqual(N.artistOf({ title: 'x', artist: null, subtitle: 'Arijit Singh' }), 'Arijit Singh');
  assert.strictEqual(N.artistOf({ title: 'x', artist: null, subtitle: '4 Apr 2013' }), '');
  assert.strictEqual(N.artistOf({ title: 'Despacito', artist: 'LuisFonsiVEVO' }), 'Luis Fonsi');
});
