#!/usr/bin/env sh

set -eu

platform="${1:-}"
mode="${2:-assert}"

case "$platform" in
  android)
    baseline_image=".maestro/visual-regression/baselines/android/blank-toolbar-layout.png"
    ;;
  ios)
    baseline_image=".maestro/visual-regression/baselines/ios/blank-toolbar-layout.png"
    ;;
  *)
    echo "Expected platform android or ios"
    exit 1
    ;;
esac

flow_path=".maestro/visual-regression-assert.yaml"
record_flow_path=".maestro/visual-regression-record.yaml"
script_dir="$(CDPATH= cd -- "$(dirname "$0")" && pwd)"

maestro_bin="${HOME}/.maestro/bin/maestro"
app_id="${APP_ID:-app.capgo.inappbrowser}"
tmp_root="${TMPDIR:-/tmp}"
tmp_root="${tmp_root%/}"
tmp_root="${tmp_root:-/}"
run_tmp_dir="$(mktemp -d "${tmp_root}/maestro-${platform}-visual-regression.XXXXXX")"
trap 'rm -rf "$run_tmp_dir" || true' EXIT
log_file="${run_tmp_dir}/maestro.log"
debug_dir="${run_tmp_dir}/debug"

if [ ! -x "$maestro_bin" ]; then
  maestro_bin="$(command -v maestro || true)"
fi

if [ -z "$maestro_bin" ] || [ ! -x "$maestro_bin" ]; then
  echo "Maestro CLI is not available"
  exit 1
fi

if [ -f "$baseline_image" ]; then
  baseline_for_maestro="$(CDPATH='' cd -- "$(dirname "$baseline_image")" && pwd)/$(basename "$baseline_image")"
else
  baseline_for_maestro="$(pwd)/${baseline_image}"
fi

# On iOS, target the simulator chosen by the workflow so Maestro never picks another booted device.
# Maestro lists Android devices before every run, even with --udid. Without the SDK variables its
# avdmanager and emulator lookups fail at once instead of starting those tools during an iOS run.
maestro_cmd() {
  if [ "$platform" = "ios" ] && [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
    env -u ANDROID_HOME -u ANDROID_SDK_ROOT -u ANDROID_SDK_HOME -u ANDROID_SDK -u ANDROID \
      "$maestro_bin" --udid "$IOS_SIMULATOR_UDID" "$@"
  else
    "$maestro_bin" "$@"
  fi
}

# Print when each Maestro step ran (from the debug log) so slow steps show up in CI logs.
print_timeline() {
  if [ "$platform" != "ios" ]; then
    return 0
  fi
  run_log="$(find "$debug_dir" -name maestro.log -path '*/.maestro/tests/*' -maxdepth 5 2>/dev/null | sort | tail -n 1)"
  if [ -z "$run_log" ]; then
    return 0
  fi
  echo "[timing] Maestro step timeline (${platform}):"
  if [ -n "${MAESTRO_IOS_WARMUP_LOG:-}" ] && [ -f "$MAESTRO_IOS_WARMUP_LOG" ] && [ ! -L "$MAESTRO_IOS_WARMUP_LOG" ]; then
    cat "$MAESTRO_IOS_WARMUP_LOG" 2>/dev/null || true
  fi
  head -n 1 "$run_log" | cut -c1-150
  grep -E 'Selected device|runSingle|Install XCUITest runner|Launch app|Tap on|Assert|Run visual-regression|Apply configuration (COMPLETED|FAILED)' "$run_log" \
    | grep -v 'metadata' | grep -vE 'Apply configuration|RUNNING' | sed -e 's/ \[ *[A-Z]*\] / /' | cut -c1-150 || true
  runner_log="$(find "$debug_dir" -name 'xctest_runner_*.log' -maxdepth 5 2>/dev/null | sort | tail -n 1)"
  if [ -n "$runner_log" ]; then
    echo "[timing] XCTest driver log:"
    grep -E "Running tests|Test Suite 'Selected tests' started" "$runner_log" | cut -c1-120 || true
  fi
}

# Mask cookies, authorization headers, tokens, passwords, secrets and API keys. A JSON document is
# masked by key and stays valid. In other text, cookie and authorization values go up to the line end.
redact_secrets() {
  LC_ALL=C perl -e '
    use strict; use warnings;
    my $secret = qr/token|password|passwd|secret|api[_-]?key/i;
    my $header = qr/cookies?|authorization/i;
    my $mask = "[REDACTED]";
    my $key = qr/(?:($header)(?:[ _-]?headers?)?|$secret[\w-]*)[\\"\x27]*[ \t]*[:=][ \t]*/i;
    # What Java prints for an array, such as [B@1f2e3d. It has no closing bracket.
    my $java_array = qr/\[+(?:[BCDFIJSZ]|L[\w.\$]+;)@[0-9a-f]+/;
    # Move pos to the end of the list or object that starts there. Brackets in quoted values do not
    # count. Return false if the text ends first; the next call then goes on with the next text.
    sub skip_list {
      my ($text, $state) = @_;
      while ($$text =~ /\G[^\[\]{}"\x27\\]*(?:(\\*)(["\x27])|\\+|([\[\]{}]))/gc) {
        my ($slashes, $quote, $bracket) = ($1, $2, $3);
        if (defined $quote) {
          my $n = length $slashes;
          my $before = substr $$text, 0, pos($$text) - $n - 1;
          if (my $open = $state->{quote}) {
            my $more = $n - $open->[0];
            $state->{quote} = undef
              if $quote eq $open->[1] && $more >= 0 && $more % (2 * ($open->[0] + 1)) == 0;
          } elsif ($before =~ /(?:\A|[\s\[{(,:=])\z/) {
            $state->{quote} = [$n, $quote];
          }
        } elsif (defined $bracket && !$state->{quote}) {
          $state->{end} //= $bracket eq "[" ? "]" : "}";
          my $start = $state->{end} eq "]" ? "[" : "{";
          $state->{depth}++ if $bracket eq $start;
          return 1 if $bracket eq $state->{end} && --$state->{depth} <= 0;
        }
      }
      pos($$text) = length $$text;
      return 0;
    }
    sub redact_text {
      my @lines = split /(?<=\n)/, $_[0];
      my $out = "";
      while (@lines) {
        my $line = shift @lines;
        if ($line =~ /$secret|$header|bearer/i) {
          # Replace a list that goes on after this line by an empty one. If it never ends, that
          # drops the rest of the text, because nothing tells where the secret values stop.
          while ($line =~ /$key(?=\[)(?!$java_array)/g) {
            my $start = pos $line;
            my %state;
            next if skip_list(\$line, \%state);
            my $rest = "\n";
            while (@lines) {
              my $next = shift @lines;
              pos($next) = 0;
              if (skip_list(\$next, \%state)) {
                $rest = substr $next, pos $next;
                last;
              }
            }
            $line = substr($line, 0, $start) . "[]" . $rest;
          }
          $line = redact_match($line);
        }
        $out .= $line;
      }
      return redact_named($out);
    }
    sub redact_match {
      my ($text) = @_;
      my $out = "";
      pos($text) = 0;
      while ($text =~ /\G(.*?(?:$key|bearer[ \t]+))/gcis) {
        $out .= $1;
        if (defined $2) {
          $text =~ /\G[^\n]*/gc;
          $out .= $mask;
        } elsif ($text =~ /\G(\\*)(["\x27])/gc) {
          # In a string opened by N backslashes and a quote, a quote only closes it after N
          # backslashes, or after N plus a multiple of 2(N+1) when escaped backslashes precede it.
          my ($slashes, $quote) = ($1, $2);
          my $n = length $slashes;
          my $escaped = 2 * ($n + 1);
          $text =~ /\G[^\n]*?(?<!\\)(?=\\{$n}(?:\\{$escaped})*$quote)/gc or $text =~ /\G[^\n]*/gc;
          $out .= "$slashes$quote$mask";
        } elsif ($text =~ /\G$java_array/gc) {
          $out .= $mask;
        } elsif ($text =~ /\G(?=\[)/gc) {
          skip_list(\$text, {});
          $out .= $mask;
        } elsif ($text =~ /\G[^\s,;&"}\]]+/gc) {
          $out .= $mask;
        }
      }
      return $out . substr($text, pos($text) // 0);
    }
    # Mask the value of a name and value pair, such as {"name":"Authorization","value":"Basic x"},
    # up to the line end. The value can come first, and the pair can be spread over some lines.
    sub redact_named {
      my @lines = split /(?<=\n)/, $_[0];
      my $names = qr/[\w-]*(?:$secret|$header)[\w-]*/;
      my $named = qr/\\*["\x27]$names\\*["\x27](?![ \t]*[:=])|\b(?:name|key|header)\\*["\x27]?[ \t]*[:=][ \t]*$names/i;
      my $value_key = qr/values?\\*["\x27]?[ \t]*[:=][ \t]*/i;
      my $bare = sub { my ($line) = @_; $line =~ s/(\\*["\x27]).*?\1//g; return $line };
      for my $i (0 .. $#lines) {
        next unless $lines[$i] =~ /$secret|$header/ && $lines[$i] =~ /^(.*?$named)(.*)/;
        my ($before, $after) = ($1, $2);
        # Look for the value from the opening to the closing brace around the name.
        my ($first, $last) = ($i, $i);
        if ($bare->($before) !~ /\{/) {
          $first-- while $first > 0 && $i - $first < 20 && ($first == $i || $bare->($lines[$first]) !~ /\{/);
        }
        if ($bare->($after) !~ /\}/) {
          $last++ while $last < $#lines && $last - $i < 20 && ($last == $i || $bare->($lines[$last]) !~ /\}/);
        }
        for (my $j = $first; $j <= $last; $j++) {
          if ($lines[$j] =~ /^.*?$value_key/g) {
            my $start = pos $lines[$j];
            my %state;
            my $open = $lines[$j] =~ /\G(?=[\[{])(?!$java_array)/gc && !skip_list(\$lines[$j], \%state);
            substr($lines[$j], $start) =~ s/^[^\n]*/$mask/;
            while ($open && $j < $#lines) {
              $j++;
              pos($lines[$j]) = 0;
              $open = !skip_list(\$lines[$j], \%state);
              $lines[$j] =~ s/^[^\n]+/$mask/;
            }
          } elsif ($j == $i && $after =~ /[^\s,]/) {
            $lines[$j] =~ s/^\Q$before\E[^\n]*/$before$mask/;
          }
        }
      }
      return join "", @lines;
    }
    sub redact_json {
      my ($value) = @_;
      if (ref $value eq "HASH") {
        my $name = join " ", map { $value->{$_} // "" } qw(name key header);
        for my $key (keys %$value) {
          my $hide = $key =~ /$secret|$header/ || ($key =~ /^values?$/i && $name =~ /$secret|$header/);
          $value->{$key} = $hide ? $mask : redact_json($value->{$key});
        }
      } elsif (ref $value eq "ARRAY") {
        $_ = redact_json($_) for @$value;
      } elsif (defined $value && !ref $value) {
        my $copy = $value;
        my $redacted = redact_text($copy);
        return $redacted if $redacted ne $copy;
      }
      return $value;
    }
    local $/;
    my $input = <STDIN> // "";
    my ($json, $data);
    if ($input =~ /^\s*[\[{]/) {
      $json = eval { require JSON::PP; JSON::PP->new->utf8->canonical->pretty->max_depth(100000) };
      $data = eval { $json->decode($input) } if $json;
    }
    print ref $data ? $json->encode(redact_json($data)) : redact_text($input);
  '
}

# Keep a hung adb from using up the CI job time.
bounded_adb() {
  if command -v timeout >/dev/null 2>&1; then
    timeout -k 2s 15s adb "$@" </dev/null
  else
    adb "$@" </dev/null
  fi
}

# Save what a failed Android attempt left behind before the EXIT trap deletes it.
# Best effort: it runs in a subshell and always returns 0, so it never changes the job result.
save_android_diagnostics() {
  (
    set +e
    flow_name="$(basename "$1" .yaml)"
    attempt_log="$2"
    attempt_debug_dir="$3"
    diagnostics_root="maestro-artifacts/android-diagnostics"
    # The retry runs this script again, so use the first number that is not taken yet.
    attempt=1
    while ls -d "${diagnostics_root}/${attempt}-"* >/dev/null 2>&1; do
      attempt=$((attempt + 1))
    done
    diagnostics_dir="${diagnostics_root}/${attempt}-${flow_name}"
    mkdir -p "${diagnostics_dir}/maestro-debug" || exit 0
    echo "Saving Android Maestro diagnostics to ${diagnostics_dir}"
    bounded_adb exec-out screencap -p >"${diagnostics_dir}/screenshot.png" || true
    bounded_adb logcat -d | redact_secrets >"${diagnostics_dir}/logcat.txt" || true
    redact_secrets <"$attempt_log" >"${diagnostics_dir}/maestro-output.log" || true
    # Maestro writes to a hidden .maestro directory, and its file names can hold characters that
    # upload-artifact rejects. It skips hidden files too, so flatten and rename the files.
    find "$attempt_debug_dir" -type f | while IFS= read -r debug_file; do
      debug_name="$(printf '%s' "${debug_file#"$attempt_debug_dir"/}" | sed 's#^\.maestro/tests/##' | LC_ALL=C tr '/":<>|*?\\\r' '[_*]')"
      case "$debug_name" in
        *.png | *.jpg | *.mp4) cp "$debug_file" "${diagnostics_dir}/maestro-debug/${debug_name}" ;;
        *) redact_secrets <"$debug_file" >"${diagnostics_dir}/maestro-debug/${debug_name}" ;;
      esac
    done
  ) || true
  return 0
}

# Stop the app and wait until Android has dropped its activities, or fail.
# When launchApp clearState runs "pm clear" while the app still has a live activity, Android arms a
# 1s "remove-task" kill timer. It kills every process of the package when it fires, including the
# one launchApp has just started, and the app never appears. No live activity means no timer.
stop_previous_android_app() {
  stop_limit_seconds=20
  stop_deadline=$(($(date +%s) + stop_limit_seconds))
  if ! adb_before_deadline shell am force-stop "$app_id"; then
    echo "ERROR: could not force-stop ${app_id} before the Maestro flow" >&2
    return 1
  fi
  stop_problem="the Android activity list could not be read"
  while [ "$(date +%s)" -lt "$stop_deadline" ]; do
    activities="$(adb_before_deadline shell dumpsys activity activities)" || activities=""
    # The launcher always has an entry, so a list without any entry was not read correctly.
    activity_entries="$(printf '%s\n' "$activities" | grep -E '\* Hist +#')" || activity_entries=""
    if [ -z "$activity_entries" ]; then
      # A last read that the limit cut off says nothing new, so keep the earlier problem.
      if [ "$(date +%s)" -lt "$stop_deadline" ]; then
        stop_problem="the Android activity list could not be read"
      fi
    elif printf '%s\n' "$activity_entries" | grep -F " ${app_id}/"; then
      stop_problem="its activities are still present"
    elif [ "$(date +%s)" -lt "$stop_deadline" ]; then
      echo "Previous ${app_id} activities are gone; starting the Maestro flow"
      return 0
    else
      stop_problem="its activities were only gone after the limit"
    fi
    # The limit is reached, so do not sleep past it.
    [ "$(date +%s)" -lt "$stop_deadline" ] || break
    sleep 1
  done
  echo "ERROR: ${app_id} was not fully stopped within ${stop_limit_seconds}s before the Maestro flow: ${stop_problem}" >&2
  return 1
}

# Run adb for at most the time left until stop_deadline.
adb_before_deadline() {
  adb_seconds_left=$((stop_deadline - $(date +%s)))
  if [ "$adb_seconds_left" -le 0 ]; then
    return 124
  fi
  if command -v timeout >/dev/null 2>&1; then
    timeout -s KILL "${adb_seconds_left}s" adb "$@" </dev/null
  else
    adb "$@" </dev/null
  fi
}

run_flow() {
  set +e
  rm -rf "$debug_dir"
  if [ "$platform" = "android" ]; then
    stop_previous_android_app || return 1
  fi
  maestro_cmd test --debug-output "$debug_dir" -e "APP_ID=${app_id}" -e "BASELINE_PATH=${baseline_for_maestro}" "$flow_path" >"$log_file" 2>&1
  status=$?
  cat "$log_file"
  print_timeline
  if [ "$platform" = "android" ] && [ "$status" -ne 0 ]; then
    save_android_diagnostics "$flow_path" "$log_file" "$debug_dir"
  fi
  return "$status"
}

baseline_bytes=0
if [ -f "$baseline_image" ]; then
  baseline_bytes="$(wc -c <"$baseline_image" | tr -d ' ')"
fi

needs_record=0
if [ "$mode" = "record" ]; then
  needs_record=1
elif [ ! -f "$baseline_image" ] || [ "$baseline_bytes" -lt 500 ]; then
  echo "Baseline image $baseline_image is missing or too small (${baseline_bytes} bytes). Assert mode never records; run with mode record locally and commit the baseline."
  exit 1
fi

if [ "$needs_record" -eq 1 ]; then
  echo "Recording baseline at $baseline_image"
  "$maestro_bin" test -e "APP_ID=${app_id}" -e "BASELINE_PATH=${baseline_for_maestro}" "$record_flow_path" >"$log_file" 2>&1 || {
    cat "$log_file"
    exit 1
  }
  cat "$log_file"
fi

if [ "$mode" = "record" ]; then
  exit 0
fi

baseline_bytes=0
if [ -f "$baseline_image" ]; then
  baseline_bytes="$(wc -c <"$baseline_image" | tr -d ' ')"
fi

if [ "$baseline_bytes" -lt 500 ]; then
  echo "Baseline image $baseline_image is missing or too small (${baseline_bytes} bytes)"
  exit 1
fi

set +e
run_flow
first_status=$?
set -e

if [ "$platform" = "android" ] && [ "$first_status" -eq 0 ]; then
  safe_area_after_maestro="maestro-artifacts/safe-area-814/after-head"
  safe_area_after_file="$(pwd)/maestro-artifacts/safe-area-814/after-head.png"
  safe_area_maestro_output="${run_tmp_dir}/safe-area-814"
  mkdir -p "$(dirname "$safe_area_after_file")"
  echo "Recording safe area after screenshot at ${safe_area_after_file}"
  safe_area_flow_path=".maestro/safe-area-814-android.yaml"
  safe_area_log_file="${run_tmp_dir}/safe-area-814.log"
  stop_previous_android_app || exit 1
  set +e
  maestro_cmd test --debug-output "$safe_area_maestro_output" -e "APP_ID=${app_id}" -e "SCREENSHOT_PATH=${safe_area_after_maestro}" "$safe_area_flow_path" >"$safe_area_log_file" 2>&1
  safe_area_status=$?
  set -e
  cat "$safe_area_log_file"
  if [ "$safe_area_status" -ne 0 ]; then
    save_android_diagnostics "$safe_area_flow_path" "$safe_area_log_file" "$safe_area_maestro_output"
    exit "$safe_area_status"
  fi
  safe_area_capture_root="$(find "$safe_area_maestro_output" -type d -path '*/.maestro/tests/*' 2>/dev/null | sort | tail -n 1)"
  safe_area_capture_root="${safe_area_capture_root%/}"
  if [ -z "$safe_area_capture_root" ]; then
    echo "No Maestro capture output under ${safe_area_maestro_output}"
    exit 1
  fi
  sh "$script_dir/collect-maestro-labeled-screenshot.sh" after-head "$safe_area_after_file" "$safe_area_capture_root"
fi

if [ "$platform" != "ios" ] || [ "$first_status" -eq 0 ]; then
  exit "$first_status"
fi

if ! grep -q 'IOSDriverTimeoutException' "$log_file"; then
  exit "$first_status"
fi

echo "Maestro iOS visual regression failed with IOSDriverTimeoutException. Retrying once..."
sleep 5
set +e
run_flow
retry_status=$?
set -e
exit "$retry_status"