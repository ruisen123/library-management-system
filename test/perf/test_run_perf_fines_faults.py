# -*- coding: utf-8 -*-
"""run_perf.py --writes-fines 写子任务（run_fines_cycle）故障分支单测。

用 mock 替换 do_request_full，不联网、不需要后端或数据库，覆盖：
- M1 步骤六 PUT /books 失败后不得写入伪 PUT 记录（首次 GET 失败 / 重试前 GET 失败）；
- M2 步骤四定位罚金失败 / GET /fines 失败时仍补回库存并返回明确失败信息；
- 正常路径全成功；真实 PUT 两连败时两次真实 PUT 都计入统计。

运行：python test/perf/test_run_perf_fines_faults.py
（标准库 unittest；本文件是专项单测，不注册进 test/run_all.py，不改变 20 套件 612 项口径。）
"""
import importlib.util
import os
import sys
import time
import unittest

PERF_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, PERF_DIR)
_spec = importlib.util.spec_from_file_location("run_perf_under_test", os.path.join(PERF_DIR, "run_perf.py"))
rp = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(rp)

EP_BORROW = rp.FINES_EP_BORROW
EP_COMP = rp.FINES_EP_COMPENSATE
EP_PAY = rp.FINES_EP_PAY
EP_PUT = rp.FINES_EP_BOOK_UPDATE
EP_GET_FINES = rp.FINES_AUX_GET_FINES
EP_GET_BOOK = rp.FINES_AUX_GET_BOOK

BOOK = {
    "id": 1,
    "isbn": "9787000000001",
    "title": "性能测试图书00001",
    "author": "作者",
    "categoryId": 1,
    "publisherId": 1,
    "publishDate": "2020-01-01",
    "price": 10.0,
    "totalStock": 30,
    "stock": 30,
    "location": None,
    "cover": None,
    "description": None,
}


class FakeTokens:
    def token_for(self, name):
        return "tok-" + name


def ok(payload=None, ms=1.0):
    if payload is None:
        payload = {"code": 200, "data": None}
    return (True, ms, 200, None, None, 200, payload)


def fail(ms=1.0, hs=500, et="http_error", detail="HTTP 500"):
    return (False, ms, hs, et, detail, None, None)


def ep(stats, name):
    return stats.by_ep[name]


class FinesFaultBranchTest(unittest.TestCase):
    def run_case(self, handler):
        """在 mock 后端 handler(method, path, body) 下跑一轮 run_fines_cycle。"""
        orig = rp.do_request_full

        def fake(base_url, method, path, token=None, body=None, timeout=rp.REQUEST_TIMEOUT_S):
            return handler(method, path, body)

        rp.do_request_full = fake
        stats = rp.Stats(rp.endpoints_for(False, True))
        tokens = FakeTokens()
        try:
            res_ok, err = rp.run_fines_cycle(0, time.monotonic(), stats, tokens, "http://fake", [101], [1])
        finally:
            rp.do_request_full = orig
        return res_ok, err, stats

    def test_m1_first_get_failure_no_fake_put(self):
        st = {"fines": 0}

        def h(method, path, body):
            if method == "GET" and path.startswith("/fines"):
                st["fines"] += 1
                if st["fines"] == 1:
                    return ok({"code": 200, "data": {"records": []}})
                return ok({"code": 200, "data": {"records": [{"id": 21, "borrowId": 11}]}})
            if method == "POST" and path == "/borrow":
                return ok({"code": 200, "data": {"id": 11}})
            if method == "POST" and path == "/fines/compensate":
                return ok()
            if method == "PUT" and path == "/fines/21/pay":
                return ok()
            if method == "GET" and path == "/books/1":
                return fail()
            raise AssertionError("unexpected %s %s" % (method, path))

        res_ok, err, s = self.run_case(h)
        self.assertEqual(0, ep(s, EP_PUT)["total"], "首次 GET 失败时不得出现伪 PUT 记录")
        self.assertEqual(1, ep(s, EP_GET_BOOK)["errors"])
        self.assertIs(False, res_ok)
        self.assertIn("需人工补库存", err or "")

    def test_m1_retry_get_failure_only_real_put_recorded(self):
        st = {"fines": 0, "getbook": 0}

        def h(method, path, body):
            if method == "GET" and path.startswith("/fines"):
                st["fines"] += 1
                if st["fines"] == 1:
                    return ok({"code": 200, "data": {"records": []}})
                return ok({"code": 200, "data": {"records": [{"id": 21, "borrowId": 11}]}})
            if method == "POST" and path == "/borrow":
                return ok({"code": 200, "data": {"id": 11}})
            if method == "POST" and path == "/fines/compensate":
                return ok()
            if method == "PUT" and path == "/fines/21/pay":
                return ok()
            if method == "GET" and path == "/books/1":
                st["getbook"] += 1
                if st["getbook"] == 1:
                    return ok({"code": 200, "data": dict(BOOK)})
                return fail()
            if method == "PUT" and path == "/books/1":
                return fail()
            raise AssertionError("unexpected %s %s" % (method, path))

        res_ok, err, s = self.run_case(h)
        self.assertEqual(1, ep(s, EP_PUT)["total"], "只应计入首次真实失败的 PUT")
        self.assertEqual(1, ep(s, EP_GET_BOOK)["success"])
        self.assertEqual(1, ep(s, EP_GET_BOOK)["errors"])
        self.assertIs(False, res_ok)
        self.assertIn("需人工补库存", err or "")

    def test_m2_locate_failure_still_restores_stock(self):
        st = {"fines": 0, "put_bodies": []}

        def h(method, path, body):
            if method == "GET" and path.startswith("/fines"):
                st["fines"] += 1
                if st["fines"] == 1:
                    return ok({"code": 200, "data": {"records": []}})
                return ok({"code": 200, "data": {"records": [{"id": 21, "borrowId": 99}]}})
            if method == "POST" and path == "/borrow":
                return ok({"code": 200, "data": {"id": 11}})
            if method == "POST" and path == "/fines/compensate":
                return ok()
            if method == "GET" and path == "/books/1":
                return ok({"code": 200, "data": dict(BOOK)})
            if method == "PUT" and path == "/books/1":
                st["put_bodies"].append(dict(body or {}))
                return ok()
            raise AssertionError("unexpected %s %s" % (method, path))

        res_ok, err, s = self.run_case(h)
        self.assertEqual(1, len(st["put_bodies"]))
        self.assertEqual(31, st["put_bodies"][0].get("totalStock"))
        self.assertEqual(31, st["put_bodies"][0].get("stock"))
        self.assertEqual(1, ep(s, EP_PUT)["success"])
        self.assertEqual(0, ep(s, EP_PAY)["total"], "定位失败不得缴款")
        self.assertIs(False, res_ok)
        self.assertTrue("步骤四" in (err or "") or "定位罚金" in (err or ""), err)

    def test_m2_step4_get_failure_still_restores_stock(self):
        st = {"fines": 0}

        def h(method, path, body):
            if method == "GET" and path.startswith("/fines"):
                st["fines"] += 1
                if st["fines"] == 1:
                    return ok({"code": 200, "data": {"records": []}})
                return fail()
            if method == "POST" and path == "/borrow":
                return ok({"code": 200, "data": {"id": 11}})
            if method == "POST" and path == "/fines/compensate":
                return ok()
            if method == "GET" and path == "/books/1":
                return ok({"code": 200, "data": dict(BOOK)})
            if method == "PUT" and path == "/books/1":
                return ok()
            raise AssertionError("unexpected %s %s" % (method, path))

        res_ok, err, s = self.run_case(h)
        self.assertEqual(1, ep(s, EP_PUT)["success"])
        self.assertIs(False, res_ok)
        self.assertIn("步骤四 GET /fines 失败", err or "")

    def test_normal_path_all_success(self):
        st = {"fines": 0}

        def h(method, path, body):
            if method == "GET" and path.startswith("/fines"):
                st["fines"] += 1
                if st["fines"] == 1:
                    return ok({"code": 200, "data": {"records": []}})
                return ok({"code": 200, "data": {"records": [{"id": 21, "borrowId": 11}]}})
            if method == "POST" and path == "/borrow":
                return ok({"code": 200, "data": {"id": 11}})
            if method == "POST" and path == "/fines/compensate":
                return ok()
            if method == "PUT" and path == "/fines/21/pay":
                return ok()
            if method == "GET" and path == "/books/1":
                return ok({"code": 200, "data": dict(BOOK)})
            if method == "PUT" and path == "/books/1":
                return ok()
            raise AssertionError("unexpected %s %s" % (method, path))

        res_ok, err, s = self.run_case(h)
        self.assertIs(True, res_ok, err)
        self.assertEqual(1, ep(s, EP_PUT)["total"])
        self.assertEqual(1, ep(s, EP_PUT)["success"])
        self.assertEqual(0, s.errors)

    def test_real_put_two_failures_both_counted(self):
        st = {"fines": 0}

        def h(method, path, body):
            if method == "GET" and path.startswith("/fines"):
                st["fines"] += 1
                if st["fines"] == 1:
                    return ok({"code": 200, "data": {"records": []}})
                return ok({"code": 200, "data": {"records": [{"id": 21, "borrowId": 11}]}})
            if method == "POST" and path == "/borrow":
                return ok({"code": 200, "data": {"id": 11}})
            if method == "POST" and path == "/fines/compensate":
                return ok()
            if method == "PUT" and path == "/fines/21/pay":
                return ok()
            if method == "GET" and path == "/books/1":
                return ok({"code": 200, "data": dict(BOOK)})
            if method == "PUT" and path == "/books/1":
                return fail()
            raise AssertionError("unexpected %s %s" % (method, path))

        res_ok, err, s = self.run_case(h)
        self.assertEqual(2, ep(s, EP_PUT)["total"])
        self.assertEqual(2, ep(s, EP_PUT)["errors"])
        self.assertIs(False, res_ok)


if __name__ == "__main__":
    unittest.main(verbosity=2)
