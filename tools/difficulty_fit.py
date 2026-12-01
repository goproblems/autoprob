#!/usr/bin/env python3
"""The fit behind the DIFF tag of problems made from games (Difficulty.java, docs/from-games.md
section 9): the site's level of a problem against what the human net's players do in it.

Three steps, the middle one the tool's own:

  python tools/difficulty_fit.py fetch <list.csv> [count] [folder]
      reads problems from the site (public pages, no key, three at a time) into
      <folder>/sgf/gp-<id>.sgf, <folder>/problems.jsonl (id and the site's rank, as the crawl
      keeps them) and <folder>/site.jsonl (elo, tries, genre). list.csv has the columns id
      and elo; ids are taken one of each level in turn, so that however far it gets the
      levels are evenly covered. Use problems that have been tried often: the list the fit
      in place was made from is p_sol.csv, problems up to id 22976.

  bash gotool.sh cmd=game-diff-sample
      asks the human net what players of each rank play at every position of each tree,
      into <folder>/sample.jsonl (diff.dir and diff.out say where; folder is "difficulty").

  python tools/difficulty_fit.py fit [folder] [least tries]
      the fit, cross-validated, with how far off it is and where. The three numbers it
      prints go into fromgame.diff_base, fromgame.diff_per_odds and
      fromgame.diff_per_log_moves, the error into fromgame.diff_error.

No libraries beyond Python's own.
"""
import csv
import json
import math
import os
import random
import sys
import threading
import time
import urllib.request

LADDER = ['20k', '15k', '12k', '10k', '8k', '6k', '4k', '2k', '1d', '3d', '5d', '7d', '9d']
NEAR = 2        # lines from a stone a solver is taken to look (fromgame.diff_near)
FLOOR = 0.002   # the least chance of solving that is told from less (fromgame.diff_floor)


# ---- the site's scale (its elo.ts and EloLevelInterface.php): level 0 is 30 kyu, 30 is 1 dan

def cutoffs():
    c = [0.0]
    for level in range(1, 39):
        c.append(float(700 - 3 * 70 + 28 * 3 + level * 70 if level < 3 else 700 + level * 28))
    c[35], c[36], c[37], c[38] = 1730.0, 1800.0, 1930.0, 2007.0
    return c


CUT = cutoffs()


def elo_level(elo):
    """An elo as a level with a fraction: 21.5 is halfway through 9 kyu."""
    if elo >= CUT[38]:
        return 38 + min(0.99, (elo - CUT[38]) / 77.0)
    for level in range(37, -1, -1):
        if elo >= CUT[level]:
            return level + (elo - CUT[level]) / (CUT[level + 1] - CUT[level])
    return 0.0


def level_name(level):
    level = max(0, min(38, int(math.floor(level))))
    return '%dk' % (30 - level) if level < 30 else '%dd' % (level - 29)


# ---- reading problems from the site

def fetch(listing, count, folder):
    os.makedirs(os.path.join(folder, 'sgf'), exist_ok=True)
    by = {}
    for r in csv.DictReader(open(listing, encoding='utf-8')):
        try:
            by.setdefault(int(elo_level(float(r['elo']))), []).append(int(r['id']))
        except (KeyError, ValueError):
            pass
    rnd = random.Random(20261126)
    for level in by:
        by[level].sort()
        rnd.shuffle(by[level])
    order = [by[level][n] for n in range(max(len(v) for v in by.values())) for level in sorted(by) if n < len(by[level])]
    site = os.path.join(folder, 'site.jsonl')
    done = set()
    if os.path.exists(site):
        for line in open(site, encoding='utf-8'):
            try:
                done.add(json.loads(line)['id'])
            except (ValueError, KeyError):
                pass
    todo = [i for i in order if i not in done][:max(0, count - len(done))]
    print('listed %d, read already %d, to read %d' % (len(order), len(done), len(todo)), flush=True)
    keep = ('id', 'elo', 'rank', 'attempts', 'suggestedElo', 'isStandard', 'genre', 'createdAt', 'avgSolveTimeSeconds', 'alive', 'sandbox')
    lock = threading.Lock()
    state = {'n': 0, 'errors': 0}
    meta = open(site, 'a', encoding='utf-8')
    probs = open(os.path.join(folder, 'problems.jsonl'), 'a', encoding='utf-8')

    def work(ids):
        for i in ids:
            if state['errors'] > 60:
                return
            try:
                req = urllib.request.Request('https://goproblems.com/api/v2/problems/%d' % i, headers={'User-Agent': 'problem-reader'})
                d = json.load(urllib.request.urlopen(req, timeout=30))
                sgf, rank = d.get('sgf') or '', d.get('rank') or {}
                with lock:
                    meta.write(json.dumps({k: d.get(k) for k in keep}) + '\n')
                    meta.flush()
                    if sgf and rank.get('value') is not None:
                        open(os.path.join(folder, 'sgf', 'gp-%d.sgf' % i), 'w', encoding='utf-8').write(sgf + '\n')
                        probs.write(json.dumps({'id': i, 'difficulty': '%s %s' % (rank['value'], rank['unit'])}) + '\n')
                        probs.flush()
                    state['n'] += 1
                    if state['n'] % 100 == 0:
                        print(state['n'], 'read', flush=True)
            except Exception as ex:
                with lock:
                    state['errors'] += 1
                    print('problem', i, str(ex)[:100], flush=True)
                time.sleep(2)
            time.sleep(0.25)

    threads = [threading.Thread(target=work, args=(todo[k::3],)) for k in range(3)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    print('read %d, %d could not be read' % (state['n'], state['errors']))


# ---- what a rank's policy does in a problem (the same as Difficulty.java)

_areas = {}


def area(node):
    """The empty points within NEAR lines of a stone."""
    got = _areas.get(node['board'])
    if got is None:
        b = node['board']
        stones = [(i % 19, i // 19) for i in range(361) if b[i] != '.']
        got = set()
        for i in range(361):
            if b[i] != '.':
                continue
            x, y = i % 19, i // 19
            for sx, sy in stones:
                if abs(sx - x) <= NEAR and abs(sy - y) <= NEAR:
                    got.add(i)
                    break
        _areas[node['board']] = got
    return got


def solves(prob, rank, i=0, known=None):
    """The chance that a player who plays every move as the rank's policy says solves the problem
    from position i: the moves kept to the area and the tree's own, the problem answering with
    any of its answers (the ones marked as its choice, if any are), solved at RIGHT."""
    if known is None:
        known = {}
    if i in known:
        return known[i]
    known[i] = 0.0
    node = prob['nodes'][i]
    pol = node['human'][rank]
    pts = area(node) | set(k['at'] for k in node['kids'])
    total = sum(p for a, p in pol.items() if int(a) in pts)
    out = 0.0
    for k in node['kids']:
        if not k['right'] or total <= 0:
            continue
        p = pol.get(str(k['at']), 0.0) / total
        if p <= 0:
            continue
        v = 1.0
        if not k['solved']:
            replies = k.get('replies') or []
            pick = [r for r in replies if r.get('choice')] or replies
            if pick:
                v = 0.0
                for r in pick:
                    if r['solved']:
                        v += 1.0
                    elif r['right']:
                        v += solves(prob, rank, r['node'], known) if r['node'] >= 0 else 1.0
                v /= len(pick)
        out += p * v
    known[i] = out
    return out


def odds(prob):
    """The mean over the ladder of the log-odds of solving."""
    total = 0.0
    for rank in LADDER:
        p = min(1 - FLOOR, max(FLOOR, solves(prob, rank)))
        total += math.log(p / (1 - p))
    return total / len(LADDER)


def moves(prob, i=0, on=()):
    """The solver's own moves down the longest correct line."""
    if i in on:
        return 0
    best = 0
    for k in prob['nodes'][i]['kids']:
        if not k['right']:
            continue
        d = 1
        if not k['solved']:
            for r in k.get('replies') or []:
                if r['right'] and r['node'] >= 0:
                    d = max(d, 1 + moves(prob, r['node'], on + (i,)))
        best = max(best, d)
    return best


# ---- least squares, by hand

def lstsq(X, y):
    """The weights for [1, x1, x2, ...]."""
    n = len(X[0]) + 1
    A = [[0.0] * n for _ in range(n)]
    b = [0.0] * n
    for r in range(len(X)):
        row = [1.0] + list(X[r])
        for i in range(n):
            b[i] += row[i] * y[r]
            for j in range(n):
                A[i][j] += row[i] * row[j]
    for i in range(n):
        piv = max(range(i, n), key=lambda r: abs(A[r][i]))
        A[i], A[piv] = A[piv], A[i]
        b[i], b[piv] = b[piv], b[i]
        for r in range(n):
            if r != i and A[i][i] != 0:
                f = A[r][i] / A[i][i]
                for c in range(i, n):
                    A[r][c] -= f * A[i][c]
                b[r] -= f * b[i]
    return [b[i] / A[i][i] if A[i][i] != 0 else 0.0 for i in range(n)]


def predict(coef, x):
    return min(38.99, max(0.0, coef[0] + sum(c * v for c, v in zip(coef[1:], x))))


def crossval(X, y, folds=10):
    """What each problem comes out at when the fit is made without it."""
    idx = list(range(len(X)))
    random.Random(7).shuffle(idx)
    pred = [0.0] * len(X)
    for f in range(folds):
        test = set(idx[f::folds])
        coef = lstsq([X[i] for i in idx if i not in test], [y[i] for i in idx if i not in test])
        for i in test:
            pred[i] = predict(coef, X[i])
    return pred


def score(pred, y):
    n = len(y)
    err = [p - t for p, t in zip(pred, y)]
    mp, my = sum(pred) / n, sum(y) / n
    sp = math.sqrt(sum((p - mp) ** 2 for p in pred))
    sy = math.sqrt(sum((t - my) ** 2 for t in y))
    r = sum((p - mp) * (t - my) for p, t in zip(pred, y)) / (sp * sy) if sp > 0 and sy > 0 else 0.0
    return math.sqrt(sum(e * e for e in err) / n), sum(abs(e) for e in err) / n, r


def mean(v):
    return sum(v) / len(v) if v else float('nan')


# ---- the fit

def fit(folder, least):
    site = {}
    for line in open(os.path.join(folder, 'site.jsonl'), encoding='utf-8'):
        try:
            d = json.loads(line)
            site[d['id']] = d
        except (ValueError, KeyError):
            pass
    # a problem measured again later in the file (a big tree, with room for all of it) replaces
    # its first measurement
    sample = {}
    for line in open(os.path.join(folder, 'sample.jsonl'), encoding='utf-8'):
        try:
            d = json.loads(line)
        except ValueError:
            continue
        if 'error' not in d and d.get('nodes'):
            sample[d['id']] = d
    print('measured: %d problems' % len(sample))
    kept, others, why = [], {}, {}
    for d in sample.values():
        s = site.get(d['id'])
        tries = ((s or {}).get('attempts') or {}).get('tries', 0)
        reason = None
        if not s or s.get('elo') is None:
            reason = 'no rating read from the site'
        elif not s.get('alive', True) or s.get('sandbox'):
            reason = 'not live on the site'
        elif tries < least:
            reason = 'under %d tries' % least
        elif d['cut']:
            reason = 'more positions than were looked at'
        if reason:
            why[reason] = why.get(reason, 0) + 1
            continue
        row = {'id': d['id'], 'y': elo_level(s['elo']), 'odds': odds(d), 'moves': moves(d), 'positions': len(d['nodes']), 'tries': tries}
        row['x'] = [row['odds'], math.log(max(1, row['moves']))]
        if s.get('genre') == 'life and death':
            kept.append(row)
        else:
            others.setdefault(s.get('genre'), []).append(row)
    print('left out:', why, '| other genres:', {g: len(v) for g, v in others.items()})
    n = len(kept)
    y = [r['y'] for r in kept]
    tries = sorted(r['tries'] for r in kept)
    print('fitted on %d life-and-death problems: the site\'s level %.1f on average (%s), sd %.1f; tries %d at the median, %d at the least' % (
        n, mean(y), level_name(mean(y)), math.sqrt(mean([(v - mean(y)) ** 2 for v in y])), tries[n // 2], tries[0]))

    for label, X in (('the chance alone', [[r['odds']] for r in kept]), ('the chance and the moves', [r['x'] for r in kept])):
        coef = lstsq(X, y)
        pred = crossval(X, y)
        rmse, mae, r = score(pred, y)
        err = sorted(abs(p - t) for p, t in zip(pred, y))
        print()
        print('%s: level = %.2f %+.2f x odds%s' % (label, coef[0], coef[1], ' %+.2f x ln(moves)' % coef[2] if len(coef) > 2 else ''))
        print('   cross-validated: r %.3f, off by %.2f levels root mean square, %.2f on average, %.1f at the median' % (r, rmse, mae, err[n // 2]))
        print('   within 3 levels %.0f%%, within 5 %.0f%%, within 8 %.0f%%' % tuple(100.0 * sum(1 for e in err if e <= k) / n for k in (3, 5, 8)))

        def group(name, key, bands):
            parts = []
            for lo, hi, text in bands:
                e = [pred[i] - y[i] for i in range(n) if lo <= key(i) < hi]
                if e:
                    parts.append('%s %+.1f (%d)' % (text, mean(e), len(e)))
            print('   mean error by %s: %s' % (name, ', '.join(parts)))

        group("the solver's moves", lambda i: kept[i]['moves'], [(d, d + 1, str(d)) for d in range(1, 7)] + [(7, 999, '7+')])
        group('positions in the tree', lambda i: kept[i]['positions'], [(1, 2, '1'), (2, 4, '2-3'), (4, 8, '4-7'), (8, 16, '8-15'), (16, 32, '16-31'), (32, 9999, '32+')])
        group("the site's level", lambda i: y[i], [(0, 10, '30k-21k'), (10, 20, '20k-11k'), (20, 25, '10k-6k'), (25, 30, '5k-1k'), (30, 34, '1d-4d'), (34, 39, '5d-9d')])
        if len(coef) > 2:
            print('   what the site has when the estimate says:')
            for lo, hi in ((0, 10), (10, 15), (15, 20), (20, 25), (25, 30), (30, 34), (34, 39)):
                ys = sorted(y[i] for i in range(n) if lo <= pred[i] < hi)
                if ys:
                    print('     %3s to %3s: %3d problems, the site %s to %s for the middle half, median %s' % (
                        level_name(lo), level_name(hi - 1), len(ys), level_name(ys[len(ys) // 4]), level_name(ys[(3 * len(ys)) // 4]), level_name(ys[len(ys) // 2])))
            print('   the estimate\'s ceiling, where no rank solves: ' + ', '.join(
                '%d move%s %s' % (d, '' if d == 1 else 's', level_name(predict(coef, [math.log(FLOOR / (1 - FLOOR)), math.log(d)]))) for d in (1, 2, 3, 4, 5, 6, 8)))
            for g, rows in sorted(others.items(), key=lambda kv: -len(kv[1])):
                if len(rows) >= 20:
                    p = [predict(coef, r['x']) for r in rows]
                    print('   %s, with this fit: %d problems, off by %.2f, %+.2f on average' % (g, len(rows), score(p, [r['y'] for r in rows])[0], mean([a - r['y'] for a, r in zip(p, rows)])))
            print()
            print('fromgame.diff_base=%.2f' % coef[0])
            print('fromgame.diff_per_odds=%.2f' % coef[1])
            print('fromgame.diff_per_log_moves=%.2f' % coef[2])
            print('fromgame.diff_error=%.1f' % rmse)


if __name__ == '__main__':
    args = sys.argv[1:]
    if args and args[0] == 'fetch' and len(args) >= 2:
        fetch(args[1], int(args[2]) if len(args) > 2 else 1600, args[3] if len(args) > 3 else 'difficulty')
    elif args and args[0] == 'fit':
        fit(args[1] if len(args) > 1 else 'difficulty', int(args[2]) if len(args) > 2 else 100)
    else:
        print(__doc__)
