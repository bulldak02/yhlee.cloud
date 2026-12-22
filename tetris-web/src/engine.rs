use std::collections::VecDeque;

use serde::{Deserialize, Serialize};

pub const BOARD_WIDTH: usize = 10;
pub const BOARD_HEIGHT: usize = 22; // rows 0..2 hidden buffer, 2..22 visible
pub const MAX_PLACEMENTS: usize = 5000;

/// Exact 32-bit Mulberry32 PRNG matching client `static/game.js`.
pub struct Mulberry32 {
    state: u32,
}

impl Mulberry32 {
    pub fn new(seed: u32) -> Self {
        Self { state: seed }
    }

    pub fn next_u32(&mut self) -> u32 {
        self.state = self.state.wrapping_add(0x6D2B_79F5);
        let mut t = self.state;
        t = (t ^ (t >> 15)).wrapping_mul(t | 1);
        t ^= t.wrapping_add((t ^ (t >> 7)).wrapping_mul(t | 61));
        t ^ (t >> 14)
    }
}

/// Deterministic 7-Bag randomizer: 0=I, 1=O, 2=T, 3=S, 4=Z, 5=J, 6=L.
pub struct SevenBag {
    rng: Mulberry32,
    bag: Vec<u8>,
}

impl SevenBag {
    pub fn new(seed: u32) -> Self {
        Self {
            rng: Mulberry32::new(seed),
            bag: Vec::with_capacity(7),
        }
    }

    fn refill(&mut self) {
        let mut pieces = [0u8, 1, 2, 3, 4, 5, 6];
        for i in (1..7).rev() {
            let j = (self.rng.next_u32() as usize) % (i + 1);
            pieces.swap(i, j);
        }
        // Push in reverse so `pop()` yields pieces[0], pieces[1], ...
        for &p in pieces.iter().rev() {
            self.bag.push(p);
        }
    }

    pub fn next_piece(&mut self) -> u8 {
        if self.bag.is_empty() {
            self.refill();
        }
        self.bag.pop().unwrap()
    }
}

/// Standard SRS 4-rotation cell offsets (dx, dy) for each tetromino 0..7.
pub fn piece_cells(kind: u8, rot: u8) -> [(i8, i8); 4] {
    match (kind, rot & 3) {
        // I
        (0, 0) => [(0, 1), (1, 1), (2, 1), (3, 1)],
        (0, 1) => [(2, 0), (2, 1), (2, 2), (2, 3)],
        (0, 2) => [(0, 2), (1, 2), (2, 2), (3, 2)],
        (0, 3) => [(1, 0), (1, 1), (1, 2), (1, 3)],
        // O
        (1, _) => [(1, 0), (2, 0), (1, 1), (2, 1)],
        // T
        (2, 0) => [(1, 0), (0, 1), (1, 1), (2, 1)],
        (2, 1) => [(1, 0), (1, 1), (2, 1), (1, 2)],
        (2, 2) => [(0, 1), (1, 1), (2, 1), (1, 2)],
        (2, 3) => [(1, 0), (0, 1), (1, 1), (1, 2)],
        // S
        (3, 0) => [(1, 0), (2, 0), (0, 1), (1, 1)],
        (3, 1) => [(1, 0), (1, 1), (2, 1), (2, 2)],
        (3, 2) => [(1, 1), (2, 1), (0, 2), (1, 2)],
        (3, 3) => [(0, 0), (0, 1), (1, 1), (1, 2)],
        // Z
        (4, 0) => [(0, 0), (1, 0), (1, 1), (2, 1)],
        (4, 1) => [(2, 0), (1, 1), (2, 1), (1, 2)],
        (4, 2) => [(0, 1), (1, 1), (1, 2), (2, 2)],
        (4, 3) => [(1, 0), (0, 1), (1, 1), (0, 2)],
        // J
        (5, 0) => [(0, 0), (0, 1), (1, 1), (2, 1)],
        (5, 1) => [(1, 0), (2, 0), (1, 1), (1, 2)],
        (5, 2) => [(0, 1), (1, 1), (2, 1), (2, 2)],
        (5, 3) => [(1, 0), (1, 1), (0, 2), (1, 2)],
        // L
        (6, 0) => [(2, 0), (0, 1), (1, 1), (2, 1)],
        (6, 1) => [(1, 0), (1, 1), (1, 2), (2, 2)],
        (6, 2) => [(0, 1), (1, 1), (2, 1), (0, 2)],
        (6, 3) => [(0, 0), (1, 0), (1, 1), (1, 2)],
        _ => [(0, 0); 4],
    }
}

/// SRS wall-kick offsets (dx, dy) in screen coords (+y is down).
fn wall_kicks(kind: u8, from_rot: u8, to_rot: u8) -> &'static [(i8, i8)] {
    if kind == 1 {
        return &[(0, 0)];
    }
    if kind == 0 {
        return match (from_rot & 3, to_rot & 3) {
            (0, 1) => &[(0, 0), (-2, 0), (1, 0), (-2, 1), (1, -2)],
            (1, 0) => &[(0, 0), (2, 0), (-1, 0), (2, -1), (-1, 2)],
            (1, 2) => &[(0, 0), (-1, 0), (2, 0), (-1, -2), (2, 1)],
            (2, 1) => &[(0, 0), (1, 0), (-2, 0), (1, 2), (-2, -1)],
            (2, 3) => &[(0, 0), (2, 0), (-1, 0), (2, -1), (-1, 2)],
            (3, 2) => &[(0, 0), (-2, 0), (1, 0), (-2, 1), (1, -2)],
            (3, 0) => &[(0, 0), (1, 0), (-2, 0), (1, 2), (-2, -1)],
            (0, 3) => &[(0, 0), (-1, 0), (2, 0), (-1, -2), (2, 1)],
            _ => &[(0, 0)],
        };
    }
    match (from_rot & 3, to_rot & 3) {
        (0, 1) => &[(0, 0), (-1, 0), (-1, -1), (0, 2), (-1, 2)],
        (1, 0) => &[(0, 0), (1, 0), (1, 1), (0, -2), (1, -2)],
        (1, 2) => &[(0, 0), (1, 0), (1, 1), (0, -2), (1, -2)],
        (2, 1) => &[(0, 0), (-1, 0), (-1, -1), (0, 2), (-1, 2)],
        (2, 3) => &[(0, 0), (1, 0), (1, -1), (0, 2), (1, 2)],
        (3, 2) => &[(0, 0), (-1, 0), (-1, 1), (0, -2), (-1, -2)],
        (3, 0) => &[(0, 0), (-1, 0), (-1, 1), (0, -2), (-1, -2)],
        (0, 3) => &[(0, 0), (1, 0), (1, -1), (0, 2), (1, 2)],
        _ => &[(0, 0)],
    }
}

#[derive(Debug, Clone, Deserialize)]
pub struct Placement {
    #[serde(default)]
    pub hold: bool,
    pub rot: u8,
    pub x: i8,
    pub y: i8,
    #[serde(default)]
    pub soft: u8,
    #[serde(default)]
    pub hard: u8,
}

#[derive(Debug, Clone, Serialize)]
pub struct VerifiedResult {
    pub score: i64,
    pub lines: i64,
    pub level: i64,
    pub pieces: i64,
}

fn fits(board: &[[u8; BOARD_WIDTH]; BOARD_HEIGHT], kind: u8, rot: u8, x: i8, y: i8) -> bool {
    for (dx, dy) in piece_cells(kind, rot) {
        let cx = x + dx;
        let cy = y + dy;
        if cx < 0 || cx >= BOARD_WIDTH as i8 || cy < 0 || cy >= BOARD_HEIGHT as i8 {
            return false;
        }
        if board[cy as usize][cx as usize] != 0 {
            return false;
        }
    }
    true
}

/// Verifies that `(target_x, target_y, target_rot)` is reachable from spawn `(3, 0, 0)`
/// via legal Tetris moves (left, right, down, SRS CW/CCW rotations with wall kicks).
fn is_reachable(
    board: &[[u8; BOARD_WIDTH]; BOARD_HEIGHT],
    kind: u8,
    target_x: i8,
    target_y: i8,
    target_rot: u8,
) -> bool {
    let sx: i8 = 3;
    let sy: i8 = 0;
    let srot: u8 = 0;
    if !fits(board, kind, srot, sx, sy) {
        return false;
    }

    let idx = |x: i8, y: i8, r: u8| -> Option<usize> {
        if !(-2..=9).contains(&x) || !(0..=21).contains(&y) {
            return None;
        }
        Some((((x + 2) as usize) * 22 + (y as usize)) * 4 + ((r & 3) as usize))
    };

    let mut visited = [false; 12 * 22 * 4];
    let mut queue = VecDeque::with_capacity(256);

    let Some(start_i) = idx(sx, sy, srot) else {
        return false;
    };
    visited[start_i] = true;
    queue.push_back((sx, sy, srot));

    while let Some((x, y, r)) = queue.pop_front() {
        if x == target_x && y == target_y && r == (target_rot & 3) {
            return true;
        }

        // Translations: left, right, down
        for (nx, ny) in [(x - 1, y), (x + 1, y), (x, y + 1)] {
            if let Some(vi) = idx(nx, ny, r) {
                if !visited[vi] && fits(board, kind, r, nx, ny) {
                    visited[vi] = true;
                    queue.push_back((nx, ny, r));
                }
            }
        }

        // SRS CW & CCW rotations (first valid kick matches real gameplay)
        for nr in [(r + 1) & 3, (r + 3) & 3] {
            for &(kx, ky) in wall_kicks(kind, r, nr) {
                let nx = x + kx;
                let ny = y + ky;
                if fits(board, kind, nr, nx, ny) {
                    if let Some(vi) = idx(nx, ny, nr) {
                        if !visited[vi] {
                            visited[vi] = true;
                            queue.push_back((nx, ny, nr));
                        }
                    }
                    break;
                }
            }
        }
    }

    false
}

/// Authoritatively replays placements from `seed` and computes the exact verified score.
pub fn replay_and_verify(
    seed: u32,
    placements: &[Placement],
    real_elapsed_ms: u64,
) -> Result<VerifiedResult, &'static str> {
    if placements.is_empty() {
        return Err("최소 1개 이상의 블록 배치 기록이 필요합니다.");
    }
    if placements.len() > MAX_PLACEMENTS {
        return Err("허용된 최대 기록 길이를 초과했습니다.");
    }

    // Speed sanity check: human peak is ~5-6 PPS; cap at 12.5 PPS (80ms/piece)
    let min_realistic_ms = (placements.len() as u64).saturating_mul(80);
    if placements.len() >= 10 && real_elapsed_ms < min_realistic_ms {
        return Err("비정상적으로 빠른 플레이 속도가 감지되어 기록이 거부되었습니다.");
    }

    let mut bag = SevenBag::new(seed);
    let mut board = [[0u8; BOARD_WIDTH]; BOARD_HEIGHT];
    let mut hold_piece: Option<u8> = None;

    let mut score: i64 = 0;
    let mut lines: i64 = 0;
    let mut level: i64 = 1;
    let mut combo: i64 = -1;
    let mut b2b: bool = false;

    for p in placements {
        if p.rot > 3 {
            return Err("유효하지 않은 회전 상태입니다.");
        }

        let mut active = bag.next_piece();
        if p.hold {
            if let Some(prev_hold) = hold_piece {
                hold_piece = Some(active);
                active = prev_hold;
            } else {
                hold_piece = Some(active);
                active = bag.next_piece();
            }
        }

        // Validate placement bounds, non-overlap, groundedness, and BFS reachability
        if !fits(&board, active, p.rot, p.x, p.y) {
            return Err("유효하지 않은 블록 배치(충돌/범위 초과)가 감지되었습니다.");
        }
        if fits(&board, active, p.rot, p.x, p.y + 1) {
            return Err("공중에 떠 있는 비정상 블록 배치가 감지되었습니다.");
        }
        if !is_reachable(&board, active, p.x, p.y, p.rot) {
            return Err("도달 불가능한 블록 이동이 감지되었습니다.");
        }

        // Validate drop distance bonus (cannot exceed actual vertical descent)
        let max_drop = (p.y.max(0) as u16) + 2;
        if (p.soft as u16) + (p.hard as u16) > max_drop || p.soft > 22 || p.hard > 22 {
            return Err("비정상적인 드롭 점수 조작이 감지되었습니다.");
        }
        score += (p.soft as i64) + (p.hard as i64) * 2;

        // Lock piece onto board
        for (dx, dy) in piece_cells(active, p.rot) {
            let cx = (p.x + dx) as usize;
            let cy = (p.y + dy) as usize;
            board[cy][cx] = active + 1;
        }

        // Clear full rows
        let mut cleared: i64 = 0;
        let mut write_row = BOARD_HEIGHT - 1;
        for read_row in (0..BOARD_HEIGHT).rev() {
            if board[read_row].iter().all(|&cell| cell != 0) {
                cleared += 1;
            } else {
                if write_row != read_row {
                    board[write_row] = board[read_row];
                }
                if write_row > 0 {
                    write_row -= 1;
                }
            }
        }
        for row in board.iter_mut().take(cleared as usize) {
            *row = [0u8; BOARD_WIDTH];
        }

        if cleared > 0 {
            let base = match cleared {
                1 => 100,
                2 => 300,
                3 => 500,
                4 => 800,
                _ => 0,
            };
            let is_difficult = cleared == 4;
            let line_points = if is_difficult && b2b {
                (base * 3) / 2
            } else {
                base
            };
            score += line_points * level;
            b2b = is_difficult;

            combo += 1;
            if combo >= 1 {
                score += 50 * combo * level;
            }

            lines += cleared;
            level = 1 + (lines / 10);
        } else {
            combo = -1;
        }
    }

    Ok(VerifiedResult {
        score,
        lines,
        level,
        pieces: placements.len() as i64,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_mulberry32_and_7bag_deterministic() {
        let mut bag1 = SevenBag::new(123456);
        let mut bag2 = SevenBag::new(123456);
        let seq1: Vec<u8> = (0..14).map(|_| bag1.next_piece()).collect();
        let seq2: Vec<u8> = (0..14).map(|_| bag2.next_piece()).collect();
        assert_eq!(seq1, seq2);
        // Each bag of 7 contains all pieces 0..7 exactly once
        let mut first_bag = seq1[0..7].to_vec();
        first_bag.sort();
        assert_eq!(first_bag, vec![0, 1, 2, 3, 4, 5, 6]);
    }

    #[test]
    fn test_valid_drop_and_forged_drop_rejection() {
        let seed = 42;
        let mut bag = SevenBag::new(seed);
        let first = bag.next_piece();
        // Find landing y at spawn x=3, rot=0
        let board = [[0u8; BOARD_WIDTH]; BOARD_HEIGHT];
        let mut y = 0i8;
        while fits(&board, first, 0, 3, y + 1) {
            y += 1;
        }

        // Valid hard drop
        let ok = replay_and_verify(
            seed,
            &[Placement {
                hold: false,
                rot: 0,
                x: 3,
                y,
                soft: 0,
                hard: y as u8,
            }],
            1000,
        )
        .expect("valid placement should pass");
        assert_eq!(ok.score, (y as i64) * 2);
        assert_eq!(ok.pieces, 1);

        // Floating mid-air piece must be rejected
        assert!(replay_and_verify(
            seed,
            &[Placement {
                hold: false,
                rot: 0,
                x: 3,
                y: 5,
                soft: 0,
                hard: 5,
            }],
            1000,
        )
        .is_err());

        // Inflated drop points must be rejected
        assert!(replay_and_verify(
            seed,
            &[Placement {
                hold: false,
                rot: 0,
                x: 3,
                y,
                soft: 22,
                hard: 22,
            }],
            1000,
        )
        .is_err());
    }

    #[test]
    fn test_speed_hack_rejected() {
        let seed = 999;
        let mut bag = SevenBag::new(seed);
        let mut board = [[0u8; BOARD_WIDTH]; BOARD_HEIGHT];
        let mut moves = Vec::new();
        // Drop 12 pieces cleanly to test speed limit
        for step in 0..12 {
            let p = bag.next_piece();
            let col = ((step % 3) * 3) as i8;
            let mut y = 0i8;
            while fits(&board, p, 0, col, y + 1) {
                y += 1;
            }
            if !fits(&board, p, 0, col, y) {
                break;
            }
            for (dx, dy) in piece_cells(p, 0) {
                board[(y + dy) as usize][(col + dx) as usize] = p + 1;
            }
            moves.push(Placement {
                hold: false,
                rot: 0,
                x: col,
                y,
                soft: 0,
                hard: y as u8,
            });
        }
        assert!(moves.len() >= 10);
        // 50ms total for >= 10 pieces -> rejected
        assert!(replay_and_verify(seed, &moves, 50).is_err());
        // 5000ms total -> accepted
        assert!(replay_and_verify(seed, &moves, 5000).is_ok());
    }
}
