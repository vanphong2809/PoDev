#!/usr/bin/env python3
"""Kiểm tra nội dung InterviewVault (articles + questions + quizzes).

Chạy: python3 content/tools/validate_content.py [--strict-counts]
Thoát mã 1 nếu có lỗi.
"""
import re
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parent.parent
ARTICLES = ROOT / "articles"
QUESTIONS = ROOT / "questions"
QUIZZES = ROOT / "quizzes"

TOPICS = {
    "java", "spring", "design-pattern", "solid-clean", "system-design", "security",
    "kafka", "redis", "database", "elasticsearch", "aws", "devops", "ai",
}
LEVELS = {"basic", "intermediate", "advanced", "expert"}
CALLOUTS = {"tip", "pitfall", "interview"}
# Hạn mức câu hỏi theo docs/CONTENT_PLAN.md. Mặc định 25 câu/chủ đề; chủ đề có
# lộ trình nấc thang mở rộng (thêm bài nền) được ghi đè riêng.
LEVEL_QUOTA = {"basic": 6, "intermediate": 8, "advanced": 7, "expert": 4}
TOPIC_LEVEL_QUOTA = {
    "java": {"basic": 17, "intermediate": 17, "advanced": 9, "expert": 4},
    "spring": {"basic": 18, "intermediate": 22, "advanced": 14, "expert": 8},
    "design-pattern": {"basic": 13, "intermediate": 27, "advanced": 17, "expert": 4},
    "database": {"basic": 25, "intermediate": 11, "advanced": 9, "expert": 5},
    "solid-clean": {"basic": 8, "intermediate": 10, "advanced": 8, "expert": 4},
    "system-design": {"basic": 23, "intermediate": 26, "advanced": 20, "expert": 11},
    "security": {"basic": 9, "intermediate": 11, "advanced": 9, "expert": 5},
    "kafka": {"basic": 27, "intermediate": 11, "advanced": 11, "expert": 5},
    "redis": {"basic": 26, "intermediate": 12, "advanced": 10, "expert": 8},
    "aws": {"basic": 8, "intermediate": 12, "advanced": 11, "expert": 5},
    "elasticsearch": {"basic": 9, "intermediate": 11, "advanced": 11, "expert": 5},
    "devops": {"basic": 9, "intermediate": 11, "advanced": 11, "expert": 5},
    "ai": {"basic": 9, "intermediate": 14, "advanced": 13, "expert": 6},
}


def quota_for(topic: str) -> dict:
    return TOPIC_LEVEL_QUOTA.get(topic, LEVEL_QUOTA)


# Trắc nghiệm (content/quizzes/<topic>.yml): 4 phương án, chọn 1 hoặc chọn nhiều (2–3 đúng).
# Đang mở rộng từng chủ đề từ 50 lên 200 câu: chủ đề đã mở rộng khai báo trong QUIZ_TOPIC_LEVEL_QUOTA,
# chủ đề chưa làm giữ mức 50 câu.
QUIZ_LEVEL_QUOTA = {"basic": 14, "intermediate": 16, "advanced": 12, "expert": 8}
QUIZ_LEVEL_QUOTA_200 = {"basic": 80, "intermediate": 60, "advanced": 40, "expert": 20}
QUIZ_TOPIC_LEVEL_QUOTA = {
    "java": QUIZ_LEVEL_QUOTA_200,
    "spring": QUIZ_LEVEL_QUOTA_200,
    "design-pattern": QUIZ_LEVEL_QUOTA_200,
    "solid-clean": QUIZ_LEVEL_QUOTA_200,
    "system-design": QUIZ_LEVEL_QUOTA_200,
    "security": QUIZ_LEVEL_QUOTA_200,
    "kafka": QUIZ_LEVEL_QUOTA_200,
    "redis": QUIZ_LEVEL_QUOTA_200,
    "database": QUIZ_LEVEL_QUOTA_200,
    "elasticsearch": QUIZ_LEVEL_QUOTA_200,
}
QUIZ_TYPES = {"single", "multiple"}


def quiz_quota_for(topic: str) -> dict:
    return QUIZ_TOPIC_LEVEL_QUOTA.get(topic, QUIZ_LEVEL_QUOTA)


def quiz_text_key(z: dict) -> str:
    """Khoá so trùng: câu hỏi + code + 4 phương án (không phân biệt thứ tự, hoa thường, khoảng trắng)."""
    code = z.get("code") if isinstance(z.get("code"), dict) else {}
    opts = sorted(str(o) for o in z.get("options") or [])
    parts = [str(z.get("question", "")), str(code.get("text", "")), *opts]
    return "\x00".join(" ".join(p.split()).lower() for p in parts)

errors: list[str] = []
warnings: list[str] = []


def err(where: str, msg: str) -> None:
    errors.append(f"[ERROR] {where}: {msg}")


def warn(where: str, msg: str) -> None:
    warnings.append(f"[WARN]  {where}: {msg}")


def words(s: str) -> int:
    return len(s.split())


# ---------------------------------------------------------------- articles
FM_RE = re.compile(r"\A---\n(.*?)\n---\n(.*)\Z", re.S)
ARTICLE_REQUIRED = [
    "id", "slug", "title", "summary", "topic", "subtopic", "level",
    "readTimeMin", "tags", "updatedAt", "relatedQuestions",
]


def check_callouts(where: str, body: str) -> None:
    in_code = False
    open_kind = None
    for n, line in enumerate(body.splitlines(), 1):
        if line.startswith("```"):
            in_code = not in_code
            continue
        if in_code:
            continue
        m = re.match(r"^:::(\w+)(?:\s+.*)?$", line)
        if m:
            if open_kind:
                err(where, f"dòng {n}: callout '{open_kind}' chưa đóng trước khi mở callout mới")
            kind = m.group(1)
            if kind not in CALLOUTS:
                err(where, f"dòng {n}: loại callout không hợp lệ '{kind}'")
            open_kind = kind
        elif line.strip() == ":::":
            if not open_kind:
                err(where, f"dòng {n}: ':::' đóng nhưng không có callout đang mở")
            open_kind = None
    if open_kind:
        err(where, f"callout '{open_kind}' không được đóng")
    if in_code:
        err(where, "code fence ``` không được đóng")


FLOW_ARROW = re.compile(r"^(.+?)\s+(-->|->|-x)\s+(.+?)\s*:\s*(.*)$")
FLOW_NOTE = re.compile(r"^note(?:\s+(.+?))?\s*:\s*(.*)$", re.I)
FLOW_KV = re.compile(r"^(title|actors)\s*:\s*(.*)$", re.I)


def check_flows(where: str, body: str) -> None:
    """Khối ```flow (sơ đồ luồng có hoạt ảnh): cùng cú pháp với web/src/lib/flow.ts."""
    for m in re.finditer(r"^```flow\n(.*?)\n```", body, re.S | re.M):
        actors: list[str] | None = None
        steps = 0
        for raw in m.group(1).splitlines():
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            kv = FLOW_KV.match(line)
            if kv:
                if kv.group(1).lower() == "actors":
                    actors = [x.strip() for x in kv.group(2).split(",") if x.strip()]
                continue
            used: list[str] = []
            a = FLOW_ARROW.match(line)
            n = FLOW_NOTE.match(line)
            if a:
                used = [a.group(1).strip(), a.group(3).strip()]
                if not a.group(4).split(" | ")[0].strip():
                    err(where, f"flow: bước thiếu nhãn: {line}")
            elif n:
                used = [n.group(1).strip()] if n.group(1) else []
            else:
                err(where, f"flow: dòng sai cú pháp: {line}")
                continue
            steps += 1
            if actors is not None:
                for u in used:
                    if u not in actors:
                        err(where, f"flow: actor '{u}' chưa khai báo trong actors")
        if steps == 0:
            err(where, "flow: sơ đồ không có bước nào")
        if actors is not None and len(actors) > 5:
            warn(where, f"flow: {len(actors)} actor, sơ đồ sẽ phải cuộn ngang trên điện thoại (nên <= 4)")
        if steps > 12:
            warn(where, f"flow: {steps} bước, nên tách sơ đồ (<= 12 bước)")


def load_articles() -> dict:
    arts = {}
    for p in sorted(ARTICLES.glob("*.md")):
        where = f"articles/{p.name}"
        text = p.read_text(encoding="utf-8")
        m = FM_RE.match(text)
        if not m:
            err(where, "thiếu front matter ---")
            continue
        try:
            fm = yaml.safe_load(m.group(1))
        except yaml.YAMLError as e:
            err(where, f"front matter YAML lỗi: {e}")
            continue
        body = m.group(2)
        for k in ARTICLE_REQUIRED:
            if k not in fm or fm[k] in (None, ""):
                err(where, f"thiếu trường '{k}'")
        if fm.get("slug") and fm["slug"] != p.stem:
            err(where, f"slug '{fm['slug']}' không khớp tên file '{p.stem}'")
        if fm.get("id") and fm.get("slug") and fm["id"] != f"art-{fm['slug']}":
            err(where, f"id '{fm['id']}' phải là 'art-{fm['slug']}'")
        if fm.get("topic") not in TOPICS:
            err(where, f"topic không hợp lệ: {fm.get('topic')}")
        if fm.get("level") not in LEVELS:
            err(where, f"level không hợp lệ: {fm.get('level')}")
        if isinstance(fm.get("summary"), str) and len(fm["summary"]) > 220:
            err(where, f"summary dài {len(fm['summary'])} > 220 ký tự")
        if not isinstance(fm.get("readTimeMin"), int) or fm["readTimeMin"] <= 0:
            err(where, "readTimeMin phải là số nguyên dương")
        if not isinstance(fm.get("tags"), list) or not fm["tags"]:
            err(where, "tags phải là danh sách không rỗng")
        if not isinstance(fm.get("relatedQuestions"), list) or not fm["relatedQuestions"]:
            err(where, "relatedQuestions phải là danh sách không rỗng")

        # body
        if re.search(r"^#\s", body, re.M):
            # bỏ qua dòng trong code fence
            in_code = False
            for n, line in enumerate(body.splitlines(), 1):
                if line.startswith("```"):
                    in_code = not in_code
                if not in_code and re.match(r"^#\s", line):
                    err(where, f"dòng {n}: không dùng H1 trong thân bài")
        # bỏ khối code và inline code: ví dụ payload HTML trong code được phép
        prose = re.sub(r"```.*?```", "", body, flags=re.S)
        prose = re.sub(r"`[^`\n]*`", "", prose)
        if re.search(r"<(div|span|p|br|img|script|table)\b", prose, re.I):
            err(where, "không dùng HTML thô")
        check_callouts(where, body)
        check_flows(where, body)

        h2 = [l for l in body.splitlines() if l.startswith("## ")]
        if not h2 or not h2[-1].strip().lower().startswith("## key takeaways"):
            err(where, "mục cuối phải là '## Key takeaways'")
        else:
            tail = body.split(h2[-1], 1)[1]
            bullets = [l for l in tail.splitlines() if l.strip().startswith("- ")]
            if not 3 <= len(bullets) <= 6:
                err(where, f"Key takeaways cần 3–6 gạch đầu dòng, có {len(bullets)}")
            for b in bullets:
                if len(b.strip()[2:]) > 160:
                    err(where, f"Key takeaway dài >160 ký tự: {b.strip()[:50]}...")
        numbered = [l for l in h2 if not l.lower().startswith("## key takeaways")]
        for l in numbered:
            if not re.match(r"^## \d+\.\s", l):
                warn(where, f"mục lớn nên đánh số '## N. ...': {l}")
        if len(body.split()) < 500:
            warn(where, f"bài khá ngắn ({len(body.split())} từ)")
        arts[fm.get("id")] = {"fm": fm, "file": p.name}
    return arts


# --------------------------------------------------------------- questions
Q_REQUIRED = [
    "id", "title", "subtopic", "level", "frequent", "tags", "estimatedSeconds",
    "article", "short", "detail", "code", "followups", "pitfalls",
]


def load_questions() -> dict:
    qs = {}
    for p in sorted(QUESTIONS.glob("*.yml")):
        where = f"questions/{p.name}"
        try:
            data = yaml.safe_load(p.read_text(encoding="utf-8"))
        except yaml.YAMLError as e:
            err(where, f"YAML lỗi: {e}")
            continue
        topic = data.get("topic")
        if topic not in TOPICS:
            err(where, f"topic không hợp lệ: {topic}")
        if topic != p.stem:
            err(where, f"topic '{topic}' không khớp tên file '{p.stem}'")
        items = data.get("questions") or []
        levels = []
        for i, q in enumerate(items):
            w = f"{where}#{q.get('id', i)}"
            for k in Q_REQUIRED:
                if k not in q:
                    err(w, f"thiếu trường '{k}'")
            qid = q.get("id", "")
            if not re.match(rf"^q-{re.escape(str(topic))}-\d{{2}}$", qid):
                err(w, f"id phải có dạng q-{topic}-NN")
            if qid in qs:
                err(w, "id bị trùng")
            if q.get("level") not in LEVELS:
                err(w, f"level không hợp lệ: {q.get('level')}")
            levels.append(q.get("level"))
            if not isinstance(q.get("frequent"), bool):
                err(w, "frequent phải là true/false")
            if not isinstance(q.get("estimatedSeconds"), int) or q["estimatedSeconds"] <= 0:
                err(w, "estimatedSeconds phải là số nguyên dương")
            if not isinstance(q.get("tags"), list) or not q["tags"]:
                err(w, "tags phải là danh sách không rỗng")
            elif not all(isinstance(t, str) and t.strip() for t in q["tags"]):
                err(w, "mọi tag phải là chuỗi (tag số trần như 502 làm backend dừng; dùng http-502)")
            for k in ("short", "detail", "title"):
                if not isinstance(q.get(k), str) or not q[k].strip():
                    err(w, f"'{k}' rỗng")
            if isinstance(q.get("short"), str):
                n = words(q["short"])
                if n < 20 or n > 110:
                    warn(w, f"short có {n} từ (kỳ vọng 20–110)")
            if isinstance(q.get("detail"), str):
                n = words(q["detail"])
                if n < 100 or n > 420:
                    warn(w, f"detail có {n} từ (kỳ vọng 100–420)")
            code = q.get("code")
            if code is not None:
                if not (isinstance(code, dict) and code.get("language") and code.get("text")):
                    err(w, "code phải là null hoặc {language, text}")
            fu = q.get("followups")
            if not isinstance(fu, list) or not 2 <= len(fu) <= 4:
                err(w, "followups cần 2–4 mục")
            pf = q.get("pitfalls")
            if not isinstance(pf, list) or not 1 <= len(pf) <= 3:
                err(w, "pitfalls cần 1–3 mục")
            qs[qid] = {"q": q, "topic": topic, "file": p.name}
        quota = quota_for(topic)
        expected = sum(quota.values())
        if len(items) != expected:
            warn(where, f"có {len(items)} câu (kỳ vọng {expected})")
        else:
            got = {lv: levels.count(lv) for lv in quota}
            if got != quota:
                warn(where, f"phân bố level {got} khác kỳ vọng {quota}")
    return qs


def load_quizzes(arts: dict) -> dict:
    zs = {}
    if not QUIZZES.is_dir():
        return zs
    article_ids = set(arts)
    seen_text: dict[str, str] = {}
    for p in sorted(QUIZZES.glob("*.yml")):
        where = f"quizzes/{p.name}"
        try:
            data = yaml.safe_load(p.read_text(encoding="utf-8"))
        except yaml.YAMLError as e:
            err(where, f"YAML lỗi: {e}")
            continue
        topic = data.get("topic")
        if topic not in TOPICS:
            err(where, f"topic không hợp lệ: {topic}")
        if topic != p.stem:
            err(where, f"topic '{topic}' không khớp tên file '{p.stem}'")
        items = data.get("quizzes") or []
        levels, types, positions, multi_letters = [], [], [], []
        for i, z in enumerate(items):
            w = f"{where}#{z.get('id', i)}"
            zid = z.get("id", "")
            if not re.match(rf"^qz-{re.escape(str(topic))}-\d{{2,3}}$", str(zid)):
                err(w, f"id phải có dạng qz-{topic}-NN")
            if zid in zs:
                err(w, "id bị trùng")
            if z.get("level") not in LEVELS:
                err(w, f"level không hợp lệ: {z.get('level')}")
            levels.append(z.get("level"))
            kind = z.get("type")
            if kind not in QUIZ_TYPES:
                err(w, "type phải là single hoặc multiple")
            types.append(kind)
            if not isinstance(z.get("subtopic"), str) or not z["subtopic"].strip():
                err(w, "subtopic rỗng")
            if not isinstance(z.get("tags"), list) or not z["tags"] \
                    or not all(isinstance(t, str) and t.strip() for t in z["tags"]):
                err(w, "tags phải là danh sách chuỗi không rỗng")
            for k in ("question", "explanation"):
                if not isinstance(z.get(k), str) or not z[k].strip():
                    err(w, f"'{k}' rỗng")
            opts = z.get("options")
            if not isinstance(opts, list) or len(opts) != 4 \
                    or not all(isinstance(o, str) and o.strip() for o in opts):
                err(w, "options phải gồm đúng 4 chuỗi không rỗng (đặt trong dấu nháy để YAML không đổi kiểu)")
            elif len({o.strip() for o in opts}) != 4:
                err(w, "các phương án không được trùng nhau")
            ans = z.get("answer")
            if not isinstance(ans, list) or not ans or not all(a in ("A", "B", "C", "D") for a in ans) \
                    or len(set(ans)) != len(ans):
                err(w, "answer phải là danh sách chữ cái A–D không lặp")
            else:
                if kind == "single" and len(ans) != 1:
                    err(w, "câu chọn 1 phải có đúng 1 đáp án")
                if kind == "multiple" and not 2 <= len(ans) <= 3:
                    err(w, "câu chọn nhiều phải có 2–3 đáp án đúng")
                if kind == "single":
                    positions.append(ans[0])
                else:
                    multi_letters.extend(ans)
            code = z.get("code")
            if code is not None and not (isinstance(code, dict) and code.get("language") and code.get("text")):
                err(w, "code phải là null hoặc {language, text}")
            aid = z.get("article")
            if aid is not None and aid not in article_ids:
                err(w, f"article không tồn tại: {aid}")
            if isinstance(z.get("explanation"), str):
                n = words(z["explanation"])
                if n < 15 or n > 220:
                    warn(w, f"explanation có {n} từ (kỳ vọng 15–220)")
            key = quiz_text_key(z)
            if key in seen_text:
                err(w, f"trùng nội dung với {seen_text[key]}")
            seen_text.setdefault(key, str(zid))
            zs[zid] = {"z": z, "topic": topic, "file": p.name}
        quota = quiz_quota_for(topic)
        expected = sum(quota.values())
        if len(items) != expected:
            warn(where, f"có {len(items)} câu trắc nghiệm (kỳ vọng {expected})")
        else:
            got = {lv: levels.count(lv) for lv in quota}
            if got != quota:
                warn(where, f"phân bố level {got} khác kỳ vọng {quota}")
        multi = types.count("multiple")
        multi_min, multi_max = round(expected * 0.24), round(expected * 0.40)  # 50 câu: 12–20; 200 câu: 48–80
        if not multi_min <= multi <= multi_max:
            warn(where, f"có {multi} câu chọn nhiều (kỳ vọng {multi_min}–{multi_max} trong {expected})")
        if multi_letters:
            for letter in "ABCD":
                share = multi_letters.count(letter) / len(multi_letters)
                if share > 0.35 or share < 0.15:
                    warn(where, f"đáp án đúng của câu chọn nhiều lệch vị trí: {letter} chiếm {share:.0%}")
        if positions:
            for letter in "ABCD":
                share = positions.count(letter) / len(positions)
                if share > 0.40 or share < 0.10:
                    warn(where, f"đáp án đúng của câu chọn 1 lệch vị trí: {letter} chiếm {share:.0%}")
    return zs


# ------------------------------------------------------------- cross-check
def cross_check(arts: dict, qs: dict) -> None:
    # article.relatedQuestions -> question tồn tại và trỏ ngược về article
    for aid, a in arts.items():
        where = f"articles/{a['file']}"
        for qid in a["fm"].get("relatedQuestions") or []:
            if qid not in qs:
                err(where, f"relatedQuestions tham chiếu câu không tồn tại: {qid}")
            elif qs[qid]["q"].get("article") != aid:
                err(where, f"{qid}.article = {qs[qid]['q'].get('article')!r}, "
                           f"nhưng bài này liệt kê nó (cần trỏ lại {aid})")
        slugs = {x["fm"].get("slug") for x in arts.values()}
        for s in a["fm"].get("relatedArticles") or []:
            if s not in slugs:
                err(where, f"relatedArticles tham chiếu slug không tồn tại: {s}")
            else:
                # liên kết hai chiều giữa các bài
                other = next(x for x in arts.values() if x["fm"].get("slug") == s)
                if a["fm"].get("slug") not in (other["fm"].get("relatedArticles") or []):
                    warn(where, f"relatedArticles {s} không trỏ ngược lại")
    # question.article -> article tồn tại và liệt kê câu hỏi
    for qid, e in qs.items():
        aid = e["q"].get("article")
        if aid is None:
            continue
        w = f"questions/{e['file']}#{qid}"
        if aid not in arts:
            err(w, f"article không tồn tại: {aid}")
        elif qid not in (arts[aid]["fm"].get("relatedQuestions") or []):
            err(w, f"bài {aid} không liệt kê {qid} trong relatedQuestions")
        elif arts[aid]["fm"].get("topic") != e["topic"]:
            warn(w, f"bài {aid} thuộc topic khác ({arts[aid]['fm'].get('topic')})")


def main() -> int:
    strict = "--strict-counts" in sys.argv
    arts = load_articles()
    qs = load_questions()
    zs = load_quizzes(arts)
    cross_check(arts, qs)

    if len(arts) < 10:
        (err if strict else warn)("summary", f"số bài viết = {len(arts)} (kỳ vọng >= 10, ít nhất 1/chủ đề)")
    expected_qs = sum(sum(quota_for(t).values()) for t in TOPICS)
    if len(qs) != expected_qs:
        (err if strict else warn)("summary", f"số câu hỏi = {len(qs)} (kỳ vọng {expected_qs})")
    topics_a = {a["fm"].get("topic") for a in arts.values()}
    for t in sorted(TOPICS - topics_a):
        warn("summary", f"chủ đề '{t}' chưa có bài viết")

    for w in warnings:
        print(w)
    for e in errors:
        print(e)
    print(f"\nBài viết: {len(arts)} | Câu hỏi: {len(qs)} | Trắc nghiệm: {len(zs)} | "
          f"Lỗi: {len(errors)} | Cảnh báo: {len(warnings)}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
