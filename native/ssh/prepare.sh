#!/usr/bin/env bash
set -euo pipefail

ssh_dir=$(cd "$(dirname "$0")" && pwd)
work=$1
cd "$ssh_dir/../core"

# Patch a temporary copy of the checksum-verified module used by CI and the APK build.
go mod download golang.org/x/crypto
upstream=$(go list -mod=readonly -m -f '{{.Dir}}' golang.org/x/crypto)
test -f "$upstream/ssh/transport.go"
mkdir "$work/crypto"
cp -R "$upstream/." "$work/crypto/"
chmod -R u+w "$work/crypto"
git -C "$work/crypto" apply --recount "$ssh_dir/compression.patch"
install -m 0644 "$ssh_dir/compression.go" "$work/crypto/ssh/delayed_compression.go"

cp go.mod "$work/core.mod"
cp go.sum "$work/core.sum"
go mod edit -modfile="$work/core.mod" -replace="golang.org/x/crypto=$work/crypto"
