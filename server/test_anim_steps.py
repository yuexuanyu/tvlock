"""anim_for 分步动画的单测：契约（step 累积、step0 不泄答案、SVG 合法）。"""
import json, os, sys, unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from modules import diagram_svg as d


STEM_CASES = [
    ("排队", "小明前面有3个人，这一队一共10个人，小明排第几？", "4"),
    ("面积", "一个长方形长8米宽5米，面积是多少？", "40"),
    ("周长", "一个长方形长7米宽4米，周长是多少？", "22"),
    ("比少", "甲折了12只纸鹤，乙比甲少折5只，乙折了多少只？", "7"),
    ("比多", "甲有13颗糖，甲比乙多5颗，乙有多少颗？", "8"),
    ("平均-盘", "把24个桃子平均放进4个盘子，每盘几个？", "6"),
    ("平均-份", "把30个苹果平均分成5份，每份几个？", "6"),
]


class AnimForTest(unittest.TestCase):
    def test_shape_and_monotonic(self):
        for label, stem, _ans in STEM_CASES:
            with self.subTest(label=label):
                a = d.anim_for({"stem": stem})
                self.assertIsNotNone(a)
                self.assertGreaterEqual(len(a["steps"]), 3)
                self.assertEqual(a["w"], 320)
                self.assertEqual(a["h"], 180)
                steps = [o["step"] for o in a["ops"]]
                self.assertTrue(all(0 <= s < len(a["steps"]) for s in steps), steps)
                # 每一步都应至少有一条新 ops（step i 显示 step<=i）
                seen = set()
                for i in range(len(a["steps"])):
                    cur = {o["k"] for o in a["ops"] if o["step"] <= i}
                    self.assertTrue(cur >= seen)
                    seen = cur
                    self.assertTrue(cur, "step %d 无内容" % i)

    def test_step0_never_reveals_answer(self):
        """step 0 只画题目静态图，答案数量结论不能出现在 step0 的文本或口述里。"""
        for label, stem, answer_str in STEM_CASES:
            with self.subTest(label=label):
                a = d.anim_for({"stem": stem})
                self.assertIsNotNone(a)
                for op in a["ops"]:
                    if op["k"] == "text" and op["step"] == 0:
                        self.assertNotIn(answer_str, op["text"], "step0 泄露答案: %s" % stem)
                self.assertNotIn(answer_str, a["steps"][0]["say"])
                later = " ".join(s["say"] for s in a["steps"][1:])
                self.assertIn(answer_str, later, "答案口述应在后续步")

    def test_answer_formula_appears_at_last_step(self):
        for label, stem, formula in STEM_CASES:
            with self.subTest(label=label):
                a = d.anim_for({"stem": stem})
                self.assertIsNotNone(a)
                last = [o["text"] for o in a["ops"] if o["k"] == "text" and o["step"] == len(a["steps"]) - 1]
                self.assertTrue(any(formula in t for t in last), "末步应出现算式：%s %s" % (label, last))

    def test_out_of_scope_returns_none(self):
        for stem in ["小明有5个苹果，吃了2个，还剩几个？", "1+1等于几？",
                     "甲折了12只纸鹤，乙比甲少折20只，乙折了多少只？", "把100个桃子平均放进4个盘子，每盘几个？",
                     "一个长方形长8米宽5米，面积比周长大多少？", "从左到右数第3个是小红，第7个是小刚，中间有几人？",
                     "把36个桃子平均放进4个盘子，每盘几个？"]:  # per=9>8 不配动画
            self.assertIsNone(d.anim_for({"stem": stem}), stem)

    def test_anim_svg_renders_legal_xml(self):
        for label, stem, _ans in STEM_CASES:
            with self.subTest(label=label):
                a = d.anim_for({"stem": stem})
                for i in range(len(a["steps"])):
                    svg = d.anim_svg(a, i)
                    self.assertTrue(svg.startswith("<svg "), label)
                    self.assertTrue(svg.rstrip().endswith("</svg>"), label)
                    n_text = sum(1 for o in a["ops"] if o["k"] == "text" and o["step"] <= i)
                    self.assertEqual(svg.count("<text"), n_text, label)
                    self.assertNotIn("None", svg)
                    self.assertNotIn("nan", svg)

    def test_seed_bank_has_some_animable(self):
        """题库持久化数据里应存在可配动画的题，且动画不依赖运行时内存。"""
        with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "questions_seed.json")) as fh:
            rows = json.load(fh)
        n = sum(1 for row in rows if d.anim_for(row))
        self.assertGreater(n, 0, "题库中应至少有一个可配动画的题")


if __name__ == "__main__":
    unittest.main(verbosity=2)
