// Unit tests for the lyrics add-on's matching rules. Run: node --test tools/tests/
'use strict';
const test = require('node:test');
const assert = require('node:assert');
const M = require('../../app/src/main/assets/catalog/test-addons/lyrics/match.js');

test('Despacito regression: VEVO channel + "Artist - Title ft." video title', () => {
  const c = M.clean({ title: 'Luis Fonsi - Despacito ft. Daddy Yankee', artist: 'LuisFonsiVEVO' });
  assert.deepStrictEqual(c, { title: 'Despacito', artist: 'Luis Fonsi' });
});

test('Despacito regression: caller title only + filled VEVO artist', () => {
  assert.deepStrictEqual(M.clean({ title: 'Despacito', artist: 'LuisFonsiVEVO' }), { title: 'Despacito', artist: 'Luis Fonsi' });
});

test('camel-case splitting', () => {
  assert.strictEqual(M.splitCamel('LuisFonsi'), 'Luis Fonsi');
  assert.strictEqual(M.splitCamel('TaylorSwift'), 'Taylor Swift');
  assert.strictEqual(M.splitCamel('PaulMcCartney'), 'Paul McCartney');
  assert.strictEqual(M.splitCamel('ABBA'), 'ABBA');
  assert.strictEqual(M.splitCamel('deadmau5'), 'deadmau5');
  assert.strictEqual(M.splitCamel('Dua Lipa'), 'Dua Lipa');
});

test('channel suffixes are stripped', () => {
  assert.strictEqual(M.cleanArtist('Queen - Topic'), 'Queen');
  assert.strictEqual(M.cleanArtist('OliviaRodrigoVEVO'), 'Olivia Rodrigo');
  assert.strictEqual(M.cleanArtist('Imagine Dragons Official'), 'Imagine Dragons');
  assert.strictEqual(M.cleanArtist('BadBunnyOficial'), 'Bad Bunny');
  assert.strictEqual(M.cleanArtist('AC/DC'), 'AC/DC');
});

test('video-title noise in several languages', () => {
  assert.deepStrictEqual(M.clean({ title: 'Queen – Bohemian Rhapsody (Official Video Remastered)', artist: 'Queen Official' }), { title: 'Bohemian Rhapsody', artist: 'Queen' });
  assert.deepStrictEqual(M.clean({ title: 'Rosalía - Malamente (Cap.1: Augurio) [Video Oficial]', artist: 'ROSALÍA' }).artist, 'Rosalía');
  assert.strictEqual(M.clean({ title: 'Inna - Hot (Official Video) [4K]', artist: 'Inna' }).title, 'Hot');
  assert.strictEqual(M.clean({ title: 'Tum Hi Ho | Aashiqui 2 | Arijit Singh', artist: 'T-Series' }).title, 'Tum Hi Ho');
  assert.strictEqual(M.clean({ title: 'Tu Mil Jaaye (From "KING")', artist: 'T-Series' }).title, 'Tu Mil Jaaye');
});

test('label channel is not mistaken for the artist when the title names one', () => {
  // "T-Series" uploads: no "Artist - Title" pattern -> keep title, artist stays the channel (search falls back to title-only)
  const p = M.plan({ title: 'Kesariya - Brahmastra | Ranbir Kapoor', artist: 'T-Series', durationMs: 268000 });
  assert.ok(p.steps.some(s => s.path.startsWith('/api/search?track_name=') && !s.path.includes('artist_name')), 'has title-only fallback');
});

test('plan: get -> artist search -> title-only search', () => {
  const p = M.plan({ title: 'Despacito', artist: 'LuisFonsiVEVO', durationMs: 282000 });
  assert.deepStrictEqual(p.steps.map(s => s.kind), ['get', 'search', 'search']);
  assert.ok(p.steps[0].path.includes('artist_name=Luis%20Fonsi') && p.steps[0].path.includes('duration=282'));
  assert.strictEqual(p.steps[2].path, '/api/search?track_name=Despacito');
});

test('pick: requires title match plus artist or duration; prefers synced', () => {
  const c = { title: 'Despacito', artist: 'Luis Fonsi' };
  const results = [
    { trackName: 'Despacito', artistName: 'Some Cover Band', duration: 200, plainLyrics: 'x' },          // wrong artist, wrong duration
    { trackName: 'Despacito', artistName: 'Luis Fonsi', duration: 229, plainLyrics: 'plain' },
    { trackName: 'Despacito (feat. Daddy Yankee)', artistName: 'Luis Fonsi & Daddy Yankee', duration: 228, syncedLyrics: '[00:01.00] x' },
    { trackName: 'Other Song', artistName: 'Luis Fonsi', duration: 228, syncedLyrics: '[00:01.00] y' },
  ];
  assert.strictEqual(M.pick(results, c, 229).syncedLyrics, '[00:01.00] x');
  assert.strictEqual(M.pick([results[0]], c, 229), null, 'cover band rejected');
  assert.strictEqual(M.pick([results[0]], { title: 'Despacito', artist: '' }, 200).artistName, 'Some Cover Band', 'title-only accepts duration match');
});

test('the host copy of match.js equals the lyrics add-on copy (except the header line)', () => {
  const fs = require('node:fs');
  const strip = p => fs.readFileSync(p, 'utf8').split('\n').slice(1).join('\n');
  assert.strictEqual(strip(require.resolve('../../app/src/main/assets/web/lyrics/match.js')),
                     strip(require.resolve('../../app/src/main/assets/catalog/test-addons/lyrics/match.js')));
});
