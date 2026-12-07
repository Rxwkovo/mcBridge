package dev.mcpfabric.construction;

import dev.mcpfabric.construction.ConstructionReceipts.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ConstructionReceiptsTest {
	@Test
	void moreThan512KeysRemainIdempotentAfterReopeningAndAreScopedToTheWorld(@TempDir Path dir) throws Exception {
		Path firstWorld = dir.resolve("first");
		var receipts = new ConstructionReceipts(firstWorld);
		var first = new Receipt("request-0", "commit:preview-0", UUID.randomUUID().toString());
		receipts.put(first);
		for (int index = 1; index <= 512; index++) {
			receipts.put(new Receipt("request-" + index, "commit:preview-" + index, UUID.randomUUID().toString()));
		}
		var reopened = new ConstructionReceipts(firstWorld);
		assertEquals(first, reopened.lookup(first.key()));
		assertNotNull(reopened.lookup("request-512"));
		assertThrows(IOException.class, () -> reopened.put(
				new Receipt(first.key(), "commit:other", UUID.randomUUID().toString())));
		assertEquals(first, reopened.lookup(first.key()));
		assertNull(new ConstructionReceipts(dir.resolve("second")).lookup(first.key()));
	}
}
