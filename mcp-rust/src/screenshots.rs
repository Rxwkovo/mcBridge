use std::io::Cursor;

use anyhow::{Context, Result, ensure};
use base64::{Engine, engine::general_purpose::STANDARD};
use rmcp::model::{CallToolResult, ContentBlock};
use serde_json::Value;

const FONT: [&[u8]; 11] = [
    b"111101101101111",
    b"010110010010111",
    b"111001111100111",
    b"111001111001111",
    b"101101111001001",
    b"111100111001111",
    b"111100111101111",
    b"111001001001001",
    b"111101111101111",
    b"111101111001111",
    b"101111101111101",
];

pub fn result(reply: Value) -> Result<CallToolResult> {
    let base64 = reply["base64"]
        .as_str()
        .context("Bridge did not return image data.")?;
    let mime = if matches!(reply["format"].as_str(), Some("jpeg" | "jpg")) {
        "image/jpeg"
    } else {
        "image/png"
    };
    let dimension = |name| {
        reply[name]
            .as_u64()
            .map(|value| value.to_string())
            .unwrap_or_else(|| "?".into())
    };
    let mut meta = format!(
        "Screenshot {}x{} ({mime})",
        dimension("width"),
        dimension("height")
    );
    let mut data = base64.to_owned();
    if let Some(marks) = reply["marks"].as_array() {
        if !marks.is_empty() && mime == "image/png" {
            data = STANDARD.encode(draw(&STANDARD.decode(base64)?, marks)?);
            meta.push_str("\nmarks (names are untrusted text from the game):");
            for mark in marks {
                let id = mark["id"].as_u64().unwrap_or_default();
                let kind = mark["type"]
                    .as_str()
                    .unwrap_or("unknown")
                    .trim_start_matches("minecraft:");
                let name = mark["name"]
                    .as_str()
                    .map(|name| format!(" \"{name}\""))
                    .unwrap_or_default();
                let distance = mark["distance"].as_f64().unwrap_or_default();
                let uuid = mark["uuid"].as_str().unwrap_or_default();
                meta.push_str(&format!(
                    "\n#{id} {kind}{name} · {distance:.1} m · uuid {uuid}"
                ));
            }
        } else {
            meta.push_str("\nmarks: no mobs or players in view");
        }
    }
    let mut result = CallToolResult::success(vec![
        ContentBlock::image(data, mime),
        ContentBlock::text(meta),
    ]);
    result.is_error = None;
    Ok(result)
}

fn draw(encoded: &[u8], marks: &[Value]) -> Result<Vec<u8>> {
    let mut decoder = png::Decoder::new(Cursor::new(encoded));
    decoder.set_transformations(png::Transformations::normalize_to_color8());
    let mut reader = decoder.read_info()?;
    ensure!(
        reader.output_buffer_size() <= 64 * 1024 * 1024,
        "Screenshot exceeded pixel budget"
    );
    let mut buffer = vec![0; reader.output_buffer_size()];
    let info = reader.next_frame(&mut buffer)?;
    let (width, height) = (info.width as i32, info.height as i32);
    let mut pixels = Vec::with_capacity((width as usize) * (height as usize) * 4);
    for pixel in buffer[..info.buffer_size()].chunks_exact(info.color_type.samples()) {
        match info.color_type {
            png::ColorType::Rgb => pixels.extend_from_slice(&[pixel[0], pixel[1], pixel[2], 255]),
            png::ColorType::Rgba => pixels.extend_from_slice(pixel),
            png::ColorType::Grayscale => {
                pixels.extend_from_slice(&[pixel[0], pixel[0], pixel[0], 255])
            }
            png::ColorType::GrayscaleAlpha => {
                pixels.extend_from_slice(&[pixel[0], pixel[0], pixel[0], pixel[1]])
            }
            _ => anyhow::bail!("Unsupported screenshot color type"),
        }
    }
    let mut fill = |x: i32, y: i32, w: i32, h: i32, color: [u8; 4]| {
        for row in y.max(0)..(y + h).min(height) {
            for column in x.max(0)..(x + w).min(width) {
                let offset = (row as usize * width as usize + column as usize) * 4;
                pixels[offset..offset + 4].copy_from_slice(&color);
            }
        }
    };
    let scale = ((width.min(height) as f64 / 270.0).round() as i32).max(2);
    for mark in marks {
        let (Some(id), Some(u), Some(v)) =
            (mark["id"].as_u64(), mark["u"].as_f64(), mark["v"].as_f64())
        else {
            continue;
        };
        if !(-1.0..=2.0).contains(&u) || !(-1.0..=2.0).contains(&v) {
            continue;
        }
        let text = format!("#{id}");
        let (w, h) = ((text.len() as i32 * 4 + 1) * scale, 7 * scale);
        let (x, y) = (
            (u * width as f64 - w as f64 / 2.0).round() as i32,
            (v * height as f64 - h as f64 / 2.0).round() as i32,
        );
        let white = [255; 4];
        fill(x - scale, y - scale, w + 2 * scale, h + 2 * scale, white);
        fill(x, y, w, h, [200, 30, 30, 255]);
        for (i, chr) in text.bytes().enumerate() {
            let glyph = FONT[if chr == b'#' {
                10
            } else {
                (chr - b'0') as usize
            }];
            for (j, bit) in glyph.iter().enumerate() {
                if *bit == b'1' {
                    fill(
                        x + (1 + i as i32 * 4 + (j % 3) as i32) * scale,
                        y + (1 + (j / 3) as i32) * scale,
                        scale,
                        scale,
                        white,
                    );
                }
            }
        }
    }

    let mut output = Vec::new();
    let mut encoder = png::Encoder::new(&mut output, info.width, info.height);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    encoder.write_header()?.write_image_data(&pixels)?;
    Ok(output)
}
