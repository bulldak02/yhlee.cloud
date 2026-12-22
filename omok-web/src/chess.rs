use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};

use crate::ai::Difficulty;

pub const WHITE: u8 = 1;
pub const BLACK: u8 = 2;

pub const CASTLE_WK: u8 = 1;
pub const CASTLE_WQ: u8 = 2;
pub const CASTLE_BK: u8 = 4;
pub const CASTLE_BQ: u8 = 8;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ChessKind {
    King,
    Queen,
    Rook,
    Bishop,
    Knight,
    Pawn,
}

impl ChessKind {
    pub fn code(self) -> &'static str {
        match self {
            ChessKind::King => "k",
            ChessKind::Queen => "q",
            ChessKind::Rook => "r",
            ChessKind::Bishop => "b",
            ChessKind::Knight => "n",
            ChessKind::Pawn => "p",
        }
    }

    pub fn from_promo(s: Option<&str>) -> ChessKind {
        match s.unwrap_or("q").to_ascii_lowercase().as_str() {
            "r" | "rook" => ChessKind::Rook,
            "b" | "bishop" => ChessKind::Bishop,
            "n" | "knight" => ChessKind::Knight,
            _ => ChessKind::Queen,
        }
    }

    pub fn value(self) -> i32 {
        match self {
            ChessKind::Pawn => 100,
            ChessKind::Knight => 320,
            ChessKind::Bishop => 330,
            ChessKind::Rook => 500,
            ChessKind::Queen => 900,
            ChessKind::King => 20000,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChessPiece {
    pub side: u8,
    pub kind: ChessKind,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChessMove {
    pub fx: usize,
    pub fy: usize,
    pub tx: usize,
    pub ty: usize,
    pub promo: Option<ChessKind>,
}

#[derive(Debug, Clone, Serialize)]
pub struct ChessMoveRecord {
    pub fx: usize,
    pub fy: usize,
    pub tx: usize,
    pub ty: usize,
    pub side: u8,
    pub piece: ChessKind,
    pub captured: Option<ChessKind>,
    pub promo: Option<ChessKind>,
    pub label: String,
    pub seq: usize,
}

#[derive(Debug, Clone)]
pub struct ChessState {
    pub board: [Option<ChessPiece>; 64], // idx = y * 8 + x, y=0 rank 8 (Black), y=7 rank 1 (White)
    pub turn: u8,
    pub castling: u8,
    pub en_passant: Option<(usize, usize)>,
    pub halfmove_clock: u32,
    pub fullmove_number: u32,
    pub captured_by_white: Vec<ChessKind>,
    pub captured_by_black: Vec<ChessKind>,
}

pub fn opponent(side: u8) -> u8 {
    if side == WHITE {
        BLACK
    } else {
        WHITE
    }
}

fn sq_name(x: usize, y: usize) -> String {
    let file = (b'a' + x as u8) as char;
    let rank = 8 - y;
    format!("{}{}", file, rank)
}

impl ChessState {
    pub fn new() -> Self {
        let mut board = [None; 64];
        let back = [
            ChessKind::Rook,
            ChessKind::Knight,
            ChessKind::Bishop,
            ChessKind::Queen,
            ChessKind::King,
            ChessKind::Bishop,
            ChessKind::Knight,
            ChessKind::Rook,
        ];
        for x in 0..8 {
            board[x] = Some(ChessPiece {
                side: BLACK,
                kind: back[x],
            });
            board[8 + x] = Some(ChessPiece {
                side: BLACK,
                kind: ChessKind::Pawn,
            });
            board[48 + x] = Some(ChessPiece {
                side: WHITE,
                kind: ChessKind::Pawn,
            });
            board[56 + x] = Some(ChessPiece {
                side: WHITE,
                kind: back[x],
            });
        }
        Self {
            board,
            turn: WHITE,
            castling: CASTLE_WK | CASTLE_WQ | CASTLE_BK | CASTLE_BQ,
            en_passant: None,
            halfmove_clock: 0,
            fullmove_number: 1,
            captured_by_white: Vec::new(),
            captured_by_black: Vec::new(),
        }
    }

    #[inline]
    pub fn get(&self, x: usize, y: usize) -> Option<ChessPiece> {
        self.board[y * 8 + x]
    }

    #[inline]
    pub fn set(&mut self, x: usize, y: usize, p: Option<ChessPiece>) {
        self.board[y * 8 + x] = p;
    }

    pub fn to_grid(&self) -> Vec<Vec<Option<ChessPiece>>> {
        (0..8)
            .map(|y| (0..8).map(|x| self.get(x, y)).collect())
            .collect()
    }

    pub fn find_king(&self, side: u8) -> Option<(usize, usize)> {
        for y in 0..8 {
            for x in 0..8 {
                if let Some(p) = self.get(x, y) {
                    if p.side == side && p.kind == ChessKind::King {
                        return Some((x, y));
                    }
                }
            }
        }
        None
    }

    /// True if square `(tx, ty)` is attacked by any piece belonging to `by_side`.
    pub fn is_square_attacked(&self, tx: usize, ty: usize, by_side: u8) -> bool {
        let itx = tx as isize;
        let ity = ty as isize;

        // Pawn attacks
        let pawn_from_y = if by_side == WHITE { ity + 1 } else { ity - 1 };
        if (0..8).contains(&pawn_from_y) {
            for dx in [-1isize, 1] {
                let px = itx + dx;
                if (0..8).contains(&px) {
                    if let Some(p) = self.get(px as usize, pawn_from_y as usize) {
                        if p.side == by_side && p.kind == ChessKind::Pawn {
                            return true;
                        }
                    }
                }
            }
        }

        // Knight attacks
        const KNIGHT_DIRS: [(isize, isize); 8] = [
            (-2, -1), (-2, 1), (-1, -2), (-1, 2),
            (1, -2), (1, 2), (2, -1), (2, 1),
        ];
        for (dx, dy) in KNIGHT_DIRS {
            let nx = itx + dx;
            let ny = ity + dy;
            if (0..8).contains(&nx) && (0..8).contains(&ny) {
                if let Some(p) = self.get(nx as usize, ny as usize) {
                    if p.side == by_side && p.kind == ChessKind::Knight {
                        return true;
                    }
                }
            }
        }

        // King attacks (adjacent 8 squares)
        for dy in -1isize..=1 {
            for dx in -1isize..=1 {
                if dx == 0 && dy == 0 {
                    continue;
                }
                let nx = itx + dx;
                let ny = ity + dy;
                if (0..8).contains(&nx) && (0..8).contains(&ny) {
                    if let Some(p) = self.get(nx as usize, ny as usize) {
                        if p.side == by_side && p.kind == ChessKind::King {
                            return true;
                        }
                    }
                }
            }
        }

        // Orthogonal rays (Rook / Queen)
        const ORTHO: [(isize, isize); 4] = [(1, 0), (-1, 0), (0, 1), (0, -1)];
        for (dx, dy) in ORTHO {
            let mut nx = itx + dx;
            let mut ny = ity + dy;
            while (0..8).contains(&nx) && (0..8).contains(&ny) {
                if let Some(p) = self.get(nx as usize, ny as usize) {
                    if p.side == by_side && matches!(p.kind, ChessKind::Rook | ChessKind::Queen) {
                        return true;
                    }
                    break;
                }
                nx += dx;
                ny += dy;
            }
        }

        // Diagonal rays (Bishop / Queen)
        const DIAG: [(isize, isize); 4] = [(1, 1), (1, -1), (-1, 1), (-1, -1)];
        for (dx, dy) in DIAG {
            let mut nx = itx + dx;
            let mut ny = ity + dy;
            while (0..8).contains(&nx) && (0..8).contains(&ny) {
                if let Some(p) = self.get(nx as usize, ny as usize) {
                    if p.side == by_side && matches!(p.kind, ChessKind::Bishop | ChessKind::Queen) {
                        return true;
                    }
                    break;
                }
                nx += dx;
                ny += dy;
            }
        }

        false
    }

    pub fn in_check(&self, side: u8) -> bool {
        if let Some((kx, ky)) = self.find_king(side) {
            self.is_square_attacked(kx, ky, opponent(side))
        } else {
            false
        }
    }

    fn pseudo_legal_moves(&self, side: u8) -> Vec<ChessMove> {
        let mut moves = Vec::with_capacity(48);
        let opp = opponent(side);

        for y in 0..8 {
            for x in 0..8 {
                let Some(p) = self.get(x, y) else { continue };
                if p.side != side {
                    continue;
                }
                let ix = x as isize;
                let iy = y as isize;

                match p.kind {
                    ChessKind::Pawn => {
                        let dir: isize = if side == WHITE { -1 } else { 1 };
                        let start_row = if side == WHITE { 6 } else { 1 };
                        let promo_row = if side == WHITE { 0 } else { 7 };

                        let ny = iy + dir;
                        if (0..8).contains(&ny) {
                            let uy = ny as usize;
                            // Forward 1
                            if self.get(x, uy).is_none() {
                                if uy == promo_row {
                                    for pk in [
                                        ChessKind::Queen,
                                        ChessKind::Rook,
                                        ChessKind::Bishop,
                                        ChessKind::Knight,
                                    ] {
                                        moves.push(ChessMove {
                                            fx: x,
                                            fy: y,
                                            tx: x,
                                            ty: uy,
                                            promo: Some(pk),
                                        });
                                    }
                                } else {
                                    moves.push(ChessMove {
                                        fx: x,
                                        fy: y,
                                        tx: x,
                                        ty: uy,
                                        promo: None,
                                    });
                                    // Forward 2 from starting rank
                                    if y == start_row {
                                        let uy2 = (iy + dir * 2) as usize;
                                        if self.get(x, uy2).is_none() {
                                            moves.push(ChessMove {
                                                fx: x,
                                                fy: y,
                                                tx: x,
                                                ty: uy2,
                                                promo: None,
                                            });
                                        }
                                    }
                                }
                            }

                            // Diagonal captures + En Passant
                            for dx in [-1isize, 1] {
                                let nx = ix + dx;
                                if !(0..8).contains(&nx) {
                                    continue;
                                }
                                let ux = nx as usize;
                                let normal_cap = self.get(ux, uy).map(|q| q.side == opp).unwrap_or(false);
                                let ep_cap = self.en_passant == Some((ux, uy));
                                if normal_cap || ep_cap {
                                    if uy == promo_row {
                                        for pk in [
                                            ChessKind::Queen,
                                            ChessKind::Rook,
                                            ChessKind::Bishop,
                                            ChessKind::Knight,
                                        ] {
                                            moves.push(ChessMove {
                                                fx: x,
                                                fy: y,
                                                tx: ux,
                                                ty: uy,
                                                promo: Some(pk),
                                            });
                                        }
                                    } else {
                                        moves.push(ChessMove {
                                            fx: x,
                                            fy: y,
                                            tx: ux,
                                            ty: uy,
                                            promo: None,
                                        });
                                    }
                                }
                            }
                        }
                    }
                    ChessKind::Knight => {
                        const DIRS: [(isize, isize); 8] = [
                            (-2, -1), (-2, 1), (-1, -2), (-1, 2),
                            (1, -2), (1, 2), (2, -1), (2, 1),
                        ];
                        for (dx, dy) in DIRS {
                            let nx = ix + dx;
                            let ny = iy + dy;
                            if (0..8).contains(&nx) && (0..8).contains(&ny) {
                                let ux = nx as usize;
                                let uy = ny as usize;
                                if self.get(ux, uy).map(|q| q.side != side).unwrap_or(true) {
                                    moves.push(ChessMove {
                                        fx: x,
                                        fy: y,
                                        tx: ux,
                                        ty: uy,
                                        promo: None,
                                    });
                                }
                            }
                        }
                    }
                    ChessKind::Bishop | ChessKind::Rook | ChessKind::Queen => {
                        let dirs: &[(isize, isize)] = match p.kind {
                            ChessKind::Bishop => &[(1, 1), (1, -1), (-1, 1), (-1, -1)],
                            ChessKind::Rook => &[(1, 0), (-1, 0), (0, 1), (0, -1)],
                            _ => &[
                                (1, 0), (-1, 0), (0, 1), (0, -1),
                                (1, 1), (1, -1), (-1, 1), (-1, -1),
                            ],
                        };
                        for &(dx, dy) in dirs {
                            let mut nx = ix + dx;
                            let mut ny = iy + dy;
                            while (0..8).contains(&nx) && (0..8).contains(&ny) {
                                let ux = nx as usize;
                                let uy = ny as usize;
                                match self.get(ux, uy) {
                                    None => moves.push(ChessMove {
                                        fx: x,
                                        fy: y,
                                        tx: ux,
                                        ty: uy,
                                        promo: None,
                                    }),
                                    Some(q) => {
                                        if q.side == opp {
                                            moves.push(ChessMove {
                                                fx: x,
                                                fy: y,
                                                tx: ux,
                                                ty: uy,
                                                promo: None,
                                            });
                                        }
                                        break;
                                    }
                                }
                                nx += dx;
                                ny += dy;
                            }
                        }
                    }
                    ChessKind::King => {
                        for dy in -1isize..=1 {
                            for dx in -1isize..=1 {
                                if dx == 0 && dy == 0 {
                                    continue;
                                }
                                let nx = ix + dx;
                                let ny = iy + dy;
                                if (0..8).contains(&nx) && (0..8).contains(&ny) {
                                    let ux = nx as usize;
                                    let uy = ny as usize;
                                    if self.get(ux, uy).map(|q| q.side != side).unwrap_or(true) {
                                        moves.push(ChessMove {
                                            fx: x,
                                            fy: y,
                                            tx: ux,
                                            ty: uy,
                                            promo: None,
                                        });
                                    }
                                }
                            }
                        }

                        // Castling (must not be in check, pass through check, or land in check)
                        let home_y = if side == WHITE { 7 } else { 0 };
                        let (k_bit, q_bit) = if side == WHITE {
                            (CASTLE_WK, CASTLE_WQ)
                        } else {
                            (CASTLE_BK, CASTLE_BQ)
                        };
                        if x == 4 && y == home_y && !self.is_square_attacked(4, home_y, opp) {
                            // Kingside
                            if (self.castling & k_bit) != 0
                                && self.get(5, home_y).is_none()
                                && self.get(6, home_y).is_none()
                                && self.get(7, home_y)
                                    == Some(ChessPiece {
                                        side,
                                        kind: ChessKind::Rook,
                                    })
                                && !self.is_square_attacked(5, home_y, opp)
                                && !self.is_square_attacked(6, home_y, opp)
                            {
                                moves.push(ChessMove {
                                    fx: 4,
                                    fy: home_y,
                                    tx: 6,
                                    ty: home_y,
                                    promo: None,
                                });
                            }
                            // Queenside
                            if (self.castling & q_bit) != 0
                                && self.get(3, home_y).is_none()
                                && self.get(2, home_y).is_none()
                                && self.get(1, home_y).is_none()
                                && self.get(0, home_y)
                                    == Some(ChessPiece {
                                        side,
                                        kind: ChessKind::Rook,
                                    })
                                && !self.is_square_attacked(3, home_y, opp)
                                && !self.is_square_attacked(2, home_y, opp)
                            {
                                moves.push(ChessMove {
                                    fx: 4,
                                    fy: home_y,
                                    tx: 2,
                                    ty: home_y,
                                    promo: None,
                                });
                            }
                        }
                    }
                }
            }
        }
        moves
    }

    pub fn apply_unchecked(&self, mv: ChessMove) -> (Self, Option<ChessKind>, String) {
        let mut next = self.clone();
        let piece = next.get(mv.fx, mv.fy).expect("moving piece exists");
        let side = piece.side;
        let mut captured = next.get(mv.tx, mv.ty).map(|p| p.kind);

        // En passant capture removes the pawn on the starting rank of the moving pawn
        if piece.kind == ChessKind::Pawn && Some((mv.tx, mv.ty)) == self.en_passant && captured.is_none() {
            captured = Some(ChessKind::Pawn);
            next.set(mv.tx, mv.fy, None);
        }

        // Move piece (with promotion if applicable)
        next.set(mv.fx, mv.fy, None);
        let placed_kind = if piece.kind == ChessKind::Pawn && (mv.ty == 0 || mv.ty == 7) {
            mv.promo.unwrap_or(ChessKind::Queen)
        } else {
            piece.kind
        };
        next.set(
            mv.tx,
            mv.ty,
            Some(ChessPiece {
                side,
                kind: placed_kind,
            }),
        );

        // Castling rook movement
        let mut label = if piece.kind == ChessKind::King && mv.fx == 4 && mv.tx == 6 {
            let r = next.get(7, mv.fy);
            next.set(7, mv.fy, None);
            next.set(5, mv.fy, r);
            "O-O".to_string()
        } else if piece.kind == ChessKind::King && mv.fx == 4 && mv.tx == 2 {
            let r = next.get(0, mv.fy);
            next.set(0, mv.fy, None);
            next.set(3, mv.fy, r);
            "O-O-O".to_string()
        } else {
            let sep = if captured.is_some() { "×" } else { "→" };
            let mut s = format!("{}{}{}", sq_name(mv.fx, mv.fy), sep, sq_name(mv.tx, mv.ty));
            if let Some(pk) = mv.promo {
                if piece.kind == ChessKind::Pawn && (mv.ty == 0 || mv.ty == 7) {
                    s.push('=');
                    s.push_str(&pk.code().to_ascii_uppercase());
                }
            }
            s
        };

        // Update en passant square
        next.en_passant = if piece.kind == ChessKind::Pawn && mv.fy.abs_diff(mv.ty) == 2 {
            Some((mv.fx, (mv.fy + mv.ty) / 2))
        } else {
            None
        };

        // Update castling rights when king or rooks move or are captured
        if piece.kind == ChessKind::King {
            if side == WHITE {
                next.castling &= !(CASTLE_WK | CASTLE_WQ);
            } else {
                next.castling &= !(CASTLE_BK | CASTLE_BQ);
            }
        }
        let clear_rook_corner = |c: &mut u8, x: usize, y: usize| match (x, y) {
            (7, 7) => *c &= !CASTLE_WK,
            (0, 7) => *c &= !CASTLE_WQ,
            (7, 0) => *c &= !CASTLE_BK,
            (0, 0) => *c &= !CASTLE_BQ,
            _ => {}
        };
        clear_rook_corner(&mut next.castling, mv.fx, mv.fy);
        clear_rook_corner(&mut next.castling, mv.tx, mv.ty);

        // Captured lists & clocks
        if let Some(cap_k) = captured {
            if side == WHITE {
                next.captured_by_white.push(cap_k);
            } else {
                next.captured_by_black.push(cap_k);
            }
        }
        if piece.kind == ChessKind::Pawn || captured.is_some() {
            next.halfmove_clock = 0;
        } else {
            next.halfmove_clock += 1;
        }
        if side == BLACK {
            next.fullmove_number += 1;
        }
        next.turn = opponent(side);

        if next.in_check(next.turn) {
            label.push('+');
        }
        (next, captured, label)
    }

    pub fn legal_moves(&self) -> Vec<ChessMove> {
        let side = self.turn;
        let pseudo = self.pseudo_legal_moves(side);
        let mut legal = Vec::with_capacity(pseudo.len());
        for mv in pseudo {
            let (next, _, _) = self.apply_unchecked(mv);
            if !next.in_check(side) {
                legal.push(mv);
            }
        }
        legal
    }

    pub fn try_apply_move(
        &self,
        fx: usize,
        fy: usize,
        tx: usize,
        ty: usize,
        promo: Option<ChessKind>,
    ) -> Result<(Self, ChessMove, Option<ChessKind>, String), &'static str> {
        if fx >= 8 || fy >= 8 || tx >= 8 || ty >= 8 {
            return Err("유효하지 않은 좌표입니다.");
        }
        let legal = self.legal_moves();
        let wanted_promo = promo.unwrap_or(ChessKind::Queen);
        let matched = legal.into_iter().find(|m| {
            m.fx == fx
                && m.fy == fy
                && m.tx == tx
                && m.ty == ty
                && match m.promo {
                    None => true,
                    Some(pk) => pk == wanted_promo,
                }
        });
        let Some(mv) = matched else {
            return Err("규칙상 이동할 수 없는 수입니다.");
        };
        let (next, cap, label) = self.apply_unchecked(mv);
        Ok((next, mv, cap, label))
    }

    pub fn is_insufficient_material(&self) -> bool {
        let mut minors: Vec<(u8, ChessKind, usize)> = Vec::new();
        for y in 0..8 {
            for x in 0..8 {
                if let Some(p) = self.get(x, y) {
                    match p.kind {
                        ChessKind::King => {}
                        ChessKind::Bishop | ChessKind::Knight => {
                            minors.push((p.side, p.kind, (x + y) % 2));
                        }
                        _ => return false,
                    }
                }
            }
        }
        if minors.len() <= 1 {
            return true;
        }
        if minors.len() == 2
            && minors[0].1 == ChessKind::Bishop
            && minors[1].1 == ChessKind::Bishop
            && minors[0].0 != minors[1].0
            && minors[0].2 == minors[1].2
        {
            return true;
        }
        false
    }

    /// Returns `Some((winner_side_or_0_for_draw, korean_reason))` if the game has ended.
    pub fn game_outcome(&self) -> Option<(u8, String)> {
        let legal = self.legal_moves();
        if legal.is_empty() {
            if self.in_check(self.turn) {
                let winner = opponent(self.turn);
                let w_name = if winner == WHITE { "백" } else { "흑" };
                return Some((winner, format!("체크메이트! {} 승리!", w_name)));
            }
            return Some((0, "스테일메이트 무승부".to_string()));
        }
        if self.is_insufficient_material() {
            return Some((0, "기물 부족 무승부".to_string()));
        }
        if self.halfmove_clock >= 100 {
            return Some((0, "50수 규칙 무승부".to_string()));
        }
        None
    }
}

// ---- Native Rust Chess AI (Alpha-Beta + MVV-LVA + Piece-Square Tables) ----

#[rustfmt::skip]
const PAWN_PST: [i32; 64] = [
     0,  0,  0,  0,  0,  0,  0,  0,
    50, 50, 50, 50, 50, 50, 50, 50,
    10, 10, 20, 30, 30, 20, 10, 10,
     5,  5, 10, 25, 25, 10,  5,  5,
     0,  0,  0, 22, 22,  0,  0,  0,
     5, -5,-10,  0,  0,-10, -5,  5,
     5, 10, 10,-20,-20, 10, 10,  5,
     0,  0,  0,  0,  0,  0,  0,  0,
];

#[rustfmt::skip]
const KNIGHT_PST: [i32; 64] = [
   -50,-40,-30,-30,-30,-30,-40,-50,
   -40,-20,  0,  0,  0,  0,-20,-40,
   -30,  0, 10, 15, 15, 10,  0,-30,
   -30,  5, 15, 20, 20, 15,  5,-30,
   -30,  0, 15, 20, 20, 15,  0,-30,
   -30,  5, 10, 15, 15, 10,  5,-30,
   -40,-20,  0,  5,  5,  0,-20,-40,
   -50,-40,-30,-30,-30,-30,-40,-50,
];

#[rustfmt::skip]
const BISHOP_PST: [i32; 64] = [
   -20,-10,-10,-10,-10,-10,-10,-20,
   -10,  0,  0,  0,  0,  0,  0,-10,
   -10,  0,  5, 10, 10,  5,  0,-10,
   -10,  5,  5, 10, 10,  5,  5,-10,
   -10,  0, 10, 10, 10, 10,  0,-10,
   -10, 10, 10, 10, 10, 10, 10,-10,
   -10,  5,  0,  0,  0,  0,  5,-10,
   -20,-10,-10,-10,-10,-10,-10,-20,
];

#[rustfmt::skip]
const ROOK_PST: [i32; 64] = [
     0,  0,  0,  0,  0,  0,  0,  0,
     5, 10, 10, 10, 10, 10, 10,  5,
    -5,  0,  0,  0,  0,  0,  0, -5,
    -5,  0,  0,  0,  0,  0,  0, -5,
    -5,  0,  0,  0,  0,  0,  0, -5,
    -5,  0,  0,  0,  0,  0,  0, -5,
    -5,  0,  0,  0,  0,  0,  0, -5,
     0,  0,  0,  5,  5,  0,  0,  0,
];

#[rustfmt::skip]
const QUEEN_PST: [i32; 64] = [
   -20,-10,-10, -5, -5,-10,-10,-20,
   -10,  0,  0,  0,  0,  0,  0,-10,
   -10,  0,  5,  5,  5,  5,  0,-10,
    -5,  0,  5,  5,  5,  5,  0, -5,
     0,  0,  5,  5,  5,  5,  0, -5,
   -10,  5,  5,  5,  5,  5,  0,-10,
   -10,  0,  5,  0,  0,  0,  0,-10,
   -20,-10,-10, -5, -5,-10,-10,-20,
];

#[rustfmt::skip]
const KING_PST: [i32; 64] = [
   -30,-40,-40,-50,-50,-40,-40,-30,
   -30,-40,-40,-50,-50,-40,-40,-30,
   -30,-40,-40,-50,-50,-40,-40,-30,
   -30,-40,-40,-50,-50,-40,-40,-30,
   -20,-30,-30,-40,-40,-30,-30,-20,
   -10,-20,-20,-20,-20,-20,-20,-10,
    20, 20,  0,  0,  0,  0, 20, 20,
    20, 30, 10,  0,  0, 10, 30, 20,
];

fn eval_chess(state: &ChessState) -> i32 {
    let mut score = 0i32;
    for y in 0..8 {
        for x in 0..8 {
            let Some(p) = state.get(x, y) else { continue };
            let pst_idx = if p.side == WHITE {
                y * 8 + x
            } else {
                (7 - y) * 8 + x
            };
            let bonus = match p.kind {
                ChessKind::Pawn => PAWN_PST[pst_idx],
                ChessKind::Knight => KNIGHT_PST[pst_idx],
                ChessKind::Bishop => BISHOP_PST[pst_idx],
                ChessKind::Rook => ROOK_PST[pst_idx],
                ChessKind::Queen => QUEEN_PST[pst_idx],
                ChessKind::King => KING_PST[pst_idx],
            };
            let val = p.kind.value() + bonus;
            if p.side == WHITE {
                score += val;
            } else {
                score -= val;
            }
        }
    }
    if state.turn == WHITE {
        score
    } else {
        -score
    }
}

fn order_chess_moves(state: &ChessState, moves: &mut [ChessMove]) {
    moves.sort_by_key(|m| {
        let mut pri = 0i32;
        if let Some(vic) = state.get(m.tx, m.ty) {
            let att = state.get(m.fx, m.fy).map(|p| p.kind.value()).unwrap_or(100);
            pri += 10000 + vic.kind.value() * 10 - att;
        }
        if let Some(pk) = m.promo {
            pri += 8000 + pk.value();
        }
        // Center preference
        if (2..=5).contains(&m.tx) && (2..=5).contains(&m.ty) {
            pri += 25;
        }
        -pri
    });
}

fn quiesce_chess(
    state: &ChessState,
    mut alpha: i32,
    beta: i32,
    qdepth: u8,
    deadline: Instant,
) -> i32 {
    let stand = eval_chess(state);
    if stand >= beta || qdepth == 0 || Instant::now() >= deadline {
        return stand;
    }
    if stand > alpha {
        alpha = stand;
    }
    let mut caps: Vec<ChessMove> = state
        .legal_moves()
        .into_iter()
        .filter(|m| state.get(m.tx, m.ty).is_some() || m.promo.is_some())
        .collect();
    order_chess_moves(state, &mut caps);
    for mv in caps.into_iter().take(12) {
        let (next, _, _) = state.apply_unchecked(mv);
        let score = -quiesce_chess(&next, -beta, -alpha, qdepth - 1, deadline);
        if score >= beta {
            return beta;
        }
        if score > alpha {
            alpha = score;
        }
    }
    alpha
}

fn negamax_chess(
    state: &ChessState,
    depth: u8,
    mut alpha: i32,
    beta: i32,
    ply: i32,
    deadline: Instant,
    use_quiesce: bool,
) -> i32 {
    if Instant::now() >= deadline {
        return eval_chess(state);
    }
    let mut moves = state.legal_moves();
    if moves.is_empty() {
        return if state.in_check(state.turn) {
            -100_000 + ply
        } else {
            0
        };
    }
    if depth == 0 {
        return if use_quiesce {
            quiesce_chess(state, alpha, beta, 2, deadline)
        } else {
            eval_chess(state)
        };
    }
    order_chess_moves(state, &mut moves);
    let mut best = -1_000_000;
    for mv in moves {
        let (next, _, _) = state.apply_unchecked(mv);
        let val = -negamax_chess(&next, depth - 1, -beta, -alpha, ply + 1, deadline, use_quiesce);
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

pub fn choose_chess_move(state: &ChessState, difficulty: Difficulty) -> Option<ChessMove> {
    let mut moves = state.legal_moves();
    if moves.is_empty() {
        return None;
    }
    if moves.len() == 1 {
        return Some(moves[0]);
    }
    order_chess_moves(state, &mut moves);

    match difficulty {
        Difficulty::Beginner => {
            let deadline = Instant::now() + Duration::from_millis(120);
            let mut scored: Vec<(i32, ChessMove)> = moves
                .into_iter()
                .map(|mv| {
                    let (next, _, _) = state.apply_unchecked(mv);
                    let s = -negamax_chess(&next, 0, -1_000_000, 1_000_000, 1, deadline, false);
                    (s, mv)
                })
                .collect();
            scored.sort_by(|a, b| b.0.cmp(&a.0));
            // Always take immediate mate, otherwise mix top 4 slightly
            if scored[0].0 >= 90_000 {
                return Some(scored[0].1);
            }
            let top_k = scored.len().min(4);
            let mut rng = [0u8; 1];
            let _ = getrandom::getrandom(&mut rng);
            let pick = (rng[0] as usize) % top_k;
            Some(scored[pick].1)
        }
        Difficulty::Intermediate => {
            let deadline = Instant::now() + Duration::from_millis(280);
            let mut best_mv = moves[0];
            let mut best_sc = -1_000_000;
            for mv in moves {
                let (next, _, _) = state.apply_unchecked(mv);
                let sc = -negamax_chess(&next, 1, -1_000_000, -best_sc, 1, deadline, true);
                if sc > best_sc {
                    best_sc = sc;
                    best_mv = mv;
                }
            }
            Some(best_mv)
        }
        Difficulty::Advanced => {
            let deadline = Instant::now() + Duration::from_millis(520);
            let mut best_mv = moves[0];
            for depth in 2u8..=3u8 {
                if Instant::now() >= deadline {
                    break;
                }
                let mut iter_best = best_mv;
                let mut alpha = -1_000_000;
                for &mv in &moves {
                    if Instant::now() >= deadline {
                        break;
                    }
                    let (next, _, _) = state.apply_unchecked(mv);
                    let sc = -negamax_chess(&next, depth, -1_000_000, -alpha, 1, deadline, true);
                    if sc > alpha {
                        alpha = sc;
                        iter_best = mv;
                    }
                }
                best_mv = iter_best;
                // Put best move first for next iteration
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
    fn test_initial_20_legal_moves() {
        let st = ChessState::new();
        assert_eq!(st.legal_moves().len(), 20);
        assert!(!st.in_check(WHITE));
    }

    #[test]
    fn test_en_passant_and_promotion() {
        let mut st = ChessState::new();
        // e2->e4, a7->a6, e4->e5, d7->d5, e5xd6 en passant
        let (st, _, _, _) = st.try_apply_move(4, 6, 4, 4, None).unwrap();
        let (st, _, _, _) = st.try_apply_move(0, 1, 0, 2, None).unwrap();
        let (st, _, _, _) = st.try_apply_move(4, 4, 4, 3, None).unwrap();
        let (st, _, _, _) = st.try_apply_move(3, 1, 3, 3, None).unwrap();
        assert_eq!(st.en_passant, Some((3, 2)));
        let (st, _, cap, _) = st.try_apply_move(4, 3, 3, 2, None).unwrap();
        assert_eq!(cap, Some(ChessKind::Pawn));
        assert!(st.get(3, 3).is_none()); // captured pawn removed!

        // Promotion test
        let mut p = ChessState::new();
        p.board = [None; 64];
        p.castling = 0;
        p.set(4, 7, Some(ChessPiece { side: WHITE, kind: ChessKind::King }));
        p.set(4, 0, Some(ChessPiece { side: BLACK, kind: ChessKind::King }));
        p.set(0, 1, Some(ChessPiece { side: WHITE, kind: ChessKind::Pawn }));
        let (p2, _, _, _) = p.try_apply_move(0, 1, 0, 0, Some(ChessKind::Knight)).unwrap();
        assert_eq!(
            p2.get(0, 0),
            Some(ChessPiece { side: WHITE, kind: ChessKind::Knight })
        );
    }

    #[test]
    fn test_castling_and_scholars_mate() {
        // Fool's mate: f3, e5, g4, Qh4#
        let st = ChessState::new();
        let (st, _, _, _) = st.try_apply_move(5, 6, 5, 5, None).unwrap();
        let (st, _, _, _) = st.try_apply_move(4, 1, 4, 3, None).unwrap();
        let (st, _, _, _) = st.try_apply_move(6, 6, 6, 4, None).unwrap();
        let (st, _, _, _) = st.try_apply_move(3, 0, 7, 4, None).unwrap();
        let outcome = st.game_outcome().expect("checkmate");
        assert_eq!(outcome.0, BLACK);

        // Castling works when clear, blocked if square attacked
        let mut c = ChessState::new();
        c.set(5, 7, None);
        c.set(6, 7, None);
        assert!(c.try_apply_move(4, 7, 6, 7, None).is_ok());
        // Put Black rook attacking f1 (5,7) -> kingside castling must be forbidden
        c.set(5, 2, Some(ChessPiece { side: BLACK, kind: ChessKind::Rook }));
        c.set(5, 6, None);
        assert!(c.try_apply_move(4, 7, 6, 7, None).is_err());
    }

    #[test]
    fn test_ai_finds_mate_in_one() {
        let mut st = ChessState::new();
        st.board = [None; 64];
        st.castling = 0;
        st.turn = WHITE;
        st.set(7, 7, Some(ChessPiece { side: WHITE, kind: ChessKind::King }));
        st.set(0, 0, Some(ChessPiece { side: BLACK, kind: ChessKind::King }));
        st.set(1, 2, Some(ChessPiece { side: WHITE, kind: ChessKind::Queen }));
        st.set(2, 2, Some(ChessPiece { side: WHITE, kind: ChessKind::Rook }));
        let mv = choose_chess_move(&st, Difficulty::Advanced).expect("ai move");
        let (next, _, _) = st.apply_unchecked(mv);
        assert_eq!(next.game_outcome().map(|o| o.0), Some(WHITE));
    }
}
