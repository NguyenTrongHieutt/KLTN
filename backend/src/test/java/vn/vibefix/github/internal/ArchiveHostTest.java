package vn.vibefix.github.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;

import org.junit.jupiter.api.Test;

/**
 * Which address counts as GitHub's own for an archive (Story 26.8, first review): the address is handed to the
 * Customer's browser, so only a download host of GitHub's is passed on.
 */
class ArchiveHostTest {

	private static final URI GITHUB = URI.create("https://api.github.com");

	@Test
	void gitHubsDownloadHostsAreTakenOverHttpsAndNothingElse() {
		assertThat(archive("https://codeload.github.com/vibefix-dev/job-1-intermediary/legacy.zip/abc?token=x")).isTrue();
		assertThat(archive("https://objects.githubusercontent.com/archive/abc")).isTrue();

		assertThat(archive("http://codeload.github.com/vibefix-dev/job-1-intermediary/legacy.zip/abc")).as("not https")
			.isFalse();
		assertThat(archive("https://api.github.com/repositories/7/zipball/abc")).as("the API itself, which needs a token")
			.isFalse();
		assertThat(archive("https://github.com/vibefix-dev/job-1-intermediary")).as("no host under github.com").isFalse();
		assertThat(archive("https://codeload.github.com.example.test/x")).as("a look-alike").isFalse();
		assertThat(archive("https://files.example.test/archive.zip")).isFalse();
		assertThat(archive("/relative/path")).isFalse();
	}

	@Test
	void aTestDoubleOfGitHubAnswersInItsOwnScheme() {
		URI stub = URI.create("http://127.0.0.1:8089");
		assertThat(GitHubPlatformRepositories.archiveHost(URI.create("http://127.0.0.1:8089/codeload/x.zip"), stub)).isTrue();
		assertThat(GitHubPlatformRepositories.archiveHost(URI.create("https://files.example.test/x.zip"), stub)).isTrue();
		assertThat(GitHubPlatformRepositories.archiveHost(URI.create("ftp://files.example.test/x.zip"), stub)).isFalse();
	}

	private static boolean archive(String address) {
		return GitHubPlatformRepositories.archiveHost(URI.create(address), GITHUB);
	}

}
