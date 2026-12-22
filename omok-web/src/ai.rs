use std::collections::HashMap;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};

use crate::rules::{
    check_forbidden, check_win_at, in_bounds, opponent, Board, RuleSet, BLACK, BOARD_SIZE, DIRS,
    EMPTY,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Difficulty {
    Beginner,
    Intermediate,
    Advanced,
}

impl Difficulty {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Beginner => "beginner",
            Self::Intermediate => "intermediate",
            Self::Advanced => "advanced",
        }
    }
}

const INF: i32 = 100_000_000;
const WIN_SCORE: i32 = 50_000_000;

/// Deterministic splitmix64 PRNG for Zobrist hash table keys (no secret needed).
struct ZobristTable {
    keys: [[[u64; 3]; BOARD_SIZE]; BOARD_SIZE],
}

impl ZobristTable {
    fn new() -> Self {
        let mut seed: u64 = 0x9e37_79b9_7f4a_7c15;
        let mut next = || {
            seed = seed.wrapping_add(0x9e37_79b9_7f4a_7c15);
            let mut z = seed;
            z = (z ^ (z >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
            z = (z ^ (z >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
            z ^ (z >> 31)
        };
        let mut keys = [[[0u64; 3]; BOARD_SIZE]; BOARD_SIZE];
        for y in 0..BOARD_SIZE {
            for x in 0..BOARD_SIZE {
                for s in 1..3 {
                    keys[y][x][s] = next();
                }
            }
        }
        Self { keys }
    }

    fn hash_board(&self, board: &Board) -> u64 {
        let mut h = 0u64;
        for y in 0..BOARD_SIZE {
            for x in 0..BOARD_SIZE {
                let s = board.get(x, y) as usize;
                if s != 0 {
                    h ^= self.keys[y][x][s];
                }
            }
        }
        h
    }
}

#[derive(Clone, Copy)]
struct TtEntry {
    depth: u8,
    score: i32,
    flag: u8, // 0 exact, 1 lower, 2 upper
    best_move: (usize, usize),
}

fn pattern_score(count: usize, open_ends: usize, is_mover: bool) -> i32 {
    if count >= 5 {
        return 10_000_000;
    }
    match (count, open_ends) {
        (4, 2) => if is_mover { 1_200_000 } else { 400_000 },
        (4, 1) => if is_mover { 120_000 } else { 35_000 },
        (3, 2) => if is_mover { 75_000 } else { 22_000 },
        (3, 1) => if is_mover { 4_200 } else { 1_400 },
        (2, 2) => if is_mover { 3_600 } else { 1_200 },
        (2, 1) => if is_mover { 320 } else { 120 },
        (1, 2) => 45,
        _ => 0,
    }
}

/// Evaluate placing `stone` at `(x, y)` (local tactical score for move ordering & 1-ply).
fn eval_point(board: &Board, x: usize, y: usize, stone: u8, rule: RuleSet) -> i32 {
    let mut total = 0i32;
    let mut open_threes = 0;
    let mut fours = 0;

    for &(dx, dy) in &DIRS {
        let mut cnt = 1usize;
        let mut open = 0usize;
        let mut gapped_cnt = 1usize;
        let mut gapped_open = 0usize;

        for dir in [-1isize, 1isize] {
            let mut cx = x as isize + dx * dir;
            let mut cy = y as isize + dy * dir;
            let mut gap_used = false;
            let mut side_solid = 0usize;
            let mut side_gapped = 0usize;

            while in_bounds(cx, cy) {
                let v = board.get(cx as usize, cy as usize);
                if v == stone {
                    if !gap_used {
                        side_solid += 1;
                    }
                    side_gapped += 1;
                    cx += dx * dir;
                    cy += dy * dir;
                } else if v == EMPTY {
                    if !gap_used {
                        open += 1;
                        // Look 1 cell past this empty gap for gapped threats like XX_X
                        let nx = cx + dx * dir;
                        let ny = cy + dy * dir;
                        if in_bounds(nx, ny) && board.get(nx as usize, ny as usize) == stone {
                            gap_used = true;
                            cx = nx;
                            cy = ny;
                            continue;
                        } else {
                            gapped_open += 1;
                            break;
                        }
                    } else {
                        gapped_open += 1;
                        break;
                    }
                } else {
                    break;
                }
            }
            cnt += side_solid;
            gapped_cnt += side_gapped;
        }

        if rule == RuleSet::Renju && stone == BLACK && cnt > 5 {
            return -50_000;
        }
        if cnt >= 5 {
            return 10_000_000;
        }
        if cnt == 4 && open >= 1 {
            fours += 1;
        } else if gapped_cnt >= 4 && gapped_open >= 1 {
            fours += 1;
            total += 22_000;
        }
        if cnt == 3 && open == 2 {
            open_threes += 1;
        } else if gapped_cnt == 3 && gapped_open == 2 {
            open_threes += 1;
            total += 9_500;
        }
        total += pattern_score(cnt, open, true);
    }

    // Combo bonuses: 4-3 and double-3 / double-4 (for White or Free rule)
    if fours >= 1 && open_threes >= 1 {
        total += 280_000;
    }
    if fours >= 2 && !(rule == RuleSet::Renju && stone == BLACK) {
        total += 450_000;
    }
    if open_threes >= 2 && !(rule == RuleSet::Renju && stone == BLACK) {
        total += 140_000;
    }

    // Gentle center preference
    let cx = (x as i32 - 7).abs();
    let cy = (y as i32 - 7).abs();
    total + (14 - cx - cy) * 6
}

/// Evaluate whole board from `perspective` stone's point of view (whose turn is `to_move`).
fn evaluate_board(board: &Board, perspective: u8, to_move: u8) -> i32 {
    let mut score_p = 0i32;
    let mut score_o = 0i32;
    let opp = opponent(perspective);

    // Scan all 4 directions once per line (each stone run counted once)
    for y in 0..BOARD_SIZE {
        for x in 0..BOARD_SIZE {
            let s = board.get(x, y);
            if s == EMPTY {
                continue;
            }
            let is_mover = s == to_move;
            for &(dx, dy) in &DIRS {
                // Only start counting at the beginning of a contiguous run
                let px = x as isize - dx;
                let py = y as isize - dy;
                if in_bounds(px, py) && board.get(px as usize, py as usize) == s {
                    continue;
                }
                let mut len = 1usize;
                let mut nx = x as isize + dx;
                let mut ny = y as isize + dy;
                while in_bounds(nx, ny) && board.get(nx as usize, ny as usize) == s {
                    len += 1;
                    nx += dx;
                    ny += dy;
                }
                let mut open = 0usize;
                if in_bounds(px, py) && board.get(px as usize, py as usize) == EMPTY {
                    open += 1;
                }
                if in_bounds(nx, ny) && board.get(nx as usize, ny as usize) == EMPTY {
                    open += 1;
                }
                let val = pattern_score(len, open, is_mover);
                if s == perspective {
                    score_p = score_p.saturating_add(val);
                } else if s == opp {
                    score_o = score_o.saturating_add(val);
                }
            }
        }
    }

    score_p.saturating_sub(score_o)
}

/// Generate candidate legal moves within Chebyshev distance `radius` of existing stones,
/// sorted descending by combined attack + defense tactical priority.
fn generate_candidates(
    board: &mut Board,
    stone: u8,
    rule: RuleSet,
    radius: isize,
    limit: usize,
) -> Vec<(usize, usize, i32)> {
    let opp = opponent(stone);
    let mut marked = [false; BOARD_SIZE * BOARD_SIZE];
    let mut candidates = Vec::with_capacity(64);

    for y in 0..BOARD_SIZE {
        for x in 0..BOARD_SIZE {
            if board.get(x, y) != EMPTY {
                for dy in -radius..=radius {
                    for dx in -radius..=radius {
                        let nx = x as isize + dx;
                        let ny = y as isize + dy;
                        if in_bounds(nx, ny) {
                            let (ux, uy) = (nx as usize, ny as usize);
                            let idx = uy * BOARD_SIZE + ux;
                            if !marked[idx] && board.get(ux, uy) == EMPTY {
                                marked[idx] = true;
                            }
                        }
                    }
                }
            }
        }
    }

    for y in 0..BOARD_SIZE {
        for x in 0..BOARD_SIZE {
            if !marked[y * BOARD_SIZE + x] {
                continue;
            }
            if check_forbidden(board, x, y, stone, rule).is_some() {
                continue;
            }
            let atk = eval_point(board, x, y, stone, rule);
            let def = eval_point(board, x, y, opp, rule);
            // Weight attack slightly above defense so AI takes winning lines decisively
            let prio = atk.saturating_add((def as i64 * 9 / 10) as i32);
            candidates.push((x, y, prio));
        }
    }

    candidates.sort_by(|a, b| b.2.cmp(&a.2));
    if candidates.len() > limit {
        candidates.truncate(limit);
    }
    candidates
}

/// Find immediate winning move for `stone` if one exists.
fn find_immediate_win(board: &mut Board, stone: u8, rule: RuleSet) -> Option<(usize, usize)> {
    for y in 0..BOARD_SIZE {
        for x in 0..BOARD_SIZE {
            if board.get(x, y) != EMPTY {
                continue;
            }
            if check_forbidden(board, x, y, stone, rule).is_some() {
                continue;
            }
            board.set(x, y, stone);
            let won = check_win_at(board, x, y, stone, rule).is_some();
            board.set(x, y, EMPTY);
            if won {
                return Some((x, y));
            }
        }
    }
    None
}

/// Check if placing `stone` at `(x, y)` creates an immediate four threat, returning the forced reply cell(s).
fn four_threat_replies(
    board: &mut Board,
    x: usize,
    y: usize,
    stone: u8,
    rule: RuleSet,
) -> Vec<(usize, usize)> {
    let mut replies = Vec::new();
    for &(dx, dy) in &DIRS {
        for step in -4isize..=4isize {
            if step == 0 {
                continue;
            }
            let nx = x as isize + dx * step;
            let ny = y as isize + dy * step;
            if !in_bounds(nx, ny) {
                continue;
            }
            let (ux, uy) = (nx as usize, ny as usize);
            if board.get(ux, uy) != EMPTY || replies.contains(&(ux, uy)) {
                continue;
            }
            if check_forbidden(board, ux, uy, stone, rule).is_some() {
                continue;
            }
            board.set(ux, uy, stone);
            let wins = check_win_at(board, ux, uy, stone, rule).is_some();
            board.set(ux, uy, EMPTY);
            if wins {
                replies.push((ux, uy));
            }
        }
    }
    replies
}

/// Fast Victory by Continuous Fours (VCF) solver for Advanced AI.
fn vcf_search(
    board: &mut Board,
    attacker: u8,
    rule: RuleSet,
    depth: u8,
    deadline: Instant,
    nodes: &mut u32,
) -> Option<(usize, usize)> {
    if depth == 0 || Instant::now() >= deadline || *nodes > 6_000 {
        return None;
    }
    *nodes += 1;

    let defender = opponent(attacker);
    // If defender already has an immediate win, attacker must win THIS turn or fail VCF
    if let Some(win) = find_immediate_win(board, attacker, rule) {
        return Some(win);
    }
    if find_immediate_win(board, defender, rule).is_some() {
        return None;
    }

    let cands = generate_candidates(board, attacker, rule, 2, 16);
    for (x, y, prio) in cands {
        if prio < 18_000 {
            break;
        }
        board.set(x, y, attacker);
        let replies = four_threat_replies(board, x, y, attacker, rule);
        if replies.len() >= 2 {
            // Double-four / open-four: unstoppable win!
            board.set(x, y, EMPTY);
            return Some((x, y));
        }
        if replies.len() == 1 {
            let (rx, ry) = replies[0];
            // If the ONLY blocking spot is forbidden for defender (e.g. Black defender), attacker wins!
            if check_forbidden(board, rx, ry, defender, rule).is_some() {
                board.set(x, y, EMPTY);
                return Some((x, y));
            }
            board.set(rx, ry, defender);
            let def_won = check_win_at(board, rx, ry, defender, rule).is_some();
            let sub = if def_won {
                None
            } else {
                vcf_search(board, attacker, rule, depth - 1, deadline, nodes)
            };
            board.set(rx, ry, EMPTY);
            if sub.is_some() {
                board.set(x, y, EMPTY);
                return Some((x, y));
            }
        }
        board.set(x, y, EMPTY);
    }
    None
}

struct SearchCtx {
    zobrist: ZobristTable,
    tt: HashMap<u64, TtEntry>,
    deadline: Instant,
    aborted: bool,
    rule: RuleSet,
    root_stone: u8,
    branch_limit: usize,
}

impl SearchCtx {
    fn alphabeta(
        &mut self,
        board: &mut Board,
        hash: u64,
        depth: u8,
        mut alpha: i32,
        mut beta: i32,
        to_move: u8,
    ) -> i32 {
        if Instant::now() >= self.deadline {
            self.aborted = true;
            return 0;
        }

        let orig_alpha = alpha;
        let mut tt_move = None;
        if let Some(entry) = self.tt.get(&hash) {
            tt_move = Some(entry.best_move);
            if entry.depth >= depth {
                match entry.flag {
                    0 => return entry.score,
                    1 => alpha = alpha.max(entry.score),
                    2 => beta = beta.min(entry.score),
                    _ => {}
                }
                if alpha >= beta {
                    return entry.score;
                }
            }
        }

        if depth == 0 || board.is_full() {
            return evaluate_board(board, to_move, to_move);
        }

        let mut cands = generate_candidates(board, to_move, self.rule, 2, self.branch_limit);
        if cands.is_empty() {
            return 0;
        }

        // Move TT best move to front for maximal alpha-beta cutoffs
        if let Some((tx, ty)) = tt_move {
            if let Some(pos) = cands.iter().position(|&(x, y, _)| x == tx && y == ty) {
                let item = cands.remove(pos);
                cands.insert(0, item);
            }
        }

        let mut best_score = -INF;
        let mut best_move = (cands[0].0, cands[0].1);
        let next_stone = opponent(to_move);

        for (x, y, _) in cands {
            board.set(x, y, to_move);
            let next_hash = hash ^ self.zobrist.keys[y][x][to_move as usize];
            let score = if check_win_at(board, x, y, to_move, self.rule).is_some() {
                WIN_SCORE + depth as i32 * 1000
            } else {
                -self.alphabeta(board, next_hash, depth - 1, -beta, -alpha, next_stone)
            };
            board.set(x, y, EMPTY);

            if self.aborted {
                return 0;
            }
            if score > best_score {
                best_score = score;
                best_move = (x, y);
            }
            if score > alpha {
                alpha = score;
            }
            if alpha >= beta {
                break;
            }
        }

        let flag = if best_score <= orig_alpha {
            2
        } else if best_score >= beta {
            1
        } else {
            0
        };
        if self.tt.len() < 120_000 {
            self.tt.insert(
                hash,
                TtEntry {
                    depth,
                    score: best_score,
                    flag,
                    best_move,
                },
            );
        }
        best_score
    }
}

fn rand_usize(bound: usize) -> usize {
    if bound <= 1 {
        return 0;
    }
    let mut b = [0u8; 8];
    let _ = getrandom::getrandom(&mut b);
    (u64::from_le_bytes(b) as usize) % bound
}

/// Choose AI move for `stone` given `difficulty` and `rule`.
pub fn choose_move(
    board: &Board,
    stone: u8,
    difficulty: Difficulty,
    rule: RuleSet,
) -> Option<(usize, usize)> {
    if board.is_full() {
        return None;
    }

    // Opening book: first stone at center Tengen (7, 7)
    if board.move_count == 0 {
        return Some((7, 7));
    }
    if board.move_count == 1 && board.get(7, 7) != EMPTY {
        let offsets = [(6, 6), (8, 8), (6, 8), (8, 6), (7, 6), (6, 7)];
        let pick = match difficulty {
            Difficulty::Beginner => offsets[rand_usize(offsets.len())],
            Difficulty::Intermediate | Difficulty::Advanced => offsets[rand_usize(4)],
        };
        return Some(pick);
    }

    let mut work = board.clone();
    let opp = opponent(stone);

    // 1. Always take an immediate winning 5-in-a-row
    if let Some(win) = find_immediate_win(&mut work, stone, rule) {
        return Some(win);
    }

    // 2. Always block an opponent's immediate 5-in-a-row (if legal for us)
    if let Some((bx, by)) = find_immediate_win(&mut work, opp, rule) {
        if check_forbidden(&mut work, bx, by, stone, rule).is_none() {
            return Some((bx, by));
        }
    }

    match difficulty {
        Difficulty::Beginner => choose_beginner(&mut work, stone, rule),
        Difficulty::Intermediate => choose_search(&mut work, stone, rule, 3, 12, 220, false),
        Difficulty::Advanced => choose_search(&mut work, stone, rule, 6, 15, 700, true),
    }
}

fn choose_beginner(board: &mut Board, stone: u8, rule: RuleSet) -> Option<(usize, usize)> {
    let cands = generate_candidates(board, stone, rule, 2, 16);
    if cands.is_empty() {
        return fallback_any_legal(board, stone, rule);
    }
    // If there's an urgent open-4 defense or attack, react most of the time
    if cands[0].2 >= 300_000 && rand_usize(10) < 8 {
        return Some((cands[0].0, cands[0].1));
    }
    // Otherwise pick softly among top 5 moves so beginners can outplay it
    let top_n = cands.len().min(5);
    let pick = rand_usize(top_n);
    Some((cands[pick].0, cands[pick].1))
}

fn choose_search(
    board: &mut Board,
    stone: u8,
    rule: RuleSet,
    max_depth: u8,
    branch_limit: usize,
    budget_ms: u64,
    use_vcf: bool,
) -> Option<(usize, usize)> {
    let start = Instant::now();
    let deadline = start + Duration::from_millis(budget_ms);

    // Advanced: check our own VCF forced win first!
    if use_vcf {
        let vcf_deadline = start + Duration::from_millis(160);
        let mut nodes = 0u32;
        if let Some(m) = vcf_search(board, stone, rule, 10, vcf_deadline, &mut nodes) {
            return Some(m);
        }
    }

    let cands = generate_candidates(board, stone, rule, 2, branch_limit);
    if cands.is_empty() {
        return fallback_any_legal(board, stone, rule);
    }
    if cands.len() == 1 {
        return Some((cands[0].0, cands[0].1));
    }

    let zobrist = ZobristTable::new();
    let root_hash = zobrist.hash_board(board);
    let mut ctx = SearchCtx {
        zobrist,
        tt: HashMap::with_capacity(16_384),
        deadline,
        aborted: false,
        rule,
        root_stone: stone,
        branch_limit,
    };

    let mut best_overall = (cands[0].0, cands[0].1);
    let opp = opponent(stone);

    // Iterative deepening: depth 2 -> max_depth within time budget
    let start_depth = if max_depth >= 3 { 2 } else { 1 };
    for depth in start_depth..=max_depth {
        ctx.aborted = false;
        let mut alpha = -INF;
        let beta = INF;
        let mut iter_best = best_overall;
        let mut iter_best_score = -INF;

        // Put previous iteration's best move first
        let mut ordered = cands.clone();
        if let Some(pos) = ordered
            .iter()
            .position(|&(x, y, _)| x == best_overall.0 && y == best_overall.1)
        {
            let top = ordered.remove(pos);
            ordered.insert(0, top);
        }

        for (x, y, _) in ordered {
            board.set(x, y, stone);
            let next_hash = root_hash ^ ctx.zobrist.keys[y][x][stone as usize];
            let score = if check_win_at(board, x, y, stone, rule).is_some() {
                WIN_SCORE + depth as i32 * 1000
            } else {
                -ctx.alphabeta(board, next_hash, depth - 1, -beta, -alpha, opp)
            };
            board.set(x, y, EMPTY);

            if ctx.aborted {
                break;
            }
            if score > iter_best_score {
                iter_best_score = score;
                iter_best = (x, y);
            }
            if score > alpha {
                alpha = score;
            }
        }

        if !ctx.aborted {
            best_overall = iter_best;
            if iter_best_score >= WIN_SCORE - 10_000 {
                break;
            }
        } else {
            break;
        }
    }

    let _ = ctx.root_stone;
    Some(best_overall)
}

fn fallback_any_legal(board: &mut Board, stone: u8, rule: RuleSet) -> Option<(usize, usize)> {
    for y in 0..BOARD_SIZE {
        for x in 0..BOARD_SIZE {
            if board.get(x, y) == EMPTY && check_forbidden(board, x, y, stone, rule).is_none() {
                return Some((x, y));
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::rules::WHITE;

    #[test]
    fn test_ai_completes_immediate_five() {
        let mut b = Board::new();
        for x in 4..8 {
            b.set(x, 7, WHITE);
        }
        b.set(3, 7, BLACK); // left end blocked, must play (8, 7)
        let m = choose_move(&b, WHITE, Difficulty::Advanced, RuleSet::Renju);
        assert_eq!(m, Some((8, 7)));
    }

    #[test]
    fn test_ai_blocks_opponent_four() {
        let mut b = Board::new();
        for x in 5..9 {
            b.set(x, 7, BLACK);
        }
        b.set(4, 7, WHITE);
        // Black threatens (9, 7) -> White MUST block (9, 7)
        let m = choose_move(&b, WHITE, Difficulty::Intermediate, RuleSet::Renju);
        assert_eq!(m, Some((9, 7)));
    }

    #[test]
    fn test_ai_never_plays_renju_forbidden() {
        let mut b = Board::new();
        // Set up 3-3 forbidden point at (7, 7) for Black
        b.set(6, 7, BLACK);
        b.set(8, 7, BLACK);
        b.set(7, 6, BLACK);
        b.set(7, 8, BLACK);
        b.set(0, 0, WHITE);
        b.set(0, 1, WHITE);
        let m = choose_move(&b, BLACK, Difficulty::Advanced, RuleSet::Renju).unwrap();
        assert_ne!(m, (7, 7));
        assert_eq!(check_forbidden(&mut b, m.0, m.1, BLACK, RuleSet::Renju), None);
    }
}
