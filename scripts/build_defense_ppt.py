"""
Generate the 19-slide OS Course Project Defense Presentation directly on top of
Southwest University's official '03 印象版汇报模板.pptx'.

Output:
  d:\操作系统\work\操作系统综合实验汇报_蒲俊宇.pptx
"""

from pathlib import Path
from pptx import Presentation
from pptx.dml.color import RGBColor
from pptx.enum.shapes import MSO_SHAPE
from pptx.enum.text import PP_ALIGN, MSO_ANCHOR
from pptx.util import Inches, Pt

TEMPLATE_PATH = Path(r"D:\模板\SWUPPT模板\SWUPPT模板\03 印象版汇报模板.pptx")
ROOT = Path(r"d:\操作系统\work")
CHARTS_DIR = ROOT / "captures" / "charts"
SCREENSHOTS_DIR = ROOT / "captures" / "screenshots"
OUT_PPTX = ROOT / "操作系统综合实验汇报_蒲俊宇.pptx"

# Official SWU Impression Template Color Palette (from ppt/theme/theme1.xml)
SWU_BLUE = RGBColor(0x03, 0x4C, 0x9C)       # accent1: primary SWU blue
SWU_NAVY = RGBColor(0x10, 0x46, 0x85)       # accent6: dark navy
SWU_GOLD = RGBColor(0xFF, 0xA4, 0x05)       # accent2: warm amber accent
SWU_GREEN = RGBColor(0x2E, 0x8B, 0x57)      # crisp readable green
SWU_TEAL = RGBColor(0x0D, 0x94, 0x88)       # teal highlight
SWU_RED = RGBColor(0xDC, 0x26, 0x26)        # alert / spoof red
TEXT_DARK = RGBColor(0x1E, 0x29, 0x3B)      # deep slate primary text
TEXT_SUB = RGBColor(0x47, 0x55, 0x69)       # secondary text
CARD_BG = RGBColor(0xFF, 0xFF, 0xFF)        # crisp white card
CARD_TINT = RGBColor(0xF1, 0xF5, 0xF9)      # soft blue-gray tint
BORDER_GRAY = RGBColor(0xCB, 0xD5, 0xE1)    # subtle card border
BLUE_LIGHT = RGBColor(0xE8, 0xF1, 0xFA)     # light SWU blue wash
GOLD_LIGHT = RGBColor(0xFF, 0xF7, 0xE6)     # light amber wash
RED_LIGHT = RGBColor(0xFE, 0xF2, 0xF2)      # light red wash
GREEN_LIGHT = RGBColor(0xEC, 0xFD, 0xF5)    # light green wash
WHITE = RGBColor(0xFF, 0xFF, 0xFF)

FONT_CN = "Microsoft YaHei"
FONT_MONO = "Consolas"


def set_run_font(run, size_pt, bold=False, color=TEXT_DARK, font_name=FONT_CN):
    run.font.name = font_name
    run.font.size = Pt(size_pt)
    run.font.bold = bold
    run.font.color.rgb = color


def replace_text_recursive(shape, mapping):
    """Recursively replace exact or substring placeholder text in shapes & groups."""
    if shape.shape_type == 6:  # GROUP
        for child in shape.shapes:
            replace_text_recursive(child, mapping)
        return
    if not shape.has_text_frame:
        return
    full = shape.text_frame.text.strip()
    for old, new in mapping.items():
        if old in full:
            # Preserve first paragraph/run formatting cleanly
            tf = shape.text_frame
            p0 = tf.paragraphs[0]
            if p0.runs:
                r0 = p0.runs[0]
                r0.text = full.replace(old, new)
                for extra_r in p0.runs[1:]:
                    extra_r.text = ""
                for extra_p in tf.paragraphs[1:]:
                    for r in extra_p.runs:
                        r.text = ""
            else:
                p0.text = full.replace(old, new)
            break


def set_slide_header(slide, title_text, subtitle_tag=""):
    """Populate the SWU Layout 1 top-left blue pill placeholder cleanly."""
    for ph in slide.placeholders:
        idx = ph.placeholder_format.idx
        if idx == 13:
            ph.left = Inches(1.22)
            ph.top = Inches(0.28)
            ph.width = Inches(5.60)
            ph.height = Inches(0.66)
            tf = ph.text_frame
            tf.clear()
            tf.vertical_anchor = MSO_ANCHOR.MIDDLE
            p = tf.paragraphs[0]
            p.alignment = PP_ALIGN.LEFT
            r = p.add_run()
            r.text = title_text
            set_run_font(r, 20, bold=True, color=WHITE)
        elif idx in (10, 11, 12):
            ph.text_frame.clear()

    if subtitle_tag:
        tb = slide.shapes.add_textbox(Inches(7.4), Inches(0.36), Inches(5.4), Inches(0.45))
        tf = tb.text_frame
        tf.word_wrap = True
        p = tf.paragraphs[0]
        p.alignment = PP_ALIGN.RIGHT
        r = p.add_run()
        r.text = subtitle_tag
        set_run_font(r, 11.5, bold=False, color=TEXT_SUB)


def add_card(slide, left, top, width, height, fill=CARD_BG, border=BORDER_GRAY, border_pt=1.0, radius=0.06):
    shape = slide.shapes.add_shape(
        MSO_SHAPE.ROUNDED_RECTANGLE,
        Inches(left), Inches(top), Inches(width), Inches(height)
    )
    shape.adjustments[0] = radius
    shape.fill.solid()
    shape.fill.fore_color.rgb = fill
    if border is not None:
        shape.line.color.rgb = border
        shape.line.width = Pt(border_pt)
    else:
        shape.line.fill.background()
    shape.shadow.inherit = False
    return shape


def add_card_header(slide, left, top, width, title, accent=SWU_BLUE):
    """Top colored strip + crisp title inside a card."""
    bar = slide.shapes.add_shape(
        MSO_SHAPE.RECTANGLE,
        Inches(left), Inches(top), Inches(0.08), Inches(0.32)
    )
    bar.fill.solid()
    bar.fill.fore_color.rgb = accent
    bar.line.fill.background()

    tb = slide.shapes.add_textbox(Inches(left + 0.16), Inches(top - 0.02), Inches(width - 0.25), Inches(0.38))
    tf = tb.text_frame
    tf.word_wrap = True
    tf.margin_left = tf.margin_top = tf.margin_right = tf.margin_bottom = 0
    p = tf.paragraphs[0]
    r = p.add_run()
    r.text = title
    set_run_font(r, 14.5, bold=True, color=accent)


def add_bullets(slide, left, top, width, height, items, font_size=12.5, space_after=5, color=TEXT_DARK):
    """Add rich bullet list where each item is (bold_prefix, normal_body) or plain str."""
    tb = slide.shapes.add_textbox(Inches(left), Inches(top), Inches(width), Inches(height))
    tf = tb.text_frame
    tf.word_wrap = True
    tf.margin_left = tf.margin_top = tf.margin_right = tf.margin_bottom = 0
    for idx, item in enumerate(items):
        p = tf.paragraphs[0] if idx == 0 else tf.add_paragraph()
        p.space_after = Pt(space_after)
        p.line_spacing = 1.22
        if isinstance(item, tuple):
            prefix, body = item
            r0 = p.add_run()
            r0.text = "▪ " + prefix
            set_run_font(r0, font_size, bold=True, color=SWU_NAVY)
            r1 = p.add_run()
            r1.text = body
            set_run_font(r1, font_size, bold=False, color=color)
        else:
            r = p.add_run()
            r.text = "▪ " + item
            set_run_font(r, font_size, bold=False, color=color)
    return tb


def add_kpi_box(slide, left, top, width, height, value, label, sub="", accent=SWU_BLUE, bg=CARD_BG):
    add_card(slide, left, top, width, height, fill=bg, border=accent, border_pt=1.2, radius=0.10)
    # Top accent line
    top_bar = slide.shapes.add_shape(MSO_SHAPE.RECTANGLE, Inches(left + 0.08), Inches(top + 0.04), Inches(width - 0.16), Inches(0.05))
    top_bar.fill.solid()
    top_bar.fill.fore_color.rgb = accent
    top_bar.line.fill.background()

    tb = slide.shapes.add_textbox(Inches(left + 0.10), Inches(top + 0.14), Inches(width - 0.20), Inches(height - 0.18))
    tf = tb.text_frame
    tf.word_wrap = True
    tf.margin_left = tf.margin_right = tf.margin_top = tf.margin_bottom = 0

    p1 = tf.paragraphs[0]
    p1.alignment = PP_ALIGN.CENTER
    r1 = p1.add_run()
    r1.text = value
    set_run_font(r1, 21, bold=True, color=accent)

    p2 = tf.add_paragraph()
    p2.alignment = PP_ALIGN.CENTER
    p2.space_before = Pt(2)
    r2 = p2.add_run()
    r2.text = label
    set_run_font(r2, 11.5, bold=True, color=TEXT_DARK)

    if sub:
        p3 = tf.add_paragraph()
        p3.alignment = PP_ALIGN.CENTER
        p3.space_before = Pt(1)
        r3 = p3.add_run()
        r3.text = sub
        set_run_font(r3, 9.5, bold=False, color=TEXT_SUB)


def add_table(slide, left, top, width, height, headers, rows, col_widths=None, font_size=10.5):
    table_shape = slide.shapes.add_table(len(rows) + 1, len(headers), Inches(left), Inches(top), Inches(width), Inches(height))
    tbl = table_shape.table
    if col_widths:
        for i, cw in enumerate(col_widths):
            tbl.columns[i].width = Inches(cw)

    # Header row
    for c, h in enumerate(headers):
        cell = tbl.cell(0, c)
        cell.fill.solid()
        cell.fill.fore_color.rgb = SWU_BLUE
        cell.vertical_anchor = MSO_ANCHOR.MIDDLE
        p = cell.text_frame.paragraphs[0]
        p.alignment = PP_ALIGN.CENTER
        r = p.add_run()
        r.text = h
        set_run_font(r, font_size, bold=True, color=WHITE)

    # Body rows
    for r_idx, row in enumerate(rows):
        bg = CARD_BG if r_idx % 2 == 0 else CARD_TINT
        for c_idx, val in enumerate(row):
            cell = tbl.cell(r_idx + 1, c_idx)
            cell.fill.solid()
            cell.fill.fore_color.rgb = bg
            cell.vertical_anchor = MSO_ANCHOR.MIDDLE
            p = cell.text_frame.paragraphs[0]
            p.alignment = PP_ALIGN.LEFT if c_idx == 0 else PP_ALIGN.CENTER
            r = p.add_run()
            r.text = str(val)
            is_bold = (c_idx == 0)
            col_rgb = SWU_NAVY if c_idx == 0 else TEXT_DARK
            if "4402" in str(val) or "4954" in str(val) or "5131" in str(val):
                col_rgb = SWU_RED
                is_bold = True
            set_run_font(r, font_size, bold=is_bold, color=col_rgb)
    return table_shape


def add_flow_node(slide, left, top, width, height, title, sub="", fill=SWU_BLUE, text_color=WHITE, border=None):
    box = add_card(slide, left, top, width, height, fill=fill, border=border, border_pt=1.2 if border else 0, radius=0.14)
    tf = box.text_frame
    tf.word_wrap = True
    tf.vertical_anchor = MSO_ANCHOR.MIDDLE
    tf.margin_left = tf.margin_right = Inches(0.06)
    tf.margin_top = tf.margin_bottom = Inches(0.04)
    p = tf.paragraphs[0]
    p.alignment = PP_ALIGN.CENTER
    r = p.add_run()
    r.text = title
    set_run_font(r, 11.5, bold=True, color=text_color)
    if sub:
        p2 = tf.add_paragraph()
        p2.alignment = PP_ALIGN.CENTER
        p2.space_before = Pt(2)
        r2 = p2.add_run()
        r2.text = sub
        set_run_font(r2, 9.5, bold=False, color=text_color if fill != CARD_BG else TEXT_SUB)
    return box


def add_arrow_right(slide, left, top, width=0.28, height=0.22, color=SWU_GOLD):
    arr = slide.shapes.add_shape(MSO_SHAPE.RIGHT_ARROW, Inches(left), Inches(top), Inches(width), Inches(height))
    arr.fill.solid()
    arr.fill.fore_color.rgb = color
    arr.line.fill.background()
    return arr


def add_picture_fitted(slide, img_path: Path, left, top, max_w, max_h):
    from PIL import Image
    with Image.open(img_path) as im:
        iw, ih = im.size
    ratio = min(max_w / iw, max_h / ih)
    w = iw * ratio
    h = ih * ratio
    x = left + (max_w - w) / 2
    y = top + (max_h - h) / 2
    return slide.shapes.add_picture(str(img_path), Inches(x), Inches(y), width=Inches(w), height=Inches(h))


def build_presentation():
    prs = Presentation(str(TEMPLATE_PATH))
    orig_count = len(prs.slides)  # 90 slides in template

    # 1. Clean up Layout 1 ('空白2') top-left blue pill so wider titles fit cleanly without stray prompt text
    layout_content = prs.slide_layouts[1]
    for sh in layout_content.shapes:
        if sh.name == "矩形: 圆角 22":
            sh.width = Inches(6.20)
        elif sh.name == "文本占位符 65":
            sh.width = Inches(5.60)
            sh.text_frame.clear()
        elif sh.name == "日期占位符 2":
            sh.text_frame.clear()

    # 2. Customize structural SWU slides IN PLACE (indices in original 90-slide template):
    #    0=Cover, 2=TOC, 4..9=PART 01..06, 66=Closing
    s_cover = prs.slides[0]
    for sh in s_cover.shapes:
        replace_text_recursive(sh, {
            "学术报告论文答辩通用模板": "基于 Android 平台的轻量化 AI 模型部署与优化",
            "General PowerPoint Template Of Southwest University": "前置摄像头人脸检测、识别与活体检测 · 《操作系统》综合实验汇报（人智三班）",
            "陶丽华": "蒲俊宇",
            "2019.4.6": "2026.11",
        })
    s_cover.shapes[2].left = Inches(0.65)
    s_cover.shapes[2].width = Inches(12.03)
    s_cover.shapes[2].top = Inches(1.82)
    for p in s_cover.shapes[2].text_frame.paragraphs:
        for r in p.runs:
            r.font.size = Pt(31)
            r.font.name = FONT_CN
            r.font.bold = True
    s_cover.shapes[3].left = Inches(1.00)
    s_cover.shapes[3].width = Inches(11.33)
    s_cover.shapes[3].top = Inches(2.58)
    for p in s_cover.shapes[3].text_frame.paragraphs:
        for r in p.runs:
            r.font.size = Pt(16)
            r.font.name = FONT_CN

    s_toc = prs.slides[2]
    toc_entries = [
        ("选题背景与系统架构", "Background & Architecture"),
        ("轻量化 AI 模型部署", "SCRFD / MiniFAS / EdgeFace"),
        ("双进程与 Binder IPC", "Dual-Process & AIDL IPC"),
        ("线程调度与信号量", "Threads & Semaphore"),
        ("中断 I/O 与实机分析", "I/O Chain & Breakdown"),
        ("局限、亮点与总结", "Limitations & Summary"),
    ]
    for i, (cn_title, en_sub) in enumerate(toc_entries):
        grp = s_toc.shapes[i]
        for child in grp.shapes:
            if not child.has_text_frame:
                continue
            txt = child.text_frame.text.strip()
            if "请输入标题" in txt:
                p = child.text_frame.paragraphs[0]
                p.clear()
                r = p.add_run()
                r.text = cn_title
                set_run_font(r, 16.5, bold=True, color=TEXT_DARK)
            elif "Please enter" in txt:
                p = child.text_frame.paragraphs[0]
                p.clear()
                r = p.add_run()
                r.text = en_sub
                set_run_font(r, 10.0, bold=False, color=TEXT_SUB)

    part_meta = [
        ("选题背景、验收目标与系统架构", "Background, Objectives & Overall System Architecture"),
        ("三类轻量化 AI 模型部署与端侧验证", "On-Device SCRFD-500M-KPS, MiniFASNetV2 & EdgeFace-XXS"),
        ("进程管理与 Binder AIDL IPC", "Dual-Process Isolation, Crash Recovery & IPC Overhead"),
        ("线程调度与 Semaphore 生产者—消费者", "Thread Pool Scaling & Bounded Backpressure Control"),
        ("摄像头中断 I/O 事件链与实机分析", "Interrupt-Driven Camera I/O Chain & End-to-End Bottleneck"),
        ("局限性分析、工程亮点与总结", "Failure Cases, Engineering Contributions & Future Work"),
    ]
    for idx, (cn_t, en_t) in enumerate(part_meta):
        sp = prs.slides[4 + idx]
        for sh in sp.shapes:
            replace_text_recursive(sh, {
                "请在这里输入你的标题": cn_t,
                "Please enter your English title here": en_t,
            })
        sp.shapes[5].left = Inches(1.2)
        sp.shapes[5].width = Inches(10.93)
        for p in sp.shapes[5].text_frame.paragraphs:
            for r in p.runs:
                r.font.name = FONT_CN
                r.font.size = Pt(34)
                r.font.bold = True
        sp.shapes[6].left = Inches(2.0)
        sp.shapes[6].width = Inches(9.33)

    s_end = prs.slides[66]
    for sh in s_end.shapes:
        replace_text_recursive(sh, {
            "陶丽华": "蒲俊宇",
            "2019.4.6": "2026.11",
        })

    # Add 10 content slides BEFORE deleting template slides so slide part names are slide91..slide100 (zero collision!)
    content_slides = []

    def new_content(header_title, tag=""):
        s = prs.slides.add_slide(layout_content)
        set_slide_header(s, header_title, tag)
        content_slides.append(s)
        return s

    # =========================================================================
    # C1 (Slide 4): 选题背景、实验目标与验收任务
    # =========================================================================
    s = new_content("选题背景与核心验收目标", "PART 01 · 项目概述")
    add_kpi_box(s, 0.55, 1.25, 2.85, 1.25, "3 类真实模型", "离线端侧推理", "SCRFD + MiniFAS + EdgeFace (8.97MB)", SWU_BLUE, BLUE_LIGHT)
    add_kpi_box(s, 3.65, 1.25, 2.85, 1.25, "4 大 OS 机制", "真实代码落地", "双进程IPC / 线程池 / 信号量 / I/O链", SWU_NAVY, CARD_BG)
    add_kpi_box(s, 6.75, 1.25, 2.85, 1.25, "6 组实机对照", "4,334+ 有效帧", "vivo V2324HA · MT6989 · Android 16", SWU_TEAL, GREEN_LIGHT)
    add_kpi_box(s, 9.85, 1.25, 2.93, 1.25, "100% 离线", "知情同意合规", "无云端调用 · 本地模板管理", SWU_GOLD, GOLD_LIGHT)

    # Left card: Background & Motivation
    add_card(s, 0.55, 2.75, 5.95, 3.85)
    add_card_header(s, 0.78, 2.95, 5.5, "实验背景与核心问题", SWU_BLUE)
    add_bullets(s, 0.78, 3.42, 5.5, 3.0, [
        ("算法到真机的鸿沟：", "端侧 AI 模型不仅受限于算力与内存，更受操作系统进程边界、线程调度、队列背压与 I/O 中断链路约束。"),
        ("拒绝云端与玩具替代：", "全部三项 AI 任务均由真实深度学习 ONNX 模型在 Android 真机本地完成，无云端 API 替代。"),
        ("操作系统真实服役：", "双进程 Binder IPC、多线程调度、Semaphore 限流与 Trace 埋点全部真实服务于前摄流水线运行，并支持现场动态切换对比。"),
        ("实机验收环境：", "vivo V2324HA（天玑 9300 / arm64-v8a / Android 16），原生 Kotlin + CameraX 1.3.2 + ONNX Runtime 1.17.3。"),
    ], font_size=12.5, space_after=8)

    # Right card: Deliverables Checklist
    add_card(s, 6.75, 2.75, 6.03, 3.85)
    add_card_header(s, 6.98, 2.95, 5.6, "核心验收任务完成矩阵", SWU_NAVY)
    add_table(
        s, 6.95, 3.42, 5.63, 2.95,
        headers=["考核模块", "实现内容与验收证据", "状态"],
        rows=[
            ["前摄采集与检测", "CameraX 前摄 + 旋转/镜像 + SCRFD 5 关键点/NMS", "已完成"],
            ["人脸注册与识别", "5 点对齐 + EdgeFace 512维 + 知情同意/去重/拒识", "已完成"],
            ["深度活体检测", "MiniFASNetV2 2.7×裁剪 + 5 帧时序平滑 + 攻击拦截", "已完成"],
            ["双进程与 IPC", ":ai_inference 独立进程 + AIDL + 模拟崩溃自愈", "已完成"],
            ["线程与信号量", "1/2/4 线程切换 + Semaphore 限流 vs 无界队列实测", "已完成"],
            ["I/O 链与监控页", "逐阶段时间戳 + Trace 埋点 + 3 Tab UI + CSV 导出", "已完成"],
        ],
        col_widths=[1.45, 3.43, 0.75],
        font_size=10.0,
    )

    # =========================================================================
    # C2 (Slide 5): 系统总体架构与三模型数据流
    # =========================================================================
    s = new_content("系统总体架构与三模型数据流", "PART 01 · 架构设计")

    # Main Process Box
    add_card(s, 0.55, 1.20, 7.25, 3.65, fill=BLUE_LIGHT, border=SWU_BLUE, border_pt=1.5)
    add_card_header(s, 0.75, 1.35, 6.8, "主应用进程：com.oslab.faceai  (实测 PID=27732, PSS=240.2 MB)", SWU_BLUE)

    add_flow_node(s, 0.78, 1.92, 1.75, 1.05, "CameraX 前摄", "CameraX-Analyzer-1\n旋转+镜像预处理", SWU_NAVY)
    add_arrow_right(s, 2.60, 2.34, 0.25, 0.20)
    add_flow_node(s, 2.92, 1.92, 2.15, 1.05, "Semaphore 调度器", "tryAcquire() 限流\nAI-Worker-1..N 消费", SWU_BLUE)
    add_arrow_right(s, 5.14, 2.34, 0.25, 0.20)
    add_flow_node(s, 5.46, 1.92, 2.10, 1.05, "AiInferenceClient", "单进程 / 双进程切换\n超时 + DeathRecipient", SWU_TEAL)

    add_flow_node(s, 0.78, 3.38, 2.10, 1.15, "UI 主线程 (main)", "OverlayView 框/关键点\nChoreographer 掉帧监控", CARD_BG, TEXT_DARK, SWU_BLUE)
    add_flow_node(s, 3.12, 3.38, 2.10, 1.15, "本地人脸库 & 平滑", "5 帧活体滑动均值\n余弦相似度本地匹配", CARD_BG, TEXT_DARK, SWU_BLUE)
    add_flow_node(s, 5.46, 3.38, 2.10, 1.15, "OS 监控与 CSV 导出", "PID/TID/Permits/RTT\nTrace 埋点 & 原始日志", CARD_BG, TEXT_DARK, SWU_BLUE)

    # Binder IPC Bridge Arrow
    ipc_box = add_flow_node(s, 7.95, 2.15, 1.15, 1.60, "Binder\nAIDL\nIPC", "JPEG 压缩\nRequestId\n双向时间戳", SWU_GOLD, WHITE)

    # Remote Service Process Box
    add_card(s, 9.25, 1.20, 3.55, 3.65, fill=GOLD_LIGHT, border=SWU_GOLD, border_pt=1.5)
    add_card_header(s, 9.42, 1.35, 3.2, "推理进程 :ai_inference", SWU_NAVY)
    tb_pid = s.shapes.add_textbox(Inches(9.42), Inches(1.68), Inches(3.2), Inches(0.32))
    r_pid = tb_pid.text_frame.paragraphs[0].add_run()
    r_pid.text = "实测 PID=1158 | PSS=75.7 MB | 故障隔离"
    set_run_font(r_pid, 9.5, bold=True, color=TEXT_SUB)

    add_flow_node(s, 9.48, 2.08, 3.08, 0.70, "1. SCRFD-500M-KPS", "320×320 检测框 + 5 关键点", SWU_BLUE)
    add_flow_node(s, 9.48, 2.92, 3.08, 0.70, "2. MiniFASNetV2 (PAD)", "2.7×裁剪 80×80 活体/攻击判定", SWU_GREEN)
    add_flow_node(s, 9.48, 3.76, 3.08, 0.70, "3. EdgeFace-XXS", "5点对齐 112×112 → 512维特征", SWU_NAVY)

    # Bottom Card: Pipeline order rationale
    add_card(s, 0.55, 5.05, 12.25, 1.65)
    add_card_header(s, 0.78, 5.20, 11.8, "核心设计依据：为什么采用「先活体检测 → 后身份识别」串联门控？", SWU_BLUE)
    add_bullets(s, 0.78, 5.62, 11.8, 0.95, [
        ("安全防线前置：", "MiniFASNetV2 拦截打印照片与屏幕翻拍攻击，杜绝攻击样本直接触发身份匹配（误放行风险）；界面也提供“攻击样本仍继续识别”开关方便答辩对比。"),
        ("计算资源最优：", "MiniFASNetV2 输入仅 80×80（单帧 ~4.7 ms），远轻于 EdgeFace-XXS（112×112, ~8.4 ms）；疑似攻击帧直接短路跳过识别，节省约 60% 下游推理算力。"),
    ], font_size=12.0, space_after=4)

    # =========================================================================
    # C3 (Slide 7): 三类真实 AI 模型选型、转换与一致性验证
    # =========================================================================
    s = new_content("三类轻量化模型转换与数值一致性验证", "PART 02 · 模型部署")
    add_table(
        s, 0.55, 1.25, 12.23, 2.75,
        headers=["AI 模块", "选型模型", "官方权重来源", "ONNX 体积", "输入张量与预处理规范", "PyTorch vs ORT 校验"],
        rows=[
            ["人脸检测\n+5关键点", "SCRFD-500M-KPS", "InsightFace v0.7\nbuffalo_sc/det_500m", "2.41 MB", "[1,3,320,320] RGB Letterbox\n(x - 127.5) / 128.0", "清理动态输出维\n无形状告警"],
            ["活体检测\n(PAD)", "MiniFASNetV2", "Silent-Face-Anti-Spoofing\n2.7_80x80_MiniFASNetV2", "1.66 MB", "[1,3,80,80] BGR 2.7×裁剪\nfloat32 保持 [0, 255]", "max_abs_diff =\n7.15 × 10⁻⁷"],
            ["人脸识别\n特征提取", "EdgeFace-XXS", "Idiap otroshi/edgeface\nedgeface_xxs.pt", "4.90 MB", "[1,3,112,112] RGB 5点对齐\n(x/255 - 0.5) / 0.5 → 512维", "max_abs_diff = 1.04e-6\ncos_sim = 1.0000000"],
        ],
        col_widths=[1.35, 1.85, 2.40, 1.05, 3.20, 2.38],
        font_size=10.5,
    )

    add_card(s, 0.55, 4.20, 5.95, 2.48)
    add_card_header(s, 0.78, 4.35, 5.5, "关键避坑与工程验证 (export_and_verify_models.py)", SWU_BLUE)
    add_bullets(s, 0.78, 4.76, 5.5, 1.85, [
        ("MiniFASNetV2 预处理陷阱：", "官方 functional.py 未除以 255 且采用 OpenCV BGR；严格按 BGR + [0,255] 对齐后真机活体分类准确。"),
        ("SCRFD 动态维度清理：", "将原版 640×640 静态输出维改为动态 num_anchors，320×320 端侧推理提速 4× 且零告警。"),
        ("极致轻量化体积：", "三类真实模型总计仅 8.97 MB，APK 配置 noCompress 零解压直接加载。"),
    ], font_size=10.8, space_after=4)

    add_card(s, 6.75, 4.25, 6.03, 2.40)
    add_card_header(s, 6.98, 4.43, 5.6, "真机单进程单帧三模型平均耗时 (vivo V2324HA)", SWU_TEAL)
    add_kpi_box(s, 7.00, 4.95, 1.72, 1.45, "31.7 ms", "SCRFD 检测", "320×320 + NMS", SWU_BLUE, BLUE_LIGHT)
    add_kpi_box(s, 8.90, 4.95, 1.72, 1.45, "4.7 ms", "MiniFAS 活体", "80×80 Softmax", SWU_GREEN, GREEN_LIGHT)
    add_kpi_box(s, 10.80, 4.95, 1.72, 1.45, "8.4 ms", "EdgeFace 识别", "512-D L2 归一化", SWU_NAVY, CARD_TINT)

    # =========================================================================
    # C4 (Slide 8): 端侧预处理、人脸对齐与完整交互/异常处理
    # =========================================================================
    s = new_content("预处理、人脸对齐与端侧合规交互设计", "PART 02 · 工程实现")

    add_card(s, 0.55, 1.25, 4.00, 5.35)
    add_card_header(s, 0.75, 1.45, 3.6, "1. 检测后处理与 5 点对齐", SWU_BLUE)
    add_bullets(s, 0.75, 1.92, 3.6, 4.5, [
        ("SCRFD 多步长解码：", "按 stride ∈ {8, 16, 32}（每格 2 Anchor）解码边界框与 5 个面部关键点，经置信度阈值（0.50）与 IoU-NMS（0.40）筛选。"),
        ("纯 Kotlin Umeyama 对齐：", "摒弃体积庞大的 OpenCV AAR，手工实现闭式 2D 相似变换矩阵 [a,-b,tx; b,a,ty]，精确映射至 ArcFace 112×112 标准模板，对齐耗时仅 0.34 ms。"),
        ("前后摄自适应镜像：", "默认前摄开启水平镜像；新增「切后摄」测试按钮并自动关闭镜像，前后摄框与关键点 100% 重合。"),
    ], font_size=11.5, space_after=7)

    add_card(s, 4.72, 1.25, 4.00, 5.35)
    add_card_header(s, 4.92, 1.45, 3.6, "2. 活体平滑与本地身份库", SWU_GREEN)
    add_bullets(s, 4.92, 1.92, 3.6, 4.5, [
        ("5 帧时序滑动平滑：", "LivenessTemporalSmoother 对连续 5 帧活体概率求滑动均值，消除单帧抖动；人脸离框立即重置窗口。"),
        ("知情同意注册闭环：", "注册需活体通过并强制勾选知情同意；自动检测「重复姓名」与「重复人脸（cos ≥ 0.65）」并支持特征融合更新。"),
        ("可解释余弦匹配：", "L2 归一化 512 维向量计算余弦相似度，支持界面实时调节拒识阈值（默认 0.45），提供未知身份拒识与单条/全量删除。"),
    ], font_size=11.5, space_after=7)

    add_card(s, 8.88, 1.25, 3.90, 5.35)
    add_card_header(s, 9.08, 1.45, 3.5, "3. 全场景边界异常处理", SWU_GOLD)
    add_bullets(s, 9.08, 1.92, 3.5, 4.5, [
        ("模型加载失败：", "OnnxModelManager 捕获异常并在顶部红色横幅提示，绝不闪退。"),
        ("无人脸 / 多人脸：", "无人脸重置活体窗口并提示入框；多人脸绘制全部框并以主目标（最大面积）执行识别同时弹出橙色提示。"),
        ("无相机权限：", "专用引导蒙层支持一键重新申请或直达系统设置页。"),
        ("切后台与旋转屏幕：", "onPause 立即释放摄像头与暂停 Choreographer 监控；onResume 无缝恢复，支持横竖屏自适应旋转。"),
    ], font_size=11.5, space_after=7)

    # =========================================================================
    # C4b (Slide 9): 真机实测运行演示：活体拦截与身份识别闭环
    # =========================================================================
    s = new_content("真机运行演示：活体拦截与身份识别", "PART 02 · 真机实拍")

    # Left half: Spoof attack interception showcase
    add_card(s, 0.55, 1.22, 5.98, 5.45, fill=CARD_BG, border=SWU_RED, border_pt=1.2)
    add_card_header(s, 0.75, 1.38, 5.55, "实拍 ① 屏幕/照片翻拍攻击拦截（SPOOF）", SWU_RED)
    # Phone frame around screenshot 1
    add_card(s, 0.78, 1.84, 2.38, 4.65, fill=RGBColor(0x0F, 0x17, 0x2A), border=RGBColor(0x33, 0x41, 0x55), border_pt=1.5, radius=0.06)
    add_picture_fitted(s, SCREENSHOTS_DIR / "real_spoof_intercept.jpg", 0.86, 1.92, 2.22, 4.49)
    # Key highlights on right of phone 1
    add_bullets(s, 3.30, 1.92, 3.05, 3.55, [
        ("精准定位：", "SCRFD 检出红框与 5 个面部关键点精准落于双眼/鼻尖/嘴角。"),
        ("高置信判假：", "MiniFASNetV2 5 帧平滑判为 SPOOF（活体 0.1% / 风险 99.9%）。"),
        ("先活体门控生效：", "直接拦截并跳过 EdgeFace 识别（Rec = 0.0 ms），防止翻拍误放行并节省算力。"),
        ("流畅实时：", "单进程 28.6 FPS，端到端 55.5 ms（Det 37.5 + Live 5.5 ms）。"),
    ], font_size=10.8, space_after=6)
    add_card(s, 3.30, 5.62, 3.05, 0.85, fill=RED_LIGHT, border=SWU_RED, border_pt=1.0, radius=0.10)
    tb_sp = s.shapes.add_textbox(Inches(3.40), Inches(5.70), Inches(2.85), Inches(0.70))
    tf_sp = tb_sp.text_frame
    tf_sp.word_wrap = True
    p_sp = tf_sp.paragraphs[0]
    r_sp = p_sp.add_run()
    r_sp.text = "关键证据：Rec = 0.0 ms\n直观印证「活体优先」短路门控设计！"
    set_run_font(r_sp, 10.2, bold=True, color=SWU_RED)

    # Right half: Live face + Recognition + Duplicate detection showcase
    add_card(s, 6.78, 1.22, 6.00, 5.45, fill=CARD_BG, border=SWU_GREEN, border_pt=1.2)
    add_card_header(s, 6.98, 1.38, 5.55, "实拍 ② 真人活体识别与重复人脸防护", SWU_GREEN)
    # Phone frame around screenshot 2
    add_card(s, 7.01, 1.84, 2.38, 4.65, fill=RGBColor(0x0F, 0x17, 0x2A), border=RGBColor(0x33, 0x41, 0x55), border_pt=1.5, radius=0.06)
    add_picture_fitted(s, SCREENSHOTS_DIR / "real_live_recog_dup.jpg", 7.09, 1.92, 2.22, 4.49)
    # Key highlights on right of phone 2
    add_bullets(s, 9.53, 1.92, 3.08, 3.55, [
        ("真人活体通过：", "MiniFASNetV2 判为 Live = 100.0%（风险 0.0%），放行下游识别。"),
        ("精准身份匹配：", "EdgeFace-XXS 提取 512 维特征，余弦相似度 0.944 命中已注册用户「1」。"),
        ("重复注册防护：", "再次注册同人脸自动拦截弹窗（cos = 0.935），支持「更新原模板 / 取消」。"),
        ("OS 指标可见：", "顶部 HUD 实时显示 25.8 FPS、PID 27732、信号量 Permits 1/2 消耗。"),
    ], font_size=10.8, space_after=6)
    add_card(s, 9.53, 5.62, 3.08, 0.85, fill=GREEN_LIGHT, border=SWU_GREEN, border_pt=1.0, radius=0.10)
    tb_lv = s.shapes.add_textbox(Inches(9.63), Inches(5.70), Inches(2.88), Inches(0.70))
    tf_lv = tb_lv.text_frame
    tf_lv.word_wrap = True
    p_lv = tf_lv.paragraphs[0]
    r_lv = p_lv.add_run()
    r_lv.text = "关键证据：Live 100% + cos 0.944\n三模型全链路闭环耗时仅 69.5 ms！"
    set_run_font(r_lv, 10.2, bold=True, color=SWU_GREEN)

    # =========================================================================
    # C5 (Slide 10): 双进程管理、Binder AIDL 与故障隔离实证
    # =========================================================================
    s = new_content("双进程管理、Binder IPC 与崩溃自愈", "PART 03 · 进程与 IPC")

    # Left: Code & Architecture Evidence
    add_card(s, 0.55, 1.25, 6.15, 5.38)
    add_card_header(s, 0.78, 1.42, 5.7, "核心源码实现定位与 Binder 契约", SWU_BLUE)
    add_bullets(s, 0.78, 1.84, 5.7, 2.65, [
        ("独立进程声明：", "AndroidManifest.xml 中为 AiInferenceService 配置 android:process=\":ai_inference\"，隔离内存与故障域。"),
        ("AIDL 契约：", "IAiInferenceService.aidl 定义 runPipeline / getServiceStatus / configureRuntime / triggerSimulatedCrash。"),
        ("安全载荷与时间戳：", "帧图像 JPEG(q=85) 压缩至 ~40KB（远低于 Binder 1MB 上限），随 requestId、clientPid 与纳秒时间戳传输。"),
        ("断连自愈：", "注册 IBinder.DeathRecipient，叠加 3s 超时控制与指数退避自动重连。"),
    ], font_size=10.6, space_after=4)

    # Code-like Evidence Box
    code_card = add_card(s, 0.78, 4.60, 5.70, 1.85, fill=RGBColor(0x0F, 0x17, 0x2A), border=SWU_NAVY)
    tf_c = code_card.text_frame
    tf_c.word_wrap = True
    tf_c.margin_left = Inches(0.14)
    tf_c.margin_top = Inches(0.10)
    lines = [
        "# ADB 真机实测双进程证据 (vivo V2324HA, Android 16)",
        "$ adb shell \"ps -A | grep com.oslab.faceai\"",
        "PID 27732  com.oslab.faceai              # 主进程 (PSS 240.2 MB)",
        "PID  1158  com.oslab.faceai:ai_inference # 推理进程 (PSS 75.7 MB)",
        "# 模拟崩溃后 CSV 记录的真实 ServicePID 切换轨迹：",
        "31953 -> [断连 -1] -> 31995 -> [-1] -> 1158 (主进程 27732 全程存活)",
    ]
    for i, ln in enumerate(lines):
        p = tf_c.paragraphs[0] if i == 0 else tf_c.add_paragraph()
        p.space_after = Pt(2)
        r = p.add_run()
        r.text = ln
        col = RGBColor(0x38, 0xBD, 0xF8) if ln.startswith("#") else RGBColor(0x86, 0xEF, 0xAC) if "1158" in ln or "27732" in ln else RGBColor(0xE2, 0xE8, 0xF0)
        set_run_font(r, 8.8, bold=ln.startswith("#"), color=col, font_name=FONT_MONO)

    # Right: Crash Recovery Flow + Memory Comparison
    add_card(s, 6.92, 1.25, 5.86, 5.35)
    add_card_header(s, 7.15, 1.45, 5.4, "模拟推理进程崩溃与自动恢复验证流程", SWU_RED)

    steps_crash = [
        ("Step 1 · 触发崩溃", "点击「模拟崩溃」→ AIDL 调用 triggerSimulatedCrash() → 远端执行 Process.killProcess(myPid())", RED_LIGHT, SWU_RED),
        ("Step 2 · 故障隔离", "内核终止 :ai_inference 进程；主进程 (PID 27732) 摄像头预览与 UI 线程完全不受影响", BLUE_LIGHT, SWU_BLUE),
        ("Step 3 · 感知与报错", "Binder 驱动回调 DeathRecipient & onServiceDisconnected；拦截在途 DeadObjectException 并记录错误日志", GOLD_LIGHT, SWU_GOLD),
        ("Step 4 · 自动重连", "指数退避重新 bindService()；系统拉起新推理进程并分配全新 PID（如 31995 → 1158），流水线无感恢复", GREEN_LIGHT, SWU_GREEN),
    ]
    y_cur = 1.98
    for title, desc, bg, col in steps_crash:
        add_card(s, 7.15, y_cur, 5.40, 1.00, fill=bg, border=col, border_pt=1.0, radius=0.08)
        tb = s.shapes.add_textbox(Inches(7.30), Inches(y_cur + 0.08), Inches(5.10), Inches(0.86))
        tf = tb.text_frame
        tf.word_wrap = True
        tf.margin_left = tf.margin_top = tf.margin_right = tf.margin_bottom = 0
        p1 = tf.paragraphs[0]
        r1 = p1.add_run()
        r1.text = title
        set_run_font(r1, 12, bold=True, color=col)
        p2 = tf.add_paragraph()
        p2.space_before = Pt(2)
        r2 = p2.add_run()
        r2.text = desc
        set_run_font(r2, 10.5, bold=False, color=TEXT_DARK)
        y_cur += 1.12

    # =========================================================================
    # C6 (Slide 11): 单进程 vs 双进程实机量化对比
    # =========================================================================
    s = new_content("单进程 vs 双进程真机量化对比", "PART 03 · 实验数据")
    add_card(s, 0.55, 1.22, 12.23, 3.85, fill=CARD_BG, border=BORDER_GRAY)
    add_picture_fitted(s, CHARTS_DIR / "fig1_ipc_single_vs_dual.png", 0.68, 1.28, 11.98, 3.72)

    add_kpi_box(s, 0.55, 5.25, 2.90, 1.40, "59.3 ms", "单进程 E2E 均值", "P50=55.7 | P95=97.4 ms (N=1015)", SWU_GREEN, GREEN_LIGHT)
    add_kpi_box(s, 3.66, 5.25, 2.90, 1.40, "119.9 ms", "双进程 E2E 均值", "P50=116.3 | P95=157.3 ms (N=1537)", SWU_BLUE, BLUE_LIGHT)
    add_kpi_box(s, 6.77, 5.25, 2.90, 1.40, "+28.4 ms", "纯 Binder IPC 开销", "JPEG 编解码 + 跨进程传输拷贝", SWU_GOLD, GOLD_LIGHT)
    add_kpi_box(s, 9.88, 5.25, 2.90, 1.40, "+75.7 MB", "独立进程 PSS 内存", "换取进程级故障隔离与崩溃自愈", SWU_NAVY, CARD_TINT)

    # =========================================================================
    # C7 (Slide 13): 多角色线程分工与 1/2/4 线程调度实验
    # =========================================================================
    s = new_content("线程并发架构与 1 / 2 / 4 线程调度实验", "PART 04 · 线程调度")

    # Left: Chart 2
    add_card(s, 0.55, 1.22, 7.65, 4.25, fill=CARD_BG, border=BORDER_GRAY)
    add_picture_fitted(s, CHARTS_DIR / "fig2_thread_scaling.png", 0.65, 1.28, 7.45, 4.12)

    # Right: Thread roles & OS insights
    add_card(s, 8.38, 1.22, 4.40, 4.25)
    add_card_header(s, 8.58, 1.40, 4.0, "三类线程职责与实测分析", SWU_BLUE)
    add_bullets(s, 8.58, 1.85, 4.0, 3.45, [
        ("严格线程隔离：", "main 仅做 UI 渲染；CameraX-Analyzer-1 专职帧回调；AI-Worker-1..N 专职模型推理，杜绝阻塞主线程。"),
        ("1 线程瓶颈 (239.4ms)：", "小于 Semaphore 许可数 (2)，第 2 个在途帧被迫排队 102.7 ms。"),
        ("2 线程最优 (119.9ms)：", "与 2 许可完美匹配，排队降至 0.1 ms，端到端提速 2.0×。"),
        ("4 线程非递增 (134.7ms)：", "AI-Worker-4..7 各分摊 181~182 帧，但与 ORT 内部并行叠加触发核间竞争与上下文切换。"),
    ], font_size=11.0, space_after=6)

    # Bottom OS Principle Banner
    add_card(s, 0.55, 5.65, 12.23, 1.00, fill=BLUE_LIGHT, border=SWU_BLUE)
    tb_os = s.shapes.add_textbox(Inches(0.75), Inches(5.76), Inches(11.83), Inches(0.80))
    tf_os = tb_os.text_frame
    tf_os.word_wrap = True
    p = tf_os.paragraphs[0]
    r0 = p.add_run()
    r0.text = "操作系统原理辨析："
    set_run_font(r0, 12, bold=True, color=SWU_BLUE)
    r1 = p.add_run()
    r1.text = "应用层 ThreadPoolExecutor 任务队列（用户态调度）与 Linux 内核 CFS/EAS CPU 调度（内核态时间片/大小核迁移）并非同一概念。盲目增大应用层线程数会加剧核间抢占与缓存失效，反令单帧推理延迟上升。"
    set_run_font(r1, 11.5, bold=False, color=TEXT_DARK)

    # =========================================================================
    # C8 (Slide 14): Semaphore 生产者—消费者与背压对比实验
    # =========================================================================
    s = new_content("Semaphore 限流 vs 无界排队实验", "PART 04 · 同步互斥")

    # Top: Chart 3 (Time series + log bar)
    add_card(s, 0.55, 1.22, 12.23, 3.65, fill=CARD_BG, border=BORDER_GRAY)
    add_picture_fitted(s, CHARTS_DIR / "fig3_semaphore_backpressure.png", 0.65, 1.26, 12.02, 3.55)

    # Bottom Left: Semaphore implementation details
    add_card(s, 0.55, 5.02, 6.00, 1.68)
    add_card_header(s, 0.75, 5.15, 5.6, "SemaphoreFrameScheduler 核心同步保证", SWU_BLUE)
    add_bullets(s, 0.75, 5.52, 5.6, 1.15, [
        ("严格资源守恒：", "生产者执行 semaphore.tryAcquire()，无许可则立刻丢帧并 recycle Bitmap；消费者在 finally 块保证正常/异常/超时 100% 调用 release()。"),
        ("作用域准确界定：", "java.util.concurrent.Semaphore 仅管理主进程内线程级并发额度；跨进程请求同步由 Binder 协议完成。"),
    ], font_size=10.5, space_after=4)

    # Bottom Right: Quantitative conclusion explaining the real-device "lagging box"
    add_card(s, 6.75, 5.02, 6.03, 1.68, fill=RED_LIGHT, border=SWU_RED)
    add_card_header(s, 6.95, 5.15, 5.6, "实机现象印证：为何高排队吞吐 ≠ 更快响应？", SWU_RED)
    add_bullets(s, 6.95, 5.52, 5.6, 1.15, [
        ("32.8× 延迟雪崩：", "有界丢帧排队仅 0.1 ms（E2E 134.4 ms）；无界排队队列迅速积压至 64 帧，P95 排队高达 4954.1 ms（E2E 5131.0 ms）。"),
        ("真机“框歪了”本质：", "实测组 4 移动头部时人脸框明显滞后错位，因屏幕预览是当前帧，而叠加层渲染的是排队近 5 秒的过期帧！"),
    ], font_size=10.5, space_after=4)

    # =========================================================================
    # C9 (Slide 16): 摄像头中断驱动 I/O 事件链与逐阶段时延分解
    # =========================================================================
    s = new_content("中断驱动 I/O 事件链与逐阶段时延分解", "PART 05 · I/O 事件链")

    # Top 6-layer horizontal I/O flow diagram
    layers = [
        ("1. 硬件/CSI-2", "图像传感器\n硬件 IRQ", RGBColor(0x33, 0x41, 0x55)),
        ("2. Linux 内核", "V4L2 驱动\nDMA 写缓冲", SWU_NAVY),
        ("3. Android HAL", "Camera HAL\ncameraserver", SWU_BLUE),
        ("4. CameraX 回调", "Analyzer 线程\n~6.7 ms 预处理", SWU_TEAL),
        ("5. AI 任务调度", "Semaphore +\nIPC / 三模型", SWU_GOLD),
        ("6. UI 主线程", "OverlayView\n渲染 <1 ms", SWU_GREEN),
    ]
    lx = 0.55
    for i, (lt, ls, lc) in enumerate(layers):
        add_flow_node(s, lx, 1.25, 1.80, 0.95, lt, ls, lc, WHITE)
        if i < len(layers) - 1:
            add_arrow_right(s, lx + 1.83, 1.62, 0.22, 0.18, SWU_BLUE)
        lx += 2.08

    # Middle: Chart 4
    add_card(s, 0.55, 2.38, 12.23, 3.15, fill=CARD_BG, border=BORDER_GRAY)
    add_picture_fitted(s, CHARTS_DIR / "fig4_io_event_chain.png", 0.70, 2.42, 11.90, 3.05)

    # Bottom: Observability boundary & Bottleneck takeaway
    add_card(s, 0.55, 5.68, 12.23, 1.02, fill=CARD_TINT, border=SWU_NAVY)
    add_bullets(s, 0.75, 5.78, 11.85, 0.88, [
        ("用户态中断观测边界：", "普通 Android App 不能直接编写硬件 ISR 也不保证读取底层 IRQ 轨迹；本工程通过高精度逐阶段时间戳 + android.os.Trace 埋点，结合 scripts/capture_perfetto.ps1 在 Perfetto 中完整观测 I/O 回调、Binder 事务与线程唤醒。"),
        ("核心性能瓶颈定位：", "纯计算中 SCRFD 检测占 65%~75%（31.7~60.5 ms）；双进程下 Binder IPC+JPEG 编解码（~28.4 ms）为第二大瓶颈，明确指向后续量化与共享内存优化方向。"),
    ], font_size=10.5, space_after=3)

    # =========================================================================
    # C10 (Slide 18): 故障局限、工程创新亮点与总结
    # =========================================================================
    s = new_content("局限性分析、工程亮点与总结展望", "PART 06 · 复盘总结")

    # Left: Failure cases & Limitations
    add_card(s, 0.55, 1.25, 5.95, 3.45)
    add_card_header(s, 0.78, 1.43, 5.5, "典型故障、工程排坑与局限性", SWU_RED)
    add_bullets(s, 0.78, 1.88, 5.5, 2.75, [
        ("活体模型边界局限：", "MiniFASNetV2 在强逆光、极暗光、高刷 OLED 屏近距离翻拍或大面积遮挡场景下存在误判风险（结论仅适用于教学自测样本）。"),
        ("无界队列失稳复现：", "无背压时队列迅速塞满引发 5 秒级延迟与“人脸框滞后错位”，验证了实时视频流必须配合有界丢帧策略。"),
        ("Windows 中文路径 AIDL 坑：", "原生 aidl.exe 在中文路径写入 GBK 编码 .d 依赖文件导致 Gradle UTF-8 解析报错，通过自动化 NTFS ASCII Junction 脚本彻底根治。"),
    ], font_size=11.5, space_after=7)

    # Right: Engineering Highlights & Git Evidence
    add_card(s, 6.75, 1.25, 6.03, 3.45)
    add_card_header(s, 6.98, 1.43, 5.6, "工程亮点与可复现规范沉淀", SWU_BLUE)
    add_bullets(s, 6.98, 1.88, 5.6, 2.75, [
        ("零 OpenCV 纯 Kotlin 几何对齐：", "自研 5 点 Umeyama 相似变换（0.34 ms），省去数十 MB 冗余依赖。"),
        ("真机交互与实验闭环：", "App 内置「OS 监控」实时调参面板、模拟进程崩溃按钮、前后摄一键切换与一键导出原始 CSV；配套自动化 ADB 拉取、P50/P95 统计与 Perfetto 采集脚本。"),
        ("规范 Git 提交历史：", "保留 9 次按功能模块拆分的清晰 Commit 记录（模型验证 → OS 基础设施 → 三模型流水线 → 双进程 IPC → UI/单测 → 真机分析脚本），工程完全可追溯。"),
    ], font_size=11.5, space_after=7)

    # Bottom Summary & Next Steps
    add_card(s, 0.55, 4.90, 12.23, 1.80, fill=BLUE_LIGHT, border=SWU_BLUE)
    add_card_header(s, 0.78, 5.05, 11.8, "项目总结与后续优化路线（选做扩展方向）", SWU_NAVY)
    add_bullets(s, 0.78, 5.48, 11.8, 1.15, [
        ("总结：", "本实验成功将 SCRFD-500M-KPS、MiniFASNetV2、EdgeFace-XXS 三类真实深度模型离线部署于 Android 真机，并用 4,334+ 帧实测数据定量验证了双进程 IPC 权衡、多线程核间调度规律与 Semaphore 有界背压的核心价值。"),
        ("后续优化：", "① 模型侧：SCRFD/EdgeFace FP16 & INT8 量化与 NNAPI 算子兼容性对照；② 系统侧：以 SharedMemory (Ashmem) 替代 JPEG+Binder 拷贝（预计压缩 IPC 开销 >60%）并引入隔帧检测跟踪。"),
    ], font_size=11.5, space_after=5)

    # =========================================================================
    # 7. Delete unwanted original template slides, keeping our 9 SWU structural
    #    slides (0, 2, 4..9, 66) + the 10 newly added content slides (orig_count..orig_count+9)
    # =========================================================================
    sldIdLst = prs.slides._sldIdLst
    keep_indices = {0, 2, 4, 5, 6, 7, 8, 9, 66} | set(range(orig_count, orig_count + len(content_slides)))
    for idx in range(len(prs.slides) - 1, -1, -1):
        if idx not in keep_indices:
            rId = sldIdLst[idx].rId
            prs.part.drop_rel(rId)
            del sldIdLst[idx]

    # Now remaining 20 slides in sldIdLst are:
    # 0..8: [Cover(0), TOC(1), P1(2), P2(3), P3(4), P4(5), P5(6), P6(7), Closing(8)]
    # 9..19: [C1(9), C2(10), C3(11), C4(12), C4b(13), C5(14), C6(15), C7(16), C8(17), C9(18), C10(19)]
    desired_order = [
        0, 1,             # Cover, TOC
        2, 9, 10,         # PART 01 + C1, C2
        3, 11, 12, 13,    # PART 02 + C3, C4, C4b (Real-device screenshots!)
        4, 14, 15,        # PART 03 + C5, C6
        5, 16, 17,        # PART 04 + C7, C8
        6, 18,            # PART 05 + C9
        7, 19,            # PART 06 + C10
        8,                # Closing
    ]
    xml_slides = list(sldIdLst)
    for el in xml_slides:
        sldIdLst.remove(el)
    for idx in desired_order:
        sldIdLst.append(xml_slides[idx])

    try:
        prs.save(str(OUT_PPTX))
        saved_path = OUT_PPTX
    except PermissionError:
        saved_path = ROOT / "操作系统综合实验汇报_蒲俊宇_含真机实拍.pptx"
        prs.save(str(saved_path))
    print(f"SUCCESS: Generated {len(prs.slides)}-slide PPTX -> {saved_path} ({saved_path.stat().st_size / 1024 / 1024:.2f} MB)")


if __name__ == "__main__":
    build_presentation()
