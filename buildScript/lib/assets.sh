#!/bin/bash

set -e

DIR=app/src/main/assets/sing-box
rm -rf $DIR
mkdir -p $DIR
cd $DIR

# Гоппер VPN: версии geoip/geosite фиксируем в скрипте. Раньше здесь был
# вызов неавторизованного GitHub API без токена — на hosted-раннерах он
# упирается в лимит 60 запросов/час, отдаёт пустой tag_name, и следующий
# curl падает с 404. Фиксированные версии доступны по прямому URL, API не нужен.
VERSION_GEOIP=20261112
VERSION_GEOSITE=20261127135030
echo VERSION_GEOIP=$VERSION_GEOIP
echo -n $VERSION_GEOIP > geoip.version.txt
curl -fLSsO https://github.com/SagerNet/sing-geoip/releases/download/$VERSION_GEOIP/geoip.db
xz -9 geoip.db

echo VERSION_GEOSITE=$VERSION_GEOSITE
echo -n $VERSION_GEOSITE > geosite.version.txt
curl -fLSsO https://github.com/SagerNet/sing-geosite/releases/download/$VERSION_GEOSITE/geosite.db
xz -9 geosite.db
