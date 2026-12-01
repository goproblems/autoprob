# Problems from games

This is autoprob's original job, rebuilt: find positions in real games that make good life
and death problems, cut the problem out of the game, and make its tree. The first version
(`VisRunner`, `ProblemDetector`, `PathCreator` and the Swing window) is still in the tree;
this one replaces it stage by stage and shares the validator's engine code
([redo.md](redo.md)) for the correct tree.

```
bash gotool.sh cmd=game-problems path=sample_games
```

then open http://localhost:8780/. `path` is a game or a folder of games. A file named
`..._m132.sgf` opens at move 132, as the sample games are named. No problem is sent
anywhere: the sgf is written to `fromgame.output_dir` (`output`) when you press Save. One
question does go to goproblems.com, whether it has the problem already (section 5a): the
stones within four lines of the first move and that move, without the game's names.
`fromgame.twins=false` turns it off.

Two commands print the same work without the page:

```
bash gotool.sh cmd=game-assess path=<game.sgf> [turn=132]
bash gotool.sh cmd=game-solve  path=<game.sgf> [turn=132] [depth=quick] [frame=standalone]
```

`tree=false` prints the cut alone, and with `probe=true` how the cut reads on its own, held
against the game (section 5): the way to look at an extraction without making a tree. A
cut that checks as a problem has the group's own dead stones that lie apart from it left
out (section 5c); `fromgame.tidy=false` keeps the cut as first made.

```
bash gotool.sh cmd=game-try path=<game.sgf> try=A16,B17 [visits=4000] [take=D18] [put=WB18]
bash gotool.sh cmd=game-solve path=<game.sgf> put=WF18      # the tree of a cut given a stone by hand
```

reads chosen first moves on the cut and on the game's board, deeper than the check reads
them; `try="A16 B10 B17"` reads a line (the mover's move first). `take` and `put` change the
cut's stones first, which is how to find out what a stone is there for. Where a move comes
out between failing and working, it lists the stones at stake that are lost and the ones
left in the balance: a part of the group given up reads differently from a ko.
`human=E14,F12` prints how often players of each rank play those points at the start, of
their moves in the problem, which is the number the tree's wrong moves are chosen by.

```
bash gotool.sh cmd=game-twins path=<game.sgf> [turn=132] [first=T13]
```

checks the cut and holds it against the site's problems (section 5a), listing each of the
site's closest with how near it is. `first=` gives the first move and leaves the check out.

```
bash gotool.sh cmd=game-diff path=<problem.sgf or folder> [detail=true]
```

prints how hard a finished problem is likely to be on the site, which is what `DIFF` in the
sgf of a problem made here says (section 9).

`frame` says which board a tree is read on: on its own (the default: `enclosed` for a group
cut in its enclosure, `standalone` for an area behind walls), `game` (on the game's board)
or `fortress` (as drawn, behind the validator's fortress).

A turn is the position after that many moves, as KataGo numbers them: the problem at turn
132 has the player of move 133 to play.

The code is in `src/main/java/autoprob/fromgame/`:

| Class | Role |
|---|---|
| `GameRecord` | A game as the engine needs it: main line, komi, rules, queries with the whole history |
| `GameScanner` | One quick look at every position of a game, for the ones worth a closer one |
| `GameSearch` | A folder of games gone through for candidates, with a record of every game |
| `GameAnalyzer`, `Assessment` | One position in depth: best move, a pass, the game's move, what people play |
| `ProblemExtractor` | Which fight a position is about; the cut as an area with walls |
| `LocalRead` | That fight read on the game's board with both sides kept to it |
| `EnclosedCut`, `Extraction` | The problem as a group in its enclosure: which stones it shows, which it adds |
| `CutCheck` | The cut read on its own and held against the game, before any tree |
| `Clutter` | The group's own dead stones that lie apart from it and are no part of the problem, which the check then leaves out |
| `SiteTwins` | Whether goproblems.com has the cut already, asked after the check |
| `ProblemFrame` | For the other cut: the walls around an area, taken from the game, and what stands behind them |
| `GameFrame` | The board the problem is read on: on its own, the game's, or the validator's fortress |
| `ProblemBuilder` | The whole problem: correct tree, wrong moves, difficulty, check, sgf |
| `Difficulty`, `DifficultySample` | The level a problem is likely to have on the site (`DIFF` in the sgf), and the sample it was fitted on |
| `RefutationGenerator`, `HumanPlay` | The wrong moves people try, from the human policy, and their answers |
| `GameProblemServer` | The page |
| `CachedBrain` | A KataGo that keeps its answers on disk, for working on the logic |

## What was wrong with the old one

Measured on `sample_games/[逸风来也]vs[partypoopr]..._m132.sgf` and the two other games
added with it:

- **Komi.** Fox writes komi in hundredths (`KM[375]` is 7.5 points). The old query passed
  375 to KataGo, which then played every position as lost by 350 points: no stone ever
  changed owner, and with `forceproblem` the "problem" was most of the board, since the
  candidate moves of a lost game are all over it.
- **It needed the mistake.** It compared the position with the one after the game's move.
  At move 132 Black's D6 kills nine stones, Black played Q8 instead, White answered Q8, and
  the nine stones were still there to kill, so nothing had changed owner. Neither player
  saw D6 for the remaining 22 moves, and neither did the detector.
- **Extraction** took the stones the game's move changed, their neighbors and the stones
  near KataGo's candidates.
- **Paths** chose wrong moves by KataGo's policy, which rates moves as a strong player
  would and knows nothing of the mistakes weaker players make. How far it followed a wrong
  line is another matter: it went on while the solver had a move over its policy bar
  (`paths.min_policy`, rising with depth) that the opponent could not pass on
  (`calcPassDelta`), each such move answered, with a size limit as a backstop
  (`paths.bail_number`). That part was right, and the new generator asks the same since
  2026-11-30 (section 8).
- The run never ended: nothing stopped KataGo.

## How it works

### 1. Going through a game (`GameScanner`)

One query asks KataGo for every position of the game at `fromgame.scan_visits` (150)
visits. KataGo's ownership at a position is with its mover playing best, and the mover
alternates, so a group that lives or dies by who moves first changes owner from one
position to the next for as long as nobody settles it. For each position:

- **missed**: stones that are the mover's here and the opponent's at the next position.
  The game's move let them go.
- **open**: stones that were the opponent's at the position before and are the mover's now.
  The opponent's last move left them to be taken.

A position with `fromgame.scan_min_stones` (4) of either is flagged. The page draws the game
as a strip of bars, red where the game's move let stones go and green where they were open
and the game kept them, either by the answer or by a move elsewhere the opponent did not
punish. On the sample game the scan takes under a minute and flags 7 of 155 positions:
124 to 126, 131 and 132 (White's F12 fails to defend, then Black can kill), and 144 and 145.

### 2. A position in depth (`GameAnalyzer`, `Assessment`)

Three searches on the whole board, with the game's komi, rules and history
(`fromgame.assess_visits`, 3000): the mover to play, the mover having passed, and the
position after the game's move. Then the human policy for `fromgame.human_ranks`.

- **What changes hands** is the ownership with the mover playing best minus the ownership
  after a pass, point by point. This is what the position is about, whatever the game did
  next.
- **Moving first is worth** the difference in lead between the two.
- **The game's move gave up** the lead after the best move minus the lead after it.

The page shows this as a green overlay on the game's board, with KataGo's moves and how
often players of each rank play each of them.

### 3. Which fight, and how it reads by itself (`ProblemExtractor.focus`, `LocalRead`)

A position can hold several fights, and a look at the whole board shows them by size:
KataGo's best move is in the biggest and so is its move after a pass, so a smaller fight
shows in neither. In `sample_games/2010-01-24-9_m138.sgf` Black's group on the left lives or
dies with who plays first there, and the game's move (A13) killed it. The whole-board look
has that group half alive whoever moves, because a fight at the top is worth more: cut by
what changes hands on the whole board, the problem came out as the top of the board.

The fight a position is taken to be about:

- the stones **the game's move gave up**: the mover's with the best move, the opponent's
  after the move the game went on with, when there are `fromgame.scan_min_stones` (4) of
  them. This is what the first detector went by, and what the `_m<n>` in a sample game's
  name marks;
- else the stones that **change hands with who moves first**. A move the opponent then
  failed to punish gave nothing up, and the stones are still there to take.

`fromgame.about=lost` or `first` asks for one of the two, `fromgame.at=<point>` for the
fight nearest a point. The other fights of the position are listed in a note.

That fight is then read **with both sides kept to it** (`LocalRead`): on the game's own
board, with its history, every point more than `fromgame.local_dist` (2) lines from the
fight's stones closed to both players for the whole search (KataGo's `avoidMoves`). Dead
stones next to the fight count as its stones, and the zone runs out to a board edge that is
within two lines: with the top two lines closed, three moves in the corner each came out as
saving the group, since White could not answer them there. Komi is set so that the fight
decides the game. Four searches at `fromgame.local_visits` (2000): one to balance komi, the
mover's best move in the zone, the position after it, and the position after a pass. In the
sample: A11, worth 37 points, eleven stones at stake.

What this reading cannot see is a way out. The zone's edge shuts in a chain that in the
game runs out past it. A chain that is at stake only in this reading, and on the whole board
is its own side's whoever moves first, is reported as getting out, and the group as **not
enclosed**: at move 132 of the Fox sample four white stones beside the nine that die get
away up the side.

### 4. Cutting the group in its enclosure (`EnclosedCut`)

The problem is a group, what lies inside with it, and the stones that shut it in: no area,
and no walls drawn around it. From the fight read by itself:

- **at stake**: the chains whose owner changes between the two readings. The side with the
  most of them is the defender, the other the attacker.
- **inside** (the pocket): those chains, their liberties, the empty points that change
  hands with them, and the points KataGo's own lines play on, each joined when it is next
  to the pocket. Next to, not near: White's connection at F15 in KataGo's line is on the far
  side of White's own wall.
- **inside stones**: a chain of the defender's that touches the pocket, along a line or
  over at most three empty points, and is not alive whoever moves first. Dead stones inside
  are part of the fight: the sample's answer starts by extending two of them. A stone that
  touches the pocket only at a corner is across the wall, and is left out. So is a chain
  that is only within reach over empty points and has living stones of its own side beside
  one of its liberties: it is the tail of a group outside. Taken in, its liberties would be
  the pocket's, the living stones beside them would touch "the group", and the group would
  be called not enclosed for a stone it has nothing to do with. The candidate from
  `2010-02-24-286` after move 166, which the user took and posted (site 62980), was turned
  away so when the search was run on its game again (2026-11-30): a point of KataGo's line
  on the top edge had joined the pocket that time, which put a half-dead white stone behind
  Black's wall (H16) within three points of it, and the living stone at G15 stands beside
  H16's liberty. With the rule three runs of three reach the check. Right beside the pocket
  such a chain is still the group's, and living stones beside it still mean the group is
  not shut in. None of the ten positions cut before changes by it.
- **the wall**: every stone of the attacker's within `fromgame.margin` (2) lines of the
  pocket. The rest of a wall stone's chain is not followed further (`fromgame.wall_reach`,
  0 lines more): followed two lines on, a cut had some twenty stones more at the wall's far
  side than the problem made by hand from the same position.
- **left out**: the defender's other stones nearby, which are listed. A chain of the
  defender's that touches the pocket and lives whatever happens there is reported, and the
  group as not enclosed.

The wall is then **made whole where it is open at a corner**. Two wall stones that touch
only diagonally across a stone of the defender's leave a point where the defender cuts with
an atari. In the game what stands behind that point decides whether the cut works; in the
cut nothing stands there. Such a point gets a stone of the attacker's, unless it is part of
the fight: in the pocket, next to a stone of the defender's, or a point where no stone could
be played. Where the game has a living stone of the defender's on such a point, the stone
is left out and the point left empty, with a note. In the sample: F15, G14 and G10. The
stones added are noted, and marked on the page with a green dot.

The wall is last **cleared of stones that only stand behind it** (`fromgame.trim_wall`).
Every stone within the margin comes along, so one that does nothing for the wall does too:
L12 at `2010-02-23-247`, behind K12, which the user called "super ugly and unnecessary".
The aim is not the fewest stones that would do. In the user's words there is "a balance
between making a clear problem without extra cutting points and having completely
unnecessary stones". So a stone of the game's on the wall's side stays when it

- touches the inside, a corner counting (within one point of it): the stone at a corner is
  what makes two wall stones one chain;
- touches an opening of the wall the same way (an empty point outside that is next to the
  inside): the stones round an opening are what bounds it;
- stands round a point of the wall's own that the defender cannot play at, which joins the
  stones round it as surely as a stone would. D9 at the first sample is all that keeps Black
  out of D10, between two stones of the wall;
- holds such stones together (without it they would be one chain no longer);
- or leaves its chain with fewer than `fromgame.trim_liberties` (4) liberties when it goes.

The inside here is the pocket and the empty points shut in with it. The stones the problem
was given (corner stones, stones put in by hand) are never left out. What goes is said in a
note. Held against the three problems the user made by hand from sample positions, this
leaves out ten stones, none of which the hand-made problems have (H11 at `2010-01-24-9`;
D15, D14, D13, D12, F8, N10 and S12 at `2010-01-24-91`; H7 and N11 at `2019-04-01-123`), and
keeps every stone of the game's that they have. A first version that went by touching the
inside alone left out five of theirs. At `2010-02-23-247` it leaves out L12 and nothing
else, at `2010-02-23-290` O13 and P11.

The rule goes by where a stone stands, and whether the problem reads the same without it
is for the check to find: when the cut does not read as the game does, it is checked again
with those stones back, and they stay when it reads better with them.

**Stones of the group's side that are no part of the problem** can be named
(`fromgame.without=L16,L15,...`; on the page `POST /api/without?stones=...`, for the game
that is open). A chain with one of them in it stays out of the inside, and the cut is made
again: the points and the wall stones that only it brought in go with it, by the rules
above. What takes such stones in is the rule that dead stones of the defender's near the
pocket are part of the fight, which is right when the answer uses them and wrong when they
lie beyond the wall. At `2010-02-23-31` after move 138 five dead black stones on the far side
of White's wall (L16, L15, M15, M13, O14) came in that way, with a dozen empty points round
them and eight white stones that enclosed nothing else; the user: "there are those few
black stones on the outside that don't seem relevant. Check if the problem holds if they
are removed". It held: 38 stones for 51, the same first moves on both boards at 4,000
visits. Taking the stones out with a click (or `take=`) does not do this: the points they
stood among stay inside, are tried at every turn of a tree and keep the frame away.
Named this way the cut comes out with one stone of the wall's own at L16, where two wall
stones met at a corner across a stone of the group; a black move there never works (read
after each of White's tries), and the problem was made without it, as the user had seen it.
Such stones are now found without being named, where they are dead whatever is played and
lie apart from the group (section 5c): those five are. Naming is for the rest.

No engine is asked for the cut itself, so every stone can be changed with a click: a stone
goes, a faint stone of the game comes in, an empty point gets a new stone.

### 5. Checking the cut (`CutCheck`)

Before any tree is made the cut is read on its own, its stones behind the validator's
fortress as the crawl reads the site's problems, and held against the fight as it reads on
the game's board:

- **the stones at stake** have to be the same;
- **the first moves** have to come out the same. KataGo's candidates on either board and
  the game's own move (`fromgame.try_moves`, 10) are each played on both and judged by what
  becomes of the stones at stake, between what a pass leaves of them (0) and what the best
  move does (1): a move works from 0.7 and fails up to 0.3. Every other empty point inside
  is tried on the problem's own board as well, so that the number of answers is known;
- **the result has to be plain**: stones at stake that are half one side's after the best
  move, or a ko taken in the first ten moves of KataGo's own line, are reported. That does
  not find every ko: on a board without ko threats a ko the solver takes first reads as
  life, which is what section 5b is for;
- **no second-best result that is a kind of success** (`Result.partial`): a first move that
  fails by the tree's own judge (it leaves the solver short of more stones at stake than
  `redo.status_stones`) and still ends with more than half of the group's own stones as
  the best move leaves them. At `2010-02-23-31` after move 138 Black's F19 saves all sixteen
  stones at stake and J16 ten of the group's fourteen, giving up four at the top. A tree
  was made (F19 easy, then a real question at White's J13), and the user turned the
  problem down: "there are alternate paths, like starting at J16, that live with the
  majority of the group. Even though they're not ideal, it's still a kind of life. These
  are sort of nebulous problems that I try to avoid". The check notes such a move, and the
  search passes the position over. A move that comes to a ko is not one of these: its
  stones hang, none of them is kept.
  **The same one move deeper is not a reason to pass a position over.** It can be asked
  (`CutCheck.deeper`, `cmd=game-solve tree=false probe=true deep=true`,
  `fromgame.search_deep_partial`, off): after each first move that works, KataGo's first
  `fromgame.partial_replies` (6) replies inside the problem, and after each of those the
  solver's first `fromgame.partial_answers` (5) moves, each read with the opponent to move.
  It was built after a second candidate was skipped (`2010-02-23-325` after move 172: White's
  P11 is the only first move, but after P11 and Black's P8 White has to play R8, and N12, O7
  and P7 there still save 11 of the 15 stones). Held against the problems the user had
  accepted it turns two of three away: at `2010-02-23-247`, which the user posted, White's
  D15 after E14 has to be answered at F16, and A18, G14 and A17 there live with 13 of the
  16 stones (read at 4,000 visits); at `2010-02-23-290` Q17 after T13 T10 keeps 9 of 12.
  A wrong second move that costs a tail is an ordinary wrong move in a problem; what the
  user named was another way to start ("alternate paths, like starting at J16").

The fortress keeps less room around a cut than around a problem of the site
(`GameFrame.room`). It leaves `redo.gap` (4) empty lines round the rectangle the stones lie
in, counts all of that for the side whose wall is round the group, fills the rest of the
board for both sides so that the score is near even, and lets komi make up the difference.
A group cut from a game with its enclosure fills a quarter of the board: with four lines
round it little is left to fill, and komi would have to make up 150 points and more, which
is as far as KataGo's komi goes. So the room is the most, from four lines down to one, that
the fill can balance to within `fromgame.frame_imbalance` (60) points, or failing that the
room it balances best.

| position | fill off balance with 4 lines | room taken | komi |
|---|---|---|---|
| `2010-02-23-247` after 118 | 186 | 2 lines, 56 off | -45.5 (was -138) |
| `2010-01-24-9_m138` | 141 | 3 lines, 59 off | -59 |
| `2019-04-01-123_m198` | 137 | 1 line, 27 off | -90.5 |
| `2010-01-24-91_m178` | 205 | 1 line, 141 off | 150, still at the limit |

All four read as before, and the first now agrees with the game's board on its second
first move too (F17, which the frame with komi at -138 had as failing). The last is a
problem of 70 stones: no room is small enough for it, and the fill's own estimate, which
counts empty points and not stones, is 50 to 90 points short of what KataGo finds for
cuts this size.

It ends in one of three verdicts:

- **same**: on its own the problem reads as it does on the game's board;
- **simpler**: the game's answer is the cut's answer, and moves that also work in the game
  do not on its own. The cut took away help from outside;
- **different**: another answer, other stones at stake, or an answer the game does not
  have.

The sample comes out **simpler**. A11 is the only one of the sixteen points tried that
works on its own, and A13, the game's move, fails on both boards. In the game A16, A17, B17
and B18 work as well: White's wall is open at F15 with Black's stones behind it, and White
has to mend it, so its answer to each of them is F15 or G14 and Black then plays A11. The
cut closes F15, as the hand-made version of this problem on the site does (goproblems
23839, which adds F15, G10 and a stone at B18).

What a wall stone is there for can be asked the same way, with the stone taken out (a
click on the page and "Check the cut", or `cmd=game-try take=`). In the sample the hand-made
problem has a stone at B18 that the cut lacks, and the cut has the game's D18 that the
hand-made problem lacks. With D18, A16 and B17 fail (White answers B10 and nothing in the
corner works: B17 is met at C16). With D18 taken out both work: White has to answer A16 at
A17, and Black then plays A11. B18 is what closes that in the hand-made version.

A first check is about a minute beside a running crawl: a dozen searches at
`fromgame.local_visits` and one at `fromgame.try_visits` (600) for each first move on each
board.

### 5a. Whether the site has it already (`SiteTwins`)

A problem the site has is not wanted a second time, and a tree takes twenty minutes. So
once the check has found the cut to be a problem (same or simpler, with a first move that
works) and before any tree, the cut is held against the site's problems.

The site's own test for a duplicate is a signature: the exact square of stones round the
correct first move, one, two and four lines out. It finds the identical position and
nothing else. The second problem made here, `2010-02-23-290` after move 50, shares no
signature with any problem two or four lines out, and is site problem 47714 all the same:
the same shape on the edge, the same first move, the same two answers. 47714 is on a 13x13
board, shows half the stones, and differs at two points of the 5x5 round the first move.

So the site only supplies the candidates, and they are judged here:

1. **Asking.** `POST /api/v2/problems/similar-percentage` (public, no key), with the cut's
   stones within `fromgame.twins_window` (4) lines of the first move and that move as the
   answer, once for each first move that works. It gives the problems that share the 3x3
   round the first move, the `fromgame.twins_limit` (30) with the largest share of matching
   stones. The whole cut is not sent: with its wall a cut has twice the stones of a site
   problem, and the site's share, which counts the stones of both, then puts the twin below
   problems that are not (47714 was ninth, at 53%, for the whole of problem 2).
2. **Laying over.** Each problem is read (`GET /api/v2/problems/<id>`, kept in
   `fromgame.twins_cache` and not asked for again) and laid over the cut at the first move,
   in the best of the eight ways a board turns and mirrors, the sides taken by who is to
   solve and not by color. Counted: how many of its stones are the cut's, as a share of the
   stones of the smaller of the two, and at how many points the 5x5 and the 9x9 round the
   first move differ, an edge of the board being a difference like any other.
3. **Reading its lines.** For a problem with at least `twins_answers_share` (0.7) of the
   stones shared and a 5x5 that differs at no more than `twins_answers_differ` (4) points,
   every correct line of its tree is played on the cut's own board, behind the fortress, and
   read at `twins_visits` (600) with the opponent to move: it works by what becomes of the
   stones at stake, as a first move does in the check. A line that ends on the opponent's
   move is read without that move. At most `twins_lines` (12) lines of a problem, for the
   `twins_read` (8) problems most alike round the first move.

A site problem is the cut's **twin** when every line read works and at least one of them
answers a move of the opponent's. It is called *this position* when it is the same position
besides (`twins_stones_share`, 0.9, of the stones shared, the 5x5 the same, the 9x9 at most
`twins_stones_wide`, 4, points off), and *solved the same way* when it is another. A site
problem of one move has no line to read, and is a twin only as the same position.

| position | stones | the site has | why |
|---|---|---|---|
| `2010-02-23-290` after 50 | 30 | **47714** (15 stones, 13x13), **18232** (16) | solved the same way: 12 of their stones are the cut's, the 5x5 differs at 2 and at 3 points; T13 T15 T14 and T13 T10 T11 work on the cut |
| `2010-01-24-9_m138` | 36 | **23839** (35) | this position: 34 stones shared, 5x5 and 9x9 the same, its three lines work |
| `2010-01-24-91_m178` | 73 | **23838** (70) | this position: 68 shared, 9x9 three points off, its line works |
| `2019-04-01-123_m198` | 80 | **23595** (77) | this position: all 77 shared, the 12 lines read work |
| `2010-02-23-247` after 118 | 45 | nothing | the nearest shares 11 of its 18 stones and differs at 10 points of the 5x5 |

The three samples are positions problems were made of by hand, which their games name:
finding those is the check working. Two things the same runs settled:

- **The stones alone do not make a twin.** Site problem 51713 has 23 of its 25 stones in
  the cut of `2010-01-24-9_m138`, the same 5x5 and a 9x9 three points off, which is as near
  as 23838 is to its cut. Not one of its five lines can be played on the cut: they go
  through points where the cut has stones. The first version of this called it the same
  position. Now the lines decide wherever a problem has any, and with the stone test
  switched off (`fromgame.twins_stones_share=2`) the lines alone still find 23839, 23838
  and 23595.
- **The stones at stake do not have to be there.** 47714 has 5 of the 12 stones at stake
  in problem 2: it shows the part of the group the fight is in and no more. A rule that the
  twin must have the cut's stones at stake turned 47714 away, and is not there; the count
  is shown.

Where it shows: the page says "On the site already" under the check's verdict, with a link
to the problem, or names the nearest problems when there is no twin; `cmd=game-solve
tree=false probe=true` prints it after the check, and `cmd=game-twins` lists every problem
looked at; a tree made all the same (`cmd=game-solve`, or the page) has it as its first
note; a search passes the cut over (below). The site part is about five seconds when the
thirty problems are read for the first time, and each line read a second or two: 17 s for
problem 2, with eight problems' lines read.

What it does not see:

- a twin whose 3x3 round the first move differs, or whose author gave another first move:
  the site does not offer it;
- more than its own lines. The lines are read one way, the site problem's on the cut. A
  cut with answers or tries the site's problem lacks is still its twin (problem 2 has a
  line through the thin wall at the top that 47714 has no stones for), and so is a large
  cut that holds a small problem's shape and solution;
- a site that cannot be reached: the check then says it was not asked, and the cut stays
  what it was.

### 5b. With the opponent winning every ko (`CutCheck.levels`)

KataGo reads a cut on a board without ko threats. A ko the solver captures first is a ko
won there: the solver connects it on the next move, and the stones come out alive at any
number of visits. On goproblems a result is clean only when the solver reaches it with the
opponent winning every ko, and a problem made from a game is to have no ko in it. So the
check's own readings cannot say that a first move works, only that it works or is a ko.

The candidate cut from `2010-02-24-250` after move 58 showed it. Black lives with F17 at
4,000 visits on both boards, and every other first move loses all eight stones. Shown the
board, the user wrote: "i think this leads to ko after F17, E16". It does. After E16 only
F19 holds; then E18 E17 H19 C19 E19 G19 F18, and Black has to capture at J19, which is a
ko. Taken back at H19, F19 and G19 are in atari and the group is dead. The capture is the
eleventh move of KataGo's line, past the ten the check looks for a ko in, and no reading on
the way is anything but firm.

So once a check has found the cut to be a problem, and after the twins, each first move that
works is given to the validator's level classifier (`autoprob.validate.Levels`, which is the
judging of `cmd=levels`): the cut is isolated as a problem of the site is, every answer near
the stones is played, and the lines are walked out with one side and then the other winning
every ko (`RegimeWalker`). A first move that is not clean is no answer. With none left the
check says so ("no first move works with the opponent winning every ko"), the page shows
the line, and a search passes the position over (record version 6).

| position | first move | level | |
|---|---|---|---|
| `2010-02-24-250` after 58 | F17 | **ko** | the answer is E16; 50 s |
| `2010-02-23-247` after 118 with White at F18 and B14 (site 62973) | E14 | **ko** | the answer is F16; 365 s |
| the same with White at G18 for F18 | E14 | clean | 113 s |
| the same with neither (B14 alone) | E14 | clean | 117 s |
| the move-196 sample (site 62974) | D2, E4 | clean | 176 s and 111 s |
| `2010-02-23-290` after 50 | T13 | clean | 49 s |
| `2010-02-23-31` after 138 | F19 | clean | 51 s |
| `2010-02-24-286` after 166, the 52-stone cut | N14 | clean | 86 s, behind the cut's own frame (below) |

**The first problem made here was a ko, through a stone added to it.** In the game the wall
has a gap at F17, with F18 empty behind it. Black's F17 worked there through that gap and
saved part of the group on the cut, a distraction the user wanted gone ("add a white stone
at g18 and see if that helps"). Read then, G18 left F17 half working and a stone at F18 made
it fail outright, so the problem got F18, and later B14. With White at F18 a black stone at
F17 has one liberty. So after E14 White throws in at F16, which puts G16 in atari; Black's
connection at G15 loses everything (4,000 visits), the capture at F17 is all that holds,
and it is a ko: taken back at F16, G16 is in atari again and no move holds. The tree has
A18 as White's only answer to E14. With White at G18 instead the stone at F17 has two
liberties, the capture is no ko, and on the board the problem is read on now (with B14, and
the frame's room as it has been since) F17 fails outright as a first move: E14 is the only
first move and clean. A black stone added at F16 beside the stone at F18 mends it too.

The lesson for a wall stone: a stone that closes a gap also takes a liberty from whatever
the solver captures beside it. A wall stone put into a problem is to be read with the
opponent winning every ko before it is kept.

**The reading is done behind the frame the cut itself is read behind** (since 2026-11-30).
The classifier isolates a problem as the validator does, with four lines of room round it,
and a large cut cannot be balanced with those (section 5). The 52-stone cut from
`2010-02-24-286` after move 166 would take a komi of 232; KataGo's stops at 150. Its first
move was called clean (115 s) on a board Black had won by eighty points whatever became of
the group, and a side that far ahead need not find the answer that makes a ko. So
`CutCheck.levels` now gives the classifier the room the cut's own frame keeps
(`GameFrame.room`: one line here, komi 103.5). N14 is clean there too. The readings in the
table above it were made with four lines of room, and none of those stood at the limit (the
largest komi was the first problem's 138).

**A finished tree can be read the same way, move by move**, and the tree made from that
candidate was (2026-11-30): the tree's sgf as the problem, each move it accepts as a case of
`cmd=levels` at its position, and `redo.gap=1` for the frame's room. It has 16 accepted
moves at its 10 solver's turns, and every one came out clean, 37 to 114 s a move and a
quarter of an hour in all. That is done by hand so far: the tree's own making does not ask
it.

What this does not cover is in the known gaps: only the first moves are read this way by
the tool itself.

### 5c. Leaving out what is no part of the problem (`Clutter`, `CutCheck.tidy`)

The cut takes in every chain of the group's side that lies within reach of the pocket and
is not alive (section 4), because dead stones beside a group are often what its life turns
on. It goes by where a chain lies, so it also takes in dead stones that only lie near, each
with its liberties and with the wall stones round it. At `2010-02-24-286` after move 166
(White to live in the middle with N14) two such clumps came in: four white stones in atari
behind Black's wall on the left with a fifth below them, and four behind the wall on the
right. With the black stones round them they were 20 of the cut's 72 stones. The user:
"There are two clumps of white stones that aren't connected to the middle and that are both
dead in every correct and incorrect variation, so they're not part of the problem. They
just add clutter."

Once a check has found the cut to be a problem, the group's own stones that are not at
stake are taken as clumps (chains with a liberty in common are one clump). A clump is
proposed for leaving out when it is both

- **dead whatever is played first**: the other side's (`fromgame.clutter_dead`, 0.7 of each
  stone on average) in every look the check took at the cut on its own, which is after the
  best move, after a pass and after every first move it tried, the opponent to move in
  each. The readings on the game's board will not do for this. There the clump on the left
  is half alive: it can run to white stones below, which the cut leaves out;
- **apart from the group**, which is all of:
  - it has no liberty in common with a stone at stake. A clump one point from the group is
    a move away from joining it, and that move is the solver's to try;
  - it does not lie against a stone at stake of the other side's;
  - none of its stones lies among the stones at stake: inside the rectangle round the
    group's own stones at stake;
  - no first move that works is played on one of its liberties;
  - none of its liberties changes hands between the looks (`fromgame.clutter_swing`), and no
    chain of the other side beside it is less than safe in all of them
    (`fromgame.clutter_safe`).

What is proposed is then tried. The cut is made again without those chains, as
`fromgame.without` makes it: the points and the wall stones that only they brought in go
too, and the wall is made whole and trimmed again. It is checked again, and takes the
place of the first cut when it reads as the first did (as much the game's problem, the
same first moves working, a result as plain, no second-best move that was not there) and
has fewer stones. Otherwise the stones stay, and a note says why. Several clumps are tried
at once, and one at a time when that fails. A cut that is no problem as it stands is left
alone: there is nothing to hold a smaller one against.

Held against the ten positions cut so far (every look came from the cache):

| position | clump | what the rule does |
|---|---|---|
| `2010-02-24-286` after 166 | H11 J11 K11 K10 L9; R15 R16 R17 R18 | both left out: 72 stones to 52. N14 is still the only first move that works (O12 and the 26 other points inside fail), it is clean with Black winning every ko, and the site does not have it |
| the same | Q12 Q11 R11 R10 S9 S8 | stays: it shares P12 and Q13 with the group |
| `2010-02-23-31` after 138 | L16 L15 M15 M13; O14 | left out: 51 stones to 39. These are the five the user had named by hand |
| `2010-01-24-9` after 138 | B11 C11 | stay: among the stones at stake, and the answer A11 is played against them |
| `2010-01-24-91` after 178 | K16 K15 | stay: among the stones at stake |
| `2010-02-23-325` after 172 | N10 O10 N9 O8 | stay: among the stones at stake |
| 247, 290, 250, the move-196 sample, `2019-04-01-123` | none | |

**The second check is what the rule rests on**, and the first three tests do not replace
it. Ownership cannot see what a dead stone is there for. B11 and C11 at `2010-01-24-9` are
dead in every look, the answer included (A11 extends them as a sacrifice), with every
point and stone round them settled; without them A11 is no answer and no stone is at stake.
The four at `2010-02-23-325` are dead in every look beside black stones that are safe in
every look, and they are what takes those stones' liberties: without them 26 first moves
work. Both cuts were checked without their clump to see, and neither is the game's problem.

**The second check is not enough alone either.** K16 and K15 at `2010-01-24-91` lie in the
middle of White's group, shut in by the black stones that cut through it. Without them
the cut reads the same (M16 the only first move), with a black stone put on K15 to mend
the wall: two of the game's stones out and one of the tool's own in, for a problem no
smaller and no clearer. The problem the user made by hand from that position has both. That
is what "among the stones at stake" is for.

**A clump one point from the group stays even where the problem reads the same without
it.** The third clump at 286 is dead in every look too, and without it the first moves
come out the same (38 stones, read 2026-11-30). But KataGo's line after N14 starts on its
liberties (P12, Q13), and White's own Q13 joins it: it is where the problem's wrong lines
go.

It costs a second check, a minute or two beside a crawl, for a cut that passes the first
and has such a clump. On the page it is done when a position is first cut. The stones left
out show as faint stones of the game, a note names them, an empty `POST /api/without?stones=`
puts them back, and "Check the cut" checks the cut as it stands. `cmd=game-solve` (for a
tree, or with `probe=true`), `cmd=game-try` and `cmd=game-twins` work on the cut as tidied
and print the cut as it was first made; `fromgame.tidy=false` leaves it as made.

### 6. The other cut: an area with walls (`fromgame.cut=walls`)

A group that is not enclosed has chains of both colors running out of the picture, and no
ring of stones to be its wall. For that the cut is an area of the board, with walls taken
from the game around it. This was the first way built, on the Fox sample (a poor source, as
it turned out: part of the white group there gets out), and it is kept behind
`fromgame.cut=walls`. Sections 6a to 6c describe it.

#### 6a. The area (`ProblemExtractor`)

A stone changes hands when its ownership moves by `fromgame.stone_swing` (1.0 of 2) with
who moves first, an empty point by `fromgame.point_swing` (0.7). Those points are grouped
(two belong together when no more than two apart), and the group with the most stones is
the **core**. Every stone of a chain with a stone in the core is **at stake**.

The problem's **area** is the rectangle around the core with `fromgame.margin` (2) lines of
room, out to an edge of the board within two lines. Then:

- **It takes in KataGo's own lines.** The first `fromgame.reach_moves` (6) moves of the
  best line from the position, and of the opponent's line after a pass, each with a line of
  room, for as long as the line stays within `fromgame.reach_dist` (3) lines of the area:
  its first move further off is a move elsewhere. In the sample KataGo answers D6 at C10,
  which takes the area from row 8 to row 11 before any tree is made.
- **Each open side moves out to where the game is settled**, by `fromgame.settle_lines`
  (3) at most. The side's wall will stand on a line of the game, and a line that runs
  through a fight would make a wall of both colors turn about. `ProblemFrame.roughness`
  measures a line: how unsure the game is of its points, how often the color changes along
  it, and how many stretches are too short to stand.

The problem shows every stone of the game in the area. No engine is asked, so the room can
be changed with a click, and so can single stones: a stone the problem shows goes, a faint
stone of the game comes in, an empty point gets a new stone, and a click beyond the walls
widens the area to there.

Once a tree is made on the game's board the area is **widened** to wherever its lines
went, with a note.

#### 6b. The walls (`ProblemFrame`)

A cut from a game has chains of both colors running out of it. The game says which of them
are safe out there, and the picture has to say it too: the validator's fortress walls a
problem in with one color, and behind it the chains of the other color have nothing behind
them. (Read that way, the first cut of the sample had three white stones at its top edge
at stake instead of the corner.)

So the cut gets its **walls** from the game. On the first line outside the area every point
takes a stone of whoever owned it in the game, from the ownership of the position looked
at in depth (the mover playing best and the mover passing, which agree away from the
fight):

- a stone of the game that is not dead stays (`fromgame.wall_dead`, 0.3);
- a point clearly one side's gets that side's stone, in place of a dead stone too
  (`fromgame.wall_clear`, 0.5);
- a point the game leaves open goes to the attacker, as the outside of a problem does, and
  a note lists those points.

The walls are **drawn with the problem and saved in its sgf**. They are the game's verdict
on the outside, one line thick, and they tell whoever solves the problem which stones at
its edge are safe. On the page they carry a small square; a click on one changes its color.

Behind the walls stands the **frame**, which is only there for KataGo and is not saved:
every point belongs to the wall point straight in from it, solid but for two eyes behind
each stretch of wall, so that every stretch is alive whatever happens in the problem and
there is nowhere to play outside it. A stretch of one or two points that holds living
stones of the game also takes the room behind the wall point on either side of it; a
stretch with no room for two eyes even so is given to the other side, with a note. When one
side ends up more than `fromgame.frame_lopsided` (60) points ahead on the board, the far
part of its share goes to the other, so that komi can still balance the problem.

#### 6c. The board it is read on (`GameFrame`)

The validator's machinery reads an `IsolatedProblem`: the problem's stones, the stones
around them that only frame it, a komi that makes the problem decide the game, and the
stones at stake.

- **Enclosed** (the default for a group cut in its enclosure): the problem's stones behind
  the validator's fortress, with what people play asked on the game's board.
- **On its own** (the default for an area with walls): the problem's stones, its walls and
  the frame behind them. This is the problem as it is drawn and saved.
- **On the game's board**: the board is the game's, and every stone the problem does not
  show is the frame. Moves are looked for near the problem's stones only; komi is balanced
  on the best local move.
- **Behind the validator's fortress** (`frame=fortress`, command line only): the problem
  as drawn, isolated as the crawl isolates the site's problems.

**The problem on its own has to be the game's.** A wall makes the stones it runs through
safe for good. Where the game had them thin, that changes the fight beside them: in the
sample the first cut ran its top wall along row 12, where Black has two stones with two
liberties and the game leaves two points open; with a solid black wall there, four more
white stones were at stake and E6 and F3 killed as well as D6. So before a tree is made
the stones at stake on its own are held against the game's:

- stones **beside the fight** that differ (at stake on its own and not in the game, or the
  other way) move the nearest side of the area out, to the best of the next few lines, and
  the problem is looked at again, `fromgame.agree_tries` (2) times at most. A line is rated
  as before, and now also by the thin chains its wall would bend
  (`fromgame.wall_thin_cost`). The cut that differed least is kept. Each look is four
  searches, about half a minute beside a running crawl.
- stones **away from the fight** that change hands only on its own are noted and left out
  of what the problem is about. A closed board has nothing else to play, so whatever the
  game left lying (a group dead but for a liberty somebody would have to fill) is taken up
  there by whoever moves first.

"Check the other way" then reads the tree's first moves on the other board, the game's
when the tree was read on the problem alone. In the sample all six come out the same on
the game's board, and behind the validator's fortress too
(`fromgame.check_frame=fortress`).

**What people play is asked on the game's board**, whichever board the problem is read on
(`IsolatedProblem.humanRoot`, which `DecisionFeatureExtractor` and `HumanPlay` follow). The
walls and the frame are nothing the human policy net has seen: on the first tree made
behind walls the "natural" wrong moves were J5, J4 and J1, which nobody plays in the real
position, and the ones people do try (F3, F1, E6) were missing.

### 7. The correct tree

`SolutionPathGenerator`, the validator's, with one addition (`addSolverMove`, which puts a
move into a finished tree: section 8a) and these settings:

- **How much is read** comes in three depths:

  | depth | visits | root | pass test | line length | decisions | every point near the stakes |
  |---|---|---|---|---|---|---|
  | quick | 500 | 1200 | 300 | 7 | 14 | no |
  | normal | 800 | 2000 | 500 | 9 | 28 | no |
  | thorough | 1000 | 2000 | 1000 | 13 | 60 | yes (`redo.scan_dist=2`) |

- **Where a line ends** is as review ended the lines of the crawl's suggestions
  ([missing-variations.md](missing-variations.md)): `redo.many_work_ends`,
  `redo.routine_summed`, `redo.min_human_try=0.1` and `redo.prepared_goes_on` are on. A
  single last try is still shown (`redo.routine_min_tries` stays 2). For a group that lives
  inside, `redo.outside_owner` is set.
- **But never after a single move while anything can follow it** (`redo.first_goes_on`, a
  new setting of the validator's generator, off for its own lines). The rules above ended
  the first tree made for the sample game at move 196 on its first move: after Black's D2
  White has three tries, and most players find an answer to each (88% to the atari at E2,
  the move the game had), so D2 was right at once, though after D2 E2 the captures at G1
  and D4 both fail. The user chose the tree that goes on, and wrote: "we almost never want
  to end a problem after a single move. That should be an absolute last resort if we can't
  make any follow-ups. Ending after a second move can be fine, however." So after every
  correct first move the opponent's try goes in with the solver's answers to it
  (`ChoiceRule.afterFirst`): a real try if there is one, however routine its answer, and
  where there is none any move that still threatens. Such a try is not taken back for
  being answered by many moves when nothing else is left to show; each move that answers
  it then ends its line. From the solver's second move on the lines end as above. A line
  stays one move long only when nothing the opponent plays threatens anything, and a note
  on the tree says so. Raising `redo.routine_human_answer` does not do this: at 0.9 it
  gave the same D2 line here and took another line to the move cap.
- **No limit on the moves a turn looks at**: every move KataGo's search has is listed and
  every plausible one measured (`redo.katago_candidates=0`, `redo.solver_candidates=0`; the
  validator lists five and measures six).
- **The human policy is kept to the problem** (`redo.human_local`, a new setting of
  `DecisionFeatureExtractor`, off for the validator's own work). It is asked on the game's
  board, and on a real board most of what people play is elsewhere: at move 132 a 5 kyu
  plays D6 one time in a thousand, because four times in five he plays on the other side.
  Unscaled, every answer looks like one nobody finds and every line goes on.

Any `redo.*` setting can be set for these trees alone as `fromgame.redo.<name>`, which goes
before the depth's.

### 8. The wrong moves (`RefutationGenerator`, `HumanPlay`)

At every position of the correct tree where the solver is to play, the moves people try
there that fail go into the tree, each with KataGo's answer:

- at the **first move**, every move that any rank from 20k to 9d plays at least
  `fromgame.wrong_min_human_first` (0.01) of the time *in the problem*
  (`fromgame.wrong_ranks_first`), however many there are. The bar was a tenth, for 10k, 5k
  and 1d, and the first tree made had three wrong first moves; two that were missed are
  played 8.5% and 1.3% of the time at 10k. A solver who tries a move the tree lacks is
  turned away with no answer, and the first move is where everyone tries something;
- at a later move, moves that at least `fromgame.wrong_min_human` (0.05) of what a rank
  plays in the problem is, for any of `fromgame.wrong_ranks` (10k, 5k, 1d);
- at the first move, KataGo's own first guesses too (`fromgame.wrong_min_prior`, 0.10);
- at the first move, **the answer's own moves** (`fromgame.wrong_own_first`): every point
  the solver plays somewhere in the correct tree, tried first, whoever plays it there. A
  solver who has seen the shape and not the order plays one of them too soon, and the human
  policy hardly knows such a move. At the first problem made G14 is the solver's second move
  in half the correct lines (E14 A18 G14) and fails when played first (White E14); no rank
  plays it there more than 0.5% of the time, so the bar left it out, and the user asked "how
  come we didn't add G14 as a first wrong move?". Four such moves were missing there (G14,
  F16, D15, G13), and two on the points the wall shuts in (F11, G11). They are asked again
  after every round of lines put into the correct tree, which bring moves of their own;
- the move the game was played on with, when it is in the problem.

"In the problem" is near a stone at stake, near a move already played in the line, or a
point the solver plays somewhere in the correct tree (the same moves in another order are
the first thing anyone tries). It is not "near any stone the problem shows": a cut from a
game has stones of other fights at its edges.

For a group cut in its enclosure "in the problem" is also inside the enclosure
(`HumanPlay.within`): on the game's board the nets have moves on the far side of the wall,
and one of them went into a tree as a wrong first move.

A move goes in only if the validator's `StatusJudge` reads it as failing.
`fromgame.wrong_max_later` (3) limits how many go in at a later position, and
`fromgame.wrong_max_first` at the first (0: no limit).

**How far a wrong line goes** (`RefutationGenerator.goOn`). Every wrong move gets KataGo's
answer. After that answer the solver goes on with the moves that

- people play there: at least `fromgame.wrong_min_continue` of what the human policy has
  for 10k, 5k or 1d in the problem (0.10 at the solver's second move of the line, 0.15 at
  the third, 0.40 from the fourth), `fromgame.wrong_tries` (3) a turn at most;
- fail, by the same reading as any wrong move;
- and that the opponent has to answer: with the opponent passing after it, the problem
  would be solved after all, or `fromgame.wrong_threat_stones` (4) of the stones at stake
  would turn from the opponent's to more the solver's than not. That is one more reading,
  of the position after the move and a pass.

Each such move gets its answer and the same is asked after that answer, for
`fromgame.wrong_depth` (3) more of the solver's moves, eight moves a line at most, and
`fromgame.wrong_branch` (16) moves under one wrong move. The line ends on an answer after
which the solver has no such move. This holds at every wrong move of the tree, the ones
deep in it too. Two ends of another kind: a line stops where the opponent has just taken a
ko (what follows is a fight over it on a board without threats), and a try that takes a ko
is left out.

**Past the solver's second move of a line, the answer has to be one a solver could miss**
(`fromgame.wrong_routine_from`, 2). The second move is answered whenever it is a threat:
wrong move, answer, the next try, its answer is what the user's own problems nearly always
have. A third or fourth is followed only when its answer is not routine, by the validator's
own measure of that (`ChoiceRule.routineEnd`, which ends a correct line on such a try after
the user's "variations going on too long" and "trivial ataris at the end"): KataGo's policy
is at least `redo.routine_answer_prior` (0.8) on the answers that hold and players of each
of the three ranks play one of them at least `redo.routine_human_answer` (0.8) of the time.
Without this a group with room to struggle in gave lines that ran to the limit: at
`2010-02-24-286` (13 stones at stake) 11 of the 36 wrong lines were eight moves long and 9
six, each move a real threat with an answer anyone finds.

The test is the old path creator's: a move over its policy bar for the depth that the
opponent cannot pass on. What differs is whose moves they are (the human policy's, not
KataGo's), what is counted (the stones at stake, not every stone on the board), and the
routine answers past the second move.

What it gives, on the two trees remade with it (2026-11-30; correct lines, wrong moves and
their first answers the same as before in both):

| tree | wrong lines | of 2 moves | of 4 | of 6 | of 8 | moves on wrong lines, before and after |
|---|---|---|---|---|---|---|
| `2010-02-24-324`, 28 stones | 8 | 2 | 5 | 1 | 0 | 16, 40 |
| `2010-02-24-286`, 52 stones | 36 | 3 | 24 | 6 | 3 | 72, 200 |
| the user's eight problems | 83 | 40 | 36 | 4 | 3 | |

Fewer lines of two moves than the user's problems have, and more of six: nearly every wrong
move leaves the solver a natural try that has to be answered. Shown the remade tree of
`2010-02-24-324` to step through, and these counts, the user said to keep the lines as they
are ("Yes, keep them", 2026-12-01), and that tree took the place of the old one in
`output/2010-02-24-324_p194.sgf`. The time it takes was not
measured clean (the runs that made these trees were partly replayed from the cache). What
was counted: at 286 the lines read 201 tries, and for each one KataGo answers a second
position after a pass, 64 to 177 of those, at the tree's visits; an earlier run of the same
tree put 447 new readings in the cache in 732 s, 1.6 s each. So seven to ten minutes on a
tree that took thirty. At 324 the first run, with no test of routine answers and so more
to read, took 186 s on a tree that took seven and a half minutes. Reading the lines of a
level side by side (`goOn`) did not make it faster on the one card: the engine is the
limit, not the waiting.

Until 2026-11-30 the rule read "after a wrong first move the solver's most natural way on is
answered once more, unless the result is plain already", plain being the solver's hold on
the deciding stone below -0.8 by KataGo's reading. After the answer KataGo picks that hold
is -0.99 or -1.00 every time (all 22 wrong first moves of the trees made from
`2010-02-24-286` and `2010-02-24-324`), so no line ever went on: the 130 wrong moves of the
six trees made by then each had their answer and nothing after it, the three problems on
the site among them. The user saw it: "it looks like it's only ever one move and one
response, compared to my original code". Eight of the user's own problems on the site
(23594 and 23604 with the old extractor's tag, 23595, 23820, 23827, 23838, 23839 and 58086
finished by hand) have 83 wrong lines: 40 of two moves, 36 of four, 4 of six and 3 of
eight, with up to 16 moves under one wrong first move. What a solver can still try is the
measure of a plain result, not what KataGo knows.

A try on a wrong line that does not fail at all is read again at `fromgame.added_visits`,
and when it still does not fail it is left out and a note starting `CHECK:` names it: the
answer before it is then no refutation, or one of the readings is short. Nothing acts on
that note but whoever reads it.

### 8a. No valid answer may be missing

A move that works and is not in the tree is marked wrong on the site. The user, of a tree
that lacked one: "we should never ever miss valid solutions". So at every solver's turn of
the correct tree **every legal point of the problem is tried**: played, and the position
after it read at the tree's visits with the opponent to move (`fromgame.every_point`). For a
group cut in its enclosure these are the points inside it, 14 to 22 a turn at
`2010-02-23-247`. Who would play the move does not come into it. What does not fail goes into
the correct tree with its line (`ProblemBuilder.working`,
`SolutionPathGenerator.addSolverMove`), the turns of that line have every point tried in
their turn, and so on until no turn of the tree has a point left untried. No count of
rounds, of moves a turn or of moves in all stops that.

The correct tree's generator cannot be left to find these moves. It leaves working moves out
in five ways, and that one problem showed four of them:

- it drops a move when KataGo's line after it fights a ko and another move's does not
  (`ChoiceRule.chooseSolver`). The ko was one in the corner that nobody needs. This dropped
  G14 after E14 A18 F16 D15, KataGo's own first choice there (76% of its policy), from the
  first tree shown, and A17 after E14 A18, as good in points as the move chosen, from the
  second;
- it drops a move whose point the opponent holds after the best move, as one played outside
  (`redo.outside_owner`). Two moves that are miai for an eye each give the other's point
  away (F12 and D15 after E14 A18 G14 G12 F16 F13), and a throw-in is played on a point the
  opponent then takes (A17 at seven turns);
- it lists KataGo's first five moves and measures six candidates a turn. For these trees
  both limits are off (`redo.katago_candidates=0`, the first a new setting of
  `DecisionFeatureExtractor`, and `redo.solver_candidates=0`);
- it measures a move only when KataGo or the human policy rates it, and a move as good as
  the best can have next to none of either: nobody plays that A17;
- and the wrong moves' pass used to read three tries a turn after the first move. It reads
  them all now, and `fromgame.wrong_max_later` only limits how many go in as wrong.

A reading that is neither a success nor a plain failure (the solver's hold on the deciding
stone not yet `fromgame.wrong_plain` gone) is one KataGo has not settled: the position is
read again at `fromgame.added_visits` and that reading counts.

**Shut in with the inside points.** The cut's inside set is grown from the stones at stake
over the points that change hands and the points of KataGo's lines, and an empty point
neither does can still be one a move is played at. At `2010-02-23-247` F11 and G11 lie under
the inside points F12 and G12 with White's wall on their other three sides: White's stones
that come in at F12 or G12 are joined to the wall through them, Black's G11 cuts one off, and
after E14 A18 G14 G12 F12 F17 it is a move that works. An empty region of at most
`fromgame.shut_in_points` (6) points that touches the inside and reaches no stone of the
frame's fill counts as part of the problem (`HumanPlay.shutIn`): its points are tried with
the rest, and a note names them.

**Outside the wall.** For an enclosed group "every legal point" is every point inside the
enclosure, and those shut in with them. The points round the wall (`HumanPlay.nearPoints`: within two lines of a stone of
the problem, where KataGo itself may play) are **not** tried at a solver's turn unless
`fromgame.every_point_near` gives the visits of a quick look for them (50 will do), after
which one that does not fail plainly is read in full. There are three times as many of them
as points inside, nearly every one is a move the opponent need not answer, and one that does
not fail means the wall can be attacked from outside, which is the cut's fault and is mended
with a stone, as the user mended the first problem with F18. Such moves are listed under
"THE WALL IS NOT TIGHT" and go into the tree only with `fromgame.every_point_near_in`.

Tried on both problems made so far: at `2010-02-23-247` it took 27 minutes more (2481 quick
looks) and listed 28 moves, all of them on the liberties of White's three stones on the left
edge (A15, B14, A14, A13 at most turns; G11 once), read once and not against White's answers;
at `2010-02-23-290` it listed eight, six of them after T13 T15 (Q18, R18, S18, S17, T17, T16:
White's wall has three liberties at the top right, two of them outside). Put into the tree
there, each brought lines of its own played outside the wall, and the tree was still growing
after half an hour.

Asked which it should be, the user said to try a wall stone (2026-11-27), so that is what is
done with such moves: a stone that takes them away is tried, the cut is checked again, and
the mended problem is written beside the problem's file, not over it, for the user to take
or leave. B14 below they kept ("Keep B14"), and it is in the problem's file now.

- `2010-02-23-247`, a white stone at **B14**, which joins White's three stones on the left
  edge to the wall under them. E14 is still the only first move (22 points inside tried) and
  the cut reads as on the game's board. A15, A14 and A13 fail at every turn, the C14
  exchange (which White answered at B14) is gone, A17 still works. The outside look finds
  nothing more once F11 and G11 count as shut in. The tree has 19 correct lines where the
  unmended one has 43, and was made fresh in 24 minutes, the outside look included (in 20
  once L12 was left out, section 4: the same 19 lines).
- `2010-02-23-290`, white stones at **Q18** and **S17**, or either alone. The wall is tight
  with any of the three, and the problem is then T13 and nothing more: after it White's
  tries (T15, T10) each have one obvious answer, so the tree ends on the first move
  (`DIFF[27k]`, where the unmended problem has two lines and 17k). What made the longer
  lines was the thin wall.

After an answer of the opponent's that no move in the problem holds against, the points
round it are looked at all the same (`fromgame.back_near`), before the answer counts as a
refutation.

### 8b. Every correct move is read with the answers to it

The judge passes a move once KataGo gives the solver the stones more likely than not, on one
search of the position after it. That search follows the answers its policy rates, and a
move can have an answer it never looks at. So before a move goes into the correct tree it
gets a deeper look (`RefutationGenerator.shaky`, `look`):

- the position after it is read at `fromgame.added_visits` (4000);
- each of the opponent's `fromgame.added_replies` (6) likeliest answers, and the move each
  search of the position went on with, is played and read by itself at the tree's visits,
  wherever KataGo plays it (White's answers at `2010-02-23-290` are on the wall's outside
  liberties);
- an answer the solver's turn after it reads as a firm success (the hold on the deciding
  stone at least `fromgame.added_firm`, 0.8) is no refutation;
- any other answer is one only when **none of the solver's moves after it holds**: every
  legal point there is played and read with the opponent to move (`back`).

That last step is there because a search with the solver to move does not say whether the
solver lives. The board's score is balanced to a point by the frame's komi, an answer that
costs the solver a point or two leaves it behind, and KataGo then plays to win the game, not
to keep the stones. After E14 F12 at `2010-02-23-247` Black lives plainly with F16 or with
F13 (each read at 12000 visits), and searches of 4000 and of 12000 visits with Black to move
went for a ko at F16 and F17 instead and showed six stones lost: a look that trusted them
had E14, the problem's answer, down as refuted, and A17 after E14 A18 as well. With the
opponent to move, what KataGo wants and what tests the solver are the same thing.

A **ko** is named as one: a solver's move that takes a ko does not count as holding, since
it keeps the stones only while the ko is won, and on a board with few threats KataGo's count
of who wins it goes either way (G13 after E14 A18 G14 G12: after White's F16, 800 visits had
Black failing, one search of 4000 had it firmly alive and another had six stones lost; the
only move of sixteen that keeps them is F17, which takes the ko).

What the look comes to:

- **it holds**: the move goes in, whatever it costs in points against the best one. The
  measure is the judge's, what the problem asks, and a move that lives is an answer to
  "live" however small it lives;
- **an answer refutes it** (no move holds after it, or only a ko): it goes in as a wrong
  move with that answer;
- **neither** (readings that stay short of firm, or no time): it is listed, and the tree is
  not complete while there is one.

**The moves the generator chose itself get the same look** (`fromgame.hold_own`), from the
first move down. It takes a move on that one search and follows it with the answer that
tests the solver most, which is not the answer that refutes it. One the look refutes comes
out of the correct tree and goes in as wrong. A turn that is left without a move has every
point tried first; if none works, the opponent's move before it is the answer to the solver's
move before that, which is wrong for it, and so on up. At `2010-02-23-247` this took out
nothing the generator chose at first, and one move put in afterwards: A19 after E14 A18 G14
G12 held against White's answers one move deep and went in, then F12 four moves down its
line failed to E12, no other point worked at that turn or at the one above it, and A19 came
out again with White's B19 as its answer. At `2010-02-23-290` it took out one of the
generator's own: Q17 after T13 T15, where White's T14 leaves Black a seki at best.

### 8c. How far a line goes has a limit; which moves are in has none

A harmless exchange (a throw-in the opponent takes) works at nearly every turn, each one
doubles the lines under it, and a tree made with no limit was still growing after an hour.
So the lines of the moves put in share `fromgame.added_decisions` (30) decisions past the
tree as its generator made it, the moves at the earliest turns first. A move put in once
they are spent ends its line where it stands, marked right, and is listed with the lines cut
short. A limit may stop a line going deeper; it never keeps a move out.

A note says how far all this got: "every legal point of the problem (14 to 22 a turn) was
tried at each of the 26 solver's turns of the correct tree". Where the tree's time
(`fromgame.max_minutes`) ran out first, or a move is left open, the note starts
`NOT COMPLETE` and says what is missing, and the page says so above the tree
(`Built.complete`).

At `2010-02-23-247` (with F18, before B14) the tree went from 13 correct lines to 43: 33
moves went in (A17 at ten turns, C14 and A19 at some, G11 at one, and the moves the
generator's rules dropped), seven that passed one reading went in as wrong with the answer
that refutes them, and none is left open.

**What it costs.** Positions are asked of KataGo eight at a time (`fromgame.read_together`;
its config has to give it the threads), and everything is kept by position, so the same
exchange played earlier or later in a line is read once. The tree of `2010-02-23-247` came
to about 3,070 positions asked of KataGo, some 2,200 of them read at the tree's visits or
more; at the 36 to 45 positions a minute measured beside the crawl that is about an hour
made fresh, where the tree before it took ten minutes. It was not made fresh in one piece
(the answers were kept from run to run while this was built), so the hour is a sum, not a
measurement. The small tree of `2010-02-23-290` (four solver's turns) took three minutes.
Most of the time goes to the generator's own decisions, which it reads one position after
another, and to the lines of the moves put in.

### 9. Difficulty (`Difficulty`, `DifficultySample`)

Two things are worked out, both from the human net.

**On the page, by rank.** For thirteen ranks from 20k to 9d: how often a player of the rank
plays a first move that works, of the moves they play in the problem, and how much of what
they play on the whole board is in the problem at all. Where that share is tiny the net had
little to say and the number is rough; the page draws those bars pale. This is asked on the
game's board, like the wrong moves.

**In the sgf, one level: `DIFF[9k]`.** The old tool wrote this tag for its "local choice"
problems and never for life and death. Here it is the level the problem is likely to have
on the site, in the site's own ranks, for whoever posts it to give it.

The site rates a problem like a player (an elo, 28 points to a rank), from who solves it and
who fails: its level is the level of the players who solve it half the time. Nobody has
tried a new problem, so the human net stands in for them:

1. A player of a rank plays every move the way the net says players of that rank do
   (`preaz_<rank>`, one evaluation a position), kept to the empty points within
   `fromgame.diff_near` (2) lines of a stone, on the problem's own board: the stones as
   they go into the sgf, which is what a solver on the site sees.
2. The problem answers as its tree does. With several answers each is as likely as
   another (the ones marked `CHOICE`, if any are). It is solved when the line reaches
   `RIGHT`; a move the tree lacks fails, as it does on the site.
3. That gives a chance of solving for each of the thirteen ranks. They become one number:
   the mean over the ranks of the log-odds of solving (no chance counted below
   `fromgame.diff_floor`, 0.002, or above one less that).
4. A fit turns that into a level: `fromgame.diff_base` + `fromgame.diff_per_odds` x that
   number + `fromgame.diff_per_log_moves` x the natural logarithm of how many moves of
   their own the solver plays down the longest correct line. It was fitted to problems the
   site has rated.

The chances of step 3 are not what players of those ranks would do. The net plays its first
thought and a solver reads; the site's ranks are not the ranks the net was taught. The fit
is what connects the two, so the level is only as good as the fit:

- **The sample.** 1,600 problems read from the site in November 2026, taken evenly over the
  levels from the 2024 list of problems with their elo (`p_sol.csv` in the main tree, ids up
  to 22976). 1,212 of them are life and death, still live on the site, and have a tree that
  can be walked.
  They were made between 1999 and 2021 and have had 3,673 tries at the median, 510 at the
  least, so the site's level of each is settled. The problems the crawl keeps would not do:
  they are from 2026, half have had three tries or fewer, and their level is still close to
  what their author suggested.
- **The fit.** level = 9.52 - 2.83 x (the mean log-odds) + 4.88 x ln(the solver's moves), on
  the site's scale: 0 is 30 kyu, 21 is 9 kyu, 30 is 1 dan.
- **How far off.** Cross-validated, the estimate has a correlation of 0.835 with the site's
  level. It is off by 6.1 levels root mean square and by 3.9 at the median: within 3 levels
  for 42% of the problems, within 5 for 61%, within 8 for 80%. The page gives the estimate
  with 6.1 levels either side (`fromgame.diff_error`).

  | the estimate says | problems | the site has, for the middle half of them | median |
  |---|---|---|---|
  | 30k to 21k | 150 | 29k to 24k | 27k |
  | 20k to 16k | 161 | 25k to 16k | 20k |
  | 15k to 11k | 245 | 18k to 9k | 14k |
  | 10k to 6k | 266 | 12k to 1d | 6k |
  | 5k to 1k | 173 | 7k to 3d | 2k |
  | 1d to 4d | 127 | 2k to 7d | 4d |
  | 5d to 9d | 90 | 2d to 8d | 6d |

- **It pulls toward the middle**, as a fit with this much scatter does: the problems the
  site has at 5 dan and above came out 5.5 levels too easy on average, the ones at 21 kyu
  and below 4.3 too hard.
- **Why the moves count.** With the chance alone the correlation was 0.817, and problems
  came out the easier the longer their lines: 3 levels too hard with one solver move, 2 too
  easy with five or more, 3 too easy with sixteen or more positions in the tree. What has to
  be read grows faster than the chance of guessing it falls. With the term no group by
  length or by size of tree is off by more than 1.2 levels. It counts by its logarithm, which
  fitted a little better than the count (0.835 against 0.832) and keeps a long line from
  being worth a level a move: the lines of a tree made here run as far as its depth lets
  them.
- **What did not help.** Each added at most a tenth of a level to the fit: the first move's
  chance (0.6 on its own, against 0.8 for the whole line), the hardest single move of the
  line, how many wrong points a rank likes better than the right one, KataGo's own policy,
  the number of stones, a different area (1 to 3 lines, the tree's own moves only, the whole
  board), a different floor, and the problem answering with its hardest answer in place of
  any of them.
- **It is for life and death.** The 260 tesuji problems in the sample come out 4.5 levels
  harder than the site has them.
- **It has a ceiling.** Once no rank's policy plays the tree right more than one time in
  five hundred, the chance says nothing more, and the level is set by the line's length
  alone: 3k at the most for a problem of one move, 1d for two, 3d for three, 4d for four,
  5d for five, 6d for six. A problem made here that the net cannot play at all comes out
  at that ceiling, whatever it is.
- **It rates the tree, not the position.** A natural move the tree lacks fails, as it does
  on the site, and makes the problem harder; a line carried further or cut short changes
  the level. `detail=true` on `cmd=game-diff`, and "where the chance goes" on the page, list
  each position the solver chooses at with how much of each rank's play is right there,
  which shows what the level rests on.
- **Five problems made from games by the old tool** (not in the sample, 100 to 622 tries):

  | problem | the site | the estimate |
  |---|---|---|
  | 23594 | 6d | 7d |
  | 23595 | 7k | 10k |
  | 23820 | 21k | 14k |
  | 23838 | 18k | 21k |
  | 23839 | 9k | 3k |

- **From run to run** the estimate is the same to a tenth of a level: every position is
  looked at in all eight orientations (`fromgame.diff_symmetries`). With one, as KataGo
  does by itself, the same problem came out up to 0.7 of a level apart. The sample was read
  with one, which does not move a fit over 1,212 problems; `cmd=game-diff-sample` now reads
  with eight (`diff.symmetries`).

`cmd=game-diff path=<problem.sgf or folder>` prints the estimate for any finished problem
with a tree, whoever made it, with the chance by rank.

Making the fit again takes three steps, the folder being `difficulty` (ignored by git;
the sample of the fit in place is there, 66 MB):

```
python tools/difficulty_fit.py fetch <list.csv> [count]
bash gotool.sh cmd=game-diff-sample kata.config=config/search_analysis.cfg
python tools/difficulty_fit.py fit
```

The first reads problems from the site's public pages (their sgf, elo and tries), taken
evenly over the levels from a list with the columns `id` and `elo`. The second asks the
human net what each rank plays at every position of each tree, about 125 positions a second
beside the crawl (13 minutes for the 1,600), and keeps the policies, so that other ways of
reading them can be tried without asking KataGo again. A tree with more than
`diff.max_nodes` (24) positions is marked as cut and left out of the fit until it is
measured again with more room (the 40 such were). The third prints the fit, how far off it
is and where, and the four numbers for `config.properties`.

## Searching a folder of games (`GameSearch`)

```
bash gotool.sh cmd=game-search path=<folder of games>
```

goes through the games of a folder in name order and stops at the first candidate
(`fromgame.search_stop_after`). Use `kata.config=config/search_analysis.cfg` for it: no log
of every answer, and eight positions read at once. For each game, three steps, each dearer
than the one before and each given less to do:

1. **A glance at every position** from move `fromgame.search_first_turn` (30) on, at
   `fromgame.search_glance_visits` (24). Games under `fromgame.search_min_turns` (60) moves
   are skipped.
2. **A second read** (`fromgame.scan_visits`, 150) of the positions where the glance has the
   game's move letting stones go, and of the positions after them. A position goes on to
   step 3 when that move let at least `fromgame.search_min_stones` (5) stones go and lost
   `fromgame.search_min_loss` (5) points, which is the old search's condition and gives
   every problem a wrong move somebody played. Passed over, with the reason recorded:
   - a position in the middle of a ko (the move before it, or the game's move from it,
     takes one);
   - one with mostly the same stones and the same side to play as an earlier one;
   - a group that is **not shut in**: its side has living stones within
     `fromgame.search_reach` (2) empty points of it (`GameSearch.friendsNear`, from the
     board and from who owns what in the two reads, with no further reading);
   - any beyond `fromgame.search_per_game` (3) in one game.
3. **In depth**, cheapest question first. The fight alone, from what the second read knows
   (nothing at stake with both sides kept to it, or a group that is not enclosed, ends it
   there). Then the three long looks at the whole board, the cut, and the check on its own
   (sections 2 to 5), which stops as soon as other stones are at stake on its own than in
   the game, or more first moves work than a candidate may have.

**Without asking for a mistake** (`fromgame.search_any=true`; record version 9, whose
lines have `any`). The steps above take a position only when the game's move let stones go,
which gives every problem a wrong move somebody played and leaves out every position where
the right move was found. The user, 2026-11-30: "I want to try the variant where we don't
require a mistake in the game, but just find any position that might be a good problem."
With the setting:

- every position gets a second glance with its mover passing. Where that changes the owner
  of `fromgame.scan_min_stones` stones, moving first decides something there, whatever the
  game's move made of it. (The looks at the positions before and after cannot show this:
  when the attack and the answer are both the best moves, nothing changes hands between
  any two of them.)
- of those positions the ones that look shut in at the glance are read a second time, with
  and without the pass (`fromgame.search_any_again`, 80 a game at most);
- positions with a mistake are chosen first and exactly as before, so nothing the other
  kind brings costs one of them. Tried without that, a game's looks went to its early
  fights, and the known problem at `2010-02-23-247` after move 118 was dropped as "the same
  stones" as an earlier position of the same group, where the move played was the obvious
  one;
- the others go on when `search_min_stones` stones change hands with the pass, moving first
  is worth `search_min_loss` points and the group is shut in. A fight is at stake through
  twenty moves and both sides' turns, so they are taken hardest first: by the share of a
  player's play (the human policy at `fromgame.search_any_rank`, 5k) that goes to a move
  KataGo has within `fromgame.search_any_near` (3) points of its best. One position for a
  group and a side to move, `fromgame.search_any_per_game` (4) a game;
- the closer look at such a position is about those stones (`fromgame.at`), takes the look
  with the pass for the opponent moving first, and ends when the fight kept to itself has
  fewer than `search_min_stones` at stake. Its line in the record has `found` (the game's
  move kept the stones, or was played elsewhere and went unpunished), `first` (the stones),
  `gain` (points) and `human` (that share).

A game takes about six minutes this way, against two.

The first run did step 1 at 150 visits with one position read at a time, and had no step
2: about three minutes a game, half of it the first step, and no candidate in 31 games. Of
the 39 positions it read in depth, 24 were groups with living stones of their own beside
them, each found out forty seconds in. Six of those were then read in full all the same,
and none made a problem that stood on its own, which is what the test before any reading
rests on. With the three steps a game takes from a quarter of a minute (nothing flagged) to
two and a half minutes (three positions in depth) beside a running crawl.

A position is a **candidate** when the group is enclosed, the cut reads on its own as the
game does or simpler, the result is plain (no ko, no seki), one or two first moves work
(`fromgame.search_max_answers`), no first move that fails still gets most of the group
(section 5; record version 5), the site does not have the problem already (section
5a: asked of the cuts that pass everything else, and a site that cannot be asked
leaves the cut a candidate), and a first move still works with the opponent winning every
ko (section 5b, read last: record version 6, whose lines have `levels`, and as `answers`
the first moves that are clean). Since record version 8 a half-dead chain that is the tail
of living stones outside no longer makes a group "not enclosed" (section 4). Before the site
is asked, the group's own stones that are
no part of the problem are left out (section 5c), so the twins and the kos are asked of the
cut that is kept and that cut is what is saved (record version 7, whose lines have `leftOut`
and `stonesBefore` where stones went). A candidate's problem is saved to `fromgame.output_dir` as
`<game>_p<turn>.sgf` (stones only), and its game as `games/<game>_m<turn>.sgf`, a name the
page opens at that move: `cmd=game-problems path=<output_dir>/games` shows the candidates.

**The record** is `autoprob_search.jsonl` in the games folder: one line of json for every
game gone through, with how many positions were flagged, which were passed over and why,
and for each one looked at in depth what came of it (not enclosed, not the game's problem on
its own, not plain, on the site already with the problem's number, no first move left with
the opponent winning every ko, a candidate with its answers and how often players of each
rank find them; `site` holds what the site's closest problems came to, `levels` what each
first move came to under the kos). A game in the record is not gone through again, so a run takes up after the last
one. The old search kept a single number in the folder (`zpos`, the place in the folder's
listing, shared by its two kinds of search and written before a game was read). In a folder
with no record yet the new search starts after that place; it never writes the file.
`fromgame.search_from=<file name>` starts somewhere else.

What KataGo is asked about a position is kept on disk only for candidates, and only when
`fromgame.cache_dir` is set, so that the page shows a candidate as the search saw it.

If KataGo dies under a search (a CUDA error ended it once, six games into a run), the game
it died in is gone through again with a new engine, twice at most.

What a search turns away, from the 44 games after the first candidate (41 closer looks):
18 groups not enclosed, 13 cuts that are not the game's problem on their own, 7 with
nothing at stake once both sides are kept to the fight, 3 not plain (a ko or a seki). The
13 are mostly not groups in an enclosure at all but loose stones caught in the open, in a
net or a ladder, which the frame then shuts in from every side: seven of them read again
with the frame's komi well inside its range came out the same. A test for a wall that
actually closes would turn those away before the two or three minutes each costs.

## Settings

| Setting | Default | Purpose |
|---|---|---|
| `fromgame.scan_visits` | 150 | Visits per position when going through a game |
| `fromgame.search_glance_visits` | 24 | Visits per position for a search's first pass over a game |
| `fromgame.search_reach` | 2 | A group is not shut in when its side has living stones within this many empty points of it |
| `fromgame.search_min_stones` | 5 | Stones the game's move must let go for a position to be looked at in a search |
| `fromgame.search_min_loss` | 5 | Points that move must lose |
| `fromgame.search_per_game` | 3 | Most positions looked at in depth in one game |
| `fromgame.search_first_turn` | 30 | The first move a search looks at |
| `fromgame.search_min_turns` | 60 | Games shorter than this are skipped |
| `fromgame.search_max_answers` | 2 | Most first moves that may work for a candidate |
| `fromgame.search_deep_partial` | false | Whether a cut that passes everything else is also tested one move deeper for a line that fails and still gets most of the group. Off: it turns away problems the user accepted (section 5) |
| `fromgame.partial_replies`, `fromgame.partial_answers` | 6, 5 | How many of the opponent's replies to each answer, and of the solver's moves after each, that test reads |
| `fromgame.search_stop_after` | 1 | Candidates after which a search stops |
| `fromgame.search_max_games` | 0 | Games after which it stops (0: no limit) |
| `fromgame.search_from` | | The game to start at, by file name |
| `fromgame.search_any` | false | A position goes on to a closer look when moving first decides stones there, whether or not the game's move let them go |
| `fromgame.search_any_per_game`, `fromgame.search_any_again` | 4, 80 | Most such positions looked at in one game, beside the ones with a mistake; most read a second time |
| `fromgame.search_any_rank`, `fromgame.search_any_near` | 5k, 3 | They are taken hardest first: by this rank's share of play on the moves KataGo has within so many points of its best |
| `fromgame.search_only` | | Just these games, by file name (comma separated, or `@<file>` with a name a line): for reading games again to see what a change makes of them. Needs a `fromgame.search_record` of its own |
| `fromgame.tail_out` | true | A half-dead chain within reach of the group that has living stones of its side beside it is left out as theirs (section 4). Off only to see what the rule changes |
| `fromgame.search_record` | `<folder>/autoprob_search.jsonl` | The record |
| `fromgame.scan_min_stones` | 4 | Stones that must change hands for a position to be flagged |
| `fromgame.assess_visits` | 3000 | Visits for each of the three looks at a position |
| `fromgame.human_ranks` | 15k,10k,5k,1d,5d,9d | Ranks whose play is shown for a position |
| `fromgame.stone_swing` | 1.0 | Ownership change (0 to 2) for a stone to change hands |
| `fromgame.point_swing` | 0.7 | The same for an empty point |
| `fromgame.cut` | enclosed | `enclosed`: a group in its enclosure; `walls`: an area with walls from the game |
| `fromgame.about` | auto | Which fight a position is about: `lost` (what the game's move gave up), `first` (what changes hands with who moves first), `auto` (the first when there is one) |
| `fromgame.at` | | The fight nearest this point |
| `fromgame.local_visits` | 2000 | Visits for each look at the fight with both sides kept to it |
| `fromgame.local_dist` | 2 | How many lines from the fight's stones both sides may play |
| `fromgame.alive` | 0.5 | Ownership (0 to 1) for a chain to count as alive whoever moves first |
| `fromgame.try_visits` | 600 | Visits for each first move the check tries |
| `fromgame.try_moves` | 10 | First moves tried on both boards |
| `fromgame.twins` | true | A cut the check passes is held against the site's problems |
| `fromgame.site_url` | `baseurl` | The site that is asked |
| `fromgame.twins_window` | 4 | Lines from the first move within which the cut's stones are sent, and the wider square that is compared (9x9) |
| `fromgame.twins_limit` | 30 | The site's closest problems that are read, for each first move |
| `fromgame.twins_firsts` | 3 | Most first moves the site is asked about |
| `fromgame.twins_stones_share` | 0.9 | Share of the smaller problem's stones that are shared, for the position itself |
| `fromgame.twins_stones_differ`, `fromgame.twins_stones_wide` | 0, 4 | Most points at which the 5x5 and the 9x9 round the first move may differ for that |
| `fromgame.twins_answers_share`, `fromgame.twins_answers_differ` | 0.7, 4 | The same share and the 5x5 for a problem to have its lines read on the cut |
| `fromgame.twins_lines`, `fromgame.twins_read` | 12, 8 | Most lines read of one site problem, and most problems whose lines are read |
| `fromgame.twins_visits` | 600 | Visits for each line |
| `fromgame.twins_cache` | site_problems | Where the problems read from the site are kept |
| `fromgame.check_levels` | true | After the check and the twins, each first move that works is read with the opponent winning every ko (section 5b). A minute to six a move |
| `fromgame.margin` | 2 | How far from the pocket the wall's stones are kept (walls cut: lines of room around the core) |
| `fromgame.wall_reach` | 0 | Lines beyond that for the rest of a wall stone's chain |
| `fromgame.reach_moves` | 6 | Moves of KataGo's own lines the area takes in |
| `fromgame.reach_dist` | 3 | How far from the area a move of such a line may be |
| `fromgame.settle_lines` | 3 | Lines a side may move out to a more settled one (0: never) |
| `fromgame.settle_line_cost` | 1.5 | What a line further out costs, in the measure of a line's roughness |
| `fromgame.wall_clear` | 0.5 | Ownership (0 to 1) for a wall point to be that side's |
| `fromgame.wall_dead` | 0.3 | A stone of the game on the wall's line stays unless it is this far gone |
| `fromgame.wall_thin_cost` | 2.0 | What a wall costs for each liberty a chain it bends is short of four |
| `fromgame.frame_lopsided` | 60 | Points one side may be ahead on the board before the far part changes hands |
| `fromgame.frame_imbalance` | 60 | Points the fortress's fill may be off balance before it keeps less room round the cut |
| `fromgame.agree_tries` | 2 | Times a side moves out for the problem on its own to be the game's (0: never) |
| `fromgame.check_frame` | | The board "check the other way" reads on: `game`, `standalone` or `fortress` |
| `fromgame.wrong_ranks` | 10k,5k,1d | Ranks whose tries count as tempting |
| `fromgame.wrong_min_human` | 0.05 | Share of a rank's play in the problem for a wrong move to go in, after the first move |
| `fromgame.wrong_min_human_first` | 0.01 | The same at the first move, for any rank of `fromgame.wrong_ranks_first` (20k to 9d) |
| `fromgame.wrong_own_first` | true | At the first move, every point the solver plays somewhere in the correct tree goes in as wrong with its answer when it fails there, whoever plays it |
| `fromgame.wrong_min_prior` | 0.10 | KataGo's policy for a wrong first move to go in |
| `fromgame.wrong_min_continue` | 0.10,0.15,0.40 | Share of what is played there for the solver to go on down a wrong line, by the solver's second, third and fourth move of it (the last for any later one) |
| `fromgame.wrong_max_first` | 0 | Most wrong moves at the first move (0: no limit) |
| `fromgame.wrong_max_later` | 3 | Most at a later move |
| `fromgame.wrong_depth` | 3 | How many more of the solver's moves a wrong line gets after the wrong move (0: the wrong move and its answer only) |
| `fromgame.wrong_tries` | 3 | Most tries one turn of a wrong line takes |
| `fromgame.wrong_branch` | 16 | Most moves under one wrong move, itself and its answer counted |
| `fromgame.wrong_threat_stones` | 4 | Stones at stake a try on a wrong line has to turn, the opponent passing, for the opponent to have to answer it (solving the problem that way counts whatever the number) |
| `fromgame.wrong_routine_from` | 2 | Past this move of the solver's on a wrong line a try is followed only when its answer is one a solver could miss (0: at every move, 99: never asked) |
| `fromgame.wrong_plain` | 0.8 | A failure is plain once the solver's hold on the stakes is this far gone: one short of it is read again deeper |
| `fromgame.every_point` | true | Every legal point of the problem is tried at each solver's turn of the correct tree |
| `fromgame.every_point_quick` | 0 | Visits of a first quick look that passes over a point failing plainly there (0: none, every point gets the full reading) |
| `fromgame.trim_wall` | true | Stones of the game's that only stand behind the wall are left out of the cut |
| `fromgame.without` | (none) | Stones of the group's side that are no part of the problem, as points: their chains stay out of the inside and the cut is made without what only they brought in. For one game |
| `fromgame.tidy` | true | Dead stones of the group's side that lie apart from it are left out of a cut that checks as a problem, when it reads the same without them (section 5c). A second check |
| `fromgame.clutter_dead` | 0.7 | How much of a clump the other side must have, in every look the check took, for it to count as dead whatever is played |
| `fromgame.clutter_safe`, `fromgame.clutter_swing` | 0.7, 0.7 | A chain beside a clump is safe when its side has this much of it in every look; a liberty changes hands when its owner moves by this much between looks |
| `fromgame.trim_liberties` | 4 | A stone behind the wall stays when its chain would have fewer liberties than this without it |
| `fromgame.shut_in_points` | 6 | Most points of an empty region the wall shuts in with the inside ones, which then count as part of the problem |
| `fromgame.every_point_near` | 0 | Visits of a quick look the points round the wall get at a solver's turn, before a full reading (0: they are not tried) |
| `fromgame.every_point_near_in` | false | A move outside the wall that does not fail goes into the tree; off, it is listed |
| `fromgame.back_near` | 50 | The same look after an answer no move in the problem holds against |
| `fromgame.read_together` | 8 | Positions asked of KataGo at once |
| `fromgame.added_visits` | 4000 | Visits a move is read at before it goes into the correct tree, and a reading that is not plain is read again at |
| `fromgame.added_visits_most` | 12000 | Visits of the reading that settles a move no answer refutes and the deep reading is not firm about |
| `fromgame.added_firm` | 0.8 | The solver's hold on the deciding stone that counts as holding |
| `fromgame.added_replies` | 6 | The opponent's likeliest answers to a move that are each read by themselves |
| `fromgame.hold_own` | true | The moves the tree's generator chose get the same look as the ones put in |
| `fromgame.added_decisions` | 30 | Decisions the lines of all the moves put in share, past the tree as first made |
| `fromgame.diff_ranks` | 20k to 9d, thirteen | Ranks whose play the difficulty estimate is made of |
| `fromgame.diff_near` | 2 | Lines from a stone a solver is taken to look |
| `fromgame.diff_floor` | 0.002 | The least chance of solving that is told from less |
| `fromgame.diff_base`, `fromgame.diff_per_odds`, `fromgame.diff_per_log_moves` | 9.52, -2.83, 4.88 | The fit that turns the chance and the line's length into a level |
| `fromgame.diff_error` | 6.1 | How far off the fit was, in levels: what the page shows either side |
| `fromgame.diff_symmetries` | 8 | Orientations each position is looked at in |
| `fromgame.diff_max_positions` | 200 | Most positions of a tree that are looked at |
| `fromgame.max_minutes` | 90 | Most minutes a tree may take; lines end where they are, and what was not tried by then is said in a note |
| `fromgame.redo.<name>` | | Any `redo.*` setting, for these trees alone |
| `fromgame.port` | 8780 | The page |
| `fromgame.output_dir` | output | Where Save writes the sgf |
| `fromgame.cache_dir` | | Keep every KataGo answer here and reuse it (development) |

`fromgame.cache_dir` makes a run whose questions were all asked before take seconds and
come out the same, which is what makes it possible to work on the logic: KataGo's own
answers vary from run to run, and a tree takes minutes. Leave it unset for real use.

## Known gaps

- **The enclosed cut was made on one position** (`2010-01-24-9_m138`) and looked at closely
  only there. It was then held against the four problems on the site that were made by hand
  from sample positions (the games name them in their first node), by stones and by answer:

  | sample | site problem | the cut | answer |
  |---|---|---|---|
  | `2010-01-24-9_m138` | 23839, 35 stones | 34 of them; D18, H11 and an added G14 more; no B18 | A11 on both, the only one |
  | `2010-01-24-91_m178` | 23838, 70 stones | all 68 that are the game's; ten more at the wall's far side | M16 on both, the only one |
  | `2019-04-01-123_m198` | 23595, 77 stones | all 77; three more of the game's, two added | P2 and T9 on both |
  | `2019-04-01-108_m93` | 23594, 57 stones | 43; not enclosed, and said so | L1 in the game; on its own the cut is not the game's |

  The last is a group with living stones of its own outside the wall, which the hand-made
  problem shows and an enclosed cut leaves out. `2010-01-22-316_m146` names 23820, which is
  not that position (13 of its 38 stones at best). The table was made with scratch scripts;
  `cmd=game-twins` (section 5a) now makes the same comparison, and finds the first three.
- **A group that is not enclosed gets no usable cut.** It is flagged, and that is all: the
  other cut (walls) is not tried for it by itself.
- **Simpler than the game is taken as good.** Where the game's wall is weak outside, moves
  that work there fail on the cut, and the check calls that simpler, not wrong. A problem
  that should keep such a weakness has to be edited by hand.
- **Forcing moves count as working on the game's board.** F15 in the sample is an atari
  White answers, after which Black plays A11: the check has it as working, which is true of
  the result and not of the move.
- **A ko is named only at the first move.** A position that turns on a ko from the start
  comes out as nothing at stake, or as a result that is not plain, not as a ko: neither of
  the two ko samples is offered as a problem, but neither is called a ko. A first move that
  works on KataGo's board and is a ko with the opponent winning every ko is found and named
  (section 5b). The moves below it in a tree are not read that way: a correct line of a
  tree can still end in a ko the solver takes first, since the tree's own readings are
  KataGo's on a board without threats, and a ko is named there only where a reading is not
  firm or the solver's move itself takes one (section 8b). They can be read by hand with
  `cmd=levels`, a minute or so a move (section 5b), which was done for the tree made from
  `2010-02-24-286`; nothing does it when a tree is made.
- **"Clean" from the ko reading is evidence, not proof.** The classifier looks at a bounded
  number of the opponent's answers at each turn, so it can pass a ko that lies a few moves
  down. Seen on problem 1 as posted (site 62973, white at F18), 2026-11-29: asked at the
  position after E14 D19, it called black's E19 clean (708 s), though white's throw-in at F16
  is still there after it, and asked one move further (E14 D19 E19 F16) it calls the capture
  at F17 a ko, with G15 failing at 4000 visits. At the first move itself it had found F16 at
  once. The crawl's own run on that problem the same day named D19 as white's answer where
  this one named F16: which answer the classifier finds first varies from run to run, the
  level did not. So a move the gate lets through as clean can still be a ko; a move it turns
  away has a line to look at. The sure reading of a finished problem is the validator's, which
  judges every position of the tree (`cmd=crawl` on the site, `cmd=levels` at any position).
- **How far a wrong line goes is set by numbers that were not fitted.** The bars for a try
  (`fromgame.wrong_min_continue`) are the old path creator's, which it held against
  KataGo's policy over the whole board; here they are held against the human policy kept
  to the problem, the most of three ranks, which is a more generous measure. The routine
  test is the validator's with the validator's two numbers. The result was held against
  the user's own problems by the lengths of the lines only (section 8), on two trees. The
  user accepted the lengths on 2026-12-01 ("Yes, keep them"), shown one tree to step
  through, the eight wrong lines of `2010-02-24-324`, and the counts of the other; that is
  their word on these two, not a fit, and the lines run a little longer than their own.
- **Whether a try has to be answered is read with the solver to move** (the position after
  the try and a pass), which is the reading this page elsewhere says to distrust: behind by
  a point the solver's side gambles on a ko. A threat missed that way ends a wrong line a
  move early and a false one adds an exchange; neither changes which moves are right. It is
  one reading at the tree's visits, not every point tried.
- **A try on a wrong line that works is only noted** (`CHECK:` in the notes). It means the
  answer above it is no refutation, or a reading is short, and nothing acts on it. None came
  up in the two trees remade.
- **The trees made before 2026-11-30 have the short wrong lines**, the three on the site
  among them (62973, 62974, 62980): one move and one answer each. `2010-02-24-286` was
  remade beside its file (`output/2010-02-24-286_p166_long.sgf`; the file itself is the
  tree as posted, site 62980); the other two would have to be cut again with the stones the
  user put in by hand. `2010-02-24-324`, which is not on the site, has the remade tree in
  its file since 2026-12-01.
- **What is left out as no part of the problem is judged at the first move.** A clump is
  called dead from the looks the check took (after every first move, the opponent to
  move), and the smaller cut is held against the first by which first moves work. A clump
  that mattered only some moves down a line would go unnoticed. "Among the stones at stake"
  is a rectangle, which is wide for a group that bends round a corner: a clump in the bend
  stays that could go. And only the group's own stones are looked at: dead stones of the
  other side's, and wall stones the clumps do not account for, are as before.
- **The search's first, quick cut is made from short readings and varies from run to
  run.** It is cut from the second read (150 visits) standing in for the long looks, and a
  group it calls not enclosed is not looked at further. Run on the same game twice, the
  search found the 286 candidate once and turned it away once (section 4 has the rule that
  mends that case). "Not enclosed" is its largest pile by far: 225 of the 470 closer looks
  in the first 454 games, 212 of them for touching living stones. A sample of that pile was
  read again with the rule (2026-11-30: 20 of the 148 games that hold such looks, 27 looks,
  one run of `fromgame.search_only` into a record of its own). 17 were not enclosed again,
  five of them for wholly different stones than the first time. 6 got through to the check:
  3 with a tail left out by the rule (the record's `tail`), 3 without, where the reading
  simply came out differently. 2 had nothing at stake this time, and 2 were not looked at
  because the scan chose other positions. None of the 6 was the game's problem on its own.
  So the rule lets through about a ninth of that pile, and about a third of it comes out
  differently on a second run for no reason but the readings. Reading the old pile again
  is not worth its time: the 20 games took 62 minutes, which makes seven to eight hours for
  all 148, for the one or two candidates that one checked cut in twenty-five would give. A
  search of new games finds them about twice as fast.
- **A way out is seen only for a chain that dies in the local reading.** A group that the
  local reading has alive because it reaches friends inside the zone is caught by the
  living-stones note, and one that needs a move outside the zone is not seen at all.
- **The zone is two lines.** A fight whose moves go further from its stones is read with
  those moves closed.
- **Which wall stones are shown goes by distance, then by where they stand.** A stone that
  only stands behind the wall is left out now (section 4), by its place: nothing reads
  whether a stone that stays could go. D18 in the sample is two lines from the corner
  points KataGo's lines play on, which is all that keeps it, and without it the problem has
  three answers; the hand-made problem has a stone at B18 for that and no D18. A stone the
  wall could do without where it is thick is kept too (O11, Q12 and R12 at
  `2010-01-24-91`, H1 at `2019-04-01-123`, none of them in the hand-made problems).
- **Lines are long where a large group dies.** On the Fox sample the tree has seven correct
  lines, all stopped by the cap, and took nine and a half minutes at normal depth. Trees
  have not been looked at again since the enclosed cut.
- **A last try nobody plays.** The opponent's move is chosen among KataGo's candidates
  whether or not a human would play them (`redo.min_human_try` covers only moves the human
  policy offers), so a line can end on an exchange with a human policy of 0.
- **The scan labels by what the game did next**, so a position where the mover played a
  forcing move elsewhere first counts as kept. It does not yet say whether a position is
  enclosed or a ko.
- **19x19 only.**
