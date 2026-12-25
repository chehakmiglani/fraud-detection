FROM python:3.13.18-slim
RUN pip install --no-cache-dir numpy pandas confluent-kafka==2.16.2 && useradd --system app
WORKDIR /app
COPY ml/fraudml ./fraudml
COPY tools/live_traffic.py .
USER app
CMD ["python", "-u", "live_traffic.py"]
