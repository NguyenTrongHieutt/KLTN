package vn.vibefix.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.mock.env.MockEnvironment;

/** Spike S7: the bootstrap CLI lets {@code spike-s7} answer for itself, and names it in its usage. */
class BootstrapCommandSpikeS7Test {

	private final ByteArrayOutputStream out = new ByteArrayOutputStream();

	private final ByteArrayOutputStream err = new ByteArrayOutputStream();

	@Test
	void theBootstrapCommandLeavesTheProbeAlone() {
		BootstrapCommand bootstrap = command("spike-s7");

		bootstrap.run(new DefaultApplicationArguments("--part=a"));

		assertThat(bootstrap.getExitCode()).isZero();
		assertThat(this.out.toString(StandardCharsets.UTF_8) + this.err.toString(StandardCharsets.UTF_8)).isEmpty();
	}

	@Test
	void theUsageNamesTheProbe() {
		BootstrapCommand bootstrap = command("not-a-command");

		bootstrap.run(new DefaultApplicationArguments());

		assertThat(bootstrap.getExitCode()).isEqualTo(2);
		assertThat(this.err.toString(StandardCharsets.UTF_8)).contains("spike-s6", "spike-s7", "Spike S7");
	}

	private BootstrapCommand command(String name) {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("dev", "cli");
		environment.setProperty("vibefix.cli.command", name);
		// The bootstrap returns before it would use AdministratorBootstrap, so none is needed here.
		return new BootstrapCommand(null, environment, () -> new char[0], new PrintStream(this.out, true, StandardCharsets.UTF_8),
				new PrintStream(this.err, true, StandardCharsets.UTF_8));
	}

}
