package com.theanchor.api;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class AnchorApiClientVersionTest
{
	@Test
	public void packagedVersionMatchesTheReleaseProperties() throws Exception
	{
		Properties release = new Properties();
		try (InputStream stream = Files.newInputStream(Paths.get("runelite-plugin.properties"))) { release.load(stream); }
		assertNotNull(release.getProperty("version"));
		assertEquals(release.getProperty("version"), AnchorApiClient.PLUGIN_VERSION);
	}
}
