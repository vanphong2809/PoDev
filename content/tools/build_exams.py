#!/usr/bin/env python3
"""Ghép đề thi từ content/exam_src/exNN.txt → content/exams/exam-NN.yml.
Đề 01–10: 47 câu tự soạn + 3 câu nền tảng lấy từ ngân hàng trắc nghiệm cơ bản. Đề 11+: 50 câu tự soạn (5 câu nền tảng, cấp basic).
Kiểm tra
cấu trúc (50 câu, 5 câu chọn nhiều, 5 câu nền tảng) và tỉ lệ trùng với menu Trắc nghiệm (phải ≤ 10%).

Định dạng một dòng nguồn: chủ_đề|cấp_độ|loại|nền_tảng|câu_hỏi|đáp_án_đúng_trước ×… 4 phương án|giải_thích
  loại: s = chọn 1 (phương án 1 đúng); m2/m3 = chọn nhiều (2 hoặc 3 phương án đầu đúng). Script xáo trộn phương án."""
import json, random, re, subprocess, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC, OUT, QUIZ = ROOT / "exam_src", ROOT / "exams", ROOT / "quizzes"
LETTERS = "ABCD"
TOPICS = {"java", "spring", "design-pattern", "solid-clean", "system-design", "security", "kafka", "redis", "database", "elasticsearch", "aws", "devops", "ai"}
LEVELS = {"basic", "intermediate", "advanced", "expert"}

def load_quizzes():
    out = []
    for f in sorted(QUIZ.glob("*.yml")):
        data = json.loads(subprocess.check_output(["ruby", "-ryaml", "-rjson", "-e", "puts JSON.dump(YAML.load_file(ARGV[0]))", str(f)]))
        for q in data["quizzes"]:
            out.append({"id": q["id"], "topic": data["topic"], "level": q["level"], "type": q["type"], "question": q["question"].strip(),
                        "options": q["options"], "answer": q["answer"], "explanation": q["explanation"].strip()})
    return out

def tokens(s):
    return set(re.findall(r"[\wÀ-ỹ`.]+", s.lower()))

def jaccard(a, b):
    return len(a & b) / len(a | b) if a and b else 0.0

def parse_src(n):
    qs = []
    for i, line in enumerate((SRC / f"ex{n:02d}.txt").read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        p = line.split("|")
        assert len(p) == 10, f"ex{n:02d}:{i} cần 10 trường, có {len(p)}"
        topic, level, kind, mk, q, o1, o2, o3, o4, expl = p
        assert topic in TOPICS and level in LEVELS, f"ex{n:02d}:{i} chủ đề/cấp độ lạ"
        assert kind in ("s", "m2", "m3"), f"ex{n:02d}:{i} loại lạ"
        opts = [o1, o2, o3, o4]
        assert len(set(opts)) == 4, f"ex{n:02d}:{i} phương án trùng"
        correct = 1 if kind == "s" else int(kind[1])
        qs.append({"topic": topic, "level": level, "kind": "single" if kind == "s" else "multiple", "must_know": mk == "1",
                   "question": q, "options": opts, "n_correct": correct, "explanation": expl, "source": None})
    return qs

def shuffled(q, rnd):
    idx = list(range(4)); rnd.shuffle(idx)
    options = [q["options"][i] for i in idx]
    answer = sorted(LETTERS[pos] for pos, i in enumerate(idx) if i < q["n_correct"])
    return options, answer

def main():
    quizzes = load_quizzes()
    quiz_tokens = [(z, tokens(z["question"])) for z in quizzes]
    # Chỉ dùng lại câu của ngân hàng ban đầu (số 01–50): thêm câu trắc nghiệm mới không được làm đổi đề 01–10 đã phát hành.
    basics = [z for z in quizzes if z["level"] == "basic" and z["type"] == "single" and int(z["id"].rsplit("-", 1)[1]) <= 50]
    by_topic = {}
    for z in basics:
        by_topic.setdefault(z["topic"], []).append(z)
    topics = sorted(by_topic)
    rnd = random.Random(2026)
    for t in topics:
        rnd.shuffle(by_topic[t])
    used_reuse, report, OUT_FILES = set(), [], []
    OUT.mkdir(exist_ok=True)
    all_new_tokens = []
    qtok = {}
    nums = sorted(int(f.stem[2:]) for f in SRC.glob("ex*.txt"))
    assert nums == list(range(1, len(nums) + 1)), f"thiếu file nguồn: {nums}"
    for n in nums:
        qs = parse_src(n)
        if n > 10:
            assert len(qs) == 50 and sum(q["kind"] == "multiple" for q in qs) == 5 and sum(q["must_know"] for q in qs) == 5, \
                f"ex{n:02d} sai cơ cấu: {len(qs)} câu, {sum(q['kind'] == 'multiple' for q in qs)} chọn nhiều, {sum(q['must_know'] for q in qs)} nền tảng"
            assert all(q["level"] == "basic" and q["kind"] == "single" for q in qs if q["must_know"]), f"ex{n:02d}: câu nền tảng phải basic, chọn 1"
            assert len({q["topic"] for q in qs}) >= 10, f"ex{n:02d}: cần trộn ≥ 10 chủ đề"
        else:
          assert len(qs) == 47 and sum(q["kind"] == "multiple" for q in qs) == 5 and sum(q["must_know"] for q in qs) == 2, f"ex{n:02d} sai cơ cấu"
        # 3 câu nền tảng lấy từ ngân hàng cơ bản (mỗi đề 3 chủ đề khác nhau, không lặp giữa các đề)
        picked = []
        for t in ([] if n > 10 else topics[(n * 3) % len(topics):] + topics[:(n * 3) % len(topics)]):
            cand = next((z for z in by_topic[t] if z["id"] not in used_reuse), None)
            if cand:
                picked.append(cand); used_reuse.add(cand["id"])
            if len(picked) == 3:
                break
        r = random.Random(n)
        items = list(qs)
        for z in picked:
            items.append({"topic": z["topic"], "level": "basic", "kind": "single", "must_know": True, "question": z["question"],
                          "options": z["options"], "answer": z["answer"], "explanation": z["explanation"], "source": z["id"], "reused": True})
        r.shuffle(items)
        lines = [f"id: exam-{n:02d}", f'title: {json.dumps(f"Đề thi tổng hợp số {n}", ensure_ascii=False)}',
                 f'description: {json.dumps("50 câu trắc nghiệm trộn nhiều chủ đề, gồm 5 câu chọn nhiều đáp án và 5 câu kiến thức nền tảng bắt buộc.", ensure_ascii=False)}',
                 "questions:"]
        stat = {"multiple": 0, "must": 0, "reused": 0}
        for seq, q in enumerate(items, 1):
            if q.get("reused"):
                options, answer = q["options"], q["answer"]
                stat["reused"] += 1
            else:
                options, answer = shuffled(q, r)
            stat["multiple"] += q["kind"] == "multiple"; stat["must"] += q["must_know"]
            lines += [f"  - id: ex{n:02d}-{seq:02d}", f"    topic: {q['topic']}", f"    level: {q['level']}",
                      f"    type: {q['kind']}", f"    must_know: {'true' if q['must_know'] else 'false'}"]
            if q["source"]:
                lines.append(f"    source_quiz: {q['source']}")
            lines += [f"    question: {json.dumps(q['question'], ensure_ascii=False)}", "    options:"]
            lines += [f"      - {json.dumps(o, ensure_ascii=False)}" for o in options]
            lines += [f"    answer: [{', '.join(answer)}]", f"    explanation: {json.dumps(q['explanation'], ensure_ascii=False)}"]
            if not q.get("reused"):
                qtok[f"ex{n:02d}-{seq:02d}"] = tokens(q["question"])
                all_new_tokens.append((f"ex{n:02d}-{seq:02d}", tokens(q["question"] + " " + " ".join(options))))
        assert stat["multiple"] == 5 and stat["must"] == 5 and len(items) == 50, (n, stat)
        (OUT / f"exam-{n:02d}.yml").write_text("\n".join(lines) + "\n", encoding="utf-8")
        report.append((n, stat))

    # kiểm tra trùng: câu mới giống câu ở menu Trắc nghiệm, và trùng nhau giữa các đề
    near = []
    for qid, tk in all_new_tokens:
        best = max(((jaccard(qtok[qid], zt), z["id"]) for z, zt in quiz_tokens), default=(0, None))
        if best[0] >= 0.6:
            near.append((qid, best[1], round(best[0], 2)))
    dup_new = []
    for i in range(len(all_new_tokens)):
        for j in range(i + 1, len(all_new_tokens)):
            a, b = all_new_tokens[i][0], all_new_tokens[j][0]
            s = max(jaccard(all_new_tokens[i][1], all_new_tokens[j][1]), jaccard(qtok[a], qtok[b]) - 0.05)
            if s >= 0.8:
                dup_new.append((all_new_tokens[i][0], all_new_tokens[j][0], round(s, 2)))
    total = 50 * len(nums)
    dup = len(used_reuse) + len(near)
    print(f"Câu trùng với menu Trắc nghiệm: dùng lại {len(used_reuse)} + gần giống {len(near)} = {dup}/{total} = {100*dup/total:.1f}% (cho phép ≤ 10%)")
    for x in near: print("  gần giống:", x)
    for x in dup_new: print("  trùng giữa các đề:", x)
    for n, st in report: print(f"  exam-{n:02d}: {st}")
    if dup > total * 0.10 or dup_new:
        sys.exit("FAIL: vượt ngưỡng trùng")

if __name__ == "__main__":
    main()
