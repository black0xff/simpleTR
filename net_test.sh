#!/bin/sh
# اختبار الإنترنت داخل البيئة: انسخه إلى التطبيق وشغّله
echo "== resolv.conf"; cat /etc/resolv.conf
echo "== الوكيل المحلي: ${http_proxy:-غير مضبوط}"
echo "== HTTP (عبر الجسر)"
wget -q -T 15 -O /dev/null http://dl-cdn.alpinelinux.org/alpine/v3.20/main/aarch64/APKINDEX.tar.gz && echo OK || echo FAIL
echo "== HTTPS"
curl -sS -m 20 -o /dev/null -w "%{http_code}\n" https://example.com 2>&1 || echo FAIL
echo "== بدون وكيل (DNS مباشر داخل proot)"
env -u http_proxy -u https_proxy -u HTTP_PROXY -u HTTPS_PROXY nslookup example.com 2>&1 | tail -3
echo "== apk"
apk update 2>&1 | tail -3
