package dev.mcpfabric.telemetry;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TelemetrySegmentTest {
	@Test
	void readsOnlyTheCapturedPrefixAndIgnoresAnIncompleteTail(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("segment.jsonl");
		Files.writeString(file, "abc\ndef\n");
		try (var segment = new TelemetrySegment(file, 6)) {
			assertEquals("abc", segment.readLine());
			assertNull(segment.readLine());
			assertTrue(segment.incomplete());
		}
	}

	@Test
	void boundsRecordsAndHonorsCancellation(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("oversize.jsonl");
		Files.writeString(file, "a".repeat(32_769) + "\n");
		try (var segment = new TelemetrySegment(file, Files.size(file))) {
			assertThrows(IOException.class, segment::readLine);
		}
		try (var segment = new TelemetrySegment(file, Files.size(file))) {
			Thread.currentThread().interrupt();
			try {
				assertThrows(InterruptedIOException.class, segment::readLine);
			} finally {
				Thread.interrupted();
			}
		}
	}
}
