use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};

use crate::ai::Difficulty;

pub const BOARD_W: usize = 9;
pub const BOARD_H: usize = 10;

pub const CHO: u8 = 1; // 초 (초록, 선공, 아래 y=6..9)
pub const HAN: u8 = 2; // 한 (빨강, 후공, 위 y=0..3, 덤 +1.5)

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Formation {
    Msms, // 마상마상 (왼 마상, 오른 마상)
    Smsm, // 상마상마 (왼 상마, 오른 상마)
    Mssm, // 마상상마 (안상 / 원앙마)
    Smms, // 상마마상 (바깥상)
}

impl Default for Formation {
    fn default() -> Self {
        Formation::Msms
    }
}

impl Formation {
    pub fn parse_opt(s: Option<&str>) -> Self {
        match s.unwrap_or("msms").to_ascii_lowercase().as_str() {
            "smsm" => Formation::Smsm,
            "mssm" => Formation::Mssm,
            "smms" => Formation::Smms,
            _ => Formation::Msms,
        }
    }

    pub fn label_ko(self) -> &'static str {
        match self {
            Formation::Msms => "마상마상",
            Formation::Smsm => "상마상마",
            Formation::Mssm => "마상상마",
            Formation::Smms => "상마마상",
        }
    }

    /// Returns `(x=1, x=2, x=6, x=7)` piece kinds for the given side.
    /// For Han (top, looking downward), left/right mirrors naturally.
    fn slots(self, side: u8) -> [JanggiKind; 4] {
        use JanggiKind::{Elephant as E, Horse as H};
        let cho_slots = match self {
            Formation::Msms => [H, E, H, E],
            Formation::Smsm => [E, H, E, H],
            Formation::Mssm => [H, E, E, H],
            Formation::Smms => [E, H, H, E],
        };
        if side == CHO {
            cho_slots
        } else {
            // Mirror left/right from Han's perspective
            [cho_slots[3], cho_slots[2], cho_slots[1], cho_slots[0]]
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum JanggiKind {
    King,     // 궁 (楚 / 漢)
    Chariot,  // 차 (車) - 13점
    Cannon,   // 포 (包) - 7점
    Horse,    // 마 (馬) - 5점
    Elephant, // 상 (象) - 3점
    Guard,    // 사 (士) - 3점
    Soldier,  // 졸/병 (卒/兵) - 2점
}

impl JanggiKind {
    /// Official Korean Janggi Association piece points (x10 to avoid floats internally).
    pub fn score_x10(self) -> i32 {
        match self {
            JanggiKind::Chariot => 130,
            JanggiKind::Cannon => 70,
            JanggiKind::Horse => 50,
            JanggiKind::Elephant => 30,
            JanggiKind::Guard => 30,
            JanggiKind::Soldier => 20,
            JanggiKind::King => 0,
        }
    }

    pub fn ai_value(self) -> i32 {
        match self {
            JanggiKind::Chariot => 1300,
            JanggiKind::Cannon => 700,
            JanggiKind::Horse => 500,
            JanggiKind::Elephant => 320,
            JanggiKind::Guard => 300,
            JanggiKind::Soldier => 200,
            JanggiKind::King => 50000,
        }
    }

    pub fn label_ko(self, side: u8) -> &'static str {
        match self {
            JanggiKind::King => if side == CHO { "초(楚)" } else { "한(漢)" },
            JanggiKind::Chariot => "차(車)",
            JanggiKind::Cannon => "포(包)",
            JanggiKind::Horse => "마(馬)",
            JanggiKind::Elephant => "상(象)",
            JanggiKind::Guard => "사(士)",
            JanggiKind::Soldier => if side == CHO { "졸(卒)" } else { "병(兵)" },
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct JanggiPiece {
    pub side: u8,
    pub kind: JanggiKind,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct JanggiMove {
    pub fx: usize,
    pub fy: usize,
    pub tx: usize,
    pub ty: usize,
    pub is_pass: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct JanggiMoveRecord {
    pub fx: usize,
    pub fy: usize,
    pub tx: usize,
    pub ty: usize,
    pub is_pass: bool,
    pub side: u8,
    pub piece: Option<JanggiKind>,
    pub captured: Option<JanggiKind>,
    pub label: String,
    pub seq: usize,
}

#[derive(Debug, Clone)]
pub struct JanggiState {
    pub board: [Option<JanggiPiece>; BOARD_W * BOARD_H], // idx = y * 9 + x
    pub turn: u8,
    pub cho_formation: Formation,
    pub han_formation: Formation,
    pub consecutive_passes: u8,
    pub captured_by_cho: Vec<JanggiKind>,
    pub captured_by_han: Vec<JanggiKind>,
}

pub fn opponent(side: u8) -> u8 {
    if side == CHO {
        HAN
    } else {
        CHO
    }
}

fn in_bounds(x: isize, y: isize) -> bool {
    (0..BOARD_W as isize).contains(&x) && (0..BOARD_H as isize).contains(&y)
}

fn in_han_palace(x: usize, y: usize) -> bool {
    (3..=5).contains(&x) && (0..=2).contains(&y)
}

fn in_cho_palace(x: usize, y: usize) -> bool {
    (3..=5).contains(&x) && (7..=9).contains(&y)
}

fn in_own_palace(side: u8, x: usize, y: usize) -> bool {
    if side == CHO {
        in_cho_palace(x, y)
    } else {
        in_han_palace(x, y)
    }
}

/// Palace diagonal adjacency (exact Korean Janggi rule: diagonals connect only the center
/// `(4,1)`/`(4,8)` with the 4 corners, never edge-midpoints!).
fn palace_diag_neighbors(x: usize, y: usize) -> &'static [(usize, usize)] {
    match (x, y) {
        // Han palace (top)
        (4, 1) => &[(3, 0), (5, 0), (3, 2), (5, 2)],
        (3, 0) | (5, 0) | (3, 2) | (5, 2) => &[(4, 1)],
        // Cho palace (bottom)
        (4, 8) => &[(3, 7), (5, 7), (3, 9), (5, 9)],
        (3, 7) | (5, 7) | (3, 9) | (5, 9) => &[(4, 8)],
        _ => &[],
    }
}

/// Opposite corner across the palace center (for Chariot 2-step slide & Cannon jump).
fn palace_opposite_corner(x: usize, y: usize) -> Option<((usize, usize), (usize, usize))> {
    // returns (center, opposite_corner)
    match (x, y) {
        (3, 0) => Some(((4, 1), (5, 2))),
        (5, 0) => Some(((4, 1), (3, 2))),
        (3, 2) => Some(((4, 1), (5, 0))),
        (5, 2) => Some(((4, 1), (3, 0))),
        (3, 7) => Some(((4, 8), (5, 9))),
        (5, 7) => Some(((4, 8), (3, 9))),
        (3, 9) => Some(((4, 8), (5, 7))),
        (5, 9) => Some(((4, 8), (3, 7))),
        _ => None,
    }
}

fn coord_label(x: usize, y: usize) -> String {
    // Traditional 1-based column (1..9) and row (1..10)
    format!("{}{}", x + 1, y + 1)
}

impl JanggiState {
    pub fn new(cho_form: Formation, han_form: Formation) -> Self {
        let mut st = Self {
            board: [None; BOARD_W * BOARD_H],
            turn: CHO,
            cho_formation: cho_form,
            han_formation: han_form,
            consecutive_passes: 0,
            captured_by_cho: Vec::new(),
            captured_by_han: Vec::new(),
        };

        // Han (top, y = 0..3)
        let h_slots = han_form.slots(HAN);
        st.set(0, 0, Some(JanggiPiece { side: HAN, kind: JanggiKind::Chariot }));
        st.set(1, 0, Some(JanggiPiece { side: HAN, kind: h_slots[0] }));
        st.set(2, 0, Some(JanggiPiece { side: HAN, kind: h_slots[1] }));
        st.set(3, 0, Some(JanggiPiece { side: HAN, kind: JanggiKind::Guard }));
        st.set(5, 0, Some(JanggiPiece { side: HAN, kind: JanggiKind::Guard }));
        st.set(6, 0, Some(JanggiPiece { side: HAN, kind: h_slots[2] }));
        st.set(7, 0, Some(JanggiPiece { side: HAN, kind: h_slots[3] }));
        st.set(8, 0, Some(JanggiPiece { side: HAN, kind: JanggiKind::Chariot }));
        st.set(4, 1, Some(JanggiPiece { side: HAN, kind: JanggiKind::King }));
        st.set(1, 2, Some(JanggiPiece { side: HAN, kind: JanggiKind::Cannon }));
        st.set(7, 2, Some(JanggiPiece { side: HAN, kind: JanggiKind::Cannon }));
        for sx in [0, 2, 4, 6, 8] {
            st.set(sx, 3, Some(JanggiPiece { side: HAN, kind: JanggiKind::Soldier }));
        }

        // Cho (bottom, y = 6..9)
        let c_slots = cho_form.slots(CHO);
        st.set(0, 9, Some(JanggiPiece { side: CHO, kind: JanggiKind::Chariot }));
        st.set(1, 9, Some(JanggiPiece { side: CHO, kind: c_slots[0] }));
        st.set(2, 9, Some(JanggiPiece { side: CHO, kind: c_slots[1] }));
        st.set(3, 9, Some(JanggiPiece { side: CHO, kind: JanggiKind::Guard }));
        st.set(5, 9, Some(JanggiPiece { side: CHO, kind: JanggiKind::Guard }));
        st.set(6, 9, Some(JanggiPiece { side: CHO, kind: c_slots[2] }));
        st.set(7, 9, Some(JanggiPiece { side: CHO, kind: c_slots[3] }));
        st.set(8, 9, Some(JanggiPiece { side: CHO, kind: JanggiKind::Chariot }));
        st.set(4, 8, Some(JanggiPiece { side: CHO, kind: JanggiKind::King }));
        st.set(1, 7, Some(JanggiPiece { side: CHO, kind: JanggiKind::Cannon }));
        st.set(7, 7, Some(JanggiPiece { side: CHO, kind: JanggiKind::Cannon }));
        for sx in [0, 2, 4, 6, 8] {
            st.set(sx, 6, Some(JanggiPiece { side: CHO, kind: JanggiKind::Soldier }));
        }

        st
    }

    #[inline]
    pub fn get(&self, x: usize, y: usize) -> Option<JanggiPiece> {
        self.board[y * BOARD_W + x]
    }

    #[inline]
    pub fn set(&mut self, x: usize, y: usize, p: Option<JanggiPiece>) {
        self.board[y * BOARD_W + x] = p;
    }

    pub fn to_grid(&self) -> Vec<Vec<Option<JanggiPiece>>> {
        (0..BOARD_H)
            .map(|y| (0..BOARD_W).map(|x| self.get(x, y)).collect())
            .collect()
    }

    /// Official Korean Janggi scores: `(cho_score, han_score)` including Han +1.5 dum.
    pub fn material_scores(&self) -> (f32, f32) {
        let mut cho_x10 = 0i32;
        let mut han_x10 = 15i32; // Han starts with +1.5 dum
        for p in self.board.iter().flatten() {
            if p.side == CHO {
                cho_x10 += p.kind.score_x10();
            } else {
                han_x10 += p.kind.score_x10();
            }
        }
        (cho_x10 as f32 / 10.0, han_x10 as f32 / 10.0)
    }

    pub fn find_king(&self, side: u8) -> Option<(usize, usize)> {
        let y_range = if side == CHO { 7..=9 } else { 0..=2 };
        for y in y_range {
            for x in 3..=5 {
                if let Some(p) = self.get(x, y) {
                    if p.side == side && p.kind == JanggiKind::King {
                        return Some((x, y));
                    }
                }
            }
        }
        None
    }

    /// True if both kings face each other directly on the same column with no pieces between.
    pub fn kings_facing(&self) -> bool {
        let (Some((cx, cy)), Some((hx, hy))) = (self.find_king(CHO), self.find_king(HAN)) else {
            return false;
        };
        if cx != hx {
            return false;
        }
        let (y0, y1) = if hy < cy { (hy + 1, cy) } else { (cy + 1, hy) };
        for y in y0..y1 {
            if self.get(cx, y).is_some() {
                return false;
            }
        }
        true
    }

    /// Generate all pseudo-legal moves for `side` (excluding Pass).
    fn pseudo_legal_moves(&self, side: u8) -> Vec<JanggiMove> {
        let mut moves = Vec::with_capacity(56);
        let opp = opponent(side);

        for y in 0..BOARD_H {
            for x in 0..BOARD_W {
                let Some(p) = self.get(x, y) else { continue };
                if p.side != side {
                    continue;
                }
                let ix = x as isize;
                let iy = y as isize;

                match p.kind {
                    JanggiKind::King | JanggiKind::Guard => {
                        for (dx, dy) in [(1isize, 0), (-1, 0), (0, 1), (0, -1)] {
                            let nx = ix + dx;
                            let ny = iy + dy;
                            if in_bounds(nx, ny) {
                                let ux = nx as usize;
                                let uy = ny as usize;
                                if in_own_palace(side, ux, uy)
                                    && self.get(ux, uy).map(|q| q.side != side).unwrap_or(true)
                                {
                                    moves.push(JanggiMove {
                                        fx: x,
                                        fy: y,
                                        tx: ux,
                                        ty: uy,
                                        is_pass: false,
                                    });
                                }
                            }
                        }
                        for &(ux, uy) in palace_diag_neighbors(x, y) {
                            if in_own_palace(side, ux, uy)
                                && self.get(ux, uy).map(|q| q.side != side).unwrap_or(true)
                            {
                                moves.push(JanggiMove {
                                    fx: x,
                                    fy: y,
                                    tx: ux,
                                    ty: uy,
                                    is_pass: false,
                                });
                            }
                        }
                    }
                    JanggiKind::Chariot => {
                        // Orthogonal slides
                        for (dx, dy) in [(1isize, 0), (-1, 0), (0, 1), (0, -1)] {
                            let mut nx = ix + dx;
                            let mut ny = iy + dy;
                            while in_bounds(nx, ny) {
                                let ux = nx as usize;
                                let uy = ny as usize;
                                match self.get(ux, uy) {
                                    None => moves.push(JanggiMove {
                                        fx: x,
                                        fy: y,
                                        tx: ux,
                                        ty: uy,
                                        is_pass: false,
                                    }),
                                    Some(q) => {
                                        if q.side == opp {
                                            moves.push(JanggiMove {
                                                fx: x,
                                                fy: y,
                                                tx: ux,
                                                ty: uy,
                                                is_pass: false,
                                            });
                                        }
                                        break;
                                    }
                                }
                                nx += dx;
                                ny += dy;
                            }
                        }
                        // Palace diagonal slides (1 step to/from center + 2-step corner-to-corner)
                        for &(ux, uy) in palace_diag_neighbors(x, y) {
                            if self.get(ux, uy).map(|q| q.side != side).unwrap_or(true) {
                                moves.push(JanggiMove {
                                    fx: x,
                                    fy: y,
                                    tx: ux,
                                    ty: uy,
                                    is_pass: false,
                                });
                            }
                        }
                        if let Some(((cx, cy), (ox, oy))) = palace_opposite_corner(x, y) {
                            if self.get(cx, cy).is_none()
                                && self.get(ox, oy).map(|q| q.side != side).unwrap_or(true)
                            {
                                moves.push(JanggiMove {
                                    fx: x,
                                    fy: y,
                                    tx: ox,
                                    ty: oy,
                                    is_pass: false,
                                });
                            }
                        }
                    }
                    JanggiKind::Cannon => {
                        // Orthogonal jump over exactly ONE non-Cannon piece; cannot capture Cannon
                        for (dx, dy) in [(1isize, 0), (-1, 0), (0, 1), (0, -1)] {
                            let mut nx = ix + dx;
                            let mut ny = iy + dy;
                            let mut jumped = false;
                            while in_bounds(nx, ny) {
                                let ux = nx as usize;
                                let uy = ny as usize;
                                if !jumped {
                                    if let Some(screen) = self.get(ux, uy) {
                                        if screen.kind == JanggiKind::Cannon {
                                            break; // Cannot jump over a Cannon
                                        }
                                        jumped = true;
                                    }
                                } else {
                                    match self.get(ux, uy) {
                                        None => moves.push(JanggiMove {
                                            fx: x,
                                            fy: y,
                                            tx: ux,
                                            ty: uy,
                                            is_pass: false,
                                        }),
                                        Some(target) => {
                                            if target.side == opp
                                                && target.kind != JanggiKind::Cannon
                                            {
                                                moves.push(JanggiMove {
                                                    fx: x,
                                                    fy: y,
                                                    tx: ux,
                                                    ty: uy,
                                                    is_pass: false,
                                                });
                                            }
                                            break;
                                        }
                                    }
                                }
                                nx += dx;
                                ny += dy;
                            }
                        }
                        // Palace diagonal jump (corner -> opposite corner over non-Cannon center)
                        if let Some(((cx, cy), (ox, oy))) = palace_opposite_corner(x, y) {
                            if let Some(screen) = self.get(cx, cy) {
                                if screen.kind != JanggiKind::Cannon {
                                    let ok = match self.get(ox, oy) {
                                        None => true,
                                        Some(t) => t.side == opp && t.kind != JanggiKind::Cannon,
                                    };
                                    if ok {
                                        moves.push(JanggiMove {
                                            fx: x,
                                            fy: y,
                                            tx: ox,
                                            ty: oy,
                                            is_pass: false,
                                        });
                                    }
                                }
                            }
                        }
                    }
                    JanggiKind::Horse => {
                        // 1 orthogonal step (must be empty = 멱), then 1 outward diagonal
                        const HORSE_MOVES: [(isize, isize, isize, isize); 8] = [
                            (0, -1, -1, -2), (0, -1, 1, -2),
                            (0, 1, -1, 2), (0, 1, 1, 2),
                            (-1, 0, -2, -1), (-1, 0, -2, 1),
                            (1, 0, 2, -1), (1, 0, 2, 1),
                        ];
                        for (bx, by, tx_d, ty_d) in HORSE_MOVES {
                            let mid_x = ix + bx;
                            let mid_y = iy + by;
                            let dest_x = ix + tx_d;
                            let dest_y = iy + ty_d;
                            if in_bounds(dest_x, dest_y)
                                && self.get(mid_x as usize, mid_y as usize).is_none()
                                && self
                                    .get(dest_x as usize, dest_y as usize)
                                    .map(|q| q.side != side)
                                    .unwrap_or(true)
                            {
                                moves.push(JanggiMove {
                                    fx: x,
                                    fy: y,
                                    tx: dest_x as usize,
                                    ty: dest_y as usize,
                                    is_pass: false,
                                });
                            }
                        }
                    }
                    JanggiKind::Elephant => {
                        // 1 orthogonal + 2 outward diagonal; BOTH intermediate squares must be empty (멱)
                        const ELEPHANT_MOVES: [(isize, isize, isize, isize, isize, isize); 8] = [
                            (0, -1, -1, -2, -2, -3), (0, -1, 1, -2, 2, -3),
                            (0, 1, -1, 2, -2, 3), (0, 1, 1, 2, 2, 3),
                            (-1, 0, -2, -1, -3, -2), (-1, 0, -2, 1, -3, 2),
                            (1, 0, 2, -1, 3, -2), (1, 0, 2, 1, 3, 2),
                        ];
                        for (b1x, b1y, b2x, b2y, dx, dy) in ELEPHANT_MOVES {
                            let dest_x = ix + dx;
                            let dest_y = iy + dy;
                            if in_bounds(dest_x, dest_y)
                                && self.get((ix + b1x) as usize, (iy + b1y) as usize).is_none()
                                && self.get((ix + b2x) as usize, (iy + b2y) as usize).is_none()
                                && self
                                    .get(dest_x as usize, dest_y as usize)
                                    .map(|q| q.side != side)
                                    .unwrap_or(true)
                            {
                                moves.push(JanggiMove {
                                    fx: x,
                                    fy: y,
                                    tx: dest_x as usize,
                                    ty: dest_y as usize,
                                    is_pass: false,
                                });
                            }
                        }
                    }
                    JanggiKind::Soldier => {
                        let fwd: isize = if side == CHO { -1 } else { 1 };
                        for (dx, dy) in [(0isize, fwd), (-1, 0), (1, 0)] {
                            let nx = ix + dx;
                            let ny = iy + dy;
                            if in_bounds(nx, ny) {
                                let ux = nx as usize;
                                let uy = ny as usize;
                                if self.get(ux, uy).map(|q| q.side != side).unwrap_or(true) {
                                    moves.push(JanggiMove {
                                        fx: x,
                                        fy: y,
                                        tx: ux,
                                        ty: uy,
                                        is_pass: false,
                                    });
                                }
                            }
                        }
                        // Diagonal forward inside the enemy palace
                        let in_enemy_palace = if side == CHO {
                            in_han_palace(x, y)
                        } else {
                            in_cho_palace(x, y)
                        };
                        if in_enemy_palace {
                            for &(ux, uy) in palace_diag_neighbors(x, y) {
                                let is_forward = if side == CHO { uy < y } else { uy > y };
                                if is_forward
                                    && self.get(ux, uy).map(|q| q.side != side).unwrap_or(true)
                                {
                                    moves.push(JanggiMove {
                                        fx: x,
                                        fy: y,
                                        tx: ux,
                                        ty: uy,
                                        is_pass: false,
                                    });
                                }
                            }
                        }
                    }
                }
            }
        }
        moves
    }

    /// True if `side`'s king is currently attacked by any opponent piece (장군).
    pub fn in_check(&self, side: u8) -> bool {
        let Some((kx, ky)) = self.find_king(side) else {
            return true;
        };
        let opp = opponent(side);
        self.pseudo_legal_moves(opp)
            .into_iter()
            .any(|m| m.tx == kx && m.ty == ky)
    }

    pub fn apply_unchecked(&self, mv: JanggiMove) -> (Self, Option<JanggiKind>, Option<JanggiKind>, String) {
        let mut next = self.clone();
        let side = self.turn;
        if mv.is_pass {
            next.consecutive_passes = next.consecutive_passes.saturating_add(1);
            next.turn = opponent(side);
            let s_name = if side == CHO { "초" } else { "한" };
            return (next, None, None, format!("{} 한수 쉼", s_name));
        }

        let piece = next.get(mv.fx, mv.fy).expect("moving piece exists");
        let captured = next.get(mv.tx, mv.ty).map(|p| p.kind);
        next.set(mv.fx, mv.fy, None);
        next.set(mv.tx, mv.ty, Some(piece));
        next.consecutive_passes = 0;

        if let Some(cap_k) = captured {
            if side == CHO {
                next.captured_by_cho.push(cap_k);
            } else {
                next.captured_by_han.push(cap_k);
            }
        }
        next.turn = opponent(side);

        let sep = if captured.is_some() { "×" } else { "→" };
        let mut label = format!(
            "{} {}{}{}",
            piece.kind.label_ko(side),
            coord_label(mv.fx, mv.fy),
            sep,
            coord_label(mv.tx, mv.ty)
        );
        if next.in_check(next.turn) {
            label.push_str(" 장군!");
        }
        (next, Some(piece.kind), captured, label)
    }

    /// All legal moves for `self.turn` (piece moves only; Pass is handled separately via `can_pass`).
    pub fn legal_moves(&self) -> Vec<JanggiMove> {
        let side = self.turn;
        let pseudo = self.pseudo_legal_moves(side);
        let mut legal = Vec::with_capacity(pseudo.len());
        for mv in pseudo {
            let (next, _, _, _) = self.apply_unchecked(mv);
            if !next.in_check(side) {
                legal.push(mv);
            }
        }
        legal
    }

    pub fn can_pass(&self) -> bool {
        !self.in_check(self.turn)
    }

    pub fn try_apply_move(
        &self,
        fx: usize,
        fy: usize,
        tx: usize,
        ty: usize,
        is_pass: bool,
    ) -> Result<(Self, JanggiMove, Option<JanggiKind>, Option<JanggiKind>, String), &'static str> {
        if is_pass {
            if !self.can_pass() {
                return Err("장군 상태에서는 한수 쉼을 할 수 없습니다.");
            }
            let mv = JanggiMove {
                fx: 0,
                fy: 0,
                tx: 0,
                ty: 0,
                is_pass: true,
            };
            let (next, pk, cap, label) = self.apply_unchecked(mv);
            return Ok((next, mv, pk, cap, label));
        }
        if fx >= BOARD_W || fy >= BOARD_H || tx >= BOARD_W || ty >= BOARD_H {
            return Err("유효하지 않은 좌표입니다.");
        }
        let legal = self.legal_moves();
        let matched = legal
            .into_iter()
            .find(|m| m.fx == fx && m.fy == fy && m.tx == tx && m.ty == ty);
        let Some(mv) = matched else {
            return Err("규칙상 둘 수 없는 수입니다.");
        };
        let (next, pk, cap, label) = self.apply_unchecked(mv);
        Ok((next, mv, pk, cap, label))
    }

    /// Returns `Some((winner_or_0_draw, korean_reason))` if game ended.
    pub fn game_outcome(&self) -> Option<(u8, String)> {
        if self.find_king(CHO).is_none() {
            return Some((HAN, "외통수! 한(漢) 승리!".to_string()));
        }
        if self.find_king(HAN).is_none() {
            return Some((CHO, "외통수! 초(楚) 승리!".to_string()));
        }
        if self.consecutive_passes >= 2 {
            if self.kings_facing() {
                return Some((0, "빅장 무승부!".to_string()));
            }
            let (cho_sc, han_sc) = self.material_scores();
            if cho_sc > han_sc {
                return Some((
                    CHO,
                    format!("양측 한수 쉼 점수판정 — 초 승리 ({:.1} : {:.1})", cho_sc, han_sc),
                ));
            } else {
                return Some((
                    HAN,
                    format!("양측 한수 쉼 점수판정 — 한 승리 ({:.1} : {:.1})", han_sc, cho_sc),
                ));
            }
        }
        let legal = self.legal_moves();
        if legal.is_empty() {
            let winner = opponent(self.turn);
            let w_name = if winner == CHO { "초(楚)" } else { "한(漢)" };
            if self.in_check(self.turn) {
                return Some((winner, format!("외통수! {} 승리!", w_name)));
            }
            return Some((winner, format!("둘 수 없음 — {} 승리!", w_name)));
        }
        None
    }
}

// ---- Native Rust Janggi AI (Alpha-Beta + MVV-LVA + Positional Heuristics) ----

fn eval_janggi(state: &JanggiState) -> i32 {
    let mut score = -150i32; // Han +1.5 dum baseline
    for y in 0..BOARD_H {
        for x in 0..BOARD_W {
            let Some(p) = state.get(x, y) else { continue };
            let mut val = p.kind.ai_value();
            let center_bonus = 4 - (x as i32 - 4).abs();
            match p.kind {
                JanggiKind::Soldier => {
                    let advance = if p.side == CHO {
                        (9 - y) as i32
                    } else {
                        y as i32
                    };
                    val += advance * 14 + center_bonus * 6;
                }
                JanggiKind::Chariot => {
                    val += center_bonus * 8;
                }
                JanggiKind::Cannon => {
                    val += center_bonus * 12;
                }
                JanggiKind::Horse | JanggiKind::Elephant => {
                    let advance = if p.side == CHO {
                        (9 - y) as i32
                    } else {
                        y as i32
                    };
                    val += advance.min(6) * 8 + center_bonus * 10;
                }
                JanggiKind::Guard => {
                    // Prefer guard near palace center/back
                    val += center_bonus * 5;
                }
                JanggiKind::King => {
                    // Slightly prefer king sheltered at palace center
                    let center_y = if p.side == CHO { 8 } else { 1 };
                    if x == 4 && y == center_y {
                        val += 15;
                    }
                }
            }
            if p.side == CHO {
                score += val;
            } else {
                score -= val;
            }
        }
    }
    if state.turn == CHO {
        score
    } else {
        -score
    }
}

fn order_janggi_moves(state: &JanggiState, moves: &mut [JanggiMove]) {
    moves.sort_by_key(|m| {
        let mut pri = 0i32;
        if let Some(vic) = state.get(m.tx, m.ty) {
            let att = state
                .get(m.fx, m.fy)
                .map(|p| p.kind.ai_value())
                .unwrap_or(200);
            pri += 20000 + vic.kind.ai_value() * 10 - att;
        }
        // Favor advancing toward center / enemy palace
        if (2..=6).contains(&m.tx) {
            pri += 20;
        }
        -pri
    });
}

fn negamax_janggi(
    state: &JanggiState,
    depth: u8,
    mut alpha: i32,
    beta: i32,
    ply: i32,
    deadline: Instant,
) -> i32 {
    if Instant::now() >= deadline {
        return eval_janggi(state);
    }
    if depth == 0 {
        return eval_janggi(state);
    }
    let mut moves = state.legal_moves();
    if moves.is_empty() {
        return -100_000 + ply;
    }
    order_janggi_moves(state, &mut moves);
    let cap_branch = if depth >= 2 { 28 } else { 20 };
    let mut best = -1_000_000;
    for mv in moves.into_iter().take(cap_branch) {
        let (next, _, _, _) = state.apply_unchecked(mv);
        let val = -negamax_janggi(&next, depth - 1, -beta, -alpha, ply + 1, deadline);
        if val > best {
            best = val;
        }
        if val > alpha {
            alpha = val;
        }
        if alpha >= beta {
            break;
        }
    }
    best
}

pub fn choose_janggi_move(state: &JanggiState, difficulty: Difficulty) -> Option<JanggiMove> {
    let mut moves = state.legal_moves();
    if moves.is_empty() {
        return None;
    }
    if moves.len() == 1 {
        return Some(moves[0]);
    }
    order_janggi_moves(state, &mut moves);

    match difficulty {
        Difficulty::Beginner => {
            let deadline = Instant::now() + Duration::from_millis(120);
            let mut scored: Vec<(i32, JanggiMove)> = moves
                .into_iter()
                .map(|mv| {
                    let (next, _, _, _) = state.apply_unchecked(mv);
                    let sc = -negamax_janggi(&next, 0, -1_000_000, 1_000_000, 1, deadline);
                    (sc, mv)
                })
                .collect();
            scored.sort_by(|a, b| b.0.cmp(&a.0));
            if scored[0].0 >= 90_000 {
                return Some(scored[0].1);
            }
            let top_k = scored.len().min(5);
            let mut rng = [0u8; 1];
            let _ = getrandom::getrandom(&mut rng);
            Some(scored[(rng[0] as usize) % top_k].1)
        }
        Difficulty::Intermediate => {
            let deadline = Instant::now() + Duration::from_millis(320);
            let mut best_mv = moves[0];
            let mut best_sc = -1_000_000;
            for mv in moves {
                if Instant::now() >= deadline {
                    break;
                }
                let (next, _, _, _) = state.apply_unchecked(mv);
                let sc = -negamax_janggi(&next, 1, -1_000_000, -best_sc, 1, deadline);
                if sc > best_sc {
                    best_sc = sc;
                    best_mv = mv;
                }
            }
            Some(best_mv)
        }
        Difficulty::Advanced => {
            let deadline = Instant::now() + Duration::from_millis(560);
            let mut best_mv = moves[0];
            for depth in 1u8..=2u8 {
                if Instant::now() >= deadline {
                    break;
                }
                let mut iter_best = best_mv;
                let mut alpha = -1_000_000;
                for &mv in &moves {
                    if Instant::now() >= deadline {
                        break;
                    }
                    let (next, _, _, _) = state.apply_unchecked(mv);
                    let sc = -negamax_janggi(&next, depth, -1_000_000, -alpha, 1, deadline);
                    if sc > alpha {
                        alpha = sc;
                        iter_best = mv;
                    }
                }
                best_mv = iter_best;
                if let Some(pos) = moves.iter().position(|&m| m == best_mv) {
                    moves.swap(0, pos);
                }
                if alpha >= 90_000 {
                    break;
                }
            }
            Some(best_mv)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_initial_scores_and_formations() {
        let st = JanggiState::new(Formation::Msms, Formation::Smsm);
        let (cho, han) = st.material_scores();
        assert!((cho - 72.0).abs() < 0.01);
        assert!((han - 73.5).abs() < 0.01);
        assert!(!st.in_check(CHO));
        assert!(!st.in_check(HAN));
        assert!(!st.legal_moves().is_empty());
    }

    #[test]
    fn test_palace_diagonal_rule() {
        // From edge midpoint (4, 9), King cannot move diagonally to (3, 8)
        let mut st = JanggiState::new(Formation::Msms, Formation::Msms);
        st.board = [None; BOARD_W * BOARD_H];
        st.set(4, 9, Some(JanggiPiece { side: CHO, kind: JanggiKind::King }));
        st.set(4, 1, Some(JanggiPiece { side: HAN, kind: JanggiKind::King }));
        assert!(st.try_apply_move(4, 9, 3, 8, false).is_err());
        assert!(st.try_apply_move(4, 9, 4, 8, false).is_ok());
        // From center (4, 8), diagonal to corner (3, 7) IS legal
        let (st2, _, _, _, _) = st.try_apply_move(4, 9, 4, 8, false).unwrap();
        let mut st3 = st2;
        st3.turn = CHO;
        assert!(st3.try_apply_move(4, 8, 3, 7, false).is_ok());
    }

    #[test]
    fn test_cannon_rules_and_palace_jump() {
        let mut st = JanggiState::new(Formation::Msms, Formation::Msms);
        st.board = [None; BOARD_W * BOARD_H];
        st.set(4, 8, Some(JanggiPiece { side: CHO, kind: JanggiKind::King }));
        st.set(4, 1, Some(JanggiPiece { side: HAN, kind: JanggiKind::King }));
        st.set(0, 5, Some(JanggiPiece { side: CHO, kind: JanggiKind::Cannon }));
        st.set(2, 5, Some(JanggiPiece { side: HAN, kind: JanggiKind::Cannon }));
        st.set(5, 5, Some(JanggiPiece { side: HAN, kind: JanggiKind::Soldier }));
        // Cannot jump over another Cannon
        assert!(st.try_apply_move(0, 5, 5, 5, false).is_err());

        // Replace screen with Soldier -> CAN jump and capture Soldier, CANNOT capture Cannon
        st.set(2, 5, Some(JanggiPiece { side: CHO, kind: JanggiKind::Soldier }));
        st.set(5, 5, Some(JanggiPiece { side: HAN, kind: JanggiKind::Cannon }));
        assert!(st.try_apply_move(0, 5, 5, 5, false).is_err());
        assert!(st.try_apply_move(0, 5, 4, 5, false).is_ok());

        // Palace diagonal cannon jump: corner (3,2) -> (5,0) over center (4,1) King
        st.set(3, 2, Some(JanggiPiece { side: CHO, kind: JanggiKind::Cannon }));
        assert!(st.try_apply_move(3, 2, 5, 0, false).is_ok());
    }

    #[test]
    fn test_horse_and_elephant_blocking() {
        let mut st = JanggiState::new(Formation::Msms, Formation::Msms);
        st.board = [None; BOARD_W * BOARD_H];
        st.set(4, 8, Some(JanggiPiece { side: CHO, kind: JanggiKind::King }));
        st.set(4, 1, Some(JanggiPiece { side: HAN, kind: JanggiKind::King }));
        st.set(4, 5, Some(JanggiPiece { side: CHO, kind: JanggiKind::Horse }));
        st.set(4, 4, Some(JanggiPiece { side: CHO, kind: JanggiKind::Soldier })); // blocks upward leg
        assert!(st.try_apply_move(4, 5, 3, 3, false).is_err());
        assert!(st.try_apply_move(4, 5, 3, 7, false).is_ok());

        st.set(4, 5, Some(JanggiPiece { side: CHO, kind: JanggiKind::Elephant }));
        st.set(4, 4, None);
        st.set(3, 3, Some(JanggiPiece { side: HAN, kind: JanggiKind::Soldier })); // blocks 2nd leg
        assert!(st.try_apply_move(4, 5, 2, 2, false).is_err());
        st.set(3, 3, None);
        assert!(st.try_apply_move(4, 5, 2, 2, false).is_ok());
    }

    #[test]
    fn test_soldier_enemy_palace_diagonal_and_checkmate() {
        let mut st = JanggiState::new(Formation::Msms, Formation::Msms);
        st.board = [None; BOARD_W * BOARD_H];
        st.set(4, 8, Some(JanggiPiece { side: CHO, kind: JanggiKind::King }));
        st.set(5, 0, Some(JanggiPiece { side: HAN, kind: JanggiKind::King }));
        st.set(3, 2, Some(JanggiPiece { side: CHO, kind: JanggiKind::Soldier }));
        // Soldier at Han palace corner (3,2) can advance diagonally to center (4,1)!
        assert!(st.try_apply_move(3, 2, 4, 1, false).is_ok());

        // Simple two-chariot checkmate on Han king at (4,0)
        st.board = [None; BOARD_W * BOARD_H];
        st.set(4, 9, Some(JanggiPiece { side: CHO, kind: JanggiKind::King }));
        st.set(4, 0, Some(JanggiPiece { side: HAN, kind: JanggiKind::King }));
        st.set(0, 0, Some(JanggiPiece { side: CHO, kind: JanggiKind::Chariot }));
        st.set(0, 1, Some(JanggiPiece { side: CHO, kind: JanggiKind::Chariot }));
        st.turn = HAN;
        assert!(st.in_check(HAN));
        let outcome = st.game_outcome().expect("checkmate");
        assert_eq!(outcome.0, CHO);
    }
}
