"""Turns text and pictures into vectors with RemoteCLIP, so the Java server can search pictures by description.

RemoteCLIP (Apache-2.0, https://github.com/ChenDelong1999/RemoteCLIP) is CLIP trained further on remote sensing
pictures. Similar text and pictures get similar vectors, so a picture can be searched for "orange life raft"
without training anything new.

Usage: python clip_server.py [--host 127.0.0.1] [--port 8090] [--model models/RemoteCLIP-ViT-B-32.pt]

It listens on 127.0.0.1 by default and has no sign-in: the Java server is its only caller. In Docker it listens on the
private network between the containers, and is not published to the host.

  GET  /health                          -> {"model": ..., "device": ..., "dimensions": 512}
  POST /text    {"texts": ["..."]}      -> {"vectors": [[...], ...]}   unit length
  POST /images  {"images": ["<PNG or JPEG as base64>", ...]} -> {"vectors": [[...], ...]}
"""

import argparse
import base64
import io
import json
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import open_clip
import torch
from PIL import Image

MAX_BODY = 64 * 1024 * 1024
MAX_ITEMS = 256
BATCH = 64


class Clip:
    def __init__(self, checkpoint: Path):
        self.device = "mps" if torch.backends.mps.is_available() else "cpu"
        model, _, preprocess = open_clip.create_model_and_transforms("ViT-B-32")
        # weights_only: a checkpoint is a pickle, and this keeps one from running code while it loads
        state = torch.load(checkpoint, map_location="cpu", weights_only=True)
        model.load_state_dict(state)
        self.model = model.to(self.device).eval()
        self.preprocess = preprocess
        self.tokenizer = open_clip.get_tokenizer("ViT-B-32")
        self.name = "RemoteCLIP " + checkpoint.stem.replace("RemoteCLIP-", "")
        self.lock = threading.Lock()

    @torch.no_grad()
    def text(self, texts):
        with self.lock:
            tokens = self.tokenizer(texts).to(self.device)
            return self._unit(self.model.encode_text(tokens))

    @torch.no_grad()
    def images(self, pictures):
        vectors = []
        with self.lock:
            for i in range(0, len(pictures), BATCH):
                batch = torch.stack([self.preprocess(p) for p in pictures[i:i + BATCH]]).to(self.device)
                vectors.extend(self._unit(self.model.encode_image(batch)))
        return vectors

    @staticmethod
    def _unit(v):
        v = v.float()
        v = v / v.norm(dim=-1, keepdim=True)
        return [[round(x, 5) for x in row] for row in v.cpu().tolist()]


def handler(clip: Clip):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == "/health":
                self._send(200, {"model": clip.name, "device": clip.device, "dimensions": 512})
            else:
                self._send(404, {"error": "Not found"})

        def do_POST(self):
            length = int(self.headers.get("Content-Length") or 0)
            if length <= 0 or length > MAX_BODY:
                self._send(413, {"error": "Body missing or larger than %d MB" % (MAX_BODY // 2**20)})
                return
            try:
                body = json.loads(self.rfile.read(length))
                if self.path == "/text":
                    items = body["texts"]
                    self._check(items, str)
                    self._send(200, {"vectors": clip.text(items)})
                elif self.path == "/images":
                    items = body["images"]
                    self._check(items, str)
                    pictures = [Image.open(io.BytesIO(base64.b64decode(b))).convert("RGB") for b in items]
                    self._send(200, {"vectors": clip.images(pictures)})
                else:
                    self._send(404, {"error": "Not found"})
            except (KeyError, ValueError, TypeError, OSError) as e:
                self._send(400, {"error": "Cannot read the request: %s" % e})

        @staticmethod
        def _check(items, kind):
            if not isinstance(items, list) or not items or len(items) > MAX_ITEMS or not all(isinstance(i, kind) for i in items):
                raise ValueError("expected a list of 1 to %d items" % MAX_ITEMS)

        def _send(self, status, payload):
            data = json.dumps(payload).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, fmt, *args):
            pass

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--host", default="127.0.0.1", help="address to listen on; keep it private")
    parser.add_argument("--port", type=int, default=8090)
    parser.add_argument("--model", type=Path, default=Path(__file__).parent / "models" / "RemoteCLIP-ViT-B-32.pt")
    args = parser.parse_args()
    if not args.model.exists():
        sys.exit("Model file not found: %s (see README.md in this folder)" % args.model)
    clip = Clip(args.model)
    server = ThreadingHTTPServer((args.host, args.port), handler(clip))
    print("%s on %s, listening on %s:%d" % (clip.name, clip.device, args.host, args.port), flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
