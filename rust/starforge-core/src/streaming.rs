//! Out-of-core PPM16 stacking. Input descriptors are reused through a bounded LRU pool;
//! image data is processed in memory-budgeted horizontal tiles.
use crate::stacking::stack_rgb16;
use std::ffi::{CStr, c_char};
use std::collections::{HashMap, VecDeque};
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, AtomicUsize, Ordering};

static STACK_CANCELLED: AtomicBool = AtomicBool::new(false);
static STACK_PROGRESS_BITS: AtomicU32 = AtomicU32::new(0.0f32.to_bits());
static STACK_MEMORY_BUDGET: AtomicUsize = AtomicUsize::new(32 * 1024 * 1024);
const MAX_STACK_WORKERS: usize = 4;

// Keep as many descriptors open as the process safely allows, but reserve
// headroom for Android framework files, SAF providers and other native libraries.
#[repr(C)]
struct FileLimit { current: usize, _maximum: usize }
unsafe extern "C" { fn getrlimit(resource: i32, limit: *mut FileLimit) -> i32; }

fn descriptor_budget(frame_count: usize) -> usize {
    let mut limit = FileLimit { current: 0, _maximum: 0 };
    // RLIMIT_NOFILE is 7 on Android Bionic and Linux.
    let available = if unsafe { getrlimit(7, &mut limit) } == 0 {
        limit.current.saturating_sub(96).clamp(1, 4096)
    } else {
        64
    };
    available.min(frame_count.max(1))
}

struct InputFilePool<'a> {
    paths: &'a [PathBuf],
    capacity: usize,
    open: HashMap<usize, File>,
    lru: VecDeque<usize>,
}

impl<'a> InputFilePool<'a> {
    fn new(paths: &'a [PathBuf]) -> Self {
        Self { paths, capacity: descriptor_budget(paths.len()), open: HashMap::new(), lru: VecDeque::new() }
    }

    fn with_file<T>(&mut self, index: usize, read: impl FnOnce(&mut File) -> Result<T, StreamError>) -> Result<T, StreamError> {
        if !self.open.contains_key(&index) {
            while self.open.len() >= self.capacity {
                if let Some(oldest) = self.lru.pop_front() { self.open.remove(&oldest); }
                else { break; }
            }
            let path = self.paths.get(index).ok_or(StreamError::InvalidInput)?;
            let file = File::open(path).map_err(|_| StreamError::OpenInput)?;
            self.open.insert(index, file);
        }
        if let Some(position) = self.lru.iter().position(|&v| v == index) { self.lru.remove(position); }
        self.lru.push_back(index);
        let file = self.open.get_mut(&index).ok_or(StreamError::OpenInput)?;
        read(file)
    }
}

#[no_mangle]
pub extern "C" fn sf_prepare_stack_rgb16() {
    STACK_CANCELLED.store(false, Ordering::Release);
    STACK_PROGRESS_BITS.store(0.0f32.to_bits(), Ordering::Release);
}

#[no_mangle]
pub extern "C" fn sf_cancel_stack_rgb16() {
    STACK_CANCELLED.store(true, Ordering::Release);
}

#[no_mangle]
pub extern "C" fn sf_stack_rgb16_progress() -> f32 {
    f32::from_bits(STACK_PROGRESS_BITS.load(Ordering::Acquire)).clamp(0.0, 1.0)
}

#[no_mangle]
pub extern "C" fn sf_set_stack_rgb16_memory_budget_mb(megabytes: i32) {
    let mb = megabytes.clamp(8, 1024) as usize;
    STACK_MEMORY_BUDGET.store(mb * 1024 * 1024, Ordering::Release);
}

static TEMP_SEQUENCE: AtomicU64 = AtomicU64::new(0);
const MAX_TILE_PIXELS: usize = 1_048_576;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StreamError {
    InvalidInput,
    OpenInput,
    InvalidHeader,
    DimensionMismatch,
    Overflow,
    ReadInput,
    CreateOutput,
    WriteOutput,
    StackFailed,
    PublishOutput,
    Cancelled,
    MemoryBudget,
}

struct Ppm16 {
    width: usize,
    height: usize,
    data_offset: u64,
}

fn token<R: Read + Seek>(r: &mut R) -> Result<(String, u8), StreamError> {
    let mut bytes = Vec::new();
    let mut byte = [0u8; 1];
    loop {
        if r.read(&mut byte).map_err(|_| StreamError::InvalidHeader)? == 0 {
            return Err(StreamError::InvalidHeader);
        }
        if byte[0] == b'#' {
            loop {
                if r.read(&mut byte).map_err(|_| StreamError::InvalidHeader)? == 0 || byte[0] == b'\n' { break; }
            }
        } else if byte[0].is_ascii_whitespace() {
            continue;
        } else {
            bytes.push(byte[0]);
            break;
        }
    }
    let delimiter;
    loop {
        if r.read(&mut byte).map_err(|_| StreamError::InvalidHeader)? == 0 {
            return Err(StreamError::InvalidHeader);
        }
        if byte[0].is_ascii_whitespace() {
            delimiter = byte[0];
            break;
        }
        if byte[0] == b'#' {
            loop {
                if r.read(&mut byte).map_err(|_| StreamError::InvalidHeader)? == 0 || byte[0] == b'\n' { break; }
            }
            delimiter = b'\n';
            break;
        }
        bytes.push(byte[0]);
        if bytes.len() > 32 { return Err(StreamError::InvalidHeader); }
    }
    Ok((String::from_utf8(bytes).map_err(|_| StreamError::InvalidHeader)?, delimiter))
}

fn inspect(path: &Path) -> Result<Ppm16, StreamError> {
    let mut f = File::open(path).map_err(|_| StreamError::OpenInput)?;
    if token(&mut f)?.0 != "P6" { return Err(StreamError::InvalidHeader); }
    let w: usize = token(&mut f)?.0.parse().map_err(|_| StreamError::InvalidHeader)?;
    let h: usize = token(&mut f)?.0.parse().map_err(|_| StreamError::InvalidHeader)?;
    let (max_value, delimiter) = token(&mut f)?;
    if max_value != "65535" || w == 0 || h == 0 { return Err(StreamError::InvalidHeader); }
    // PPM permits CRLF line endings. Consume the LF paired with a CR only
    // after maxval; for all earlier tokens the next token skips whitespace.
    if delimiter == b'\r' {
        let after_cr = f.stream_position().map_err(|_| StreamError::InvalidHeader)?;
        let mut next = [0u8; 1];
        if f.read(&mut next).map_err(|_| StreamError::InvalidHeader)? != 0 && next[0] != b'\n' {
            f.seek(SeekFrom::Start(after_cr)).map_err(|_| StreamError::InvalidHeader)?;
        }
    }
    let offset = f.stream_position().map_err(|_| StreamError::InvalidHeader)?;
    let data_len = w.checked_mul(h).and_then(|p| p.checked_mul(6)).ok_or(StreamError::Overflow)?;
    let required_len = offset.checked_add(u64::try_from(data_len).map_err(|_| StreamError::Overflow)?)
        .ok_or(StreamError::Overflow)?;
    let actual_len = f.metadata().map_err(|_| StreamError::OpenInput)?.len();
    if actual_len < required_len { return Err(StreamError::ReadInput); }
    Ok(Ppm16 { width: w, height: h, data_offset: offset })
}

fn read_tile(f: &mut File, meta: &Ppm16, y: usize, x: usize, rows: usize, cols: usize, bytes: &mut [u8]) -> Result<(), StreamError> {
    let row_bytes = meta.width.checked_mul(6).ok_or(StreamError::Overflow)?;
    let tile_row_bytes = cols.checked_mul(6).ok_or(StreamError::Overflow)?;
    if x == 0 && cols == meta.width {
        let byte_offset = y.checked_mul(row_bytes).ok_or(StreamError::Overflow)?;
        let offset = meta.data_offset.checked_add(u64::try_from(byte_offset).map_err(|_| StreamError::Overflow)?)
            .ok_or(StreamError::Overflow)?;
        let length = rows.checked_mul(row_bytes).ok_or(StreamError::Overflow)?;
        f.seek(SeekFrom::Start(offset)).map_err(|_| StreamError::ReadInput)?;
        f.read_exact(&mut bytes[..length]).map_err(|_| StreamError::ReadInput)?;
    } else {
        for row in 0..rows {
            if STACK_CANCELLED.load(Ordering::Acquire) { return Err(StreamError::Cancelled); }
            let row_offset = (y + row).checked_mul(row_bytes).ok_or(StreamError::Overflow)?;
            let x_offset = x.checked_mul(6).ok_or(StreamError::Overflow)?;
            let byte_offset = row_offset.checked_add(x_offset).ok_or(StreamError::Overflow)?;
            let offset = meta.data_offset.checked_add(u64::try_from(byte_offset).map_err(|_| StreamError::Overflow)?)
                .ok_or(StreamError::Overflow)?;
            f.seek(SeekFrom::Start(offset)).map_err(|_| StreamError::ReadInput)?;
            let start = row.checked_mul(tile_row_bytes).ok_or(StreamError::Overflow)?;
            f.read_exact(&mut bytes[start..start + tile_row_bytes]).map_err(|_| StreamError::ReadInput)?;
        }
    }
    Ok(())
}

pub fn stack_ppm16_files(paths: &[PathBuf], output: &Path, method: i32) -> Result<(usize, usize), StreamError> {
    if paths.len() < 2 || !(0..=4).contains(&method) { return Err(StreamError::InvalidInput); }
    // Cancellation/progress are initialized only by sf_prepare_stack_rgb16().
    // Never clear cancellation here: the user may cancel after preparation but
    // before this function begins executing on the JNI worker.
    if STACK_CANCELLED.load(Ordering::Acquire) { return Err(StreamError::Cancelled); }
    STACK_PROGRESS_BITS.store(0.0f32.to_bits(), Ordering::Release);
    // Reject aliases/symlinks that would make the output overwrite an input frame.
    let normalized_output = if output.exists() {
        fs::canonicalize(output).ok()
    } else {
        let parent = output.parent()
            .filter(|p| !p.as_os_str().is_empty())
            .unwrap_or_else(|| Path::new("."));
        fs::canonicalize(parent).ok()
            .and_then(|p| output.file_name().map(|n| p.join(n)))
    };
    if paths.iter().any(|p| {
        p == output || (normalized_output.is_some() && fs::canonicalize(p).ok() == normalized_output)
    }) { return Err(StreamError::InvalidInput); }
    let mut metadata = Vec::with_capacity(paths.len());
    for p in paths {
        if STACK_CANCELLED.load(Ordering::Acquire) { return Err(StreamError::Cancelled); }
        metadata.push(inspect(p)?);
    }
    let width = metadata[0].width;
    let height = metadata[0].height;
    if metadata.iter().any(|m| m.width != width || m.height != height) {
        return Err(StreamError::DimensionMismatch);
    }

    // Account for decoded frame tiles, RGB16 output, and shared byte buffers.
    // Rust's per-worker robust-method scratch is bounded by MAX_WORKERS * O(frame_count).
    let bytes_per_pixel = paths.len().checked_mul(6).and_then(|v| v.checked_add(18)).ok_or(StreamError::Overflow)?;
    // Reserve per-worker scratch (samples, work, filtered, deviations) before sizing tiles.
    let scratch_bytes = paths.len().checked_mul(10 * MAX_STACK_WORKERS).ok_or(StreamError::Overflow)?;
    let budget = STACK_MEMORY_BUDGET.load(Ordering::Acquire).max(8 * 1024 * 1024);
    if scratch_bytes >= budget { return Err(StreamError::MemoryBudget); }
    let tile_pixels = ((budget - scratch_bytes) / bytes_per_pixel).clamp(1, MAX_TILE_PIXELS);
    let tile_width = width.min(tile_pixels);
    let tile_height = (tile_pixels / tile_width).max(1).min(height);
    let capacity = tile_width.checked_mul(tile_height).ok_or(StreamError::Overflow)?;
    let sample_capacity = capacity.checked_mul(3).ok_or(StreamError::Overflow)?;
    let byte_capacity = sample_capacity.checked_mul(2).ok_or(StreamError::Overflow)?;

    let temp_name = output.file_name().and_then(|n| n.to_str()).unwrap_or("stack-output");
    let temp = output.with_file_name(format!(
        ".{}.part-{}-{}",
        temp_name,
        std::process::id(),
        TEMP_SEQUENCE.fetch_add(1, Ordering::Relaxed)
    ));
    let result = (|| {
        let mut out = OpenOptions::new().create_new(true).write(true).read(true)
            .open(&temp).map_err(|_| StreamError::CreateOutput)?;
        write!(out, "P6\n{} {}\n65535\n", width, height).map_err(|_| StreamError::WriteOutput)?;
        let pixel_offset = out.stream_position().map_err(|_| StreamError::WriteOutput)?;
        let mut input_pool = InputFilePool::new(paths);
        let mut frame_bytes = vec![0u8; byte_capacity];
        let mut frame_storage: Vec<Vec<u16>> = (0..paths.len()).map(|_| vec![0u16; sample_capacity]).collect();
        let mut output_samples = vec![0u16; sample_capacity];
        let mut output_bytes = vec![0u8; byte_capacity];

        let tiles_x = width.div_ceil(tile_width);
        let tiles_y = height.div_ceil(tile_height);
        let total_tiles = tiles_x.checked_mul(tiles_y).ok_or(StreamError::Overflow)?;
        let mut completed_tiles = 0usize;
        for y in (0..height).step_by(tile_height) {
            if STACK_CANCELLED.load(Ordering::Acquire) { return Err(StreamError::Cancelled); }
            let rows = tile_height.min(height - y);
            for x in (0..width).step_by(tile_width) {
                if STACK_CANCELLED.load(Ordering::Acquire) { return Err(StreamError::Cancelled); }
                let cols = tile_width.min(width - x);
                let pixels = rows.checked_mul(cols).ok_or(StreamError::Overflow)?;
                let samples = pixels.checked_mul(3).ok_or(StreamError::Overflow)?;
                let byte_count = samples.checked_mul(2).ok_or(StreamError::Overflow)?;
                for (i, meta) in metadata.iter().enumerate() {
                    if STACK_CANCELLED.load(Ordering::Acquire) { return Err(StreamError::Cancelled); }
                    input_pool.with_file(i, |file| read_tile(file, meta, y, x, rows, cols, &mut frame_bytes[..byte_count]))?;
                    let dst = &mut frame_storage[i][..samples];
                    for (j, value) in dst.iter_mut().enumerate() {
                        let k = j * 2;
                        *value = u16::from_be_bytes([frame_bytes[k], frame_bytes[k + 1]]);
                    }
                }
                let frames: Vec<&[u16]> = frame_storage.iter().map(|v| &v[..samples]).collect();
                if !stack_rgb16(&frames, None, pixels, method, &mut output_samples[..samples]) {
                    return Err(StreamError::StackFailed);
                }
                for (i, value) in output_samples[..samples].iter().enumerate() {
                    let b = value.to_be_bytes();
                    output_bytes[i * 2] = b[0];
                    output_bytes[i * 2 + 1] = b[1];
                }
                let row_bytes = cols.checked_mul(6).ok_or(StreamError::Overflow)?;
                if x == 0 && cols == width {
                    // Full-width tiles are contiguous in the PPM file. One seek and
                    // one buffered write avoid a seek/write syscall for every row.
                    let dst_offset = pixel_offset
                        .checked_add(y.checked_mul(row_bytes).ok_or(StreamError::Overflow)? as u64)
                        .ok_or(StreamError::Overflow)?;
                    out.seek(SeekFrom::Start(dst_offset)).map_err(|_| StreamError::WriteOutput)?;
                    out.write_all(&output_bytes[..byte_count]).map_err(|_| StreamError::WriteOutput)?;
                } else {
                    for row in 0..rows {
                        let dst_offset = pixel_offset
                            .checked_add((((y + row).checked_mul(width).ok_or(StreamError::Overflow)? + x)
                            .checked_mul(6).ok_or(StreamError::Overflow)?) as u64)
                            .ok_or(StreamError::Overflow)?;
                        out.seek(SeekFrom::Start(dst_offset)).map_err(|_| StreamError::WriteOutput)?;
                        let start = row * row_bytes;
                        out.write_all(&output_bytes[start..start + row_bytes]).map_err(|_| StreamError::WriteOutput)?;
                    }
                }
                completed_tiles += 1;
                STACK_PROGRESS_BITS.store((completed_tiles as f32 / total_tiles as f32).to_bits(), Ordering::Release);
            }
        }
        if STACK_CANCELLED.load(Ordering::Acquire) { return Err(StreamError::Cancelled); }
        out.sync_all().map_err(|_| StreamError::WriteOutput)?;
        drop(out);
        fs::rename(&temp, output).map_err(|_| StreamError::PublishOutput)?;
        STACK_PROGRESS_BITS.store(1.0f32.to_bits(), Ordering::Release);
        Ok((width, height))
    })();
    if result.is_err() { let _ = fs::remove_file(&temp); }
    result
}

/// C ABI status: 0 success; 1 invalid input; 2 input/header/dimension error;
/// 3 output error; 4 stack kernel failure; 5 output publish failure.
#[no_mangle]
pub unsafe extern "C" fn sf_stack_rgb16_ppm_files(
    input_paths: *const *const c_char,
    frame_count: usize,
    output_path: *const c_char,
    method: i32,
) -> i32 {
    if input_paths.is_null() || output_path.is_null() || frame_count < 2 { return 1; }
    let ptrs = unsafe { std::slice::from_raw_parts(input_paths, frame_count) };
    if ptrs.iter().any(|p| p.is_null()) { return 1; }
    let out = match unsafe { CStr::from_ptr(output_path) }.to_str() { Ok(v) if !v.is_empty() => PathBuf::from(v), _ => return 1 };
    let mut paths = Vec::with_capacity(frame_count);
    for &p in ptrs {
        match unsafe { CStr::from_ptr(p) }.to_str() {
            Ok(v) if !v.is_empty() => paths.push(PathBuf::from(v)),
            _ => return 1,
        }
    }
    match stack_ppm16_files(&paths, &out, method) {
        Ok(_) => 0,
        Err(StreamError::InvalidInput | StreamError::Overflow) => 1,
        Err(StreamError::OpenInput | StreamError::InvalidHeader | StreamError::DimensionMismatch | StreamError::ReadInput) => 2,
        Err(StreamError::CreateOutput | StreamError::WriteOutput) => 3,
        Err(StreamError::StackFailed) => 4,
        Err(StreamError::PublishOutput) => 5,
        Err(StreamError::Cancelled) => 6,
        Err(StreamError::MemoryBudget) => 7,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_dir() -> PathBuf {
        let n = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos();
        let p = std::env::temp_dir().join(format!("starforge-stream-{n}"));
        fs::create_dir_all(&p).unwrap();
        p
    }
    fn write_ppm(path: &Path, pixels: &[[u16; 3]]) {
        let mut f = File::create(path).unwrap();
        write!(f, "P6\n{} 1\n65535\n", pixels.len()).unwrap();
        for px in pixels { for c in px { f.write_all(&c.to_be_bytes()).unwrap(); } }
    }
    fn read_ppm(path: &Path) -> Vec<u16> {
        let m = inspect(path).unwrap();
        let mut f = File::open(path).unwrap();
        f.seek(SeekFrom::Start(m.data_offset)).unwrap();
        let mut b = Vec::new(); f.read_to_end(&mut b).unwrap();
        b.chunks_exact(2).map(|v| u16::from_be_bytes([v[0], v[1]])).collect()
    }
    #[test]
    fn streams_average_and_median_to_atomic_output() {
        let dir = temp_dir();
        let a = dir.join("a.ppm"); let b = dir.join("b.ppm"); let out = dir.join("out.ppm");
        write_ppm(&a, &[[100, 200, 300], [1000, 2000, 3000]]);
        write_ppm(&b, &[[300, 400, 500], [3000, 4000, 5000]]);
        assert_eq!(stack_ppm16_files(&[a.clone(), b.clone()], &out, 0).unwrap(), (2, 1));
        assert_eq!(read_ppm(&out), vec![200, 300, 400, 2000, 3000, 4000]);
        assert_eq!(stack_ppm16_files(&[a, b], &out, 1).unwrap(), (2, 1));
        assert_eq!(read_ppm(&out), vec![200, 300, 400, 2000, 3000, 4000]);
        fs::remove_dir_all(dir).unwrap();
    }
    #[test]
    fn rejects_dimension_mismatch_without_publishing_partial_output() {
        let dir = temp_dir();
        let a = dir.join("a.ppm"); let b = dir.join("b.ppm"); let out = dir.join("out.ppm");
        write_ppm(&a, &[[1, 2, 3]]);
        write_ppm(&b, &[[1, 2, 3], [4, 5, 6]]);
        assert_eq!(stack_ppm16_files(&[a, b], &out, 0), Err(StreamError::DimensionMismatch));
        assert!(!out.exists());
        fs::remove_dir_all(dir).unwrap();
    }
    #[test]
    fn streams_one_thousand_frame_paths_without_opening_them_all_at_once() {
        let dir = temp_dir();
        let a = dir.join("single.ppm");
        let out = dir.join("out.ppm");
        write_ppm(&a, &[[1234, 2345, 3456]]);
        let frames = vec![a.clone(); 1000];
        assert_eq!(stack_ppm16_files(&frames, &out, 0).unwrap(), (1, 1));
        assert_eq!(read_ppm(&out), vec![1234, 2345, 3456]);
        fs::remove_dir_all(dir).unwrap();
    }
    #[test]
    fn parses_crlf_ppm_headers_without_consuming_first_pixel_byte() {
        let dir = temp_dir();
        let a = dir.join("a.ppm");
        let b = dir.join("b.ppm");
        let out = dir.join("out.ppm");
        for p in [&a, &b] {
            let mut f = File::create(p).unwrap();
            f.write_all(b"P6\r\n1 1\r\n65535\r\n").unwrap();
            for v in [0x1234u16, 0x2345, 0x3456] { f.write_all(&v.to_be_bytes()).unwrap(); }
        }
        stack_ppm16_files(&[a, b], &out, 0).unwrap();
        assert_eq!(read_ppm(&out), vec![0x1234, 0x2345, 0x3456]);
        fs::remove_dir_all(dir).unwrap();
    }
    #[test]
    fn rejects_in_place_output_to_protect_source_frames() {
        let dir = temp_dir();
        let a = dir.join("a.ppm"); let b = dir.join("b.ppm");
        write_ppm(&a, &[[1, 2, 3]]); write_ppm(&b, &[[4, 5, 6]]);
        assert_eq!(stack_ppm16_files(&[a.clone(), b], &a, 0), Err(StreamError::InvalidInput));
        fs::remove_dir_all(dir).unwrap();
    }
}
