#!/bin/sh
set -e

# 시작 전 설정/존 파일 검증 (오류가 있으면 컨테이너가 바로 종료)
named-checkconf -z /etc/named.conf

exec /usr/sbin/named -g -u named -c /etc/named.conf
