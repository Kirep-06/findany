"""Generate Tufte-style benchmark charts for FindAny README using Plotly."""

from datetime import datetime
from pathlib import Path
import plotly.graph_objects as go
from plotly.subplots import make_subplots

# =============================================================================
# STYLE SETTINGS: edit this block to restyle every chart
# =============================================================================

# Palette: "Lupi" from the MoMAColors R package (MIT), https://github.com/BlakeRMills/MoMAColors
chart_colours = ['#2E92A2', '#FFB651', '#AA3F5D', '#98A54F', '#D85A44', '#61BEA4', '#DAA5AC']

# Semantic colours: use when colour carries meaning (gain/loss, target, etc.)
COLOUR_POSITIVE = '#2E92A2'
COLOUR_NEGATIVE = '#D85A44'
COLOUR_TOTAL = '#444444'
COLOUR_WARNING = '#FFB651'
COLOUR_HIGHLIGHT = '#AA3F5D'
COLOUR_MUTED = '#A0A0A0'      # de-emphasised series, connectors, reference lines

# Text, grid and background
COLOUR_TEXT = '#222222'
COLOUR_GRID = 'lightgray'
COLOUR_BACKGROUND = 'white'
FONT_FAMILY = "Microsoft YaHei, PingFang SC, Noto Sans CJK SC, Helvetica Neue, Arial, sans-serif"

# Continuous colour scales (heatmaps)
SEQUENTIAL_SCALE = [[0.0, '#E9F7F4'], [0.5, '#61BEA4'], [1.0, '#1B5E6B']]
DIVERGING_SCALE = [[0.0, '#D85A44'], [0.5, '#F7F7F7'], [1.0, '#2E92A2']]

# Default chart size (pixels) and font sizes
CHART_WIDTH = 860
CHART_HEIGHT = 460
TITLE_SIZE = 22
BODY_SIZE = 13

# =============================================================================
# Helpers: do not edit below this line
# =============================================================================

def series_colours(n):
    """Return n colours from chart_colours, cycling if n exceeds the palette length."""
    return [chart_colours[i % len(chart_colours)] for i in range(n)]

def hex_to_rgba(hex_colour, alpha):
    """Convert '#RRGGBB' to an 'rgba(r, g, b, alpha)' string for translucent fills."""
    r, g, b = (int(hex_colour[i:i + 2], 16) for i in (1, 3, 5))
    return f"rgba({r}, {g}, {b}, {alpha})"

def get_layout(**kwargs):
    """Return a styled Plotly layout. Pass any go.Layout kwargs to override defaults."""
    defaults = dict(
        colorway=chart_colours,
        autosize=False,
        width=CHART_WIDTH,
        height=CHART_HEIGHT,
        font=dict(family=FONT_FAMILY, size=BODY_SIZE, color=COLOUR_TEXT),
        title=dict(x=0.5, font={"size": TITLE_SIZE}),
        xaxis=dict(
            showgrid=False,
            gridcolor=COLOUR_GRID,
            showline=True,
            linecolor='black',
            automargin=True,
        ),
        yaxis=dict(
            showgrid=True,
            gridcolor=COLOUR_GRID,
            showline=True,
            linecolor='black',
            automargin=True,
        ),
        legend=dict(x=1, y=1, bgcolor="rgba(255, 255, 255, 0.95)"),
        margin=dict(l=60, r=50, b=60, t=75, pad=2),
        showlegend=True,
        paper_bgcolor=COLOUR_BACKGROUND,
        plot_bgcolor=COLOUR_BACKGROUND,
        hoverlabel=dict(
            font=dict(family=FONT_FAMILY, size=12, color=COLOUR_TEXT),
            bgcolor="white",
            bordercolor=COLOUR_TEXT,
        ),
    )
    layout = go.Layout(**defaults)
    layout.update(**kwargs)
    return layout

def add_created_at_annotation(fig, *, offset_px=52, bottom_margin_px=95):
    """Add a 'Chart created: YYYY-MM-DD' annotation to the bottom-right of the chart."""
    chart_created_at_str = datetime.now().strftime("%Y-%m-%d")
    fig.update_layout(margin=dict(b=max(fig.layout.margin.b or 0, bottom_margin_px)))
    fig.add_annotation(
        text=f"Chart created: {chart_created_at_str} | FindAny v0.2.0 Benchmark",
        xref="paper", yref="paper",
        x=1, y=0,
        yshift=-offset_px,
        xanchor="right", yanchor="top",
        showarrow=False,
        font=dict(size=11, color=COLOUR_MUTED),
    )


def build_query_latency_chart(out_path: Path) -> None:
    """Grouped bar chart of P95 query latency across 25k / 100k / 300k datasets."""
    queries = [
        "英文关键词<br>report",
        "拼音全拼<br>hetong",
        "拼音首字母<br>jsjwl",
        "多关键词组合<br>2026 合同 pdf",
        "高级语法筛选<br>ext:pdf >1m -缓存",
    ]
    series_data = [
        ("2.5 万文件", [5.83, 8.66, 18.89, 19.27, 8.03]),
        ("10 万文件", [7.17, 9.52, 23.89, 31.17, 26.86]),
        ("30 万文件", [8.96, 12.01, 29.34, 36.22, 76.44]),
    ]

    fig = go.Figure(layout=get_layout(
        title=dict(
            text="不同文件规模下的查询延迟对比（P95，越低越好）",
            x=0.5,
            y=0.95,
            font={"size": TITLE_SIZE},
        ),
        barmode="group",
        bargap=0.22,
        bargroupgap=0.08,
        legend=dict(
            orientation="h",
            yanchor="bottom",
            y=1.02,
            xanchor="right",
            x=1,
            bgcolor="rgba(255, 255, 255, 0.95)",
        ),
        margin=dict(l=65, r=40, t=90, b=95),
    ))

    colours = series_colours(len(series_data))
    for idx, ((label, values), colour) in enumerate(zip(series_data, colours)):
        # 30 万文件的高级语法柱高 76.4 ms，紧贴 80 ms 目标线，将数值放柱内避免与虚线重叠
        if idx == 2:
            positions = ["outside", "outside", "outside", "outside", "inside"]
            text_colours = [COLOUR_TEXT, COLOUR_TEXT, COLOUR_TEXT, COLOUR_TEXT, "white"]
        else:
            positions = "outside"
            text_colours = COLOUR_TEXT

        fig.add_trace(go.Bar(
            x=queries,
            y=values,
            name=label,
            marker_color=colour,
            text=values,
            textposition=positions,
            insidetextanchor="end",
            texttemplate="%{y:.1f}",
            textfont=dict(size=11, color=text_colours),
            cliponaxis=False,
            hovertemplate="<b>" + label + "</b><br>查询: %{x}<br>P95: %{y:.1f} ms<extra></extra>",
        ))

    # 10 万文件 P95 目标参考线（80 ms）
    fig.add_shape(
        type="line",
        xref="paper", x0=0, x1=1,
        yref="y", y0=80, y1=80,
        line=dict(color=COLOUR_MUTED, width=1.5, dash="dash"),
        layer="below",
    )
    fig.add_annotation(
        xref="paper", x=0.01,
        yref="y", y=80,
        yshift=12,
        text="10 万文件 P95 目标上限：80 ms（30 万文件仍全部低于此线）",
        showarrow=False,
        xanchor="left",
        font=dict(size=11, color=COLOUR_TOTAL),
    )

    fig.update_layout(
        xaxis_title="",
        yaxis_title="查询延迟 P95（ms）",
        yaxis=dict(range=[0, 96], dtick=20),
    )
    add_created_at_annotation(fig, offset_px=62, bottom_margin_px=100)
    fig.write_image(str(out_path), scale=2)
    print(f"Saved: {out_path}")


def build_ingest_throughput_chart(out_path: Path) -> None:
    """Bar + Line combo chart for full indexing time vs throughput."""
    scales = ["2.5 万文件", "10 万文件", "30 万文件"]
    ingest_sec = [0.40346, 3.27526, 17.20405]
    throughput = [61964, 30532, 17438]

    fig = make_subplots(specs=[[{"secondary_y": True}]])
    fig.update_layout(get_layout(
        title=dict(
            text="本地索引全量入库耗时与写入吞吐",
            x=0.5,
            y=0.95,
            font={"size": TITLE_SIZE},
        ),
        legend=dict(
            orientation="h",
            yanchor="bottom",
            y=1.02,
            xanchor="right",
            x=1,
            bgcolor="rgba(255, 255, 255, 0.95)",
        ),
        margin=dict(l=65, r=85, t=90, b=90),
    ))

    fig.add_trace(go.Bar(
        x=scales,
        y=ingest_sec,
        name="全量入库耗时（秒）",
        marker_color=chart_colours[0],
        width=0.40,
        text=ingest_sec,
        textposition="outside",
        texttemplate="%{y:.1f} s",
        textfont=dict(size=12, color=COLOUR_TEXT),
        cliponaxis=False,
        hovertemplate="规模: %{x}<br>耗时: %{y:.2f} s<extra></extra>",
    ), secondary_y=False)

    fig.add_trace(go.Scatter(
        x=scales,
        y=throughput,
        name="写入吞吐（条/秒）",
        mode="lines+markers",
        marker=dict(size=10, color=chart_colours[2], line=dict(color="white", width=2)),
        line=dict(width=2.5, color=chart_colours[2]),
        cliponaxis=False,
        hovertemplate="规模: %{x}<br>吞吐: %{y:,} 条/秒<extra></extra>",
    ), secondary_y=True)

    # 带半透明白底的直接数值标注，确保跨越柱体时依然清晰可读
    for scale_label, val in zip(scales, throughput):
        fig.add_annotation(
            x=scale_label,
            y=val,
            yref="y2",
            yshift=18,
            text=f"<b>{val:,}</b>",
            showarrow=False,
            font=dict(size=12, color=chart_colours[2]),
            bgcolor="rgba(255, 255, 255, 0.88)",
            borderpad=3,
        )

    fig.update_xaxes(title_text="")
    fig.update_yaxes(
        title_text="全量入库耗时（秒）",
        range=[0, 21],
        dtick=5,
        showgrid=True,
        gridcolor=COLOUR_GRID,
        showline=True,
        linecolor="black",
        secondary_y=False,
    )
    fig.update_yaxes(
        title_text="写入吞吐（条/秒）",
        range=[0, 84000],
        dtick=20000,
        showgrid=False,
        showline=True,
        linecolor="black",
        tickformat=",.0f",
        secondary_y=True,
    )
    add_created_at_annotation(fig, offset_px=52, bottom_margin_px=95)
    fig.write_image(str(out_path), scale=2)
    print(f"Saved: {out_path}")


def main() -> None:
    out_dir = Path(__file__).resolve().parent.parent / "assets" / "benchmark"
    out_dir.mkdir(parents=True, exist_ok=True)
    build_query_latency_chart(out_dir / "query-latency-p95.png")
    build_ingest_throughput_chart(out_dir / "ingest-throughput.png")


if __name__ == "__main__":
    main()
