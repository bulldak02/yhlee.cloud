FROM rockylinux:9

RUN dnf install -y dovecot dovecot-pigeonhole openssl && \
    dnf clean all && \
    groupadd -g 12 mail 2>/dev/null || true && \
    useradd -u 1000 -g 12 -m -d /home/vmail -s /sbin/nologin vmail 2>/dev/null || true && \
    groupmod -g 97 dovecot 2>/dev/null || true && \
    mkdir -p /etc/dovecot/certs /etc/dovecot/private /var/spool/lmtp /etc/dovecot/sieve && \
    openssl req -new -x509 -days 3650 -nodes \
      -subj "/CN=mail.yhlee.cloud" \
      -out /etc/dovecot/certs/dovecot.pem \
      -keyout /etc/dovecot/private/dovecot.pem && \
    chmod 600 /etc/dovecot/private/dovecot.pem

# Keep the account-isolation configuration in source control so a recreated
# Dovecot container does not regress to a shared ~/.imap directory.
COPY dovecot.conf /etc/dovecot/dovecot.conf
COPY sieve/ /etc/dovecot/sieve/
RUN sievec /etc/dovecot/sieve/spam-to-junk.sieve && \
    ln -sf /var/spool/mail/dovecot-users /etc/dovecot/users

EXPOSE 110 143 993 995

CMD ["sh", "-c", "ln -sf /var/spool/mail/dovecot-users /etc/dovecot/users; mkdir -p /var/spool/lmtp; chown 1000:97 /var/spool/mail/dovecot-users 2>/dev/null || true; chmod 640 /var/spool/mail/dovecot-users 2>/dev/null || true; chown 1000:12 /var/mail/pending-users.json /var/mail/push-tokens.json 2>/dev/null || true; chmod 600 /var/mail/pending-users.json /var/mail/push-tokens.json 2>/dev/null || true; chmod 2770 /var/mail/homes /var/mail/mailboxes 2>/dev/null || true; exec dovecot -F"]
