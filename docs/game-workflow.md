# From game records to moderator drafts

Use this guide on the `game-problems` branch of AutoProb. Start with **status**.
A scan finds positions, a build makes local solution trees, and a draft request
sends the selected trees to GoProblems. A moderator decides what goes live and
is credited as the author on approval.

| User request | Action | Where to stop |
|---|---|---|
| “How many do we have?” | [Read status](#start-here-on-the-windows-workstation) and list the relevant states | Report queued, ready, held and scanner activity separately |
| “Keep scanning” or “find five more” | [Scan](#scan-and-resume) without requiring a mistake | Leave candidates queued. For a bounded run, confirm the final count |
| “Pause” | Request a clean stop | Confirm the scanner is idle |
| “Make the trees” | [Build](#build-the-requested-trees), inspect each position and [review the branches](#review-the-tree) | Return local files, decisions and exceptions |
| “Submit these as drafts” | [Preview and send](#submit-drafts) only the agreed versions | Verify receipts and return review links |

Shortcuts for [a new checkout](#run-the-repo-commands), [one SGF](#inspect-one-game-without-disturbing-the-scan),
[specific candidate numbers](#work-on-specific-numbers), [setup edits](#review-the-starting-position),
[manual publications](#reconcile-an-external-result) and [the last worked example](#worked-batch-166-to-172).

Keep the agent in the editorial loop unless the user requests unattended operation.
Website duplicate checks are part of review. A request to scan or build gives no
permission to submit drafts, publish, post suggestions, commit or push. A request
to submit drafts covers the specified batch. Never approve it on the user's behalf.

[From games](from-games.md) explains the algorithms, examples, settings and known
limitations. Read [Searching a folder of games](from-games.md#searching-a-folder-of-games-gamesearch)
before changing search settings.

## Start here on the Windows workstation

Use PowerShell. The following locations are relative to the current user's home.
Reuse the existing files. If the workstation has moved, locate the paths in the
local settings first and ask for any that are still missing. A wrong database
path can silently create an empty queue. On a new machine, define the paths
below and skip the wrapper calls until you have configured the collection.

```powershell
$work = Join-Path $HOME 'Documents\AutoProb KGS'
$queue = Join-Path $work 'backlog.ps1'
$cfg = Join-Path $work 'kgs-local.properties'
$db = Join-Path $work 'backlog.sqlite'
$editor = Join-Path $HOME '.autoprob\editor.properties'
$repo = Join-Path $HOME 'code\AutoProb'
Set-Location -LiteralPath $repo
git status -sb
Get-Item -LiteralPath $cfg,$db,$queue -ErrorAction Stop
& $queue status
& $queue list -State queued -Limit 5 -Boards
& $queue list -State ready
& $queue list -State held
```

`&` invokes a script by path. Only the wrapper's `scan` action launches a hidden
background process. Check the branch and preserve existing edits. If a pull was
requested, check the upstream and use a fast-forward that preserves local work.

| Location | What it holds |
|---|---|
| `Documents\KGS Dan Games` | Input .sgf files and the default journal `autoprob_search.jsonl` |
| `$work\backlog.sqlite` | Candidate numbers, findings, states, tree paths, digests and draft receipts |
| `$work\backlog.html` | Local board viewer for queued and ready items. Refreshes every minute. Open **Cut**, **Original** when available, **Game** or **Tree** |
| `$work\cuts` and `cuts\games` | Saved setups and corresponding copies of the full games |
| `$work\trees`, `held`, `reviewed` | Built SGFs and reports, unresolved output, and separate editorial revisions |
| `$work\scanner\current.json` | Most recent background launch, including log path and PID. The scan lock determines current activity |

Back up the database **and** the journal, games, cuts, trees, reports and receipts
before moving the collection or repairing state. Use SQLite's backup API for a
live database. Replaying the journal cannot restore editorial decisions.

## Run the repo commands

The local `backlog.ps1` and properties files live outside Git. The Java commands
below work without that wrapper. Use a JDK 19 or newer, Maven, KataGo, its
playing model and the human model. Python 3 with `sqlite3` is useful for the
optional batch operations below. Follow [AGENTS.md](../AGENTS.md).

Compile from the repo root on a new checkout or after changes. The wrapper
compiles missing classes but can reuse stale ones. A running background scan
uses a snapshot of the classes from launch.

```powershell
java -version
mvn -version
mvn -q '-Dmaven.test.skip=true' compile dependency:build-classpath '-Dmdep.outputFile=target/cp.txt'
if ($LASTEXITCODE -ne 0) { throw 'AutoProb compilation failed' }
```

Define these arrays once per PowerShell session after compilation. Use forward
slashes for path values passed as Java properties, including command-line
overrides. Keep an argument containing spaces in one quoted string.

```powershell
$cp = 'target/classes;' + (Get-Content -LiteralPath 'target/cp.txt' -Raw).Trim()
$go = @('--enable-native-access=ALL-UNNAMED','-cp',$cp,'autoprob.GoTool')
$local = @($cfg,'kata.config=config/search_analysis.cfg','output.post2drafts=false')
$pipe = $local + @('cmd=game-pipeline')
```

For a **new collection**, make a separate work directory, database and cuts
directory. Start from a private copy of `config.properties`, replace machine
paths and set these values. Substitute actual absolute paths. Omit the draft
config until an editor key is available. Keep all local settings out of Git.

```properties
katago=C:/path/to/katago.exe
kata.config=config/search_analysis.cfg
kata.model=C:/path/to/playing-model.bin.gz
kata.human_model=C:/path/to/human-model.bin.gz
path=C:/path/to/games
fromgame.local_repo=C:/path/to/AutoProb
fromgame.output_dir=C:/path/to/work/cuts
fromgame.backlog=C:/path/to/work/backlog.sqlite
fromgame.draft_config=C:/path/to/private/editor.properties
fromgame.cut=enclosed
fromgame.search_any=true
fromgame.twins=true
fromgame.check_levels=true
output.post2drafts=false
```

For an existing collection, use the configured paths even if they differ from
the examples. The wrapper reads `fromgame.local_repo`. The repo's `gotool.sh`
uses `redo_local.properties` and a Unix classpath. It does not load the Windows
KGS settings automatically.

Run `& java @go @pipe stage=status` and `& java @go @pipe stage=list state=queued boards=true`.
Confirm the totals make sense for this collection before processing it.
On a new collection the first status call creates the database.

## Scan and resume

Use one scan command. The scanner reads the main line of each .sgf directly
in the folder, in filename order. Use stable, unique filenames for dan games.
With `search_any` it also compares play with passing, so a player can find the
correct move in the actual game and still produce a candidate.

```powershell
& $queue scan -Limit 5
```

Omit `-Limit` for the rest of the folder. The equivalent foreground command
is `& java @go @pipe stage=scan limit=5`. On a first run with a specified
starting point, add `'fromgame.search_from=KGS-2013-0001.sgf'` using the actual
first filename. This starts at that name or the next one. Without an override,
the scanner resumes after the last journaled game, falls back to an old `zpos`
if present, or starts at the first file. Remove the override on subsequent runs.
If new files sort earlier, deliberately start at the earliest new name.
Journaled filenames are still skipped.

For a background launch, inspect both logs. A foreground command writes to
its own terminal and leaves `current.json` unchanged.

```powershell
& $queue status
$launch = Get-Content -LiteralPath "$work\scanner\current.json" -Raw | ConvertFrom-Json
Get-Content -LiteralPath $launch.log -Tail 15
Get-Content -LiteralPath "$($launch.log).stderr" -Tail 15
```

To pause, use `& $queue stop` or `& java @go @pipe stage=stop` while running.
Wait for `Scanner idle`. A limit or stop takes effect between games. The last
game may yield more candidates than requested. Do not kill unrelated Java or
KataGo processes or delete lock files. After an interruption, check the logs
and status. `stage=sync` imports completed journal entries while idle and a
normal restart does this automatically. The key is the game filename and turn.
If the folder is exhausted, add fresh games with unique names and check where
they sort before resuming. Keep old files and the journal in place.

For a candidate-by-candidate search, use `limit=1`, inspect the saved cuts and
resume as requested. If asked to report during scanning, show the board with
coordinates, number, player, goal, duplicate result and a build/skip
recommendation. Continue independently of the user's answer when requested.

### Inspect one game without disturbing the scan

Use a new journal **and** a new output directory. `search_only` takes a filename,
while `path` takes its parent folder. Use `-LiteralPath` for Fox names with brackets.
This example expects `$gameFile` to contain the full path of the requested game.

```powershell
$game = Get-Item -LiteralPath $gameFile
$caseDir = Join-Path $work ('imports/' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $caseDir | Out-Null
$casePath = $caseDir.Replace('\','/')
$record = "$casePath/search.jsonl"
& java @go @local cmd=game-search "path=$($game.DirectoryName.Replace('\','/'))" `
    "fromgame.search_only=$($game.Name)" "fromgame.search_record=$record" `
    "fromgame.output_dir=$casePath/cuts" fromgame.search_any=true fromgame.search_stop_after=0
```

This leaves the backlog alone. Check `looked` and the saved files in that
journal. If asked to add the result, verify the filename is unique to this
game and the journal contains only the intended candidates. With the scanner
idle, run `& java @go @pipe stage=sync "fromgame.search_record=$record"`.
For a subset, make a separate import copy containing just the selected
`result=candidate` entries under `looked` and update the `candidates` count.
Preserve the complete findings, saved paths and original record. Keep the
import folder. Confirm the assigned numbers with `list`.

A turn is the number of moves **already played**. After move 192, use
`turn=192`. The saved game ends in `_m192.sgf`, the cut in `_p192.sgf` and
the problem source `SO` refers to move 193. To examine a missed position, use
the [position commands](#read-a-disputed-position) even if the scanner skipped it.

## Build the requested trees

Get the candidate numbers from `list` and keep a record of the requested set.
**Build and draft take the first N rows of their respective states, in number
order.** Zero or no limit means all. The wrapper only uses `-Candidate` for
`simplify`. Passing it to `build` or `draft` does not restrict the batch.

For the next queued items use the live database. The example builds up to five.
For nonconsecutive numbers use [a private batch](#work-on-specific-numbers) first.

```powershell
$batch = $work
$stages = $pipe
& java @go @stages stage=list state=queued limit=5 boards=true
& java @go @stages stage=build limit=5
& java @go @stages stage=list state=ready
& java @go @stages stage=list state=held
```

`& $queue build -Limit 5` does the same live build. The limit counts attempts.
The builder repeats the site check, builds the thorough tree and estimates the
rank. Inspect the per-candidate result even when the command exits successfully.

| State | How to handle it |
|---|---|
| `queued` | A saved setup, often already simplified. Check `detail` for a transient error. To revisit automatic cleanup before building, use `stage=simplify candidate=N` |
| `ready` | The builder accepted a specific SGF and digest. Review the position and the tree before selecting it |
| `held` | Read `detail` and any report under `held/`. Investigate incomplete analysis, illegal or truncated lines, disagreements, changed files or API rejections |
| `skipped` | Check the matching site problem if a duplicate looks doubtful |
| `submitted` / `published` | A draft receipt or a confirmed live problem. Exclude both from new submissions |

After a transient failure, check `detail` and list the queue again before
retrying. A held row is outside the ordinary build queue. Reproduce the failure
in a snapshot, keeping the failing report. For a user-requested retirement of
an entire old batch, `stage=archive through=N` archives **every queued row**
through N. It does not select individual rejections.

### Work on specific numbers

For an exact subset, or to keep experiments off the live queue, take a SQLite
snapshot. Set `$ids` to the requested numbers from the live list. This example
uses historical numbers for illustration. It refuses inactive rows. It masks
other rows **only in the copy** and brings over any selected ready trees.
The saved game and cut paths in the findings still point at the originals.

```powershell
$ids = @(166, 168)
$batch = Join-Path $work ('review-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $batch | Out-Null
$copy = Join-Path $batch 'backlog.sqlite'
@'
import pathlib, shutil, sqlite3, sys
live, copy = map(pathlib.Path, sys.argv[1:3])
ids = {int(n) for n in sys.argv[3:]}
if not ids or copy.exists():
    raise SystemExit("Choose candidates and a fresh batch directory")
src = sqlite3.connect(live.resolve().as_uri() + "?mode=ro", uri=True)
dst = sqlite3.connect(copy)
src.backup(dst)
src.close()
with dst:
    rows = list(dst.execute("SELECT number, state, tree FROM candidates"))
    if {n for n,s,_ in rows if n in ids and s in ('queued','ready')} != ids:
        raise SystemExit("Recheck requested numbers and states")
    for n, state, tree in rows:
        if n not in ids and state in ('queued','ready'):
            dst.execute("UPDATE candidates SET state='archived' WHERE number=?", (n,))
        if n in ids and state == 'ready':
            rel = pathlib.Path(tree)
            if rel.parent != pathlib.Path("trees"):
                raise SystemExit("Unexpected tree path")
            (copy.parent / "trees").mkdir(exist_ok=True)
            for f in (rel, rel.with_suffix(".json")):
                shutil.copy2(live.parent / f, copy.parent / f)
dst.close()
'@ | python - $db $copy @ids
if ($LASTEXITCODE -ne 0) { throw 'Batch preparation failed' }
$stages = $pipe + @("fromgame.backlog=$($copy.Replace('\','/'))")
& java @go @stages stage=list state=queued
& java @go @stages stage=list state=ready
```

Confirm the two lists contain exactly the intended set. Run
`& java @go @stages stage=build` for the queued rows. Keep using `@stages`
for cleanup, review and comparison. `$queue` always targets the live collection.
Avoid `scan`, `sync` and uploads from the copy. Building here leaves the live
states unchanged. Report which trees exist only in the batch and retain its
path. Use the [selected-file route](#send-selected-files) for its final SGFs.

## Review the starting position

Inspect **Game**, **Cut** and, if available, **Original**. Compare the exact
setup in the proposed SGF too. A fresh extraction at the same turn can find
a different fight. Record the player, goal, target chains, liberties, vital
points and clean first moves before editing.

1. Require a fully enclosed local fight. Reject escapes into the rest of the
   game, dependence on outside threats, seki and solutions requiring ko.
   Prefer one clear start. Keep two genuinely clean solutions when both make
   a good problem. Reject a competing first move that almost saves the group
   yet is graded wrong.
2. Shorten long tails. Preserve connectivity, the number and location of
   tactically important liberties, approach moves and access to the edge.
   In #166, 41 stones became 13 while the lower chain kept R16 and S15.
3. Thin double walls and break up solid 2×2 blocks. Retain a square when it
   is an isolated four-stone chain captured intact. Check diagonal cuts,
   false eyes, atari and ladders after deleting, moving or recoloring stones.
4. Recheck every changed setup. An edit can introduce a new legal move. In
   #168 removing D5 and E5 allowed an E6 exchange that needed new branches.
   In #172 adding Black B17 removed the C17 start. The ordinary review rejects
   a changed answer set. Such a redesign needs a separately verified new cut.
5. Check the website on the final board for **each** solution. Inspect
   `site.asked`, `site.notes`, `site.twins` and close matches. Compare the
   target, edges and actual solution paths. A shared tactic can occur in a
   different problem, as with Fox #173 and site problem #38610. A failed
   lookup leaves duplicate status unresolved. Retry before sending.

### Propose and verify edits

For a ready baseline, choose a number from the current batch. The example
shows the syntax using #168. Substitute the real number and coordinates.

```powershell
$n = 168
& java @go @stages stage=cleanup "candidate=$n"
Get-Content -LiteralPath "$batch\cleanup-$n.json" -Raw
```

The suggestions are geometric. Inspect them and merge the desired entry into
`$batch\edits.json`, keyed by candidate number. Preserve other entries and use
UTF-8. This example removes two wall stones.

```json
{
  "168": { "take": "D5,E5" }
}
```

- `take` removes stones before `put` adds them. To change White D17 to Black,
  use `"take":"D17","put":"BD17"`. Coordinates use Go lettering, skipping I.
- For a shortened target, list exactly the removed or recolored target stones
  in `trim` as comma-separated coordinates. The remaining fight must still agree.
- `"focusTarget":true` refocuses a full-board assessment on the original
  stones. `"compareReplies":true` compares losses after a correct start on
  a wall-only edit. It requires the same clear losses at 4,000 visits on both
  boards. It cannot excuse a partial first move or a trimmed target.

```powershell
& java @go @stages stage=review "candidate=$n" fromgame.twins_read=65
```

Read the exact `reviewed/#N-<hash>.json` named in the output. Look for
`complete=true`, the intended `edit` and the matching .sgf. An old file can
survive a failed retry. Keep field order stable for a saved audit. Use
`retry=true` to reread an existing proposal. `queued=true` allows setup
review before a baseline exists. Tree-only changes require a ready baseline.

**Review leaves the original ready tree selected in SQLite.** Neither the
new SGF nor a decision in `decisions.json` changes what `stage=draft` sends.

### Read a disputed position

Use the full saved game, the exact turn, and the same `take` and `put` if
applicable. Here `$gameFile` is an absolute path to a game SGF. These examples
show the Fox position after 192 and the syntax for reading alternatives.

```powershell
$pos = @("path=$($gameFile.Replace('\','/'))",'turn=192')
& java @go @local cmd=game-solve @pos tree=false probe=true deep=true
& java @go @local cmd=game-twins @pos first=Q9 fromgame.twins_read=65
& java @go @local cmd=game-try @pos 'try=Q9,Q9 P12 P9' visits=4000
```

Compare the printed board with the saved cut **before** trusting the result.
`first=` supplies the moves for a site comparison and skips discovering them.
For `try=`, separate alternatives with commas and successive moves with spaces.
Use `human=Q9,P9` to see likely human attempts. If the engine chose another
fight, set `fromgame.at` to a target coordinate. For a disputed first move,
rerun review with `retry=true fromgame.check_visits=12000`.

Read the strongest reply, continue through the critical exchange and compare
the stones lost on both boards. In #170 the automatic comparison was unsure
about T12 after Q14 P14 P9. After O14, both boards lost M14, M15, N14 and
O15. Record the conflicting evidence and the reason for any editorial decision.
If the target or answer is still unclear, leave the position out of the batch.

## Review the tree

Open the chosen SGF alongside its JSON report. Play through the variations,
including plausible wrong answers. A clean-looking starting diagram says
nothing about branch completeness. Check `levels`, `site`, `check`, `open`,
`doubts`, `notes`, `rightLines` and `difficulty.where` on a full build.
For a tree-only revision also inspect the parent audit and `passChecks`.

- **Correct moves.** Check every root child on the original game board. At
  each later solver turn, look for all local wins, including connecting,
  capturing, sacrificing, exchanging in sente and transposing. Use the human
  policy to find likely omitted tries. It does not establish correctness.
- **Ko.** Recheck competing wins assuming the opponent wins every ko. Keep
  every clean move. A ko beside a clean move is wrong. Show the refutation up
  to the solver's first ko capture and end there with `C[only ko]`. In #171
  after R3 T2, Q1, S4 and T3 work. R4 Q1 S4 T4 T3 ends in ko.
- **Tenuki.** After every opponent reply on a correct path, try a solver
  pass. If it still succeeds cleanly, remove that reply and its descendants.
  Keep sibling threats. Mark the preceding solver move `C[RIGHT]` if it now
  has no replies. Stop before an obvious, unbranched final capture when the
  key idea is settled. Never prune an unexplored alternative just for depth.
- **Refutations.** For each plausible wrong move, ask what happens if the
  opponent passes. If the try then works, show the punishing reply. If the
  whole target still dies, use `C[dead in gote]` on the failed attempt to
  live. Use `C[alive in gote]` for a failed kill. Explain partial losses with
  an actual refutation. Include the game's mistake when relevant.

The stock reviewer accepts these **alternative** entries in `edits.json`.
Use actual legal paths from the root in GTP coordinates.

| Edit | Effect after validation |
|---|---|
| `{"tenuki":["C2 D2"]}` | Remove the named opponent branch if passing works |
| `{"finish":{"D16":"E16","A3":"gote"}}` | Supply an answer or gote comment at an unanswered wrong leaf |
| `{"routine":["B2 C2 A2 B1 A1"]}` | Remove a forced final exchange ending in a capture |

Rerun `stage=review`. For a combined edit, pass the setup review first, then
add the tree fields to that same setup entry. Inspect which changes passed.
A successful report can contain only some of the proposed changes.

### Check the exact SGF

For an uncertain alternate or pass, `cmd=levels` reads the saved problem.
Use a short filename without a leading `#` in a scratch directory. For
example, set `$sgf` to the complete path of the #171 tree to inspect.

```powershell
$probe = Join-Path $batch ('probe-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $probe | Out-Null
Copy-Item -LiteralPath $sgf -Destination "$probe/p171.sgf"
'p171 | B R3, W T2 | B Q1 ?, B S4 ?, B T3 ?, B R4 ?, B pass ?' |
    Set-Content -LiteralPath "$probe/moves.txt" -Encoding ascii
$p = $probe.Replace('\','/')
& java @go @local cmd=levels "levels.problems=$p" "levels.file=$p/moves.txt"
& java @go @local cmd=game-diff "path=$($sgf.Replace('\','/'))" detail=true
```

Use `start` for the position before the first move. Read each verdict and
the refuting line. The `?` requests analysis only. Large positions can need
the smaller `redo.gap` reported during the build. Confirm the isolation still
has the right stones at stake. For an exact reconstruction from a backlog
finding, the Java entry points are `GameProcessor.load` and `CutCheck.levels`.

### Save and show the selection

- Keep one SGF per selected number with `#N` in the filename and its matching
  JSON audit. Preserve the baseline. Check legal moves, captures, colors,
  `PL`, `SO`, and `C[RIGHT]` on every correct endpoint. Check that there are
  no omitted moves, unresolved branches or unconfirmed first moves.
- Re-estimate difficulty after tree changes. `game-diff` prints an estimate.
  The builder writes `DIFF` and `GPVALS`. Keep both ranks consistent. Preserve
  the player source, genre `life and death` and collections `Amateur Game,Auto Generated`.
  The estimate uses human move probabilities and solution depth. It can be
  several ranks off.
- Record the selection in `$batch/selection.json` so another agent can pick
  it up. This is a handoff note, independent of the pipeline. For each
  number save the game and turn, decision, exact SGF and report paths, digest,
  changes, reasons and any remaining uncertainty. For a build-only request,
  give the user the chosen SGFs and the viewer link before stopping.
- For a playable comparison use a private batch with exactly the ready
  baselines you want. If copying an existing review, bring its `edits.json`
  and `reviewed/` into the same batch. For a single edit, put
  `{"choices":{"168":{"decision":"edit","note":"Thinner wall, B4 preserved."}}}`
  in `$batch\decisions.json` with one choice per row. Use `keep`, `edit` or
  `reject`. Only `edit` shows a changed version and it needs the matching
  `edits.json` and passing review. Run `& java @go @stages stage=compare limit=1`
  with the actual number of ready pairs. Open `$batch\compare.html` and use
  **Explore moves**. This comparison does not promote revisions.

For custom trees, see [the worked batch](#worked-batch-166-to-172). The stock
reviewer cannot insert arbitrary new winning subtrees. Never make an altered
tree pass by changing its stored digest or setting `complete=true` by hand.

## Submit drafts

Use this section only for authorized submissions. Confirm the exact numbers,
exclude manual posts and previously submitted items, and choose **one** of
the routes below. Read the selection note and compare it with the live list.
If a private review chose a different SGF or rejected a ready tree, exclude
that baseline from a queue send. The editor configuration is private. It contains
`baseurl=https://goproblems.com/`, `api.problem.drafts=api/v2/problem-drafts`
and `apikey`. Keep the key out of scanner settings, command arguments, logs,
chat and Git. Use the editor's configured site for both submission and checks.

### Send the live queue's ready files

Use this route only when the live `tree` files are the reviewed selection,
in the same order as the first N ready rows. Review the preview before sending.

```powershell
$count = 7
& $queue list -State ready -Limit $count
& $queue draft -Limit $count
```

Check every number, source and rank. Recheck the list if the backlog changed.
For the authorized batch run `& $queue draft -Limit $count -Submit`.
Without the wrapper use `& java @go @pipe stage=draft "limit=$count"` and
append `submit=true` only for the send. The pipeline loads `fromgame.draft_config`
and records each success in SQLite. A changed tree is held. Never rerun a
fixed limit blindly after a partial submission. The next N may now include
different candidates.

The separate `process` and `run` stages can send ready items and then build
and send more, with `run` also scanning. They bypass agent review. Reserve
these for an explicit request for unattended processing. See
[Processing the backlog](from-games.md#processing-the-backlog).

### Send selected files

Use this route for a subset, a private build or a revised `reviewed/` SGF.
Create a fresh folder containing only the approved files. For example, set
`$chosen` to an array of exact full paths from the selection record.

```powershell
$send = Join-Path $batch ('selected-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $send | Out-Null
foreach ($file in $chosen) {
    $audit = [IO.Path]::ChangeExtension($file, '.json')
    $report = Get-Content -LiteralPath $audit -Raw | ConvertFrom-Json
    if ($report.complete -ne $true) { throw "Incomplete review for $file" }
    if ($report.digest -and (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $report.digest) {
        throw "Changed SGF $file"
    }
    Copy-Item -LiteralPath $file,$audit -Destination $send -ErrorAction Stop
}
$dest = "path=$($send.Replace('\','/'))"
& java @go @local cmd=game-draft $dest
```

For baseline reports without a digest, compare the SGF's SHA-256 to the
candidate's SQLite `digest`. Check one preview line per intended source.
To submit only that selection, use the **editor file as the first argument**.
Standalone `game-draft` does not load `fromgame.draft_config`.

```powershell
& java @go $editor cmd=game-draft $dest debug=false api.debug=false curl=false submit=true
```

This route writes receipts beside the selected files. It does **not** update
the live database. Keep the directory and reconcile the results below before
any future batch.

### Verify and reconcile

1. Read each `<file>.sgf.draft.json`. Match `sourceId` to `autoprob:` plus the
   SGF's `SO`, and verify `id`, `status` and the review URL. A new draft should
   have status `new`. The review link is `https://goproblems.com/problem-drafts/<id>/resolve`.
2. With the editor key in the `X-Api-Key` header, **GET**
   `/api/v2/problem-drafts/resolve/<id>`. For a fresh submission confirm the
   ID, source, exact SGF, null category and no live `problemId`. Avoid logging
   the header or forwarding it to another host. An identical retry may return
   an existing draft with moderator edits. Preserve them. Investigate a
   conflict or missing receipt before retrying. Never change `SO` to bypass it.
3. Check `& $queue list -State submitted`. For a direct send or manual post,
   [reconcile the local row](#reconcile-an-external-result). Refresh the
   local view with `& java @go @pipe stage=page`. Confirm `status` and report
   the candidate-to-review links, held or skipped numbers and scanner state.
   The approving moderator handles publication.

For example, set `$sentSgf` to the absolute path of one submitted SGF. This
read-only check assumes a simple `apikey=...` line and the production host.
It prints only verification results. Repeat for each receipt.

```powershell
$receipt = Get-Content -LiteralPath "$sentSgf.draft.json" -Raw | ConvertFrom-Json
$draftId = [int]$receipt.id
if ($draftId -le 0) { throw 'Missing draft ID' }
$keyLine = Select-String -LiteralPath $editor -Pattern '^\s*apikey\s*=' | Select-Object -Last 1
try {
    $headers = @{ 'X-Api-Key' = ($keyLine.Line -split '=',2)[1].Trim() }
    $draft = Invoke-RestMethod -Method Get -Headers $headers -MaximumRedirection 0 `
        -Uri "https://goproblems.com/api/v2/problem-drafts/resolve/$draftId" -ErrorAction Stop
    [pscustomobject]@{
        Draft = $draft.id
        Status = $draft.status
        SameSource = $draft.sourceId -ceq $receipt.sourceId
        SameTree = $draft.sgf -ceq [IO.File]::ReadAllText($sentSgf)
        InEditorQueue = ($null -eq $draft.category -and $null -eq $draft.problemId)
        Review = "https://goproblems.com/problem-drafts/$draftId/resolve"
    }
} finally {
    Remove-Variable keyLine,headers -ErrorAction SilentlyContinue
}
```

### Reconcile an external result

`sync` imports games only. It cannot discover a standalone upload or a user's
manual publication. First inspect the local row and any receipt. For a manual
publication use the user's link or `GET /api/v2/problems/newest` followed by
`GET /api/v2/problems/<id>`. Match the game, setup, solver and variations,
allowing for intentional moderator edits. Check `alive` and `sandbox`. For
example, #173 matched live problem 63078 by source, setup and all 243 moves.
It did not need a draft. If identity is uncertain, keep it out of the send
list and report what is missing.

There is no pipeline command for these two bookkeeping operations. Back up
SQLite, coordinate with any other writer and use a parameterized transaction on
the live DB. Read `number,file,turn,state,tree,digest,draft_id,review_url` first.
Use **one** matching update per confirmed result. Bind the values from that
row and the verified receipt or live page. Require exactly one affected row,
otherwise roll back and recheck. Do not overwrite an existing receipt.

For a standalone draft, retain the exact sent SGF, report and receipt in the
work directory under a unique name. Set `:tree` to its path relative to the
live database directory, `:digest` to the SHA-256 of the sent bytes and
`:rank` to the final suggested rank. Preserve the original files for audit.

```sql
UPDATE candidates
SET state='submitted', draft_id=:draft, review_url=:review,
    tree=:tree, digest=:digest, rank=:rank, detail=NULL, updated=CURRENT_TIMESTAMP
WHERE number=:number AND file=:file AND turn=:turn
  AND state=:old_state AND state IN ('queued','ready','held')
  AND digest IS :old_digest AND draft_id IS NULL AND review_url IS NULL;
```

For a confirmed manual publication, preserve any earlier draft receipt.

```sql
UPDATE candidates
SET state='published', detail=:live_problem_url, updated=CURRENT_TIMESTAMP
WHERE number=:number AND file=:file AND turn=:turn
  AND state=:old_state AND state IN ('queued','ready','held','submitted')
  AND digest IS :old_digest AND draft_id IS :old_draft;
```

Commit the local transaction, run `& java @go @pipe stage=page` and verify
the item disappeared from the ready list. A published problem may have
different outside stones. Preserve the user's live setup in any later edit.

## Worked batch 166 to 172

The standard commands above work from the repo. The more detailed, playable
review of #166–172 lives in `$work\trees-review-03` on the original workstation.
Open `index.html` and use **Original position** and **Show moves**. See
`branch-review.json` for the recorded classifications. This is a historical
batch, with number-specific choices and filenames. Do not rerun it against
today's queue.

When the stock builder misses branches or the approved setup changes the
solution set, these files show how to work on a **new copy** of the queued
items. Adapt the candidate numbers, moves, paths and labels. The old helpers
assume three-digit numbers. Keep their inputs and outputs out of the repo.

1. Save a snapshot as `preview.sqlite` before building, and export the parsed
   `finding` JSON keyed by candidate number to `items.json`. Keep candidate
   edits keyed by variant label in `options.json`. `GameFocus.java` and the
   other audit helpers compare proposed setups. Preserve declined reports.
2. `Batch.java` reads queued items from that snapshot. Its plan lines have
   `label frame visits lines`. For instance, `171c enclosed 4000 R3 T2 R4,R3 T2 pass`
   asks about two paths. Use `game` for the second board, `site 0 R3` for
   duplicates and `levels 0 R3 T2 R4/T3/S4/Q1` for ko-aware classification.
   Pass `plan=<absolute-plan-path>` and the same edits as the setup audit.
   For #171 the only edit was `put171c=WT5`.
   Keep each plan and its `.txt.jsonl` output in the new batch.
3. `compose7.py`, `editor.py` and `save.py` show how the agent selected answers
   and refutations, recorded evidence and serialized each variant. Compare
   all legal local alternatives, test pass at each decision and replay every
   variation on the final board. Resolve all missing readings and contradictions.
4. `Finish.java` reads the prepared SGF and JSON for each label. With
   `work=<batch> select=<labels> fromgame.backlog=<batch>/preview.sqlite`
   it checks the board, tree, metadata and coverage and computes difficulty.
   Compile adapted helpers with `javac -cp "$cp" -d "$batch" ...`. Invoke with
   `java --enable-native-access=ALL-UNNAMED -cp "$batch;$cp" autoprob.fromgame.Finish`
   followed by `$cfg` and the properties. Use a batch-specific
   `fromgame.cache_dir`. Inspect the generated files before recording.
5. For that workflow only, `record=true` with the live backlog records the
   reviewed cut and tree for the still-queued IDs. Check the exact inputs
   and back up first. It preserves the old cut, updates the saved geometry
   and calls `GameBacklog.built`. This is a local write. If using a separate
   reviewed selection instead, use the selected-file route above.
6. `player.py` uses the repo's `comparison.js` and the batch's board and
   variation data. Run the adapted player from the repo root with the chosen
   labels in order. Regenerate after submission to include receipt links.
   Check every SGF link and package only the final SGFs if a ZIP is useful.

If those local files are absent, use the repo's build, review, comparison and
selected-file commands. For a custom line beyond the available editor actions,
keep a separate SGF and verify the exact position with KataGo before treating
it as a solution. Keep unresolved variations local and flag them in the handoff.
