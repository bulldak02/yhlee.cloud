FROM alpine:3.20

RUN apk add --no-cache rspamd rspamd-client tzdata && \
    mkdir -p /var/lib/rspamd /run/rspamd /etc/rspamd/local.d && \
    chown -R rspamd:rspamd /var/lib/rspamd /run/rspamd

COPY local.d/ /etc/rspamd/local.d/

EXPOSE 11332 11334

CMD ["rspamd", "-f", "-u", "rspamd", "-g", "rspamd"]
