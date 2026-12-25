"""Writes the Grafana dashboard. Edit this file, run it, commit both."""
import json
from pathlib import Path

GOOD, WARN, CRIT, INK, BLUE = "#0aac23", "#fbb315", "#dc3c3d", "#898781", "#2a78d6"
# records_lag reads 0 during real backlogs; records_lag_max does not.
QUEUE = "max(kafka_consumer_fetch_manager_records_lag_max >= 0) or vector(0)"
panels = []


def panel(title, kind, x, y, w, h, queries, unit="short", colors=None, desc="", decimals=None):
    overrides = [{"matcher": {"id": "byName", "options": n},
                  "properties": [{"id": "color", "value": {"mode": "fixed", "fixedColor": c}}]} for n, c in (colors or {}).items()]
    defaults = {"unit": unit, "min": 0, "color": {"mode": "fixed", "fixedColor": BLUE}}
    if decimals is not None:
        defaults["decimals"] = decimals
    if kind == "timeseries":
        defaults["custom"] = {"lineWidth": 2, "fillOpacity": 0, "showPoints": "never"}
        options = {"legend": {"displayMode": "list", "placement": "bottom", "showLegend": len(queries) > 1 or "{{" in queries[0][1]},
                   "tooltip": {"mode": "multi"}}
    else:
        options = {"colorMode": "none", "graphMode": "none", "reduceOptions": {"calcs": ["lastNotNull"]}}
    panels.append({"id": len(panels) + 1, "title": title, "type": kind, "description": desc,
                   "gridPos": {"x": x, "y": y, "w": w, "h": h}, "datasource": {"uid": "prom", "type": "prometheus"},
                   "fieldConfig": {"defaults": defaults, "overrides": overrides}, "options": options,
                   "targets": [{"refId": chr(65 + i), "expr": e, "legendFormat": l} for i, (e, l) in enumerate(queries)]})


def quantile(q):
    return f"histogram_quantile({q}, sum by (le) (rate(fraud_decision_latency_seconds_bucket[30s])))"


rate = "sum(rate(fraud_decisions_total[30s]))"
panel("Decisions per second", "stat", 0, 0, 6, 4, [(rate, "")], decimals=0)
panel("Slowest 1% (p99)", "stat", 6, 0, 6, 4, [(quantile(0.99), "")], "s", desc="Payment accepted by Kafka to decision committed")
panel("Largest queue", "stat", 12, 0, 6, 4, [(QUEUE, "")], desc="Most payments waiting in one Kafka partition, last 30 seconds")
panel("Services running", "stat", 18, 0, 6, 4, [('count(count_over_time(up{job="decision-service"}[15s]) > 0 and up == 1) or vector(0)', "")])
stopped = {"Review": WARN, "Block": CRIT}
panel("Approved per second", "timeseries", 0, 4, 12, 8, [('sum(rate(fraud_decisions_total{outcome="APPROVE"}[30s]))', "Approve")], "ops", {"Approve": GOOD})
panel("Stopped per second", "timeseries", 12, 4, 12, 8,
      [(f'sum(rate(fraud_decisions_total{{outcome="{n.upper()}"}}[30s]))', n) for n in stopped], "ops", stopped)
panel("Time to decision", "timeseries", 0, 12, 12, 8, [(quantile(0.5), "Median"), (quantile(0.99), "p99")], "s", {"Median": INK, "p99": BLUE})
panel("Largest queue in one Kafka partition", "timeseries", 12, 12, 12, 8, [(QUEUE, "Waiting")])
panel("Messages that were not a new payment", "timeseries", 0, 20, 24, 7,
      [("sum(rate(fraud_payments_duplicate_total[30s]))", "Harmless retry"),
       ("sum(rate(fraud_payments_conflict_total[30s]))", "Same ID, different contents"),
       ("sum(rate(fraud_payments_rejected_total[30s]))", "Unreadable")], "ops",
      {"Harmless retry": INK, "Same ID, different contents": CRIT, "Unreadable": BLUE})
out = Path(__file__).parent / "grafana/dashboards/fraud.json"
out.write_text(json.dumps({"uid": "fraud", "title": "Payment decisions", "schemaVersion": 41, "refresh": "5s",
                           "time": {"from": "now-15m", "to": "now"}, "panels": panels}, indent=1))
