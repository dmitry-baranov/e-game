FROM python:3.12-slim

WORKDIR /app
COPY pyproject.toml ./
COPY src ./src
COPY v1 ./v1
COPY v2 ./v2
COPY v3 ./v3
COPY v4 ./v4
RUN python -m pip install --no-cache-dir torch==2.15.0 --index-url https://download.pytorch.org/whl/cpu \
    && python -m pip install --no-cache-dir .

USER 65534
CMD ["econo-serve", "--host", "0.0.0.0", "--checkpoint", "/weights/model.pt"]
