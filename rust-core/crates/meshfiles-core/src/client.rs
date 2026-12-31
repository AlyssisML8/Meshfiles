use std::time::Duration;

use reqwest::{header, Client, StatusCode};

use crate::error::{MeshError, Result};
use crate::types::{FileKind, HealthResponse, ListResponse, ModifiedDatePreset, SearchQuery, SearchResponse};

/// Pooled pure-Rust HTTP client (`rustls-tls`, no OpenSSL) for Tailscale peers
/// reachable via MagicDNS (`*.ts.net`) or raw Tailscale IP (`100.x.y.z`).
#[derive(Clone)]
pub struct MeshHttpClient {
    http: Client,
}

impl MeshHttpClient {
    pub fn new() -> Result<Self> {
        let http = Client::builder()
            .pool_max_idle_per_host(8)
            .tcp_nodelay(true)
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(30))
            .build()?;
        Ok(Self { http })
    }

    pub async fn ping(&self, base_url: &str) -> Result<bool> {
        let url = format!("{}/ping", base_url.trim_end_matches('/'));
        let resp = self.http.get(url).timeout(Duration::from_secs(3)).send().await?;
        Ok(resp.status().is_success())
    }

    pub async fn health(&self, base_url: &str, token: &str) -> Result<HealthResponse> {
        let url = format!("{}/health", base_url.trim_end_matches('/'));
        let resp = self
            .http
            .get(url)
            .header("X-MeshFiles-Token", token)
            .send()
            .await?;
        if resp.status() == StatusCode::UNAUTHORIZED {
            return Err(MeshError::Unauthorized);
        }
        if !resp.status().is_success() {
            return Err(MeshError::Server(format!("health failed: {}", resp.status())));
        }
        Ok(resp.json().await?)
    }

    pub async fn list(
        &self,
        base_url: &str,
        token: &str,
        path: &str,
        etag: Option<&str>,
        include_hidden: bool,
    ) -> Result<Option<ListResponse>> {
        let url = format!("{}/list", base_url.trim_end_matches('/'));
        let mut req = self
            .http
            .get(url)
            .header("X-MeshFiles-Token", token)
            .query(&[
                ("path", path),
                ("etag", etag.unwrap_or("")),
                ("hidden", if include_hidden { "true" } else { "false" }),
            ]);
        if let Some(tag) = etag {
            req = req.header(header::IF_NONE_MATCH, tag);
        }
        let resp = req.send().await?;
        if resp.status() == StatusCode::NOT_MODIFIED {
            return Ok(None);
        }
        if resp.status() == StatusCode::UNAUTHORIZED {
            return Err(MeshError::Unauthorized);
        }
        if !resp.status().is_success() {
            return Err(MeshError::Server(format!("list failed: {}", resp.status())));
        }
        Ok(Some(resp.json().await?))
    }

    pub async fn search(
        &self,
        base_url: &str,
        token: &str,
        query: &SearchQuery,
    ) -> Result<SearchResponse> {
        let mode = match query.mode {
            crate::types::SearchMode::Fuzzy => "fuzzy",
            crate::types::SearchMode::Regex => "regex",
            crate::types::SearchMode::Literal => "literal",
        };
        let scope = match query.scope {
            crate::types::SearchScope::All => "all",
            crate::types::SearchScope::Device => "device",
            crate::types::SearchScope::Folder => "folder",
        };
        let type_param = match (query.kind, query.category) {
            (Some(FileKind::Directory), _) => "folders",
            (Some(FileKind::File), None) => "files",
            (_, Some(crate::types::MediaCategory::Images)) => "images",
            (_, Some(crate::types::MediaCategory::Videos)) => "videos",
            (_, Some(crate::types::MediaCategory::Audio)) => "audio",
            (_, Some(crate::types::MediaCategory::Docs)) => "docs",
            (_, Some(crate::types::MediaCategory::Code)) => "code",
            (_, Some(crate::types::MediaCategory::Archives)) => "archives",
            (_, Some(crate::types::MediaCategory::Apks)) => "apks",
            (_, Some(crate::types::MediaCategory::Other)) => "other",
            (None, None) => "",
        };
        let modified_param = match query.modified_preset {
            Some(ModifiedDatePreset::Last24Hours) => "last_24_hours",
            Some(ModifiedDatePreset::Last7Days) => "last_7_days",
            Some(ModifiedDatePreset::Last30Days) => "last_30_days",
            None => "",
        };
        let before_str = query.modified_before_ms.map(|v| v.to_string()).unwrap_or_default();
        let after_str = query.modified_after_ms.map(|v| v.to_string()).unwrap_or_default();
        let ext_str = query.extensions.join(",");
        let depth_str = query.max_depth.map(|v| v.to_string()).unwrap_or_default();
        let sort_str = query.sort.as_deref().unwrap_or("");
        let exclude_str = query.exclude.as_deref().unwrap_or("");
        let exclude_ext_str = query.exclude_extensions.join(",");
        let exclude_rules_str = if query.exclude_rules.is_empty() {
            String::new()
        } else {
            serde_json::to_string(&query.exclude_rules).unwrap_or_default()
        };
        let url = format!("{}/search", base_url.trim_end_matches('/'));
        let mut params = vec![
            ("q", query.q.as_str()),
            ("mode", mode),
            ("case", if query.case_sensitive { "true" } else { "false" }),
            ("scope", scope),
            ("path", query.path_prefix.as_deref().unwrap_or("")),
            ("type", type_param),
            ("hidden", if query.include_hidden { "true" } else { "false" }),
        ];
        if !modified_param.is_empty() { params.push(("modified", modified_param)); }
        if !before_str.is_empty() { params.push(("before", before_str.as_str())); }
        if !after_str.is_empty() { params.push(("after", after_str.as_str())); }
        if !ext_str.is_empty() { params.push(("ext", ext_str.as_str())); }
        if !depth_str.is_empty() { params.push(("max_depth", depth_str.as_str())); }
        if !sort_str.is_empty() { params.push(("sort", sort_str)); }
        if !exclude_str.is_empty() { params.push(("exclude", exclude_str)); }
        if !exclude_ext_str.is_empty() { params.push(("exclude_ext", exclude_ext_str.as_str())); }
        if !exclude_rules_str.is_empty() { params.push(("exclude_rules", exclude_rules_str.as_str())); }
        if query.no_extension { params.push(("no_ext", "true")); }
        let resp = self
            .http
            .get(url)
            .header("X-MeshFiles-Token", token)
            .query(&params)
            .send()
            .await?;
        if resp.status() == StatusCode::UNAUTHORIZED {
            return Err(MeshError::Unauthorized);
        }
        if resp.status() == StatusCode::BAD_REQUEST {
            let msg = resp.text().await.unwrap_or_else(|_| "invalid regex".into());
            return Err(MeshError::InvalidRegex(msg));
        }
        if !resp.status().is_success() {
            return Err(MeshError::Server(format!("search failed: {}", resp.status())));
        }
        Ok(resp.json().await?)
    }

    pub async fn fetch_bytes(&self, base_url: &str, token: &str, path: &str) -> Result<Vec<u8>> {
        let url = format!("{}/file", base_url.trim_end_matches('/'));
        let resp = self
            .http
            .get(url)
            .header("X-MeshFiles-Token", token)
            .query(&[("path", path)])
            .send()
            .await?;
        if resp.status() == StatusCode::UNAUTHORIZED {
            return Err(MeshError::Unauthorized);
        }
        if !resp.status().is_success() {
            return Err(MeshError::Server(format!("file failed: {}", resp.status())));
        }
        Ok(resp.bytes().await?.to_vec())
    }

    pub async fn fetch_index_snapshot(&self, base_url: &str, token: &str) -> Result<Vec<u8>> {
        let url = format!("{}/index/snapshot", base_url.trim_end_matches('/'));
        let resp = self
            .http
            .get(url)
            .header("X-MeshFiles-Token", token)
            .send()
            .await?;
        if resp.status() == StatusCode::UNAUTHORIZED {
            return Err(MeshError::Unauthorized);
        }
        if !resp.status().is_success() {
            return Err(MeshError::Server(format!("snapshot failed: {}", resp.status())));
        }
        Ok(resp.bytes().await?.to_vec())
    }
}
