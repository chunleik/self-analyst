package com.selfanalyst.tools;

import com.selfanalyst.desktop.store.UserConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigToolsTest {

    @Test
    void privacyKeysCannotBeChangedByAgent(@TempDir Path dir) throws Exception {
        UserConfigStore store = new UserConfigStore(dir);
        store.saveRaw("# existing configuration\n");
        String before = store.readRaw();
        ConfigTools tools = new ConfigTools(store);
        for (String key : java.util.List.of("events.collection.excludeApps",
                "wiki.privacy.excludeApps", "wiki.privacy.excludeSites")) {
            assertTrue(tools.setConfigValue(key, "secret.exe").contains("不支持修改"));
            org.junit.jupiter.api.Assertions.assertEquals(before, store.readRaw());
        }
    }


    @Test
    void titleSwitchUsesNewNameWithoutExpandingWritableKeys(@TempDir Path dir) throws Exception {
        UserConfigStore store = new UserConfigStore(dir);
        ConfigTools tools = new ConfigTools(store);
        assertTrue(tools.setConfigValue("events.collection.title.enabled", "false").contains("配置已保存"));
        org.junit.jupiter.api.Assertions.assertEquals("false", store.loadUser().getProperty("events.collection.title.enabled"));
        String before = store.readRaw();
        String error = tools.setConfigValue("aw.collection.content", "secret-old-value");
        assertTrue(error.contains("已移除"));
        assertTrue(error.contains("events.collection.title.enabled"));
        assertFalse(error.contains("secret-old-value"));
        assertTrue(tools.setConfigValue("events.raw.dir", "elsewhere").contains("不支持修改"));
        assertTrue(tools.setConfigValue("events.collection.title.pollMs", "800").contains("不支持修改"));
        org.junit.jupiter.api.Assertions.assertEquals(before, store.readRaw());
        assertTrue(tools.getConfig().contains("events.collection.title.enabled"));
        assertFalse(tools.getConfig().contains("aw.collection.content"));
    }

    @Test
    void getConfigOmitsRemovedHeadroomSettings(@TempDir Path dir) throws Exception {
        UserConfigStore store = new UserConfigStore(dir);
        store.saveRaw("[headroom]\nenabled = true\nproxy-url = \"http://127.0.0.1:8787/v1\"\n");

        String config = new ConfigTools(store).getConfig();

        assertFalse(config.toLowerCase().contains("headroom"), config);
        assertFalse(config.contains("aw.audio"), config);
    }

    @Test
    void oldSearchConfigurationIsInvisibleAndCannotBeChangedByAgent(@TempDir Path dir) throws Exception {
        UserConfigStore store = new UserConfigStore(dir);
        String legacy = "[websearch]\nenabled = true\nmcp-url = 'https://legacy.invalid/mcp'\napi-key = 'old-synthetic-secret'\n";
        store.saveRaw(legacy);
        ConfigTools tools = new ConfigTools(store);
        String effective = tools.getConfig();
        assertFalse(effective.contains("websearch."));
        assertFalse(effective.contains("https://legacy.invalid/mcp"));
        assertFalse(effective.contains("old-synthetic-secret"));
        for (String key : java.util.List.of("websearch.enabled", "websearch.mcp-url", "websearch.api-key")) {
            String result = tools.setConfigValue(key, "new-synthetic-secret");
            assertTrue(result.contains("不支持修改配置键"), result);
            assertFalse(result.contains("new-synthetic-secret"));
            org.junit.jupiter.api.Assertions.assertEquals(legacy, store.readRaw());
        }
    }

    @Test
    void setConfigValueRejectsRemovedHeadroomKeys(@TempDir Path dir) throws Exception {
        UserConfigStore store = new UserConfigStore(dir);

        String result = new ConfigTools(store).setConfigValue("headroom.enabled", "true");

        assertTrue(result.contains("不支持修改配置键"), result);
    }

    @Test
    void llmProxyCannotBeChangedByAgent(@TempDir Path dir) throws Exception {
        UserConfigStore store = new UserConfigStore(dir);
        store.saveRaw("# existing configuration\n");
        String before = store.readRaw();
        ConfigTools tools = new ConfigTools(store);

        String result = tools.setConfigValue("llm.proxy", "http://127.0.0.1:7897");

        assertTrue(result.contains("不支持修改配置键"), result);
        org.junit.jupiter.api.Assertions.assertEquals(before, store.readRaw());
    }

    @Test
    void cliExecutionConfigKeysCannotBeChangedByAgent(@TempDir Path dir) throws Exception {
        UserConfigStore store = new UserConfigStore(dir);
        store.saveRaw("# existing configuration\n");
        String before = store.readRaw();
        ConfigTools tools = new ConfigTools(store);

        for (String key : java.util.List.of("llm.provider", "llm.cli-backend", "llm.cli-command", "llm.cli-model")) {
            String result = tools.setConfigValue(key, "codex");
            assertTrue(result.contains("不支持修改配置键"), key + ": " + result);
            org.junit.jupiter.api.Assertions.assertEquals(before, store.readRaw());
        }
    }
}
