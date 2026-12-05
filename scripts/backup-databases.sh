#!/usr/bin/env bash
set -euo pipefail

umask 077
: "${MALL_OSS_BUCKET:?请设置 MALL_OSS_BUCKET}"
: "${MALL_OSS_REGION:?请设置 MALL_OSS_REGION}"
: "${MYSQL_BACKUP_CNF:?请设置 MYSQL_BACKUP_CNF 为 MySQL 凭证文件的绝对路径}"
ossutil_bin=${OSSUTIL_BIN:-ossutil}
mysqldump_bin=${MYSQLDUMP_BIN:-mysqldump}

if [[ ! -r "$MYSQL_BACKUP_CNF" ]]; then
  printf '无法读取 MySQL 凭证文件：%s\n' "$MYSQL_BACKUP_CNF" >&2
  exit 1
fi

work_dir=$(mktemp -d "${TMPDIR:-/tmp}/mall-db.XXXXXXXX")
cleanup() {
  rm -f -- "$work_dir/order_db.sql.gz" "$work_dir/inventory_db.sql.gz"
  rmdir -- "$work_dir"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

schemas=(order_db inventory_db)
stamp=$(date -u +%Y%m%dT%H%M%SZ)-${work_dir##*.}

for schema in "${schemas[@]}"; do
  # InnoDB 按事务快照导出。pipefail 会让 mysqldump 出错时立即退出，避免上传残缺备份。
  "$mysqldump_bin" --defaults-extra-file="$MYSQL_BACKUP_CNF" \
    --default-character-set=utf8mb4 --single-transaction --quick --skip-lock-tables \
    --no-tablespaces --set-gtid-purged=OFF --hex-blob "$schema" \
    | gzip -c > "$work_dir/$schema.sql.gz"
  gzip -t -- "$work_dir/$schema.sql.gz"
done

for schema in "${schemas[@]}"; do
  object_key="backups/$schema/$stamp.sql.gz"
  # Bucket 有公开商品图，备份必须在写入时单独设为私有，并启用 OSS 服务端加密。
  (cd -- "$work_dir" && "$ossutil_bin" api put-object --bucket "$MALL_OSS_BUCKET" --region "$MALL_OSS_REGION" \
    --key "$object_key" --body "file://$schema.sql.gz" --object-acl private \
    --content-type application/gzip --server-side-encryption AES256)
  printf '已备份 oss://%s/%s\n' "$MALL_OSS_BUCKET" "$object_key"
done
