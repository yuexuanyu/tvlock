#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""学习模块离线内容的体检（不联网）：校验 learn_content.json 的字段与引用完整性。"""
import json
import os
import sys
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import gen_learn_content as gen  # noqa: E402


class LearnContentTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.bank = gen._load(gen.BANK)
        cls.bank_ids = {q.get("id") for q in cls.bank}
        cls.doc = gen.build()
        cls.points = cls.doc["points"]

    def test_points_exist(self):
        self.assertGreater(len(self.points), 100)
        self.assertEqual(self.doc["version"], 1)

    def test_every_point_has_teach_example_practice(self):
        for p in self.points:
            self.assertTrue(p["knowledge_point"], p.get("id"))
            self.assertTrue(p["teach"].strip(), "empty teach: %s" % p["id"])
            ex = p["example"]
            self.assertTrue(ex["stem"].strip())
            self.assertGreaterEqual(len(ex["options"]), 2)
            self.assertIn(ex["answer"], range(len(ex["options"])))
            self.assertTrue(p["practice"], "no practice: %s" % p["id"])

    def test_practice_ids_unique_valid_not_example(self):
        for p in self.points:
            ids = p["practice"]
            self.assertEqual(len(ids), len(set(ids)), "dup practice in %s" % p["id"])
            for pid in ids:
                self.assertIn(pid, self.bank_ids, "unknown practice id %s" % pid)
                self.assertNotEqual(pid, p["example"]["id"], "example leaked into practice: %s" % p["id"])
            self.assertLessEqual(len(ids), 4)

    def test_example_matches_bank_and_anim_shape(self):
        with_anim = 0
        for p in self.points:
            ex = p["example"]
            self.assertIn(ex["id"], self.bank_ids)
            a = ex.get("anim")
            if a:
                with_anim += 1
                self.assertIn("steps", a)
                self.assertIn("ops", a)
                self.assertGreaterEqual(len(a["ops"]), 1)
        # 本机题库只有数学能生成分步动画，应覆盖若干知识点而不是 0。
        self.assertGreater(with_anim, 0)
        self.assertEqual(with_anim, self.doc["stats"]["with_anim"])

    def test_deterministic(self):
        self.assertEqual(json.dumps(gen.build(), ensure_ascii=False, sort_keys=True),
                         json.dumps(self.doc, ensure_ascii=False, sort_keys=True))

    def test_asset_file_matches_generator(self):
        with open(gen.OUT, "r", encoding="utf-8") as fh:
            on_disk = json.load(fh)
        self.assertEqual(on_disk["stats"], self.doc["stats"])
        self.assertEqual(len(on_disk["points"]), len(self.points))
        self.assertEqual(on_disk["points"][0]["id"], self.points[0]["id"])


if __name__ == "__main__":
    unittest.main(verbosity=2)