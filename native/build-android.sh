#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
output="$root/app/build/generated/native"
abi_dir="$output/jniLibs/arm64-v8a"
licenses="$output/assets/licenses"
ndk="${ANDROID_HOME:?Android SDK is required}/ndk/27.3.13750724"
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

mkdir -p "$abi_dir" "$licenses"
hev="$work/jni"
hev_commit=74a76b9eca60f34b72f333f8664d353a0c9adf20
git init -q "$hev"
git -C "$hev" remote add origin https://github.com/heiher/hev-socks5-tunnel.git
git -C "$hev" fetch --depth=1 origin "$hev_commit"
git -C "$hev" checkout -q --detach FETCH_HEAD
test "$(git -C "$hev" rev-parse HEAD)" = "$hev_commit"
git -C "$hev" submodule update --init --recursive --depth=1

"$ndk/ndk-build" -C "$work" -j "$(nproc)" \
    APP_ABI=arm64-v8a APP_PLATFORM=android-26 APP_MODULES=hev-socks5-tunnel
install -m 0644 "$work/libs/arm64-v8a/libhev-socks5-tunnel.so" "$abi_dir/"

cd "$root/native/core"
bash "$root/native/ssh/prepare.sh" "$work"
export GOOS=android GOARCH=arm64 CGO_ENABLED=1
export CC="$toolchain/aarch64-linux-android26-clang"
go build -mod=readonly -modfile="$work/core.mod" -trimpath -buildmode=c-shared \
    -ldflags='-s -w -linkmode=external -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384' \
    -o "$work/libdnstt_core.so" .
install -m 0644 "$work/libdnstt_core.so" "$abi_dir/"

for library in "$abi_dir/libdnstt_core.so" "$abi_dir/libhev-socks5-tunnel.so"; do
    segments=$("$toolchain/llvm-readelf" -lW "$library" | awk '$1 == "LOAD" {print $NF}')
    test -n "$segments"
    for alignment in $segments; do
        if (( alignment < 16384 )); then
            echo "$library has a LOAD segment with alignment $alignment; 16 KiB is required."
            exit 1
        fi
    done
done
"$toolchain/llvm-nm" --dynamic --defined-only "$abi_dir/libdnstt_core.so" > "$work/dnstt-symbols"
for method in startProxy proxyRunning stopProxy addClone removeClone setDraining setWeight setLoadBalancing cloneStats connectClone; do
    grep -q " Java_com_emmaneyboy_nzdnstt_vpn_NativeCore_${method}$" "$work/dnstt-symbols"
done
"$toolchain/llvm-nm" --dynamic --defined-only "$abi_dir/libhev-socks5-tunnel.so" > "$work/hev-symbols"
grep -q ' JNI_OnLoad$' "$work/hev-symbols"

install -D "$(go env GOROOT)/LICENSE" "$licenses/go/LICENSE"
install -D "$(go env GOROOT)/PATENTS" "$licenses/go/PATENTS"
install -D "$root/THIRD_PARTY_NOTICES.md" "$licenses/NOTICE.md"
install -D "$root/licenses/Apache-2.0.txt" "$licenses/Apache-2.0.txt"
go list -mod=readonly -modfile="$work/core.mod" -deps -f '{{with .Module}}{{if not .Main}}{{.Path}}|{{.Dir}}{{end}}{{end}}' . \
    | sort -u > "$work/modules"
while IFS='|' read -r module directory; do
    if [[ -n "$module" ]]; then
        mkdir -p "$licenses/$module"
        find "$directory" -maxdepth 1 -type f \( -iname 'license*' -o -iname 'copying*' -o -iname 'notice*' -o -name 'PATENTS' \) \
            -exec cp -t "$licenses/$module" -- {} +
    fi
done < "$work/modules"
while IFS= read -r -d '' file; do
    install -D "$file" "$licenses/hev-socks5-tunnel/${file#"$hev/"}"
done < <(find "$hev" -type f \( -iname 'license*' -o -iname 'copying*' -o -iname 'notice*' -o -iname 'copyright*' \) -print0)
