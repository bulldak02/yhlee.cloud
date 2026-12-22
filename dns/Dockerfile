FROM rockylinux:9

RUN dnf install -y bind bind-utils && \
    dnf clean all && \
    mkdir -p /etc/named /var/named/data /var/named/dynamic /var/named/slaves /run/named && \
    chown -R root:named /etc/named /var/named && \
    chown -R named:named /var/named/data /var/named/dynamic /var/named/slaves /run/named && \
    chmod 770 /var/named /var/named/data /var/named/dynamic /var/named/slaves

COPY named.conf /etc/named.conf
COPY zones.conf /etc/named/zones.conf
COPY example.local.zone /var/named/example.local.zone
COPY 0.168.192.in-addr.arpa.zone /var/named/0.168.192.in-addr.arpa.zone
COPY entrypoint.sh /usr/local/bin/entrypoint.sh

RUN chmod +x /usr/local/bin/entrypoint.sh && \
    chown root:named /etc/named.conf /etc/named/zones.conf /var/named/example.local.zone /var/named/0.168.192.in-addr.arpa.zone && \
    chmod 640 /etc/named.conf /etc/named/zones.conf /var/named/example.local.zone /var/named/0.168.192.in-addr.arpa.zone

EXPOSE 53/tcp 53/udp

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD dig +short +time=2 +tries=1 @127.0.0.1 localhost A >/dev/null || exit 1

ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
