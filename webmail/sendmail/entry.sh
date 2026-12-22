#!/bin/sh

# sendmail 이 자신을 로컬 도메인으로 인식하도록 hosts 보장
grep -q "mail.yhlee.cloud" /etc/hosts || echo "127.0.0.1 mail.yhlee.cloud mail" >> /etc/hosts

# rsyslog: 이전 실행의 stale pidfile 제거 후 백그라운드 기동 (maillog 기록)
rm -f /var/run/rsyslogd.pid
/usr/sbin/rsyslogd

# DKIM 키가 없으면 최초 1회 생성 (named volume dkimkeys 에 보존)
mkdir -p /etc/opendkim/keys/yhlee.cloud /run/opendkim
if [ ! -f /etc/opendkim/keys/yhlee.cloud/mail.private ]; then
  opendkim-genkey -b 2048 -d yhlee.cloud -s mail -D /etc/opendkim/keys/yhlee.cloud
  echo "DKIM: new key generated. Publish this TXT record at mail._domainkey.yhlee.cloud:" >> /var/log/maillog
  cat /etc/opendkim/keys/yhlee.cloud/mail.txt >> /var/log/maillog
fi
chown -R opendkim:opendkim /etc/opendkim/keys /run/opendkim
chmod 600 /etc/opendkim/keys/yhlee.cloud/mail.private

/usr/sbin/opendkim -x /etc/opendkim.conf
# milter 소켓(8891 = 0x22BB) 준비 대기
n=0
while [ $n -lt 25 ]; do grep -q ':22BB' /proc/net/tcp && break; sleep 0.2; n=$((n+1)); done

n=0
while [ $n -lt 15 ]; do
  nohup /usr/sbin/sendmail -bd -q30m >>/var/log/sendmail-boot.log 2>&1 &
  k=0
  while [ $k -lt 14 ]; do sleep 5; grep -q ':0019' /proc/net/tcp && break 2; k=$((k+1)); done
  pkill -9 sendmail >/dev/null 2>&1
  rm -f /var/run/sendmail.pid
  n=$((n+1))
done

touch /var/log/maillog
tail -F /var/log/maillog
