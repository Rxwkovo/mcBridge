package fixture;

import dev.mcpfabric.McpFabric;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Isolated acceptance fixture. The normal Bridge jar excludes this source tree. */
@Mod("mechagent_f_verifier")
public final class LogisticsLeaseFixture {
	private final Path intent;
	private int ticks;
	private String original;
	private boolean revoked;

	public LogisticsLeaseFixture() {
		String location = System.getProperty("mechagent.fixture.leaseIntent");
		if (location == null) throw new IllegalStateException("Lease test requires its disposable intent file.");
		intent = Path.of(location);
		NeoForge.EVENT_BUS.addListener(this::onTick);
	}

	private void onTick(ServerTickEvent.Post event) {
		if (++ticks % 10 != 0 || McpFabric.config() == null) return;
		try {
			String action = Files.readString(intent).strip();
			if (!revoked && action.equals("revoke")) {
				original = McpFabric.config().readToken;
				McpFabric.config().readToken = "";
				revoked = true;
			} else if (revoked && action.equals("restore")) {
				McpFabric.config().readToken = original;
				original = null;
				revoked = false;
			}
		} catch (IOException ignored) { /* Wait for the next test marker. */ }
	}
}
