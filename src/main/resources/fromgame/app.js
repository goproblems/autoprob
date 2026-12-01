// problems from games: a game at a move, what katago makes of it, the problem cut from it,
// and the tree made for the problem (GameProblemServer)
const S = {games: [], st: null, overlay: 'swing', path: [], logAt: 0, polling: false, showFrame: false, showMoves: true};
const COLS = 'ABCDEFGHJKLMNOPQRST';
const $ = id => document.getElementById(id);
const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;'}[c]));
const gtp = (x, y) => COLS[x] + (19 - y);
const pt = m => ({x: COLS.indexOf(m[0]), y: 19 - parseInt(m.slice(1), 10)});
const pct = p => p > 0 && p < 0.005 ? '<1%' : Math.round(p * 100) + '%';

async function api(path, post) {
  const r = await fetch(path, post ? {method: 'POST'} : undefined);
  const j = await r.json();
  if (!r.ok) throw new Error(j.error || r.status);
  return j;
}

// ---- boards ----

// the board after a move on rows of X, O and .: null when the point is taken or the move
// would leave its own stones without a liberty
function play(rows, x, y, color) {
  const n = rows.length, b = rows.map(r => [...r]);
  if (b[y][x] !== '.') return null;
  const me = color === 'B' ? 'X' : 'O', them = me === 'X' ? 'O' : 'X';
  const around = (px, py) => [[px + 1, py], [px - 1, py], [px, py + 1], [px, py - 1]]
    .filter(([ax, ay]) => ax >= 0 && ay >= 0 && ax < n && ay < n);
  const group = (gx, gy) => {
    const c = b[gy][gx], seen = new Set([gx + ',' + gy]), stones = [[gx, gy]], libs = new Set();
    for (let k = 0; k < stones.length; k++) {
      for (const [ax, ay] of around(...stones[k])) {
        if (b[ay][ax] === '.') libs.add(ax + ',' + ay);
        else if (b[ay][ax] === c && !seen.has(ax + ',' + ay)) {
          seen.add(ax + ',' + ay);
          stones.push([ax, ay]);
        }
      }
    }
    return {stones, libs: libs.size};
  };
  b[y][x] = me;
  for (const [ax, ay] of around(x, y)) {
    if (b[ay][ax] !== them) continue;
    const g = group(ax, ay);
    if (g.libs === 0) for (const [sx, sy] of g.stones) b[sy][sx] = '.';
  }
  if (group(x, y).libs === 0) return null;
  return b.map(r => r.join(''));
}

// a board as svg. o.rows: 19 strings of X, O and .; o.view: the part shown; o.heat(x, y): a
// fill for the point or null; o.ghost: rows of stones drawn faintly where rows has none;
// o.region: rows of 0 and 1, outlined; o.marks: {x, y, kind, label}; o.next: the moves to
// click {x, y, cls, i, title}; o.hit: every point takes a click
function goban(o) {
  const c = 30, pad = 28;
  const v = o.view || {x0: 0, y0: 0, x1: 18, y1: 18};
  const W = (v.x1 - v.x0) * c + pad * 2, H = (v.y1 - v.y0) * c + pad * 2;
  const X = x => pad + (x - v.x0) * c, Y = y => pad + (y - v.y0) * c;
  const inView = (x, y) => x >= v.x0 && x <= v.x1 && y >= v.y0 && y <= v.y1;
  let s = `<svg viewBox="0 0 ${W} ${H}" class="goban"><rect width="${W}" height="${H}" class="wood"/>`;
  if (o.heat) {
    for (let y = v.y0; y <= v.y1; y++) for (let x = v.x0; x <= v.x1; x++) {
      const f = o.heat(x, y);
      if (f) s += `<rect x="${X(x) - c / 2}" y="${Y(y) - c / 2}" width="${c}" height="${c}" fill="${f}"/>`;
    }
  }
  // lines run off the picture where the board goes on
  const top = v.y0 > 0 ? 0 : Y(0), bottom = v.y1 < 18 ? H : Y(18), left = v.x0 > 0 ? 0 : X(0), right = v.x1 < 18 ? W : X(18);
  for (let x = v.x0; x <= v.x1; x++) {
    s += `<line x1="${X(x)}" y1="${top}" x2="${X(x)}" y2="${bottom}"/>`;
    s += `<text x="${X(x)}" y="${v.y0 > 0 ? 10 : pad - 12}" class="coord">${COLS[x]}</text>`;
  }
  for (let y = v.y0; y <= v.y1; y++) {
    s += `<line x1="${left}" y1="${Y(y)}" x2="${right}" y2="${Y(y)}"/>`;
    s += `<text x="${v.x0 > 0 ? 8 : pad - 14}" y="${Y(y) + 4}" class="coord">${19 - y}</text>`;
  }
  for (const sx of [3, 9, 15]) for (const sy of [3, 9, 15]) {
    if (inView(sx, sy)) s += `<circle cx="${X(sx)}" cy="${Y(sy)}" r="3" class="star"/>`;
  }
  if (o.region) {
    const inR = (x, y) => x >= 0 && y >= 0 && x < 19 && y < 19 && o.region[y][x] === '1';
    let d = '';
    for (let y = v.y0; y <= v.y1; y++) for (let x = v.x0; x <= v.x1; x++) {
      if (!inR(x, y)) continue;
      const l = X(x) - c / 2, t = Y(y) - c / 2, r = l + c, b = t + c;
      if (!inR(x, y - 1) && y > 0) d += `M${l} ${t}H${r}`;
      if (!inR(x, y + 1) && y < 18) d += `M${l} ${b}H${r}`;
      if (!inR(x - 1, y) && x > 0) d += `M${l} ${t}V${b}`;
      if (!inR(x + 1, y) && x < 18) d += `M${r} ${t}V${b}`;
    }
    if (d) s += `<path d="${d}" class="region"/>`;
  }
  for (let y = v.y0; y <= v.y1; y++) for (let x = v.x0; x <= v.x1; x++) {
    const st = o.rows[y][x], g = o.ghost ? o.ghost[y][x] : '.';
    if (st !== '.') s += `<circle cx="${X(x)}" cy="${Y(y)}" r="${c * 0.47}" class="${st === 'X' ? 'black' : 'white'}"/>`;
    else if (g !== '.') s += `<circle cx="${X(x)}" cy="${Y(y)}" r="${c * 0.47}" class="${g === 'X' ? 'black' : 'white'} ghost"/>`;
  }
  for (const m of o.marks || []) {
    if (!inView(m.x, m.y)) continue;
    const st = o.rows[m.y][m.x], on = st === 'X' ? 'on-black' : '';
    const cx = X(m.x), cy = Y(m.y);
    if (m.kind === 'stake') {
      const r = c * 0.26;
      s += `<path d="M${cx} ${cy - r}L${cx + r} ${cy + r * 0.8}H${cx - r}Z" class="mark stake"/>`;
    } else if (m.kind === 'added') {
      s += `<circle cx="${cx}" cy="${cy}" r="4" class="added"/>`;
    } else if (m.kind === 'wall') {
      s += `<rect x="${cx - c * 0.17}" y="${cy - c * 0.17}" width="${c * 0.34}" height="${c * 0.34}" class="mark wall ${on}"/>`;
    } else if (m.kind === 'played') {
      s += `<rect x="${cx - c * 0.3}" y="${cy - c * 0.3}" width="${c * 0.6}" height="${c * 0.6}" class="mark played"/>`;
    } else if (m.kind) {
      s += `<circle cx="${cx}" cy="${cy}" r="${c * 0.3}" class="mark ${m.kind} ${on}"/>`;
    }
    if (m.label) s += `<text x="${cx}" y="${cy + 4}" class="label ${on}">${esc(m.label)}</text>`;
  }
  if (o.hit) {
    for (let y = v.y0; y <= v.y1; y++) for (let x = v.x0; x <= v.x1; x++) {
      s += `<rect x="${X(x) - c / 2}" y="${Y(y) - c / 2}" width="${c}" height="${c}" class="hit" data-x="${x}" data-y="${y}"/>`;
    }
  }
  for (const m of o.next || []) {
    if (!inView(m.x, m.y)) continue;
    s += `<g class="next ${m.cls}" data-i="${m.i}"><title>${esc(m.title)}</title>
      <circle cx="${X(m.x)}" cy="${Y(m.y)}" r="${c * 0.36}" class="dot"/>
      <circle cx="${X(m.x)}" cy="${Y(m.y)}" r="${c * 0.5}" fill="transparent"/></g>`;
  }
  return s + '</svg>';
}

// ---- the game gone through ----

// every position of the game as a bar: how many stones change hands there with who moves
// first, red where the game's move let them go, green where it kept them. a click goes there
function renderScan() {
  const g = S.st && S.st.game, el = $('scanStrip');
  if (!g || !g.scan) {
    el.innerHTML = '';
    return;
  }
  const n = g.scan.length, W = 1000, H = 46, w = W / n, top = Math.max(8, ...g.scan.map(t => Math.max(t.missed, t.open)));
  let s = `<svg viewBox="0 0 ${W} ${H}" preserveAspectRatio="none">`;
  for (const t of g.scan) {
    const size = Math.max(t.missed, t.open), h = Math.max(1, (size / top) * (H - 14));
    const cls = t.kind || 'quiet', x = t.turn * w;
    const what = t.kind === 'missed' ? `${t.missed} stones the game's ${t.played} let go` : t.kind === 'open' ? `${t.open} stones to take, and the game's ${t.played || 'move'} kept them` : 'quiet';
    s += `<g class="t" data-t="${t.turn}"><title>after move ${t.turn}, ${t.mover} to play: ${what}${t.best ? `; katago plays ${t.best}` : ''}</title>`
      + `<rect class="hit" x="${x}" y="0" width="${w}" height="${H}"/><rect class="${cls}" x="${x + w * 0.1}" y="${H - 12 - h}" width="${w * 0.8}" height="${h}"/></g>`;
  }
  s += `<rect class="now" x="${g.turn * w}" y="0.75" width="${w}" height="${H - 12}"/>`;
  for (let t = 0; t < n; t += 20) s += `<text class="cap" x="${t * w}" y="${H - 1}">${t}</text>`;
  el.innerHTML = s + '</svg>';
  for (const b of el.querySelectorAll('.t')) {
    b.onclick = () => { if (dropsTree('Another move')) openGame(g.file, +b.dataset.t); };
  }
}

// ---- the game ----

function renderGame() {
  const st = S.st, g = st && st.game;
  if (!g) {
    $('gameBoard').innerHTML = '<p class="empty">No game is open.</p>';
    return;
  }
  const a = st.assessment, e = st.extraction;
  $('gameInfo').textContent = `${g.black} (B) vs ${g.white} (W) · ${g.date || ''} · ${g.result || ''} · komi ${g.komi}`;
  $('turn').value = g.turn;
  $('turn').max = g.turns;
  $('turns').textContent = `of ${g.turns}`;
  const marks = [];
  if (g.last && g.last[1] !== 'pass') marks.push({...pt(g.last[1]), kind: 'last'});
  if (g.next && g.next[1] !== 'pass') marks.push({...pt(g.next[1]), kind: 'played'});
  if (a && a.moves.length && a.moves[0].move !== 'pass') marks.push({...pt(a.moves[0].move), kind: 'best'});
  let heat = null;
  if (a && S.overlay === 'swing') {
    // of the fight the problem is about, read with both sides kept to it, when there is one:
    // the whole board's shows only the biggest thing on it
    const sw = e && e.local && e.local.swing ? e.local.swing : a.swing;
    heat = (x, y) => {
      const v = sw[x + y * 19];
      if (Math.abs(v) < 0.12) return null;
      return v > 0 ? `rgba(20,140,60,${Math.min(0.85, v * 0.9)})` : `rgba(190,60,40,${Math.min(0.6, -v * 0.9)})`;
    };
  } else if (a && S.overlay === 'own') {
    heat = (x, y) => {
      const v = a.own[x + y * 19];
      if (Math.abs(v) < 0.15) return null;
      return v > 0 ? `rgba(0,0,0,${Math.min(0.5, v * 0.5)})` : `rgba(255,255,255,${Math.min(0.75, -v * 0.75)})`;
    };
  }
  $('gameBoard').innerHTML = goban({rows: g.rows, marks, heat, region: e && e.region});

  const who = g.mover === 'B' ? 'Black' : 'White';
  let v = `<b class="big">${who} to play</b> after move ${g.turn}${g.last ? ` (${g.last[0]} ${g.last[1]})` : ''}.`;
  if (!a) {
    v += ' <span class="soft">Not looked at yet.</span>';
  } else {
    v += ` Moving first is worth <b>${a.value.toFixed(1)}</b> points (lead ${a.best.toFixed(1)}, or ${a.pass.toFixed(1)} after a pass).`;
    if (g.next) v += ` The game went on ${g.next[1]}, which ${a.loss > 1 ? `gave up <b>${a.loss.toFixed(1)}</b> points` : 'gave up nothing'}.`;
    if (e) {
      v += e.stakes.length
        ? ` <b>${e.stakes.length} stones</b> change hands with who moves first: a problem to <b>${e.kills ? 'kill' : 'live'}</b>.`
        : ' No stone changes hands with who moves first.';
      if (e.local && e.stakes.length) {
        v += ` With both sides kept to this fight, ${who}'s move is <b>${e.local.best}</b>, worth ${(e.local.solved - e.local.pass).toFixed(1)} points.`;
      }
      for (const n of e.notes) v += `<div class="note">${esc(n)}</div>`;
    }
  }
  $('verdict').innerHTML = v;

  if (!a) {
    $('moves').innerHTML = '';
    return;
  }
  const ranks = Object.keys(a.human);
  let t = `<table><tr><th>katago's moves</th><th>visits</th><th>lead</th><th>policy</th>${ranks.map(r => `<th title="how often a ${r} plays it, on the whole board">${r}</th>`).join('')}</tr>`;
  for (const m of a.moves) {
    const game = g.next && g.next[1] === m.move;
    t += `<tr class="${game ? 'game' : ''}" title="${esc((m.pv || []).join(' '))}"><td>${m.move}</td><td>${m.visits}</td><td>${m.lead.toFixed(1)}</td><td>${pct(m.prior)}</td>`
      + ranks.map(r => {
        const p = m.human ? m.human[r] : 0;
        return `<td class="hp ${p >= 0.2 ? 'hot' : ''}">${pct(p)}</td>`;
      }).join('') + '</tr>';
  }
  t += '</table><p class="soft">What people play here, on the whole board: '
    + ranks.map(r => `<b>${r}</b> ${a.human[r].slice(0, 3).map(h => `${h.move} ${pct(h.p)}`).join(', ')}`).join(' · ') + '</p>';
  $('moves').innerHTML = t;
}

// ---- the problem ----

function nodeAt(path) {
  let n = S.st.built.tree;
  for (const i of path) n = n.kids[i];
  return n;
}

// the problem as it is drawn: its own stones, and the walls around them
function drawnRows(e) {
  return e.rows.map((r, y) => [...r].map((c, x) => c !== '.' ? c : e.walls[y][x]).join(''));
}

// the part of the board the problem's picture shows: its area and its stones, a line more
// all round, out to an edge that is near
function problemView(e) {
  let x0 = 19, y0 = 19, x1 = -1, y1 = -1;
  for (let y = 0; y < 19; y++) for (let x = 0; x < 19; x++) {
    if (e.region[y][x] === '1' || e.rows[y][x] !== '.') {
      x0 = Math.min(x0, x); y0 = Math.min(y0, y); x1 = Math.max(x1, x); y1 = Math.max(y1, y);
    }
  }
  if (x1 < 0) return {x0: 0, y0: 0, x1: 18, y1: 18};
  x0 = x0 <= 2 ? 0 : x0 - 1; y0 = y0 <= 2 ? 0 : y0 - 1;
  x1 = x1 >= 16 ? 18 : x1 + 1; y1 = y1 >= 16 ? 18 : y1 + 1;
  return {x0, y0, x1, y1};
}

function renderProblem() {
  const st = S.st, e = st && st.extraction, b = st && st.built;
  const busy = st && st.job.running;
  $('solve').disabled = !e || !e.stakes.length || busy;
  $('stop').disabled = !(busy && st.job.kind === 'making the tree');
  for (const id of ['marginLess', 'marginMore', 'reset']) $(id).disabled = !e || busy;
  $('recheck').disabled = !e || !e.enclosed || !e.stakes.length || busy;
  $('showFrameLabel').style.display = e && e.enclosed ? 'none' : '';
  renderCheck();
  if (!e) {
    $('problemBoard').innerHTML = '<p class="empty">Look at a position to cut a problem from it.</p>';
    $('problemInfo').textContent = '';
    $('margin').textContent = '';
    $('nav').innerHTML = '';
    $('nodeFacts').innerHTML = '';
    return;
  }
  $('margin').textContent = e.margin;
  $('problemInfo').textContent = `${e.solver === 'B' ? 'Black' : 'White'} to ${e.kills ? 'kill' : 'live'} · ${e.stones} stones`
    + (e.wallStones ? ` and ${e.wallStones} of wall` : '') + (e.added.length ? ` · ${e.added.length} of them not the game's` : '')
    + (e.open ? ' · not enclosed' : '');
  $('cutNotes').innerHTML = e.frameNotes.map(n => `<div class="note">${esc(n)}</div>`).join('');
  const whole = S.showFrame && !b;
  const view = whole ? {x0: 0, y0: 0, x1: 18, y1: 18} : problemView(e);
  let rows = drawnRows(e), marks = [], next = [], illegal = null;
  // the walls are told from the problem's own stones by a small square
  for (let y = 0; y < 19; y++) for (let x = 0; x < 19; x++) {
    if (e.walls[y][x] !== '.') marks.push({x, y, kind: 'wall'});
  }
  if (b && b.tree) {
    // the position at the node the tree is at, its moves numbered
    let n = b.tree, k = 0;
    for (const i of S.path) {
      n = n.kids[i];
      const p = pt(n.move.slice(2));
      const after = play(rows, p.x, p.y, n.move[0]);
      if (!after) {
        illegal = n.move;
        break;
      }
      rows = after;
      marks = marks.filter(m => !(m.x === p.x && m.y === p.y));
      marks.push({...p, label: String(++k)});
    }
    marks = marks.filter(m => rows[m.y][m.x] !== '.');
    if (!illegal) {
      n.kids.forEach((kid, i) => {
        const p = pt(kid.move.slice(2));
        next.push({...p, i, cls: kid.good ? 'good' : kid.by === 'solver' ? 'bad' : 'reply', title: kid.move + (kid.facts.length ? ': ' + kid.facts.join('; ') : '')});
      });
    }
  }
  if (!S.path.length) {
    for (const s of (b ? b.stakes : e.stakes)) marks.push({...pt(s), kind: 'stake'});
    for (const s of e.added) marks.push({...pt(s), kind: 'added'});
    for (const s of e.said) marks.push({...pt(s), kind: 'added'});
    // the first moves the check tried, by how they come out on the problem's own board
    if (!b && S.showMoves && e.check) {
      for (const m of e.check.moves) {
        if (m.own === '-') continue;
        marks.push({...pt(m.move), kind: m.own});
      }
    }
  }
  const ghost = b ? null : whole ? e.frame : st.game ? st.game.rows : null;
  $('problemBoard').innerHTML = goban({rows, view, marks, next, ghost, hit: !b && !busy});
  renderNav(illegal);
}

function renderNav(illegal) {
  const b = S.st.built;
  if (!b || !b.tree) {
    $('nav').innerHTML = '<span class="soft">Click a stone to take it out, a faint stone of the game to put it in, an empty point to add one. '
      + (S.st.extraction.enclosed
        ? 'A stone with a green dot is one the game does not have; a triangle marks a stone at stake. After a change, check the cut again.</span>'
        : 'The stones with a square are the walls, taken from who owned those points in the game: a click changes a wall stone\'s color, and a click beyond the walls widens the area to there.</span>');
    $('nodeFacts').innerHTML = '';
    return;
  }
  let h = `<span class="crumb ${S.path.length ? '' : 'on'}" data-d="0">start</span>`;
  let n = b.tree;
  S.path.forEach((i, d) => {
    n = n.kids[i];
    h += `<span class="crumb ${d === S.path.length - 1 ? 'on' : ''}" data-d="${d + 1}">${d + 1}. ${esc(n.move)}</span>`;
  });
  $('nav').innerHTML = h;
  for (const c of $('nav').querySelectorAll('.crumb')) {
    c.onclick = () => { S.path = S.path.slice(0, +c.dataset.d); renderProblem(); renderTree(); };
  }
  let f = '';
  if (illegal) f += `<div class="result wrong">${esc(illegal)} cannot be played on the problem's own board.</div>`;
  if (S.path.length) {
    if (n.right) f += '<div class="result right">RIGHT: a correct line ends here.</div>';
    else if (!n.kids.length) f += `<div class="result wrong">${n.good ? '' : 'Wrong: '}the line ends here.</div>`;
    else if (!n.good) f += '<div class="result wrong">On a wrong line.</div>';
    if (n.facts.length) f += '<ul>' + n.facts.map(x => `<li>${esc(x)}</li>`).join('') + '</ul>';
  } else {
    f += `<div>${n.kids.filter(k => k.good).length} first move(s) work, ${n.kids.filter(k => !k.good).length} wrong ones are answered. Click a marked point to play it.</div>`;
  }
  $('nodeFacts').innerHTML = f;
}

// how the cut reads on its own, held against the game's board
function renderCheck() {
  const st = S.st, e = st && st.extraction, el = $('cutCheck');
  if (!e || !e.enclosed || !e.stakes.length) {
    el.innerHTML = '';
    return;
  }
  const c = e.check;
  if (!c) {
    el.innerHTML = st.job.running && (st.job.kind === 'checking the cut' || st.job.kind === 'looking at the position')
      ? '<span class="soft">Reading the cut on its own...</span>'
      : '<span class="soft">Not checked as it is now: "Check the cut" reads it on its own.</span>';
    return;
  }
  let h = `<div class="said ${c.verdict}">${esc(c.said[0].toUpperCase() + c.said.slice(1))}.</div>`;
  // whether the site has the problem already: asked after the check, before any tree
  const site = c.site, link = w => `<a href="${w.url}" target="_blank" rel="noopener">problem ${w.id}</a>`;
  if (site) {
    for (const w of site.twins) {
      h += `<div class="said different">On the site already: ${link(w)}${w.rank ? ' (' + rankName(w.rank) + ')' : ''}${w.sandbox ? ', in the sandbox' : ''}.</div>`
        + `<div class="soft">${esc(w.why[0].toUpperCase() + w.why.slice(1))}.</div>`;
    }
    if (!site.twins.length && site.asked) {
      h += `<div class="soft">Not on the site, as far as its ${site.looked} closest problems show`
        + (site.close.length ? '. The nearest: ' + site.close.map(w => `${link(w)} (${w.common} of its ${w.stones} stones are here${w.read ? ', ' + w.working + ' of ' + w.read + ' of its lines work here' : ''})`).join(', ') : '')
        + '.</div>';
    }
    for (const n of site.notes) h += `<div class="note">${esc(n)}</div>`;
  } else if (st.job.running && (st.job.kind === 'checking the cut' || st.job.kind === 'looking at the position') && (c.verdict === 'same' || c.verdict === 'simpler') && c.working.length) {
    h += '<div class="soft">Asking the site whether it has this problem...</div>';
  }
  // the first moves read with the opponent winning every ko: asked last, it takes minutes
  if (c.levels) {
    for (const l of c.levels) {
      if (l.level === 'CLEAN') h += `<div class="soft">${l.move} works with the opponent winning every ko.</div>`;
      else {
        h += `<div class="said different">${l.move} is ${l.level === 'KO' ? 'only a ko' : l.level === 'SEKI' ? 'only a seki' : 'no answer'} with the opponent winning every ko${l.answer ? ': the answer is ' + l.answer : ''}.</div>`
          + (l.line ? `<div class="soft">${esc(l.line)}</div>` : '');
      }
    }
  } else if (site && !site.twins.length && st.job.running && (st.job.kind === 'checking the cut' || st.job.kind === 'looking at the position')) {
    h += '<div class="soft">Reading the first moves with the opponent winning every ko...</div>';
  }
  h += `<div class="soft">Best move on the game's board ${c.bestGame}, on its own ${c.bestOwn}. ${c.working.length === 1 ? 'One first move works on its own.' : c.working.length + ' first moves work on its own.'}</div>`;
  h += '<table><tr><th>first move</th><th>on the game\'s board</th><th>on its own</th><th></th></tr>'
    + c.moves.map(m => `<tr class="${m.agrees ? '' : 'differs'}" title="${esc((m.gameLine ? 'game: ' + m.gameLine : '') + (m.ownLine ? ' | own: ' + m.ownLine : ''))}">`
      + `<td>${m.move}</td><td class="${m.game}">${m.game}</td><td class="${m.own}">${m.own === '-' ? 'a stone is there' : m.own}</td><td class="soft">${esc(m.what || '')}</td></tr>`).join('')
    + '</table>';
  for (const n of c.notes) h += `<div class="note">${esc(n)}</div>`;
  el.innerHTML = h;
}

// ---- the tree ----

// 9k as "9 kyu", 2d as "2 dan"
function rankName(r) {
  return r.slice(0, -1) + (r.endsWith('k') ? ' kyu' : ' dan');
}

function renderTree() {
  const st = S.st, b = st && st.built;
  if (!b) {
    $('treeInfo').textContent = '';
    $('summary').innerHTML = st && st.job.running && st.job.kind === 'making the tree'
      ? `<p class="empty">Making the tree: ${st.job.seconds} s so far. The log below shows what it is reading.</p>`
      : '<p class="empty">No tree yet.</p>';
    $('tree').innerHTML = '';
    // the stones alone, until there is a tree
    const e = st && st.extraction;
    $('sgf').value = e && e.stakes.length ? e.sgf : '';
    $('saved').textContent = '';
    $('save').disabled = !(e && e.stakes.length);
    return;
  }
  $('save').disabled = !b.sgf;
  const where = f => f === 'game' ? "on the game's board" : f === 'fortress' ? "behind the validator's fortress" : 'on its own';
  $('treeInfo').textContent = `read ${where(b.frame)} · ${b.depth} · ${b.seconds} s${b.stopped ? ' · stopped' : ''}`;
  let h = '';
  if (b.tree) h += `<div><b>${b.rightLines}</b> correct line${b.rightLines === 1 ? '' : 's'}, <b>${b.tree.kids.filter(k => !k.good).length}</b> wrong first moves answered. Stones at stake: ${b.stakes.join(' ')}.</div>`;
  // whether a valid answer can be missing: every legal point is tried at every solver's turn
  if (b.tried) {
    const t = b.tried;
    h += '<div style="margin-top:6px">' + (b.complete
      ? `<span class="ok">Every legal point was tried at each of the ${t.turns} solver's turns</span> (${t.reads} moves read): what works is in the tree.`
      : `<span class="differs">The tree is not complete</span>: ${t.untried} of ${t.turns} solver's turns did not have every point tried, and ${b.open.length + b.doubts.length} move${b.open.length + b.doubts.length === 1 ? ' is' : 's are'} left open (see the notes).`)
      + '</div>';
  }
  if (b.diff) {
    const d = b.diff;
    h += `<div style="margin-top:6px">Difficulty: about <b>${rankName(d.rank)}</b> on the site (DIFF[${d.rank}] in the sgf), likely between ${rankName(d.low)} and ${rankName(d.high)}.</div>`;
    h += `<div class="soft">From how often the human net's players would play the whole tree right on the problem's own board: `
      + d.byRank.map(r => `${r.rank} ${pct(r.solves)}`).join(', ') + `. ${d.moves} of the solver's moves down the longest line.</div>`;
    // where that chance goes: at each position the solver chooses at, how much of what a
    // rank plays is a move the tree has as right
    const cols = [1, 5, 8, 10].filter(i => i < d.byRank.length);
    h += '<details class="where"><summary>Where the chance goes, position by position</summary><table><tr><th>after</th>'
      + cols.map(i => `<th>${d.byRank[i].rank}</th>`).join('') + '<th>played most (* right)</th></tr>'
      + d.where.map(w => `<tr><td>${w.after || 'the start'}</td>` + cols.map(i => `<td class="${w.right[i] < 0.2 ? 'differs' : ''}">${pct(w.right[i])}</td>`).join('')
        + `<td>${esc(w.most)}</td></tr>`).join('') + '</table></details>';
  }
  if (b.difficulty.length) {
    h += '<div class="soft" style="margin-top:6px">How often a player of each rank plays a first move that works, of the moves they play in the problem (pale: almost none of what they play is in the problem at all):</div>';
    h += '<div class="bars">' + b.difficulty.map(d =>
      `<div class="bar ${d.local < 0.02 ? 'thin' : ''}" style="height:${Math.max(2, d.finds * 100)}%" title="${d.rank}: ${pct(d.finds)} of their moves in the problem; ${pct(d.local)} of all their moves are in the problem"></div>`).join('') + '</div>';
    h += '<div class="ranks">' + b.difficulty.map(d => `<span>${d.rank}<br>${pct(d.finds)}</span>`).join('') + '</div>';
  }
  if (b.check.length) {
    const other = where(b.checkFrame);
    const bad = b.check.filter(c => !c.agrees);
    h += `<div style="margin-top:8px">Read ${other} too: ` + (bad.length
      ? `<span class="differs">${bad.length} first move${bad.length === 1 ? '' : 's'} come out differently</span>`
      : '<span class="ok">every first move comes out the same</span>') + '.</div>';
    h += '<table><tr><th>first move</th><th>the tree</th><th>' + other + '</th></tr>'
      + b.check.map(c => `<tr><td>${c.move}</td><td>${c.tree}</td><td class="${c.agrees ? '' : 'differs'}">${c.other === 'success' ? 'works' : c.other}</td></tr>`).join('') + '</table>';
  }
  for (const n of b.notes) h += `<div class="note">${esc(n)}</div>`;
  $('summary').innerHTML = h;

  const walk = (n, path, depth) => {
    let s = '<ul>';
    n.kids.forEach((k, i) => {
      const p = [...path, i], on = p.length === S.path.length && p.every((v, j) => v === S.path[j]);
      const cls = k.good ? 'good' : k.by === 'solver' ? 'bad' : 'reply';
      const tags = [];
      if (k.right) tags.push('RIGHT');
      if (k.facts.some(f => f.includes('played in the game'))) tags.push('the game');
      s += `<li><span class="n ${cls} ${on ? 'on' : ''}" data-p="${p.join(',')}">${depth + 1}. ${esc(k.move)}</span>`
        + tags.map(t => `<span class="tag">${t}</span>`).join('') + (k.kids.length ? walk(k, p, depth + 1) : '') + '</li>';
    });
    return s + '</ul>';
  };
  $('tree').innerHTML = b.tree ? walk(b.tree, [], 0) : '';
  for (const el of $('tree').querySelectorAll('.n')) {
    el.onclick = () => { S.path = el.dataset.p.split(',').map(Number); renderProblem(); renderTree(); };
  }
  $('sgf').value = b.sgf || '';
  $('saved').textContent = b.saved ? 'saved as ' + b.saved : '';
}

// ---- the page ----

function renderStatus() {
  const j = S.st ? S.st.job : null, el = $('status');
  el.className = '';
  if (!j) el.textContent = '';
  else if (j.running) {
    el.className = 'busy';
    el.textContent = `${j.kind}: ${j.seconds} s`;
  } else if (j.error) {
    el.className = 'error';
    el.textContent = `${j.kind} failed: ${j.error}`;
  } else el.textContent = '';
  const busy = j && j.running;
  for (const id of ['assess', 'scan', 'prev', 'next', 'prev10', 'next10', 'turn', 'games']) $(id).disabled = !!busy || !S.st || !S.st.game;
  $('games').disabled = !!busy;
}

function addLog(j) {
  if (!j || !j.log.length) return;
  const el = $('log'), atEnd = el.scrollTop + el.clientHeight >= el.scrollHeight - 8;
  el.textContent += j.log.join('\n') + '\n';
  if (el.textContent.length > 200000) el.textContent = el.textContent.slice(-150000);
  if (atEnd) el.scrollTop = el.scrollHeight;
  S.logAt = j.logAt;
}

function render() {
  renderStatus();
  renderScan();
  renderGame();
  renderProblem();
  renderTree();
}

function take(st) {
  const hadTree = S.st && S.st.built;
  S.st = st;
  if (!st.built || !hadTree) S.path = [];
  addLog(st.job);
  render();
  if (st.job.running && !S.polling) poll();
}

async function poll() {
  S.polling = true;
  try {
    while (true) {
      await new Promise(r => setTimeout(r, 1000));
      const st = await api('/api/state?log=' + S.logAt);
      const done = !st.job.running;
      take(st);
      if (done) break;
    }
  } catch (e) {
    $('status').className = 'error';
    $('status').textContent = 'lost the server: ' + e.message;
  } finally {
    S.polling = false;
  }
}

async function act(path) {
  try {
    take(await api(path + (path.includes('?') ? '&' : '?') + 'log=' + S.logAt, true));
  } catch (e) {
    $('status').className = 'error';
    $('status').textContent = e.message;
  }
}

function openGame(file, turn) {
  S.path = [];
  return act(`/api/open?file=${encodeURIComponent(file)}` + (turn == null ? '' : `&turn=${turn}`));
}

// a tree is the work of minutes: nothing that drops it goes ahead unasked
function dropsTree(what) {
  return !(S.st && S.st.built) || confirm(`${what} drops the tree that was made. Go on?`);
}

async function start() {
  const d = await api('/api/games');
  S.games = d.games;
  $('games').innerHTML = d.games.map(g =>
    `<option value="${esc(g.file)}">${esc(g.file)}${g.moves ? ` (${g.moves} moves${g.turn != null ? ', marked at ' + g.turn : ''})` : ''}</option>`).join('');
  const st = await api('/api/state?log=0');
  if (st.game) {
    $('games').value = st.game.file;
    take(st);
  } else if (d.games.length) {
    const marked = d.games.find(g => g.turn != null) || d.games[0];
    $('games').value = marked.file;
    await openGame(marked.file);
  } else {
    render();
  }
}

$('games').onchange = () => { if (dropsTree('Another game')) openGame($('games').value); else $('games').value = S.st.game.file; };
const step = d => { if (S.st && S.st.game && dropsTree('Another move')) openGame(S.st.game.file, Math.max(0, Math.min(S.st.game.turns, S.st.game.turn + d))); };
$('prev').onclick = () => step(-1);
$('next').onclick = () => step(1);
$('prev10').onclick = () => step(-10);
$('next10').onclick = () => step(10);
$('turn').onchange = () => { if (S.st && S.st.game) step(+$('turn').value - S.st.game.turn); };
$('assess').onclick = () => { if (dropsTree('Looking again')) act('/api/assess'); };
$('scan').onclick = () => act('/api/scan');
$('marginLess').onclick = () => { if (dropsTree('Another cut')) act('/api/extract?margin=' + Math.max(0, S.st.extraction.margin - 1)); };
$('marginMore').onclick = () => { if (dropsTree('Another cut')) act('/api/extract?margin=' + (S.st.extraction.margin + 1)); };
$('reset').onclick = () => { if (dropsTree('Another cut')) act('/api/extract'); };
$('solve').onclick = () => {
  if (!dropsTree('Making it again')) return;
  S.path = [];
  act(`/api/solve?frame=${$('frame').value}&depth=${$('depth').value}&wrong=${$('wrong').checked}&check=${$('check').checked}`);
};
$('stop').onclick = () => act('/api/stop');
$('save').onclick = () => act('/api/save');
for (const r of document.querySelectorAll('input[name=overlay]')) r.onchange = () => { S.overlay = r.value; renderGame(); };
$('showFrame').onchange = () => { S.showFrame = $('showFrame').checked; renderProblem(); };
$('showMoves').onchange = () => { S.showMoves = $('showMoves').checked; renderProblem(); };
$('recheck').onclick = () => act('/api/check');

$('problemBoard').onclick = ev => {
  const nx = ev.target.closest('.next');
  if (nx) {
    S.path = [...S.path, +nx.dataset.i];
    // the opponent's answer comes at once when there is only one, as on the site
    const n = nodeAt(S.path);
    if (n.by === 'solver' && n.kids.length === 1) S.path.push(0);
    renderProblem();
    renderTree();
    return;
  }
  const hit = ev.target.closest('.hit');
  if (hit) {
    const color = document.querySelector('input[name=add]:checked').value;
    act(`/api/toggle?x=${hit.dataset.x}&y=${hit.dataset.y}&color=${color}`);
  }
};

document.addEventListener('keydown', ev => {
  if (ev.target.tagName === 'INPUT' || ev.target.tagName === 'TEXTAREA' || ev.target.tagName === 'SELECT') return;
  if (!S.st || !S.st.built || !S.st.built.tree) return;
  if (ev.key === 'ArrowLeft' && S.path.length) S.path = S.path.slice(0, -1);
  else if (ev.key === 'ArrowRight' && nodeAt(S.path).kids.length) S.path = [...S.path, 0];
  else if ((ev.key === 'ArrowDown' || ev.key === 'ArrowUp') && S.path.length) {
    const parent = nodeAt(S.path.slice(0, -1)), i = S.path[S.path.length - 1] + (ev.key === 'ArrowDown' ? 1 : -1);
    if (i < 0 || i >= parent.kids.length) return;
    S.path = [...S.path.slice(0, -1), i];
  } else return;
  ev.preventDefault();
  renderProblem();
  renderTree();
});

start().catch(e => {
  $('status').className = 'error';
  $('status').textContent = e.message;
});
