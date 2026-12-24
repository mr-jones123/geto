#!/usr/bin/env python3
"""Streams the AndroidControl test split and writes the d1 navigator eval fixture.

The accessibility trees only exist in the GCS TFRecords, so this reads the gzip
stream over HTTPS, decodes the tf.train.Example and android_env wire formats directly,
and stops once every quota is full.

    python3 tools/android_control_export.py [out.jsonl]
"""

from dataclasses import dataclass, field
import json
import os
import struct
import sys
import urllib.request
import zlib

BASE = "https://storage.googleapis.com/gresearch/android_control/"
SHARD_COUNT = 20
HTTP_TIMEOUT = 30.0
READ_CHUNK = 1 << 20
TAP_KINDS = ("click", "long_press")

QUOTAS = {
    "click": 60,
    "scroll": 18,
    "input_text": 8,
    "navigate_back": 8,
    "open_app": 2,
    "wait": 4,
}

ACTION_FIELDS = {
    "click": (("x", "x"), ("y", "y")),
    "long_press": (("x", "x"), ("y", "y")),
    "scroll": (("direction", "direction"),),
    "input_text": (("text", "text"),),
    "open_app": (("app_name", "app"),),
    "navigate_back": (),
    "navigate_home": (),
    "wait": (),
}

TEXT_FIELDS = {
    3: "class_name",
    4: "desc",
    5: "hint",
    6: "pkg",
    7: "text",
    10: "view_id",
    31: "tooltip",
}
BOOL_FIELDS = {
    14: "clickable",
    15: "editable",
    16: "enabled",
    18: "focused",
    19: "long_clickable",
    21: "scrollable",
    23: "visible",
}
NODE_ATTRS = {
    1: "id",
    2: "b",
    **{field: name for field, name in TEXT_FIELDS.items()},
    **{field: name for field, name in BOOL_FIELDS.items()},
    25: "children",
}
FIELD_KINDS = {
    2: "rect",
    **{field: "text" for field in TEXT_FIELDS},
    **{field: "bool" for field in BOOL_FIELDS},
    25: "children",
}


@dataclass
class WireNode:
    id: int = 0
    b: tuple[int, int, int, int] = (0, 0, 0, 0)
    class_name: str = ""
    role: str = ""
    desc: str = ""
    hint: str = ""
    tooltip: str = ""
    view_id: str = ""
    pkg: str = ""
    text: str = ""
    clickable: bool = False
    editable: bool = False
    enabled: bool = False
    focused: bool = False
    long_clickable: bool = False
    scrollable: bool = False
    visible: bool = False
    children: tuple[int, ...] = ()


@dataclass
class Window:
    type: int = 0
    nodes: tuple[WireNode, ...] = ()


@dataclass
class ScreenSize:
    w: int
    h: int


@dataclass
class RowJob:
    episode: int
    step: int
    raw: dict[str, object]
    kind: str


@dataclass
class BuildJob:
    episode: int
    step: int
    w: int
    h: int
    action: dict[str, object]


def signed32(value):
    value &= 0xFFFFFFFF
    return value - (1 << 32) if value >= (1 << 31) else value


class Wire:
    """Decodes the protobuf wire formats of tf.train.Example and android_env."""

    def varint(self, data, i):
        shift = 0
        out = 0
        while True:
            b = data[i]
            i += 1
            out |= (b & 0x7F) << shift
            if b < 0x80:
                return out, i
            shift += 7

    def fields(self, data):
        i = 0
        n = len(data)
        while i < n:
            key, i = self.varint(data, i)
            field_id, wire = key >> 3, key & 7
            if wire == 0:
                value, i = self.varint(data, i)
            elif wire == 2:
                length, i = self.varint(data, i)
                value = data[i:i + length]
                i += length
            else:
                width = 8 if wire == 1 else 4
                value = data[i:i + width]
                i += width
            yield field_id, wire, value

    def packed_varints(self, value):
        out = []
        i = 0
        while i < len(value):
            v, i = self.varint(value, i)
            out.append(v)
        return tuple(out)

    def decode_bytes_list(self, data):
        return [bytes(v) for field_id, _, v in self.fields(data) if field_id == 1]

    def decode_int64_list(self, data):
        values = []
        for field_id, _, value in self.fields(data):
            if field_id == 1:
                values.extend([value] if isinstance(value, int) else self.packed_varints(value))
        return values

    def decode_feature(self, data):
        parsers = {1: self.decode_bytes_list, 3: self.decode_int64_list}
        for field_id, _, value in self.fields(data):
            parser = parsers.get(field_id)
            if parser is not None:
                return parser(value)
        return []

    def decode_entry(self, entry):
        key = ""
        vals = []
        for field_id, _, value in self.fields(entry):
            if field_id == 1:
                key = bytes(value).decode("utf-8", "replace")
            elif field_id == 2:
                vals = self.decode_feature(value)
        return key, vals

    def decode_features(self, data):
        out = {}
        for field_id, _, entry in self.fields(data):
            if field_id == 1:
                key, vals = self.decode_entry(entry)
                out[key] = vals
        return out

    def decode_example(self, data):
        features = {}
        for field_id, _, value in self.fields(data):
            if field_id == 1:
                features.update(self.decode_features(value))
        return features

    def parse_rect(self, data):
        rect = [0, 0, 0, 0]
        for field_id, _, value in self.fields(data):
            if 1 <= field_id <= 4:
                rect[field_id - 1] = signed32(value)
        return tuple(rect)

    def parse_children(self, value):
        return self.packed_varints(value) if isinstance(value, (bytes, bytearray)) else (value,)

    def convert(self, field_id, value):
        table = {
            "text": lambda v: bytes(v).decode("utf-8", "replace"),
            "bool": bool,
            "rect": self.parse_rect,
            "children": self.parse_children,
            "raw": lambda v: v,
        }
        return table[FIELD_KINDS.get(field_id, "raw")](value)

    def parse_node(self, data):
        node = WireNode()
        for field_id, _, value in self.fields(data):
            attr = NODE_ATTRS.get(field_id)
            if attr is not None:
                setattr(node, attr, self.convert(field_id, value))
        node.role = node.class_name.rsplit(".", 1)[-1]
        return node

    def parse_tree(self, data):
        return tuple(self.parse_node(value) for field_id, _, value in self.fields(data) if field_id == 1)

    def parse_window(self, data):
        window = Window()
        for field_id, _, value in self.fields(data):
            if field_id == 6:
                window.type = value
            elif field_id == 11:
                window.nodes = self.parse_tree(value)
        return window

    def parse_forest(self, data):
        return tuple(self.parse_window(value) for field_id, _, value in self.fields(data) if field_id == 1)


@dataclass
class Exporter:
    base: str = BASE
    shard_count: int = SHARD_COUNT
    timeout: float = HTTP_TIMEOUT
    wire: Wire = field(default_factory=Wire)

    def stream_examples(self, url):
        response = urllib.request.urlopen(url, timeout=self.timeout)
        decompressor = zlib.decompressobj(31)
        buffer = bytearray()
        while True:
            raw = response.read(READ_CHUNK)
            if not raw:
                return
            buffer.extend(decompressor.decompress(raw))
            while len(buffer) >= 16:
                length = struct.unpack("<Q", buffer[:8])[0]
                if len(buffer) < 16 + length:
                    break
                payload = bytes(buffer[12:12 + length])
                del buffer[:16 + length]
                yield self.wire.decode_example(payload)

    def int_values(self, feature):
        return [v for v in feature if isinstance(v, int)]

    def bytes_values(self, feature):
        return [bytes(v) for v in feature]

    def walk_node(self, node_id, by_id, seen, ordered):
        if node_id in seen or node_id not in by_id:
            return
        seen.add(node_id)
        node = by_id[node_id]
        ordered.append(node)
        for child in node.children:
            self.walk_node(child, by_id, seen, ordered)

    def flatten_window(self, window):
        by_id = {n.id: n for n in window.nodes}
        seen = set()
        ordered = []
        for root_id in [n.id for n in window.nodes if n.id == 0]:
            self.walk_node(root_id, by_id, seen, ordered)
        ordered.extend(n for n in window.nodes if n.id not in seen)
        return ordered

    def pick_app(self, windows):
        ordered = sorted(windows, key=lambda w: w.type != 1)
        return next((n.pkg for w in ordered for n in w.nodes if n.pkg), "")

    def keep_node(self, node):
        left, top, right, bottom = node.b
        interactive = any((node.visible, node.clickable, node.long_clickable, node.scrollable, node.editable))
        labeled = any((node.text.strip(), node.desc.strip()))
        return min(right - left, bottom - top) > 0 and any((interactive, labeled))

    def row_node(self, node):
        return {
            "id": node.id,
            "role": node.role,
            "text": node.text,
            "desc": node.desc or node.hint or node.tooltip,
            "viewId": node.view_id.rsplit("/", 1)[-1],
            "b": list(node.b),
            "clickable": node.clickable,
            "longClickable": node.long_clickable,
            "scrollable": node.scrollable,
            "editable": node.editable,
            "enabled": node.enabled,
            "focused": node.focused,
        }

    def screen_nodes(self, windows):
        kept = [
            self.row_node(node)
            for window in windows
            for node in self.flatten_window(window)
            if self.keep_node(node)
        ]
        app = self.pick_app(windows)
        return app, kept

    def normalize_action(self, raw):
        kind = raw.get("action_type")
        if kind not in ACTION_FIELDS:
            return None
        pairs = ACTION_FIELDS[kind]
        for src, _ in pairs:
            if src not in raw:
                return None
        action = {"type": kind}
        for src, dst in pairs:
            action[dst] = raw[src]
        return action

    def text_at(self, example, key, index):
        values = self.bytes_values(example.get(key, []))
        return b"".join(values[index:index + 1]).decode("utf-8", "replace")

    def screen_size(self, example, step):
        widths = self.int_values(example.get("screenshot_widths", []))
        heights = self.int_values(example.get("screenshot_heights", []))
        if step >= min(
            len(widths),
            len(heights),
        ):
            return None
        if not widths[step] or not heights[step]:
            return None
        return ScreenSize(widths[step], heights[step])

    def build_row(self, example, job):
        trees = self.bytes_values(example["accessibility_trees"])
        app, nodes = self.screen_nodes(self.wire.parse_forest(trees[job.step]))
        return {
            "episode": job.episode,
            "step": job.step,
            "w": job.w,
            "h": job.h,
            "app": app,
            "instruction": self.text_at(example, "step_instructions", job.step),
            "goal": self.text_at(example, "goal", 0),
            "action": job.action,
            "nodes": nodes,
        }

    def tap_ok(self, kind, action, size):
        if kind not in TAP_KINDS:
            return True
        x, y = action.get("x"), action.get("y")
        return all((isinstance(x, int), isinstance(y, int), 0 <= x < size.w, 0 <= y < size.h))

    def make_row(self, example, job):
        action = self.normalize_action(job.raw)
        dims = self.screen_size(example, job.step)
        if action is None or dims is None:
            return None
        if not self.tap_ok(job.kind, action, dims):
            return None
        full = BuildJob(job.episode, job.step, dims.w, dims.h, action)
        row = self.build_row(example, full)
        return row if row and row["nodes"] else None

    def next_rows(self, example, test_ids, counts):
        episode = next(iter(self.int_values(example.get("episode_id", []))), None)
        if episode not in test_ids:
            return []
        rows = []
        for step, raw in enumerate(self.bytes_values(example["actions"])):
            action = json.loads(raw)
            kind = action.get("action_type")
            if counts.get(kind, 0) >= QUOTAS.get(kind, 0):
                continue
            row = self.make_row(example, RowJob(episode, step, action, kind))
            if row is not None:
                counts[kind] += 1
                rows.append(row)
        return rows

    def load_test_ids(self):
        split = json.load(urllib.request.urlopen(self.base + "splits.json", timeout=self.timeout))
        return set(split["test"])

    def shard_url(self, shard):
        return f"{self.base}android_control-{shard:05d}-of-{self.shard_count:05d}"

    def all_done(self, counts):
        return all(counts[k] == QUOTAS[k] for k in QUOTAS)

    def collect(self, out_path):
        test_ids = self.load_test_ids()
        counts = {k: 0 for k in QUOTAS}
        rows = []
        for shard in range(self.shard_count):
            if self.all_done(counts):
                break
            print(f"shard {shard}", flush=True)
            for example in self.stream_examples(self.shard_url(shard)):
                for row in self.next_rows(example, test_ids, counts):
                    rows.append(row)
                    print(f"  row {len(rows)} episode={row['episode']} {row['action']['type']}", flush=True)
                if self.all_done(counts):
                    break
        self.write_rows(rows, out_path)
        return rows

    def write_rows(self, rows, out_path):
        parent = os.path.dirname(out_path)
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(out_path, "w") as out:
            for row in rows:
                out.write(json.dumps(row, separators=(",", ":"), allow_nan=False) + "\n")

    def type_counts(self, rows):
        counts = {}
        for row in rows:
            kind = row["action"]["type"]
            counts[kind] = counts.get(kind, 0) + 1
        return counts

    def tap_stats(self, rows):
        taps = [row for row in rows if row["action"]["type"] in TAP_KINDS]
        in_screen = sum(
            1
            for row in taps
            if row["action"]["x"] <= row["w"] and row["action"]["y"] <= row["h"]
        )
        hit = sum(
            1
            for row in taps
            if any(
                node["b"][0] <= row["action"]["x"] < node["b"][2]
                and node["b"][1] <= row["action"]["y"] < node["b"][3]
                for node in row["nodes"]
            )
        )
        return len(taps), in_screen, hit

    def report(self, rows, out_path):
        counts = self.type_counts(rows)
        taps, in_screen, hit = self.tap_stats(rows)
        sizes = sorted(len(row["nodes"]) for row in rows)
        median = sizes[len(sizes) // 2]
        share = 100 * hit / taps
        print(f"rows={len(rows)} counts={counts}")
        print(f"tap points inside screen: {in_screen}/{taps}")
        print(f"tap points inside a node: {hit}/{taps} ({share:.1f}%)")
        print(f"nodes min={sizes[0]} median={median} max={sizes[-1]}")
        print(f"size={os.path.getsize(out_path)} bytes")


def main():
    out_path = sys.argv[1] if len(sys.argv) > 1 else "app/src/androidTest/assets/android_control_eval.jsonl"
    exporter = Exporter()
    rows = exporter.collect(out_path)
    exporter.report(rows, out_path)
    return 0 if len(rows) == sum(QUOTAS.values()) else 1


sys.exit(main())
