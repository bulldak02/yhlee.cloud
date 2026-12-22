FROM python:3.12-slim

RUN groupadd -g 12 mail 2>/dev/null || true && \
    groupadd -g 97 dovecotauth 2>/dev/null || true && \
    useradd -u 1000 -g 12 -G 97 -m -d /home/vmail -s /usr/sbin/nologin vmail 2>/dev/null || true

WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app/ /app/

RUN mkdir -p /shared/dovecot /home/vmail /var/mail && \
    chown -R 1000:12 /home/vmail /var/mail /app

ENV PYTHONDONTWRITEBYTECODE=1
USER vmail
EXPOSE 8082

CMD ["gunicorn", "--no-control-socket", "--workers", "1", "--threads", "24", "--timeout", "120", "--bind", "0.0.0.0:8082", "--access-logfile", "-", "--error-logfile", "-", "app:app"]
