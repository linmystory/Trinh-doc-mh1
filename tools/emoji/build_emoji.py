#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Sinh app/src/main/java/.../core/EmojiData.kt và EmojiNames.kt.

Nguồn dữ liệu (cùng thư mục), xếp theo ƯU TIÊN từ cao xuống thấp:
  cldr/names_vi.tsv, cldr/names_en.tsv  Tên emoji CHÍNH THỨC của Unicode CLDR (phiên bản ghi trong cldr/VERSION.txt và
                                        NGUON_DU_LIEU.txt), do extract_cldr.py chép nguyên văn. Ghi đè mọi khóa CLDR có.
  names_curated.tsv                     Tên Việt + Anh duyệt tay: chỉ còn tác dụng với khóa CLDR KHÔNG có (★ ☆ ☐ ☒ ✓ ✗, chữ cái
                                        chỉ báo vùng...).
  names_vi_extra.txt                    "MÃ tên tiếng Việt" cũ; tên Anh lấy từ tên Unicode (bảng EN_OVERRIDE). Cũng chỉ là lớp dự phòng.
  emoji-data.txt                        Unicode Emoji Data (thuộc tính Emoji / Emoji_Presentation), Emoji 18.0.
  emoji-test.txt                        Danh mục emoji Emoji 18.0: dùng để kiểm tra độ phủ (mọi emoji không màu da phải có tên).

Chạy:   python3 tools/emoji/build_emoji.py          (ghi đè hai tệp Kotlin)
        python3 tools/emoji/build_emoji.py --check  (chỉ kiểm tra độ phủ, không ghi tệp)
Nâng phiên bản Unicode: chạy extract_cldr.py (cần bản sao cldr-json và unicodetools), rồi chạy lại lệnh trên.

Bảo đảm khi chạy: MỌI emoji trong emoji-data.txt (trừ ký tự ASCII/Latin-1) và MỌI emoji không màu da trong emoji-test.txt
(trừ cờ quốc gia và khung phím, do EmojiText dựng từ tên vùng của hệ điều hành / từ ký tự) đều có tên Việt và Anh.
Hai ký tự đơn khác nhau có thể trùng tên (CLDR không đảm bảo duy nhất): chỉ liệt kê để biết, vì EmojiText gộp "tên, N lần"
theo CHÍNH emoji chứ không theo tên.
"""
import re
import sys
import unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent
KT = HERE.parent.parent / "app/src/main/java/com/example/vnscreenreader/core"
CHUNK_LINES = 150  # mỗi chuỗi hằng không quá giới hạn 65535 byte của tệp class

# --------------------------------------------------------------------------------------------- Unicode
def parse_props(path):
    props = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.split("#")[0].strip()
        if not line:
            continue
        rng, prop = [x.strip() for x in line.split(";")]
        a, _, b = rng.partition("..")
        a = int(a, 16)
        b = int(b, 16) if b else a
        props.setdefault(prop, set()).update(range(a, b + 1))
    return props


def to_ranges(cps):
    out = []
    for cp in sorted(cps):
        if out and cp == out[-1][1] + 1:
            out[-1][1] = cp
        else:
            out.append([cp, cp])
    return out


PROPS = parse_props(HERE / "emoji-data.txt")
EMOJI = PROPS["Emoji"]
PRESENTATION = PROPS["Emoji_Presentation"]

FE0F, KEYCAP, BLACK_FLAG, CANCEL_TAG = 0xFE0F, 0x20E3, 0x1F3F4, 0xE007F


def is_skin(cp):
    return 0x1F3FB <= cp <= 0x1F3FF


def is_tag(cp):
    return 0xE0020 <= cp <= 0xE007F


def is_regional_indicator(cp):
    return 0x1F1E6 <= cp <= 0x1F1FF


# Ký tự thường được viết ở dạng CHỮ (không kèm U+FE0F) nhưng người dùng hiểu là emoji: vẫn đọc tên.
PLAIN_TEXT_EMOJI = [
    0x2764, 0x263A, 0x2639, 0x26A0, 0x270C, 0x261D, 0x270D, 0x2714, 0x2716, 0x2744, 0x2763, 0x2600, 0x2601, 0x2602,
    0x2603, 0x260E, 0x2708, 0x2709, 0x2702, 0x270F, 0x2618, 0x2660, 0x2663, 0x2665, 0x2666, 0x2712, 0x2733, 0x2734,
]

# Ký hiệu KHÔNG phải emoji nhưng hay gặp trong giao diện (gạch đầu dòng, tích chọn, mũi tên sắp xếp...): (mã, Việt, Anh).
SYMBOLS = [
    (0x25CF, "chấm tròn đen", "black circle"), (0x25CB, "vòng tròn rỗng", "white circle"),
    (0x25C6, "hình thoi đặc", "black diamond"), (0x25C7, "hình thoi rỗng", "white diamond"),
    (0x25A0, "hình vuông đặc", "black square"), (0x25A1, "hình vuông rỗng", "white square"),
    (0x25B2, "tam giác đặc hướng lên", "black up-pointing triangle"),
    (0x25BC, "tam giác đặc hướng xuống", "black down-pointing triangle"),
    (0x25B3, "tam giác rỗng hướng lên", "white up-pointing triangle"),
    (0x25BD, "tam giác rỗng hướng xuống", "white down-pointing triangle"),
    (0x2713, "dấu tích", "check mark"), (0x2717, "dấu x chéo", "ballot x"),
    (0x2718, "dấu x chéo đậm", "heavy ballot x"), (0x27A4, "mũi tên nhọn hướng phải", "rightwards arrowhead"),
    (0x279C, "mũi tên đậm hướng phải", "heavy rightwards arrow"), (0x2610, "ô vuông trống", "empty checkbox"),
    (0x2612, "ô vuông có dấu x", "checkbox with x"), (0x2726, "ngôi sao bốn cánh đặc", "black four pointed star"),
    (0x2727, "ngôi sao bốn cánh rỗng", "white four pointed star"),
]

# Sửa tên (Việt, Anh) cho các ký tự đã có trong bảng cũ nhưng bị TRÙNG tên với ký tự khác.
OVERRIDE = {
    0x2605: ("ngôi sao đặc", "solid star"),
    0x2606: ("ngôi sao rỗng", "hollow star"),
    0x2B50: ("ngôi sao vàng", "yellow star"),
    0x2639: ("mặt cau mày", "frowning face"),
    0x1F508: ("loa âm lượng nhỏ", "speaker low volume"),
    0x1F509: ("loa âm lượng vừa", "speaker medium volume"),
    0x2714: ("dấu tích đậm", "heavy check mark"),
}

SKIN = [(0x1F3FB, "màu da rất sáng", "light skin tone"), (0x1F3FC, "màu da sáng", "medium-light skin tone"),
        (0x1F3FD, "màu da trung bình", "medium skin tone"), (0x1F3FE, "màu da sẫm", "medium-dark skin tone"),
        (0x1F3FF, "màu da rất sẫm", "dark skin tone")]

ZODIAC = [("Bạch Dương", "Aries"), ("Kim Ngưu", "Taurus"), ("Song Tử", "Gemini"), ("Cự Giải", "Cancer"),
          ("Sư Tử", "Leo"), ("Xử Nữ", "Virgo"), ("Thiên Bình", "Libra"), ("Bọ Cạp", "Scorpio"),
          ("Nhân Mã", "Sagittarius"), ("Ma Kết", "Capricorn"), ("Bảo Bình", "Aquarius"), ("Song Ngư", "Pisces")]

NUM_EN = ["twelve", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven"]

# Tên tiếng Anh: Unicode đặt tên kỹ thuật cho một số ký tự, thay bằng tên đọc được.
EN_OVERRIDE = {
    0x2194: "left-right arrow", 0x2195: "up-down arrow", 0x2196: "up-left arrow", 0x2197: "up-right arrow",
    0x2198: "down-right arrow", 0x2199: "down-left arrow", 0x21A9: "right arrow curving left",
    0x21AA: "left arrow curving right", 0x23E9: "fast-forward button", 0x23EA: "fast reverse button",
    0x23EB: "fast up button", 0x23EC: "fast down button", 0x23ED: "next track button",
    0x23EE: "last track button", 0x23EF: "play or pause button", 0x23FA: "record button", 0x25B6: "play button",
    0x25C0: "reverse button", 0x2934: "right arrow curving up", 0x2935: "right arrow curving down",
    0x2B05: "left arrow", 0x2B06: "up arrow", 0x2B07: "down arrow", 0x27A1: "right arrow",
    0x24C2: "circled M", 0x1F51A: "end arrow", 0x1F51B: "on arrow", 0x1F51C: "soon arrow", 0x1F51D: "top arrow",
    0x1F51F: "keycap 10", 0x1F520: "input latin uppercase", 0x1F521: "input latin lowercase",
    0x1F522: "input numbers", 0x1F523: "input symbols", 0x1F524: "input latin letters", 0x1F52A: "kitchen knife",
    0x1F52F: "dotted six-pointed star", 0x1F346: "eggplant", 0x1F385: "Santa Claus", 0x1F936: "Mrs. Claus",
    0x1F4F2: "mobile phone with arrow", 0x1F3F3: "white flag", 0x1F3F4: "black flag", 0x1F4A9: "pile of poo",
    0x1F357: "poultry leg", 0x1F1E6: "regional indicator A", 0x1F9D1: "person", 0x26F9: "person bouncing ball",
    0x1F574: "person in suit levitating", 0x1F575: "detective", 0x1F46F: "people with bunny ears",
    0x1F483: "woman dancing", 0x1F57A: "man dancing", 0x1F479: "ogre", 0x1F47A: "goblin", 0x1F572: "man with chinese cap",
    0x1F201: "Japanese “here” button", 0x1F202: "Japanese “service charge” button",
    0x1F21A: "Japanese “free of charge” button", 0x1F22F: "Japanese “reserved” button",
    0x1F232: "Japanese “prohibited” button", 0x1F233: "Japanese “vacancy” button",
    0x1F234: "Japanese “passing grade” button", 0x1F235: "Japanese “no vacancy” button",
    0x1F236: "Japanese “not free of charge” button", 0x1F237: "Japanese “monthly amount” button",
    0x1F238: "Japanese “application” button", 0x1F239: "Japanese “discount” button",
    0x1F23A: "Japanese “open for business” button", 0x1F250: "Japanese “bargain” button",
    0x1F251: "Japanese “acceptable” button", 0x3297: "Japanese “congratulations” button",
    0x3299: "Japanese “secret” button", 0x1F170: "A button (blood type)", 0x1F171: "B button (blood type)",
    0x1F17E: "O button (blood type)", 0x1F17F: "P button", 0x1F18E: "AB button (blood type)",
    0x1F191: "CL button", 0x1F192: "COOL button", 0x1F193: "FREE button", 0x1F194: "ID button",
    0x1F196: "NG button", 0x1F198: "SOS button", 0x1F199: "UP! button", 0x1F19A: "VS button",
}


def ucd_en(cp):
    name = unicodedata.name(chr(cp), "").lower()
    if name.startswith("emoji component "):
        name = name[len("emoji component "):]
    return name


# --------------------------------------------------------------------------------------------- nạp bảng
def hexkey(cps):
    return "-".join(f"{c:X}" for c in cps)


def read_version():
    """cldr/VERSION.txt (do extract_cldr.py ghi) -> {"CLDR": "49.0.0", "EMOJI": "18.0", ...}."""
    out = {}
    for line in (HERE / "cldr" / "VERSION.txt").read_text(encoding="utf-8").splitlines():
        key, _, value = line.partition("=")
        if key:
            out[key] = value
    return out


VERSION = read_version()


def parse_emoji_test(path):
    """emoji-test.txt -> danh sách (mã, trạng thái, phiên bản Emoji, tên Unicode) theo ĐÚNG thứ tự trong tệp."""
    rows = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        m = re.match(r"^([0-9A-F ]+?)\s*;\s*(\S+)\s*#\s*\S+\s+E(\d+\.\d+)\s+(.*)$", line)
        if not m:
            raise SystemExit("emoji-test.txt: dòng không đọc được: " + line)
        rows.append((tuple(int(h, 16) for h in m.group(1).split()), m.group(2), m.group(3), m.group(4)))
    return rows


def table_key(cps):
    """Khóa bảng tên, giống EmojiText.normalize: bỏ U+FE0F và màu da. Màu da đứng MỘT MÌNH thì giữ nguyên (EmojiText tra
    cả cụm khi chuẩn hóa ra rỗng)."""
    core = tuple(c for c in cps if c != FE0F)
    if len(core) > 1:
        core = tuple(c for c in core if not is_skin(c))
    return core


def tag_code(core):
    """Cờ vùng dạng thẻ: 1F3F4 + thẻ chữ thường + E007F -> 'gbeng'. Dạng khác: dừng với thông báo rõ (không đoán)."""
    letters = core[1:-1]
    if core[0] != BLACK_FLAG or core[-1] != CANCEL_TAG or not letters or not all(0xE0061 <= c <= 0xE007A for c in letters):
        raise SystemExit("chuỗi thẻ lạ (không phải cờ vùng 1F3F4 + chữ + E007F): " + hexkey(core))
    return "".join(chr(c - 0xE0000) for c in letters)


def composed_at_runtime(core):
    """Cờ quốc gia (hai ký tự chỉ báo vùng) và khung phím: EmojiText dựng tên từ tên vùng của hệ điều hành / từ ký tự."""
    return KEYCAP in core or (len(core) == 2 and all(is_regional_indicator(c) for c in core))


def wanted_keys(rows):
    """Từ emoji-test: (khóa -> (phiên bản Emoji, tên Unicode) theo thứ tự trong tệp, mã cờ vùng, khóa chỉ có dạng màu da).

    Chỉ lấy emoji KHÔNG màu da. Chuỗi có màu da đi kèm ký tự khác được EmojiText bỏ màu da trước khi tra bảng nên dùng
    khóa không màu da; riêng vài chuỗi chỉ tồn tại kèm NHIỀU màu da (ví dụ bắt tay hai màu da khác nhau), CLDR không có tên
    không màu da cho chúng -> không thêm, EmojiText ghép từ thành phần; số lượng được in ra khi chạy."""
    keys, toned, tags = {}, {}, []
    for cps, _status, version, uname in rows:
        core = tuple(c for c in cps if c != FE0F)
        if any(is_tag(c) for c in core):
            code = tag_code(core)
            if code not in tags:
                tags.append(code)
        elif composed_at_runtime(core):
            continue
        elif len(core) > 1 and any(is_skin(c) for c in core):
            toned.setdefault(table_key(cps), (version, uname))
        else:
            keys.setdefault(table_key(cps), (version, uname))
    return keys, tags, {k: v for k, v in toned.items() if k not in keys}


def load_cldr(lang):
    """cldr/names_<lang>.tsv -> (khóa -> tên, mã cờ vùng -> tên). Tên chép NGUYÊN VĂN; chỉ KHÓA được chuẩn hóa."""
    names, tags = {}, {}
    for line in (HERE / "cldr" / f"names_{lang}.tsv").read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        hexes, _, name = line.partition("\t")
        cps = tuple(int(h, 16) for h in hexes.split("-"))
        core = tuple(c for c in cps if c != FE0F)
        if any(is_tag(c) for c in core):
            target, key = tags, tag_code(core)
        elif composed_at_runtime(core):
            continue
        else:
            target, key = names, table_key(cps)
        if target.get(key, name) != name:
            raise SystemExit(f"CLDR {lang}: hai tên khác nhau cho cùng khóa {key}: '{target[key]}' và '{name}'")
        target[key] = name
    return names, tags


def apply_cldr(vi, en, wanted):
    """CLDR ghi đè tên cũ của mọi khóa nó có. Khóa MỚI chỉ được thêm khi nằm trong emoji-test (không kéo dấu câu hay ký hiệu
    ngoài emoji vào bảng). Trả về (số liệu từng ngôn ngữ, tên cờ vùng theo ngôn ngữ)."""
    report, tag_names = {}, {}
    for lang, table in (("vi", vi), ("en", en)):
        names, tags = load_cldr(lang)
        replaced = added = same = ignored = 0
        for key, name in names.items():
            if key in table:
                if table[key] == name:
                    same += 1
                else:
                    replaced += 1
                table[key] = name
            elif key in wanted:
                table[key] = name
                added += 1
            else:
                ignored += 1
        report[lang] = {"same": same, "replaced": replaced, "added": added, "ignored": ignored,
                        "curated_kept": sum(1 for k in table if k not in names)}
        tag_names[lang] = tags
    return report, tag_names


def build_names():
    vi, en = {}, {}  # key: tuple mã -> tên

    for line in (HERE / "names_curated.tsv").read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        key, v, e = (line.split("\t") + ["", ""])[:3]
        k = tuple(int(x, 16) for x in key.split("-"))
        vi[k] = v
        if e:
            en[k] = e

    for line in (HERE / "names_vi_extra.txt").read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        h, _, v = line.partition(" ")
        vi[(int(h, 16),)] = v.strip()

    for cp, (v, e) in OVERRIDE.items():
        vi[(cp,)], en[(cp,)] = v, e
    for cp, v, e in SYMBOLS + SKIN:
        vi[(cp,)], en[(cp,)] = v, e

    # Họ có quy tắc
    for i in range(12):
        hour = i + 1
        vi[(0x1F550 + i,)] = f"đồng hồ {hour} giờ"
        vi[(0x1F55C + i,)] = f"đồng hồ {hour} giờ rưỡi"
        en[(0x1F550 + i,)] = f"{NUM_EN[hour % 12]} o’clock"
        en[(0x1F55C + i,)] = f"{NUM_EN[hour % 12]}-thirty"
    for i, (v, e) in enumerate(ZODIAC):
        vi[(0x2648 + i,)] = f"chòm sao {v}"
        en[(0x2648 + i,)] = e
    for i in range(26):
        letter = chr(ord("A") + i)
        vi[(0x1F1E6 + i,)] = f"chữ cái {letter} của cờ"
        en[(0x1F1E6 + i,)] = f"regional indicator {letter}"

    # Tiếng Anh cho phần còn lại: lấy từ tên Unicode (có sửa).
    for k in list(vi):
        if len(k) == 1 and k not in en:
            en[k] = EN_OVERRIDE.get(k[0]) or ucd_en(k[0])
    for cp, e in EN_OVERRIDE.items():
        if (cp,) in vi:
            en[(cp,)] = e

    add_sequences(vi, en)

    # Lớp cao nhất: tên CHÍNH THỨC của Unicode CLDR ghi đè tên tay; khóa mới chỉ thêm khi có trong emoji-test.
    wanted, test_tags, tone_only = wanted_keys(parse_emoji_test(HERE / "emoji-test.txt"))
    report, cldr_tags = apply_cldr(vi, en, wanted)
    return vi, en, tag_table(cldr_tags), wanted, test_tags, tone_only, report


PERSONS = [(0x1F9D1, "", ""), (0x1F468, " nam", "man "), (0x1F469, " nữ", "woman ")]
ROLES = [
    (0x2695, "nhân viên y tế", "health worker"), (0x1F393, "sinh viên", "student"), (0x1F3EB, "giáo viên", "teacher"),
    (0x2696, "thẩm phán", "judge"), (0x1F33E, "nông dân", "farmer"), (0x1F373, "đầu bếp", "cook"),
    (0x1F527, "thợ sửa máy", "mechanic"), (0x1F3ED, "công nhân nhà máy", "factory worker"),
    (0x1F4BC, "nhân viên văn phòng", "office worker"), (0x1F52C, "nhà khoa học", "scientist"),
    (0x1F4BB, "lập trình viên", "technologist"), (0x1F3A4, "ca sĩ", "singer"), (0x1F3A8, "họa sĩ", "artist"),
    (0x2708, "phi công", "pilot"), (0x1F680, "phi hành gia", "astronaut"), (0x1F692, "lính cứu hỏa", "firefighter"),
    (0x1F9AF, "người cầm gậy dò đường", "with white cane"), (0x1F9BC, "người dùng xe lăn điện", "in motorized wheelchair"),
    (0x1F9BD, "người dùng xe lăn tay", "in manual wheelchair"),
]
ZWJ = 0x200D
HEART, KISS = 0x2764, 0x1F48B
M, W, B, G = 0x1F468, 0x1F469, 0x1F466, 0x1F467


def add_sequences(vi, en):
    def seq(cps, v, e):
        vi[tuple(cps)] = v
        en[tuple(cps)] = e

    def z(*parts):
        out = []
        for i, p in enumerate(parts):
            if i:
                out.append(ZWJ)
            out.append(p)
        return out

    for person, vsuffix, eprefix in PERSONS:
        for role, rv, re_ in ROLES:
            seq(z(person, role), rv + vsuffix, f"{eprefix}{re_}")
    # Gia đình
    fam = [((M, W, B), "gia đình bố mẹ và con trai", "family: man, woman, boy"),
           ((M, W, G), "gia đình bố mẹ và con gái", "family: man, woman, girl"),
           ((M, W, G, B), "gia đình bố mẹ, con gái và con trai", "family: man, woman, girl, boy"),
           ((M, W, B, B), "gia đình bố mẹ và hai con trai", "family: man, woman, boy, boy"),
           ((M, W, G, G), "gia đình bố mẹ và hai con gái", "family: man, woman, girl, girl"),
           ((M, M, B), "gia đình hai bố và con trai", "family: man, man, boy"),
           ((M, M, G), "gia đình hai bố và con gái", "family: man, man, girl"),
           ((W, W, B), "gia đình hai mẹ và con trai", "family: woman, woman, boy"),
           ((W, W, G), "gia đình hai mẹ và con gái", "family: woman, woman, girl"),
           ((M, B), "bố và con trai", "family: man, boy"), ((M, G), "bố và con gái", "family: man, girl"),
           ((W, B), "mẹ và con trai", "family: woman, boy"), ((W, G), "mẹ và con gái", "family: woman, girl")]
    for parts, v, e in fam:
        seq(z(*parts), v, e)
    # Cặp đôi, nụ hôn
    for a, b, v, e in [(W, M, "nam nữ", "woman, man"), (M, M, "hai nam", "man, man"), (W, W, "hai nữ", "woman, woman")]:
        seq(z(a, HEART, b), f"cặp đôi {v} với trái tim", f"couple with heart: {e}")
        seq(z(a, HEART, KISS, b), f"nụ hôn {v}", f"kiss: {e}")
    seq(z(0x1F9D1, HEART, 0x1F9D1), "cặp đôi với trái tim", "couple with heart")
    # Cờ và biểu tượng ghép
    seq(z(0x1F3F3, 0x1F308), "cờ cầu vồng", "rainbow flag")
    seq(z(0x1F3F3, 0x26A7), "cờ chuyển giới", "transgender flag")
    seq(z(0x1F3F4, 0x2620), "cờ cướp biển", "pirate flag")
    seq(z(HEART, 0x1F525), "trái tim rực lửa", "heart on fire")
    seq(z(HEART, 0x1FA79), "trái tim được băng bó", "mending heart")
    seq(z(0x1F62E, 0x1F4A8), "mặt thở phào", "face exhaling")
    seq(z(0x1F635, 0x1F4AB), "mặt chóng mặt xoay tròn", "face with spiral eyes")
    seq(z(0x1F636, 0x1F32B), "mặt trong sương mù", "face in clouds")
    seq(z(0x1F642, 0x2194), "mặt lắc đầu", "head shaking horizontally")
    seq(z(0x1F642, 0x2195), "mặt gật đầu", "head shaking vertically")
    seq(z(0x1F43B, 0x2744), "gấu Bắc cực", "polar bear")
    seq(z(0x1F415, 0x1F9BA), "chó dịch vụ", "service dog")
    seq(z(0x1F408, 0x2B1B), "mèo đen", "black cat")
    seq(z(0x1F426, 0x2B1B), "chim đen", "black bird")
    seq(z(0x1F426, 0x1F525), "chim phượng hoàng", "phoenix")
    seq(z(0x1F441, 0x1F5E8), "mắt trong bong bóng thoại", "eye in speech bubble")
    seq(z(0x1F9D1, 0x1F91D, 0x1F9D1), "hai người nắm tay", "people holding hands")
    seq(z(0x1F34B, 0x1F7E9), "quả chanh xanh", "lime")
    seq(z(0x1F426, 0x2B1B), "chim đen", "black bird")


TAG_FLAGS = [("gbeng", "cờ nước Anh", "flag of England"), ("gbsct", "cờ Scotland", "flag of Scotland"),
             ("gbwls", "cờ xứ Wales", "flag of Wales")]


def tag_table(cldr_tags):
    """[(mã, Việt, Anh)]: tên CLDR nếu có, không thì tên tay ở TAG_FLAGS; thứ tự TAG_FLAGS trước, mã CLDR khác theo sau."""
    curated = {c: (v, e) for c, v, e in TAG_FLAGS}
    codes = list(curated) + [c for c in cldr_tags["vi"] if c not in curated]
    out = []
    for code in codes:
        v = cldr_tags["vi"].get(code) or curated.get(code, ("", ""))[0]
        e = cldr_tags["en"].get(code) or curated.get(code, ("", ""))[1]
        if not v or not e:
            raise SystemExit(f"cờ vùng '{code}' thiếu tên")
        out.append((code, v, e))
    return out

# --------------------------------------------------------------------------------------------- kiểm tra
def check(vi, en, tags, wanted, test_tags):
    problems = []
    for key in wanted:
        for lang, table in (("vi", vi), ("en", en)):
            if not table.get(key, "").strip():
                problems.append(f"thiếu tên {lang} của emoji trong emoji-test: {hexkey(key)}")
    for cp in sorted(c for c in EMOJI if c > 0xFF):
        for lang, table in (("vi", vi), ("en", en)):
            if not table.get((cp,), "").strip():
                problems.append(f"thiếu tên {lang} U+{cp:X} (có thuộc tính Emoji)")
    have = {c for c, _, _ in tags}
    for code in test_tags:
        if code not in have:
            problems.append(f"thiếu tên cờ vùng '{code}'")
    if vi.keys() != en.keys():
        problems.append("bảng Việt và bảng Anh không cùng tập khóa")
    return problems


def duplicate_names(vi, en):
    """Tên trùng giữa các ký tự đơn (chỉ để biết; không phải lỗi)."""
    out = []
    for lang, table in (("vi", vi), ("en", en)):
        seen = {}
        for k, name in table.items():
            if len(k) == 1:
                seen.setdefault(name.strip().lower(), []).append(k[0])
        for name, cps in seen.items():
            if len(cps) > 1:
                out.append(f"{lang} '{name}': " + ", ".join(f"U+{c:X}" for c in cps))
    return out


# --------------------------------------------------------------------------------------------- ghi Kotlin
HEADER = ("// SINH TỰ ĐỘNG bởi tools/emoji/build_emoji.py từ tools/emoji/*. KHÔNG sửa tay: sửa bảng nguồn rồi chạy lại.\n")


def ints(values):
    lines, cur = [], "        "
    for v in values:
        item = f"0x{v:X}, "
        if len(cur) + len(item) > 118:
            lines.append(cur.rstrip())
            cur = "        "
        cur += item
    lines.append(cur.rstrip())
    return "\n".join(lines)


def write_data():
    pres = [x for r in to_ranges(PRESENTATION) for x in r]
    allr = [x for r in to_ranges(EMOJI) for x in r]
    text = f'''package com.example.vnscreenreader.core

{HEADER}
/**
 * Thuộc tính emoji theo Unicode (Emoji {VERSION["EMOJI"]}). Dùng để nhận diện CHÍNH XÁC thay cho các dải mã
 * rộng: dải cũ coi hàng nghìn ký tự không phải emoji (● ✓ ➤ ☐ ...) là emoji và đọc thành "biểu tượng cảm xúc".
 */
object EmojiData {{

    /** Cặp [từ, đến] đã sắp xếp: ký tự mặc định hiển thị dạng hình (Emoji_Presentation). */
    private val PRESENTATION = intArrayOf(
{ints(pres)}
    )

    /** Cặp [từ, đến] đã sắp xếp: mọi ký tự có thuộc tính Emoji (kể cả loại mặc định hiển thị dạng chữ). */
    private val ALL = intArrayOf(
{ints(allr)}
    )

    /** Ký tự dạng chữ (không có U+FE0F) mà người dùng vẫn hiểu là emoji: đọc tên. */
    private val PLAIN_TEXT = intArrayOf(
{ints(sorted(PLAIN_TEXT_EMOJI))}
    )

    fun isPresentation(cp: Int): Boolean = inRanges(PRESENTATION, cp)

    fun isEmoji(cp: Int): Boolean = inRanges(ALL, cp)

    fun isPlainTextEmoji(cp: Int): Boolean = PLAIN_TEXT.binarySearch(cp) >= 0

    /** Duyệt mọi ký tự Emoji_Presentation (dùng để kiểm thử độ phủ của bảng tên). */
    internal fun forEachPresentation(action: (Int) -> Unit) {{
        var i = 0
        while (i < PRESENTATION.size) {{
            for (cp in PRESENTATION[i]..PRESENTATION[i + 1]) action(cp)
            i += 2
        }}
    }}

    private fun inRanges(ranges: IntArray, cp: Int): Boolean {{
        var lo = 0
        var hi = ranges.size / 2 - 1
        while (lo <= hi) {{
            val mid = (lo + hi) ushr 1
            when {{
                cp < ranges[mid * 2] -> hi = mid - 1
                cp > ranges[mid * 2 + 1] -> lo = mid + 1
                else -> return true
            }}
        }}
        return false
    }}
}}
'''
    (KT / "EmojiData.kt").write_text(text, encoding="utf-8")


def lines_for(table, tags):
    rows = [f"{hexkey(k)}={v}" for k, v in sorted(table.items())]
    rows += [f"T:{code}={name}" for code, name in tags]
    return rows


def chunks(rows):
    out = []
    for i in range(0, len(rows), CHUNK_LINES):
        body = "\n".join(rows[i:i + CHUNK_LINES])
        assert '"""' not in body and "$" not in body and "\\" not in body
        out.append('        """\n' + body + '\n"""')
    return ",\n".join(out)


def write_names(vi, en, tags):
    symbol_cps = sorted(k[0] for k in vi if len(k) == 1 and k[0] not in EMOJI)
    text = f'''package com.example.vnscreenreader.core

{HEADER}
/**
 * Tên biểu tượng cảm xúc theo ngôn ngữ (Việt, Anh). Tên lấy NGUYÊN VĂN từ Unicode CLDR {VERSION["CLDR"]} (Emoji
 * {VERSION["EMOJI"]}; nguồn và SHA-256 ở tools/emoji/NGUON_DU_LIEU.txt); chỉ khóa CLDR không có (★ ☆ ☐ ☒ ✓ ✗, chữ cái chỉ báo
 * vùng...) còn dùng tên tay. Khóa là chuỗi emoji ĐÃ CHUẨN HÓA (bỏ U+FE0F, màu da, thẻ); cờ quốc gia và khung phím không
 * nằm trong bảng mà do [EmojiText] dựng từ mã vùng / ký tự. Hai ký tự khác nhau có thể trùng tên (CLDR không đảm bảo
 * duy nhất). Bảng được nạp lười từ chuỗi dữ liệu để không vượt giới hạn kích thước phương thức của JVM.
 */
object EmojiNames {{

    /** Phiên bản Unicode CLDR và Emoji mà bảng tên được sinh từ đó. */
    const val CLDR_VERSION = "{VERSION["CLDR"]}"
    const val EMOJI_VERSION = "{VERSION["EMOJI"]}"

    val VI: Map<String, String> by lazy(LazyThreadSafetyMode.PUBLICATION) {{ parse(VI_DATA) }}

    val EN: Map<String, String> by lazy(LazyThreadSafetyMode.PUBLICATION) {{ parse(EN_DATA) }}

    /** Ký hiệu KHÔNG thuộc nhóm emoji nhưng có tên (gạch đầu dòng ●, dấu tích ✓, ngôi sao ★...). */
    val SYMBOL_CODE_POINTS: Set<Int> = setOf({", ".join(f"0x{c:X}" for c in symbol_cps)})

    private fun parse(chunks: Array<String>): Map<String, String> {{
        val out = HashMap<String, String>(2048)
        for (chunk in chunks) {{
            for (line in chunk.lineSequence()) {{
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                out[keyOf(line.substring(0, eq))] = line.substring(eq + 1)
            }}
        }}
        return out
    }}

    /** "1F468-200D-1F469" -> chuỗi emoji; "T:gbeng" -> "tag:gbeng". */
    private fun keyOf(hex: String): String {{
        if (hex.startsWith("T:")) return "tag:" + hex.substring(2)
        val sb = StringBuilder()
        for (part in hex.split('-')) sb.appendCodePoint(part.toInt(16))
        return sb.toString()
    }}

    private val VI_DATA: Array<String> = arrayOf(
{chunks(lines_for(vi, [(c, v) for c, v, _ in tags]))}
    )

    private val EN_DATA: Array<String> = arrayOf(
{chunks(lines_for(en, [(c, e) for c, _, e in tags]))}
    )
}}
'''
    (KT / "EmojiNames.kt").write_text(text, encoding="utf-8")


def main():
    vi, en, tags, wanted, test_tags, tone_only, report = build_names()
    problems = check(vi, en, tags, wanted, test_tags)
    print(f"Nguồn: CLDR {VERSION['CLDR']}, Emoji {VERSION['EMOJI']}")
    print(f"VI {len(vi)} mục, EN {len(en)} mục (+{len(tags)} cờ vùng); emoji không màu da trong emoji-test "
          f"(trừ cờ quốc gia và khung phím): {len(wanted)}; có thuộc tính Emoji, mã > 0xFF: {len([c for c in EMOJI if c > 0xFF])}")
    for lang in ("vi", "en"):
        r = report[lang]
        print(f"CLDR {lang}: đổi tên {r['replaced']}, thêm mới {r['added']}, giữ nguyên {r['same']}, "
              f"không thêm {r['ignored']} (không phải emoji trong emoji-test), còn tên tay {r['curated_kept']} khóa CLDR không có")
    print(f"{len(tone_only)} chuỗi chỉ tồn tại kèm nhiều màu da: CLDR không có tên không màu da, EmojiText ghép từ thành phần")
    dups = duplicate_names(vi, en)
    print(f"{len(dups)} tên trùng giữa các ký tự đơn (chỉ để biết)" + (":" if dups else ""))
    for d in dups:
        print("  " + d)
    if problems:
        print("\n".join(problems))
        print(f"{len(problems)} vấn đề")
        sys.exit(1)
    if "--check" in sys.argv:
        print("OK (chỉ kiểm tra)")
        return
    write_data()
    write_names(vi, en, tags)
    print("Đã ghi EmojiData.kt và EmojiNames.kt")


if __name__ == "__main__":
    main()
