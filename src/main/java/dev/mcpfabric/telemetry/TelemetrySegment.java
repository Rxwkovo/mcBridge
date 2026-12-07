package dev.mcpfabric.telemetry;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Reads only complete records from a bounded prefix of a journal segment. */
final class TelemetrySegment implements AutoCloseable {
	private static final int MAX_CHARS = 8192;
	private final byte[] record = new byte[MAX_CHARS * 4];
	private final InputStream input;
	private long remaining;
	private boolean incomplete;

	TelemetrySegment(Path path, long length) throws IOException {
		input = new BufferedInputStream(Channels.newInputStream(Files.newByteChannel(path, LinkOption.NOFOLLOW_LINKS)));
		remaining = length;
	}

	String readLine() throws IOException {
		if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("History scan cancelled");
		int length = 0;
		while (remaining > 0) {
			int next = input.read();
			remaining--;
			if (next < 0) {
				remaining = 0;
				break;
			}
			if (next == '\n') {
				String line = new String(record, 0, length, StandardCharsets.UTF_8);
				if (line.length() > MAX_CHARS) throw new IOException("Invalid journal record");
				return line;
			}
			if (length == record.length) throw new IOException("Invalid journal record");
			record[length++] = (byte) next;
		}
		incomplete = length > 0;
		return null;
	}

	boolean incomplete() { return incomplete; }

	@Override
	public void close() throws IOException { input.close(); }
}
