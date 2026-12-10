# The RemoteCLIP helper, on the CPU. The 605 MB model is not baked in: mount ai-service/models (see README.md).
FROM python:3.13-slim
RUN useradd --system --uid 10001 clip
WORKDIR /app
COPY requirements.txt .
# PyTorch's CPU build is a fraction of the size of the default one with CUDA
RUN pip install --no-cache-dir --index-url https://download.pytorch.org/whl/cpu torch==2.10.0 torchvision==0.25.0 \
    && pip install --no-cache-dir -r requirements.txt
COPY clip_server.py .
USER clip
EXPOSE 8090
CMD ["python", "-I", "clip_server.py", "--host", "0.0.0.0", "--model", "/app/models/RemoteCLIP-ViT-B-32.pt"]
