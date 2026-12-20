use std::time::Duration;

use reqwest::{header, Client, StatusCode};

use crate::error::{MeshError, Result};
use crate::types::{HealthResponse, ListResponse, SearchQuery, SearchResponse};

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
        let cat = match query.category {
            Some(crate::types::MediaCategory::Images) => "images",
            Some(crate::types::MediaCategory::Videos) => "videos",
            Some(crate::types::MediaCategory::Docs) => "docs",
            Some(crate::types::MediaCategory::Other) => "other",
            None => "",
        };
        let url = format!("{}/search", base_url.trim_end_matches('/'));
        let resp = self
            .http
            .get(url)
            .header("X-MeshFiles-Token", token)
            .query(&[
                ("q", query.q.as_str()),
                ("mode", mode),
                ("case", if query.case_sensitive { "true" } else { "false" }),
                ("scope", scope),
                ("path", query.path_prefix.as_deref().unwrap_or("")),
                ("type", cat),
                ("hidden", if query.include_hidden { "true" } else { "false" }),
            ])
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
