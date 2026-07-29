#!/usr/bin/env python3
"""
练琴页调试用 Mock 服务器(纯 Python,零依赖)。

背景:仓库的 store/ 被 gitignore(无本地曲谱数据),且本机未安装 node 无法跑 server/index.mjs。
本脚本用 Python 内置 http.server 实现 TV 端只读所需的两个接口:
  GET /api/pieces        → [meta, ...]
  GET /api/pieces/:id    → { meta, measures }

生成的测试曲谱刻意覆盖练琴页的几何边界场景:
  - 高低音都超出五线(需上下加线 → 验证数字带低音避让、行高防重叠)
  - 含黑键(F#/Bb → 验证黑键标注、cfixed 指法映射、方块黑键宽度)
  - 含和弦(chordId → 验证和弦高亮扩展)
  - 含十六分音符(触发 shortBonus → 验证密度装箱)
  - 多小节(验证多 system 换行、提词器滚动、AB 网格)
"""
import json
import http.server
import socketserver

PORT = 4173

# ── 调号:C 大调(无升降号) ──
KEY_C = {"name": "C", "tonic": 0, "sharps": [], "flats": []}
TIME_44 = {"num": 4, "den": 4}


def n(midi, dur="quarter", dotted=False, acc=None, chord=None):
    """构造一个音符 wire DTO(字段名与 Web serialize.ts 一致)。"""
    d = {"midi": midi, "duration": dur, "dotted": dotted, "accidental": acc}
    if chord:
        d["chordId"] = chord
    return d


# ── 12 小节测试曲:覆盖加线/黑键/和弦/十六分/休止 ──
MEASURES = [
    # m1: 基础四分音符(C4-F4 区,全在五线内)
    {"treble": [n(60), n(62), n(64), n(65)],
     "bass": [n(48), n(50), n(52), n(53)]},
    # m2: 高音加线(A5=81 需上加线) + 八分音符
    {"treble": [n(67, "eighth"), n(69, "eighth"), n(81, "half"), n(79, "quarter")],
     "bass": [n(55), n(53), n(52), n(48)]},
    # m3: 低音加线(F2=41 需下加线,验证数字带低音避让)
    {"treble": [n(72), n(71), n(69), n(67)],
     "bass": [n(41, "half"), n(43, "half")]},
    # m4: 黑键(F#4=66 / Bb4=70,验证黑键标注 + cfixed 映射 + 方块黑键宽)
    {"treble": [n(66, "quarter", acc="sharp"), n(70, "quarter", acc="flat"), n(72), n(74)],
     "bass": [n(54, "half", acc="sharp"), n(50, "half")]},
    # m5: 十六分音符(触发 shortBonus,该小节应被分到更宽空间)
    {"treble": [n(60, "sixteenth"), n(62, "sixteenth"), n(64, "sixteenth"), n(65, "sixteenth"),
                n(67, "sixteenth"), n(69, "sixteenth"), n(71, "sixteenth"), n(72, "sixteenth"),
                n(74, "half")],
     "bass": [n(48, "whole")]},
    # m6: 和弦(chordId 相同 → 验证键盘/谱面高亮同组扩展)
    {"treble": [n(60, "half", chord="c1"), n(64, "half", chord="c1"), n(67, "half", chord="c1"),
                n(72, "half")],
     "bass": [n(36, "half"), n(43, "half")]},
    # m7: 休止符(midi=null → 验证无方块、无高亮)
    {"treble": [n(None, "quarter"), n(76), n(74), n(72)],
     "bass": [n(None, "half"), n(48, "half")]},
    # m8: 附点 + 极高音(C6=84,大幅上加线)
    {"treble": [n(84, "half", dotted=True), n(83, "quarter")],
     "bass": [n(45), n(47), n(48), n(50)]},
    # m9: 极低音(C2=36,大幅下加线)
    {"treble": [n(64), n(65), n(67), n(69)],
     "bass": [n(36, "half"), n(38, "half")]},
    # m10: 全音符(长方块,验证方块高度/淡出)
    {"treble": [n(72, "whole")], "bass": [n(48, "whole")]},
    # m11: 密集八分(验证连梁 + 防重叠)
    {"treble": [n(72, "eighth"), n(74, "eighth"), n(76, "eighth"), n(77, "eighth"),
                n(79, "eighth"), n(77, "eighth"), n(76, "eighth"), n(74, "eighth")],
     "bass": [n(48, "quarter"), n(52, "quarter"), n(55, "quarter"), n(52, "quarter")]},
    # m12: 终止小节(验证末行终止线不被裁切)
    {"treble": [n(72, "whole")], "bass": [n(36, "whole")]},
]

META = {
    "id": "p-test-practice",
    "title": "练琴页校验曲",
    "key": KEY_C,
    "time": TIME_44,
    "totalMeasures": len(MEASURES),
    "viewMode": "grand",
    "updatedAt": 1785340000000,
}

# 第二首:短曲(3 小节),用于验证「纸面撑满 stage 高度」(P2-4)——
# 内容高度远小于舞台高度时,纸面/边框不应戛然而止。
MEASURES_SHORT = MEASURES[:3]
META_SHORT = dict(META, id="p-test-short", title="短曲(纸面撑满校验)",
                  totalMeasures=len(MEASURES_SHORT))

PIECES = {
    META["id"]: (META, MEASURES),
    META_SHORT["id"]: (META_SHORT, MEASURES_SHORT),
}


class Handler(http.server.BaseHTTPRequestHandler):
    def _json(self, obj, code=200):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/api/pieces":
            self._json([m for m, _ in PIECES.values()])
        elif path.startswith("/api/pieces/"):
            pid = path[len("/api/pieces/"):].rstrip("/")
            if pid in PIECES:
                meta, measures = PIECES[pid]
                self._json({"meta": meta, "measures": measures})
            else:
                self._json({"error": "not found"}, 404)
        elif path == "/api/lan-ip":
            self._json(["127.0.0.1"])
        else:
            self._json({"error": "unsupported"}, 404)

    def log_message(self, fmt, *args):
        print("[mock] " + fmt % args, flush=True)


if __name__ == "__main__":
    socketserver.TCPServer.allow_reuse_address = True
    with socketserver.TCPServer(("0.0.0.0", PORT), Handler) as httpd:
        print(f"[mock] serving on :{PORT}  pieces={list(PIECES)}", flush=True)
        httpd.serve_forever()
