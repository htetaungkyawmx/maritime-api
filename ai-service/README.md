# RemoteCLIP helper

A small local service that turns pictures and words into vectors with
[RemoteCLIP](https://github.com/ChenDelong1999/RemoteCLIP) (ViT-B-32, Apache-2.0), a CLIP model further trained on
remote-sensing pictures. The Java API calls it for search by description ("an orange life raft") or by example
pictures. Nothing is retrained: the model is used as it is (zero-shot).

It is optional. Without it the API still works and searches with its own rules and keywords.

## Set up (once)

```bash
python3 -m venv ai-service/.venv
ai-service/.venv/bin/pip install -r ai-service/requirements.txt
mkdir -p ai-service/models
curl -L -o ai-service/models/RemoteCLIP-ViT-B-32.pt \
  https://huggingface.co/chendelong/RemoteCLIP/resolve/main/RemoteCLIP-ViT-B-32.pt
```

The model file is 605 MB; its SHA-256 is
`60014e395d930a3f2963d1d89c8522bf4ad56775571e4356e866864789af85c4`. It is loaded with `weights_only=True`, so the
file cannot run code.

## Run

```bash
ai-service/.venv/bin/python -I ai-service/clip_server.py
```

It listens on 127.0.0.1:8090 only. It uses the Apple GPU (MPS) or CUDA when there is one, else the CPU.

| Call | Body | Answer |
|---|---|---|
| `GET /health` | | `{"model", "device", "dimensions": 512}` |
| `POST /text` | `{"texts": ["a ship", ...]}` | `{"vectors": [[...512 numbers], ...]}` |
| `POST /images` | `{"images": ["<base64 PNG or JPEG>", ...]}` | `{"vectors": [...]}` |

Vectors have length 1, so a dot product is the cosine similarity. At most 256 items and 64 MB per call.

The API finds it through `CLIP_URL` (default `http://127.0.0.1:8090`); `CLIP_ENABLED=false` turns it off.

## Measured

On a Sentinel-2 picture of the Singapore Strait (19 × 14 km, 10 m pixels, 80 ships found by the detector), each
search took about 7 s on an Apple laptop GPU for 1,163 squares. "a ship" confirmed 18 of the detector's ships and
added nothing else; "an oil spill" and "an orange life raft" found nothing, correctly: a life raft is far smaller than a
10 m pixel. On radar (Sentinel-1) pictures RemoteCLIP was unreliable, so radar searches use the rules instead.
