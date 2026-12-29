package com.selfanalyst.integrations.policy;

import com.selfanalyst.config.LlmSettings;
import com.selfanalyst.config.ModelProxy;
import com.selfanalyst.desktop.store.ChatSessionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class ModelRecipientTest {
    @TempDir Path root;

    @Test void cliRecipientUsesStableBackendIdentityIndependentOfLocalPathAndModel() {
        boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");
        String pathA = win ? "C:\\Tools\\a\\codex.exe" : "/usr/local/bin/codex";
        String pathB = win ? "D:\\Tools\\b\\codex.exe" : "/opt/bin/codex";

        var codexA = new LlmSettings("", "https://api.openai.com/v1", "gpt-4o", 0.7,
                "cli", "", "", ModelProxy.DEFAULT, "codex", pathA, "gpt-5");
        var codexB = new LlmSettings("", "https://api.openai.com/v1", "gpt-4o", 0.7,
                "cli", "", "", ModelProxy.DEFAULT, "codex", pathB, "");
        var agy = new LlmSettings("", "https://api.openai.com/v1", "gpt-4o", 0.7,
                "cli", "", "", ModelProxy.DEFAULT, "antigravity", "", "gemini-4-neon");
        var claude = new LlmSettings("", "https://api.openai.com/v1", "gpt-4o", 0.7,
                "cli", "", "", ModelProxy.DEFAULT, "claude", "", "");

        assertEquals("cli://codex", ModelRecipient.from(codexA));
        assertEquals(ModelRecipient.from(codexA), ModelRecipient.from(codexB));
        assertEquals("cli://antigravity", ModelRecipient.from(agy));
        assertEquals("cli://claude", ModelRecipient.from(claude));
        assertEquals("cli://codex", ModelRecipient.normalize("CLI://CODEX/"));
        assertNotEquals(ModelRecipient.from(codexA), ModelRecipient.from(agy));
    }

    @Test void invalidCliTargetsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ModelRecipient.normalize("cli://unknown"));
        assertThrows(IllegalArgumentException.class, () -> ModelRecipient.normalize("cli://codex/sub"));
        assertThrows(IllegalArgumentException.class, () -> ModelRecipient.normalize("cli://codex:8080"));
        assertThrows(IllegalArgumentException.class, () -> ModelRecipient.normalize("cli://codex?x=1"));
        assertThrows(IllegalArgumentException.class, () -> ModelRecipient.normalize("cli://user@codex"));
    }

    @Test void mailOriginSessionRequiresNewConsentWhenSwitchingCliBackendsOrProviders() {
        try (var store = new ChatSessionStore(root)) {
            String sessionId = store.create(new ChatSessionStore.CreateRequest()).id;
            var policy = new MailSessionPolicy(store);
            policy.consentTarget(sessionId, "cli://codex");
            policy.beforeMailResult(sessionId, "cli://codex");

            policy.requireModelTarget(sessionId, "cli://codex");
            assertThrows(MailSessionPolicy.ModelConsentRequiredException.class,
                    () -> policy.requireModelTarget(sessionId, "cli://antigravity"));
            assertThrows(MailSessionPolicy.ModelConsentRequiredException.class,
                    () -> policy.requireModelTarget(sessionId, "https://api.openai.com/v1"));

            policy.consentTarget(sessionId, "cli://antigravity");
            policy.requireModelTarget(sessionId, "cli://antigravity");
        }
    }
}
