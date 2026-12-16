#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
ROOT="$(pwd)"

FONT_DIR="app/src/main/res/font"
BACKUP_DIR="/tmp/lsposed-font-original-backup"
CHARS_FILE="/tmp/lsposed-chars.txt"

collect_chars() {
  python3 - <<PY
import os

out_file = r"${CHARS_FILE}"
EXTS = {'.xml', '.java', '.kt', '.kts', '.gradle', '.properties',
        '.json', '.html', '.js', '.txt', '.md'}
SKIP_DIRS = {'build', '.git', '.gradle', '.idea', 'node_modules', '.cxx'}

chars = set()

for dirpath, dirnames, filenames in os.walk('.'):
    dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
    for fn in filenames:
        if os.path.splitext(fn)[1] in EXTS:
            try:
                with open(os.path.join(dirpath, fn),
                          encoding='utf-8', errors='ignore') as f:
                    chars.update(f.read())
            except Exception:
                pass

# ASCII 可见字符 + 常用中文标点兜底
base = ''.join(chr(c) for c in range(0x20, 0x7F))
base += '，。！？、；：“”‘’（）《》【】…—～·％＃＠＆＊'
chars.update(base)

# GB2312 一级常用字兜底（防止动态文本变成豆腐块）
for hi in range(0xB0, 0xF8):
    for lo in range(0xA1, 0xFF):
        try:
            chars.add(bytes([hi, lo]).decode('gb2312'))
        except Exception:
            pass

chars = {c for c in chars if c.isprintable() or c == ' '}

with open(out_file, 'w', encoding='utf-8') as f:
    f.write(''.join(sorted(chars)))

print(f'[char] collected {len(chars)} chars -> {out_file}')
PY
}

backup_originals() {
  if [ -f "$BACKUP_DIR/.backed_up" ]; then
    echo "[backup] 检测到已有备份，跳过重复备份"
    return
  fi

  rm -rf "$BACKUP_DIR"
  mkdir -p "$BACKUP_DIR"

  shopt -s nullglob
  for f in "$FONT_DIR"/*.ttf "$FONT_DIR"/*.otf; do
    cp -a "$f" "$BACKUP_DIR/"
  done

  touch "$BACKUP_DIR/.backed_up"
  echo "[backup] 原始字体已备份到 $BACKUP_DIR"
}

restore_originals() {
  if [ ! -f "$BACKUP_DIR/.backed_up" ]; then
    echo "[restore] 没有找到备份，无需恢复"
    return
  fi

  shopt -s nullglob
  for f in "$BACKUP_DIR"/*.ttf "$BACKUP_DIR"/*.otf; do
    [ -e "$f" ] || continue
    cp -a "$f" "$FONT_DIR/"
    echo "[restore] $(basename "$f") 已恢复"
  done

  rm -rf "$BACKUP_DIR"
  echo "[restore] 完成"
}

subset_fonts() {
  backup_originals
  collect_chars

  shopt -s nullglob
  local found=0

  for src in "$BACKUP_DIR"/*.ttf "$BACKUP_DIR"/*.otf; do
    [ -e "$src" ] || continue
    found=1

    base=$(basename "$src")
    out="/tmp/subset-$base"

    python3 -m fontTools.subset "$src" \
      --text-file="$CHARS_FILE" \
      --output-file="$out" \
      --layout-features='*' \
      --no-hinting \
      --desubroutinize \
      --name-IDs='*' \
      --drop-tables+=FFTM

    echo "[subset] $base: $(du -k "$src" | cut -f1)KB -> $(du -k "$out" | cut -f1)KB"
    mv "$out" "$FONT_DIR/$base"
  done

  if [ "$found" = "0" ]; then
    echo "[subset] 没有在 $FONT_DIR 找到 ttf/otf 字体，跳过"
  fi
}

case "${1:-build}" in
  apply)
    subset_fonts
    echo "字体已原地裁剪。构建完后执行: $0 restore"
    ;;
  restore)
    restore_originals
    ;;
  build)
    shift || true
    subset_fonts
    trap restore_originals EXIT
    echo "[gradle] ./gradlew $*"
    ./gradlew "$@"
    ;;
  *)
    echo "用法: $0 [build [gradle任务...] | apply | restore]"
    exit 1
    ;;
esac