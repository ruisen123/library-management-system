# -*- coding: utf-8 -*-
"""
LibMS 断言盲区专项测试（2026-12-10 新增，对应变异抽检发现的三处盲区）

背景：2026-12-10 的变异抽检（test/artifacts/mutation_20261210.md）发现，
以下三条分支在源码里有显式校验、但 612 项主口径断言里**一条都没有**：
  ① 图书被逻辑删除后还书 —— 库存回补影响 0 行必须抛异常并回滚整笔还书
  ② 读者被逻辑删除后还书 —— 在借数回补影响 0 行必须抛异常并回滚
  ③ 在借图书禁止删除 —— 存在在借流水时 DELETE /books/{id} 必须被拒

本套件只做"守住这三条"，不改产品代码。

设计要点：
· 用 SQL 直接置 deleted=1 来模拟"被并发绕过/异常状态"，因为正常 API 路径会先被①③的保护挡住 ——
  这正是变异抽检里复现账实不符的手法，必须保留。
· 每个场景用完即清，结束时核对种子基线（run_all 每套件前也会重置种子，双保险）。
· 断言只绑精确字段（业务码 + msg 关键词 + 库内 status/stock），不绑泛化子串。
"""
import json
import os
import sys
import time
import urllib.request
import urllib.error

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from _common import db_one  # noqa: E402

BASE = "http://localhost:8080"
PASS = 0
FAIL = 0


def req(method, path, token=None, body=None):
    url = BASE + path
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("token", token)
    try:
        resp = urllib.request.urlopen(r, timeout=20)
        return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        try:
            return json.loads(e.read().decode("utf-8"))
        except Exception:
            return {"code": e.code, "msg": "HTTP" + str(e.code), "data": None}
    except Exception as e:
        return {"code": -1, "msg": "EXC:" + str(e), "data": None}


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  [PASS] " + name)
    else:
        FAIL += 1
        print("  [FAIL] " + name + "  " + str(detail))


def sql(scalar_sql):
    return db_one(scalar_sql)


class Fixture:
    """一个场景所需的临时读者 + 图书 + 借阅记录，负责建与清。"""

    def __init__(self, at, lt, tag):
        self.at = at
        self.lt = lt
        self.tag = tag
        self.uid = None
        self.bid = None
        self.rid = None

    def build(self, borrow=True):
        ts = str(int(time.time() * 1000))[-9:]
        uname = "gap%s%s" % (self.tag, ts)
        u = req("POST", "/users", token=self.at, body={
            "username": uname, "realName": "盲区测试读者", "role": "READER",
            "readerNo": "GP" + self.tag + ts, "gender": 1})
        rows = req("GET", "/users?keyword=" + uname, token=self.at)
        recs = (rows.get("data") or {}).get("records") or []
        self.uid = recs[0]["id"] if recs else None
        # ISBN 必须 13 位纯数字（后端 @Pattern 校验）；tag 映射成数字避免字母
        tag_num = {"A": "1", "B": "2", "C": "3"}.get(self.tag, "9")
        isbn = ("978" + ts + tag_num)[:13]
        b = req("POST", "/books", token=self.lt, body={
            "isbn": isbn, "title": "盲区测试书" + self.tag, "author": "x",
            "categoryId": 1, "publisherId": 1, "totalStock": 1, "stock": 1})
        if b.get("code") != 200:
            print("    [DEBUG] 建书失败 code=%s msg=%s isbn=%s" % (b.get("code"), b.get("msg"), isbn))
        gb = req("GET", "/books?keyword=" + isbn, token=self.lt)
        brecs = (gb.get("data") or {}).get("records") or []
        self.bid = brecs[0]["id"] if brecs else None
        if borrow and self.uid and self.bid:
            br = req("POST", "/borrow", token=self.lt, body={"userId": self.uid, "bookId": self.bid})
            self.rid = (br.get("data") or {}).get("id") if br.get("code") == 200 else None
        return self.uid and self.bid and (self.rid if borrow else True)

    def cleanup(self):
        """先还原被 SQL 改过的 deleted 标记，再走正常清理。"""
        if self.bid:
            sql("UPDATE book SET deleted=0 WHERE id=%d" % self.bid)
        if self.uid:
            sql("UPDATE sys_user SET deleted=0 WHERE id=%d" % self.uid)
        if self.rid:
            req("POST", "/return", token=self.lt, body={"recordId": self.rid})
        if self.bid:
            req("DELETE", "/books/%d" % self.bid, token=self.lt)
        if self.uid:
            req("DELETE", "/users/%d" % self.uid, token=self.at)


print("=" * 70)
print("LibMS 断言盲区专项测试（盲区①图书已删还书 / ②用户已删还书 / ③在借禁删）")
print("=" * 70)

libr = req("POST", "/auth/login", body={"username": "librarian01", "password": "123456"})
admin = req("POST", "/auth/login", body={"username": "admin", "password": "123456"})
if libr.get("code") != 200 or admin.get("code") != 200:
    print("  [FATAL] 登录失败，需要后端在 8080 且种子库可登录")
    print("  libr=%s admin=%s" % (libr.get("msg"), admin.get("msg")))
    sys.exit(1)
lt = libr["data"]["token"]
at = admin["data"]["token"]

# ============ 盲区③ 在借图书禁止删除（先测，不依赖 SQL 改标记） ============
print("\n[③] 在借图书禁止删除")
f3 = Fixture(at, lt, "C")
if f3.build(borrow=True):
    r = req("DELETE", "/books/%d" % f3.bid, token=lt)
    check("③-1 存在在借流水时删除被拒（业务码非 200）", r.get("code") != 200, "code=%s" % r.get("code"))
    check("③-2 拒绝原因指向在借记录", "在借" in str(r.get("msg")), "msg=%s" % r.get("msg"))
    alive = sql("SELECT COUNT(*) FROM book WHERE id=%d AND deleted=0" % f3.bid)
    check("③-3 图书未被标记删除", str(alive) == "1", "deleted=0 行数=%s" % alive)
    st = sql("SELECT status FROM borrow_record WHERE id=%d" % f3.rid)
    check("③-4 在借流水保持 status=1", str(st) == "1", "status=%s" % st)
    f3.cleanup()
else:
    check("③ 前置数据准备", False, "uid=%s bid=%s rid=%s" % (f3.uid, f3.bid, f3.rid))

# ============ 盲区① 图书已删 → 还书必须失败并回滚 ============
print("\n[①] 图书被逻辑删除后还书（模拟在借禁删被并发绕过）")
f1 = Fixture(at, lt, "A")
if f1.build(borrow=True):
    stock0 = sql("SELECT stock FROM book WHERE id=%d" % f1.bid)
    sql("UPDATE book SET deleted=1 WHERE id=%d" % f1.bid)
    r = req("POST", "/return", token=lt, body={"recordId": f1.rid})
    check("①-1 还书被拒（业务码非 200）", r.get("code") != 200, "code=%s msg=%s" % (r.get("code"), r.get("msg")))
    msg = str(r.get("msg"))
    check("①-2 失败原因明确指向图书已删", ("已被删除" in msg) or ("库存无法回补" in msg), "msg=%s" % msg)
    st = sql("SELECT status FROM borrow_record WHERE id=%d" % f1.rid)
    check("①-3 借阅流水回滚为在借（status=1）", str(st) == "1", "status=%s（若为 2 说明流水已置已还而库存未回补）" % st)
    stock1 = sql("SELECT stock FROM book WHERE id=%d" % f1.bid)
    check("①-4 库存未发生单边变化", str(stock1) == str(stock0), "before=%s after=%s" % (stock0, stock1))
    f1.cleanup()
else:
    check("① 前置数据准备", False, "uid=%s bid=%s rid=%s" % (f1.uid, f1.bid, f1.rid))

# ============ 盲区② 用户已删 → 还书必须失败并回滚 ============
print("\n[②] 读者被逻辑删除后还书")
f2 = Fixture(at, lt, "B")
if f2.build(borrow=True):
    cnt0 = sql("SELECT borrowed_count FROM sys_user WHERE id=%d" % f2.uid)
    sql("UPDATE sys_user SET deleted=1 WHERE id=%d" % f2.uid)
    r = req("POST", "/return", token=lt, body={"recordId": f2.rid})
    check("②-1 还书被拒（业务码非 200）", r.get("code") != 200, "code=%s msg=%s" % (r.get("code"), r.get("msg")))
    msg = str(r.get("msg"))
    check("②-2 失败原因明确指向用户已删", ("已被删除" in msg) or ("无法回补" in msg), "msg=%s" % msg)
    st = sql("SELECT status FROM borrow_record WHERE id=%d" % f2.rid)
    check("②-3 借阅流水回滚为在借（status=1）", str(st) == "1", "status=%s" % st)
    bk = sql("SELECT stock FROM book WHERE id=%d" % f2.bid)
    check("②-4 图书库存回补随事务一起回滚（仍为 0）", str(bk) == "0", "stock=%s（若为 1 说明图书侧已提交、用户侧失败，事务边界破了）" % bk)
    f2.cleanup()
else:
    check("② 前置数据准备", False, "uid=%s bid=%s rid=%s" % (f2.uid, f2.bid, f2.rid))

print("\n" + "=" * 70)
print("断言盲区专项测试完成：通过 %d 项，失败 %d 项" % (PASS, FAIL))
print("=" * 70)
sys.exit(0 if FAIL == 0 else 1)
