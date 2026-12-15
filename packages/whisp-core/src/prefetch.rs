//! A bounded, memory-only warmup of encrypted attachments. No credentials,
//! decryption, media keys or display claims are needed for a CDN transfer.
use crate::{api::Api, inbox::Delivery};
use reqwest::Url;
use std::{collections::HashMap, sync::Arc, time::Duration};
use tokio::task::JoinHandle;

const MAX_FILES: usize = 2;
const MAX_BYTES: usize = 6 * 1024 * 1024;

#[derive(Default)]
pub(crate) struct Prefetch {
    jobs: HashMap<String, JoinHandle<Option<Vec<u8>>>>,
}

impl Prefetch {
    /// Reuse active transfers and remember misses until they leave the
    /// window. A large video must not be requested every five seconds.
    pub(crate) fn update(&mut self, api: &Arc<Api>, deliveries: &[Delivery]) {
        // Newest conversations first, but each opens its oldest unread first.
        let mut first = HashMap::new();
        for item in deliveries {
            first.insert(item.conversation(), item);
        }
        let selected: Vec<_> = deliveries
            .iter()
            .filter_map(|item| first.remove(&item.conversation()))
            .filter_map(Delivery::encrypted_url)
            .take(MAX_FILES)
            .collect();
        self.jobs.retain(|url, job| {
            let keep = selected.contains(&url.as_str());
            if !keep {
                job.abort();
            }
            keep
        });
        for url in selected {
            self.jobs.entry(url.to_string()).or_insert_with(|| {
                let api = Arc::clone(api);
                let url = url.to_owned();
                tokio::spawn(async move {
                    tokio::time::timeout(Duration::from_secs(8), fetch(&api, &url))
                        .await
                        .ok()
                        .flatten()
                })
            });
        }
    }

    pub(crate) fn take(&mut self, url: &str) -> Option<JoinHandle<Option<Vec<u8>>>> {
        self.jobs.remove(url)
    }
}

impl Drop for Prefetch {
    fn drop(&mut self) {
        for job in self.jobs.values() {
            job.abort();
        }
    }
}

async fn fetch(api: &Api, url: &str) -> Option<Vec<u8>> {
    let parsed = Url::parse(url).ok()?;
    let host = parsed.host_str()?;
    // Never speculatively contact an arbitrary third party from an inbox row.
    if !(parsed.scheme() == "https" && (host.ends_with(".ufs.sh") || host == "utfs.io")
        || parsed.scheme() == "http" && matches!(host, "localhost" | "127.0.0.1" | "10.0.2.2"))
    {
        return None;
    }
    let mut response = api.media_response(url).await.ok()?;
    let len = usize::try_from(response.content_length()?).ok()?;
    if len == 0 || len > MAX_BYTES {
        return None;
    }
    let mut bytes = Vec::with_capacity(len);
    while let Some(chunk) = response.chunk().await.ok()? {
        if bytes.len() + chunk.len() > len {
            return None;
        }
        bytes.extend_from_slice(&chunk);
    }
    (bytes.len() == len && bytes.starts_with(b"age-encryption.org/v1\n")).then_some(bytes)
}
