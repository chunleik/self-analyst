package com.selfanalyst.desktop.controller;

import com.selfanalyst.config.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopStatusControllerTest {

    @Test
    void languageRemainsFixedAfterSystemLocaleChanges(@TempDir Path dir) {
        java.util.Locale original = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.CHINA);
            Config config = Config.testDefaults(dir);
            java.util.Locale.setDefault(java.util.Locale.US);
            try (var controller = new DesktopStatusController(config, null, null)) {
                assertEquals("zh", controller.statusPayload().get("language"));
                assertEquals("zh-CN", controller.statusPayload().get("dateLocale"));
                assertEquals(2, ((java.util.List<?>) controller.statusPayload().get("languages")).size());
            }
        } finally {
            java.util.Locale.setDefault(original);
        }
    }

    @Test
    void llmStatusUsesConfiguredBaseUrlDirectly(@TempDir Path dir) {
        Config config = Config.testDefaults(dir);
        DesktopStatusController controller = new DesktopStatusController(
                config, null, null);

        try {
            assertEquals(config.llmBaseUrl(),
                    controller.buildLlmStatus(false).get("baseUrl"));
            assertEquals(config.llmBaseUrl(),
                    controller.effectiveBaseUrlForAvailabilityCheck());
            assertFalse(controller.statusPayload().containsKey("headroom"));
        } finally {
            controller.close();
        }
    }

    @Test
    void closeShutsDownLlmCheckerAndIsIdempotent(@TempDir Path dir) {
        DesktopStatusController controller = new DesktopStatusController(
                Config.testDefaults(dir), null, null);

        controller.close();
        controller.close();

        assertTrue(controller.isLlmCheckerShutdownForTest());
    }

    @Test
    @SuppressWarnings("unchecked")
    void reportsContextTitleMigrationFailureAsDegraded(@TempDir Path dir) {
        DesktopStatusController controller = new DesktopStatusController(
                Config.testDefaults(dir), null, null,
                false, "simulated migration failure");

        try {
            Map<String, Object> payload = controller.statusPayload();
            Map<String, String> collectors =
                    (Map<String, String>) payload.get("collectors");
            Map<String, Object> persistence =
                    (Map<String, Object>) payload.get("contentPersistence");

            assertEquals("degraded", collectors.get("contextTitle"));
            assertEquals("degraded", collectors.get("content"));
            assertEquals(false, persistence.get("ready"));
            assertEquals("migration_failed", persistence.get("status"));
        } finally {
            controller.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void reportsFileCollectorStatus(@TempDir Path dir) {
        DesktopStatusController controller = new DesktopStatusController(
                Config.testDefaults(dir), null, null,
                true, null, () -> "running");

        try {
            Map<String, String> collectors = (Map<String, String>)
                    controller.statusPayload().get("collectors");
            assertEquals("running", collectors.get("file"));
        } finally {
            controller.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void externalAwReportsRawUnavailableWithoutCreatingLocalRawDirectory(@TempDir Path dir) {
        Config external = Config.testDefaults(dir);
        DesktopStatusController controller = new DesktopStatusController(external, null, null);
        try {
            Map<String, Object> raw = (Map<String, Object>)
                    controller.statusPayload().get("raw");
            assertEquals("unavailable", raw.get("status"));
            assertEquals("external_aw", raw.get("reason"));
            assertFalse(java.nio.file.Files.exists(external.eventsRawDir()));
        } finally {
            controller.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void reportsKnowledgeUiVisibilityDefaultFalseAndTracksLiveSupplier(@TempDir Path dir) {
        var enabled = new java.util.concurrent.atomic.AtomicBoolean(false);
        DesktopStatusController controller = new DesktopStatusController(Config.testDefaults(dir), null, null);
        try {
            Map<String, Object> defaultUi = (Map<String, Object>) controller.statusPayload().get("ui");
            assertEquals(false, defaultUi.get("knowledgeEnabled"));

            controller.setKnowledgeUiEnabledSupplier(enabled::get);
            assertEquals(false, ((Map<String, Object>) controller.statusPayload().get("ui")).get("knowledgeEnabled"));

            enabled.set(true);
            assertEquals(true, ((Map<String, Object>) controller.statusPayload().get("ui")).get("knowledgeEnabled"));

            enabled.set(false);
            assertEquals(false, ((Map<String, Object>) controller.statusPayload().get("ui")).get("knowledgeEnabled"));
        } finally {
            controller.close();
        }
    }
}
