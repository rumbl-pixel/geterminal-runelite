package com.geterminal;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class GeTerminalPluginTest {
    public static void main(String[] args) throws Exception {
        ExternalPluginManager.loadBuiltin(GeTerminalPlugin.class);
        RuneLite.main(args);
    }
}
