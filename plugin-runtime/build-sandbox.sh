#!/usr/bin/env bash
# Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail
plugin_runtime_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
plugin_java_home="${JAVA_HOME:-$(dirname -- "$(dirname -- "$(readlink -f -- "$(command -v javac)")")")}"
plugin_native_out="${1:-$plugin_runtime_dir/target/native}"
mkdir -p -- "$plugin_native_out"
cc -std=c11 -Wall -Wextra -Werror -O2 -fPIC -fstack-protector-strong \
  -D_FORTIFY_SOURCE=3 -shared -Wl,-z,relro,-z,now,-z,noexecstack \
  -I"$plugin_java_home/include" -I"$plugin_java_home/include/linux" \
  "$plugin_runtime_dir/src/main/native/sandbox.c" -o "$plugin_native_out/libmardexas-sandbox.so"
