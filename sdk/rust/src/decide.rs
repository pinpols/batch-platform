//! Pure decision core for the BYO worker SDK.
//!
//! Each function maps a protocol input (HTTP status, heartbeat directive, renew
//! response, capacity / stop signal) to a [`Decision`] whose fields match the
//! closed `then.expect` vocabulary in the conformance fixtures. No IO here: real
//! HTTP/Kafka wrappers call these and act on the result.
//!
//! Authoritative rules: wire-protocol.md §A (schemaVersion), §B (error codes),
//! §C (retry / backoff); byo-conformance-contract.md §2 (field semantics).

use crate::constants::SUPPORTED_SCHEMA_VERSIONS;
use crate::protocol::{HeartbeatHint, HeartbeatResponse, RenewResponse};

/// Default retry tuning (wire-protocol §C: base=200ms, maxAttempts=3).
pub const DEFAULT_RETRY_BASE_MS: i64 = 200;
pub const DEFAULT_RETRY_MAX_ATTEMPTS: i64 = 3;
/// Cumulative non-auth 4xx fail-fast threshold.
pub const CLIENT_ERROR_FAIL_FAST_THRESHOLD: i64 = 5;
/// `nextHeartbeatHint` sanity clamp lower bound (must not drift below 1s).
pub const MIN_HEARTBEAT_INTERVAL_MS: i64 = 1000;

/// Schema-version classification outcome (§A).
pub const ACCEPT: &str = "accept";
pub const REJECT: &str = "reject";

/// The unified decision result carrying every `then.expect` field.
///
/// Every field is `Option`/`Vec`: a `None` (or empty `Vec`) field is
/// unconstrained, so the conformance runner only asserts fields the fixture
/// actually specifies. `action` is always present.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Decision {
    pub action: String,
    pub retry: Option<bool>,
    pub fail_fast: Option<bool>,
    pub retry_backoff_ms: Option<Vec<i64>>,
    pub max_attempts: Option<i64>,
    pub fsm_transition: Option<String>,
    pub kafka: Option<String>,
    pub start_schedulers: Option<Vec<String>>,
    pub heartbeat_next_interval_ms: Option<i64>,
    pub effective_max_concurrent: Option<i64>,
    pub cancel_requested: Option<bool>,
    pub idempotent: Option<bool>,
    pub report_failure: Option<bool>,
    pub deactivate: Option<bool>,
    pub drain_then_deactivate: Option<bool>,
    pub resume_when_drained: Option<bool>,
    pub within_ms: Option<i64>,
}

impl Decision {
    fn with_action(action: &str) -> Self {
        Decision {
            action: action.to_string(),
            ..Default::default()
        }
    }
}

/// Compute the exponential backoff sleep sequence: `base * 2^(n-1)` for
/// `n = 1..=attempts`. base=200, attempts=3 -> `[200, 400, 800]`.
pub fn exponential_backoff(base_ms: i64, attempts: i64) -> Vec<i64> {
    let mut seq = Vec::with_capacity(attempts.max(0) as usize);
    let mut n = 1;
    while n <= attempts {
        seq.push(base_ms * (1 << (n - 1)));
        n += 1;
    }
    seq
}

// ---------------------------------------------------------------------------
// §B / §C — HTTP status classification
// ---------------------------------------------------------------------------

/// Classify an HTTP response from a control-plane call (wire-protocol §B/§C).
///
/// * `status` — HTTP status code (or 0 / negative for transport error)
/// * `client_error_count` — running count of prior non-auth 4xx errors (this
///   call increments it; fail-fast once it reaches the threshold)
/// * `base_ms` / `attempts` — tune the 5xx/transport backoff; pass `<= 0` to use
///   defaults.
pub fn classify_http(
    status: i64,
    client_error_count: i64,
    base_ms: i64,
    attempts: i64,
) -> Decision {
    let base_ms = if base_ms <= 0 {
        DEFAULT_RETRY_BASE_MS
    } else {
        base_ms
    };
    let attempts = if attempts <= 0 {
        DEFAULT_RETRY_MAX_ATTEMPTS
    } else {
        attempts
    };

    if (200..300).contains(&status) {
        // 2xx — success
        let mut d = Decision::with_action("success");
        d.retry = Some(false);
        d
    } else if status == 401 || status == 403 {
        // 401 / 403 — auth: fail-fast, never retry
        let mut d = Decision::with_action("fail-fast");
        d.fail_fast = Some(true);
        d.retry = Some(false);
        d
    } else if status == 404 {
        // 404 — give up this request, caller decides
        let mut d = Decision::with_action("not-found");
        d.retry = Some(false);
        d.fail_fast = Some(false);
        d
    } else if status == 409 {
        // 409 — idempotent success (already claimed / lease reclaimed)
        let mut d = Decision::with_action("idempotent-success");
        d.retry = Some(false);
        d.idempotent = Some(true);
        d.report_failure = Some(false);
        d
    } else if (400..500).contains(&status) {
        // other 4xx — count toward fail-fast threshold
        if client_error_count + 1 >= CLIENT_ERROR_FAIL_FAST_THRESHOLD {
            let mut d = Decision::with_action("fail-fast");
            d.fail_fast = Some(true);
            d.retry = Some(false);
            d
        } else {
            let mut d = Decision::with_action("client-error");
            d.retry = Some(false);
            d.fail_fast = Some(false);
            d
        }
    } else {
        // 5xx and transport errors (status <= 0 or >= 500) — exponential backoff
        let mut d = Decision::with_action("retry-then-drop");
        d.retry = Some(true);
        d.retry_backoff_ms = Some(exponential_backoff(base_ms, attempts));
        d.max_attempts = Some(attempts);
        d
    }
}

// ---------------------------------------------------------------------------
// §A — schemaVersion classification
// ---------------------------------------------------------------------------

/// Extract the leading `v<digits>` major prefix (equivalent to `^v\d+`), or
/// `None` if the string does not start with `v` followed by at least one digit.
fn schema_major(version: &str) -> Option<&str> {
    let bytes = version.as_bytes();
    if bytes.first() != Some(&b'v') {
        return None;
    }
    let mut end = 1;
    while end < bytes.len() && bytes[end].is_ascii_digit() {
        end += 1;
    }
    if end == 1 {
        // "v" with no following digit
        return None;
    }
    Some(&version[..end])
}

/// Decide whether a dispatch message's `schemaVersion` is processable (§A).
/// null/empty -> treated as v1 (accept); known major in
/// [`SUPPORTED_SCHEMA_VERSIONS`] -> accept; unknown major (v3+) -> reject.
pub fn classify_schema_version(version: Option<&str>) -> &'static str {
    let version = match version {
        None => return ACCEPT, // legacy orchestrator without the field -> v1
        Some("") => return ACCEPT,
        Some(v) => v,
    };
    // major = leading "v<digits>" prefix; tolerate suffixes like "v2-rc".
    let major = schema_major(version).unwrap_or(version);
    if SUPPORTED_SCHEMA_VERSIONS.contains(&major) {
        ACCEPT
    } else {
        REJECT
    }
}

// ---------------------------------------------------------------------------
// Heartbeat directive
// ---------------------------------------------------------------------------

/// Parse an ISO-8601 duration ("PT15S", "PT1M30S", "PT30S", "PT1H") to
/// milliseconds. Equivalent to
/// `^PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?$`.
///
/// Returns `Err` for malformed input or when no H/M/S component is present.
pub fn parse_iso8601_duration_ms(iso: &str) -> Result<i64, String> {
    let rest = iso
        .strip_prefix("PT")
        .ok_or_else(|| format!("invalid ISO-8601 duration: {iso}"))?;

    let mut hours: Option<f64> = None;
    let mut minutes: Option<f64> = None;
    let mut seconds: Option<f64> = None;

    let bytes = rest.as_bytes();
    let mut i = 0;
    // Components must appear in H, M, S order; each is `<number><unit>`.
    // Track the last unit seen to enforce ordering and reject duplicates.
    let mut last_unit_rank = 0u8; // H=1, M=2, S=3
    while i < bytes.len() {
        // parse a number: digits with an optional single '.' fractional part
        let start = i;
        let mut seen_dot = false;
        while i < bytes.len() {
            let c = bytes[i];
            if c.is_ascii_digit() {
                i += 1;
            } else if c == b'.' && !seen_dot {
                seen_dot = true;
                i += 1;
            } else {
                break;
            }
        }
        if i == start {
            return Err(format!("invalid ISO-8601 duration: {iso}"));
        }
        let num_str = &rest[start..i];
        // a bare '.' or trailing-only dot is not a valid float component
        let value: f64 = num_str
            .parse()
            .map_err(|_| format!("invalid ISO-8601 duration: {iso}"))?;

        if i >= bytes.len() {
            return Err(format!("invalid ISO-8601 duration: {iso}"));
        }
        let unit = bytes[i];
        i += 1;
        let rank = match unit {
            b'H' => 1,
            b'M' => 2,
            b'S' => 3,
            _ => return Err(format!("invalid ISO-8601 duration: {iso}")),
        };
        if rank <= last_unit_rank {
            return Err(format!("invalid ISO-8601 duration: {iso}"));
        }
        last_unit_rank = rank;
        match unit {
            b'H' => hours = Some(value),
            b'M' => minutes = Some(value),
            b'S' => seconds = Some(value),
            _ => unreachable!(),
        }
    }

    if hours.is_none() && minutes.is_none() && seconds.is_none() {
        return Err(format!("invalid ISO-8601 duration: {iso}"));
    }

    let h = hours.unwrap_or(0.0);
    let m = minutes.unwrap_or(0.0);
    let s = seconds.unwrap_or(0.0);
    let total_seconds = h * 3600.0 + m * 60.0 + s;
    let total_millis = total_seconds * 1000.0;
    let rounded_millis = total_millis.round();
    Ok(rounded_millis as i64)
}

/// Normalize a `nextHeartbeatHint` (ISO duration string or raw seconds) to ms,
/// clamped to [`MIN_HEARTBEAT_INTERVAL_MS`]. Returns `None` when no usable hint
/// is present.
fn hint_to_ms(hint: &HeartbeatHint) -> Option<i64> {
    let ms = match hint {
        HeartbeatHint::Iso(s) => {
            if s.is_empty() {
                return None;
            }
            match parse_iso8601_duration_ms(s) {
                Ok(v) => v,
                Err(_) => return None,
            }
        }
        HeartbeatHint::Seconds(secs) => (secs * 1000.0) as i64,
    };
    Some(ms.max(MIN_HEARTBEAT_INTERVAL_MS))
}

/// Apply a heartbeat reverse-directive (wire-protocol §2.1). Precedence:
/// shouldDrain/DRAINING > PAUSED > NORMAL/DEGRADED. `nextHeartbeatHint` is
/// orthogonal and applied whenever present.
pub fn apply_heartbeat_directive(resp: &HeartbeatResponse) -> Decision {
    let mut d = Decision::with_action("apply-directive");

    let status = resp.platform_status.as_deref().unwrap_or("");
    let draining = resp.should_drain == Some(true);

    if draining || status == "DRAINING" {
        d.fsm_transition = Some("DRAINING".to_string());
        d.kafka = Some("pause".to_string());
        d.drain_then_deactivate = Some(true);
    } else if status == "PAUSED" {
        d.fsm_transition = Some("PAUSED".to_string());
        d.kafka = Some("pause".to_string());
    } else if status == "NORMAL" {
        d.fsm_transition = Some("NORMAL".to_string());
        d.kafka = Some("none".to_string());
    } else if status == "DEGRADED" {
        d.fsm_transition = Some("DEGRADED".to_string());
        d.kafka = Some("none".to_string());
    }

    if let Some(hint) = &resp.next_heartbeat_hint {
        if let Some(ms) = hint_to_ms(hint) {
            d.heartbeat_next_interval_ms = Some(ms);
        }
    }

    // §2.1 dynamic backpressure: platform-suggested concurrency cap. Only a
    // positive value constrains; null/absent leaves local config in effect.
    if let Some(n) = resp.desired_max_concurrent {
        if n > 0 {
            d.effective_max_concurrent = Some(n);
        }
    }

    d
}

/// Classify a heartbeat / leaseRenew transport failure (wire-protocol §C
/// exemption). Unlike register/claim/report (which run the full exponential-retry
/// sequence), heartbeat and leaseRenew do NOT back off internally on a single
/// failure — they skip this tick and retry on the next scheduled tick. So a 503
/// (or any transport-level failure) yields a single attempt with no retry. (A 4xx
/// like 404 on renew is still classified by [`classify_http`] → not-found.)
pub fn classify_heartbeat_renew_error() -> Decision {
    let mut d = Decision::with_action("retry-then-drop");
    d.retry = Some(false);
    d.max_attempts = Some(1);
    d
}

/// Decide what to do with a freshly received Kafka dispatch message whose
/// taskType is in the platform's `pausedTaskTypes` set (wire-protocol §2.1). A
/// paused taskType is dropped WITHOUT committing the offset (platform redelivers
/// after unpausing); a non-paused taskType is processed (`kafka:none`).
pub fn decide_paused_task_type(task_type: &str, paused_task_types: &[String]) -> Decision {
    let mut d = Decision::with_action("apply-directive");
    if paused_task_types.iter().any(|t| t == task_type) {
        d.kafka = Some("drop-message".to_string());
    } else {
        d.kafka = Some("none".to_string());
    }
    d
}

// ---------------------------------------------------------------------------
// Lease renew
// ---------------------------------------------------------------------------

/// Apply a lease-renew response (wire-protocol §2.2).
pub fn apply_renew(resp: &RenewResponse) -> Decision {
    if resp.cancel_requested == Some(true) {
        let mut d = Decision::with_action("cancel");
        d.cancel_requested = Some(true);
        d
    } else {
        Decision::with_action("none")
    }
}

// ---------------------------------------------------------------------------
// Capacity backpressure
// ---------------------------------------------------------------------------

/// Decide Kafka backpressure on a freshly received message given current
/// concurrency and whether the assignment is already paused.
///
/// Hysteresis (aligned with Java `KafkaTaskConsumer.applyBackpressure`): pause
/// when in-flight has reached `max_concurrent`; resume only once in-flight drops
/// BELOW `max_concurrent / 2` (integer division, floored at 1). Pulling the
/// pause / resume thresholds apart prevents in-flight from thrashing pause/resume
/// in the max-1 / max band, where every resume would trigger a fresh poll burst.
///
/// - `in_flight >= max_concurrent`             -> backpressure / pause (idempotent if already paused)
/// - `currently_paused && in_flight < max/2`   -> backpressure / resume
/// - otherwise                                 -> none (stay paused in the `[max/2, max)` band)
pub fn decide_backpressure(
    in_flight: i64,
    max_concurrent: i64,
    currently_paused: bool,
) -> Decision {
    if in_flight >= max_concurrent {
        let mut d = Decision::with_action("backpressure");
        d.kafka = Some("pause".to_string());
        d.resume_when_drained = Some(true);
        d
    } else if currently_paused && in_flight < resume_threshold(max_concurrent) {
        let mut d = Decision::with_action("backpressure");
        d.kafka = Some("resume".to_string());
        d
    } else {
        Decision::with_action("none")
    }
}

/// Hysteresis low-water mark: in-flight must fall strictly below it to resume.
/// `max_concurrent / 2` (integer division), floored at 1 so a `max_concurrent`
/// of 1 still has a reachable resume point.
fn resume_threshold(max_concurrent: i64) -> i64 {
    (max_concurrent / 2).max(1)
}

// ---------------------------------------------------------------------------
// Graceful stop
// ---------------------------------------------------------------------------

/// Build the graceful-stop plan (wire-protocol §4 stop sequence).
pub fn plan_stop(timeout_ms: i64) -> Decision {
    let mut d = Decision::with_action("graceful-stop");
    d.kafka = Some("wakeup".to_string());
    d.deactivate = Some(true);
    d.drain_then_deactivate = Some(true);
    d.within_ms = Some(timeout_ms);
    d
}

// ---------------------------------------------------------------------------
// Register
// ---------------------------------------------------------------------------

/// Decide the register success path (wire-protocol §4). 200 is success whether
/// the platform created a fresh record or idempotently reused an existing one;
/// pass `idempotent = true` when the (tenant, workerCode) already existed.
pub fn decide_register(idempotent: bool) -> Decision {
    let mut d = Decision::with_action("register-online");
    d.fsm_transition = Some("NORMAL".to_string());
    d.start_schedulers = Some(vec!["heartbeat".to_string(), "leaseRenew".to_string()]);
    d.kafka = Some("subscribe".to_string());
    if idempotent {
        d.idempotent = Some(true);
    }
    d
}

// ---------------------------------------------------------------------------
// Outgoing request construction (request-side conformance)
// ---------------------------------------------------------------------------
//
// These builders model the OUTGOING request body + headers the SDK would send
// for register / claim / renew / report. They mirror the Java wire DTOs
// (RegisterRequest / ClaimRequest / RenewRequest / ReportRequest) and the
// platform HTTP client header policy. The conformance runner drives them from a
// fixture's given.config + given.state.request and asserts requestBodyIncludes
// / requestBodyExcludes / requestHeaders. This is what locks the report
// field-name red-line (outputs/success:bool, not output/errorClass/status) and
// the partitionInvocationId pass-through across every language.

use std::collections::BTreeMap;

/// A request-body value (a std-only JSON-ish leaf/tree the runner can compare).
#[derive(Debug, Clone, PartialEq)]
pub enum BodyValue {
    Bool(bool),
    Num(f64),
    Str(String),
    Obj(BTreeMap<String, BodyValue>),
}

/// Boot-config subset the request builders read.
#[derive(Debug, Clone, Default)]
pub struct RequestBuildConfig {
    pub tenant_id: String,
    pub worker_code: String,
    pub api_key: Option<String>,
    pub max_concurrent_tasks: Option<i64>,
}

/// Report-specific payload (success/outputs/errorCode/...) from the fixture.
#[derive(Debug, Clone, Default)]
pub struct ReportPayload {
    pub success: Option<bool>,
    pub outputs: Option<BTreeMap<String, BodyValue>>,
    pub error_code: Option<String>,
    pub result_summary: Option<String>,
    pub failure_class: Option<String>,
}

/// Describes which outgoing call to build (from given.state.request).
#[derive(Debug, Clone)]
pub enum RequestSpec {
    Register,
    /// claim/renew share the same body shape (tenantId/workerId/partitionInvocationId).
    ClaimOrRenew {
        partition_invocation_id: Option<String>,
        idempotency_key: Option<String>,
    },
    Report {
        task_id: Option<i64>,
        partition_invocation_id: Option<String>,
        idempotency_key: Option<String>,
        report: ReportPayload,
    },
}

/// The built request: ordered body + headers.
#[derive(Debug, Clone)]
pub struct OutgoingRequest {
    pub body: BTreeMap<String, BodyValue>,
    pub headers: BTreeMap<String, String>,
}

fn base_headers(cfg: &RequestBuildConfig) -> BTreeMap<String, String> {
    let mut h = BTreeMap::new();
    h.insert("Content-Type".to_string(), "application/json".to_string());
    h.insert("X-Batch-Tenant-Id".to_string(), cfg.tenant_id.clone());
    if let Some(key) = cfg.api_key.as_ref().filter(|k| !k.is_empty()) {
        h.insert("X-Batch-Api-Key".to_string(), key.clone());
    }
    h
}

fn idempotency_key(provided: &Option<String>) -> String {
    match provided {
        Some(k) if !k.is_empty() => k.clone(),
        _ => format!("rs-{}", crate::random::uuid_v4()),
    }
}

/// Build the outgoing request (body + headers) for a register/claim/renew/report
/// call. Field names and NON_NULL omission mirror the platform wire DTOs; apiKey
/// lives only in the header, never the body.
pub fn build_request(spec: &RequestSpec, cfg: &RequestBuildConfig) -> OutgoingRequest {
    let mut headers = base_headers(cfg);
    let mut body: BTreeMap<String, BodyValue> = BTreeMap::new();
    match spec {
        RequestSpec::Register => {
            body.insert("tenantId".into(), BodyValue::Str(cfg.tenant_id.clone()));
            body.insert("workerCode".into(), BodyValue::Str(cfg.worker_code.clone()));
            body.insert(
                "workerGroup".into(),
                BodyValue::Str("sdk-self-hosted".into()),
            );
            body.insert("status".into(), BodyValue::Str("RUNNING".into()));
            if let Some(max_concurrent) = cfg.max_concurrent_tasks.filter(|value| *value > 0) {
                body.insert(
                    "maxConcurrent".into(),
                    BodyValue::Num(max_concurrent as f64),
                );
            }
        }
        RequestSpec::ClaimOrRenew {
            partition_invocation_id,
            idempotency_key: idk,
        } => {
            body.insert("tenantId".into(), BodyValue::Str(cfg.tenant_id.clone()));
            body.insert("workerId".into(), BodyValue::Str(cfg.worker_code.clone()));
            if let Some(inv) = partition_invocation_id {
                body.insert("partitionInvocationId".into(), BodyValue::Str(inv.clone()));
            }
            headers.insert("Idempotency-Key".into(), idempotency_key(idk));
        }
        RequestSpec::Report {
            task_id,
            partition_invocation_id,
            idempotency_key: idk,
            report,
        } => {
            body.insert("tenantId".into(), BodyValue::Str(cfg.tenant_id.clone()));
            body.insert("workerId".into(), BodyValue::Str(cfg.worker_code.clone()));
            if let Some(t) = task_id {
                body.insert("taskId".into(), BodyValue::Num(*t as f64));
            }
            if let Some(inv) = partition_invocation_id {
                body.insert("partitionInvocationId".into(), BodyValue::Str(inv.clone()));
            }
            if let Some(s) = report.success {
                body.insert("success".into(), BodyValue::Bool(s));
            }
            if let Some(o) = report.outputs.as_ref() {
                body.insert("outputs".into(), BodyValue::Obj(o.clone()));
            }
            if let Some(c) = report.error_code.as_ref() {
                body.insert("errorCode".into(), BodyValue::Str(c.clone()));
            }
            if let Some(rs) = report.result_summary.as_ref() {
                body.insert(
                    "resultSummary".into(),
                    BodyValue::Str(truncate_result_summary(rs)),
                );
            }
            if let Some(fc) = report.failure_class.as_ref() {
                body.insert("failureClass".into(), BodyValue::Str(fc.clone()));
            }
            headers.insert("Idempotency-Key".into(), idempotency_key(idk));
        }
    }
    OutgoingRequest { body, headers }
}

const MAX_RESULT_SUMMARY_UTF16_UNITS: usize = 4 * 1024;
const MAX_CODE_ENVELOPE_UTF16_UNITS: usize = 512;
const TRUNCATED_SUFFIX: &str = "...";

/// Truncates a report `resultSummary` to at most 4096 UTF-16 code units
/// (matching Java `@Size(max = 4 * 1024)` on `TaskExecutionReportDto`) while
/// guaranteeing valid JSON for any valid JSON input (including objects with
/// extra non-string fields, arrays, and escaped UTF-16 surrogate pairs).
pub fn truncate_result_summary(raw: &str) -> String {
    if utf16_len(raw) <= MAX_RESULT_SUMMARY_UTF16_UNITS {
        return raw.to_string();
    }
    if let Some((code_opt, msg_opt)) = parse_json_object_code_message(raw) {
        let code = code_opt.as_deref().unwrap_or("TRUNCATED");
        let message = msg_opt.as_deref().unwrap_or(raw);
        return build_result_summary_json(code, message);
    }
    if is_valid_json_value(raw) {
        return build_result_summary_json("TRUNCATED", raw);
    }
    truncate_utf16_str(raw, MAX_RESULT_SUMMARY_UTF16_UNITS)
}

/// Builds a `{"code":"...","message":"..."}` JSON string whose UTF-16 length is
/// guaranteed `<= 4096` code units even when `code` or `message` contains
/// multi-byte or escaped characters.
pub fn build_result_summary_json(code: &str, message: &str) -> String {
    let escaped_code = fit_escaped_code(code);
    let full = format!(
        "{{\"code\":\"{}\",\"message\":\"{}\"}}",
        escaped_code,
        escape_json_str(message)
    );
    if utf16_len(&full) <= MAX_RESULT_SUMMARY_UTF16_UNITS {
        return full;
    }
    let chars: Vec<char> = message.chars().collect();
    let mut low: usize = 0;
    let mut high: usize = chars.len();
    let mut best = format!("{{\"code\":\"{}\",\"message\":\"\"}}", escaped_code);
    while low <= high {
        let mid = (low + high) / 2;
        let mut prefix: String = chars[..mid].iter().collect();
        prefix.push_str(TRUNCATED_SUFFIX);
        let candidate = format!(
            "{{\"code\":\"{}\",\"message\":\"{}\"}}",
            escaped_code,
            escape_json_str(&prefix)
        );
        if utf16_len(&candidate) <= MAX_RESULT_SUMMARY_UTF16_UNITS {
            best = candidate;
            low = mid + 1;
        } else if mid == 0 {
            break;
        } else {
            high = mid - 1;
        }
    }
    best
}

fn fit_escaped_code(code: &str) -> String {
    let escaped = escape_json_str(code);
    let envelope = format!("{{\"code\":\"{}\",\"message\":\"\"}}", escaped);
    if utf16_len(&envelope) <= MAX_CODE_ENVELOPE_UTF16_UNITS {
        return escaped;
    }
    let chars: Vec<char> = code.chars().collect();
    let mut low: usize = 0;
    let mut high: usize = chars.len();
    let mut best = escape_json_str(TRUNCATED_SUFFIX);
    while low <= high {
        let mid = (low + high) / 2;
        let mut prefix: String = chars[..mid].iter().collect();
        prefix.push_str(TRUNCATED_SUFFIX);
        let esc = escape_json_str(&prefix);
        let candidate = format!("{{\"code\":\"{}\",\"message\":\"\"}}", esc);
        if utf16_len(&candidate) <= MAX_CODE_ENVELOPE_UTF16_UNITS {
            best = esc;
            low = mid + 1;
        } else if mid == 0 {
            break;
        } else {
            high = mid - 1;
        }
    }
    best
}

fn utf16_len(s: &str) -> usize {
    s.encode_utf16().count()
}

fn truncate_utf16_str(s: &str, max_units: usize) -> String {
    if utf16_len(s) <= max_units {
        return s.to_string();
    }
    let budget = max_units.saturating_sub(utf16_len(TRUNCATED_SUFFIX));
    let mut out = String::new();
    let mut used = 0usize;
    for ch in s.chars() {
        let w = ch.len_utf16();
        if used + w > budget {
            break;
        }
        out.push(ch);
        used += w;
    }
    out.push_str(TRUNCATED_SUFFIX);
    out
}

fn escape_json_str(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

/// Parses any valid RFC 8259 JSON object and extracts top-level string `code`
/// and `message` fields if present while validating and skipping arbitrary
/// extra fields (numbers, booleans, nulls, nested arrays/objects).
fn parse_json_object_code_message(raw: &str) -> Option<(Option<String>, Option<String>)> {
    let trimmed = raw.trim();
    if !trimmed.starts_with('{') || !trimmed.ends_with('}') {
        return None;
    }
    let bytes = trimmed.as_bytes();
    let mut i = 1usize;
    let mut code: Option<String> = None;
    let mut message: Option<String> = None;
    let mut expect_entry = false;
    loop {
        i = skip_ws(bytes, i);
        if i >= bytes.len() {
            return None;
        }
        if bytes[i] == b'}' {
            if expect_entry || i + 1 != bytes.len() {
                return None;
            }
            break;
        }
        let (key, next) = read_json_string(trimmed, i)?;
        i = skip_ws(bytes, next);
        if i >= bytes.len() || bytes[i] != b':' {
            return None;
        }
        i = skip_ws(bytes, i + 1);
        if i >= bytes.len() {
            return None;
        }
        if (key == "code" || key == "message") && bytes[i] == b'"' {
            let (val, next) = read_json_string(trimmed, i)?;
            i = next;
            if key == "code" {
                code = Some(val);
            } else {
                message = Some(val);
            }
        } else {
            i = skip_json_value(trimmed, i)?;
        }
        i = skip_ws(bytes, i);
        if i >= bytes.len() {
            return None;
        }
        if bytes[i] == b',' {
            i += 1;
            expect_entry = true;
        } else if bytes[i] == b'}' {
            if i + 1 != bytes.len() {
                return None;
            }
            break;
        } else {
            return None;
        }
    }
    Some((code, message))
}

fn is_valid_json_value(raw: &str) -> bool {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return false;
    }
    matches!(skip_json_value(trimmed, 0), Some(end) if end == trimmed.len())
}

fn skip_ws(bytes: &[u8], mut i: usize) -> usize {
    while i < bytes.len() && matches!(bytes[i], b' ' | b'\t' | b'\r' | b'\n') {
        i += 1;
    }
    i
}

/// Iterative RFC 8259 JSON value skipper with an explicit heap stack, supporting
/// arbitrarily deep nesting without recursion depth limits or stack overflow.
fn skip_json_value(s: &str, start: usize) -> Option<usize> {
    #[derive(Clone, Copy)]
    enum Container {
        Object,
        Array,
    }

    let bytes = s.as_bytes();
    let mut i = skip_ws(bytes, start);
    let mut stack: Vec<Container> = Vec::new();

    'value: loop {
        i = skip_ws(bytes, i);
        if i >= bytes.len() {
            return None;
        }
        match bytes[i] {
            b'"' => {
                let (_, next) = read_json_string(s, i)?;
                i = next;
            }
            b'{' => {
                i = skip_ws(bytes, i + 1);
                if i >= bytes.len() {
                    return None;
                }
                if bytes[i] == b'}' {
                    i += 1;
                } else {
                    stack.push(Container::Object);
                    let (_, next) = read_json_string(s, i)?;
                    i = skip_ws(bytes, next);
                    if i >= bytes.len() || bytes[i] != b':' {
                        return None;
                    }
                    i += 1;
                    continue 'value;
                }
            }
            b'[' => {
                i = skip_ws(bytes, i + 1);
                if i >= bytes.len() {
                    return None;
                }
                if bytes[i] == b']' {
                    i += 1;
                } else {
                    stack.push(Container::Array);
                    continue 'value;
                }
            }
            b't' if s[i..].starts_with("true") => i += 4,
            b'f' if s[i..].starts_with("false") => i += 5,
            b'n' if s[i..].starts_with("null") => i += 4,
            b'-' | b'0'..=b'9' => i = skip_json_number(bytes, i)?,
            _ => return None,
        }

        loop {
            let Some(&top) = stack.last() else {
                return Some(i);
            };
            i = skip_ws(bytes, i);
            if i >= bytes.len() {
                return None;
            }
            match top {
                Container::Object => {
                    if bytes[i] == b',' {
                        i = skip_ws(bytes, i + 1);
                        let (_, next) = read_json_string(s, i)?;
                        i = skip_ws(bytes, next);
                        if i >= bytes.len() || bytes[i] != b':' {
                            return None;
                        }
                        i += 1;
                        continue 'value;
                    } else if bytes[i] == b'}' {
                        i += 1;
                        stack.pop();
                    } else {
                        return None;
                    }
                }
                Container::Array => {
                    if bytes[i] == b',' {
                        i += 1;
                        continue 'value;
                    } else if bytes[i] == b']' {
                        i += 1;
                        stack.pop();
                    } else {
                        return None;
                    }
                }
            }
        }
    }
}

fn skip_json_number(bytes: &[u8], mut i: usize) -> Option<usize> {
    if i < bytes.len() && bytes[i] == b'-' {
        i += 1;
    }
    if i >= bytes.len() {
        return None;
    }
    if bytes[i] == b'0' {
        i += 1;
    } else if bytes[i].is_ascii_digit() {
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
        }
    } else {
        return None;
    }
    if i < bytes.len() && bytes[i] == b'.' {
        i += 1;
        let frac_start = i;
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
        }
        if i == frac_start {
            return None;
        }
    }
    if i < bytes.len() && matches!(bytes[i], b'e' | b'E') {
        i += 1;
        if i < bytes.len() && matches!(bytes[i], b'+' | b'-') {
            i += 1;
        }
        let exp_start = i;
        while i < bytes.len() && bytes[i].is_ascii_digit() {
            i += 1;
        }
        if i == exp_start {
            return None;
        }
    }
    Some(i)
}

fn read_hex4(iter: &mut std::str::CharIndices<'_>) -> Option<u32> {
    let mut hex = String::with_capacity(4);
    for _ in 0..4 {
        hex.push(iter.next()?.1);
    }
    u32::from_str_radix(&hex, 16).ok()
}

fn read_json_string(s: &str, start: usize) -> Option<(String, usize)> {
    let bytes = s.as_bytes();
    if start >= bytes.len() || bytes[start] != b'"' {
        return None;
    }
    let mut out = String::new();
    let mut iter = s[start + 1..].char_indices();
    while let Some((off, ch)) = iter.next() {
        match ch {
            '"' => return Some((out, start + 1 + off + 1)),
            '\\' => {
                let (_, esc) = iter.next()?;
                match esc {
                    '"' => out.push('"'),
                    '\\' => out.push('\\'),
                    '/' => out.push('/'),
                    'n' => out.push('\n'),
                    'r' => out.push('\r'),
                    't' => out.push('\t'),
                    'b' => out.push('\u{0008}'),
                    'f' => out.push('\u{000C}'),
                    'u' => {
                        let cp = read_hex4(&mut iter)?;
                        if (0xD800..=0xDBFF).contains(&cp) {
                            let (_, slash) = iter.next()?;
                            let (_, u_ch) = iter.next()?;
                            if slash != '\\' || u_ch != 'u' {
                                return None;
                            }
                            let low = read_hex4(&mut iter)?;
                            if !(0xDC00..=0xDFFF).contains(&low) {
                                return None;
                            }
                            let combined = 0x10000 + (((cp - 0xD800) << 10) | (low - 0xDC00));
                            out.push(char::from_u32(combined)?);
                        } else if (0xDC00..=0xDFFF).contains(&cp) {
                            return None;
                        } else {
                            out.push(char::from_u32(cp)?);
                        }
                    }
                    _ => return None,
                }
            }
            c if (c as u32) < 0x20 => return None,
            c => out.push(c),
        }
    }
    None
}

// ---------------------------------------------------------------------------
// Unit tests — edge cases ported from the TS/Go reference (decide parity).
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::HeartbeatHint;

    #[test]
    fn truncate_result_summary_caps_oversized_payload_at_4096_utf16_units() {
        let oversized = "🚀".repeat(3_000);
        let truncated = truncate_result_summary(&oversized);
        assert!(truncated.encode_utf16().count() <= MAX_RESULT_SUMMARY_UTF16_UNITS);
        assert!(truncated.ends_with("..."));
    }

    #[test]
    fn truncate_result_summary_preserves_valid_json_for_oversized_code_message_object() {
        let raw = format!(
            "{{\"code\":\"EXECUTION_FAILED\",\"message\":\"{}\"}}",
            "🚀".repeat(3_000)
        );
        let truncated = truncate_result_summary(&raw);
        assert!(truncated.encode_utf16().count() <= MAX_RESULT_SUMMARY_UTF16_UNITS);
        assert!(is_valid_json_value(&truncated));
        let (code, msg) = parse_json_object_code_message(&truncated).expect("valid JSON object");
        assert_eq!(code.as_deref(), Some("EXECUTION_FAILED"));
        assert!(msg.as_deref().unwrap().ends_with("..."));
    }

    #[test]
    fn truncate_result_summary_decodes_json_surrogate_pairs_and_preserves_valid_json() {
        let escaped_rocket = "\\uD83D\\uDE80";
        let raw = format!(
            "{{\"code\":\"EXECUTION_FAILED\",\"message\":\"{}\"}}",
            escaped_rocket.repeat(3_000)
        );
        let truncated = truncate_result_summary(&raw);
        assert!(truncated.encode_utf16().count() <= MAX_RESULT_SUMMARY_UTF16_UNITS);
        assert!(is_valid_json_value(&truncated));
        let (code, msg) = parse_json_object_code_message(&truncated).expect("valid JSON object");
        assert_eq!(code.as_deref(), Some("EXECUTION_FAILED"));
        let msg = msg.unwrap();
        assert!(msg.starts_with('🚀'));
        assert!(msg.ends_with("..."));
    }

    #[test]
    fn truncate_result_summary_keeps_valid_json_when_object_has_extra_fields_or_long_code() {
        // 带额外数值与嵌套字段的超长 JSON 不得退化为截断残缺文本
        let with_extra = format!(
            "{{\"code\":\"EXECUTION_FAILED\",\"count\":42,\"nested\":{{\"ok\":true,\"items\":[1,2.5,-3e2,null]}},\"message\":\"{}\"}}",
            "x".repeat(5_000)
        );
        let truncated = truncate_result_summary(&with_extra);
        assert!(truncated.encode_utf16().count() <= MAX_RESULT_SUMMARY_UTF16_UNITS);
        assert!(is_valid_json_value(&truncated));
        let (code, msg) = parse_json_object_code_message(&truncated).expect("valid JSON object");
        assert_eq!(code.as_deref(), Some("EXECUTION_FAILED"));
        assert!(msg.as_deref().unwrap().ends_with("..."));

        // 无 code/message 字段的任意超长 JSON 同样转为合法 JSON 摘要
        let arbitrary = format!("{{\"detail\":\"{}\",\"count\":7}}", "a".repeat(5_000));
        let truncated_arb = truncate_result_summary(&arbitrary);
        assert!(truncated_arb.encode_utf16().count() <= MAX_RESULT_SUMMARY_UTF16_UNITS);
        assert!(is_valid_json_value(&truncated_arb));
        let (arb_code, arb_msg) =
            parse_json_object_code_message(&truncated_arb).expect("valid JSON object");
        assert_eq!(arb_code.as_deref(), Some("TRUNCATED"));
        assert!(arb_msg.as_deref().unwrap().ends_with("..."));

        // 超长 code 也必须被安全截断在 4096 UTF-16 单元内
        let long_code = build_result_summary_json(&"汉".repeat(2_000), "");
        assert!(long_code.encode_utf16().count() <= MAX_RESULT_SUMMARY_UTF16_UNITS);
        assert!(is_valid_json_value(&long_code));

        // 超过 64 层嵌套（例如 100 层）的超长 JSON 同样必须迭代解析并输出合法 JSON 摘要
        let deep_open = "{\"a\":".repeat(100);
        let deep_close = "}".repeat(100);
        let deep_json = format!("{}\"{}\"{}", deep_open, "z".repeat(5_000), deep_close);
        let truncated_deep = truncate_result_summary(&deep_json);
        assert!(truncated_deep.encode_utf16().count() <= MAX_RESULT_SUMMARY_UTF16_UNITS);
        assert!(is_valid_json_value(&truncated_deep));
        let (deep_code, deep_msg) =
            parse_json_object_code_message(&truncated_deep).expect("valid JSON object");
        assert_eq!(deep_code.as_deref(), Some("TRUNCATED"));
        assert!(deep_msg.as_deref().unwrap().ends_with("..."));
    }

    #[test]
    fn classify_http_404_not_found() {
        let d = classify_http(404, 0, 0, 0);
        assert_eq!(d.action, "not-found");
        assert_eq!(d.retry, Some(false));
    }

    #[test]
    fn classify_http_fifth_non_auth_4xx_fail_fast() {
        // 4 prior non-auth 4xx already seen -> this (the 5th) hits the threshold.
        let d = classify_http(400, 4, 0, 0);
        assert_eq!(d.action, "fail-fast");
        assert_eq!(d.fail_fast, Some(true));
        assert_eq!(d.retry, Some(false));
    }

    #[test]
    fn classify_http_4xx_below_threshold_is_client_error() {
        let d = classify_http(400, 0, 0, 0);
        assert_eq!(d.action, "client-error");
    }

    #[test]
    fn classify_http_auth_fail_fast() {
        for status in [401, 403] {
            let d = classify_http(status, 0, 0, 0);
            assert_eq!(d.action, "fail-fast");
            assert_eq!(d.fail_fast, Some(true));
            assert_eq!(d.retry, Some(false));
        }
    }

    #[test]
    fn classify_http_409_idempotent_success() {
        let d = classify_http(409, 0, 0, 0);
        assert_eq!(d.action, "idempotent-success");
        assert_eq!(d.idempotent, Some(true));
        assert_eq!(d.report_failure, Some(false));
        assert_eq!(d.retry, Some(false));
    }

    #[test]
    fn classify_http_transport_and_status_zero_retry_then_drop() {
        for status in [0, -1, 500, 503] {
            let d = classify_http(status, 0, 0, 0);
            assert_eq!(d.action, "retry-then-drop", "status {status}");
            assert_eq!(d.retry, Some(true), "status {status}");
            assert_eq!(
                d.retry_backoff_ms,
                Some(vec![200, 400, 800]),
                "status {status}"
            );
            assert_eq!(d.max_attempts, Some(3), "status {status}");
        }
    }

    #[test]
    fn classify_schema_version_cases() {
        let cases = [
            ("v3", "reject"),    // unknown major
            ("v2-rc", "accept"), // suffix tolerated, major v2 known
            ("", "accept"),      // empty -> v1
            ("v1", "accept"),
            ("v2", "accept"),
            ("banana", "reject"),
        ];
        for (input, want) in cases {
            assert_eq!(
                classify_schema_version(Some(input)),
                want,
                "input {input:?}"
            );
        }
        // null/absent -> accept
        assert_eq!(classify_schema_version(None), "accept");
    }

    #[test]
    fn exponential_backoff_default() {
        assert_eq!(exponential_backoff(200, 3), vec![200, 400, 800]);
    }

    #[test]
    fn parse_iso8601_duration_cases() {
        let cases = [
            ("PT15S", 15000),
            ("PT30S", 30000),
            ("PT1M30S", 90000),
            ("PT1H", 3600000),
        ];
        for (input, want) in cases {
            assert_eq!(
                parse_iso8601_duration_ms(input).unwrap(),
                want,
                "input {input}"
            );
        }
        assert!(parse_iso8601_duration_ms("garbage").is_err());
    }

    #[test]
    fn apply_heartbeat_directive_hint_clamp() {
        // raw seconds below 1s must clamp to 1000ms.
        let resp = HeartbeatResponse {
            next_heartbeat_hint: Some(HeartbeatHint::Seconds(0.0)),
            ..Default::default()
        };
        let d = apply_heartbeat_directive(&resp);
        assert_eq!(d.heartbeat_next_interval_ms, Some(1000));
    }

    #[test]
    fn apply_heartbeat_directive_draining_precedence() {
        let resp = HeartbeatResponse {
            platform_status: Some("PAUSED".to_string()),
            should_drain: Some(true),
            ..Default::default()
        };
        let d = apply_heartbeat_directive(&resp);
        assert_eq!(d.fsm_transition.as_deref(), Some("DRAINING"));
        assert_eq!(d.kafka.as_deref(), Some("pause"));
        assert_eq!(d.drain_then_deactivate, Some(true));
    }

    #[test]
    fn apply_renew_cancel_and_none() {
        let cancel = apply_renew(&RenewResponse {
            cancel_requested: Some(true),
            ..Default::default()
        });
        assert_eq!(cancel.action, "cancel");
        assert_eq!(cancel.cancel_requested, Some(true));

        let none = apply_renew(&RenewResponse::default());
        assert_eq!(none.action, "none");
        assert_eq!(none.cancel_requested, None);
    }

    #[test]
    fn decide_backpressure_pause_and_none() {
        let paused = decide_backpressure(4, 4, false);
        assert_eq!(paused.action, "backpressure");
        assert_eq!(paused.kafka.as_deref(), Some("pause"));
        assert_eq!(paused.resume_when_drained, Some(true));

        let none = decide_backpressure(2, 4, false);
        assert_eq!(none.action, "none");
    }

    /// max/2 hysteresis (#8), aligned with Java
    /// `KafkaTaskConsumer.applyBackpressure`: pause >= max; resume only when
    /// in-flight drops below max/2; stay paused in the `[max/2, max)` band so the
    /// max-1 / max boundary does not thrash pause/resume.
    #[test]
    fn decide_backpressure_hysteresis() {
        // (in_flight, max, currently_paused) -> (action, kafka)
        let cases: &[(i64, i64, bool, &str, Option<&str>)] = &[
            // pause edge: at or over capacity always pauses (fixture 11 contract).
            (4, 4, false, "backpressure", Some("pause")),
            (5, 4, false, "backpressure", Some("pause")),
            // already paused, at capacity -> still pause (idempotent), never resume.
            (4, 4, true, "backpressure", Some("pause")),
            // max-1 just below cap while paused: must NOT resume (in hysteresis band).
            (3, 4, true, "none", None),
            // in the [max/2, max) band while paused: hold paused, no flapping.
            (2, 4, true, "none", None),
            // drop below max/2 while paused -> resume.
            (1, 4, true, "backpressure", Some("resume")),
            // not paused and below cap -> nothing to do.
            (1, 4, false, "none", None),
            // max=10 ladder mirrors the Java hysteresis test: 6 holds, 5 holds, 4 resumes.
            (6, 10, true, "none", None),
            (5, 10, true, "none", None),
            (4, 10, true, "backpressure", Some("resume")),
            // max=1 floors resume threshold at 1: inflight 0 resumes.
            (0, 1, true, "backpressure", Some("resume")),
        ];
        for &(in_flight, max, paused, action, kafka) in cases {
            let d = decide_backpressure(in_flight, max, paused);
            assert_eq!(
                d.action, action,
                "action for in_flight={in_flight} max={max} paused={paused}"
            );
            assert_eq!(
                d.kafka.as_deref(),
                kafka,
                "kafka for in_flight={in_flight} max={max} paused={paused}"
            );
        }
    }

    #[test]
    fn plan_stop_fields() {
        let d = plan_stop(30000);
        assert_eq!(d.action, "graceful-stop");
        assert_eq!(d.kafka.as_deref(), Some("wakeup"));
        assert_eq!(d.deactivate, Some(true));
        assert_eq!(d.drain_then_deactivate, Some(true));
        assert_eq!(d.within_ms, Some(30000));
    }

    #[test]
    fn decide_register_idempotent_flag() {
        let fresh = decide_register(false);
        assert_eq!(fresh.action, "register-online");
        assert_eq!(fresh.fsm_transition.as_deref(), Some("NORMAL"));
        assert_eq!(
            fresh.start_schedulers,
            Some(vec!["heartbeat".to_string(), "leaseRenew".to_string()])
        );
        assert_eq!(fresh.kafka.as_deref(), Some("subscribe"));
        assert_eq!(fresh.idempotent, None);

        let reused = decide_register(true);
        assert_eq!(reused.idempotent, Some(true));
    }
}
