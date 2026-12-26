use thiserror::Error;

#[derive(Debug, Error)]
pub enum MeshError {
    #[error("unauthorized")]
    Unauthorized,

    #[error("invalid path: {0}")]
    InvalidPath(String),

    #[error("path escapes shared root")]
    PathEscape,

    #[error("not found: {0}")]
    NotFound(String),

    #[error("already exists: {0}")]
    AlreadyExists(String),

    #[error("read-only shared folder: {0}")]
    ReadOnly(String),

    #[error("invalid regex: {0}")]
    InvalidRegex(String),

    #[error("range not satisfiable")]
    RangeNotSatisfiable,

    #[error("io error: {0}")]
    Io(#[from] std::io::Error),

    #[error("network error: {0}")]
    Network(String),

    #[error("serialization error: {0}")]
    Serialization(String),

    #[error("server error: {0}")]
    Server(String),

    #[error("cancelled")]
    Cancelled,
}

impl From<reqwest::Error> for MeshError {
    fn from(err: reqwest::Error) -> Self {
        MeshError::Network(err.to_string())
    }
}

impl From<serde_json::Error> for MeshError {
    fn from(err: serde_json::Error) -> Self {
        MeshError::Serialization(err.to_string())
    }
}

pub type Result<T> = std::result::Result<T, MeshError>;
