//! superjson 2.x payload decoding (`{json, meta: {values}}`), as produced by the
//! server's tRPC transformer. `Date` values become Unix milliseconds (JSON
//! numbers), `undefined` removes the object key (array slots stay `null`, as
//! in superjson), and `bigint` becomes a number; other
//! annotations (Map, Set, RegExp, ...) are left in their JSON form because no
//! whisp-core model uses them.
use serde_json::Value;

/// Applies `meta.values` annotations to `payload.json` and returns the plain value.
pub(crate) fn decode(payload: Value) -> Result<Value, String> {
    let Value::Object(mut payload) = payload else {
        return Err("superjson payload is not an object".into());
    };
    let mut json = payload.remove("json").unwrap_or(Value::Null);
    if let Some(values) = payload.get("meta").and_then(|meta| meta.get("values")) {
        apply(&mut json, values, &[])?;
    }
    Ok(json)
}

/// Wraps a mutation/query input as superjson without annotations.
pub(crate) fn encode(input: Value) -> Value {
    serde_json::json!({ "json": input })
}

/// An annotation tree is either `{path: subtree}` or `[type, {path: subtree}?]`;
/// children are applied before their parent, like superjson's `traverse`.
fn apply(root: &mut Value, tree: &Value, origin: &[String]) -> Result<(), String> {
    match tree {
        Value::Array(node) => {
            if let Some(Value::Object(children)) = node.get(1) {
                apply_children(root, children, origin)?;
            }
            match node.first() {
                Some(Value::String(kind)) => transform(root, origin, kind),
                // Composite annotations (custom/class/typed-array) are unused here.
                _ => Ok(()),
            }
        }
        Value::Object(children) => apply_children(root, children, origin),
        _ => Err("superjson annotation tree is malformed".into()),
    }
}

fn apply_children(
    root: &mut Value,
    children: &serde_json::Map<String, Value>,
    origin: &[String],
) -> Result<(), String> {
    for (key, child) in children {
        let mut path = origin.to_vec();
        path.extend(parse_path(key));
        apply(root, child, &path)?;
    }
    Ok(())
}

fn transform(root: &mut Value, path: &[String], kind: &str) -> Result<(), String> {
    if kind == "undefined" {
        return remove_undefined(root, path);
    }
    let target = locate(root, path)
        .ok_or_else(|| format!("superjson annotation points to a missing value ({kind})"))?;
    match kind {
        "Date" => {
            let ms = target
                .as_str()
                .and_then(crate::timestamp::parse_iso8601_ms)
                .ok_or("superjson Date is not an ISO 8601 timestamp")?;
            *target = Value::from(ms);
        }
        "bigint" => {
            let number = target
                .as_str()
                .and_then(|text| {
                    text.parse::<i64>()
                        .map(Value::from)
                        .or_else(|_| text.parse::<u64>().map(Value::from))
                        .ok()
                })
                .ok_or("superjson bigint does not fit in 64 bits")?;
            *target = number;
        }
        _ => (),
    }
    Ok(())
}

/// An `undefined` property is absent, so `#[serde(default)]` fields accept it.
fn remove_undefined(root: &mut Value, path: &[String]) -> Result<(), String> {
    let missing = || "superjson annotation points to a missing value (undefined)".to_owned();
    let Some((key, parent_path)) = path.split_last() else {
        *root = Value::Null;
        return Ok(());
    };
    match locate(root, parent_path).ok_or_else(missing)? {
        Value::Object(map) => map.remove(key).map(drop).ok_or_else(missing),
        parent => {
            *locate(parent, std::slice::from_ref(key)).ok_or_else(missing)? = Value::Null;
            Ok(())
        }
    }
}

fn locate<'a>(mut value: &'a mut Value, path: &[String]) -> Option<&'a mut Value> {
    for segment in path {
        value = match value {
            Value::Object(map) => map.get_mut(segment)?,
            Value::Array(items) => items.get_mut(segment.parse::<usize>().ok()?)?,
            _ => return None,
        };
    }
    Some(value)
}

/// `a.b\.c` -> `["a", "b.c"]` (superjson's `parsePath`).
fn parse_path(path: &str) -> Vec<String> {
    let mut segments = Vec::new();
    let mut current = String::new();
    let mut chars = path.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '\\' if chars.peek() == Some(&'.') => {
                current.push('.');
                chars.next();
            }
            '.' => segments.push(std::mem::take(&mut current)),
            other => current.push(other),
        }
    }
    segments.push(current);
    segments
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn applies_date_and_undefined_annotations_inside_arrays() {
        let payload = json!({
            "json": [
                {"createdAt": "2024-02-29T12:34:56.789Z", "groupId": null},
                {"createdAt": "1970-01-01T00:00:01.000Z", "groupId": "g"}
            ],
            "meta": {"values": {
                "0.createdAt": ["Date"],
                "0.groupId": ["undefined"],
                "1.createdAt": ["Date"]
            }}
        });
        assert_eq!(
            decode(payload),
            Ok(json!([
                {"createdAt": 1_709_210_096_789_i64},
                {"createdAt": 1_000, "groupId": "g"}
            ]))
        );
    }

    #[test]
    fn undefined_removes_object_keys_but_keeps_array_slots() {
        let payload = json!({
            "json": {"streak": null, "items": [null, 1], "nested": {"a": null}},
            "meta": {"values": {
                "streak": ["undefined"], "items.0": ["undefined"], "nested.a": ["undefined"]
            }}
        });
        assert_eq!(
            decode(payload),
            Ok(json!({"items": [null, 1], "nested": {}}))
        );
        assert_eq!(
            decode(json!({"json": null, "meta": {"values": ["undefined"]}})),
            Ok(Value::Null)
        );
    }

    #[test]
    fn handles_root_values_escaped_keys_nested_trees_and_bigint() {
        assert_eq!(
            decode(json!({"json": "1970-01-01T00:00:00.000Z", "meta": {"values": ["Date"]}})),
            Ok(json!(0))
        );
        let payload = json!({
            "json": {"a.b": {"n": "9007199254740993"}, "set": [1, 2]},
            "meta": {"values": {"a\\.b": {"n": ["bigint"]}, "set": ["set"]}}
        });
        assert_eq!(
            decode(payload),
            Ok(json!({"a.b": {"n": 9_007_199_254_740_993_i64}, "set": [1, 2]}))
        );
    }

    #[test]
    fn plain_payloads_without_meta_pass_through() {
        assert_eq!(
            decode(json!({"json": {"ok": true}})),
            Ok(json!({"ok": true}))
        );
    }

    #[test]
    fn rejects_malformed_payloads() {
        assert!(decode(json!([1])).is_err());
        assert!(
            decode(json!({"json": {"d": "yesterday"}, "meta": {"values": {"d": ["Date"]}}}))
                .is_err()
        );
        assert!(decode(json!({"json": {}, "meta": {"values": {"missing": ["Date"]}}})).is_err());
    }
}
