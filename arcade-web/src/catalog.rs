use std::collections::{HashMap, HashSet};
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use std::sync::OnceLock;
use std::time::UNIX_EPOCH;

const FBNEO_INDEX_TSV: &str = include_str!("fbneo_index.tsv");

#[derive(Debug, Clone, Copy)]
pub struct FbneoMeta {
    pub is_bios: bool,
    pub romof: &'static str,
    pub cloneof: &'static str,
    pub year: i32,
    pub maker: &'static str,
    pub desc: &'static str,
}

fn fbneo_index() -> &'static HashMap<&'static str, FbneoMeta> {
    static INDEX: OnceLock<HashMap<&'static str, FbneoMeta>> = OnceLock::new();
    INDEX.get_or_init(|| {
        let mut map = HashMap::with_capacity(9200);
        for line in FBNEO_INDEX_TSV.lines() {
            let mut cols = line.split('\t');
            let Some(name) = cols.next() else { continue };
            let Some(is_bios_s) = cols.next() else { continue };
            let Some(romof) = cols.next() else { continue };
            let Some(cloneof) = cols.next() else { continue };
            let Some(year_s) = cols.next() else { continue };
            let Some(maker) = cols.next() else { continue };
            let desc = cols.next().unwrap_or("");
            if name.is_empty() {
                continue;
            }
            map.insert(
                name,
                FbneoMeta {
                    is_bios: is_bios_s == "1",
                    romof,
                    cloneof,
                    year: year_s.parse::<i32>().unwrap_or(0),
                    maker,
                    desc,
                },
            );
        }
        map
    })
}

pub fn lookup_fbneo_meta(stem: &str) -> Option<FbneoMeta> {
    fbneo_index().get(stem).copied()
}

/// Resolves the full BIOS / split-parent dependency chain for any FBNeo game stem
/// (e.g. doubledr -> ["neogeo"], svcplus -> ["neogeo"], gradius2a -> ["vulcan"]).
pub fn resolve_fbneo_bios_chain(
    stem: &str,
    explicit_bios: Option<&str>,
    available_stems: &HashSet<String>,
) -> String {
    let mut deps: Vec<String> = Vec::new();
    let mut push_unique = |s: &str| {
        let clean = s.trim();
        if !clean.is_empty() && !deps.iter().any(|x| x == clean) {
            deps.push(clean.to_string());
        }
    };

    if let Some(exp) = explicit_bios {
        for part in exp.split(',') {
            push_unique(part);
        }
    }

    let idx = fbneo_index();
    let mut cur = stem;
    for _ in 0..4 {
        let Some(entry) = idx.get(cur) else { break };
        let parent = entry.romof;
        if parent.is_empty() || parent == cur {
            break;
        }
        let parent_is_bios = is_known_bios(parent)
            || idx.get(parent).map(|p| p.is_bios).unwrap_or(false);
        if parent_is_bios || available_stems.contains(parent) {
            push_unique(parent);
        }
        cur = parent;
    }

    deps.join(",")
}

fn find_missing_fbneo_bios(stem: &str, available_stems: &HashSet<String>) -> Option<&'static str> {
    let idx = fbneo_index();
    let mut cur = stem;
    for _ in 0..4 {
        let Some(entry) = idx.get(cur) else { break };
        let parent = entry.romof;
        if parent.is_empty() || parent == cur {
            break;
        }
        let parent_is_bios = is_known_bios(parent)
            || idx.get(parent).map(|p| p.is_bios).unwrap_or(false);
        if parent_is_bios && !available_stems.contains(parent) {
            return Some(parent);
        }
        cur = parent;
    }
    None
}

fn is_cps1_qsound_stem(stem: &str) -> bool {
    matches!(
        stem,
        "punisher"
            | "punisheru"
            | "punisherj"
            | "wof"
            | "wofu"
            | "wofj"
            | "wofa"
            | "dino"
            | "dinou"
            | "dinoj"
            | "slammast"
            | "slammastu"
            | "mbomberj"
            | "mbombrd"
            | "mbombrdj"
            | "cworld2j"
            | "qad"
            | "qadjr"
            | "qtono2j"
            | "pnickj"
    )
}

fn is_cps3_cd_stub(stem: &str, size_bytes: i64) -> bool {
    size_bytes < 1_000_000
        && matches!(
            stem,
            "jojo" | "jojoj" | "redearth" | "warzard" | "sfiii" | "sfiii2" | "sfiii3"
        )
}

fn append_bios_dep(bios_csv: &mut String, dep: &str) {
    if dep.is_empty() {
        return;
    }
    if bios_csv.split(',').any(|p| p.trim() == dep) {
        return;
    }
    if !bios_csv.is_empty() {
        bios_csv.push(',');
    }
    bios_csv.push_str(dep);
}

struct ZipInspection {
    is_valid: bool,
    needs_qsound: bool,
}

/// Fast ZIP integrity + CPS2/QSound signature check without full archive decompression.
fn inspect_arcade_zip(full_path: &Path) -> ZipInspection {
    let Ok(mut f) = std::fs::File::open(full_path) else {
        return ZipInspection {
            is_valid: false,
            needs_qsound: false,
        };
    };
    let Ok(len) = f.metadata().map(|m| m.len()) else {
        return ZipInspection {
            is_valid: false,
            needs_qsound: false,
        };
    };
    if len < 22 {
        return ZipInspection {
            is_valid: false,
            needs_qsound: false,
        };
    }
    let mut head = [0u8; 4];
    if f.read_exact(&mut head).is_err() || &head != b"PK\x03\x04" {
        return ZipInspection {
            is_valid: false,
            needs_qsound: false,
        };
    }
    let tail_len = len.min(65_557) as usize;
    if f.seek(SeekFrom::End(-(tail_len as i64))).is_err() {
        return ZipInspection {
            is_valid: false,
            needs_qsound: false,
        };
    }
    let mut tail = vec![0u8; tail_len];
    if f.read_exact(&mut tail).is_err() {
        return ZipInspection {
            is_valid: false,
            needs_qsound: false,
        };
    }
    let has_eocd = tail.windows(4).any(|w| w == b"PK\x05\x06");
    if !has_eocd {
        return ZipInspection {
            is_valid: false,
            needs_qsound: false,
        };
    }
    let lower_tail: Vec<u8> = tail.iter().map(|b| b.to_ascii_lowercase()).collect();
    let needs_qsound = lower_tail.windows(4).any(|w| w == b".key")
        || lower_tail.windows(7).any(|w| w == b"dl-1425")
        || lower_tail.windows(6).any(|w| w == b"qsound");
    ZipInspection {
        is_valid: true,
        needs_qsound,
    }
}

pub struct KnownMeta {
    pub title_ko: &'static str,
    pub genre: &'static str,
    pub maker: &'static str,
    pub year: i32,
    pub core: &'static str,
    pub bios: Option<&'static str>,
}

/// Extracts Korean chosung (initial consonants) + ASCII lowercase for fast 초성 검색.
pub fn extract_chosung(input: &str) -> String {
    const CHOSUNG: [char; 19] = [
        'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ', 'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ',
        'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ',
    ];
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        let code = ch as u32;
        if (0xAC00..=0xD7A3).contains(&code) {
            let idx = ((code - 0xAC00) / 588) as usize;
            out.push(CHOSUNG[idx]);
        } else if !ch.is_whitespace() {
            for lc in ch.to_lowercase() {
                out.push(lc);
            }
        }
    }
    out
}

pub fn is_known_bios(stem: &str) -> bool {
    matches!(
        stem,
        "neogeo"
            | "neocdz"
            | "pgm"
            | "qsound"
            | "qsound_hle"
            | "skns"
            | "cpzn1"
            | "cpzn2"
            | "decocass"
            | "isgsm"
            | "sys573"
            | "stvbios"
            | "naomi"
            | "naomi2"
            | "awbios"
            | "taitofx1"
            | "taitogn"
            | "tps"
            | "konamigx"
            | "konamigv"
            | "bubsys"
            | "megaplay"
            | "megatech"
            | "nss"
            | "playch10"
            | "crysbios"
            | "hng64"
            | "macsbios"
            | "ym2608"
            | "namco50"
            | "namco51"
            | "namco52"
            | "namco53"
            | "namco54"
            | "namco62"
            | "ym2413"
            | "votrsc01a"
            | "m68705p5"
            | "tms320c32"
            | "acpsx"
            | "aleck64"
            | "alg_bios"
            | "ar_bios"
            | "atluspsx"
            | "atpsx"
            | "bctvidbs"
            | "cd32"
            | "coh1000a"
            | "coh3002t"
            | "cvs"
            | "galgbios"
            | "kviper"
            | "mac2bios"
            | "maxaflex"
            | "psarc95"
            | "zn1"
            | "zn2"
            | "midssio"
            | "snes"
            | "gba_bios"
            | "disksys"
    )
}

/// Detects mahjong / casino / quiz / slot / medal / adult clutter ROMs automatically.
pub fn detect_junk_reason(stem: &str) -> Option<&'static str> {
    let prefixes = [
        "mj", "mahj", "hana", "quiz", "qton", "poker", "slot", "fruit", "bingo", "roulet",
        "casino", "pachi", "medal", "jockey", "horse", "craps", "keno", "lotto", "bet", "galpan",
        "gals", "strip", "sexy", "idol", "jan", "jong", "tenkai", "tmmj", "mjang", "mcn",
    ];
    if prefixes.iter().any(|p| stem.starts_with(p)) {
        return Some("마작/카지노/퀴즈 자동 숨김");
    }
    if stem.contains("mahjong")
        || stem.contains("poker")
        || stem.contains("quiz")
        || stem.contains("slot")
        || stem.contains("pachinko")
        || stem.contains("hanafuda")
    {
        return Some("마작/카지노/퀴즈 자동 숨김");
    }
    None
}

pub fn detect_unsupported_reason(stem: &str) -> Option<&'static str> {
    if stem == "mk4" {
        return Some("MAME 0.289 전용 (3D · 브라우저 WASM 미지원)");
    }
    if stem.len() >= 16 && stem.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Some("불완전/임시 파일명 자동 숨김");
    }
    None
}

/// Curated Korean Arcade classic metadata dictionary (parent ROM stems).
pub fn lookup_known_meta(stem: &str) -> Option<KnownMeta> {
    let m = |title_ko, genre, maker, year, core, bios| {
        Some(KnownMeta {
            title_ko,
            genre,
            maker,
            year,
            core,
            bios,
        })
    };
    match stem {
        // NeoGeo Classics (require neogeo.zip BIOS)
        "mslug" => m("메탈슬러그", "액션", "SNK", 1996, "fbneo", Some("neogeo")),
        "mslug2" => m("메탈슬러그 2", "액션", "SNK", 1998, "fbneo", Some("neogeo")),
        "mslugx" => m("메탈슬러그 X", "액션", "SNK", 1999, "fbneo", Some("neogeo")),
        "mslug3" => m("메탈슬러그 3", "액션", "SNK", 2000, "fbneo", Some("neogeo")),
        "mslug4" => m("메탈슬러그 4", "액션", "Mega/SNK", 2002, "fbneo", Some("neogeo")),
        "mslug5" => m("메탈슬러그 5", "액션", "SNK Playmore", 2003, "fbneo", Some("neogeo")),
        "kof94" => m("킹 오브 파이터즈 94", "격투", "SNK", 1994, "fbneo", Some("neogeo")),
        "kof95" => m("킹 오브 파이터즈 95", "격투", "SNK", 1995, "fbneo", Some("neogeo")),
        "kof96" => m("킹 오브 파이터즈 96", "격투", "SNK", 1996, "fbneo", Some("neogeo")),
        "kof97" => m("킹 오브 파이터즈 97", "격투", "SNK", 1997, "fbneo", Some("neogeo")),
        "kof98" => m("킹 오브 파이터즈 98", "격투", "SNK", 1998, "fbneo", Some("neogeo")),
        "kof99" => m("킹 오브 파이터즈 99", "격투", "SNK", 1999, "fbneo", Some("neogeo")),
        "kof2000" => m("킹 오브 파이터즈 2000", "격투", "SNK", 2000, "fbneo", Some("neogeo")),
        "kof2001" => m("킹 오브 파이터즈 2001", "격투", "SNK", 2001, "fbneo", Some("neogeo")),
        "kof2002" => m("킹 오브 파이터즈 2002", "격투", "SNK", 2002, "fbneo", Some("neogeo")),
        "kof2003" => m("킹 오브 파이터즈 2003", "격투", "SNK", 2003, "fbneo", Some("neogeo")),
        "samsho" => m("사무라이 쇼다운", "격투", "SNK", 1993, "fbneo", Some("neogeo")),
        "samsho2" => m("사무라이 쇼다운 2", "격투", "SNK", 1994, "fbneo", Some("neogeo")),
        "samsho3" => m("사무라이 쇼다운 3", "격투", "SNK", 1995, "fbneo", Some("neogeo")),
        "samsho4" => m("사무라이 쇼다운 4", "격투", "SNK", 1996, "fbneo", Some("neogeo")),
        "samsho5" => m("사무라이 쇼다운 5", "격투", "SNK", 2003, "fbneo", Some("neogeo")),
        "fatfury1" => m("아랑전설", "격투", "SNK", 1991, "fbneo", Some("neogeo")),
        "fatfury2" => m("아랑전설 2", "격투", "SNK", 1992, "fbneo", Some("neogeo")),
        "fatfursp" => m("아랑전설 스페셜", "격투", "SNK", 1993, "fbneo", Some("neogeo")),
        "garou" => m("아랑: 마크 오브 더 울브스", "격투", "SNK", 1999, "fbneo", Some("neogeo")),
        "aof" => m("용호의 권", "격투", "SNK", 1992, "fbneo", Some("neogeo")),
        "aof2" => m("용호의 권 2", "격투", "SNK", 1994, "fbneo", Some("neogeo")),
        "lastblad" => m("월화의 검사", "격투", "SNK", 1997, "fbneo", Some("neogeo")),
        "lastbld2" => m("월화의 검사 2", "격투", "SNK", 1998, "fbneo", Some("neogeo")),
        "pbobblen" => m("퍼즐 보블", "퍼즐", "Taito", 1994, "fbneo", Some("neogeo")),
        "pbobbl2n" => m("퍼즐 보블 2", "퍼즐", "Taito", 1999, "fbneo", Some("neogeo")),
        "sengoku" => m("전국전승", "액션", "SNK", 1991, "fbneo", Some("neogeo")),
        "sengoku3" => m("전국전승 2001", "액션", "SNK", 2001, "fbneo", Some("neogeo")),
        "shocktro" => m("쇼크 트루퍼스", "슈팅", "Saurus", 1997, "fbneo", Some("neogeo")),
        "shocktr2" => m("쇼크 트루퍼스 2", "슈팅", "Saurus", 1998, "fbneo", Some("neogeo")),
        "blazstar" => m("블레이징 스타", "슈팅", "Yumekobo", 1998, "fbneo", Some("neogeo")),
        "pulstar" => m("펄스타", "슈팅", "Aicom", 1995, "fbneo", Some("neogeo")),
        "sonicwi2" => m("에어로 파이터즈 2", "슈팅", "Video System", 1994, "fbneo", Some("neogeo")),
        "sonicwi3" => m("에어로 파이터즈 3", "슈팅", "Video System", 1995, "fbneo", Some("neogeo")),
        "s1945p" => m("스트라이커즈 1945 플러스", "슈팅", "Psikyo", 1999, "fbneo", Some("neogeo")),
        "wjammers" => m("윈드재머스 (플라잉 파워 디스크)", "스포츠", "Data East", 1994, "fbneo", Some("neogeo")),
        "turfmast" => m("네오 터프 마스터즈 (빅 토너먼트 골프)", "스포츠", "Nazca", 1996, "fbneo", Some("neogeo")),
        "ssideki2" => m("득점왕 2 (슈퍼 사이드킥 2)", "스포츠", "SNK", 1994, "fbneo", Some("neogeo")),
        "spinmast" => m("스핀마스터 (미라클 어드벤처)", "액션", "Data East", 1993, "fbneo", Some("neogeo")),
        "magdrop3" => m("매지컬 드롭 3", "퍼즐", "Data East", 1997, "fbneo", Some("neogeo")),
        "nitd" => m("나이트메어 인 더 다크", "액션", "Eleven", 2000, "fbneo", Some("neogeo")),
        "zupapa" => m("주파파!", "액션", "SNK", 2001, "fbneo", Some("neogeo")),
        "ganryu" => m("간류 (무사시 간류기)", "액션", "Visco", 1999, "fbneo", Some("neogeo")),
        "doubledr" => m("더블 드래곤 (네오지오 격투)", "격투", "Technos Japan", 1995, "fbneo", Some("neogeo")),
        "svcplus" => m("SNK vs 캡콤: SVC 카오스 플러스", "격투", "SNK/Capcom", 2003, "fbneo", Some("neogeo")),

        // Capcom CPS1 / CPS2 / CPS3
        "sf2" => m("스트리트 파이터 2", "격투", "Capcom", 1991, "fbneo", None),
        "sf2ce" => m("스트리트 파이터 2 대시 (챔피언 에디션)", "격투", "Capcom", 1992, "fbneo", None),
        "sf2hf" => m("스트리트 파이터 2 터보", "격투", "Capcom", 1992, "fbneo", None),
        "ssf2" => m("슈퍼 스트리트 파이터 2", "격투", "Capcom", 1993, "fbneo", Some("qsound_hle")),
        "ssf2t" => m("슈퍼 스트리트 파이터 2 X", "격투", "Capcom", 1994, "fbneo", Some("qsound_hle")),
        "hsf2" => m("하이퍼 스트리트 파이터 2", "격투", "Capcom", 2003, "fbneo", Some("qsound_hle")),
        "sfa2" => m("스트리트 파이터 제로 2", "격투", "Capcom", 1996, "fbneo", None),
        "sfa3" => m("스트리트 파이터 제로 3", "격투", "Capcom", 1998, "fbneo", None),
        "sfiii3" => m("스트리트 파이터 3 서드 스트라이크", "격투", "Capcom", 1999, "fbneo", None),
        "mvsc" => m("마블 vs 캡콤", "격투", "Capcom", 1998, "fbneo", None),
        "xmvsf" => m("엑스맨 vs 스트리트 파이터", "격투", "Capcom", 1996, "fbneo", None),
        "ffight" => m("파이널 파이트", "액션", "Capcom", 1989, "fbneo", None),
        "dino" => m("캐딜락 & 다이노소어", "액션", "Capcom", 1993, "fbneo", None),
        "wof" => m("천지를 먹다 2 (삼국지 2)", "액션", "Capcom", 1992, "fbneo", None),
        "punisher" => m("퍼니셔", "액션", "Capcom", 1993, "fbneo", None),
        "captcomm" => m("캡틴 코만도", "액션", "Capcom", 1991, "fbneo", None),
        "knights" => m("나이츠 오브 더 라운드 (원탁의 기사)", "액션", "Capcom", 1991, "fbneo", None),
        "kod" => m("킹 오브 드래곤즈", "액션", "Capcom", 1991, "fbneo", None),
        "ddtod" => m("던전 앤 드래곤: 타워 오브 둠", "액션", "Capcom", 1993, "fbneo", None),
        "ddsom" => m("던전 앤 드래곤: 섀도우 오버 미스타라", "액션", "Capcom", 1996, "fbneo", None),
        "avsp" => m("에일리언 vs 프레데터", "액션", "Capcom", 1994, "fbneo", None),
        "armwar" => m("아머드 워리어스 (파워드 기어)", "액션", "Capcom", 1994, "fbneo", None),
        "batcir" => m("배틀 서킷", "액션", "Capcom", 1997, "fbneo", None),
        "1941" => m("1941: 카운터 어택", "슈팅", "Capcom", 1990, "fbneo", None),
        "19xx" => m("19XX: 운명과의 전쟁", "슈팅", "Capcom", 1995, "fbneo", None),
        "1944" => m("1944: 더 루프 마스터", "슈팅", "Capcom", 2000, "fbneo", Some("qsound_hle")),
        "progear" => m("프로기어의 폭풍", "슈팅", "Cave/Capcom", 2001, "fbneo", None),
        "gigawing" => m("기가윙", "슈팅", "Takumi/Capcom", 1999, "fbneo", None),
        "mmatrix" => m("마스 매트릭스", "슈팅", "Takumi/Capcom", 2000, "fbneo", None),
        "ghouls" => m("대마계촌", "액션", "Capcom", 1988, "fbneo", None),
        "gng" => m("마계촌", "액션", "Capcom", 1985, "fbneo", None),
        "strider" => m("스트라이더 비룡", "액션", "Capcom", 1989, "fbneo", None),
        "pang" => m("팡 (폼핑 월드)", "퍼즐", "Mitchell", 1989, "fbneo", Some("ym2413")),
        "spang" => m("슈퍼 팡", "퍼즐", "Mitchell", 1990, "fbneo", None),
        "pang3" => m("팡 3", "퍼즐", "Mitchell", 1995, "fbneo", None),
        "spf2t" => m("슈퍼 퍼즐 파이터 2 X", "퍼즐", "Capcom", 1996, "fbneo", None),
        "3wonders" => m("쓰리 원더스 (원더 3)", "액션", "Capcom", 1991, "fbneo", None),
        "cawing" => m("U.S. 네이비 (캐리어 에어 윙)", "슈팅", "Capcom", 1990, "fbneo", None),
        "unsquad" => m("에어리어 88", "슈팅", "Capcom", 1989, "fbneo", None),

        // Psikyo / Cave / Classic Shmups & Arcade Legends
        "s1945" => m("스트라이커즈 1945", "슈팅", "Psikyo", 1995, "fbneo", None),
        "s1945ii" => m("스트라이커즈 1945 II", "슈팅", "Psikyo", 1997, "fbneo", None),
        "s1945iii" => m("스트라이커즈 1945 III", "슈팅", "Psikyo", 1999, "fbneo", None),
        "tengai" => m("텐가이 (전국 블레이드)", "슈팅", "Psikyo", 1996, "fbneo", None),
        "samuraia" => m("전국 에이스", "슈팅", "Psikyo", 1993, "fbneo", None),
        "gunbird" => m("건버드", "슈팅", "Psikyo", 1994, "fbneo", None),
        "gunbird2" => m("건버드 2", "슈팅", "Psikyo", 1998, "fbneo", None),
        "dragnblz" => m("드래곤 블레이즈", "슈팅", "Psikyo", 2000, "fbneo", None),
        "donpachi" => m("돈파치", "슈팅", "Cave", 1995, "fbneo", None),
        "ddonpach" => m("도돈파치", "슈팅", "Cave", 1997, "fbneo", None),
        "esprade" => m("에스프레이드", "슈팅", "Cave", 1998, "fbneo", None),
        "raiden" => m("라이덴", "슈팅", "Seibu Kaihatsu", 1990, "fbneo", None),
        "raiden2" => m("라이덴 2", "슈팅", "Seibu Kaihatsu", 1993, "fbneo", None),
        "bublbobl" => m("보글보글 (버블보블)", "액션", "Taito", 1986, "fbneo", None),
        "bublbob2" => m("버블 심포니 (보글보글 2)", "액션", "Taito", 1994, "fbneo", None),
        "snowbros" => m("스노우 브라더스", "액션", "Toaplan", 1990, "fbneo", None),
        "snowbro2" => m("스노우 브라더스 2", "액션", "Hanafram", 1994, "fbneo", None),
        "tumblep" => m("텀블팝", "액션", "Data East", 1991, "fbneo", None),
        "dietgo" => m("다이어트 고고", "액션", "Data East", 1992, "fbneo", None),
        "joemac" => m("원시인 (조 & 맥)", "액션", "Data East", 1991, "fbneo", None),
        "ssriders" => m("선셋 라이더스", "액션", "Konami", 1991, "fbneo", None),
        "simpsons" => m("심슨 가족", "액션", "Konami", 1991, "fbneo", None),
        "tmnt" => m("닌자 거북이", "액션", "Konami", 1989, "fbneo", None),
        "tmnt2" => m("닌자 거북이 2", "액션", "Konami", 1991, "fbneo", None),
        "xmen" => m("엑스맨", "액션", "Konami", 1992, "fbneo", None),
        "contra" => m("콘트라 (혼두라)", "액션", "Konami", 1987, "fbneo", None),
        "scontra" => m("슈퍼 콘트라", "액션", "Konami", 1988, "fbneo", None),
        "circusc" => m("서커스 찰리", "액션", "Konami", 1984, "fbneo", None),
        "yiear" => m("이얼 쿵후", "격투", "Konami", 1985, "fbneo", None),
        "pacman" => m("팩맨", "아케이드", "Namco", 1980, "fbneo", None),
        "mspacman" => m("미즈 팩맨", "아케이드", "Midway", 1981, "fbneo", None),
        "galaga" => m("갤러그", "슈팅", "Namco", 1981, "fbneo", None),
        "galaxian" => m("갤럭시안", "슈팅", "Namco", 1979, "fbneo", None),
        "digdug" => m("디그더그", "아케이드", "Namco", 1982, "fbneo", None),
        "xevious" => m("제비우스", "슈팅", "Namco", 1982, "fbneo", Some("namco50,namco51,namco54")),
        "1942" => m("1942", "슈팅", "Capcom", 1984, "fbneo", None),
        "1943" => m("1943: 미드웨이 해전", "슈팅", "Capcom", 1987, "fbneo", None),
        "dkong" => m("동키콩", "액션", "Nintendo", 1981, "fbneo", None),
        "wboy" => m("원더보이", "액션", "Sega", 1986, "fbneo", None),
        "wbml" => m("원더보이 인 몬스터 랜드", "액션", "Sega", 1987, "fbneo", None),
        "shinobi" => m("시노비", "액션", "Sega", 1987, "fbneo", None),
        "goldnaxe" => m("황금도끼 (골든 액스)", "액션", "Sega", 1989, "fbneo", None),
        "outrun" => m("아웃런", "레이싱", "Sega", 1986, "fbneo", None),
        "tetris" | "atetris" => m("테트리스 (아케이드)", "퍼즐", "Atari/Sega", 1988, "fbneo", None),
        "arkanoid" => m("알카노이드", "퍼즐", "Taito", 1986, "fbneo", None),
        "ddragon" => m("더블 드래곤", "액션", "Technos", 1987, "fbneo", None),
        "ddragon2" => m("더블 드래곤 2", "액션", "Technos", 1988, "fbneo", None),
        "toki" => m("토키 (주주전설)", "액션", "TAD", 1989, "fbneo", None),
        "cabal" => m("카발", "슈팅", "TAD", 1988, "fbneo", None),
        "bloodbro" => m("블러드 브라더스", "슈팅", "TAD", 1990, "fbneo", None),
        "kov" => m("삼국전기", "액션", "IGS", 1999, "fbneo", Some("pgm")),
        "kovplus" => m("삼국전기 플러스", "액션", "IGS", 1999, "fbneo", Some("pgm")),
        "kov2" => m("삼국전기 2", "액션", "IGS", 2000, "fbneo", Some("pgm")),
        "orlegend" => m("서유석액전", "액션", "IGS", 1997, "fbneo", Some("pgm")),
        "ddp2" => m("도돈파치 2: 비 스톰", "슈팅", "IGS/Cave", 2001, "fbneo", Some("pgm")),
        "ketsui" => m("케츠이", "슈팅", "Cave", 2003, "fbneo", Some("pgm")),
        "espgal" => m("에스프가루다", "슈팅", "Cave", 2003, "fbneo", Some("pgm")),
        "gunsmoke" => m("건스모크", "슈팅", "Capcom", 1985, "fbneo", None),
        "commando" => m("전장의 이리 (코만도)", "슈팅", "Capcom", 1985, "fbneo", None),
        "rtype" => m("알타입 (R-Type)", "슈팅", "Irem", 1987, "fbneo", None),
        "inthunt" => m("해저대전쟁 (인 더 헌트)", "슈팅", "Irem", 1993, "fbneo", None),
        "gunforce" => m("건포스", "액션", "Irem", 1991, "fbneo", None),
        "gunforc2" => m("건포스 2", "액션", "Irem", 1994, "fbneo", None),
        "hook" => m("후크", "액션", "Irem", 1992, "fbneo", None),
        "nbajam" => m("NBA 잼", "스포츠", "Midway", 1993, "fbneo", None),
        "mk" => m("모탈 컴뱃", "격투", "Midway", 1992, "fbneo", None),
        "mk2" => m("모탈 컴뱃 2", "격투", "Midway", 1993, "fbneo", None),
        "mk3" => m("모탈 컴뱃 3", "격투", "Midway", 1994, "fbneo", None),
        "mk4" => m("모탈 컴뱃 4 (MAME 0.289 전용)", "격투", "Midway", 1997, "mame2003_plus", Some("tms320c32")),
        "tektagt" => m("철권 태그 토너먼트", "격투", "Namco", 1999, "mame2003_plus", None),
        "tekken3" => m("철권 3", "격투", "Namco", 1997, "mame2003_plus", None),

        // Additional Classic Arcade Library (FBNeo 100% Verified)
        "aerofgt" => m("에어로 파이터즈 (소닉 윙즈)", "슈팅", "Video System", 1992, "fbneo", None),
        "alexkidd" => m("알렉스 키드: 로스트 스타즈", "액션", "Sega", 1986, "fbneo", None),
        "alpine" => m("알파인 스키", "스포츠", "Taito", 1982, "fbneo", None),
        "asteroid" => m("아스테로이드", "슈팅", "Atari", 1979, "fbneo", None),
        "batman" => m("배트맨", "액션", "Atari Games", 1991, "fbneo", None),
        "bombbee" => m("봄 비 (Bomb Bee)", "퍼즐", "Namco", 1979, "fbneo", None),
        "bombjack" => m("봄 잭 (Bomb Jack)", "액션", "Tehkan", 1984, "fbneo", None),
        "btlecity" => m("배틀 시티 (Vs. 탱크)", "액션", "Namco", 1985, "mame2003_plus", None),
        "centiped" => m("센티피드", "슈팅", "Atari", 1980, "fbneo", None),
        "contra1" => m("콘트라 (혼두라)", "액션", "Konami", 1987, "fbneo", None),
        "cutieq" => m("큐티 Q", "퍼즐", "Namco", 1979, "fbneo", None),
        "darius" => m("다라이어스", "슈팅", "Taito", 1986, "fbneo", None),
        "darius2" => m("다라이어스 2", "슈팅", "Taito", 1989, "fbneo", None),
        "defender" => m("디펜더", "슈팅", "Williams", 1980, "fbneo", None),
        "digdug2" => m("디그더그 2", "아케이드", "Namco", 1985, "fbneo", None),
        "elevator" => m("엘리베이터 액션", "액션", "Taito", 1983, "fbneo", Some("m68705p5")),
        "flicky" => m("플리키", "액션", "Sega", 1984, "fbneo", None),
        "frogger" => m("프로거 (개구리)", "아케이드", "Konami", 1981, "fbneo", None),
        "gaplus" => m("개플러스 (갤러그 3)", "슈팅", "Namco", 1984, "fbneo", Some("namco62")),
        "gauntlet" => m("건틀릿", "액션", "Atari Games", 1985, "fbneo", None),
        "gotcha" => m("갓챠 미니게임 페스티벌", "아케이드", "Dongsung", 1997, "fbneo", None),
        "gradius" => m("그라디우스", "슈팅", "Konami", 1985, "fbneo", None),
        "gradius2a" => m("그라디우스 2: 고퍼의 야망", "슈팅", "Konami", 1988, "fbneo", Some("vulcan")),
        "vulcan" => m("벌컨 벤처 (그라디우스 2 해외판)", "슈팅", "Konami", 1988, "fbneo", None),
        "gradius3" => m("그라디우스 3", "슈팅", "Konami", 1989, "fbneo", None),
        "grobda" => m("그로브다", "슈팅", "Namco", 1984, "fbneo", None),
        "guwange" => m("구완게", "슈팅", "Cave", 1999, "fbneo", None),
        "gyruss" => m("자이러스", "슈팅", "Konami", 1983, "fbneo", None),
        "ikari" => m("이카리 (분노)", "슈팅", "SNK", 1986, "fbneo", None),
        "ikari3" => m("이카리 3: 더 레스큐", "액션", "SNK", 1989, "fbneo", None),
        "invaders" => m("스페이스 인베이더", "슈팅", "Taito", 1978, "fbneo", None),
        "karnov" => m("카르노브", "액션", "Data East", 1987, "fbneo", None),
        "mappy" => m("마피 (Mappy)", "액션", "Namco", 1983, "fbneo", None),
        "mouser" => m("마우서", "액션", "UPL", 1983, "fbneo", None),
        "mrdo" => m("미스터 도!", "아케이드", "Universal", 1982, "fbneo", None),
        "pacland" => m("팩랜드", "액션", "Namco", 1984, "fbneo", None),
        "pacmania" => m("팩매니아", "아케이드", "Namco", 1987, "fbneo", None),
        "parodius" => m("파로디우스다!", "슈팅", "Konami", 1990, "fbneo", None),
        "pbobble" => m("퍼즐 보블 (오리지널)", "퍼즐", "Taito", 1994, "fbneo", None),
        "phoenix" => m("피닉스", "슈팅", "Amstar", 1980, "fbneo", None),
        "polepos" => m("폴 포지션", "레이싱", "Namco", 1982, "fbneo", Some("namco51,namco52,namco53,namco54")),
        "polepos2" => m("폴 포지션 2", "레이싱", "Namco", 1983, "fbneo", Some("namco51,namco52,namco53,namco54")),
        "popeye" => m("뽀빠이", "액션", "Nintendo", 1982, "fbneo", None),
        "qbert" => m("큐버트 (Q*bert)", "퍼즐", "Gottlieb", 1982, "fbneo", Some("votrsc01a")),
        "rastan" => m("라스탄 사가", "액션", "Taito", 1987, "fbneo", None),
        "robocop" => m("로보캅", "액션", "Data East", 1988, "fbneo", None),
        "rompers" => m("롬퍼스", "퍼즐", "Namco", 1989, "fbneo", None),
        "scramble" => m("스크램블", "슈팅", "Konami", 1981, "fbneo", None),
        "sinistar" => m("시니스타", "슈팅", "Williams", 1982, "fbneo", None),
        "skykid" => m("스카이 키드", "슈팅", "Namco", 1985, "fbneo", None),
        "starwars" => m("스타워즈 (벡터 아케이드)", "슈팅", "Atari", 1983, "fbneo", None),
        "tempest" => m("템페스트", "슈팅", "Atari", 1980, "fbneo", None),
        "vendetta" => m("벤데타 (크라임 파이터즈 2)", "액션", "Konami", 1991, "fbneo", None),
        "warlords" => m("워로드", "아케이드", "Atari", 1980, "fbneo", None),
        "xexex" => m("젝섹스 (오리우스)", "슈팅", "Konami", 1991, "fbneo", None),
        "zaxxon" => m("잭슨 (Zaxxon)", "슈팅", "Sega", 1982, "fbneo", None),

        // Official MAMEdev Free-Distribution Arcade ROMs & Open-Source Homebrew
        "gridlee" => m("그리들리 (Gridlee)", "액션", "Videa", 1983, "mame2003_plus", None),
        "robby" => m("로비 로토 (Robby Roto)", "액션", "Bally/Midway", 1981, "mame2003_plus", None),
        "targ" => m("타그 (Targ)", "슈팅", "Exidy", 1980, "mame2003_plus", None),
        "spectar" => m("스펙타르 (Spectar)", "슈팅", "Exidy", 1980, "mame2003_plus", None),
        "circus" => m("서커스 (Circus)", "아케이드", "Exidy", 1977, "mame2003_plus", None),
        "carpolo" => m("카 폴로 (Car Polo)", "스포츠", "Exidy", 1977, "mame2003_plus", None),
        "sidetrac" => m("사이드 트랙 (Side Trak)", "아케이드", "Exidy", 1979, "mame2003_plus", None),
        "crash" => m("크래시 (Crash)", "레이싱", "Exidy", 1979, "mame2003_plus", None),
        "supertnk" => m("슈퍼 탱크 (Super Tank)", "슈팅", "Computran", 1981, "mame2003_plus", None),
        "starfire" => m("스타 파이어 (Star Fire)", "슈팅", "Exidy", 1979, "mame2003_plus", None),
        "fireone" => m("파이어 원 (Fire One)", "슈팅", "Exidy", 1979, "mame2003_plus", None),
        "ripcord" => m("립코드 (Rip Cord)", "아케이드", "Exidy", 1979, "mame2003_plus", None),
        "robotbwl" => m("로봇 볼링 (Robot Bowl)", "스포츠", "Exidy", 1977, "mame2003_plus", None),
        "teetert" => m("티터 토터 (Teeter Torture)", "아케이드", "Exidy", 1982, "mame2003_plus", None),
        "celeste_classic" => m("셀레스트 클래식 (Celeste GBA)", "액션", "Homebrew", 2020, "gba", None),

        // PC DOS & Console Classics
        "uw2_kr" => m("대항해시대 2 (PC DOS 한글판)", "시뮬레이션", "Koei", 1994, "dos", None),
        "loh2_kr" => m("영웅전설 2 (PC DOS 한글판)", "RPG", "Falcom / 만트라", 1995, "dos", None),
        "loh4_kr" => m("영웅전설 4: 주홍물방울 (PC DOS 한글판)", "RPG", "Falcom / 만트라", 1996, "dos", None),
        "super2_dos" => m("초시공영웅전설 2: 복수마신 (PC DOS 중문판)", "RPG", "UserJoy", 1997, "dos", None),
        "super2sp_dos" => m("초시공영웅전설 2 외전: 북방밀사 (PC DOS 중문판)", "RPG", "UserJoy", 1998, "dos", None),
        "unchartd" => m("대항해시대 (NES 미국판)", "시뮬레이션", "Koei", 1991, "nes", None),
        "newhoriz" => m("대항해시대 (SNES 미국판)", "시뮬레이션", "Koei", 1992, "snes", None),
        _ => None,
    }
}

#[derive(Debug, Clone)]
pub struct ScannedRom {
    pub rom_key: String,
    pub rel_path: String,
    pub size_bytes: i64,
    pub core: String,
    pub bios_name: String,
    pub title_ko: String,
    pub title_en: String,
    pub chosung: String,
    pub genre: String,
    pub manufacturer: String,
    pub year: i32,
    pub is_bios: bool,
    pub is_hidden: bool,
    pub hidden_reason: String,
}

fn infer_core_from_path(rel_path: &str, ext: &str) -> &'static str {
    let lower = rel_path.to_ascii_lowercase();
    if lower.starts_with("dos/") || lower.contains("/dos/") || ext == "dosz" {
        return "dos";
    }
    if lower.starts_with("mame/") || lower.starts_with("mame2003/") {
        return "mame2003_plus";
    }
    if lower.starts_with("snes/") || matches!(ext, "sfc" | "smc") {
        return "snes";
    }
    if lower.starts_with("nes/") || ext == "nes" {
        return "nes";
    }
    if lower.starts_with("gba/") || ext == "gba" {
        return "gba";
    }
    if lower.starts_with("md/")
        || lower.starts_with("megadrive/")
        || matches!(ext, "md" | "gen" | "smd")
    {
        return "segaMD";
    }
    "fbneo"
}

fn prettify_title(stem: &str) -> String {
    let cleaned = stem.replace(['_', '-'], " ");
    cleaned
        .split_whitespace()
        .map(|w| {
            let mut chars = w.chars();
            match chars.next() {
                None => String::new(),
                Some(first) => first.to_uppercase().collect::<String>() + chars.as_str(),
            }
        })
        .collect::<Vec<_>>()
        .join(" ")
}

fn collect_fingerprint_recursive(
    base: &Path,
    cur: &Path,
    out: &mut Vec<(String, u64, u64)>,
) {
    let Ok(entries) = std::fs::read_dir(cur) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if name_str.starts_with('.') {
            continue;
        }
        if path.is_dir() {
            collect_fingerprint_recursive(base, &path, out);
        } else if path.is_file() {
            if let (Ok(rel), Ok(meta)) = (path.strip_prefix(base), entry.metadata()) {
                let rel_str = rel.to_string_lossy().replace('\\', "/");
                let mtime = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                    .map(|d| d.as_secs())
                    .unwrap_or(0);
                out.push((rel_str, meta.len(), mtime));
            }
        }
    }
}

/// Fast directory snapshot for automatic background ROM rescanning.
pub fn compute_roms_fingerprint(roms_dir: &Path) -> Vec<(String, u64, u64)> {
    let mut fp = Vec::new();
    collect_fingerprint_recursive(roms_dir, roms_dir, &mut fp);
    fp.sort_by(|a, b| a.0.cmp(&b.0));
    fp
}

fn collect_files_recursive(base: &Path, cur: &Path, out: &mut Vec<(String, i64)>) {
    let Ok(entries) = std::fs::read_dir(cur) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if name_str.starts_with('.') {
            continue;
        }
        if path.is_dir() {
            collect_files_recursive(base, &path, out);
        } else if path.is_file() {
            if let Ok(rel) = path.strip_prefix(base) {
                let rel_str = rel.to_string_lossy().replace('\\', "/");
                let size = entry.metadata().map(|m| m.len() as i64).unwrap_or(0);
                out.push((rel_str, size));
            }
        }
    }
}

/// Scans `roms_dir`, applies Korean dictionary, identifies BIOS files, and auto-hides clones & junk.
pub fn scan_roms_directory(roms_dir: &Path) -> Vec<ScannedRom> {
    let mut raw_files = Vec::new();
    collect_files_recursive(roms_dir, roms_dir, &mut raw_files);
    raw_files.sort_by(|a, b| a.0.cmp(&b.0));

    let valid_exts = ["zip", "dosz", "sfc", "smc", "nes", "gba", "md", "gen", "smd"];
    let mut all_arcade_stems: HashSet<String> = HashSet::new();
    let mut filtered = Vec::new();

    for (rel_path, size_bytes) in raw_files {
        let path = Path::new(&rel_path);
        let Some(ext) = path.extension().and_then(|e| e.to_str()) else {
            continue;
        };
        let ext_lower = ext.to_ascii_lowercase();
        if !valid_exts.contains(&ext_lower.as_str()) {
            continue;
        }
        let Some(stem) = path.file_stem().and_then(|s| s.to_str()) else {
            continue;
        };
        let stem_owned = stem.to_string();
        let stem_lower = stem_owned.to_ascii_lowercase();
        if ext_lower == "zip" && infer_core_from_path(&rel_path, &ext_lower) != "dos" {
            all_arcade_stems.insert(stem_lower.clone());
        }
        filtered.push((rel_path, size_bytes, ext_lower, stem_owned, stem_lower));
    }

    // Build clone-detection map: if stem ends with common regional/revision suffix and parent exists
    let clone_suffixes = [
        "ua", "ub", "uc", "ea", "eb", "ja", "jb", "jc", "aa", "ab", "b1", "b2", "r1", "r2", "u",
        "j", "e", "a", "b", "c", "h", "k", "t", "p", "w", "o", "d", "n",
    ];

    let mut seen_keys: HashMap<String, usize> = HashMap::new();
    let mut results = Vec::new();

    for (rel_path, size_bytes, ext_lower, stem_orig, stem_lower) in filtered {
        let inferred_core = infer_core_from_path(&rel_path, &ext_lower);
        let rom_key = format!("{}:{}", inferred_core, stem_lower);
        if seen_keys.contains_key(&rom_key) {
            continue;
        }
        seen_keys.insert(rom_key.clone(), results.len());

        let fb_meta = if ext_lower == "zip" && inferred_core == "fbneo" {
            lookup_fbneo_meta(&stem_lower)
        } else {
            None
        };
        let is_bios = if inferred_core == "dos" {
            false
        } else {
            is_known_bios(&stem_lower) || fb_meta.map(|f| f.is_bios).unwrap_or(false)
        };
        let known = lookup_known_meta(&stem_lower);

        let (title_ko, title_en, genre, manufacturer, year, core, mut bios_name) = if let Some(ref km) = known {
            let core_str = if rel_path.starts_with("mame/") {
                "mame2003_plus".to_string()
            } else if matches!(inferred_core, "snes" | "nes" | "gba" | "segaMD" | "dos") {
                inferred_core.to_string()
            } else {
                km.core.to_string()
            };
            let resolved_bios = if core_str == "fbneo" {
                resolve_fbneo_bios_chain(&stem_lower, km.bios, &all_arcade_stems)
            } else {
                km.bios.unwrap_or("").to_string()
            };
            let en = fb_meta
                .map(|f| f.desc)
                .filter(|d| !d.is_empty())
                .map(|d| d.to_string())
                .unwrap_or_else(|| prettify_title(&stem_orig));
            (
                km.title_ko.to_string(),
                en,
                km.genre.to_string(),
                km.maker.to_string(),
                km.year,
                core_str,
                resolved_bios,
            )
        } else if let Some(fb) = fb_meta {
            let display_name = if fb.desc.is_empty() {
                prettify_title(&stem_orig)
            } else {
                fb.desc.to_string()
            };
            let resolved_bios = if inferred_core == "fbneo" {
                resolve_fbneo_bios_chain(&stem_lower, None, &all_arcade_stems)
            } else {
                String::new()
            };
            (
                display_name.clone(),
                display_name,
                "아케이드".to_string(),
                fb.maker.to_string(),
                fb.year,
                inferred_core.to_string(),
                resolved_bios,
            )
        } else {
            let pretty = prettify_title(&stem_orig);
            let default_genre = match inferred_core {
                "dos" => "PC DOS",
                "snes" => "슈퍼패미컴",
                "nes" => "패미컴",
                "gba" => "게임보이 어드밴스",
                "segaMD" => "메가드라이브",
                _ => "아케이드",
            };
            (
                pretty.clone(),
                pretty,
                default_genre.to_string(),
                String::new(),
                0,
                inferred_core.to_string(),
                String::new(),
            )
        };

        let zip_info = if ext_lower == "zip" && core != "dos" && !is_bios {
            Some(inspect_arcade_zip(&roms_dir.join(&rel_path)))
        } else {
            None
        };

        // Auto-attach QSound device BIOS (qsound_hle / qsound) for Capcom CPS1-QSound & CPS2 games
        if core == "fbneo" && !is_bios {
            let is_sega = manufacturer.to_ascii_lowercase().contains("sega");
            let detected_qs = zip_info
                .as_ref()
                .map(|z| z.is_valid && z.needs_qsound && !is_sega)
                .unwrap_or(false)
                || is_cps1_qsound_stem(&stem_lower);
            if detected_qs {
                if all_arcade_stems.contains("qsound_hle") {
                    append_bios_dep(&mut bios_name, "qsound_hle");
                }
                if all_arcade_stems.contains("qsound") {
                    append_bios_dep(&mut bios_name, "qsound");
                }
            }
        }

        let mut is_hidden = false;
        let mut hidden_reason = String::new();

        if is_bios {
            is_hidden = true;
            hidden_reason = "시스템 BIOS 파일".to_string();
        } else if zip_info.as_ref().map(|z| !z.is_valid).unwrap_or(false) {
            is_hidden = true;
            hidden_reason = "손상/미완료 ZIP 파일 (재복사 필요)".to_string();
        } else if let Some(reason) = detect_unsupported_reason(&stem_lower) {
            is_hidden = true;
            hidden_reason = reason.to_string();
        } else if let Some(reason) = detect_junk_reason(&stem_lower) {
            is_hidden = true;
            hidden_reason = reason.to_string();
        } else if ext_lower == "zip" && core == "fbneo" && fb_meta.is_none() && known.is_none() {
            is_hidden = true;
            hidden_reason = "FBNeo 미지원 (MAME 전용·3D·CHD)".to_string();
        } else if core == "fbneo" && is_cps3_cd_stub(&stem_lower, size_bytes) {
            is_hidden = true;
            hidden_reason = "CHD 디스크 파일 누락 (CD 버전 미지원)".to_string();
        } else if core == "fbneo" {
            if let Some(missing_bios) = find_missing_fbneo_bios(&stem_lower, &all_arcade_stems) {
                is_hidden = true;
                hidden_reason = format!("필수 BIOS 누락 ({}.zip)", missing_bios);
            } else if ext_lower == "zip" && known.is_none() {
                if let Some(fb) = fb_meta {
                    let parent = if !fb.cloneof.is_empty() {
                        fb.cloneof
                    } else if !fb.romof.is_empty() {
                        let romof_is_bios = is_known_bios(fb.romof)
                            || lookup_fbneo_meta(fb.romof).map(|p| p.is_bios).unwrap_or(false);
                        if !romof_is_bios { fb.romof } else { "" }
                    } else {
                        ""
                    };
                    if !parent.is_empty() {
                        is_hidden = true;
                        if all_arcade_stems.contains(parent) {
                            hidden_reason = format!("클론 롬 (원본: {})", parent);
                        } else {
                            hidden_reason = format!("부모 롬 누락 (원본 {}.zip 필요)", parent);
                        }
                    }
                }
            }
        } else if ext_lower == "zip" && inferred_core != "dos" && known.is_none() {
            for suf in &clone_suffixes {
                if let Some(parent) = stem_lower.strip_suffix(suf) {
                    if parent.len() >= 3 && all_arcade_stems.contains(parent) {
                        is_hidden = true;
                        hidden_reason = format!("클론 롬 (원본: {})", parent);
                        break;
                    }
                }
            }
        }

        let chosung = format!(
            "{} {}",
            extract_chosung(&title_ko),
            stem_lower
        );

        results.push(ScannedRom {
            rom_key,
            rel_path,
            size_bytes,
            core,
            bios_name,
            title_ko,
            title_en,
            chosung,
            genre,
            manufacturer,
            year,
            is_bios,
            is_hidden,
            hidden_reason,
        });
    }

    results
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_chosung_extraction() {
        assert_eq!(extract_chosung("메탈슬러그 X"), "ㅁㅌㅅㄹㄱx");
        assert_eq!(extract_chosung("보글보글"), "ㅂㄱㅂㄱ");
        assert_eq!(extract_chosung("킹 오브 파이터즈 98"), "ㅋㅇㅂㅍㅇㅌㅈ98");
    }

    #[test]
    fn test_bios_and_junk_detection() {
        assert!(is_known_bios("neogeo"));
        assert!(is_known_bios("pgm"));
        assert!(!is_known_bios("mslug"));
        assert!(detect_junk_reason("mjgokuh").is_some());
        assert!(detect_junk_reason("quizdna").is_some());
        assert!(detect_junk_reason("mslug3").is_none());
    }

    #[test]
    fn test_fbneo_auto_bios_chain() {
        let mut stems = HashSet::new();
        stems.insert("neogeo".to_string());
        stems.insert("vulcan".to_string());
        stems.insert("pgm".to_string());
        // Known NeoGeo game
        assert_eq!(resolve_fbneo_bios_chain("doubledr", None, &stems), "neogeo");
        // Unlisted NeoGeo game automatically resolves neogeo BIOS!
        assert_eq!(resolve_fbneo_bios_chain("wakuwak7", None, &stems), "neogeo");
        // Multi-hop clone (svcplus -> svc -> neogeo)
        assert_eq!(resolve_fbneo_bios_chain("svcplus", None, &stems), "neogeo");
        // Split clone parent (gradius2a -> vulcan)
        assert_eq!(resolve_fbneo_bios_chain("gradius2a", None, &stems), "vulcan");
        // Unlisted PGM game automatically resolves pgm BIOS!
        assert_eq!(resolve_fbneo_bios_chain("martmast", None, &stems), "pgm");
        // Missing BIOS detection
        assert_eq!(find_missing_fbneo_bios("acedrive", &stems), Some("system22"));
        assert_eq!(find_missing_fbneo_bios("macross", &stems), Some("nmk004"));
        assert_eq!(find_missing_fbneo_bios("kov", &stems), None);
        assert_eq!(find_missing_fbneo_bios("svcplus", &stems), None);
        // CPS1 QSound & CPS3 CD stub helpers
        assert!(is_cps1_qsound_stem("punisher"));
        assert!(!is_cps1_qsound_stem("sf2"));
        assert!(is_cps3_cd_stub("jojo", 129_241));
        assert!(!is_cps3_cd_stub("jojoba", 54_256_946));
        // PC DOS Korean classics
        let loh2 = lookup_known_meta("loh2_kr").expect("loh2_kr metadata");
        assert_eq!(loh2.core, "dos");
        assert_eq!(loh2.genre, "RPG");
        let loh4 = lookup_known_meta("loh4_kr").expect("loh4_kr metadata");
        assert_eq!(loh4.core, "dos");
        assert_eq!(loh4.genre, "RPG");
        let super2 = lookup_known_meta("super2_dos").expect("super2_dos metadata");
        assert_eq!(super2.core, "dos");
        assert_eq!(super2.genre, "RPG");
        assert_eq!(super2.year, 1997);
        let super2sp = lookup_known_meta("super2sp_dos").expect("super2sp_dos metadata");
        assert_eq!(super2sp.core, "dos");
        assert_eq!(super2sp.genre, "RPG");
        assert_eq!(super2sp.year, 1998);
    }
}
