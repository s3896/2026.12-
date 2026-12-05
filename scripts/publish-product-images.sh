#!/usr/bin/env bash
set -euo pipefail

: "${MALL_OSS_BUCKET:?请设置 MALL_OSS_BUCKET}"
: "${MALL_OSS_REGION:?请设置 MALL_OSS_REGION}"
ossutil_bin=${OSSUTIL_BIN:-ossutil}
project_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
cd -- "$project_dir"

publish_image() {
  local photo=$1 object_key=$2
  "$ossutil_bin" api put-object --bucket "$MALL_OSS_BUCKET" --region "$MALL_OSS_REGION" \
    --key "$object_key" --body "file://$photo" --object-acl public-read \
    --content-type image/jpeg --cache-control 'public, max-age=3600'
  printf '已发布 %s\n' "$object_key"
}

for item in SKU-1001:kettle.jpg SKU-1002:dripper.jpg SKU-1003:mug.jpg \
            SKU-1004:grinder.jpg SKU-1005:coffee-scale.jpg SKU-1006:coffee-carafe.jpg; do
  sku=${item%%:*}
  # 路径按 SKU 固定，日后替换封面时可以上传到同一个 Key。
  publish_image "frontend/assets/${item#*:}" "products/$sku/cover.jpg"
done
publish_image frontend/assets/hero.jpg storefront/hero.jpg
