"""Workflow history vs collected records, per workflow (history minus collected), grouped by example run.

Usage: python3 plot_history_audit.py [csv-folder] [output-without-extension]
Reads the per-workflow CSVs written by WorkflowHistoryAudit (ant history-audit-compare); writes SVG and PNG."""
import csv, glob, os, sys
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

SRC = sys.argv[1] if len(sys.argv) > 1 else os.path.dirname(os.path.abspath(__file__))
OUT = sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../../images/workflow-history-evidence")
ORDER = [("P1_Tutorial_BuildAndRun", "Tutorial\nloop"),
         ("P1_P2_P3_P4_Fork_Join_Workflow_BuildAndRun", "Fork/Join"),
         ("FinancialSystem_P1_P5_Compensation_BuildAndRun", "Compensation\nsignal, v002"),
         ("Dual_Sleeping_Barber_BuildAndRun", "Barber stream\nrefusals, reroutes"),
         ("Stroke_Code_With_Emergency_Department", "Stroke + ED\n3 versions, 12 hosts"),
         ("Payment_Priority_Test_BuildAndRun", "Payments\nREST, 503s"),
         ("Dining_Philosophers_BuildAndRun", "Dining\nclosed net")]

rows = []
for f in glob.glob(os.path.join(SRC, "*.csv")):
    with open(f, newline="") as h:
        rows += list(csv.DictReader(h))
groups = []
for run, label in ORDER:
    g = sorted([r for r in rows if r["run"] == run], key=lambda r: int(r["workflow"]))
    if g: groups.append((label, g))
n_all = sum(len(g) for _, g in groups)
plotted = [[r for r in g if int(r["collected_events"]) + int(r["history_events"]) > 0] for _, g in groups]
empty = n_all - sum(len(p) for p in plotted)
tot_c = sum(int(r["collected_events"]) for _, g in groups for r in g)
tot_h = sum(int(r["history_events"]) for _, g in groups for r in g)
tot_calls = sum(int(r["collected_calls"]) for _, g in groups for r in g)
missing = sum(int(r["missing_events"]) + int(r["missing_calls"]) for _, g in groups for r in g)

INK, INK2, GRID, AXIS = "#191919", "#666666", "#e7e7e7", "#c2c2c2"
BLUE, ORANGE, BAND, BANDINK = "#257de0", "#f47230", "#fbeae8", "#b4452a"
plt.rcParams.update({"font.family": "DejaVu Sans", "font.size": 9, "axes.edgecolor": AXIS, "axes.labelcolor": INK2,
                     "xtick.color": INK2, "ytick.color": INK2, "svg.fonttype": "none"})
fig, (ax1, ax2) = plt.subplots(2, 1, figsize=(10, 5.8), sharex=True, gridspec_kw={"height_ratios": [1.25, 1], "hspace": 0.3})
fig.subplots_adjust(top=0.77, bottom=0.17, left=0.09, right=0.98)

GAP, MINW = 4, 16   # a small example still gets room for its label
xs, centres, bounds, x = [], [], [], 0
for p in plotted:
    width = max(len(p), MINW)
    start = x + (width - len(p)) / 2
    xs.append([start + i for i in range(len(p))])
    centres.append(x + (width - 1) / 2)
    bounds.append((x - 0.5, x + width - 0.5))
    x += width + GAP
xmax = x - GAP

def panel(ax, key_c, key_h, ylim, title, unit):
    ax.axhspan(ylim[0], 0, color=BAND, lw=0, zorder=0)
    ax.axhline(0, color=INK2, lw=1, zorder=1)
    same_x, same_y, more_x, more_y, below = [], [], [], [], 0
    for xx, p in zip(xs, plotted):
        for xi, r in zip(xx, p):
            d = int(r[key_h]) - int(r[key_c])
            if d < 0: below += 1
            if d == 0: same_x.append(xi); same_y.append(d)
            else: more_x.append(xi); more_y.append(d)
    ax.scatter(same_x, same_y, s=22, c=BLUE, edgecolors="white", linewidths=0.6, zorder=3,
               label=f"history identical to collected ({len(same_x)})")
    if more_x:
        ax.scatter(more_x, more_y, s=30, c=ORANGE, marker="^", edgecolors="white", linewidths=0.6, zorder=3,
                   label=f"history has more: the fork's own record ({len(more_x)})")
    for lo, hi in bounds[1:]:
        ax.axvline(lo - GAP / 2, color=GRID, lw=0.8, zorder=0)
    ax.set_ylim(*ylim); ax.set_xlim(-GAP / 2, xmax + GAP / 2)
    ax.set_yticks(list(range(int(ylim[0]) + 1, int(ylim[1]) + 1)))
    ax.grid(axis="y", color=GRID, lw=0.6, zorder=0)
    for s in ("top", "right"): ax.spines[s].set_visible(False)
    ax.set_ylabel(f"{unit}: history\nminus collected", fontsize=8.5)
    ax.set_title(title, loc="left", color=INK, fontsize=10.5, fontweight="bold", pad=6)
    ax.text(xmax + GAP / 2 - 1, ylim[0] + 0.35, f"a lost record would put a workflow below the line: {below} workflows here",
            color=BANDINK, fontsize=8.5, ha="right", va="bottom", zorder=4)
    return below

b1 = panel(ax1, "collected_events", "history_events", (-3, 6), "a  Transition events", "Events")
ax1.tick_params(axis="x", length=0)
ax1.legend(loc="upper left", frameon=False, fontsize=8, labelcolor=INK, ncol=2, handletextpad=0.3, columnspacing=1.5)
b2 = panel(ax2, "collected_calls", "history_calls", (-3, 3), "b  Service calls", "Calls")
ax2.set_xticks(centres)
ax2.set_xticklabels([f"{label}\n({len(p)})" for (label, _), p in zip(groups, plotted)], fontsize=8, color=INK, linespacing=1.25)
ax2.tick_params(axis="x", length=0, pad=6)

fig.suptitle("No workflow's history lost a collected record", x=0.09, ha="left", y=0.985, color=INK, fontsize=12, fontweight="bold")
fig.text(0.09, 0.935, f"{n_all} workflows in {len(groups)} example runs; {missing} collected records missing. "
         f"Collected: {tot_c:,} events and {tot_calls:,} service calls; the histories hold {tot_h:,} events.\n"
         f"One point per workflow, grouped by example (plotted workflows in brackets).\n{empty} workflow numbers with no record "
         f"on either side (unused compensation slots) are not plotted.",
         color=INK2, fontsize=8.5, ha="left", va="top", linespacing=1.4)
fig.text(0.09, 0.02, "Source: WorkflowHistoryAudit per-workflow CSVs, one run of each example.", color=INK2, fontsize=7.5, ha="left")
for ext in ("svg", "png"):
    fig.savefig(f"{OUT}.{ext}", dpi=200, facecolor="white")
print(f"workflows={n_all} plotted={n_all-empty} empty={empty} collected={tot_c} calls={tot_calls} history={tot_h} missing={missing} below={b1}/{b2}")
