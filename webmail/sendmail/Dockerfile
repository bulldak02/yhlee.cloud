FROM rockylinux:9

RUN dnf install -y epel-release && \
    /usr/bin/crb enable && \
    dnf install -y sendmail sendmail-cf sendmail-milter opendkim opendkim-tools \
      procmail rsyslog m4 make openssl procps-ng && \
    dnf clean all && \
    mkdir -p /etc/pki/tls/certs /etc/pki/tls/private /etc/opendkim/keys /run/opendkim /var/log/mail /var/spool/lmtp /var/spool/mqueue /var/spool/clientmqueue && \
    chmod 700 /var/spool/mqueue && \
    openssl req -new -x509 -days 3650 -nodes \
      -subj "/CN=mail.yhlee.cloud" \
      -out /etc/pki/tls/certs/sendmail.pem \
      -keyout /etc/pki/tls/private/sendmail.key && \
    chmod 600 /etc/pki/tls/certs/sendmail.pem /etc/pki/tls/private/sendmail.key

COPY sendmail.mc /etc/mail/sendmail.mc
COPY access /etc/mail/access
COPY opendkim.conf /etc/opendkim.conf
COPY key.table /etc/opendkim/key.table
COPY signing.table /etc/opendkim/signing.table
COPY trusted.hosts /etc/opendkim/trusted.hosts
COPY rsyslog.conf /etc/rsyslog.conf
COPY entry.sh /usr/local/bin/entry.sh

RUN chmod +x /usr/local/bin/entry.sh && \
    grep -qx 'yhlee.cloud' /etc/mail/local-host-names || echo 'yhlee.cloud' >> /etc/mail/local-host-names && \
    grep -qx 'mail.yhlee.cloud' /etc/mail/local-host-names || echo 'mail.yhlee.cloud' >> /etc/mail/local-host-names && \
    makemap hash /etc/mail/access.db < /etc/mail/access && \
    cd /etc/mail && m4 sendmail.mc > sendmail.cf && \
    chown -R opendkim:opendkim /etc/opendkim /run/opendkim

EXPOSE 25

CMD ["/usr/local/bin/entry.sh"]
