use serde::{Deserialize, Serialize};

pub const BOARD_SIZE: usize = 15;
pub const EMPTY: u8 = 0;
pub const BLACK: u8 = 1;
pub const WHITE: u8 = 2;

pub const DIRS: [(isize, isize); 4] = [(1, 0), (0, 1), (1, 1), (1, -1)];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum RuleSet {
    Renju,
    Free,
}

impl Default for RuleSet {
    fn default() -> Self {
        Self::Renju
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum ForbiddenReason {
    Overline,
    DoubleFour,
    DoubleThree,
}

impl ForbiddenReason {
    pub fn label_ko(self) -> &'static str {
        match self {
            Self::Overline => "장목(6목 이상) 금수",
            Self::DoubleFour => "4·4 금수",
            Self::DoubleThree => "3·3 금수",
        }
    }
}

#[derive(Debug, Clone)]
pub struct Board {
    pub cells: [u8; BOARD_SIZE * BOARD_SIZE],
    pub move_count: usize,
}

impl Board {
    pub fn new() -> Self {
        Self {
            cells: [EMPTY; BOARD_SIZE * BOARD_SIZE],
            move_count: 0,
        }
    }

    #[inline]
    pub fn get(&self, x: usize, y: usize) -> u8 {
        self.cells[y * BOARD_SIZE + x]
    }

    #[inline]
    pub fn set(&mut self, x: usize, y: usize, stone: u8) {
        let idx = y * BOARD_SIZE + x;
        let prev = self.cells[idx];
        self.cells[idx] = stone;
        if prev == EMPTY && stone != EMPTY {
            self.move_count += 1;
        } else if prev != EMPTY && stone == EMPTY {
            self.move_count = self.move_count.saturating_sub(1);
        }
    }

    pub fn is_full(&self) -> bool {
        self.move_count >= BOARD_SIZE * BOARD_SIZE
    }

    pub fn to_grid(&self) -> Vec<Vec<u8>> {
        (0..BOARD_SIZE)
            .map(|y| self.cells[y * BOARD_SIZE..(y + 1) * BOARD_SIZE].to_vec())
            .collect()
    }
}

#[inline]
pub fn opponent(stone: u8) -> u8 {
    if stone == BLACK {
        WHITE
    } else {
        BLACK
    }
}

#[inline]
pub fn in_bounds(x: isize, y: isize) -> bool {
    x >= 0 && y >= 0 && (x as usize) < BOARD_SIZE && (y as usize) < BOARD_SIZE
}

/// Count contiguous stones of `stone` through (x, y) in direction (dx, dy), assuming (x, y) has `stone`.
pub fn line_length(board: &Board, x: usize, y: usize, dx: isize, dy: isize, stone: u8) -> usize {
    let mut count = 1usize;
    for dir in [-1isize, 1isize] {
        let mut cx = x as isize + dx * dir;
        let mut cy = y as isize + dy * dir;
        while in_bounds(cx, cy) && board.get(cx as usize, cy as usize) == stone {
            count += 1;
            cx += dx * dir;
            cy += dy * dir;
        }
    }
    count
}

/// Check if placing `stone` at (x, y) (already placed on `board`) wins under `rule`.
/// Returns winning coordinates if won.
pub fn check_win_at(
    board: &Board,
    x: usize,
    y: usize,
    stone: u8,
    rule: RuleSet,
) -> Option<Vec<(usize, usize)>> {
    if board.get(x, y) != stone {
        return None;
    }
    for (dx, dy) in DIRS {
        let mut pts = vec![(x, y)];
        for dir in [-1isize, 1isize] {
            let mut cx = x as isize + dx * dir;
            let mut cy = y as isize + dy * dir;
            while in_bounds(cx, cy) && board.get(cx as usize, cy as usize) == stone {
                pts.push((cx as usize, cy as usize));
                cx += dx * dir;
                cy += dy * dir;
            }
        }
        let exact_five_only = rule == RuleSet::Renju && stone == BLACK;
        if (exact_five_only && pts.len() == 5) || (!exact_five_only && pts.len() >= 5) {
            pts.sort();
            return Some(pts);
        }
    }
    None
}

/// Check if `board` has an exact 5-in-a-row through (x, y) for `stone` (assuming placed).
fn is_exact_five(board: &Board, x: usize, y: usize, stone: u8) -> bool {
    DIRS.iter()
        .any(|&(dx, dy)| line_length(board, x, y, dx, dy, stone) == 5)
}

/// Check if placing BLACK at (x, y) makes an overline (6+ in a row) in any direction.
fn is_overline(board: &Board, x: usize, y: usize) -> bool {
    DIRS.iter()
        .any(|&(dx, dy)| line_length(board, x, y, dx, dy, BLACK) > 5)
}

/// Count how many distinct "four" threats (positions where BLACK can immediately make exact 5)
/// are created along line `(dx, dy)` passing through `(x, y)` (BLACK already placed at `(x, y)`).
/// Returns 0, 1, or 2 (two separate fours on one line, e.g. `B_BBB_B`, count as double-four!).
fn count_fours_in_dir(board: &mut Board, x: usize, y: usize, dx: isize, dy: isize) -> usize {
    // Collect empty spots within distance 4 along this axis that complete an exact 5 through (x, y)
    let mut win_spots: Vec<(usize, usize)> = Vec::new();
    for step in -4isize..=4isize {
        if step == 0 {
            continue;
        }
        let cx = x as isize + dx * step;
        let cy = y as isize + dy * step;
        if !in_bounds(cx, cy) {
            continue;
        }
        let (ux, uy) = (cx as usize, cy as usize);
        if board.get(ux, uy) != EMPTY {
            continue;
        }
        board.set(ux, uy, BLACK);
        let len = line_length(board, ux, uy, dx, dy, BLACK);
        // Verify (x, y) is part of that exact-5 segment
        let includes_origin = if len == 5 {
            // Walk from (ux, uy) in both directions to see if (x, y) is reached
            let mut found = false;
            for dir in [-1isize, 1isize] {
                let mut tx = ux as isize + dx * dir;
                let mut ty = uy as isize + dy * dir;
                while in_bounds(tx, ty) && board.get(tx as usize, ty as usize) == BLACK {
                    if tx as usize == x && ty as usize == y {
                        found = true;
                        break;
                    }
                    tx += dx * dir;
                    ty += dy * dir;
                }
            }
            found
        } else {
            false
        };
        board.set(ux, uy, EMPTY);
        if includes_origin {
            win_spots.push((ux, uy));
        }
    }

    if win_spots.is_empty() {
        return 0;
    }
    if win_spots.len() == 1 {
        return 1;
    }
    // Two winning spots on the same line:
    // If they belong to the same single open-four (e.g. `_BBBB_`), distance between them is 5 -> that's ONE open-four!
    // If distance != 5 (e.g. `B_BBB_B`, distance 6, or `BB_BB_BB`), those are TWO distinct fours on the same line!
    let (x0, y0) = win_spots[0];
    let (x1, y1) = win_spots[win_spots.len() - 1];
    let dist = (x1 as isize - x0 as isize)
        .abs()
        .max((y1 as isize - y0 as isize).abs());
    if win_spots.len() == 2 && dist == 5 {
        // Check all 4 cells strictly between win_spots[0] and win_spots[1] are BLACK
        let sx = (x1 as isize - x0 as isize).signum();
        let sy = (y1 as isize - y0 as isize).signum();
        let all_black = (1..5).all(|k| {
            let bx = (x0 as isize + sx * k) as usize;
            let by = (y0 as isize + sy * k) as usize;
            board.get(bx, by) == BLACK
        });
        if all_black {
            return 1;
        }
    }
    2
}

/// Check if `(x, y)` (already BLACK) creates an **open four** (`_BBBB_` with both ends making exact 5) in direction `(dx, dy)`.
fn is_open_four_in_dir(board: &mut Board, x: usize, y: usize, dx: isize, dy: isize) -> bool {
    let mut win_spots: Vec<(usize, usize)> = Vec::new();
    for step in -4isize..=4isize {
        if step == 0 {
            continue;
        }
        let cx = x as isize + dx * step;
        let cy = y as isize + dy * step;
        if !in_bounds(cx, cy) {
            continue;
        }
        let (ux, uy) = (cx as usize, cy as usize);
        if board.get(ux, uy) != EMPTY {
            continue;
        }
        board.set(ux, uy, BLACK);
        let len = line_length(board, ux, uy, dx, dy, BLACK);
        let includes_origin = if len == 5 {
            let mut found = false;
            for dir in [-1isize, 1isize] {
                let mut tx = ux as isize + dx * dir;
                let mut ty = uy as isize + dy * dir;
                while in_bounds(tx, ty) && board.get(tx as usize, ty as usize) == BLACK {
                    if tx as usize == x && ty as usize == y {
                        found = true;
                        break;
                    }
                    tx += dx * dir;
                    ty += dy * dir;
                }
            }
            found
        } else {
            false
        };
        board.set(ux, uy, EMPTY);
        if includes_origin {
            win_spots.push((ux, uy));
        }
    }
    if win_spots.len() != 2 {
        return false;
    }
    let (x0, y0) = win_spots[0];
    let (x1, y1) = win_spots[1];
    let dist = (x1 as isize - x0 as isize)
        .abs()
        .max((y1 as isize - y0 as isize).abs());
    if dist != 5 {
        return false;
    }
    let sx = (x1 as isize - x0 as isize).signum();
    let sy = (y1 as isize - y0 as isize).signum();
    (1..5).all(|k| {
        let bx = (x0 as isize + sx * k) as usize;
        let by = (y0 as isize + sy * k) as usize;
        board.get(bx, by) == BLACK
    })
}

/// Check if `(x, y)` (already BLACK) creates a valid **open three** in direction `(dx, dy)`
/// (i.e., there exists an empty point on this line where placing BLACK creates a legal, non-forbidden open four).
fn is_open_three_in_dir(
    board: &mut Board,
    x: usize,
    y: usize,
    dx: isize,
    dy: isize,
    depth: u8,
) -> bool {
    // If this direction already forms a four, it is NOT an open three.
    if count_fours_in_dir(board, x, y, dx, dy) > 0 {
        return false;
    }
    for step in -3isize..=3isize {
        if step == 0 {
            continue;
        }
        let cx = x as isize + dx * step;
        let cy = y as isize + dy * step;
        if !in_bounds(cx, cy) {
            continue;
        }
        let (ux, uy) = (cx as usize, cy as usize);
        if board.get(ux, uy) != EMPTY {
            continue;
        }
        // Only check if placing BLACK at (ux, uy) forms an open-four along (dx, dy) AND (ux, uy) itself is not forbidden!
        board.set(ux, uy, BLACK);
        let forms_open4 = is_open_four_in_dir(board, ux, uy, dx, dy);
        let includes_origin = if forms_open4 {
            // Confirm (x, y) is contiguous with (ux, uy) in the 4-stone run
            let mut found = false;
            for dir in [-1isize, 1isize] {
                let mut tx = ux as isize + dx * dir;
                let mut ty = uy as isize + dy * dir;
                while in_bounds(tx, ty) && board.get(tx as usize, ty as usize) == BLACK {
                    if tx as usize == x && ty as usize == y {
                        found = true;
                        break;
                    }
                    tx += dx * dir;
                    ty += dy * dir;
                }
            }
            found
        } else {
            false
        };
        board.set(ux, uy, EMPTY);

        if includes_origin {
            // Check whether (ux, uy) is a legal (non-forbidden) move for BLACK
            if depth == 0 || check_black_forbidden_inner(board, ux, uy, depth - 1).is_none() {
                return true;
            }
        }
    }
    false
}

fn check_black_forbidden_inner(
    board: &mut Board,
    x: usize,
    y: usize,
    depth: u8,
) -> Option<ForbiddenReason> {
    if board.get(x, y) != EMPTY {
        return None;
    }
    board.set(x, y, BLACK);

    // Exact 5 ALWAYS wins in Renju, even if it also looks like 3-3 or 4-4!
    if is_exact_five(board, x, y, BLACK) {
        board.set(x, y, EMPTY);
        return None;
    }

    if is_overline(board, x, y) {
        board.set(x, y, EMPTY);
        return Some(ForbiddenReason::Overline);
    }

    let mut four_count = 0usize;
    for &(dx, dy) in &DIRS {
        four_count += count_fours_in_dir(board, x, y, dx, dy);
        if four_count >= 2 {
            board.set(x, y, EMPTY);
            return Some(ForbiddenReason::DoubleFour);
        }
    }

    let mut three_count = 0usize;
    for &(dx, dy) in &DIRS {
        if is_open_three_in_dir(board, x, y, dx, dy, depth) {
            three_count += 1;
            if three_count >= 2 {
                board.set(x, y, EMPTY);
                return Some(ForbiddenReason::DoubleThree);
            }
        }
    }

    board.set(x, y, EMPTY);
    None
}

/// Public forbidden check for placing `stone` at empty `(x, y)` under `rule`.
pub fn check_forbidden(
    board: &mut Board,
    x: usize,
    y: usize,
    stone: u8,
    rule: RuleSet,
) -> Option<ForbiddenReason> {
    if rule != RuleSet::Renju || stone != BLACK {
        return None;
    }
    check_black_forbidden_inner(board, x, y, 2)
}

/// Compute all currently forbidden points for BLACK (returns empty list for Free rule or WHITE turn).
pub fn all_forbidden_points(board: &Board, next_stone: u8, rule: RuleSet) -> Vec<(usize, usize)> {
    if rule != RuleSet::Renju || next_stone != BLACK || board.move_count < 4 {
        return Vec::new();
    }
    let mut scratch = board.clone();
    let mut out = Vec::new();
    for y in 0..BOARD_SIZE {
        for x in 0..BOARD_SIZE {
            if scratch.get(x, y) == EMPTY && check_black_forbidden_inner(&mut scratch, x, y, 2).is_some()
            {
                out.push((x, y));
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_exact_five_wins_and_overline_forbidden_for_black() {
        let mut b = Board::new();
        // B B _ B B B -> placing at (2, 7) makes 6 in a row (overline)
        for x in [0, 1, 3, 4, 5] {
            b.set(x, 7, BLACK);
        }
        assert_eq!(
            check_forbidden(&mut b, 2, 7, BLACK, RuleSet::Renju),
            Some(ForbiddenReason::Overline)
        );
        // Under Free rule, not forbidden
        assert_eq!(check_forbidden(&mut b, 2, 7, BLACK, RuleSet::Free), None);
        // White has no overline restriction even in Renju
        let mut bw = Board::new();
        for x in [0, 1, 3, 4, 5] {
            bw.set(x, 7, WHITE);
        }
        assert_eq!(check_forbidden(&mut bw, 2, 7, WHITE, RuleSet::Renju), None);
        bw.set(2, 7, WHITE);
        assert!(check_win_at(&bw, 2, 7, WHITE, RuleSet::Renju).is_some());
    }

    #[test]
    fn test_double_three_forbidden() {
        let mut b = Board::new();
        // Horizontal open-3 candidate: (6,7), (8,7) with center (7,7) empty
        b.set(6, 7, BLACK);
        b.set(8, 7, BLACK);
        // Vertical open-3 candidate: (7,6), (7,8)
        b.set(7, 6, BLACK);
        b.set(7, 8, BLACK);
        assert_eq!(
            check_forbidden(&mut b, 7, 7, BLACK, RuleSet::Renju),
            Some(ForbiddenReason::DoubleThree)
        );
        // Block one end of vertical line so it's no longer open-3
        b.set(7, 5, WHITE);
        assert_eq!(check_forbidden(&mut b, 7, 7, BLACK, RuleSet::Renju), None);
    }

    #[test]
    fn test_double_four_forbidden_and_five_overrides() {
        let mut b = Board::new();
        // Horizontal 3 stones + vertical 3 stones meeting at (7,7) -> 4-4
        b.set(4, 7, BLACK);
        b.set(5, 7, BLACK);
        b.set(6, 7, BLACK);
        b.set(7, 4, BLACK);
        b.set(7, 5, BLACK);
        b.set(7, 6, BLACK);
        assert_eq!(
            check_forbidden(&mut b, 7, 7, BLACK, RuleSet::Renju),
            Some(ForbiddenReason::DoubleFour)
        );

        // If (7,7) also completes an exact 5 diagonally, exact 5 overrides forbidden!
        b.set(3, 3, BLACK);
        b.set(4, 4, BLACK);
        b.set(5, 5, BLACK);
        b.set(6, 6, BLACK);
        assert_eq!(check_forbidden(&mut b, 7, 7, BLACK, RuleSet::Renju), None);
    }
}
