"""Train the recommender in Python and export it for the Android app.

usage:  python export_model.py path/to/coffee_drinks.csv [out.json]
Default output: ../android/app/src/main/assets/model.json

Same steps as the notebook: fixed-bound 0-1 scaling -> K-means (k=4, random_state=42).
The app ships the result (drinks + cluster labels + cluster centres) and does the
scaling, ranking and per-user taste profile on the phone."""
import json
import os
import sys

import numpy as np
import pandas as pd
from sklearn.cluster import KMeans

FEATURES = ["strength", "milk_pct", "foam_level", "acidity",
            "bitterness", "sweetness", "body", "caffeine_mg"]
FEATURE_LABELS = {"strength": "strength", "milk_pct": "milk", "foam_level": "foam",
                  "acidity": "acidity", "bitterness": "bitterness",
                  "sweetness": "sweetness", "body": "body", "caffeine_mg": "caffeine"}
# Must match BOUNDS in Recommender.kt
BOUNDS = {"strength": (1, 5), "milk_pct": (0, 100), "foam_level": (0, 5), "acidity": (1, 5),
          "bitterness": (1, 5), "sweetness": (1, 5), "body": (1, 5), "caffeine_mg": (0, 160)}
K = 4

csv = sys.argv[1]
out = sys.argv[2] if len(sys.argv) > 2 else os.path.join(
    os.path.dirname(os.path.abspath(__file__)), "..", "android", "app", "src", "main", "assets", "model.json")

drinks = pd.read_csv(csv)
assert drinks["name"].is_unique, "drink names must be unique"
assert not drinks[FEATURES].isnull().any().any(), "missing feature values"

scaled = pd.DataFrame({f: ((drinks[f].astype(float) - BOUNDS[f][0]) / (BOUNDS[f][1] - BOUNDS[f][0])).clip(0, 1)
                       for f in FEATURES})
km = KMeans(n_clusters=K, random_state=42, n_init=10).fit(scaled.values)
drinks["cluster"] = km.labels_


def label(c):
    dev = pd.Series(km.cluster_centers_[c], index=FEATURES) - scaled.mean()
    top = dev.abs().sort_values(ascending=False).index[:3]
    return ", ".join(f"{'high' if dev[f] > 0 else 'low'} {FEATURE_LABELS[f]}" for f in top)


payload = {
    "source": os.path.basename(csv),
    "labels": [label(c) for c in range(K)],
    "centers": km.cluster_centers_.tolist(),
    "drinks": [{
        "name": r["name"], "category": str(r["category"]), "temperature": str(r["temperature"]),
        "flavor_notes": "" if pd.isna(r.get("flavor_notes")) else str(r["flavor_notes"]),
        "cluster": int(r["cluster"]), "raw": [float(r[f]) for f in FEATURES],
    } for _, r in drinks.iterrows()],
}
os.makedirs(os.path.dirname(out), exist_ok=True)
with open(out, "w", encoding="utf-8") as fh:
    json.dump(payload, fh, indent=1)

print(f"Wrote {out}  ({len(drinks)} drinks, k={K})")
for c in range(K):
    print(f"Group {c} [{payload['labels'][c]}]: {', '.join(drinks.loc[drinks.cluster == c, 'name'])}")
