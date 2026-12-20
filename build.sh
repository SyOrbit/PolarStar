#!/usr/bin/env bash
# ============================================================
#  PolarStar - 一键编译（Linux / macOS，无需 Maven）
#  需要：JDK 8+（含 javac / jar）
#  依赖：JNA（若本地无 jna.jar，脚本会给出下载指引）
# ============================================================
set -euo pipefail
cd "$(dirname "$0")"

echo "============================================"
echo " PolarStar Builder"
echo "============================================"

# ---------- 定位 JDK ----------
if ! command -v javac >/dev/null 2>&1; then
  if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/javac" ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
  else
    echo "[ERROR] 未找到 JDK。请安装 JDK 8+ 或设置 JAVA_HOME。" >&2
    exit 1
  fi
fi
echo "[1/5] JDK: $(javac -version 2>&1)"

# ---------- 定位 JNA ----------
JNAJAR=""
for candidate in lib/jna.jar jna.jar; do
  [[ -f "$candidate" ]] && { JNAJAR="$candidate"; break; }
done
if [[ -z "$JNAJAR" ]]; then
  echo "[ERROR] 未找到 JNA 依赖 (jna.jar)。" >&2
  echo "" >&2
  echo "       方式一（推荐）: mvn clean package" >&2
  echo "       方式二: 从 https://github.com/java-native-access/jna/releases" >&2
  echo "               下载 jna.jar 与 jna-platform.jar 放入 lib/" >&2
  exit 1
fi
echo "[2/5] JNA: $JNAJAR"

# ---------- 清理 ----------
rm -rf out
mkdir -p out

# ---------- 编译 ----------
echo "[3/5] 编译源码..."
javac --release 8 -encoding UTF-8 -Xlint:-options -cp "$JNAJAR" -d out src/main/java/PerfMonitor.java

# ---------- 复制资源 ----------
echo "[4/5] 复制资源..."
cp -f src/main/resources/icon.png out/

# ---------- 合并 JNA 并打包 ----------
echo "[5/5] 打包 PolarStar.jar..."
(cd out && jar xf "../$JNAJAR")
jar cfe PolarStar.jar PerfMonitor -C out .

echo ""
echo "[OK] 构建完成: PolarStar.jar"
echo "     运行: java -jar PolarStar.jar"
