use std::fs::File;
use std::io::{self, Read};
use std::path::Path;
use std::sync::OnceLock;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use ring::digest::{Context, SHA256};
use ring::signature::{UnparsedPublicKey, ED25519};

const RELEASE_PUBLIC_KEY: &str = include_str!("../../../../internal/update/release-public-key.txt");

fn release_public_key() -> &'static [u8] {
    static KEY: OnceLock<Vec<u8>> = OnceLock::new();
    KEY.get_or_init(|| {
        STANDARD
            .decode(RELEASE_PUBLIC_KEY.trim())
            .unwrap_or_default()
    })
}

pub fn sha256_file(path: &Path) -> io::Result<String> {
    let mut file = File::open(path)?;
    let mut digest = Context::new(&SHA256);
    let mut block = [0; 64 * 1024];
    loop {
        let count = file.read(&mut block)?;
        if count == 0 {
            break;
        }
        digest.update(&block[..count]);
    }
    Ok(digest
        .finish()
        .as_ref()
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect())
}

pub fn verify_release(version: &str, platform: &str, sha256_hex: &str, signature: &str) -> bool {
    verify(
        release_public_key(),
        version,
        platform,
        sha256_hex,
        signature,
    )
}

fn verify(key: &[u8], version: &str, platform: &str, sum: &str, signature: &str) -> bool {
    if key.len() != 32
        || version.split('.').count() != 3
        || !version
            .split('.')
            .all(|part| !part.is_empty() && part.bytes().all(|byte| byte.is_ascii_digit()))
        || !platform.contains('/')
        || !platform
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'/' | b'-' | b'_'))
        || sum.len() != 64
        || !sum
            .bytes()
            .all(|byte| byte.is_ascii_digit() || matches!(byte, b'a'..=b'f'))
    {
        return false;
    }
    let Ok(signature) = STANDARD.decode(signature.trim()) else {
        return false;
    };
    let message = format!("trackferry\n{version}\n{platform}\n{sum}\n");
    UnparsedPublicKey::new(&ED25519, key)
        .verify(message.as_bytes(), &signature)
        .is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use ring::signature::{Ed25519KeyPair, KeyPair};

    #[test]
    fn uses_the_shared_release_public_key() {
        assert_eq!(
            release_public_key().len(),
            32,
            "internal/update/release-public-key.txt must contain a base64 Ed25519 public key"
        );
    }

    #[test]
    fn verifies_the_bytes_and_binds_the_version_and_platform() {
        let signing = Ed25519KeyPair::from_seed_unchecked(&[7; 32]).unwrap();
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("package");
        std::fs::write(&path, b"abc").unwrap();
        let sum = sha256_file(&path).unwrap();
        assert_eq!(
            sum,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        let signature = STANDARD.encode(
            signing
                .sign(format!("trackferry\n1.20.0\nwindows/x64\n{sum}\n").as_bytes())
                .as_ref(),
        );
        let key = signing.public_key().as_ref();
        assert!(verify(key, "1.20.0", "windows/x64", &sum, &signature));
        assert!(!verify(key, "1.20.1", "windows/x64", &sum, &signature));
        assert!(!verify(
            key,
            "1.20.0",
            "android-app/universal",
            &sum,
            &signature
        ));
        std::fs::write(&path, b"abd").unwrap();
        let changed = sha256_file(&path).unwrap();
        assert!(!verify(key, "1.20.0", "windows/x64", &changed, &signature));
    }
}
