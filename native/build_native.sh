#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
OUT_SO="$DIR/../app/src/main/jniLibs/arm64-v8a/libbro_compute.so"
STUBS="$DIR/stubs"
mkdir -p "$STUBS" "$(dirname "$OUT_SO")"

echo "=== 1. Generating SPIR-V 1.0 Compute Shaders ==="
python3 "$DIR/gen_spirv.py" "$DIR/spirv_shaders.h"

echo "=== 2. Building Android Bionic Link Stubs (libc.so + libdl.so) ==="
cat > "$STUBS/libc_stub.c" <<'EOF'
void malloc(void) {}
void calloc(void) {}
void free(void) {}
void memcpy(void) {}
void memset(void) {}
void snprintf(void) {}
void pthread_create(void) {}
void pthread_join(void) {}
EOF

cat > "$STUBS/libdl_stub.c" <<'EOF'
void dlopen(void) {}
void dlsym(void) {}
void dlclose(void) {}
EOF

aarch64-linux-gnu-gcc -shared -nostdlib -fPIC -fno-builtin -Wl,-soname,libc.so -o "$STUBS/libc.so" "$STUBS/libc_stub.c"
aarch64-linux-gnu-gcc -shared -nostdlib -fPIC -fno-builtin -Wl,-soname,libdl.so -o "$STUBS/libdl.so" "$STUBS/libdl_stub.c"

echo "=== 3. Compiling libbro_compute.so (ARM64 NEON + Vulkan 1.3 + 16KB page aligned) ==="
JNI_INCLUDE_DIR="${JAVA_HOME:-}"
if [ -z "$JNI_INCLUDE_DIR" ] || [ ! -f "$JNI_INCLUDE_DIR/include/jni.h" ]; then
  JNI_H="$(find /usr/lib/jvm -maxdepth 3 -name jni.h 2>/dev/null | head -n 1 || true)"
  if [ -n "$JNI_H" ]; then
    JNI_INCLUDE_DIR="$(dirname "$(dirname "$JNI_H")")"
  fi
fi
if [ -z "$JNI_INCLUDE_DIR" ] || [ ! -f "$JNI_INCLUDE_DIR/include/jni.h" ]; then
  echo "ERROR: Could not locate JDK jni.h. Set JAVA_HOME." >&2
  exit 1
fi
echo "Using JNI headers from: $JNI_INCLUDE_DIR/include"

aarch64-linux-gnu-gcc \
  -shared -fPIC -O3 -march=armv8-a+simd \
  -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0 \
  -fno-stack-protector -fno-asynchronous-unwind-tables -fno-exceptions \
  -fvisibility=hidden -nostdlib \
  -Wall -Wextra \
  -I"$JNI_INCLUDE_DIR/include" \
  -I"$JNI_INCLUDE_DIR/include/linux" \
  -I"$DIR" \
  -Wl,-z,max-page-size=16384 \
  -Wl,-z,relro,-z,now \
  -Wl,-soname,libbro_compute.so \
  -Wl,--no-undefined \
  -o "$OUT_SO" \
  "$DIR/bro_compute.c" \
  -L"$STUBS" -lc -ldl

echo "=== 4. Verifying ELF ABI (must show ONLY libc.so + libdl.so, ZERO GLIBC) ==="
ls -lh "$OUT_SO"
readelf -d "$OUT_SO" | grep -E "NEEDED|SONAME|VERNEED" || true
echo "--- LOAD segments (must align 0x4000 / 16KB) ---"
readelf -l "$OUT_SO" | grep -E "Type|LOAD"
echo "--- Dynamic undefined symbols ---"
readelf --dyn-syms "$OUT_SO" | grep "UND"
echo "--- Exported JNI symbols ---"
readelf --dyn-syms "$OUT_SO" | grep "Java_dev_brocode"
