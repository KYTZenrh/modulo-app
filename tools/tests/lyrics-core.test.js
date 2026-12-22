// Unit tests for the built-in lyrics engine (app/src/main/assets/web/lyrics/lyrics-core.js).
// Fixtures are synthetic (no copyrighted lyrics); structure follows Lyricsfile 1.0 as served by LRCLIB.
'use strict';
const test = require('node:test');
const assert = require('node:assert');
const yaml = require('../../app/src/main/assets/web/lyrics/vendor/js-yaml.min.js');
const L = require('../../app/src/main/assets/web/lyrics/lyrics-core.js');

const WORD_YAML = `version: "1.0"
metadata:
  title: Test Song
  artist: Test Artist
  duration_ms: 200000
lines:
- text: Hello bright world
  start_ms: 1000
  end_ms: 2600
  words:
  - text: 'Hello '
    start_ms: 1000
  - text: 'bright '
    start_ms: 1500
  - text: world
    start_ms: 2000
- text: It''s "quoted" here
  start_ms: 3000
  end_ms: 4000
  words:
  - text: 'It''s '
    start_ms: 3000
  - text: '"quoted" '
    start_ms: 3300
  - text: here
    start_ms: 3700
`;

test('lyricsfile with words: real timings, word ends from next word / line end', () => {
  const m = L.parseLyricsfile(WORD_YAML, yaml);
  assert.strictEqual(m.kind, 'word'); assert.strictEqual(m.estimated, false);
  assert.strictEqual(m.lines.length, 2);
  assert.deepStrictEqual(m.lines[0].words.map(w => [w.text, w.start, w.end]), [['Hello ', 1000, 1500], ['bright ', 1500, 2000], ['world', 2000, 2600]]);
  assert.strictEqual(m.lines[1].words[0].text, "It's ");          // YAML '' escape
  assert.strictEqual(m.lines[1].words[1].text, '"quoted" ');
});

test('lyricsfile validation rejects bad data', () => {
  assert.throws(() => L.parseLyricsfile('version: "2.0"\nlines: []', yaml));
  assert.throws(() => L.parseLyricsfile(WORD_YAML.replace('start_ms: 1500', 'start_ms: -5'), yaml));
  assert.throws(() => L.parseLyricsfile(WORD_YAML.replace('end_ms: 4000', 'end_ms: 10'), yaml));
  assert.throws(() => L.parseLyricsfile('', yaml));
  assert.throws(() => L.parseLyricsfile('!!js/function "x"', yaml));   // JSON schema: no custom tags
});

test('line-only lyricsfile -> estimated words inside the line', () => {
  const m = L.parseLyricsfile('version: "1.0"\nmetadata: {title: a, artist: b}\nlines:\n- text: one two three\n  start_ms: 0\n  end_ms: 3000\n', yaml);
  assert.strictEqual(m.kind, 'line'); assert.strictEqual(m.estimated, true);
});

test('plain LRC -> line kind with estimated word timing', () => {
  const m = L.parseLrc('[ar:x]\n[00:01.00] first line here\n[00:05.50] second\n');
  assert.strictEqual(m.kind, 'line'); assert.strictEqual(m.estimated, true);
  assert.strictEqual(m.lines.length, 2);
  assert.strictEqual(m.lines[0].start, 1000); assert.strictEqual(m.lines[0].end, 5500);
  const w = m.lines[0].words;
  assert.strictEqual(w.length, 3);
  assert.strictEqual(w[0].start, 1000);
  assert.ok(w[2].end <= 1000 + 0.85 * 4500 + 1, 'sung within 85% of the gap');
  assert.ok(w[1].start > w[0].start && w[2].start > w[1].start);
});

test('enhanced LRC word tags are real word timings', () => {
  const m = L.parseLrc('[00:10.00]<00:10.00>Hel<00:10.40>lo <00:11.00>world<00:12.00>\n[00:13.00]next');
  assert.strictEqual(m.kind, 'word'); assert.strictEqual(m.estimated, false);
  assert.deepStrictEqual(m.lines[0].words.map(w => [w.text, w.start, w.end]), [['Hel', 10000, 10400], ['lo ', 10400, 11000], ['world', 11000, 12000]]);
  assert.strictEqual(m.lines[0].text, 'Hello world');
});

test('LRC offset tag and repeated timestamps', () => {
  const m = L.parseLrc('[offset:500]\n[00:02.00][00:20.00] chorus');
  assert.deepStrictEqual(m.lines.map(l => l.start), [1500, 19500]);
});

test('fromRecord prefers word lyricsfile, falls back to LRC, plain, instrumental', () => {
  assert.strictEqual(L.fromRecord({ hasWordSync: true, lyricsfile: WORD_YAML, syncedLyrics: '[00:01.00] x' }, yaml).kind, 'word');
  assert.strictEqual(L.fromRecord({ hasWordSync: true, lyricsfile: 'garbage: [', syncedLyrics: '[00:01.00] x' }, yaml).kind, 'line');
  assert.strictEqual(L.fromRecord({ hasWordSync: false, syncedLyrics: '[00:01.00] x' }, yaml).kind, 'line');
  assert.strictEqual(L.fromRecord({ plainLyrics: 'just text' }, yaml).kind, 'plain');
  assert.strictEqual(L.fromRecord({ instrumental: true }, yaml).kind, 'instrumental');
  assert.strictEqual(L.fromRecord(null, yaml).kind, 'none');
});

test('lineAt and wordProgress', () => {
  const lines = [{ start: 1000 }, { start: 3000 }, { start: 5000 }];
  assert.strictEqual(L.lineAt(lines, 500), -1);
  assert.strictEqual(L.lineAt(lines, 3000), 1);
  assert.strictEqual(L.lineAt(lines, 9999), 2);
  assert.strictEqual(L.wordProgress({ start: 100, end: 200 }, 150), 0.5);
  assert.strictEqual(L.wordProgress({ start: 100, end: 200 }, 50), 0);
  assert.strictEqual(L.wordProgress({ start: 100, end: 200 }, 250), 1);
});

test('clock interpolates, snaps on seeks, never runs backwards while playing', () => {
  const c = new L.Clock();
  c.update(10000, true, 0);
  assert.strictEqual(c.now(500), 10500);
  c.update(10450, true, 500);                 // small lag: absorbed, no backward step
  assert.ok(c.now(501) >= 10500);
  c.update(60000, true, 600);                 // seek: snap
  assert.strictEqual(c.now(600), 60000);
  c.update(60000, false, 700);                // paused: frozen
  assert.strictEqual(c.now(5000), 60000);
});

test('fromTimedLines: YouTube Music cue ranges -> line model with estimated words', () => {
  const C = require('../../app/src/main/assets/web/lyrics/lyrics-core.js');
  const m = C.fromTimedLines([{ text: '♪', start: 0, end: 17943 }, { text: "We're no strangers to love", start: 17943, end: 21923 }, { text: 'x', start: 5, end: 1 }]);
  assert.equal(m.kind, 'line'); assert.equal(m.estimated, true);
  assert.equal(m.lines.length, 1);
  assert.equal(m.lines[0].words[0].start, 17943);
  assert.ok(m.lines[0].words.at(-1).end <= 21923);
});

test('approximatePlain: spreads lines over the song, monotonic, inside the song, labelled', () => {
  const C = require('../../app/src/main/assets/web/lyrics/lyrics-core.js');
  const text = 'Line one here\nLine two is a bit longer\n\nSecond stanza starts\nAnd ends';
  const m = C.approximatePlain(text, 200000);
  assert.equal(m.approximate, true); assert.equal(m.lines.length, 4);
  for (let i = 1; i < m.lines.length; i++) assert.ok(m.lines[i].start >= m.lines[i - 1].end);
  assert.ok(m.lines[0].start >= 15000 - 1 && m.lines.at(-1).end <= 200000 * 0.94 + 1);
  assert.ok(m.lines[2].start - m.lines[1].end > m.lines[1].start - m.lines[0].end);   // stanza pause is longer
  assert.equal(C.approximatePlain(text, 0), null);
  assert.equal(C.approximatePlain('', 200000), null);
});

test('parseTtml: word spans, syllables join, background vocals, duet agent, entities, clock formats', () => {
  const C = require('../../app/src/main/assets/web/lyrics/lyrics-core.js');
  const x = '<tt><head><metadata><ttm:agent type="person" xml:id="v1"/><ttm:agent type="person" xml:id="v2"/><ttm:agent type="other" xml:id="v2000"/></metadata></head><body dur="3:00.500"><div>' +
    '<p begin="0.100" end="0.500" ttm:agent="v2000"><span begin="0.1" end="0.5">Hey</span></p>' +
    '<p begin="1.000" end="3.000" ttm:agent="v1"><span begin="1.0" end="1.5">Is</span> <span begin="1.5" end="2.0">fan</span><span begin="2.0" end="3.0">ta&apos;sy</span>' +
    '<span ttm:role="x-bg"><span begin="2.2" end="2.6">(ooh)</span></span></p>' +
    '<p begin="1:04.5" end="1:06" ttm:agent="v2"><span begin="64.5" end="66">Rock &amp; roll</span></p></div></body></tt>';
  const m = C.parseTtml(x);
  assert.equal(m.kind, 'word'); assert.equal(m.estimated, false); assert.equal(m.lines.length, 3);
  assert.equal(m.lines[0].opposite, undefined);   // group line before the lead's first line does not flip the lead
  m.lines.shift();
  assert.equal(m.lines[0].text, "Is fanta'sy");
  assert.deepEqual(m.lines[0].words.map(w => [w.text, w.start, w.end]), [['Is ', 1000, 1500], ['fan', 1500, 2000], ["ta'sy", 2000, 3000]]);
  assert.equal(m.lines[0].bg[0].text, '(ooh)'); assert.equal(m.lines[0].bg[0].start, 2200);
  assert.equal(m.lines[0].opposite, undefined); assert.equal(m.lines[1].opposite, true);
  assert.equal(m.lines[1].start, 64500); assert.equal(m.lines[1].text, 'Rock & roll');
  assert.equal(C.ttmlDuration(x), 180500);
  const line = C.parseTtml('<tt><body><p begin="5" end="9">Only line timing here</p></body></tt>');
  assert.equal(line.kind, 'line'); assert.equal(line.estimated, true); assert.ok(line.lines[0].words.length === 4);
  assert.equal(C.parseTtml('').kind, 'none'); assert.ok(isNaN(C.ttmlTime('abc')));
});

test('parseLrc: SimpMusic richSync (enhanced LRC with leading word tag) is word timed', () => {
  const C = require('../../app/src/main/assets/web/lyrics/lyrics-core.js');
  const m = C.parseLrc('[offset:-0.0000058]\n[00:01.24] <00:01.24> Is <00:01.60> this <00:02.00>\n[00:03.00] <00:03.00> Next');
  assert.equal(m.kind, 'word'); assert.equal(m.lines[0].words[0].start, 1240); assert.equal(m.lines[0].words[1].end, 2000);
});

test('alignToReference: constant shift, per-line shift for edited versions, rejection when nothing matches', () => {
  const C = require('../../app/src/main/assets/web/lyrics/lyrics-core.js');
  const texts = ['one little line', 'two little lines', 'three blind mice', 'four green bottles', 'five gold rings', 'six geese laying'];
  const album = { kind: 'word', estimated: false, lines: texts.map((t, i) => {
    const s0 = 1000 + i * 3000;
    return { start: s0, end: s0 + 2500, text: t, words: t.split(' ').map((w, k) => ({ text: w + ' ', start: s0 + k * 600, end: s0 + k * 600 + 500 })) };
  }) };
  const lrc = shifts => C.parseLrc(texts.map((t, i) => { const ms = 1000 + i * 3000 + shifts[i]; return '[' + String(Math.floor(ms / 60000)).padStart(2, '0') + ':' + (ms % 60000 / 1000).toFixed(2).padStart(5, '0') + ']' + t; }).join('\n'));
  const a = C.alignToReference(album, lrc([5000, 5000, 5100, 4950, 5000, 5000]));
  assert.ok(a); assert.equal(a.piecewise, false); assert.equal(a.offsetMs, 5000);
  assert.equal(a.model.lines[0].words[1].start, 1000 + 600 + 5000);          // word rhythm kept
  // video with a 4 s break inserted after line 3: per-line shift
  const b = C.alignToReference(album, lrc([5000, 5000, 5000, 9000, 9000, 9000]));
  assert.ok(b); assert.equal(b.piecewise, true); assert.equal(b.model.lines[0].start, 6000); assert.equal(b.model.lines[4].start, 1000 + 4 * 3000 + 9000);
  assert.equal(b.model.aligned, 'per-line');
  assert.equal(C.alignToReference(album, C.parseLrc('[00:01.00]other words here\n[00:02.00]nothing alike at all\n[00:03.00]really not')), null);
});
