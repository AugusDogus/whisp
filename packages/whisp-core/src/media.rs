//! Media metadata read from decrypted files. Compression and captions stay
//! native (captions are rendered into the pixels before `enqueue_send`, as in
//! Expo's caption editor), so the core only needs the video duration.
use std::{
    fs::File,
    io::{Read, Seek, SeekFrom},
    path::Path,
};

/// Duration of an MP4/QuickTime file from its `moov/mvhd` box, in
/// milliseconds. `None` for anything unparseable (display metadata only).
pub(crate) fn mp4_duration_ms(path: &Path) -> Option<u64> {
    let mut file = File::open(path).ok()?;
    let length = file.metadata().ok()?.len();
    let (moov_start, moov_end) = find_box(&mut file, 0, length, *b"moov")?;
    let (mvhd_start, mvhd_end) = find_box(&mut file, moov_start, moov_end, *b"mvhd")?;
    file.seek(SeekFrom::Start(mvhd_start)).ok()?;
    let mut version = [0u8; 4];
    file.read_exact(&mut version).ok()?;
    let (timescale, duration) = if version[0] == 1 {
        let mut body = [0u8; 28];
        (mvhd_end - mvhd_start >= 32).then_some(())?;
        file.read_exact(&mut body).ok()?;
        (
            u32::from_be_bytes(body[16..20].try_into().ok()?),
            u64::from_be_bytes(body[20..28].try_into().ok()?),
        )
    } else {
        let mut body = [0u8; 16];
        (mvhd_end - mvhd_start >= 20).then_some(())?;
        file.read_exact(&mut body).ok()?;
        (
            u32::from_be_bytes(body[8..12].try_into().ok()?),
            u64::from(u32::from_be_bytes(body[12..16].try_into().ok()?)),
        )
    };
    // All-ones means "unknown" in ISO BMFF.
    if timescale == 0 || duration == u64::MAX || duration == u64::from(u32::MAX) {
        return None;
    }
    let millis = u128::from(duration) * 1000 / u128::from(timescale);
    u64::try_from(millis).ok()
}

/// Finds the first box of `kind` in `[start, end)`; returns its payload range.
fn find_box(file: &mut File, start: u64, end: u64, kind: [u8; 4]) -> Option<(u64, u64)> {
    let mut offset = start;
    while offset.checked_add(8)? <= end {
        file.seek(SeekFrom::Start(offset)).ok()?;
        let mut header = [0u8; 8];
        file.read_exact(&mut header).ok()?;
        let size32 = u32::from_be_bytes(header[0..4].try_into().ok()?);
        let (size, header_len) = match size32 {
            0 => (end - offset, 8),
            1 => {
                let mut large = [0u8; 8];
                file.read_exact(&mut large).ok()?;
                (u64::from_be_bytes(large), 16)
            }
            n => (u64::from(n), 8),
        };
        if size < header_len || offset.checked_add(size)? > end {
            return None;
        }
        if header[4..8] == kind {
            return Some((offset + header_len, offset + size));
        }
        offset += size;
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mp4_box(kind: &[u8; 4], payload: &[u8]) -> Vec<u8> {
        let mut out = u32::try_from(payload.len() + 8)
            .expect("size")
            .to_be_bytes()
            .to_vec();
        out.extend_from_slice(kind);
        out.extend_from_slice(payload);
        out
    }

    fn mvhd_v0(timescale: u32, duration: u32) -> Vec<u8> {
        let mut payload = vec![0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 2];
        payload.extend_from_slice(&timescale.to_be_bytes());
        payload.extend_from_slice(&duration.to_be_bytes());
        payload.extend_from_slice(&[0; 80]);
        mp4_box(b"mvhd", &payload)
    }

    fn write(bytes: &[u8]) -> (tempfile::TempDir, std::path::PathBuf) {
        let dir = tempfile::tempdir().expect("temp dir");
        let path = dir.path().join("video.mp4");
        std::fs::write(&path, bytes).expect("write");
        (dir, path)
    }

    #[test]
    fn reads_version_0_and_1_movie_headers_after_other_boxes() {
        let mut file = mp4_box(b"ftyp", b"isom\0\0\0\x01isomavc1");
        file.extend(mp4_box(b"mdat", &[7; 64]));
        let mut moov = mp4_box(b"udta", &[1; 9]);
        moov.extend(mvhd_v0(600, 4_500));
        file.extend(mp4_box(b"moov", &moov));
        let (_dir, path) = write(&file);
        assert_eq!(mp4_duration_ms(&path), Some(7_500));

        let mut payload = vec![1, 0, 0, 0];
        payload.extend_from_slice(&[0; 16]);
        payload.extend_from_slice(&90_000u32.to_be_bytes());
        payload.extend_from_slice(&(90_000u64 * 12).to_be_bytes());
        let file = mp4_box(b"moov", &mp4_box(b"mvhd", &payload));
        let (_dir, path) = write(&file);
        assert_eq!(mp4_duration_ms(&path), Some(12_000));
    }

    #[test]
    fn rejects_truncated_or_non_mp4_files() {
        let (_dir, path) = write(b"\xff\xd8\xff\xe0 jpeg bytes");
        assert_eq!(mp4_duration_ms(&path), None);
        let mut moov = mvhd_v0(600, 4_500);
        moov.truncate(20);
        let mut file = 1_000u32.to_be_bytes().to_vec();
        file.extend_from_slice(b"moov");
        file.extend(moov);
        let (_dir, path) = write(&file);
        assert_eq!(mp4_duration_ms(&path), None);
        let (_dir, path) = write(&mp4_box(b"moov", &mvhd_v0(0, 10)));
        assert_eq!(mp4_duration_ms(&path), None, "zero timescale");
    }
}
