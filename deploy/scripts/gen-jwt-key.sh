#!/usr/bin/env sh
# Generates the RS256 signing key used by user-service. The file is git-ignored; never commit it.
set -eu
DIR="$(cd "$(dirname "$0")/.." && pwd)/secrets"
mkdir -p "$DIR"
if [ -f "$DIR/jwt-private.pem" ]; then echo "$DIR/jwt-private.pem already exists; not overwriting"; exit 0; fi
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$DIR/jwt-private.pem"
chmod 644 "$DIR/jwt-private.pem"   # readable by the non-root container user; protect via host/dir permissions
echo "Generated $DIR/jwt-private.pem"
