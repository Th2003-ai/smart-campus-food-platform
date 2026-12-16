"""生成性能测试补充图表、更新报告并生成可视化看板。"""
import base64
import csv
import os
from collections import OrderedDict

from docx import Document
from docx.shared import Inches
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(ROOT, "results")
DOCX = os.path.join(ROOT, "性能测试报告.docx")
HTML = os.path.join(ROOT, "性能测试可视化看板.html")


def font(size):
    for p in [r"C:\Windows\Fonts\msyh.ttc", r"C:\Windows\Fonts\simhei.ttf", r"C:\Windows\Fonts\simsun.ttc"]:
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()


def draw_chart(path, title, x, values, ylabel):
    W, H = 900, 420
    img = Image.new("RGB", (W, H), "white")
    d = ImageDraw.Draw(img)
    f_title, f_axis = font(24), font(16)
    d.text((W // 2, 14), title, fill="#222", font=f_title, anchor="ma")
    left, right, top, bottom = 80, 40, 70, 60
    pw, ph = W - left - right, H - top - bottom
    d.rectangle([left, top, W - right, H - bottom], outline="#bbb")
    ymax = max(values) * 1.25 if values else 1
    for i in range(5):
        y = top + ph * i / 4
        d.line([left, y, W - right, y], fill="#eee")
        d.text((left - 8, y), f"{ymax * (1 - i / 4):.0f}", fill="#666", font=f_axis, anchor="rm")
    d.text((14, top + ph // 2), ylabel, fill="#444", font=f_axis, anchor="lm")
    xs = [left + pw * i / max(1, len(x) - 1) for i in range(len(x))]
    for i, v in enumerate(x):
        d.text((xs[i], H - bottom + 10), str(v), fill="#444", font=f_axis, anchor="ma")
    pts = [(xs[i], H - bottom - ph * values[i] / ymax) for i in range(len(values))]
    d.line(pts, fill="#2f6bff", width=3)
    for i, (px, py) in enumerate(pts):
        d.ellipse([px - 5, py - 5, px + 5, py + 5], fill="#2f6bff")
        d.text((px, py - 16), f"{values[i]:.1f}", fill="#2f6bff", font=f_axis, anchor="ma")
    d.text((left, H - 28), "并发线程数", fill="#444", font=f_axis)
    img.save(path)


def read_summary():
    with open(os.path.join(RES, "summary.csv"), newline="", encoding="utf-8-sig") as f:
        return list(csv.DictReader(f))


def add_table(doc, headers, data):
    t = doc.add_table(rows=1, cols=len(headers))
    t.style = "Table Grid"
    for i, h in enumerate(headers):
        t.rows[0].cells[i].text = str(h)
    for row in data:
        cells = t.add_row().cells
        for i, v in enumerate(row):
            cells[i].text = str(v)


def main():
    rows = read_summary()
    write = [r for r in rows if r["run"].startswith("write-") and r["label"] == "cart-add"]
    write.sort(key=lambda r: int(r["threads"]))
    order = [r for r in rows if r["run"] == "order-10" and r["label"] in ("cart-add", "order-create")]
    order.sort(key=lambda r: r["label"])
    grab = [r for r in rows if r["run"] == "grab-20" and r["label"] == "rider-grab"]

    wtps = os.path.join(ROOT, "write-tps.png")
    wp95 = os.path.join(ROOT, "write-p95.png")
    xs = [r["threads"] for r in write]
    draw_chart(wtps, "写接口并发加购 TPS（200ms 思考时间）", xs, [float(r["tps"]) for r in write], "TPS")
    draw_chart(wp95, "写接口并发加购 P95 响应时间", xs, [float(r["p95_ms"]) for r in write], "P95 (ms)")

    # ---- 追加到 Word 报告（只追加一次）----
    doc = Document(DOCX)
    existing_text = "\n".join(p.text for p in doc.paragraphs)
    if "九、补充测试" not in existing_text:
        doc.add_heading("九、补充测试：写接口与多用户并发下单", level=1)
        doc.add_paragraph(
            "补充日期：2026-12-16。补充写接口（并发加购）和多用户下单测试；"
            "写接口测试采用 200ms 思考时间，避免压测端本机临时端口耗尽；"
            "下单测试使用 10 个测试学生账号，自取 + 模拟支付，每用户限流 10 单/分钟，"
            "使用 1200ms 思考时间，因此吞吐受业务限流和思考时间约束。")
        add_table(doc, ["并发", "样本数", "TPS", "平均(ms)", "P95(ms)", "错误率", "测试接口"],
                  [[r["threads"], r["samples"], r["tps"], r["avg_ms"], r["p95_ms"],
                    f"{r['error_rate']}%", "POST /api/cart"] for r in write])
        doc.add_picture(wtps, width=Inches(5.8))
        doc.add_picture(wp95, width=Inches(5.8))
        add_table(doc, ["场景", "样本数", "TPS", "平均(ms)", "P95(ms)", "错误率", "接口"],
                  [[r["label"], r["samples"], r["tps"], r["avg_ms"], r["p95_ms"],
                    f"{r['error_rate']}%", "POST /api/cart" if r["label"] == "cart-add" else "POST /api/orders"]
                   for r in order])
        doc.add_paragraph(
            "结论：10 个测试账号、10 并发、8 秒内完成 26 笔自取下单，0 错误，"
            "下单平均 43.5ms、P95 100ms；加购写接口在 50 并发、200ms 思考时间下 225 TPS、0 错误。"
            "下单吞吐 5.0 单/秒主要受每用户 10 单/分钟的业务限流与 1.2 秒思考时间约束，"
            "不等同于服务端写能力上限。另：早期未加思考时间的 50~500 并发加购测试出现 JMeter 客户端 "
            "BindException（本机临时端口耗尽），未作为服务端容量结论；正式结果以带思考时间的版本为准。")
        doc.save(DOCX)
        print("docx section appended")

    # ---- 抢单测试章节（只追加一次）----
    doc = Document(DOCX)
    existing_text = "\n".join(p.text for p in doc.paragraphs)
    if "十、抢单测试" not in existing_text and grab:
        doc.add_heading("十、抢单测试（20 骑手并发抢 20 单）", level=1)
        doc.add_paragraph(
            "测试日期：2026-12-16。创建 20 个测试骑手账号和 20 个待取餐配送订单，"
            "每个骑手独立抢一单，测量抢单接口在并发下的延迟与成功率；"
            "另做 20 骑手抢同一单的竞争测试，验证 Redis 分布式锁 + 数据库条件更新的互斥正确性。")
        add_table(doc, ["并发", "样本数", "TPS", "平均(ms)", "P95(ms)", "错误率", "测试接口"],
                  [[r["threads"], r["samples"], r["tps"], r["avg_ms"], r["p95_ms"],
                    f"{r['error_rate']}%", "POST /api/rider/grab/{orderId}"] for r in grab])
        doc.add_paragraph(
            "结果：20 个骑手并发抢 20 个不同订单全部成功，平均 67.6ms、P95 187ms，0 错误；"
            "20 个骑手并发抢同一订单时，1 个成功、19 个返回业务错误码 40002（已被其他骑手抢走），"
            "没有出现重复绑定骑手，说明抢单互斥逻辑正确。")
        doc.save(DOCX)
        print("docx grab section appended")

    # ---- HTML 看板 ----
    def b64(path):
        with open(path, "rb") as f:
            return base64.b64encode(f.read()).decode()

    read_all = [r for r in rows if r["run"].startswith("read-") and r["label"] == "ALL"]
    read_all.sort(key=lambda r: int(r["threads"]))

    def table(headers, data):
        th = "".join(f"<th>{h}</th>" for h in headers)
        trs = "".join("<tr>" + "".join(f"<td>{c}</td>" for c in row) + "</tr>" for row in data)
        return f"<table><thead><tr>{th}</tr></thead><tbody>{trs}</tbody></table>"

    html = f"""<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<title>校园外卖平台性能测试看板</title>
<style>
body{{font-family:'Microsoft YaHei',sans-serif;margin:24px;background:#f5f7fb;color:#222}}
h1{{font-size:24px}} h2{{font-size:18px;margin-top:28px}}
.card{{background:white;border-radius:12px;padding:16px 20px;margin:14px 0;box-shadow:0 2px 8px #0001}}
table{{border-collapse:collapse;width:100%;font-size:13px}}
th,td{{border:1px solid #e3e6ec;padding:7px 9px;text-align:center}}
th{{background:#eef3ff}} img{{max-width:100%;border:1px solid #eee;border-radius:8px;margin-top:8px}}
.note{{color:#666;font-size:13px;line-height:1.8}}
</style></head><body>
<h1>校园外卖平台性能测试看板</h1>
<div class="card note">测试日期：2026-12-15 / 2026-12-16；JMeter 5.6.3；后端 8081（CDC/Kafka 关闭）；MySQL 8 + Redis 5 + ES 8.11。
报告文件：<a href="性能测试报告.docx">性能测试报告.docx</a>。阅读结果：直接本页，或打开报告、summary.csv，或在 JMeter GUI 用监听器查看 JTL。</div>
<div class="card"><h2>一、只读接口梯度（店铺列表 + 菜品搜索）</h2>
{table(["并发","样本","TPS","平均(ms)","P95(ms)","错误率","CPU%","内存(MB)"],
 [[r["threads"],r["samples"],r["tps"],r["avg_ms"],r["p95_ms"],r["error_rate"]+"%",r["cpu_pct"]+"%",r["ws_mb"]] for r in read_all])}
<img src="data:image/png;base64,{b64(os.path.join(ROOT,'tps.png'))}">
<img src="data:image/png;base64,{b64(os.path.join(ROOT,'p95.png'))}">
</div>
<div class="card"><h2>二、写接口：并发加购（POST /api/cart，200ms 思考时间）</h2>
{table(["并发","样本","TPS","平均(ms)","P95(ms)","错误率"],
 [[r["threads"],r["samples"],r["tps"],r["avg_ms"],r["p95_ms"],r["error_rate"]+"%"] for r in write])}
<img src="data:image/png;base64,{b64(wtps)}">
<img src="data:image/png;base64,{b64(wp95)}">
</div>
<div class="card"><h2>三、多用户并发下单（10 账号 / 10 并发 / 8 秒 / 1.2s 思考时间）</h2>
{table(["接口","样本","TPS","平均(ms)","P95(ms)","错误率"],
 [[r["label"],r["samples"],r["tps"],r["avg_ms"],r["p95_ms"],r["error_rate"]+"%"] for r in order])}
<div class="note">共 26 笔下单全部成功，0 错误；下单平均 43.5ms、P95 100ms。吞吐受每用户 10 单/分钟业务限流和思考时间约束。</div>
</div>
<div class="card"><h2>四、抢单（20 骑手并发抢 20 个不同订单）</h2>
{table(["并发","样本","TPS","平均(ms)","P95(ms)","错误率"],
 [[r["threads"],r["samples"],r["tps"],r["avg_ms"],r["p95_ms"],r["error_rate"]+"%"] for r in grab])}
<div class="note">另测 20 骑手同抢 1 单：1 成功、19 返回业务错误码 40002（订单已被抢走），无重复绑定，抢单互斥正确。</div>
</div>
<div class="card"><h2>五、如何查看</h2>
<div class="note">
1) 直接打开本 HTML 看板；2) 打开 <b>性能测试报告.docx</b> 看表格与图；<br>
3) Excel 打开 <a href="results/summary.csv">results/summary.csv</a>；<br>
4) 原始数据在 <code>results/*.jtl</code>，可在 JMeter GUI 中打开 JMX → 添加「聚合报告 / 响应时间图 / 查看结果树」→ 浏览 JTL 文件查看；注意 GUI 仅用于查看，正式压测用 <code>-n</code> 非 GUI 模式；<br>
5) 命令行重跑示例：<code>jmeter -n -t perf/read-plan.jmx -l perf/results/read-100.jtl -Jthreads=100 -Jduration=15 -Jport=8081</code>。
</div></div>
</body></html>"""
    with open(HTML, "w", encoding="utf-8") as f:
        f.write(html)
    print("saved", HTML)


if __name__ == "__main__":
    main()
