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
	void preservesSplitUtf8EmptyLinesAndExactLimits(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("boundary.jsonl");
		String full = "a".repeat(8192);
		String split = "b".repeat(8189) + "界";
		// Three full lines put the first byte of 界 at the end of the 32769-byte buffer.
		Files.writeString(file, (full + "\n").repeat(3) + split + "\n\nlast\n");
		try (var segment = new TelemetrySegment(file, Files.size(file))) {
			for (int i = 0; i < 3; i++) assertEquals(full, segment.readLine());
			assertEquals(split, segment.readLine());
			assertEquals("", segment.readLine());
			assertEquals("last", segment.readLine());
			assertNull(segment.readLine());
			assertFalse(segment.incomplete());
		}
		Files.writeString(file, full + "x\n");
		try (var segment = new TelemetrySegment(file, Files.size(file))) {
			assertThrows(IOException.class, segment::readLine);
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
