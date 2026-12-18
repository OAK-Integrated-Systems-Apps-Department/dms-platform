#!/usr/bin/env bash
# Builds ONE native installer for the gateway with jpackage, with its own Java runtime inside (nothing to install first):
#
#   ./package-native.sh <deb|rpm|pkg> <x64|arm64> [version]      run from backend/scan-gateway after `mvn package`
#
#   deb  Ubuntu / Debian               build on Linux x64 (needs: dpkg-dev, fakeroot)
#   rpm  Rocky / RHEL / Fedora         build on Linux x64 (needs: rpm-build, i.e. the `rpm` package on Ubuntu)
#   pkg  macOS                         build on a Mac of the SAME CPU as the target (Intel for x64, Apple silicon for arm64)
#
# A runtime is specific to the OS and CPU it was linked on, so each installer is built on that OS - never cross-built.
# Output: target/package/DMS-Gateway-<version>-<linux|macos>-<arch>.<deb|rpm|pkg>
#
# Code signing (macOS): set MAC_SIGNING_KEY_NAME to the name of a "Developer ID Installer" certificate in the keychain and
# the .pkg is signed. Without it the package is unsigned and Gatekeeper warns. jpackage does NOT notarise: that is a
# separate step (see docs/DMS-Scanner-Integration-Guide.md). deb and rpm are not signed here.
set -euo pipefail
kind="${1:?usage: package-native.sh <deb|rpm|pkg> <x64|arm64> [version]}"
arch="${2:?usage: package-native.sh <deb|rpm|pkg> <x64|arm64> [version]}"
cd "$(dirname "$0")"
jar=target/scan-gateway.jar
[ -f "$jar" ] || { echo "Build first: mvn package (expected $jar)" >&2; exit 1; }

case "$kind" in
  deb|rpm) os=linux; [ "$arch" = x64 ] || { echo "only Linux x64 installers are built" >&2; exit 1; } ;;
  pkg)     os=macos; case "$arch" in x64|arm64) ;; *) echo "arch must be x64 or arm64" >&2; exit 1 ;; esac ;;
  *) echo "kind must be deb, rpm or pkg" >&2; exit 1 ;;
esac
host="$(uname -s)"
[ "$os" = linux ] && [ "$host" != Linux ] && { echo "a $kind must be built on Linux" >&2; exit 1; }
[ "$os" = macos ] && [ "$host" != Darwin ] && { echo "a pkg must be built on macOS" >&2; exit 1; }
if [ "$os" = macos ]; then
  hostarch="$(uname -m)"; want=x86_64; [ "$arch" = arm64 ] && want=arm64
  [ "$hostarch" = "$want" ] || { echo "this Mac is $hostarch; a $arch package must be built on a $want Mac" >&2; exit 1; }
fi

version="${3:-}"
[ -n "$version" ] || version="$(unzip -p "$jar" META-INF/MANIFEST.MF | sed -n 's/^Implementation-Version: *//p' | tr -d '\r')"
# jpackage wants 1-3 numeric parts: 1.4.0-rc1 -> 1.4.0 ; 0.0.1-SNAPSHOT -> 0.0.1
app_version="$(printf '%s' "$version" | sed -E 's/[^0-9.].*$//; s/^\.+//; s/\.+$//')"
printf '%s' "$app_version" | grep -Eq '^[0-9]+(\.[0-9]+){0,2}$' || app_version=0.0.1
# a macOS .pkg refuses a first number of 0 (pull-request builds are 0.0.0-pr.N): 0.x.y -> 1.x.y for the package's own version only;
# the file name keeps the real version
if [ "$kind" = pkg ] && [ "${app_version%%.*}" = 0 ]; then app_version="1.${app_version#*.}"; fi

in=target/package-in; out=target/package
rm -rf "$in" "$out"; mkdir -p "$in" "$out"; cp "$jar" "$in/"

args=(--type "$kind" --name DMS-Gateway --app-version "$app_version"
      --input "$in" --main-jar scan-gateway.jar --main-class com.oak.dms.gateway.GatewayMain
      # what `jdeps` reports for the gateway, plus the TLS curves HTTPS needs
      --add-modules java.base,java.desktop,java.naming,java.net.http,java.sql,jdk.crypto.ec
      --vendor "OAK DMS" --description "DMS office scan gateway" --dest "$out")
case "$kind" in
  deb) args+=(--icon packaging/icons/DMS-Gateway.png --linux-package-name dms-gateway --linux-shortcut --linux-app-category utils --linux-menu-group "Office"
              --linux-deb-maintainer "OAK DMS <noreply@oakis.biz>") ;;
  rpm) args+=(--icon packaging/icons/DMS-Gateway.png --linux-package-name dms-gateway --linux-shortcut --linux-app-category Utility --linux-menu-group "Office"
              --linux-rpm-license-type "Proprietary") ;;
  pkg) args+=(--mac-package-name "DMS Gateway" --mac-package-identifier biz.oakdms.gateway)
       [ -n "${MAC_SIGNING_KEY_NAME:-}" ] && args+=(--mac-sign --mac-signing-key-user-name "$MAC_SIGNING_KEY_NAME") ;;
esac
jpackage "${args[@]}"

built=("$out"/*."$kind")
[ -f "${built[0]}" ] || { echo "jpackage produced no .$kind" >&2; exit 1; }
final="$out/DMS-Gateway-$version-$os-$arch.$kind"
mv "${built[0]}" "$final"
ls -l "$out"
echo "Wrote $final"
