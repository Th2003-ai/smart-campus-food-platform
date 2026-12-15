import csv
import os
from collections import OrderedDict

from docx import Document
from docx.shared import Inches, Pt
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(ROOT, "results")
OUT_DOCX = os.path.join(ROOT, "性能测试报告.docx")


def load_summary():
    rows = []
    with open(os.path.join(RES, "summary.csv"), newline="", encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            rows.append(r)
    return rows


def all_rows(rows, prefix):
    return [r for r in rows if r["label"] == "ALL" and r["run"].startswith(prefix)]


def detail_row(rows, run, label):
    for r in rows:
        if r["run"] == run and r["label"] == label:
            return r
    return None


def font(size):
    for p in [r"C:\Windows\Fonts\msyh.ttc", r"C:\Windows\Fonts\simhei.ttf", r"C:\Windows\Fonts\simsun.ttc"]:
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()


def draw_chart(path, title, x, series, ylabel, ymax=None):
    W, H = 900, 420
    img = Image.new("RGB", (W, H), "white")
    d = ImageDraw.Draw(img)
    f_title, f_axis = font(24), font(16)
    d.text((W // 2, 14), title, fill="#222", font=f_title, anchor="ma")
    left, right, top, bottom = 80, 40, 70, 60
    plot_w, plot_h = W - left - right, H - top - bottom
    d.rectangle([left, top, W - right, H - bottom], outline="#bbb", width=1)
    ymax = ymax or (max(max(s[1]) for s in series) * 1.2)
    ymax = max(ymax, 1)
    for i in range(5):
        y = top + plot_h * i / 4
        val = ymax * (1 - i / 4)
        d.line([left, y, W - right, y], fill="#eee")
        d.text((left - 8, y), f"{val:.0f}", fill="#666", font=f_axis, anchor="rm")
    d.text((14, top + plot_h // 2), ylabel, fill="#444", font=f_axis, anchor="lm")
    maxidx = max(1, len(x) - 1)
    xs = [left + plot_w * i / maxidx for i in range(len(x))]
    for i, v in enumerate(x):
        d.text((xs[i], H - bottom + 10), str(v), fill="#444", font=f_axis, anchor="ma")
    colors = ["#2f6bff", "#e6a23c", "#67c23a"]
    for si, (name, ys) in enumerate(series):
        pts = [(xs[i], H - bottom - plot_h * (ys[i] / ymax)) for i in range(len(ys))]
        if len(pts) > 1:
            d.line(pts, fill=colors[si % len(colors)], width=3)
        for (px, py), val in zip(pts, ys):
            d.ellipse([px - 5, py - 5, px + 5, py + 5], fill=colors[si % len(colors)])
            d.text((px, py - 14), f"{val:.0f}", fill=colors[si % len(colors)], font=f_axis, anchor="ma")
    d.text((left, H - 28), "并发用户数", fill="#444", font=f_axis)
    img.save(path)


def add_table(doc, headers, data, widths=None):
    table = doc.add_table(rows=1, cols=len(headers))
    table.style = "Table Grid"
    hdr = table.rows[0].cells
    for i, h in enumerate(headers):
        hdr[i].text = h
    for row in data:
        cells = table.add_row().cells
        for i, v in enumerate(row):
            cells[i].text = str(v)
    if widths:
        for row in table.rows:
            for i, w in enumerate(widths):
                row.cells[i].width = Inches(w)
    return table


def build_doc(rows):
    env, read, login = [], [], []
    for r in all_rows(rows, "read-"):
        read.append(r)
    for r in all_rows(rows, "login-"):
        login.append(r)
    read.sort(key=lambda r: int(r["threads"] or 0))
    x = [r["threads"] for r in read]
    tps = [float(r["tps"]) for r in read]
    p95 = [float(r["p95_ms"]) for r in read]
    err = [float(r["error_rate"]) for r in read]

    chart1 = os.path.join(ROOT, "tps.png")
    chart2 = os.path.join(ROOT, "p95.png")
    draw_chart(chart1, "只读接口 TPS 趋势（店铺列表 + 菜品搜索）", x, [("TPS", tps)], "TPS")
    draw_chart(chart2, "只读接口 P95 响应时间趋势", x, [("P95(ms)", p95)], "P95 (ms)")

    doc = Document()
    doc.add_heading("校园外卖平台性能测试报告", level=0)
    doc.add_paragraph("项目：campus-ai-delivery　测试类型：性能测试（基线 + 梯度）　测试日期：2026-12-15")

    doc.add_heading("一、测试目标", level=1)
    doc.add_paragraph(
        "验证只读接口（店铺列表、菜品搜索）在 50/100/200/500 并发下的吞吐与响应表现，"
        "定位性能拐点与瓶颈，给出可验证的容量结论。")

    doc.add_heading("二、测试环境与工具", level=1)
    add_table(doc, ["项目", "配置"], [
        ["机器", "Windows，24 逻辑核，15.8GB 内存"],
        ["后端", "Spring Boot 3.2.5，JDK 17，端口 8081"],
        ["数据库/缓存/搜索", "MySQL 8.0、Redis 5.0、Elasticsearch 8.11.1（开启）"],
        ["中间件", "CDC、Kafka 消费者关闭，避免压测期后台同步干扰"],
        ["压测工具", "Apache JMeter 5.6.3（CLI 非 GUI 模式）"],
        ["监控", "JMeter 汇总报告/JTL、PowerShell 采集 Java 进程 CPU/内存、Redis INFO"],
        ["压测脚本", "perf/read-plan.jmx（店铺列表 + 菜品搜索）、perf/login-plan.jmx"],
        ["参数", "梯度 1/50/100/200/500 线程，ramp-up 1s，持续 15s，无思考时间"],
    ], widths=[1.4, 5.2])

    doc.add_heading("三、基线结果（单用户）", level=1)
    base = [
        ["店铺列表 GET /api/shops", "733", "10.3", "14", "49.1", "0%"],
        ["菜品搜索 GET /api/dishes/search", "732", "9.5", "13", "49.2", "0%"],
        ["登录 POST /api/auth/login", "16", "499.8", "747", "2.0", "0%"],
    ]
    add_table(doc, ["接口", "样本数", "平均(ms)", "P95(ms)", "TPS", "错误率"], base,
              widths=[2.2, 0.8, 0.9, 0.8, 0.7, 0.7])
    doc.add_paragraph(
        "登录平均约 500ms，主要耗时在 BCrypt 密码校验；登录限流只对失败尝试计数，"
        "正常登录不会触发。下单单用户实测约 646ms（自取下单、模拟支付）。")

    doc.add_heading("四、梯度结果（只读接口合计）", level=1)
    grad = []
    for r in read:
        grad.append([r["threads"], r["samples"], r["tps"], r["avg_ms"], r["p90_ms"],
                     r["p95_ms"], f"{r['error_rate']}%", f"{r['cpu_pct']}%", r["ws_mb"]])
    add_table(doc, ["并发", "样本", "TPS", "平均(ms)", "P90(ms)", "P95(ms)", "错误率", "CPU", "内存(MB)"],
              grad, widths=[0.55, 0.7, 0.65, 0.75, 0.7, 0.7, 0.7, 0.65, 0.85])

    doc.add_picture(chart1, width=Inches(6.2))
    doc.add_picture(chart2, width=Inches(6.2))

    doc.add_heading("五、分接口结果", level=1)
    detail = []
    for r in read:
        for label in ("shop-list", "dish-search"):
            d = detail_row(rows, r["run"], label)
            if d:
                detail.append([r["threads"], label, d["samples"], d["tps"], d["avg_ms"],
                               d["p95_ms"], f"{d['error_rate']}%"])
    add_table(doc, ["并发", "接口", "样本", "TPS", "平均(ms)", "P95(ms)", "错误率"], detail,
              widths=[0.6, 1.4, 0.8, 0.8, 0.9, 0.8, 0.8])

    doc.add_heading("六、瓶颈分析", level=1)
    for p in [
        "1. 吞吐拐点：TPS 从 1 并发 98 → 50 并发 293 → 100 并发 380 → 200 并发 473，"
        "到 500 并发仅 484（增长 2.3%），而 P95 从 447ms 涨到 1085ms，说明 200 并发后进入饱和区。",
        "2. 500 并发出现 46 个 HttpHostConnectException（错误率 0.6%），全部集中在店铺列表接口；"
        "此时 CPU 仅约 5.6%（折合约 1.3 核）、内存稳定在 540MB，说明瓶颈不在 CPU/内存，"
        "更可能是 Tomcat 连接/线程排队（默认最大线程 200）或压测端连接上限，需要进一步抓线程栈与 netstat 确认。",
        "3. 数据库连接池 Hikari 最大 20，读接口主要受连接池与网络往返影响；"
        "Redis 开启时店铺列表/搜索命中缓存，失配时会回退数据库，延迟会明显上升。",
        "4. 登录约 500ms/次、TPS 约 2，瓶颈是 BCrypt 哈希（安全设计），不应当作系统吞吐瓶颈；"
        "登录限流只统计失败尝试，正常登录不触发。",
        "5. 下单单用户约 646ms，事务内包含库存扣减、订单/明细/支付/状态日志写入及 MQ 投递降级，"
        "并发下单需使用多用户/多购物车数据，本次未做梯度。",
        "6. 本轮未包含 WebSocket 聊天推送（需要 JMeter WebSocket 插件）与多用户下单梯度，"
        "作为后续补充场景。",
    ]:
        doc.add_paragraph(p)

    doc.add_heading("七、结论", level=1)
    doc.add_paragraph(
        "在 50~200 并发区间，只读接口 TPS 为 293~473、P95 为 202~447ms、错误率为 0%；"
        "系统在 200 并发附近达到性能拐点，500 并发时 TPS 饱和约 484、P95 约 1.1s、错误率 0.6%。"
        "瓶颈不是 CPU/内存，优先排查 Tomcat 线程/连接队列、Hikari 连接池（20）与压测端连接数。")
    doc.add_paragraph(
        "建议：① 压测时记录 Tomcat 线程池与 Hikari 活跃连接数；② 适当提高 Hikari 最大连接数与 Tomcat max-threads 后复测；"
        "③ 预热缓存、保持 Redis 可用；④ 压测加思考时间模拟真实用户；⑤ 下单/聊天场景补充多用户脚本后再给最终容量结论。")

    doc.add_heading("八、交付物", level=1)
    doc.add_paragraph("perf/read-plan.jmx、perf/login-plan.jmx；perf/results/*.jtl（原始结果）；"
                      "perf/results/summary.csv（汇总）；perf/analyze.py（分析脚本）；本报告。")

    doc.save(OUT_DOCX)
    print("saved", OUT_DOCX)


if __name__ == "__main__":
    rows = load_summary()
    build_doc(rows)
