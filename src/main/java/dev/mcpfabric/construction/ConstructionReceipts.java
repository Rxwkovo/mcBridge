package dev.mcpfabric.construction;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Stores one durable receipt per key without loading or rewriting all past operations. */
final class ConstructionReceipts {
	record Receipt(String key, String signature, String operationId) {}

	private final Path directory;

	ConstructionReceipts(Path directory) {
		this.directory = directory;
	}

	Receipt lookup(String key) throws IOException {
		Path path = path(key);
		if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
		if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 1024) {
			throw new IOException("Invalid receipt file");
		}
		var record = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
		if (!key.equals(record.get("key").getAsString())) throw new IOException("Receipt key mismatch");
		return new Receipt(key, record.get("signature").getAsString(), record.get("operationId").getAsString());
	}

	void put(Receipt receipt) throws IOException {
		Path path = path(receipt.key());
		if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Receipt already exists");
		Files.createDirectories(path.getParent());
		JsonObject data = new JsonObject();
		data.addProperty("key", receipt.key());
		data.addProperty("signature", receipt.signature());
		data.addProperty("operationId", receipt.operationId());
		Path temp = Files.createTempFile(path.getParent(), "receipt-", ".tmp");
		try {
			try (var file = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
				var bytes = ByteBuffer.wrap(data.toString().getBytes(StandardCharsets.UTF_8));
				while (bytes.hasRemaining()) file.write(bytes);
				file.force(true);
			}
			Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(temp);
		}
	}

	private Path path(String key) {
		if (!ConstructionPolicy.validKey(key)) throw new IllegalArgumentException("Invalid receipt key");
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
			String hash = HexFormat.of().formatHex(digest);
			return directory.resolve(hash.substring(0, 2)).resolve(hash + ".json");
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}
}
