FROM python:3.12-slim

RUN apt-get update && apt-get install -y --no-install-recommends \
    git \
    nodejs \
    npm \
    curl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /workspace
COPY app/src/main/assets/termux_agent_server.py /usr/local/bin/termux_agent_server.py

ENV AI_COMPANY_HOST=0.0.0.0
ENV AI_COMPANY_PORT=8643
ENV AI_COMPANY_WORKSPACE=/workspace

EXPOSE 8643
CMD ["python3", "/usr/local/bin/termux_agent_server.py"]
