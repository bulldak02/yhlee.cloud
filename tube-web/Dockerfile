FROM python:3.12-slim

RUN useradd -r -u 1000 -m -s /usr/sbin/nologin appuser

WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app/ /app/

RUN mkdir -p /app/data /app/apk && \
    chown -R appuser:appuser /app/data /app

ENV PYTHONDONTWRITEBYTECODE=1
ENV PYTHONUNBUFFERED=1
USER appuser
EXPOSE 8090

CMD ["gunicorn", "--worker-tmp-dir", "/tmp", "--workers", "2", "--threads", "8", "--timeout", "120", "--bind", "0.0.0.0:8090", "--access-logfile", "-", "--error-logfile", "-", "app:app"]
