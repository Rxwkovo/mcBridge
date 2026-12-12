package dev.mcpfabric.telemetry;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Reads only complete records from a bounded prefix of a journal segment. */
final class TelemetrySegment implements AutoCloseable {
	private static final int MAX_CHARS = 8192;
	// One extra byte distinguishes a maximum-size record from an overlong one.
	private final byte[] buffer = new byte[MAX_CHARS * 4 + 1];
	private int start, end;
	private final InputStream input;
	private long remaining;
	private boolean incomplete;

	TelemetrySegment(Path path, long length) throws IOException {
		input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
		remaining = length;
	}

	String readLine() throws IOException {
		if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("History scan cancelled");
		int cursor = start;
		while (true) {
			while (cursor < end) {
				if (buffer[cursor++] != '\n') continue;
				String line = new String(buffer, start, cursor - start - 1, StandardCharsets.UTF_8);
				if (line.length() > MAX_CHARS) throw new IOException("Invalid journal record");
				start = cursor;
				return line;
			}
			int partial = end - start;
			if (partial == buffer.length) throw new IOException("Invalid journal record");
			if (remaining <= 0) break;
			// Preserve only the unfinished line, including any split UTF-8 sequence.
			if (partial > 0 && start > 0) System.arraycopy(buffer, start, buffer, 0, partial);
			start = 0;
			cursor = end = partial;
			int count = input.read(buffer, end, (int) Math.min(remaining, buffer.length - end));
			if (count < 0) {
				remaining = 0;
				break;
			}
			end += count;
			remaining -= count;
		}
		incomplete = end > start;
		return null;
	}

	boolean incomplete() { return incomplete; }

	@Override
	public void close() throws IOException { input.close(); }
}
