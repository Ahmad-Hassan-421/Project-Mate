FROM python:3.12-slim

ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
    xvfb x11vnc novnc websockify curl git bash ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /sandbox
RUN pip install --no-cache-dir playwright fastapi uvicorn websockets \
    && playwright install chromium

COPY worker.py /sandbox/worker.py

EXPOSE 6080 8090
CMD ["sh", "-c", "Xvfb :99 -screen 0 1280x800x24 & x11vnc -display :99 -forever -nopw -rfbport 5900 & websockify --web=/usr/share/novnc/ 6080 localhost:5900 & uvicorn worker:app --host 0.0.0.0 --port 8090"]
