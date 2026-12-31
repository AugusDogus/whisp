use super::*;
use crate::{
    secure_store::tests::MemoryStore,
    test_server::{MockServer, Response, core_at, sign_in},
};
use serde_json::Value;

#[tokio::test]
async fn conversation_encryption_maps_suites_and_downgrades() {
    let server = MockServer::start(|request| {
        let input = request.input();
        let row = match (input["userId"].as_str(), input["groupId"].as_str()) {
            (Some("cnsa"), None) => json!({"ciphersuite": 2310, "downgrade": null}),
            (Some("pq"), None) => json!({"ciphersuite": 79, "downgrade": null}),
            (Some("classical"), None) => json!({"ciphersuite": 1, "downgrade": null}),
            (Some("downgraded"), None) => {
                json!({"ciphersuite": 1, "downgrade": {"classicalUserIds": ["u2", "u3"]}})
            }
            (Some("future"), None) => json!({"ciphersuite": 7, "downgrade": null}),
            (None, Some("g1")) => Value::Null,
            _ => return Response::trpc_error(400, "unexpected input"),
        };
        match request.path.as_str() {
            "/api/trpc/mls.encryption" => Response::trpc(row, None),
            _ => Response::json(404, &Value::Null),
        }
    });
    let root = tempfile::tempdir().expect("temp dir");
    let store = MemoryStore::default();
    sign_in(&store);
    let core = core_at(&server, root.path(), &store);
    let direct = |user_id: &str| ConversationTarget::Direct {
        user_id: user_id.into(),
    };

    assert_eq!(
        core.conversation_encryption(direct("cnsa"))
            .await
            .expect("cnsa"),
        ConversationEncryption::PostQuantum
    );
    assert_eq!(
        core.conversation_encryption(direct("pq"))
            .await
            .expect("pq"),
        ConversationEncryption::PostQuantum
    );
    assert_eq!(
        core.conversation_encryption(direct("classical"))
            .await
            .expect("classical"),
        ConversationEncryption::Classical
    );
    assert_eq!(
        core.conversation_encryption(direct("downgraded"))
            .await
            .expect("downgraded"),
        ConversationEncryption::Downgraded {
            classical_user_ids: vec!["u2".into(), "u3".into()]
        }
    );
    assert_eq!(
        core.conversation_encryption(ConversationTarget::Group {
            group_id: "g1".into()
        })
        .await
        .expect("group"),
        ConversationEncryption::NotEstablished
    );
    assert!(matches!(
        core.conversation_encryption(direct("future")).await,
        Err(CoreError::ProtocolFailure { .. })
    ));
    assert!(matches!(
        core.conversation_encryption(direct("")).await,
        Err(CoreError::InvalidInput { .. })
    ));
    let inputs: Vec<Value> = server
        .requests()
        .iter()
        .filter(|r| r.path == "/api/trpc/mls.encryption")
        .map(|r| r.input())
        .collect();
    assert_eq!(inputs[0], json!({"userId": "cnsa"}));
    assert_eq!(inputs[1], json!({"userId": "pq"}));
    assert_eq!(inputs[4], json!({"groupId": "g1"}));
}
